using CarCareTracker.External.Interfaces;
using CarCareTracker.Logic;
using CarCareTracker.Models;

static void Check(bool condition, string message)
{
    if (!condition) throw new InvalidOperationException(message);
}

var root = Path.Combine(Path.GetTempPath(), "glovebox-goal-regression-" + Guid.NewGuid().ToString("N"));
Directory.CreateDirectory(root);
try
{
    var store = new GoalStore(root);
    var reminders = new MemoryReminders();
    var templates = new MemoryTemplates();
    var events = new NoopEvents();
    var logic = new GoalLogic(store, reminders, templates, events);
    const int vehicleId = 1;
    const int odometer = 42000;
    var now = new DateTime(2026, 6, 1);

    // --- every starter creates a recurring parent reminder ---
    foreach (var starter in logic.Starters().Where(s => s.Key != "custom"))
    {
        var (goal, error) = logic.Create(vehicleId, new CreateGoalRequest { Starter = starter.Key }, odometer, now, 1, "test");
        Check(error == null && goal != null, $"Starter {starter.Key} failed: {error}");
        var parent = reminders.GetReminderRecordById(goal!.ParentReminderId);
        Check(parent != null && parent.IsRecurring, $"Starter {starter.Key} did not create a recurring parent");
        Check(goal.Items.Count == starter.Items.Count, $"Starter {starter.Key} item count {goal.Items.Count} != {starter.Items.Count}");
        if (starter.Kind == ServiceGoalKind.Inspection)
        {
            Check(goal.InspectionTemplateId > 0, "State inspection did not create a template");
            Check(templates.GetInspectionRecordTemplateById(goal.InspectionTemplateId).Fields.Count == starter.Items.Count,
                "Inspection template field count");
        }
    }

    // --- due filter nests lines that share the parent's due point ---
    store.SaveGoals(2, new List<ServiceGoal>()); // clear unrelated
    reminders.Clear();
    templates.Clear();
    var oil = logic.Create(2, new CreateGoalRequest { Starter = "oil" }, 10000, now, 1, "test").Goal!;
    var hundred = logic.Create(2, new CreateGoalRequest { Starter = "100k" }, 95000, now, 1, "test").Goal!;
    var inspection = logic.Create(2, new CreateGoalRequest { Starter = "state-inspection" }, 10000, now, 1, "test").Goal!;

    var allReminders = reminders.GetReminderRecordsByVehicleId(2);
    var due = allReminders.Select(r => new DueItem
    {
        Id = r.Id,
        VehicleId = 2,
        Description = r.Description,
        Date = r.Date,
        Mileage = r.Mileage,
        UserMetric = r.Metric,
        Metric = r.Metric,
        IsRecurring = r.IsRecurring,
        Urgency = ReminderUrgency.NotUrgent,
        DueDays = (r.Date.Date - now.Date).Days,
        DueMileage = r.Mileage - 10000,
        EstimatedDays = (r.Date.Date - now.Date).Days,
        SortKey = 4_000_000d + (r.Date.Date - now.Date).Days
    }).OrderBy(x => x.SortKey).ThenBy(x => x.Description).ToList();

    // Make the 100k parent and its lines share a sort key so they nest.
    var hundredParent = due.First(d => d.Id == hundred.ParentReminderId);
    foreach (var item in hundred.Items)
    {
        var row = due.First(d => d.Id == item.ReminderId);
        row.SortKey = hundredParent.SortKey;
        row.EstimatedDays = hundredParent.EstimatedDays;
    }
    // Brakes inside the inspection are due sooner.
    var brakes = due.First(d => d.Id == inspection.Items.First(i => i.OwnSchedule).ReminderId);
    brakes.SortKey = 1_000_000;
    brakes.EstimatedDays = 10;
    brakes.Urgency = ReminderUrgency.Urgent;

    var filtered = logic.FilterDueItems(2, due);
    Check(filtered.Any(d => d.Id == oil.ParentReminderId && d.GoalId == oil.Id), "Oil goal missing from filtered due list");
    Check(filtered.Any(d => d.Id == hundred.ParentReminderId && d.GoalId == hundred.Id), "100k parent missing");
    Check(filtered.First(d => d.Id == hundred.ParentReminderId).GoalItems.Count == hundred.Items.Count,
        "100k lines should nest under the parent");
    foreach (var item in hundred.Items)
    {
        Check(!filtered.Any(d => d.Id == item.ReminderId), $"100k line {item.ReminderId} should be hidden");
    }
    Check(filtered.Any(d => d.Id == brakes.Id), "Own-schedule brakes that are sooner must stay visible");
    Check(filtered.Any(d => d.Id == inspection.ParentReminderId), "Inspection parent must stay visible");

    // --- completing an inspection with one failed point rolls only the passed lines ---
    var parentReminder = reminders.GetReminderRecordById(inspection.ParentReminderId)!;
    var before = allReminders.ToDictionary(r => r.Id, r => (r.Date, r.Mileage));
    var itemReminders = inspection.Items.Select(i => reminders.GetReminderRecordById(i.ReminderId)!).ToList();
    var failedId = brakes.Id;
    var doneIds = itemReminders.Where(r => r.Id != failedId).Select(r => r.Id).ToHashSet();
    var failedIds = new HashSet<int> { failedId };
    var request = new CompleteGoalRequest
    {
        Date = now,
        Odometer = 10500,
        Cost = 40,
        DoneItemIds = doneIds.ToList(),
        FailedItemIds = failedIds.ToList()
    };
    var template = templates.GetInspectionRecordTemplateById(inspection.InspectionTemplateId);
    var input = logic.BuildInspectionCompletion(inspection, parentReminder, itemReminders, doneIds, failedIds, request, template);
    Check(input.ReminderRecordId.Contains(parentReminder.Id), "Completion must roll the parent");
    Check(doneIds.All(id => input.ReminderRecordId.Contains(id)), "Completion must roll passed points");
    Check(!input.ReminderRecordId.Contains(failedId), "Failed point must stay due");
    Check(input.Fields.Count == itemReminders.Count, "Inspection completion field count");
    Check(input.Fields.Count(f => f.Options.Any(o => o.IsFail && o.IsSelected)) == 1, "One failed field");

    // Simulate the roll the way ReminderHelper would: advance every id in ReminderRecordId.
    foreach (var id in input.ReminderRecordId)
    {
        var existing = reminders.GetReminderRecordById(id)!;
        existing.Date = existing.Date.AddMonths(12);
        if (existing.Metric != ReminderMetric.Date)
        {
            existing.Mileage = 10500 + (existing.ReminderMileageInterval != ReminderMileageInterval.Other
                ? (int)existing.ReminderMileageInterval
                : existing.CustomMileageInterval);
        }
        reminders.SaveReminderRecordToVehicle(existing);
    }
    Check(reminders.GetReminderRecordById(failedId)!.Date == before[failedId].Date, "Failed reminder date moved");
    Check(reminders.GetReminderRecordById(parentReminder.Id)!.Date > before[parentReminder.Id].Date, "Parent did not roll");

    // --- service completion lists finished lines and rolls them ---
    var serviceParent = reminders.GetReminderRecordById(hundred.ParentReminderId)!;
    var serviceItems = hundred.Items.Select(i => reminders.GetReminderRecordById(i.ReminderId)!).ToList();
    var serviceInput = logic.BuildServiceCompletion(hundred, serviceParent, serviceItems, new CompleteGoalRequest
    {
        Date = now,
        Odometer = 100000,
        Cost = 500
    });
    Check(serviceInput.ReminderRecordId.Contains(serviceParent.Id), "Service completion missing parent");
    Check(serviceItems.All(i => serviceInput.ReminderRecordId.Contains(i.Id)), "Service completion missing lines");
    Check(serviceInput.Notes.Contains("Spark plugs"), "Service notes should list finished lines");

    // --- deleting a goal removes reminders that nothing else uses ---
    var beforeCount = reminders.GetReminderRecordsByVehicleId(2).Count;
    Check(logic.Delete(2, oil.Id, 1, "test") == null, "Oil delete failed");
    Check(reminders.GetReminderRecordById(oil.ParentReminderId) == null || reminders.GetReminderRecordById(oil.ParentReminderId)!.Id == 0,
        "Oil parent reminder should be gone");
    Check(store.GetGoal(2, oil.Id) == null, "Oil goal file entry should be gone");
    Check(reminders.GetReminderRecordsByVehicleId(2).Count < beforeCount, "Delete should remove unused reminders");

    Console.WriteLine("goal-regression: ok");
}
finally
{
    try { Directory.Delete(root, true); } catch { /* ignore */ }
}

// Minimal webhook shape so GoalLogic compiles without the full WebHookPayload dependency graph.
namespace CarCareTracker.Models
{
    public class WebHookPayload
    {
        public static WebHookPayload FromReminderRecord(ReminderRecord reminderRecord, string actionType, string userName) => new();
    }
}

sealed class NoopEvents : IEventLogic
{
    public void PublishEvent(int userId, WebHookPayload webHookPayload) { }
}

sealed class MemoryReminders : IReminderRecordDataAccess
{
    private int _next = 1;
    private readonly Dictionary<int, ReminderRecord> _rows = new();

    public void Clear() { _rows.Clear(); }

    public List<ReminderRecord> GetReminderRecordsByVehicleId(int vehicleId) =>
        _rows.Values.Where(r => r.VehicleId == vehicleId).Select(Clone).ToList();

    public ReminderRecord GetReminderRecordById(int reminderRecordId) =>
        _rows.TryGetValue(reminderRecordId, out var row) ? Clone(row) : new ReminderRecord();

    public bool DeleteReminderRecordById(int reminderRecordId) => _rows.Remove(reminderRecordId);

    public bool SaveReminderRecordToVehicle(ReminderRecord reminderRecord)
    {
        if (reminderRecord.Id == 0)
        {
            reminderRecord.Id = _next++;
        }
        _rows[reminderRecord.Id] = Clone(reminderRecord);
        return true;
    }

    public bool DeleteAllReminderRecordsByVehicleId(int vehicleId)
    {
        foreach (var id in _rows.Values.Where(r => r.VehicleId == vehicleId).Select(r => r.Id).ToList())
        {
            _rows.Remove(id);
        }
        return true;
    }

    private static ReminderRecord Clone(ReminderRecord r) => new()
    {
        Id = r.Id,
        VehicleId = r.VehicleId,
        Date = r.Date,
        Mileage = r.Mileage,
        Description = r.Description,
        Notes = r.Notes,
        IsRecurring = r.IsRecurring,
        FixedIntervals = r.FixedIntervals,
        UseCustomThresholds = r.UseCustomThresholds,
        CustomThresholds = r.CustomThresholds,
        CustomMileageInterval = r.CustomMileageInterval,
        CustomMonthInterval = r.CustomMonthInterval,
        CustomMonthIntervalUnit = r.CustomMonthIntervalUnit,
        ReminderMileageInterval = r.ReminderMileageInterval,
        ReminderMonthInterval = r.ReminderMonthInterval,
        Metric = r.Metric,
        Tags = r.Tags.ToList(),
        EarlyNotice = r.EarlyNotice,
        EarlyNoticeDistance = r.EarlyNoticeDistance,
        EarlyNoticeDays = r.EarlyNoticeDays,
        MuteNotifications = r.MuteNotifications
    };
}

sealed class MemoryTemplates : IInspectionRecordTemplateDataAccess
{
    private int _next = 1;
    private readonly Dictionary<int, InspectionRecordInput> _rows = new();

    public void Clear() { _rows.Clear(); }

    public List<InspectionRecordInput> GetInspectionRecordTemplatesByVehicleId(int vehicleId) =>
        _rows.Values.Where(r => r.VehicleId == vehicleId).Select(Clone).ToList();

    public InspectionRecordInput GetInspectionRecordTemplateById(int inspectionRecordTemplateId) =>
        _rows.TryGetValue(inspectionRecordTemplateId, out var row) ? Clone(row) : new InspectionRecordInput();

    public bool DeleteInspectionRecordTemplateById(int inspectionRecordTemplateId) => _rows.Remove(inspectionRecordTemplateId);

    public bool SaveInspectionReportTemplateToVehicle(InspectionRecordInput inspectionRecordTemplate)
    {
        if (inspectionRecordTemplate.Id == 0)
        {
            inspectionRecordTemplate.Id = _next++;
        }
        _rows[inspectionRecordTemplate.Id] = Clone(inspectionRecordTemplate);
        return true;
    }

    public bool DeleteAllInspectionReportTemplatesByVehicleId(int vehicleId)
    {
        foreach (var id in _rows.Values.Where(r => r.VehicleId == vehicleId).Select(r => r.Id).ToList())
        {
            _rows.Remove(id);
        }
        return true;
    }

    private static InspectionRecordInput Clone(InspectionRecordInput r) => new()
    {
        Id = r.Id,
        VehicleId = r.VehicleId,
        Date = r.Date,
        Mileage = r.Mileage,
        Cost = r.Cost,
        Description = r.Description,
        ReminderRecordId = r.ReminderRecordId.ToList(),
        Files = r.Files.ToList(),
        Tags = r.Tags.ToList(),
        Fields = r.Fields.Select(f => new InspectionRecordTemplateField
        {
            Description = f.Description,
            FieldType = f.FieldType,
            HasNotes = f.HasNotes,
            HasActionItem = f.HasActionItem,
            ActionItemDescription = f.ActionItemDescription,
            ActionItemType = f.ActionItemType,
            ActionItemPriority = f.ActionItemPriority,
            Notes = f.Notes,
            Options = f.Options.Select(o => new InspectionRecordTemplateFieldOption
            {
                Description = o.Description,
                IsFail = o.IsFail,
                IsSelected = o.IsSelected
            }).ToList()
        }).ToList()
    };
}
