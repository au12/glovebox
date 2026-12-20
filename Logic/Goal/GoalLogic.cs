using CarCareTracker.External.Interfaces;
using CarCareTracker.Helper;
using CarCareTracker.Models;

namespace CarCareTracker.Logic
{
    public interface IGoalLogic
    {
        IReadOnlyList<GoalStarter> Starters();
        List<ServiceGoal> GetGoals(int vehicleId);
        ServiceGoal? GetGoal(int vehicleId, string goalId);
        (ServiceGoal? Goal, string? Error) Create(int vehicleId, CreateGoalRequest request, int currentOdometer, DateTime now, int userId, string userName);
        (ServiceGoal? Goal, string? Error) Update(int vehicleId, string goalId, UpdateGoalRequest request, int userId, string userName);
        string? Delete(int vehicleId, string goalId, int userId, string userName);
        /// <summary>
        /// Hides goal subitems that are not due sooner than their parent, and tags parents with
        /// <see cref="DueItem.GoalId"/> and nested descriptions for the garage and apps.
        /// </summary>
        List<DueItem> FilterDueItems(int vehicleId, List<DueItem> items);
        ReminderRecord? BuildReminder(int vehicleId, string description, ReminderMetric metric,
            ReminderMileageInterval mileageInterval, ReminderMonthInterval monthInterval,
            int customMileage, int customMonth, ReminderIntervalUnit customMonthUnit,
            bool fixedIntervals, DateTime dueDate, int dueOdometer);
        InspectionRecordInput BuildInspectionTemplate(int vehicleId, string description, List<string> pointDescriptions, List<int> reminderIds);
        ServiceRecordInput BuildServiceCompletion(ServiceGoal goal, ReminderRecord parent, List<ReminderRecord> doneItems, CompleteGoalRequest request);
        InspectionRecordInput BuildInspectionCompletion(ServiceGoal goal, ReminderRecord parent, List<ReminderRecord> allItems,
            HashSet<int> doneIds, HashSet<int> failedIds, CompleteGoalRequest request, InspectionRecordInput? template);
    }

    public class GoalLogic : IGoalLogic
    {
        private readonly GoalStore _store;
        private readonly IReminderRecordDataAccess _reminders;
        private readonly IInspectionRecordTemplateDataAccess _templates;
        private readonly IEventLogic _events;

        public GoalLogic(GoalStore store, IReminderRecordDataAccess reminders, IInspectionRecordTemplateDataAccess templates, IEventLogic events)
        {
            _store = store;
            _reminders = reminders;
            _templates = templates;
            _events = events;
        }

        public IReadOnlyList<GoalStarter> Starters() => BuiltInStarters;

        public List<ServiceGoal> GetGoals(int vehicleId) => _store.GetGoals(vehicleId);

        public ServiceGoal? GetGoal(int vehicleId, string goalId) => _store.GetGoal(vehicleId, goalId);

        public (ServiceGoal? Goal, string? Error) Create(int vehicleId, CreateGoalRequest request, int currentOdometer, DateTime now, int userId, string userName)
        {
            GoalStarter? starter = null;
            if (!string.IsNullOrWhiteSpace(request.Starter))
            {
                starter = BuiltInStarters.FirstOrDefault(s => string.Equals(s.Key, request.Starter, StringComparison.OrdinalIgnoreCase));
                if (starter == null)
                {
                    return (null, $"There is no starter '{request.Starter}'.");
                }
            }

            var description = FirstNonEmpty(request.Description, starter?.Description);
            if (string.IsNullOrWhiteSpace(description))
            {
                return (null, "A description is required.");
            }

            var kind = ParseKind(request.Kind) ?? starter?.Kind ?? ServiceGoalKind.Service;
            var metric = ParseMetric(request.Metric) ?? starter?.Metric ?? ReminderMetric.Both;
            var mileageInterval = ParseMileage(request.MileageInterval) ?? starter?.ReminderMileageInterval ?? ReminderMileageInterval.FiveThousandMiles;
            var monthInterval = ParseMonth(request.MonthInterval) ?? starter?.ReminderMonthInterval ?? ReminderMonthInterval.SixMonths;
            int customMileage = request.CustomMileageInterval ?? starter?.CustomMileageInterval ?? 0;
            int customMonth = request.CustomMonthInterval ?? starter?.CustomMonthInterval ?? 0;
            var customUnit = ParseUnit(request.CustomMonthIntervalUnit) ?? starter?.CustomMonthIntervalUnit ?? ReminderIntervalUnit.Months;

            var (dueDate, dueOdometer) = FirstDue(metric, mileageInterval, monthInterval, customMileage, customMonth, customUnit,
                request.DueDate, request.DueOdometer, currentOdometer, now);

            var parent = BuildReminder(vehicleId, description, metric, mileageInterval, monthInterval, customMileage, customMonth, customUnit,
                request.FixedIntervals, dueDate, dueOdometer);
            if (!_reminders.SaveReminderRecordToVehicle(parent))
            {
                return (null, "The reminder could not be stored.");
            }
            _events.PublishEvent(userId, WebHookPayload.FromReminderRecord(parent, "reminderrecord.add", userName));

            var goal = new ServiceGoal
            {
                Id = Guid.NewGuid().ToString("N"),
                ParentReminderId = parent.Id,
                Kind = kind,
                StarterKey = starter?.Key ?? "custom"
            };

            var itemDefs = request.Items;
            if (itemDefs == null && starter != null)
            {
                itemDefs = starter.Items.Select(i => new CreateGoalItemRequest
                {
                    Description = i.Description,
                    OwnSchedule = i.OwnSchedule,
                    Metric = i.Metric?.ToString(),
                    MileageInterval = i.ReminderMileageInterval?.ToString(),
                    MonthInterval = i.ReminderMonthInterval?.ToString(),
                    CustomMileageInterval = i.CustomMileageInterval > 0 ? i.CustomMileageInterval : null,
                    CustomMonthInterval = i.CustomMonthInterval > 0 ? i.CustomMonthInterval : null,
                    CustomMonthIntervalUnit = i.CustomMonthIntervalUnit.ToString()
                }).ToList();
            }

            if (itemDefs != null)
            {
                foreach (var def in itemDefs)
                {
                    var item = ResolveOrCreateItem(vehicleId, def, metric, mileageInterval, monthInterval, customMileage, customMonth, customUnit,
                        request.FixedIntervals, dueDate, dueOdometer, currentOdometer, parent.Id, userId, userName);
                    if (item.Error != null)
                    {
                        return (null, item.Error);
                    }
                    goal.Items.Add(item.Item!);
                }
            }

            if (kind == ServiceGoalKind.Inspection)
            {
                var points = goal.Items.Select(i => _reminders.GetReminderRecordById(i.ReminderId)?.Description ?? "").Where(d => d.Length > 0).ToList();
                if (points.Count == 0 && starter != null)
                {
                    points = starter.Items.Select(i => i.Description).ToList();
                }
                var template = BuildInspectionTemplate(vehicleId, description, points, goal.Items.Select(i => i.ReminderId).ToList());
                if (_templates.SaveInspectionReportTemplateToVehicle(template) && template.Id > 0)
                {
                    goal.InspectionTemplateId = template.Id;
                }
                else
                {
                    // LiteDB Upsert fills Id on the stored document; re-read if the input object was not updated.
                    var saved = _templates.GetInspectionRecordTemplatesByVehicleId(vehicleId)
                        .OrderByDescending(t => t.Id)
                        .FirstOrDefault(t => t.Description == description && t.ReminderRecordId.SequenceEqual(goal.Items.Select(i => i.ReminderId)));
                    if (saved != null)
                    {
                        goal.InspectionTemplateId = saved.Id;
                    }
                }
            }

            _store.UpsertGoal(vehicleId, goal);
            return (goal, null);
        }

        public (ServiceGoal? Goal, string? Error) Update(int vehicleId, string goalId, UpdateGoalRequest request, int userId, string userName)
        {
            var goal = _store.GetGoal(vehicleId, goalId);
            if (goal == null)
            {
                return (null, "This vehicle has no such goal.");
            }
            var parent = _reminders.GetReminderRecordById(goal.ParentReminderId);
            if (parent == null || parent.Id == default)
            {
                return (null, "The goal's reminder is missing.");
            }

            if (!string.IsNullOrWhiteSpace(request.Description))
            {
                parent.Description = request.Description.Trim();
            }
            if (ParseMetric(request.Metric) is { } metric)
            {
                parent.Metric = metric;
            }
            if (ParseMileage(request.MileageInterval) is { } miles)
            {
                parent.ReminderMileageInterval = miles;
            }
            if (ParseMonth(request.MonthInterval) is { } months)
            {
                parent.ReminderMonthInterval = months;
            }
            if (request.CustomMileageInterval.HasValue)
            {
                parent.CustomMileageInterval = request.CustomMileageInterval.Value;
            }
            if (request.CustomMonthInterval.HasValue)
            {
                parent.CustomMonthInterval = request.CustomMonthInterval.Value;
            }
            if (ParseUnit(request.CustomMonthIntervalUnit) is { } unit)
            {
                parent.CustomMonthIntervalUnit = unit;
            }
            if (request.FixedIntervals.HasValue)
            {
                parent.FixedIntervals = request.FixedIntervals.Value;
            }
            if (request.DueDate.HasValue)
            {
                parent.Date = request.DueDate.Value.Date;
            }
            if (request.DueOdometer.HasValue)
            {
                parent.Mileage = request.DueOdometer.Value;
            }
            parent.IsRecurring = true;
            _reminders.SaveReminderRecordToVehicle(parent);
            _events.PublishEvent(userId, WebHookPayload.FromReminderRecord(parent, "reminderrecord.update", userName));

            if (request.Items != null)
            {
                var keep = new HashSet<int>();
                var newItems = new List<ServiceGoalItem>();
                foreach (var def in request.Items)
                {
                    var resolved = ResolveOrCreateItem(vehicleId, def, parent.Metric, parent.ReminderMileageInterval, parent.ReminderMonthInterval,
                        parent.CustomMileageInterval, parent.CustomMonthInterval, parent.CustomMonthIntervalUnit,
                        parent.FixedIntervals, parent.Date, parent.Mileage, parent.Mileage, parent.Id, userId, userName);
                    if (resolved.Error != null)
                    {
                        return (null, resolved.Error);
                    }
                    newItems.Add(resolved.Item!);
                    keep.Add(resolved.Item!.ReminderId);
                }
                var previouslyUsed = _store.ReminderIdsInUse(vehicleId, goal.Id);
                foreach (var old in goal.Items)
                {
                    if (!keep.Contains(old.ReminderId) && !previouslyUsed.Contains(old.ReminderId) && old.ReminderId != goal.ParentReminderId)
                    {
                        _reminders.DeleteReminderRecordById(old.ReminderId);
                    }
                }
                goal.Items = newItems;
            }

            _store.UpsertGoal(vehicleId, goal);
            return (goal, null);
        }

        public string? Delete(int vehicleId, string goalId, int userId, string userName)
        {
            var goal = _store.GetGoal(vehicleId, goalId);
            if (goal == null)
            {
                return "This vehicle has no such goal.";
            }
            var stillUsed = _store.ReminderIdsInUse(vehicleId, goalId);
            var toDelete = new List<int> { goal.ParentReminderId };
            toDelete.AddRange(goal.Items.Select(i => i.ReminderId));
            foreach (var id in toDelete.Distinct())
            {
                if (!stillUsed.Contains(id))
                {
                    var existing = _reminders.GetReminderRecordById(id);
                    if (existing != null && existing.Id != default)
                    {
                        _reminders.DeleteReminderRecordById(id);
                        _events.PublishEvent(userId, WebHookPayload.FromReminderRecord(existing, "reminderrecord.delete", userName));
                    }
                }
            }
            if (goal.InspectionTemplateId > 0)
            {
                _templates.DeleteInspectionRecordTemplateById(goal.InspectionTemplateId);
            }
            _store.RemoveGoal(vehicleId, goalId);
            return null;
        }

        public List<DueItem> FilterDueItems(int vehicleId, List<DueItem> items)
        {
            var goals = _store.GetGoals(vehicleId);
            if (goals.Count == 0 || items.Count == 0)
            {
                return items;
            }
            var byId = items.ToDictionary(x => x.Id);
            var hidden = new HashSet<int>();
            foreach (var goal in goals)
            {
                if (!byId.TryGetValue(goal.ParentReminderId, out var parent))
                {
                    continue;
                }
                parent.GoalId = goal.Id;
                parent.GoalKind = goal.Kind.ToString().ToLowerInvariant();
                foreach (var item in goal.Items)
                {
                    if (!byId.TryGetValue(item.ReminderId, out var child))
                    {
                        continue;
                    }
                    // Same or later than the parent: nest under the parent. Sooner: keep its own row.
                    if (child.SortKey >= parent.SortKey)
                    {
                        hidden.Add(item.ReminderId);
                        parent.GoalItems.Add(new DueGoalItem { ReminderId = child.Id, Description = child.Description });
                    }
                }
            }
            if (hidden.Count == 0)
            {
                return items;
            }
            return items.Where(x => !hidden.Contains(x.Id)).ToList();
        }

        public ReminderRecord BuildReminder(int vehicleId, string description, ReminderMetric metric,
            ReminderMileageInterval mileageInterval, ReminderMonthInterval monthInterval,
            int customMileage, int customMonth, ReminderIntervalUnit customMonthUnit,
            bool fixedIntervals, DateTime dueDate, int dueOdometer)
        {
            return new ReminderRecord
            {
                VehicleId = vehicleId,
                Description = description.Trim(),
                Metric = metric,
                IsRecurring = true,
                FixedIntervals = fixedIntervals,
                ReminderMileageInterval = mileageInterval,
                ReminderMonthInterval = monthInterval,
                CustomMileageInterval = customMileage,
                CustomMonthInterval = customMonth,
                CustomMonthIntervalUnit = customMonthUnit,
                Date = dueDate.Date,
                Mileage = dueOdometer
            };
        }

        public InspectionRecordInput BuildInspectionTemplate(int vehicleId, string description, List<string> pointDescriptions, List<int> reminderIds)
        {
            return new InspectionRecordInput
            {
                VehicleId = vehicleId,
                Description = description,
                ReminderRecordId = reminderIds.ToList(),
                Fields = pointDescriptions.Select(d => new InspectionRecordTemplateField
                {
                    Description = d,
                    FieldType = InspectionFieldType.Radio,
                    HasNotes = true,
                    Options = new List<InspectionRecordTemplateFieldOption>
                    {
                        new() { Description = "Pass", IsFail = false },
                        new() { Description = "Fail", IsFail = true }
                    }
                }).ToList()
            };
        }

        public ServiceRecordInput BuildServiceCompletion(ServiceGoal goal, ReminderRecord parent, List<ReminderRecord> doneItems, CompleteGoalRequest request)
        {
            var date = request.Date?.Date ?? DateTime.Now.Date;
            var odometer = request.Odometer ?? parent.Mileage;
            var lines = doneItems.Select(i => i.Description).Where(d => !string.IsNullOrWhiteSpace(d)).ToList();
            var notes = string.IsNullOrWhiteSpace(request.Notes)
                ? (lines.Count > 0 ? string.Join("\n", lines.Select(l => $"- {l}")) : string.Empty)
                : request.Notes;
            var reminderIds = new List<int> { parent.Id };
            reminderIds.AddRange(doneItems.Select(i => i.Id));
            return new ServiceRecordInput
            {
                VehicleId = parent.VehicleId,
                Date = date.ToShortDateString(),
                Mileage = odometer,
                Description = parent.Description,
                Cost = request.Cost ?? 0,
                Notes = notes,
                ReminderRecordId = reminderIds.Distinct().ToList()
            };
        }

        public InspectionRecordInput BuildInspectionCompletion(ServiceGoal goal, ReminderRecord parent, List<ReminderRecord> allItems,
            HashSet<int> doneIds, HashSet<int> failedIds, CompleteGoalRequest request, InspectionRecordInput? template)
        {
            var date = request.Date?.Date ?? DateTime.Now.Date;
            var odometer = request.Odometer ?? parent.Mileage;
            var fields = new List<InspectionRecordTemplateField>();
            if (template?.Fields?.Count > 0)
            {
                foreach (var field in template.Fields)
                {
                    var match = allItems.FirstOrDefault(i => string.Equals(i.Description, field.Description, StringComparison.OrdinalIgnoreCase));
                    bool failed = match != null && failedIds.Contains(match.Id);
                    bool done = match != null && doneIds.Contains(match.Id);
                    var copy = new InspectionRecordTemplateField
                    {
                        Description = field.Description,
                        FieldType = field.FieldType,
                        HasNotes = field.HasNotes,
                        HasActionItem = field.HasActionItem,
                        ActionItemDescription = field.ActionItemDescription,
                        ActionItemType = field.ActionItemType,
                        ActionItemPriority = field.ActionItemPriority,
                        Options = field.Options.Select(o => new InspectionRecordTemplateFieldOption
                        {
                            Description = o.Description,
                            IsFail = o.IsFail,
                            IsSelected = failed ? o.IsFail : (done ? !o.IsFail : o.IsSelected)
                        }).ToList()
                    };
                    if (copy.Options.Count == 0)
                    {
                        copy.Options = new List<InspectionRecordTemplateFieldOption>
                        {
                            new() { Description = "Pass", IsFail = false, IsSelected = done && !failed },
                            new() { Description = "Fail", IsFail = true, IsSelected = failed }
                        };
                    }
                    fields.Add(copy);
                }
            }
            else
            {
                foreach (var item in allItems)
                {
                    bool failed = failedIds.Contains(item.Id);
                    bool done = doneIds.Contains(item.Id);
                    fields.Add(new InspectionRecordTemplateField
                    {
                        Description = item.Description,
                        FieldType = InspectionFieldType.Radio,
                        Options = new List<InspectionRecordTemplateFieldOption>
                        {
                            new() { Description = "Pass", IsFail = false, IsSelected = done && !failed },
                            new() { Description = "Fail", IsFail = true, IsSelected = failed }
                        }
                    });
                }
            }

            // Roll the parent and every passed line; leave failed lines due.
            var rollIds = new List<int> { parent.Id };
            rollIds.AddRange(doneIds);
            return new InspectionRecordInput
            {
                VehicleId = parent.VehicleId,
                Date = date.ToShortDateString(),
                Mileage = odometer,
                Description = parent.Description,
                Cost = request.Cost ?? 0,
                Fields = fields,
                ReminderRecordId = rollIds.Distinct().ToList(),
                Tags = template?.Tags ?? new List<string>()
            };
        }

        private (ServiceGoalItem? Item, string? Error) ResolveOrCreateItem(int vehicleId, CreateGoalItemRequest def,
            ReminderMetric parentMetric, ReminderMileageInterval parentMiles, ReminderMonthInterval parentMonths,
            int parentCustomMiles, int parentCustomMonths, ReminderIntervalUnit parentUnit,
            bool fixedIntervals, DateTime dueDate, int dueOdometer, int currentOdometer, int parentId, int userId, string userName)
        {
            if (def.ReminderId is int existingId and > 0)
            {
                var existing = _reminders.GetReminderRecordById(existingId);
                if (existing == null || existing.Id == default || existing.VehicleId != vehicleId)
                {
                    return (null, $"Reminder {existingId} was not found on this vehicle.");
                }
                return (new ServiceGoalItem { ReminderId = existing.Id, OwnSchedule = def.OwnSchedule }, null);
            }

            var description = (def.Description ?? string.Empty).Trim();
            if (string.IsNullOrWhiteSpace(description))
            {
                return (null, "Each line needs a description.");
            }

            // Prefer an existing reminder with the same description on this vehicle.
            var match = _reminders.GetReminderRecordsByVehicleId(vehicleId)
                .FirstOrDefault(r => r.Id != parentId && string.Equals(r.Description, description, StringComparison.OrdinalIgnoreCase));
            if (match != null)
            {
                if (!match.IsRecurring)
                {
                    match.IsRecurring = true;
                    _reminders.SaveReminderRecordToVehicle(match);
                }
                return (new ServiceGoalItem { ReminderId = match.Id, OwnSchedule = def.OwnSchedule }, null);
            }

            var metric = ParseMetric(def.Metric) ?? parentMetric;
            var miles = ParseMileage(def.MileageInterval) ?? parentMiles;
            var months = ParseMonth(def.MonthInterval) ?? parentMonths;
            int customMiles = def.CustomMileageInterval ?? parentCustomMiles;
            int customMonths = def.CustomMonthInterval ?? parentCustomMonths;
            var unit = ParseUnit(def.CustomMonthIntervalUnit) ?? parentUnit;
            var itemDueDate = dueDate;
            var itemDueOdometer = dueOdometer;
            if (def.OwnSchedule && (def.Metric != null || def.MileageInterval != null || def.MonthInterval != null))
            {
                // Own-schedule lines (e.g. brakes inside a state inspection) get their own first due point.
                (itemDueDate, itemDueOdometer) = FirstDue(metric, miles, months, customMiles, customMonths, unit,
                    null, null, currentOdometer, DateTime.Now);
            }
            var reminder = BuildReminder(vehicleId, description, metric, miles, months, customMiles, customMonths, unit,
                fixedIntervals, itemDueDate, itemDueOdometer);
            if (!_reminders.SaveReminderRecordToVehicle(reminder))
            {
                return (null, "A line's reminder could not be stored.");
            }
            _events.PublishEvent(userId, WebHookPayload.FromReminderRecord(reminder, "reminderrecord.add", userName));
            return (new ServiceGoalItem { ReminderId = reminder.Id, OwnSchedule = def.OwnSchedule }, null);
        }

        private static (DateTime DueDate, int DueOdometer) FirstDue(ReminderMetric metric,
            ReminderMileageInterval mileageInterval, ReminderMonthInterval monthInterval,
            int customMileage, int customMonth, ReminderIntervalUnit customUnit,
            DateTime? requestedDate, int? requestedOdometer, int currentOdometer, DateTime now)
        {
            DateTime dueDate = requestedDate?.Date ?? now.Date;
            int dueOdometer = requestedOdometer ?? currentOdometer;

            if (!requestedDate.HasValue && (metric == ReminderMetric.Date || metric == ReminderMetric.Both))
            {
                if (monthInterval != ReminderMonthInterval.Other)
                {
                    dueDate = now.Date.AddMonths((int)monthInterval);
                }
                else if (customUnit == ReminderIntervalUnit.Days)
                {
                    dueDate = now.Date.AddDays(customMonth);
                }
                else
                {
                    dueDate = now.Date.AddMonths(Math.Max(1, customMonth));
                }
            }

            if (!requestedOdometer.HasValue && (metric == ReminderMetric.Odometer || metric == ReminderMetric.Both))
            {
                int interval = mileageInterval != ReminderMileageInterval.Other ? (int)mileageInterval : Math.Max(1, customMileage);
                if (interval == 100000 && currentOdometer > 0)
                {
                    // Next 100,000 boundary from the current reading.
                    dueOdometer = ((currentOdometer / 100000) + 1) * 100000;
                }
                else
                {
                    dueOdometer = currentOdometer + interval;
                }
            }

            return (dueDate, dueOdometer);
        }

        private static string? FirstNonEmpty(params string?[] values) =>
            values.FirstOrDefault(v => !string.IsNullOrWhiteSpace(v))?.Trim();

        private static ServiceGoalKind? ParseKind(string? value) =>
            Enum.TryParse<ServiceGoalKind>(value, true, out var kind) ? kind : null;

        private static ReminderMetric? ParseMetric(string? value) =>
            Enum.TryParse<ReminderMetric>(value, true, out var metric) ? metric : null;

        private static ReminderMileageInterval? ParseMileage(string? value) =>
            Enum.TryParse<ReminderMileageInterval>(value, true, out var miles) ? miles : null;

        private static ReminderMonthInterval? ParseMonth(string? value) =>
            Enum.TryParse<ReminderMonthInterval>(value, true, out var months) ? months : null;

        private static ReminderIntervalUnit? ParseUnit(string? value) =>
            Enum.TryParse<ReminderIntervalUnit>(value, true, out var unit) ? unit : null;

        private static readonly List<GoalStarter> BuiltInStarters = new()
        {
            new GoalStarter
            {
                Key = "oil",
                Description = "Oil change",
                Kind = ServiceGoalKind.Service,
                Metric = ReminderMetric.Both,
                ReminderMileageInterval = ReminderMileageInterval.FiveThousandMiles,
                ReminderMonthInterval = ReminderMonthInterval.SixMonths
            },
            new GoalStarter
            {
                Key = "brakes",
                Description = "Brakes",
                Kind = ServiceGoalKind.Service,
                Metric = ReminderMetric.Both,
                ReminderMileageInterval = ReminderMileageInterval.FifteenThousandMiles,
                ReminderMonthInterval = ReminderMonthInterval.OneYear
            },
            new GoalStarter
            {
                Key = "state-inspection",
                Description = "State inspection",
                Kind = ServiceGoalKind.Inspection,
                Metric = ReminderMetric.Date,
                ReminderMileageInterval = ReminderMileageInterval.Other,
                ReminderMonthInterval = ReminderMonthInterval.OneYear,
                Items = new List<GoalStarterItem>
                {
                    new()
                    {
                        Description = "Brakes",
                        OwnSchedule = true,
                        Metric = ReminderMetric.Both,
                        ReminderMileageInterval = ReminderMileageInterval.FifteenThousandMiles,
                        ReminderMonthInterval = ReminderMonthInterval.OneYear
                    },
                    new() { Description = "Lights" },
                    new() { Description = "Tires" },
                    new() { Description = "Steering" },
                    new() { Description = "Exhaust" },
                    new() { Description = "Windshield" }
                }
            },
            new GoalStarter
            {
                Key = "100k",
                Description = "100,000-mile service",
                Kind = ServiceGoalKind.Service,
                Metric = ReminderMetric.Odometer,
                ReminderMileageInterval = ReminderMileageInterval.OneHundredThousandMiles,
                ReminderMonthInterval = ReminderMonthInterval.Other,
                Items = new List<GoalStarterItem>
                {
                    new() { Description = "Spark plugs" },
                    new() { Description = "Engine air filter" },
                    new() { Description = "Cabin filter" },
                    new() { Description = "Coolant" },
                    new() { Description = "Transmission fluid" },
                    new() { Description = "Brake fluid" },
                    new() { Description = "Serpentine belt" }
                }
            },
            new GoalStarter
            {
                Key = "custom",
                Description = "Custom",
                Kind = ServiceGoalKind.Service,
                Metric = ReminderMetric.Both,
                ReminderMileageInterval = ReminderMileageInterval.FiveThousandMiles,
                ReminderMonthInterval = ReminderMonthInterval.SixMonths
            }
        };
    }
}
