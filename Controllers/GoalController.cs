using System.Globalization;
using System.Security.Claims;
using System.Text.Json;
using CarCareTracker.External.Interfaces;
using CarCareTracker.Filter;
using CarCareTracker.Helper;
using CarCareTracker.Logic;
using CarCareTracker.Models;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;

namespace CarCareTracker.Controllers
{
    /// <summary>
    /// Repeating service goals: oil changes, brakes, state inspection points, a 100,000-mile service and
    /// its lines. Schedules live on ordinary LubeLogger reminders; this controller only groups them and
    /// completes them through the existing service and inspection saves. Glovebox's own; upstream has no
    /// /api/app/goals.
    /// </summary>
    [Authorize]
    [AppApiAnswers]
    public class GoalController : Controller
    {
        private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web);
        private const string IsoDate = "yyyy-MM-dd";

        private readonly IGoalLogic _goals;
        private readonly IReminderRecordDataAccess _reminders;
        private readonly IInspectionRecordTemplateDataAccess _templates;
        private readonly IVehicleLogic _vehicleLogic;

        public GoalController(IGoalLogic goals, IReminderRecordDataAccess reminders, IInspectionRecordTemplateDataAccess templates,
            IVehicleLogic vehicleLogic)
        {
            _goals = goals;
            _reminders = reminders;
            _templates = templates;
            _vehicleLogic = vehicleLogic;
        }

        private int UserId => int.Parse(User.FindFirstValue(ClaimTypes.NameIdentifier) ?? "-1");
        private string UserName => User.Identity?.Name ?? string.Empty;

        /// <summary>Built-in starters (oil, brakes, state inspection, 100k, custom).</summary>
        [HttpGet]
        [Route("/api/app/goals/starters")]
        public IActionResult Starters()
        {
            return Json(new
            {
                ok = true,
                starters = _goals.Starters().Select(ShapeStarter)
            }, Web);
        }

        [TypeFilter(typeof(APIKeyFilter))]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.View })]
        [HttpGet]
        [Route("/api/app/vehicles/{vehicleId:int}/goals")]
        public IActionResult List(int vehicleId)
        {
            return Json(new { ok = true, goals = _goals.GetGoals(vehicleId).Select(g => Shape(vehicleId, g)) }, Web);
        }

        [TypeFilter(typeof(APIKeyFilter))]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.View })]
        [HttpGet]
        [Route("/api/app/vehicles/{vehicleId:int}/goals/{goalId}")]
        public IActionResult Get(int vehicleId, string goalId)
        {
            var goal = _goals.GetGoal(vehicleId, goalId);
            if (goal == null)
            {
                return Fail(404, "This vehicle has no such goal.");
            }
            return Json(new { ok = true, goal = Shape(vehicleId, goal) }, Web);
        }

        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.Edit })]
        [HttpPost]
        [Route("/api/app/vehicles/{vehicleId:int}/goals")]
        public IActionResult Create(int vehicleId, [FromBody] CreateGoalRequest? body)
        {
            body ??= new CreateGoalRequest();
            if (string.IsNullOrWhiteSpace(body.Starter) && string.IsNullOrWhiteSpace(body.Description))
            {
                return Fail(400, "Send a starter key or a description.");
            }
            if (string.Equals(body.Starter, "custom", StringComparison.OrdinalIgnoreCase) && string.IsNullOrWhiteSpace(body.Description))
            {
                return Fail(400, "A custom goal needs a description.");
            }
            int odometer = _vehicleLogic.GetMaxMileage(vehicleId);
            var (goal, error) = _goals.Create(vehicleId, body, odometer, DateTime.Now, UserId, UserName);
            if (error != null || goal == null)
            {
                return Fail(400, error ?? "The goal could not be created.");
            }
            Response.StatusCode = 201;
            return Json(new { ok = true, goal = Shape(vehicleId, goal) }, Web);
        }

        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.Edit })]
        [HttpPut]
        [Route("/api/app/vehicles/{vehicleId:int}/goals/{goalId}")]
        public IActionResult Update(int vehicleId, string goalId, [FromBody] UpdateGoalRequest? body)
        {
            body ??= new UpdateGoalRequest();
            var (goal, error) = _goals.Update(vehicleId, goalId, body, UserId, UserName);
            if (error != null || goal == null)
            {
                return Fail(error != null && error.Contains("no such", StringComparison.OrdinalIgnoreCase) ? 404 : 400, error ?? "The goal could not be updated.");
            }
            return Json(new { ok = true, goal = Shape(vehicleId, goal) }, Web);
        }

        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Delete })]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.Delete })]
        [HttpDelete]
        [Route("/api/app/vehicles/{vehicleId:int}/goals/{goalId}")]
        public IActionResult Delete(int vehicleId, string goalId)
        {
            var error = _goals.Delete(vehicleId, goalId, UserId, UserName);
            if (error != null)
            {
                return Fail(404, error);
            }
            return Json(new { ok = true }, Web);
        }

        /// <summary>
        /// Completes a goal: writes a service or inspection record through the existing save path, and
        /// rolls only the parent plus the lines that were done. Failed inspection points stay due.
        /// </summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.Edit })]
        [HttpPost]
        [Route("/api/app/vehicles/{vehicleId:int}/goals/{goalId}/done")]
        public IActionResult Done(int vehicleId, string goalId, [FromBody(EmptyBodyBehavior = Microsoft.AspNetCore.Mvc.ModelBinding.EmptyBodyBehavior.Allow)] CompleteGoalRequest? body)
        {
            body ??= new CompleteGoalRequest();
            var goal = _goals.GetGoal(vehicleId, goalId);
            if (goal == null)
            {
                return Fail(404, "This vehicle has no such goal.");
            }
            var parent = _reminders.GetReminderRecordById(goal.ParentReminderId);
            if (parent == null || parent.Id == default || parent.VehicleId != vehicleId)
            {
                return Fail(404, "The goal's reminder is missing.");
            }

            var allItems = goal.Items
                .Select(i => _reminders.GetReminderRecordById(i.ReminderId))
                .Where(r => r != null && r.Id != default)
                .Cast<ReminderRecord>()
                .ToList();

            var doneIds = new HashSet<int>(body.DoneItemIds ?? allItems.Select(i => i.Id));
            var failedIds = new HashSet<int>(body.FailedItemIds ?? Array.Empty<int>());
            doneIds.ExceptWith(failedIds);
            // Only roll lines that belong to this goal.
            var itemIds = allItems.Select(i => i.Id).ToHashSet();
            doneIds.IntersectWith(itemIds);
            failedIds.IntersectWith(itemIds);

            var doneItems = allItems.Where(i => doneIds.Contains(i.Id)).ToList();
            var web = ActivatorUtilities.CreateInstance<VehicleController>(HttpContext.RequestServices);
            web.ControllerContext = ControllerContext;

            if (goal.Kind == ServiceGoalKind.Inspection)
            {
                InspectionRecordInput? template = goal.InspectionTemplateId > 0
                    ? _templates.GetInspectionRecordTemplateById(goal.InspectionTemplateId)
                    : null;
                var input = _goals.BuildInspectionCompletion(goal, parent, allItems, doneIds, failedIds, body, template);
                var result = web.SaveInspectionRecordToVehicleId(input);
                if (result is JsonResult { Value: OperationResponseBase answer } && !answer.Success)
                {
                    return Fail(answer.Message == "Access Denied" ? 403 : 400, string.IsNullOrWhiteSpace(answer.Message) ? "The inspection could not be saved." : answer.Message);
                }
            }
            else
            {
                var input = _goals.BuildServiceCompletion(goal, parent, doneItems, body);
                // A goal with no lines still rolls the parent.
                if (allItems.Count == 0 && !input.ReminderRecordId.Contains(parent.Id))
                {
                    input.ReminderRecordId.Add(parent.Id);
                }
                var result = web.SaveServiceRecordToVehicleId(input);
                if (result is JsonResult { Value: OperationResponseBase answer } && !answer.Success)
                {
                    return Fail(answer.Message == "Access Denied" ? 403 : 400, string.IsNullOrWhiteSpace(answer.Message) ? "The service could not be saved." : answer.Message);
                }
            }

            return Json(new { ok = true, goal = Shape(vehicleId, goal) }, Web);
        }

        private object Shape(int vehicleId, ServiceGoal goal)
        {
            var parent = _reminders.GetReminderRecordById(goal.ParentReminderId);
            var items = goal.Items.Select(i =>
            {
                var reminder = _reminders.GetReminderRecordById(i.ReminderId);
                return new
                {
                    reminderId = i.ReminderId,
                    description = reminder?.Description ?? string.Empty,
                    ownSchedule = i.OwnSchedule,
                    metric = reminder?.Metric.ToString(),
                    dueDate = reminder != null && (reminder.Metric == ReminderMetric.Date || reminder.Metric == ReminderMetric.Both)
                        ? reminder.Date.ToString(IsoDate, CultureInfo.InvariantCulture) : null,
                    dueOdometer = reminder != null && (reminder.Metric == ReminderMetric.Odometer || reminder.Metric == ReminderMetric.Both)
                        ? (int?)reminder.Mileage : null,
                    isRecurring = reminder?.IsRecurring ?? false,
                    mileageInterval = reminder?.ReminderMileageInterval.ToString(),
                    monthInterval = reminder?.ReminderMonthInterval.ToString()
                };
            }).ToList();
            return new
            {
                id = goal.Id,
                vehicleId,
                kind = goal.Kind.ToString().ToLowerInvariant(),
                starter = goal.StarterKey,
                inspectionTemplateId = goal.InspectionTemplateId > 0 ? goal.InspectionTemplateId : (int?)null,
                parentReminderId = goal.ParentReminderId,
                description = parent?.Description ?? string.Empty,
                metric = parent?.Metric.ToString(),
                dueDate = parent != null && (parent.Metric == ReminderMetric.Date || parent.Metric == ReminderMetric.Both)
                    ? parent.Date.ToString(IsoDate, CultureInfo.InvariantCulture) : null,
                dueOdometer = parent != null && (parent.Metric == ReminderMetric.Odometer || parent.Metric == ReminderMetric.Both)
                    ? (int?)parent.Mileage : null,
                isRecurring = parent?.IsRecurring ?? false,
                fixedIntervals = parent?.FixedIntervals ?? false,
                mileageInterval = parent?.ReminderMileageInterval.ToString(),
                monthInterval = parent?.ReminderMonthInterval.ToString(),
                customMileageInterval = parent?.CustomMileageInterval,
                customMonthInterval = parent?.CustomMonthInterval,
                customMonthIntervalUnit = parent?.CustomMonthIntervalUnit.ToString(),
                items
            };
        }

        private static object ShapeStarter(GoalStarter starter) => new
        {
            key = starter.Key,
            description = starter.Description,
            kind = starter.Kind.ToString().ToLowerInvariant(),
            metric = starter.Metric.ToString(),
            mileageInterval = starter.ReminderMileageInterval.ToString(),
            monthInterval = starter.ReminderMonthInterval.ToString(),
            items = starter.Items.Select(i => new
            {
                description = i.Description,
                ownSchedule = i.OwnSchedule
            })
        };

        private IActionResult Fail(int status, string error)
        {
            Response.StatusCode = status;
            return Json(new { ok = false, error }, Web);
        }
    }
}
