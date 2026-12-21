using CarCareTracker.Filter;
using CarCareTracker.Logic;
using CarCareTracker.Models;
using Microsoft.AspNetCore.Mvc;

namespace CarCareTracker.Controllers
{
    public partial class VehicleController
    {
        /// <summary>
        /// Glovebox: the "add a goal" / "edit a goal" dialog. Only the form: everything it saves goes through
        /// /api/app/vehicles/{id}/goals (AppApiController.Goals.cs), the same as the phone apps.
        /// </summary>
        [TypeFilter(typeof(CollaboratorFilter))]
        [HttpGet]
        public IActionResult GetGoalEditor(int vehicleId, string? goalId = null)
        {
            var vehicle = _dataAccess.GetVehicleById(vehicleId);
            var userConfig = _config.GetUserConfig(User);
            var goals = HttpContext.RequestServices.GetRequiredService<GoalStore>().Get(vehicleId);
            var reminders = _reminderRecordDataAccess.GetReminderRecordsByVehicleId(vehicleId);
            var goal = string.IsNullOrWhiteSpace(goalId) ? null : goals.FirstOrDefault(g => string.Equals(g.Id, goalId, StringComparison.OrdinalIgnoreCase));
            var inUse = goals.SelectMany(g => g.Items.Append(g.ParentReminderId)).ToHashSet();
            var unit = _gloveboxHelper.GetDistanceUnit(vehicle, userConfig);
            var model = new GoalEditorViewModel
            {
                VehicleId = vehicleId,
                Unit = unit,
                Goal = goal,
                Starters = GoalStarters.For(unit),
                Reminders = reminders.ToDictionary(x => x.Id),
                // Reminders that could join: this car's, not in any goal yet. Only repeating ones can be the job itself.
                Available = reminders.Where(x => !inUse.Contains(x.Id)).OrderBy(x => x.Description).ToList()
            };
            return PartialView("Goal/_GoalEditor", model);
        }
    }
}
