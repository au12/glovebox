// Service goals and the service type list (0.9): the rules every page, the phone sync and ntfy rely on.
//   dotnet run --project tools/goal-regression/GoalRegression.csproj -c Release
// The nesting rules are mirrored in the phone apps (Due.kt, Due.swift); a change here goes there too.
using System.Text.Json;
using CarCareTracker.Logic;
using CarCareTracker.Models;

int failures = 0;
void Check(string name, bool ok, string detail = "")
{
    Console.WriteLine((ok ? "  ok    " : "  FAIL  ") + name + (!ok && detail.Length > 0 ? $"  ({detail})" : ""));
    if (!ok) failures++;
}

// A due item the way GloveboxHelper.GetDueItems makes it: rank by status, then estimated days.
DueItem Item(int id, string name, ReminderUrgency urgency, int? days, int dueDays = 0, int dueDistance = 0, ReminderMetric metric = ReminderMetric.Both, bool headsUp = false)
{
    int rank = urgency switch { ReminderUrgency.PastDue => 0, ReminderUrgency.VeryUrgent => 1, ReminderUrgency.Urgent => 2, _ => headsUp ? 3 : 4 };
    return new DueItem
    {
        Id = id, VehicleId = 1, Description = name, Urgency = urgency, UserMetric = metric, Metric = metric,
        EstimatedDays = days, DueDays = dueDays, DueMileage = dueDistance, InHeadsUpWindow = headsUp, IsRecurring = true,
        SortKey = rank * 1_000_000d + (days ?? 99_999)
    };
}
List<DueItem> Sorted(params DueItem[] items) => items.OrderBy(x => x.SortKey).ThenBy(x => x.Description).ToList();
var goal = new ServiceGoal { Id = "g1", Kind = "service", ParentReminderId = 1, Items = new List<int> { 2, 3, 4, 5 } };

Console.WriteLine("Nesting");
{
    var list = GoalNesting.Apply(Sorted(
        Item(1, "Oil change", ReminderUrgency.Urgent, 10),
        Item(2, "Oil filter", ReminderUrgency.Urgent, 10),          // same due: inside the job, ticked
        Item(3, "Tire rotation", ReminderUrgency.PastDue, -5),      // due sooner: keeps its own row, ticked
        Item(4, "Engine air filter", ReminderUrgency.NotUrgent, 400), // much later: inside, not ticked
        Item(5, "Cabin filter", ReminderUrgency.NotUrgent, 35),     // 25 days after the job: inside, ticked
        Item(6, "Wipers", ReminderUrgency.NotUrgent, 20)),
        new[] { goal }, nest: true);
    var ids = list.Select(x => x.Id).ToList();
    Check("a line due no sooner than its job moves inside the job's row", !ids.Contains(2) && !ids.Contains(4) && !ids.Contains(5));
    Check("a line due sooner than its job keeps its own row, first", ids.SequenceEqual(new[] { 3, 1, 6 }), string.Join(",", ids));
    var job = list.First(x => x.Id == 1);
    Check("the job lists what's inside it, soonest first", job.GoalItems.Select(x => x.Id).SequenceEqual(new[] { 2, 5, 4 }), string.Join(",", job.GoalItems.Select(x => x.Id)));
    Check("the job knows every line, for the checklist", job.GoalLines.Select(x => x.Id).OrderBy(x => x).SequenceEqual(new[] { 2, 3, 4, 5 }));
    Check("the job is marked as the goal's own reminder", job.IsGoalParent && job.GoalId == "g1" && job.GoalKind == "service");
    var rotation = list.First(x => x.Id == 3);
    Check("a line on its own row names its job", rotation.IsGoalLine && rotation.GoalParentId == 1 && rotation.GoalName == "Oil change");
    var lines = job.GoalLines.ToDictionary(x => x.Id);
    Check("due with the job: already due, or within 30 days of it", lines[2].DueWithParent && lines[3].DueWithParent && lines[5].DueWithParent && !lines[4].DueWithParent);
    Check("a reminder outside the goal is untouched", list.First(x => x.Id == 6).GoalId == null);
}
{
    var flat = GoalNesting.Apply(Sorted(Item(1, "Oil change", ReminderUrgency.Urgent, 10), Item(2, "Oil filter", ReminderUrgency.Urgent, 10)), new[] { goal }, nest: false);
    Check("without nesting every reminder keeps its row, still marked", flat.Count == 2 && flat.All(x => x.GoalId == "g1") && flat.First(x => x.Id == 1).GoalItems.Count == 0);
}
{
    var orphan = GoalNesting.Apply(Sorted(Item(2, "Oil filter", ReminderUrgency.Urgent, 10), Item(3, "Tire rotation", ReminderUrgency.Urgent, 10)), new[] { goal }, nest: true);
    Check("a goal whose job was deleted does nothing: its lines show as ordinary reminders", orphan.Count == 2 && orphan.All(x => x.GoalId == null));
}
{
    var twice = new[] { goal, new ServiceGoal { Id = "g2", ParentReminderId = 6, Items = new List<int> { 2 } } };
    var list = GoalNesting.Apply(Sorted(Item(1, "Oil change", ReminderUrgency.Urgent, 10), Item(2, "Oil filter", ReminderUrgency.Urgent, 10), Item(6, "Other", ReminderUrgency.Urgent, 5)), twice, nest: true);
    Check("a reminder belongs to one goal only (the first that names it)", list.First(x => x.Id == 1).GoalItems.Any(x => x.Id == 2) && list.First(x => x.Id == 6).GoalItems.Count == 0);
}
{
    var job = Item(1, "Inspection", ReminderUrgency.NotUrgent, null, dueDistance: 3000, metric: ReminderMetric.Odometer);
    var close = Item(2, "Belts", ReminderUrgency.NotUrgent, null, dueDistance: 3900, metric: ReminderMetric.Odometer);
    var far = Item(3, "Plugs", ReminderUrgency.NotUrgent, null, dueDistance: 4100, metric: ReminderMetric.Odometer);
    Check("by distance alone (no pace yet): within 1,000 is due together", GoalNesting.DueTogether(job, close) && !GoalNesting.DueTogether(job, far));
    var dateJob = Item(4, "Inspection", ReminderUrgency.NotUrgent, null, dueDays: 100, metric: ReminderMetric.Date);
    var dateLine = Item(5, "Horn", ReminderUrgency.NotUrgent, null, dueDays: 131, metric: ReminderMetric.Date);
    Check("by date alone: more than 30 days apart is not due together", !GoalNesting.DueTogether(dateJob, dateLine));
}
Check("the notes say what was done and what wasn't",
    GoalNesting.ChecklistNote("service", new[] { "Oil filter" }, new[] { "Cabin filter" }) == "Done: Oil filter\nNot done (still due): Cabin filter");
Check("an inspection says passed and failed",
    GoalNesting.ChecklistNote("inspection", new[] { "Lights" }, new[] { "Horn" }) == "Passed: Lights\nFailed (still due): Horn");
Check("nothing to say, nothing written", GoalNesting.ChecklistNote("service", Array.Empty<string>(), Array.Empty<string>()) == "");

Console.WriteLine("Goal files");
var root = Path.Combine(Path.GetTempPath(), "glovebox-goal-regression-" + Guid.NewGuid().ToString("N"));
try
{
    var store = new GoalStore(Path.Combine(root, "goals"));
    Check("no file, no goals", store.Get(7).Count == 0 && !Directory.Exists(store.Root));
    store.Change(7, goals => { goals.Add(new ServiceGoal { Id = "a", ParentReminderId = 10, Items = new List<int> { 11, 12 } }); return 0; });
    Check("a goal is written to data/goals/vehicle-N.json and read back", File.Exists(store.PathFor(7)) && store.Get(7).Single().Items.SequenceEqual(new[] { 11, 12 }));
    Check("the file is camelCase JSON with a version", File.ReadAllText(store.PathFor(7)).Contains("\"parentReminderId\": 10") && File.ReadAllText(store.PathFor(7)).Contains("\"version\": 1"));
    // Another process (or a restore) changes the file: the cache notices.
    var text = File.ReadAllText(store.PathFor(7)).Replace("\"id\": \"a\"", "\"id\": \"bb\"");
    File.WriteAllText(store.PathFor(7), text);
    File.SetLastWriteTimeUtc(store.PathFor(7), DateTime.UtcNow.AddSeconds(5));
    Check("a file changed on disk is read again", store.Get(7).Single().Id == "bb");
    // Hand-edited nonsense is dropped, not trusted.
    File.WriteAllText(store.PathFor(8), JsonSerializer.Serialize(new
    {
        version = 1,
        goals = new object[]
        {
            new { id = "x", parentReminderId = 1, items = new[] { 2, 3 } },
            new { id = "y", parentReminderId = 3, items = new[] { 4 } },      // 3 already a line of x
            new { id = "x", parentReminderId = 9, items = new int[0] },       // same id twice
            new { id = "", parentReminderId = 5, items = new int[0] },        // no id
            new { id = "z", parentReminderId = 6, items = new[] { 2, 7, -1 } } // 2 taken, -1 nonsense
        }
    }));
    var cleaned = store.Get(8);
    Check("a reminder in two goals, a repeated id and junk are dropped on reading",
        cleaned.Select(g => g.Id).SequenceEqual(new[] { "x", "z" }) && cleaned[1].Items.SequenceEqual(new[] { 7 }), string.Join(";", cleaned.Select(g => g.Id + ":" + string.Join(",", g.Items))));
    // An unreadable file: shown as no goals, never overwritten.
    File.WriteAllText(store.PathFor(9), "{ this is not json");
    File.SetLastWriteTimeUtc(store.PathFor(9), DateTime.UtcNow.AddSeconds(9));
    Check("an unreadable file reads as no goals (every reminder on its own row)", store.Get(9).Count == 0);
    store.Change(9, goals => { goals.Add(new ServiceGoal { Id = "n", ParentReminderId = 1 }); return 0; });
    var kept = Directory.GetFiles(store.Root, "vehicle-9.json.unreadable-*");
    Check("writing to it first keeps the unreadable file aside", kept.Length == 1 && File.ReadAllText(kept[0]) == "{ this is not json" && store.Get(9).Single().Id == "n");
    store.Change(9, goals => { goals.Clear(); return 0; });
    Check("removing the last goal removes the file", !File.Exists(store.PathFor(9)) && store.Get(9).Count == 0);
    Check("no temp files are left behind", Directory.GetFiles(store.Root, "*.tmp").Length == 0);

    Console.WriteLine("Service types");
    var catalog = new ServiceCatalog(Path.Combine(root, "catalog"));
    Check("the built-in names come first, nothing on disk yet", catalog.List().Count == ServiceCatalog.BuiltIns.Count && catalog.List()[0].Name == "Oil change" && !Directory.Exists(Path.Combine(root, "catalog")));
    Check("a name is tidied: spaces collapsed, control characters dropped", ServiceCatalog.Clean("  Valve \t  adjustment\u0007 ") == "Valve adjustment");
    Check("anyone who can edit adds a name", catalog.Add("  Valve   adjustment ", 5, false) == CatalogChange.Done && catalog.List().Last().Name == "Valve adjustment");
    Check("the same name in other letters is already there", catalog.Add("VALVE ADJUSTMENT", 6, false) == CatalogChange.AlreadyListed && catalog.Add("oil CHANGE", 6, false) == CatalogChange.AlreadyListed);
    Check("a name that's empty or too long is refused", catalog.Add("   ", 5, false) == CatalogChange.Invalid && catalog.Add(new string('x', 81), 5, false) == CatalogChange.Invalid);
    Check("someone else can't remove your name; you can", catalog.Remove("valve adjustment", 6, false) == CatalogChange.NotAllowed && catalog.Remove("valve adjustment", 5, false) == CatalogChange.Done);
    catalog.Add("Valve adjustment", 5, false);
    Check("an admin can remove anyone's name", catalog.Remove("Valve adjustment", 1, true) == CatalogChange.Done);
    Check("only an admin hides a built-in name", catalog.Remove("Car wash and detailing", 5, false) == CatalogChange.NotAllowed && catalog.Remove("Car wash and detailing", -1, true) == CatalogChange.Done
        && !catalog.List().Any(x => x.Name == "Car wash and detailing") && catalog.List(includeHidden: true).Single(x => x.Name == "Car wash and detailing").Hidden);
    Check("only an admin brings it back", catalog.Add("car wash and detailing", 5, false) == CatalogChange.NotAllowed && catalog.Add("car wash and detailing", -1, true) == CatalogChange.Done
        && catalog.List().Any(x => x.Name == "Car wash and detailing"));
    catalog.Add("Snow tires on", 5, false);
    var reread = new ServiceCatalog(Path.Combine(root, "catalog"));
    Check("the household's names are kept in data/catalog/services.json", reread.List().Any(x => x.Name == "Snow tires on" && x.AddedBy == 5 && !x.BuiltIn));
    File.WriteAllText(Path.Combine(root, "catalog", "services.json"), "not json");
    var broken = new ServiceCatalog(Path.Combine(root, "catalog"));
    Check("an unreadable list is kept aside and the built-ins still work", broken.List().Count == ServiceCatalog.BuiltIns.Count
        && Directory.GetFiles(Path.Combine(root, "catalog"), "services.json.unreadable-*").Length == 1);
}
finally
{
    try { Directory.Delete(root, true); } catch { }
}

Console.WriteLine("Starters and schedules");
{
    Check("the oil change starter is 5,000 mi, 8,000 km or 100 h, and 6 months",
        GoalStarters.Find("mi", "oil")!.Every.Distance == 5000 && GoalStarters.Find("km", "oil")!.Every.Distance == 8000 && GoalStarters.Find("h", "OIL")!.Every.Distance == 100 && GoalStarters.Find("mi", "oil")!.Every.Months == 6);
    Check("the inspection starter is by date, kind inspection, a line per point",
        GoalStarters.Find("mi", "inspection") is { Kind: "inspection" } s && !s.Every.HasDistance && s.Every.Months == 12 && s.Lines.Count == 6);
    Check("an unknown starter is none", GoalStarters.Find("mi", "nope") == null && GoalStarters.Find("mi", null) == null);
    var input = new ReminderRecordInput();
    GoalStarters.ApplyInterval(input, new GoalInterval { Distance = 5000, Months = 6 });
    Check("intervals upstream knows by name use its own choices", input.Metric == ReminderMetric.Both && input.ReminderMileageInterval == ReminderMileageInterval.FiveThousandMiles && input.ReminderMonthInterval == ReminderMonthInterval.SixMonths);
    GoalStarters.ApplyInterval(input, new GoalInterval { Distance = 8000, Months = 9 });
    Check("anything else is a custom interval", input.ReminderMileageInterval == ReminderMileageInterval.Other && input.CustomMileageInterval == 8000
        && input.ReminderMonthInterval == ReminderMonthInterval.Other && input.CustomMonthInterval == 9 && input.CustomMonthIntervalUnit == ReminderIntervalUnit.Months);
    GoalStarters.ApplyInterval(input, new GoalInterval { Months = 24 });
    Check("months alone repeat by date", input.Metric == ReminderMetric.Date && input.ReminderMonthInterval == ReminderMonthInterval.TwoYears);
    var back = GoalStarters.IntervalOf(new ReminderRecord { IsRecurring = true, Metric = ReminderMetric.Both, ReminderMileageInterval = ReminderMileageInterval.Other, CustomMileageInterval = 8000, ReminderMonthInterval = ReminderMonthInterval.OneYear });
    Check("a reminder's interval reads back the same way", back is { Distance: 8000, Months: 12 });
    Check("a reminder that doesn't repeat has no interval", GoalStarters.IntervalOf(new ReminderRecord { IsRecurring = false }) == null);
    var today = new DateTime(2026, 12, 20);
    var fromToday = GoalStarters.FirstDue(new GoalInterval { Distance = 5000, Months = 6 }, today, 42700, null);
    Check("never logged: first due counts from today and the odometer", fromToday.Date == new DateTime(2027, 6, 20) && fromToday.Odometer == 47700);
    var fromLast = GoalStarters.FirstDue(new GoalInterval { Distance = 5000, Months = 6 }, today, 42700, (new DateTime(2026, 6, 3), 38000));
    Check("logged before: first due counts from that record, even if that's already past", fromLast.Date == new DateTime(2026, 12, 3) && fromLast.Odometer == 43000);
}

Console.WriteLine("Suggestions");
{
    var records = new VehicleRecords
    {
        ServiceRecords = new List<ServiceRecord>
        {
            new() { Description = "Oil change", Date = new DateTime(2026, 6, 1) },
            new() { Description = "oil change ", Date = new DateTime(2026, 12, 1) },
            new() { Description = "Wipers", Date = new DateTime(2025, 1, 1) },
        },
        CollisionRecords = new List<CollisionRecord> { new() { Description = "Bumper", Date = new DateTime(2026, 9, 1) } }
    };
    var recent = ServiceSuggestions.Recent(records, new[] { new ReminderRecord { Description = "Registration" } });
    Check("what was logged lately comes first, once each, as last written", recent.SequenceEqual(new[] { "oil change", "Bumper", "Wipers", "Registration" }), string.Join(",", recent));
    Check("then the list, without repeats", ServiceSuggestions.Merge(recent, new[] { "Oil change", "Tire rotation" }).SequenceEqual(new[] { "oil change", "Bumper", "Wipers", "Registration", "Tire rotation" }));
}

Console.WriteLine(failures == 0 ? "All goal checks passed." : $"{failures} goal check(s) failed.");
return failures == 0 ? 0 : 1;
