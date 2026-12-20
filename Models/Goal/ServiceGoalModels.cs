namespace CarCareTracker.Models
{
    /// <summary>What finishing a goal writes: a service log, or an inspection with pass/fail lines.</summary>
    public enum ServiceGoalKind
    {
        Service = 0,
        Inspection = 1
    }

    /// <summary>The goals file for one vehicle: <c>data/goals/{vehicleId}.json</c>.</summary>
    public class ServiceGoalFile
    {
        public List<ServiceGoal> Goals { get; set; } = new();
    }

    /// <summary>
    /// A repeating service goal. The schedule lives on ordinary reminder rows; this only groups them
    /// so Glovebox can complete them together. LubeLogger ignores the file.
    /// </summary>
    public class ServiceGoal
    {
        public string Id { get; set; } = string.Empty;
        public int ParentReminderId { get; set; }
        public ServiceGoalKind Kind { get; set; } = ServiceGoalKind.Service;
        /// <summary>Inspection template created for state-inspection starters; 0 when unused.</summary>
        public int InspectionTemplateId { get; set; }
        public string StarterKey { get; set; } = string.Empty;
        public List<ServiceGoalItem> Items { get; set; } = new();
    }

    public class ServiceGoalItem
    {
        public int ReminderId { get; set; }
        /// <summary>
        /// When true, this line keeps its own interval and can become due before the parent
        /// (for example brakes inside a state inspection).
        /// </summary>
        public bool OwnSchedule { get; set; }
    }

    /// <summary>A built-in starter offered when adding a goal.</summary>
    public class GoalStarter
    {
        public string Key { get; set; } = string.Empty;
        public string Description { get; set; } = string.Empty;
        public ServiceGoalKind Kind { get; set; } = ServiceGoalKind.Service;
        public ReminderMetric Metric { get; set; } = ReminderMetric.Both;
        public ReminderMileageInterval ReminderMileageInterval { get; set; } = ReminderMileageInterval.FiveThousandMiles;
        public ReminderMonthInterval ReminderMonthInterval { get; set; } = ReminderMonthInterval.SixMonths;
        public int CustomMileageInterval { get; set; }
        public int CustomMonthInterval { get; set; }
        public ReminderIntervalUnit CustomMonthIntervalUnit { get; set; } = ReminderIntervalUnit.Months;
        public List<GoalStarterItem> Items { get; set; } = new();
    }

    public class GoalStarterItem
    {
        public string Description { get; set; } = string.Empty;
        public bool OwnSchedule { get; set; }
        public ReminderMetric? Metric { get; set; }
        public ReminderMileageInterval? ReminderMileageInterval { get; set; }
        public ReminderMonthInterval? ReminderMonthInterval { get; set; }
        public int CustomMileageInterval { get; set; }
        public int CustomMonthInterval { get; set; }
        public ReminderIntervalUnit CustomMonthIntervalUnit { get; set; } = ReminderIntervalUnit.Months;
    }

    /// <summary>Body for creating a goal from a starter or a custom definition.</summary>
    public class CreateGoalRequest
    {
        public string? Starter { get; set; }
        public string? Description { get; set; }
        public string? Kind { get; set; }
        public string? Metric { get; set; }
        public string? MileageInterval { get; set; }
        public string? MonthInterval { get; set; }
        public int? CustomMileageInterval { get; set; }
        public int? CustomMonthInterval { get; set; }
        public string? CustomMonthIntervalUnit { get; set; }
        public bool FixedIntervals { get; set; }
        public DateTime? DueDate { get; set; }
        public int? DueOdometer { get; set; }
        public List<CreateGoalItemRequest>? Items { get; set; }
    }

    public class CreateGoalItemRequest
    {
        public string Description { get; set; } = string.Empty;
        public bool OwnSchedule { get; set; }
        public string? Metric { get; set; }
        public string? MileageInterval { get; set; }
        public string? MonthInterval { get; set; }
        public int? CustomMileageInterval { get; set; }
        public int? CustomMonthInterval { get; set; }
        public string? CustomMonthIntervalUnit { get; set; }
        /// <summary>Reuse an existing reminder instead of creating one.</summary>
        public int? ReminderId { get; set; }
    }

    /// <summary>Body for editing a goal's schedule or lines.</summary>
    public class UpdateGoalRequest
    {
        public string? Description { get; set; }
        public string? Metric { get; set; }
        public string? MileageInterval { get; set; }
        public string? MonthInterval { get; set; }
        public int? CustomMileageInterval { get; set; }
        public int? CustomMonthInterval { get; set; }
        public string? CustomMonthIntervalUnit { get; set; }
        public bool? FixedIntervals { get; set; }
        public DateTime? DueDate { get; set; }
        public int? DueOdometer { get; set; }
        public List<CreateGoalItemRequest>? Items { get; set; }
    }

    /// <summary>Body for completing a goal.</summary>
    public class CompleteGoalRequest
    {
        public DateTime? Date { get; set; }
        public int? Odometer { get; set; }
        public decimal? Cost { get; set; }
        /// <summary>Reminder ids of lines that were done (passed). Failed inspection points are left out.</summary>
        public List<int>? DoneItemIds { get; set; }
        /// <summary>Reminder ids of lines that failed (inspection only); stay due.</summary>
        public List<int>? FailedItemIds { get; set; }
        public string? Notes { get; set; }
    }
}
