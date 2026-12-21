using System.Globalization;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Nodes;
using CarCareTracker.External.Interfaces;
using CarCareTracker.Filter;
using CarCareTracker.Helper;
using CarCareTracker.Logic;
using CarCareTracker.Models;
using Microsoft.AspNetCore.Mvc;

namespace CarCareTracker.Controllers
{
    /// <summary>
    /// Service goals and the shared list of service names, under /api/app (0.9).
    ///
    /// A goal is ordinary reminders grouped in data/goals (see Logic/Goals). Its reminders are made with the
    /// web page's own save (so permissions, webhooks and ntfy follow), a job is logged through upstream's API
    /// like any other service record, and the reminders move on with the web page's own "Done". LubeLogger
    /// reading the same database sees every reminder and every record.
    /// </summary>
    public partial class AppApiController
    {
        private const int MaxGoalLines = 30;
        private const int MaxReminderName = 120;

        private GoalStore GoalFiles => HttpContext.RequestServices.GetRequiredService<GoalStore>();
        private IServiceCatalog ServiceNames => HttpContext.RequestServices.GetRequiredService<IServiceCatalog>();
        private ITranslationHelper Translator => HttpContext.RequestServices.GetRequiredService<ITranslationHelper>();
        private string T(string text) => Translator.Translate(_config.GetUserConfig(User).UserLanguage, text);
        private bool IsAdminUser => IsRoot || User.IsInRole(nameof(UserData.IsAdmin));

        /// <summary>May this request do <paramref name="permission"/> on the vehicle? Checks the key's own rights too.</summary>
        private bool May(int vehicleId, HouseholdPermission permission)
        {
            if (User.IsInRole("APIKeyAuth"))
            {
                string key = Request.Headers["x-api-key"].ToString() is { Length: > 0 } h ? h : Request.Query["apiKey"].ToString();
                if (!_userLogic.GetAPIKeyPermissions(key).Contains(permission))
                {
                    return false;
                }
            }
            return IsRoot || _userLogic.UserCanEditVehicle(UserId, vehicleId, permission);
        }

        private static string NewGoalId()
        {
            const string alphabet = "abcdefghijkmnpqrstuvwxyz23456789";
            Span<byte> bytes = stackalloc byte[10];
            RandomNumberGenerator.Fill(bytes);
            var chars = new char[10];
            for (int i = 0; i < chars.Length; i++)
            {
                chars[i] = alphabet[bytes[i] % alphabet.Length];
            }
            return new string(chars);
        }

        private string UnitFor(Vehicle vehicle) => _glovebox.GetDistanceUnit(vehicle, _config.GetUserConfig(User));

        // ---------------------------------------------------------------------------------------------
        // Reading goals
        // ---------------------------------------------------------------------------------------------

        private sealed record GoalView(List<DueItem> Due, Dictionary<int, DueItem> ById, Dictionary<int, ReminderRecord> Reminders);

        private GoalView ViewFor(int vehicleId)
        {
            var records = _vehicleLogic.GetVehicleRecords(vehicleId);
            var reminders = _reminders.GetReminderRecordsByVehicleId(vehicleId);
            var due = _glovebox.GetDueItems(reminders, _glovebox.GetLatestOdometer(records).Mileage, _glovebox.GetAverageDailyDistance(records),
                _config.GetUserConfig(User).Ntfy, DateTime.Now, nestGoals: false);
            return new GoalView(due, due.ToDictionary(x => x.Id), reminders.ToDictionary(x => x.Id));
        }

        private static object? Every(ReminderRecord? reminder) =>
            reminder == null ? null : GoalStarters.IntervalOf(reminder) is { } every ? new { distance = every.Distance, months = every.Months } : null;

        private static object? DueShape(DueItem? item) => item == null ? null : new
        {
            status = GloveboxFormat.StatusClass(item),
            urgency = item.Urgency.ToString(),
            dueDate = item.HasDate ? D(item.Date) : null,
            dueOdometer = item.HasOdometer ? (int?)item.Mileage : null,
            dueDays = item.HasDate ? (int?)item.DueDays : null,
            dueDistance = item.HasOdometer ? (int?)item.DueMileage : null,
            estimatedDays = item.EstimatedDays,
            sortKey = item.SortKey
        };

        private object ShapeGoal(ServiceGoal goal, GoalView view)
        {
            view.ById.TryGetValue(goal.ParentReminderId, out var parentDue);
            view.Reminders.TryGetValue(goal.ParentReminderId, out var parent);
            var lines = goal.Items.Where(id => view.Reminders.ContainsKey(id)).Select(id =>
            {
                var reminder = view.Reminders[id];
                view.ById.TryGetValue(id, out var due);
                return new
                {
                    reminderId = id,
                    name = reminder.Description,
                    recurring = reminder.IsRecurring,
                    every = Every(reminder),
                    due = DueShape(due),
                    /* ticked when the job is logged: already due, or due within a month (or 1,000 of the car's unit) of the job */
                    dueWithParent = due != null && parentDue != null && GoalNesting.DueTogether(parentDue, due),
                    /* shown inside the job's row rather than on its own: not due any sooner than the job */
                    nested = due != null && parentDue != null && due.SortKey >= parentDue.SortKey
                };
            }).OrderBy(x => x.due is null ? double.MaxValue : view.ById[x.reminderId].SortKey).ThenBy(x => x.name).ToList();
            return new
            {
                id = goal.Id,
                kind = goal.Kind,
                starter = string.IsNullOrEmpty(goal.Starter) ? null : goal.Starter,
                name = parent?.Description ?? string.Empty,
                parentReminderId = goal.ParentReminderId,
                /* the job's own reminder was deleted: the goal does nothing until it is deleted or set up again */
                broken = parent == null,
                recurring = parent?.IsRecurring ?? false,
                every = Every(parent),
                due = DueShape(parentDue),
                lines,
                createdBy = goal.CreatedBy,
                created = goal.CreatedUtc == default ? null : goal.CreatedUtc.ToString("o", CultureInfo.InvariantCulture)
            };
        }

        /// <summary>The built-in starters, with schedules in this vehicle's unit and names in this person's language.</summary>
        [TypeFilter(typeof(APIKeyFilter))]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.View })]
        [HttpGet]
        [Route("/api/app/vehicles/{vehicleId:int}/goals/starters")]
        public IActionResult GoalStartersFor(int vehicleId)
        {
            if (_vehicles.GetVehicleById(vehicleId) is not { Id: > 0 } vehicle)
            {
                return Fail(404, "There is no such vehicle.");
            }
            var unit = UnitFor(vehicle);
            return Json(new
            {
                ok = true,
                unit,
                starters = GoalStarters.For(unit).Select(s => new
                {
                    key = s.Key,
                    name = string.IsNullOrEmpty(s.Name) ? string.Empty : T(s.Name),
                    kind = s.Kind,
                    help = T(s.Help),
                    every = new { distance = s.Every.Distance, months = s.Every.Months },
                    lines = s.Lines.Select(l => new
                    {
                        name = T(l.Name),
                        every = l.Every == null ? null : new { distance = l.Every.Distance, months = l.Every.Months },
                        suggested = l.Suggested
                    })
                })
            }, Web);
        }

        [TypeFilter(typeof(APIKeyFilter))]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.View })]
        [HttpGet]
        [Route("/api/app/vehicles/{vehicleId:int}/goals")]
        public IActionResult ListGoals(int vehicleId)
        {
            if (_vehicles.GetVehicleById(vehicleId) is not { Id: > 0 })
            {
                return Fail(404, "There is no such vehicle.");
            }
            var view = ViewFor(vehicleId);
            return Json(new { ok = true, goals = GoalFiles.Get(vehicleId).Select(g => ShapeGoal(g, view)) }, Web);
        }

        [TypeFilter(typeof(APIKeyFilter))]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.View })]
        [HttpGet]
        [Route("/api/app/vehicles/{vehicleId:int}/goals/{goalId}")]
        public IActionResult GetGoal(int vehicleId, string goalId)
        {
            var goal = GoalFiles.Get(vehicleId).FirstOrDefault(g => string.Equals(g.Id, goalId, StringComparison.OrdinalIgnoreCase));
            if (goal == null)
            {
                return Fail(404, "This vehicle has no such goal.");
            }
            return Json(new { ok = true, goal = ShapeGoal(goal, ViewFor(vehicleId)) }, Web);
        }

        // ---------------------------------------------------------------------------------------------
        // Making and changing goals
        // ---------------------------------------------------------------------------------------------

        private sealed class LineRequest
        {
            public int ReminderId;
            public string Name = string.Empty;
            public GoalInterval? Every;
        }

        private static bool TryInterval(JsonElement body, string name, out GoalInterval? every, out string error)
        {
            every = null;
            error = string.Empty;
            if (!body.TryGetProperty(name, out var e) || e.ValueKind == JsonValueKind.Null)
            {
                return true;
            }
            if (e.ValueKind != JsonValueKind.Object)
            {
                error = $"{name} must be an object like {{\"distance\": 5000, \"months\": 6}}.";
                return false;
            }
            int Read(string field)
            {
                if (!e.TryGetProperty(field, out var v) || v.ValueKind == JsonValueKind.Null)
                {
                    return 0;
                }
                if (v.ValueKind != JsonValueKind.Number || !v.TryGetDecimal(out var d) || d < 0 || d > 10_000_000)
                {
                    throw new FormatException(field);
                }
                return (int)Math.Round(d);
            }
            try
            {
                every = new GoalInterval { Distance = Read("distance"), Months = Read("months") };
            }
            catch (FormatException ex)
            {
                error = $"{name}.{ex.Message} must be a whole number of zero or more.";
                return false;
            }
            if (every.Months > 600)
            {
                error = $"{name}.months is more than 50 years.";
                return false;
            }
            if (!every.IsValid)
            {
                error = $"{name} needs a distance, a number of months, or both.";
                return false;
            }
            return true;
        }

        private static string Str(JsonElement body, string name) =>
            body.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString() ?? string.Empty : string.Empty;

        private bool TryLines(JsonElement body, string name, out List<LineRequest>? lines, out string error)
        {
            lines = null;
            error = string.Empty;
            if (!body.TryGetProperty(name, out var array) || array.ValueKind == JsonValueKind.Null)
            {
                return true;
            }
            if (array.ValueKind != JsonValueKind.Array)
            {
                error = $"{name} must be a list.";
                return false;
            }
            lines = new List<LineRequest>();
            foreach (var item in array.EnumerateArray())
            {
                if (item.ValueKind == JsonValueKind.Number && item.TryGetInt32(out var bareId) && bareId > 0)
                {
                    lines.Add(new LineRequest { ReminderId = bareId });
                    continue;
                }
                if (item.ValueKind != JsonValueKind.Object)
                {
                    error = $"Each of {name} is a reminder id, {{\"reminderId\": 12}} or {{\"name\": \"Oil filter\"}}.";
                    return false;
                }
                if (item.TryGetProperty("reminderId", out var rid) && rid.ValueKind == JsonValueKind.Number && rid.TryGetInt32(out var id) && id > 0)
                {
                    lines.Add(new LineRequest { ReminderId = id });
                    continue;
                }
                var lineName = ServiceCatalog.Clean(Str(item, "name"));
                if (lineName.Length == 0 || lineName.Length > MaxReminderName)
                {
                    error = $"Each new line in {name} needs a name of 1 to {MaxReminderName} characters.";
                    return false;
                }
                if (!TryInterval(item, "every", out var every, out error))
                {
                    return false;
                }
                lines.Add(new LineRequest { Name = lineName, Every = every });
            }
            if (lines.Count > MaxGoalLines)
            {
                error = $"A goal can have at most {MaxGoalLines} lines.";
                return false;
            }
            return true;
        }

        /// <summary>The last time a job with this name was logged on the car (service, repair or upgrade), if ever.</summary>
        private static (DateTime Date, int Odometer)? LastDone(VehicleRecords records, string name)
        {
            var match = records.ServiceRecords.Select(x => (x.Description, x.Date, x.Mileage))
                .Concat(records.CollisionRecords.Select(x => (x.Description, x.Date, x.Mileage)))
                .Concat(records.UpgradeRecords.Select(x => (x.Description, x.Date, x.Mileage)))
                .Where(x => string.Equals(ServiceCatalog.Clean(x.Description), name, StringComparison.OrdinalIgnoreCase))
                .OrderByDescending(x => x.Date).ThenByDescending(x => x.Mileage)
                .Select(x => ((DateTime Date, int Odometer)?)(x.Date, x.Mileage))
                .FirstOrDefault();
            return match;
        }

        /// <summary>Makes one repeating reminder with the web page's own save. Returns its id, or 0 with the reason.</summary>
        private (int Id, string Error) MakeReminder(int vehicleId, string name, GoalInterval every, DateTime dueDate, int dueOdometer)
        {
            var input = new ReminderRecordInput
            {
                VehicleId = vehicleId,
                Description = name,
                IsRecurring = true,
                Date = dueDate.ToShortDateString(),
                Mileage = Math.Max(0, dueOdometer)
            };
            GoalStarters.ApplyInterval(input, every);
            var before = _reminders.GetReminderRecordsByVehicleId(vehicleId).Select(x => x.Id).ToHashSet();
            var web = ActivatorUtilities.CreateInstance<VehicleController>(HttpContext.RequestServices);
            web.ControllerContext = ControllerContext;
            var result = web.SaveReminderRecordToVehicleId(input);
            if (result is JsonResult { Value: OperationResponseBase answer } && !answer.Success)
            {
                return (0, string.IsNullOrWhiteSpace(answer.Message) ? "The reminder could not be saved." : answer.Message);
            }
            var made = _reminders.GetReminderRecordsByVehicleId(vehicleId)
                .Where(x => !before.Contains(x.Id) && x.Description == name)
                .Select(x => x.Id).DefaultIfEmpty(0).Max();
            return made > 0 ? (made, string.Empty) : (0, "The reminder could not be saved.");
        }

        /// <summary>Reminders the goals on this vehicle already use, optionally leaving one goal out.</summary>
        private static HashSet<int> InUse(IEnumerable<ServiceGoal> goals, string? exceptGoalId = null) =>
            goals.Where(g => exceptGoalId == null || !string.Equals(g.Id, exceptGoalId, StringComparison.OrdinalIgnoreCase))
                .SelectMany(g => g.Items.Append(g.ParentReminderId)).ToHashSet();

        /// <summary>
        /// Makes a goal. Either names a new job (from a starter, or custom with "name" and "every"), or turns an
        /// existing repeating reminder into one ("parentReminderId"). Lines are existing reminders or new ones;
        /// leave "lines" out to take the starter's suggested lines.
        /// </summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.Edit })]
        [HttpPost]
        [Route("/api/app/vehicles/{vehicleId:int}/goals")]
        public IActionResult CreateGoal(int vehicleId, [FromBody] JsonElement body)
        {
            if (body.ValueKind != JsonValueKind.Object)
            {
                return Fail(400, "Send a JSON object.");
            }
            if (_vehicles.GetVehicleById(vehicleId) is not { Id: > 0 } vehicle)
            {
                return Fail(404, "There is no such vehicle.");
            }
            var unit = UnitFor(vehicle);
            var starterKey = Str(body, "starter");
            var starter = GoalStarters.Find(unit, starterKey);
            if (starterKey.Length > 0 && starter == null)
            {
                return Fail(400, $"There is no starter '{starterKey}'. See /api/app/vehicles/{vehicleId}/goals/starters.");
            }
            var kindText = Str(body, "kind");
            if (kindText.Length > 0 && !ServiceGoalKinds.IsKnown(kindText))
            {
                return Fail(400, "kind must be service or inspection.");
            }
            var kind = kindText.Length > 0 ? ServiceGoalKinds.Normalize(kindText) : starter?.Kind ?? ServiceGoalKinds.Service;
            if (!TryInterval(body, "every", out var every, out var error) || !TryLines(body, "lines", out var lineRequests, out error))
            {
                return Fail(400, error);
            }
            int parentId = body.TryGetProperty("parentReminderId", out var pr) && pr.ValueKind == JsonValueKind.Number && pr.TryGetInt32(out var p) ? p : 0;
            var reminders = _reminders.GetReminderRecordsByVehicleId(vehicleId).ToDictionary(x => x.Id);
            var taken = InUse(GoalFiles.Get(vehicleId));
            string name;
            if (parentId > 0)
            {
                if (!reminders.TryGetValue(parentId, out var existing))
                {
                    return Fail(400, "parentReminderId isn't a reminder of this vehicle.");
                }
                if (!existing.IsRecurring)
                {
                    return Fail(400, "That reminder doesn't repeat. Make it repeat first: a goal moves on to its next interval each time it's logged.");
                }
                if (taken.Contains(parentId))
                {
                    return Fail(409, "That reminder is already part of a goal.");
                }
                name = existing.Description;
                every ??= GoalStarters.IntervalOf(existing);
            }
            else
            {
                name = ServiceCatalog.Clean(Str(body, "name"));
                if (name.Length == 0 && starter != null && starter.Name.Length > 0)
                {
                    name = T(starter.Name);
                }
                if (name.Length == 0 || name.Length > MaxReminderName)
                {
                    return Fail(400, $"A goal needs a name of 1 to {MaxReminderName} characters (or a starter, or parentReminderId).");
                }
                every ??= starter?.Every.Copy();
                if (every == null || !every.IsValid)
                {
                    return Fail(400, "A new goal needs \"every\": a distance, a number of months, or both.");
                }
            }
            lineRequests ??= starter?.Lines.Where(l => l.Suggested).Select(l => new LineRequest { Name = T(l.Name), Every = l.Every?.Copy() }).ToList() ?? new List<LineRequest>();
            if (lineRequests.Count > MaxGoalLines)
            {
                return Fail(400, $"A goal can have at most {MaxGoalLines} lines.");
            }
            // Existing reminders used as lines: this car's, not the job itself, not in another goal, each once.
            var seen = new HashSet<int> { parentId };
            foreach (var line in lineRequests.Where(l => l.ReminderId > 0))
            {
                if (!reminders.ContainsKey(line.ReminderId))
                {
                    return Fail(400, $"Reminder {line.ReminderId} isn't a reminder of this vehicle.");
                }
                if (taken.Contains(line.ReminderId))
                {
                    return Fail(409, $"\"{reminders[line.ReminderId].Description}\" is already part of a goal.");
                }
                if (!seen.Add(line.ReminderId))
                {
                    return Fail(400, $"\"{reminders[line.ReminderId].Description}\" is listed twice.");
                }
            }

            // First due dates: from the last time each job was logged on this car, or from today.
            var records = _vehicleLogic.GetVehicleRecords(vehicleId);
            int odometer = _glovebox.GetLatestOdometer(records).Mileage;
            var today = DateTime.Today;
            DateTime parentDate;
            int parentOdometer;
            if (parentId > 0)
            {
                parentDate = reminders[parentId].Date;
                parentOdometer = reminders[parentId].Mileage;
            }
            else
            {
                (parentDate, parentOdometer) = GoalStarters.FirstDue(every!, today, odometer, LastDone(records, name));
                if (body.TryGetProperty("firstDue", out var fd) && fd.ValueKind == JsonValueKind.Object)
                {
                    if (fd.TryGetProperty("date", out var fdd) && fdd.ValueKind == JsonValueKind.String)
                    {
                        if (!TryDate(fdd.GetString(), out parentDate))
                        {
                            return Fail(400, "firstDue.date must be a date like 2027-03-01.");
                        }
                    }
                    if (fd.TryGetProperty("odometer", out var fdo) && fdo.ValueKind == JsonValueKind.Number)
                    {
                        if (!fdo.TryGetInt32(out parentOdometer) || parentOdometer < 0)
                        {
                            return Fail(400, "firstDue.odometer must be a whole number of zero or more.");
                        }
                    }
                }
            }

            var made = new List<int>();
            IActionResult Undo(string message)
            {
                // Reminders made by this request only; nothing that existed before is touched.
                foreach (var id in made)
                {
                    _reminders.DeleteReminderRecordById(id);
                }
                return Fail(400, message);
            }
            if (parentId == 0)
            {
                var (id, why) = MakeReminder(vehicleId, name, every!, parentDate, parentOdometer);
                if (id == 0)
                {
                    return Fail(why == "Access Denied" ? 403 : 400, why);
                }
                made.Add(id);
                parentId = id;
            }
            var lineIds = new List<int>();
            foreach (var line in lineRequests)
            {
                if (line.ReminderId > 0)
                {
                    lineIds.Add(line.ReminderId);
                    continue;
                }
                var lineEvery = line.Every ?? every!.Copy();
                bool sameSchedule = line.Every == null || (line.Every.Distance == every!.Distance && line.Every.Months == every.Months);
                var (date, due) = sameSchedule
                    ? (parentDate, parentOdometer)
                    : GoalStarters.FirstDue(lineEvery, today, odometer, LastDone(records, line.Name));
                var (id, why) = MakeReminder(vehicleId, line.Name, lineEvery, date, due);
                if (id == 0)
                {
                    return Undo($"\"{line.Name}\" couldn't be saved: {why}");
                }
                made.Add(id);
                lineIds.Add(id);
            }

            ServiceGoal? goal = null;
            string? conflict = GoalFiles.Change(vehicleId, goals =>
            {
                // Checked again inside the write, in case another request grouped the same reminders meanwhile.
                var nowTaken = InUse(goals);
                if (nowTaken.Contains(parentId) || lineIds.Any(nowTaken.Contains))
                {
                    return "Some of those reminders were just put into another goal.";
                }
                goal = new ServiceGoal
                {
                    Id = NewGoalId(),
                    Kind = kind,
                    Starter = starter?.Key ?? string.Empty,
                    ParentReminderId = parentId,
                    Items = lineIds,
                    CreatedUtc = DateTime.UtcNow,
                    CreatedBy = User.Identity?.Name ?? string.Empty
                };
                goals.Add(goal);
                return null;
            });
            if (conflict != null)
            {
                Undo(conflict);
                return Fail(409, conflict);
            }
            Response.StatusCode = 201;
            return Json(new { ok = true, goal = ShapeGoal(goal!, ViewFor(vehicleId)) }, Web);
        }

        /// <summary>
        /// Changes a goal: "kind", "lines" (the full list of existing reminder ids that belong to it; a reminder
        /// left out stays as an ordinary reminder) and "add" (new lines to make, like CreateGoal's lines).
        /// </summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.Edit })]
        [HttpPut]
        [Route("/api/app/vehicles/{vehicleId:int}/goals/{goalId}")]
        public IActionResult UpdateGoal(int vehicleId, string goalId, [FromBody] JsonElement body)
        {
            if (body.ValueKind != JsonValueKind.Object)
            {
                return Fail(400, "Send a JSON object.");
            }
            var current = GoalFiles.Get(vehicleId).FirstOrDefault(g => string.Equals(g.Id, goalId, StringComparison.OrdinalIgnoreCase));
            if (current == null)
            {
                return Fail(404, "This vehicle has no such goal.");
            }
            var kindText = Str(body, "kind");
            if (kindText.Length > 0 && !ServiceGoalKinds.IsKnown(kindText))
            {
                return Fail(400, "kind must be service or inspection.");
            }
            if (!TryLines(body, "lines", out var keep, out var error) || !TryLines(body, "add", out var add, out error))
            {
                return Fail(400, error);
            }
            if (keep != null && keep.Any(l => l.ReminderId == 0))
            {
                return Fail(400, "lines lists existing reminder ids; put new lines in \"add\".");
            }
            if (add != null && add.Any(l => l.ReminderId > 0))
            {
                return Fail(400, "add lists new lines by name; put existing reminders in \"lines\".");
            }
            var reminders = _reminders.GetReminderRecordsByVehicleId(vehicleId).ToDictionary(x => x.Id);
            if (!reminders.TryGetValue(current.ParentReminderId, out var parent))
            {
                return Fail(409, "This goal's own reminder was deleted. Delete the goal and make it again.");
            }
            var taken = InUse(GoalFiles.Get(vehicleId), current.Id);
            var keepIds = keep?.Select(l => l.ReminderId).ToList() ?? current.Items.Where(reminders.ContainsKey).ToList();
            foreach (var id in keepIds)
            {
                if (!reminders.ContainsKey(id) || id == current.ParentReminderId)
                {
                    return Fail(400, $"Reminder {id} can't be a line of this goal.");
                }
                if (taken.Contains(id))
                {
                    return Fail(409, $"\"{reminders[id].Description}\" is already part of another goal.");
                }
            }
            if (keepIds.Distinct().Count() != keepIds.Count)
            {
                return Fail(400, "A reminder is listed twice.");
            }
            if (keepIds.Count + (add?.Count ?? 0) > MaxGoalLines)
            {
                return Fail(400, $"A goal can have at most {MaxGoalLines} lines.");
            }
            var every = GoalStarters.IntervalOf(parent) ?? new GoalInterval { Months = 12 };
            var records = _vehicleLogic.GetVehicleRecords(vehicleId);
            int odometer = _glovebox.GetLatestOdometer(records).Mileage;
            var made = new List<int>();
            foreach (var line in add ?? new List<LineRequest>())
            {
                var lineEvery = line.Every ?? every.Copy();
                bool sameSchedule = line.Every == null || (line.Every.Distance == every.Distance && line.Every.Months == every.Months);
                var (date, due) = sameSchedule ? (parent.Date, parent.Mileage) : GoalStarters.FirstDue(lineEvery, DateTime.Today, odometer, LastDone(records, line.Name));
                var (id, why) = MakeReminder(vehicleId, line.Name, lineEvery, date, due);
                if (id == 0)
                {
                    made.ForEach(x => _reminders.DeleteReminderRecordById(x));
                    return Fail(why == "Access Denied" ? 403 : 400, $"\"{line.Name}\" couldn't be saved: {why}");
                }
                made.Add(id);
            }
            var newKind = kindText.Length > 0 ? ServiceGoalKinds.Normalize(kindText) : current.Kind;
            ServiceGoal? saved = null;
            var conflict = GoalFiles.Change(vehicleId, goals =>
            {
                var goal = goals.FirstOrDefault(g => string.Equals(g.Id, current.Id, StringComparison.OrdinalIgnoreCase));
                if (goal == null)
                {
                    return "This goal was just deleted.";
                }
                var others = InUse(goals, goal.Id);
                var items = keepIds.Concat(made).ToList();
                if (items.Any(others.Contains))
                {
                    return "Some of those reminders were just put into another goal.";
                }
                goal.Kind = newKind;
                goal.Items = items;
                saved = goal;
                return null;
            });
            if (conflict != null)
            {
                made.ForEach(x => _reminders.DeleteReminderRecordById(x));
                return Fail(409, conflict);
            }
            return Json(new { ok = true, goal = ShapeGoal(saved!, ViewFor(vehicleId)) }, Web);
        }

        /// <summary>
        /// Deletes a goal. Its reminders stay as ordinary reminders, unless ?reminders=delete, which also
        /// deletes them (that needs permission to delete, which a phone's token doesn't have).
        /// </summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.Edit })]
        [HttpDelete]
        [Route("/api/app/vehicles/{vehicleId:int}/goals/{goalId}")]
        public IActionResult DeleteGoal(int vehicleId, string goalId, string? reminders = null)
        {
            bool deleteReminders = string.Equals(reminders, "delete", StringComparison.OrdinalIgnoreCase);
            if (!string.IsNullOrEmpty(reminders) && !deleteReminders && !string.Equals(reminders, "keep", StringComparison.OrdinalIgnoreCase))
            {
                return Fail(400, "reminders must be keep or delete.");
            }
            var goal = GoalFiles.Get(vehicleId).FirstOrDefault(g => string.Equals(g.Id, goalId, StringComparison.OrdinalIgnoreCase));
            if (goal == null)
            {
                return Fail(404, "This vehicle has no such goal.");
            }
            if (deleteReminders && !May(vehicleId, HouseholdPermission.Delete))
            {
                return Fail(403, "Deleting reminders needs permission to delete. Delete the goal with reminders=keep, or ask the vehicle's owner.");
            }
            GoalFiles.Change(vehicleId, goals => goals.RemoveAll(g => string.Equals(g.Id, goal.Id, StringComparison.OrdinalIgnoreCase)));
            var notDeleted = new List<object>();
            if (deleteReminders)
            {
                var existing = _reminders.GetReminderRecordsByVehicleId(vehicleId).Select(x => x.Id).ToHashSet();
                foreach (var id in goal.Items.Append(goal.ParentReminderId).Where(existing.Contains))
                {
                    var outcome = Upstream(api => api.DeleteReminderRecord(id));
                    if (!outcome.Success)
                    {
                        notDeleted.Add(new { reminderId = id, error = outcome.Message });
                    }
                }
            }
            return Json(new { ok = true, notDeleted }, Web);
        }

        // ---------------------------------------------------------------------------------------------
        // Logging a goal
        // ---------------------------------------------------------------------------------------------

        /// <summary>
        /// Logs the job: one service record (named after the goal, with which lines were done in its notes),
        /// stored through upstream's API, then the goal's reminder and every line that was done move on to their
        /// next interval. Lines not done stay due. Send "lines" with the ids that were done; leave it out to take
        /// the lines that are due with the job (dueWithParent). Any service record field may be sent too
        /// (date, odometer, cost, notes, tags, files, extraFields); date and odometer default to today and the
        /// car's latest odometer, cost to 0.
        /// </summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.Edit })]
        [HttpPost]
        [Route("/api/app/vehicles/{vehicleId:int}/goals/{goalId}/done")]
        public IActionResult GoalDone(int vehicleId, string goalId, [FromBody(EmptyBodyBehavior = Microsoft.AspNetCore.Mvc.ModelBinding.EmptyBodyBehavior.Allow)] JsonElement body)
        {
            if (body.ValueKind != JsonValueKind.Object && body.ValueKind != JsonValueKind.Undefined)
            {
                return Fail(400, "Send a JSON object.");
            }
            var goal = GoalFiles.Get(vehicleId).FirstOrDefault(g => string.Equals(g.Id, goalId, StringComparison.OrdinalIgnoreCase));
            if (goal == null)
            {
                return Fail(404, "This vehicle has no such goal.");
            }
            var view = ViewFor(vehicleId);
            if (!view.Reminders.TryGetValue(goal.ParentReminderId, out var parent) || !view.ById.TryGetValue(parent.Id, out var parentDue))
            {
                return Fail(409, "This goal's own reminder was deleted. Delete the goal and make it again.");
            }
            var lineIds = goal.Items.Where(view.Reminders.ContainsKey).ToList();
            HashSet<int> done;
            if (body.ValueKind == JsonValueKind.Object && body.TryGetProperty("lines", out var sentLines) && sentLines.ValueKind != JsonValueKind.Null)
            {
                if (sentLines.ValueKind != JsonValueKind.Array || sentLines.EnumerateArray().Any(x => x.ValueKind != JsonValueKind.Number || !x.TryGetInt32(out _)))
                {
                    return Fail(400, "lines must be a list of the reminder ids that were done.");
                }
                done = sentLines.EnumerateArray().Select(x => x.GetInt32()).ToHashSet();
                var unknown = done.Where(id => !lineIds.Contains(id)).ToList();
                if (unknown.Count > 0)
                {
                    return Fail(400, $"Reminder {unknown[0]} isn't a line of this goal.");
                }
            }
            else
            {
                done = lineIds.Where(id => view.ById.TryGetValue(id, out var d) && GoalNesting.DueTogether(parentDue, d)).ToHashSet();
            }
            

            // The record, through the same typed path as POST /records/service.
            var record = body.ValueKind == JsonValueKind.Object ? JsonNode.Parse(body.GetRawText())!.AsObject() : new JsonObject();
            record.Remove("lines");
            record["description"] = parent.Description;
            if (!record.ContainsKey("date") || record["date"] == null)
            {
                record["date"] = D(DateTime.Today);
            }
            if (!record.ContainsKey("odometer") || record["odometer"] == null)
            {
                record["odometer"] = _glovebox.GetLatestOdometer(_vehicleLogic.GetVehicleRecords(vehicleId)).Mileage;
            }
            if (!record.ContainsKey("cost") || record["cost"] == null)
            {
                record["cost"] = 0;
            }
            var userNotes = record["notes"]?.GetValueKind() == JsonValueKind.String ? record["notes"]!.GetValue<string>().Trim() : string.Empty;
            // "Not done" lists only lines that were due with the job: one that isn't due for years wasn't skipped.
            var dueWith = lineIds.Where(id => view.ById.TryGetValue(id, out var d) && GoalNesting.DueTogether(parentDue, d)).ToHashSet();
            var checklist = GoalNesting.ChecklistNote(goal.Kind,
                lineIds.Where(done.Contains).Select(id => view.Reminders[id].Description),
                lineIds.Where(id => !done.Contains(id) && dueWith.Contains(id)).Select(id => view.Reminders[id].Description), T);
            record["notes"] = string.Join("\n\n", new[] { userNotes, checklist }.Where(x => x.Length > 0));
            TryKind("service", out var kind);
            using var document = JsonDocument.Parse(record.ToJsonString());
            if (!TryInput(kind, document.RootElement, null, out var input, out var error))
            {
                return Fail(400, error);
            }
            var before = kind.List(vehicleId).Select(kind.Id).ToHashSet();
            var outcome = Upstream(api => kind.Add!(api, vehicleId, input!));
            if (!outcome.Success)
            {
                return Fail(outcome.Status, outcome.Message);
            }
            int newId = outcome.RecordId ?? kind.List(vehicleId).Select(kind.Id).Where(x => !before.Contains(x)).DefaultIfEmpty(0).Max();

            // Then the reminders move on, counted from the work that was just logged.
            DateTime? workDate = TryDate(record["date"]?.ToString(), out var wd) ? wd : null;
            int? workOdometer = record["odometer"] is JsonValue ov && ov.TryGetValue<decimal>(out var odo) && odo > 0 ? (int)Math.Round(odo) : null;
            var web = ActivatorUtilities.CreateInstance<VehicleController>(HttpContext.RequestServices);
            web.ControllerContext = ControllerContext;
            var moved = new List<int>();
            var notMoved = new List<object>();
            foreach (var id in new[] { parent.Id }.Concat(lineIds.Where(done.Contains)))
            {
                var reminder = view.Reminders[id];
                if (!reminder.IsRecurring)
                {
                    notMoved.Add(new { reminderId = id, error = "It doesn't repeat; delete it if it's finished." });
                    continue;
                }
                var answer = web.PushbackRecurringReminderRecordWithChecks(id, workDate, workOdometer);
                if (answer.Success)
                {
                    moved.Add(id);
                }
                else
                {
                    notMoved.Add(new { reminderId = id, error = string.IsNullOrWhiteSpace(answer.Message) ? "It couldn't be moved on." : answer.Message });
                }
            }
            var saved = newId > 0 ? kind.Find(newId) : null;
            Response.StatusCode = 201;
            return Json(new
            {
                ok = true,
                record = saved == null ? null : Shape(kind, saved, null),
                moved,
                notMoved,
                goal = ShapeGoal(goal, ViewFor(vehicleId))
            }, Web);
        }

        // ---------------------------------------------------------------------------------------------
        // The shared list of service names
        // ---------------------------------------------------------------------------------------------

        private object ShapeCatalogEntry(ServiceCatalogEntry e) => new
        {
            /* what to show and to put in a description */
            name = e.BuiltIn ? T(e.Name) : e.Name,
            /* what to send back to remove it */
            key = e.Name,
            builtIn = e.BuiltIn,
            hidden = e.Hidden,
            canRemove = e.BuiltIn ? IsAdminUser : IsAdminUser || e.AddedBy == UserId
        };

        private object CatalogAnswer() => new
        {
            ok = true,
            /* admins may take built-in names off the list (and bring them back) */
            canManageBuiltIns = IsAdminUser,
            items = ServiceNames.List(includeHidden: IsAdminUser).Select(ShapeCatalogEntry)
        };

        [TypeFilter(typeof(APIKeyFilter))]
        [HttpGet]
        [Route("/api/app/catalog/services")]
        public IActionResult CatalogList() => Json(CatalogAnswer(), Web);

        /// <summary>Adds a name to the household's list (anyone who can edit), or brings back a hidden built-in (admins).</summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [HttpPost]
        [Route("/api/app/catalog/services")]
        public IActionResult CatalogAdd([FromBody] JsonElement body)
        {
            var name = body.ValueKind == JsonValueKind.Object ? Str(body, "name") : string.Empty;
            return CatalogResult(ServiceNames.Add(name, UserId, IsAdminUser), 201);
        }

        /// <summary>Removes a custom name (whoever added it, or an admin) or hides a built-in one (admins). ?name= is the entry's key.</summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [HttpDelete]
        [Route("/api/app/catalog/services")]
        public IActionResult CatalogRemove(string? name) => CatalogResult(ServiceNames.Remove(name ?? string.Empty, UserId, IsAdminUser), 200);

        private IActionResult CatalogResult(CatalogChange change, int okStatus)
        {
            switch (change)
            {
                case CatalogChange.Done:
                    Response.StatusCode = okStatus;
                    return Json(CatalogAnswer(), Web);
                case CatalogChange.AlreadyListed:
                    return Fail(409, "That name is already on the list.");
                case CatalogChange.NotListed:
                    return Fail(404, "That name isn't on the list.");
                case CatalogChange.NotAllowed:
                    return Fail(403, "Only an admin can change the built-in names, and only whoever added a name (or an admin) can remove it.");
                default:
                    return Fail(400, $"A name is 1 to {ServiceCatalog.MaxNameLength} characters, and the list holds at most {ServiceCatalog.MaxCustom} of your own.");
            }
        }

        /// <summary>What this car's description fields suggest: what was logged on it lately, then the shared list.</summary>
        [TypeFilter(typeof(APIKeyFilter))]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.View })]
        [HttpGet]
        [Route("/api/app/vehicles/{vehicleId:int}/suggestions")]
        public IActionResult Suggestions(int vehicleId)
        {
            if (_vehicles.GetVehicleById(vehicleId) is not { Id: > 0 })
            {
                return Fail(404, "There is no such vehicle.");
            }
            var recent = ServiceSuggestions.Recent(_vehicleLogic.GetVehicleRecords(vehicleId), _reminders.GetReminderRecordsByVehicleId(vehicleId));
            var catalog = ServiceNames.List().Select(e => e.BuiltIn ? T(e.Name) : e.Name).ToList();
            return Json(new { ok = true, recent, names = ServiceSuggestions.Merge(recent, catalog) }, Web);
        }
    }
}
