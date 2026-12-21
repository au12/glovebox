namespace CarCareTracker.Models
{
    /// <summary>
    /// A service goal: one repeating job (an oil change, a brake check, a state inspection, a major service)
    /// made of ordinary reminders. The main reminder carries the job's own schedule; each line (oil filter,
    /// spark plugs, horn) is another reminder with its own interval. Glovebox only keeps which reminders
    /// belong together, in data/goals; LubeLogger sees plain reminders and ignores the folder.
    /// </summary>
    public class ServiceGoal
    {
        /// <summary>Short random id, unique on the vehicle.</summary>
        public string Id { get; set; } = string.Empty;
        /// <summary>"service" or "inspection". It only changes the wording: lines not ticked are "not done" or "failed".</summary>
        public string Kind { get; set; } = ServiceGoalKinds.Service;
        /// <summary>The starter it was made from (oil, brakes, inspection, major), or empty.</summary>
        public string Starter { get; set; } = string.Empty;
        /// <summary>The reminder that carries the job's name and schedule.</summary>
        public int ParentReminderId { get; set; }
        /// <summary>The lines, in the order they were added.</summary>
        public List<int> Items { get; set; } = new List<int>();
        public DateTime CreatedUtc { get; set; }
        public string CreatedBy { get; set; } = string.Empty;
    }

    public static class ServiceGoalKinds
    {
        public const string Service = "service";
        public const string Inspection = "inspection";
        public static string Normalize(string? kind) =>
            string.Equals(kind?.Trim(), Inspection, StringComparison.OrdinalIgnoreCase) ? Inspection : Service;
        public static bool IsKnown(string? kind) =>
            string.Equals(kind?.Trim(), Inspection, StringComparison.OrdinalIgnoreCase) || string.Equals(kind?.Trim(), Service, StringComparison.OrdinalIgnoreCase);
    }

    /// <summary>What data/goals/vehicle-N.json holds.</summary>
    public class ServiceGoalFile
    {
        public int Version { get; set; } = 1;
        public List<ServiceGoal> Goals { get; set; } = new List<ServiceGoal>();
    }

    /// <summary>A built-in way to start a goal: its name, kind, schedule and suggested lines.</summary>
    public class GoalStarter
    {
        public string Key { get; set; } = string.Empty;
        public string Name { get; set; } = string.Empty;
        public string Kind { get; set; } = ServiceGoalKinds.Service;
        public string Help { get; set; } = string.Empty;
        public GoalInterval Every { get; set; } = new GoalInterval();
        public List<GoalStarterLine> Lines { get; set; } = new List<GoalStarterLine>();
    }

    public class GoalStarterLine
    {
        public string Name { get; set; } = string.Empty;
        /// <summary>Null: the same schedule as the job itself.</summary>
        public GoalInterval? Every { get; set; }
        /// <summary>Ticked in the "add a goal" form by default.</summary>
        public bool Suggested { get; set; } = true;
    }

    /// <summary>How often something repeats: by distance (or hours), by months, or both, whichever comes first.</summary>
    public class GoalInterval
    {
        /// <summary>Distance in the vehicle's own unit (miles, kilometres or hours). 0: not by distance.</summary>
        public int Distance { get; set; }
        /// <summary>0: not by date.</summary>
        public int Months { get; set; }
        public bool HasDistance => Distance > 0;
        public bool HasMonths => Months > 0;
        public bool IsValid => HasDistance || HasMonths;
        public ReminderMetric Metric => HasDistance && HasMonths ? ReminderMetric.Both : HasDistance ? ReminderMetric.Odometer : ReminderMetric.Date;
        public GoalInterval Copy() => new GoalInterval { Distance = Distance, Months = Months };
    }
}

namespace CarCareTracker.Models
{
    public class GoalEditorViewModel
    {
        public int VehicleId { get; set; }
        /// <summary>"mi", "km" or "h".</summary>
        public string Unit { get; set; } = "mi";
        /// <summary>Null when making a new goal.</summary>
        public ServiceGoal? Goal { get; set; }
        public List<GoalStarter> Starters { get; set; } = new List<GoalStarter>();
        public Dictionary<int, ReminderRecord> Reminders { get; set; } = new Dictionary<int, ReminderRecord>();
        /// <summary>This car's reminders that aren't part of any goal.</summary>
        public List<ReminderRecord> Available { get; set; } = new List<ReminderRecord>();
    }
}
