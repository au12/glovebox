using CarCareTracker.Helper;
using CarCareTracker.Models;
using LiteDB;

static void Require(bool condition, string message)
{
    if (!condition) throw new InvalidOperationException(message);
}

static void Zone(string timezone)
{
    Environment.SetEnvironmentVariable("TZ", timezone);
    TimeZoneInfo.ClearCachedData();
    Require(TimeZoneInfo.Local.Id == timezone, $"Test requires timezone {timezone}, got {TimeZoneInfo.Local.Id}");
}

static DateTime Day(int year, int month, int day) => new(year, month, day, 0, 0, 0, DateTimeKind.Unspecified);
static DateTime Utc(DateTime date) => DateTime.SpecifyKind(date, DateTimeKind.Utc);

static void RoundTrip<T>(LiteDatabase database, string collection, DateTime date) where T : class, new()
{
    var record = new T();
    var property = typeof(T).GetProperty("Date")!;
    property.SetValue(record, date);
    var records = database.GetCollection<T>(collection);
    var id = records.Insert(record);
    var loaded = (DateTime)property.GetValue(records.FindById(id))!;
    Require(loaded == date && loaded.Kind == DateTimeKind.Unspecified, $"{typeof(T).Name}: calendar date did not round-trip");
}

var path = Path.Combine(Path.GetTempPath(), $"glovebox-calendar-test-{Guid.NewGuid():N}.db");
var oldZone = Environment.GetEnvironmentVariable("TZ");
var july = Day(2024, 7, 24);
var december = Day(2026, 12, 16);
var instant = new DateTime(2026, 12, 16, 23, 45, 0, DateTimeKind.Utc);

try
{
    // Reproduce the old application: a UTC server stores date-only values as midnight UTC.
    Zone("Etc/UTC");
    using (var legacy = new LiteDatabase(path))
    {
        legacy.GetCollection<ServiceRecord>("legacyservice").Insert(new ServiceRecord { Date = july, Mileage = 12345 });
        legacy.GetCollection<ReminderRecord>("legacyreminder").Insert(new ReminderRecord { Date = december });
        legacy.GetCollection<PlanRecord>("plans").Insert(new PlanRecord { DateCreated = instant, DateModified = instant });
    }

    Zone("America/Chicago");
    // A legacy date stored after switching to Central time must keep its original local day.
    using (var legacy = new LiteDatabase(path))
    {
        Require(legacy.GetCollection<ServiceRecord>("legacyservice").FindAll().Single().Date.Date == july.AddDays(-1),
            "Expected the historical off-by-one regression");
        legacy.GetCollection<GasRecord>("legacyfuel").Insert(new GasRecord { Date = december, Mileage = 12000 });
    }

    // The new mapper fixes the display of old midnight-UTC records without modifying them.
    using (var db = new LiteDatabase(path, CalendarDateMapper.Create()))
    {
        Require(db.GetCollection<ServiceRecord>("legacyservice").FindAll().Single().Date == july, "UTC-era service changed date");
        Require(db.GetCollection<ReminderRecord>("legacyreminder").FindAll().Single().Date == december, "UTC-era reminder changed date");
        Require(db.GetCollection<GasRecord>("legacyfuel").FindAll().Single().Date == december, "Existing Central-time fuel changed date");
        var plan = db.GetCollection<PlanRecord>("plans").FindAll().Single();
        Require(plan.DateCreated == instant.ToLocalTime() && plan.DateModified == instant.ToLocalTime(), "Real timestamps were changed");
        Require(!db.UtcDate, "Mapper must not change global UTC_DATE behavior");

        RoundTrip<ServiceRecord>(db, "service", july);
        RoundTrip<CollisionRecord>(db, "repairs", july);
        RoundTrip<UpgradeRecord>(db, "upgrades", july);
        RoundTrip<OdometerRecord>(db, "odometer", july);
        RoundTrip<GasRecord>(db, "fuel", december);
        RoundTrip<ReminderRecord>(db, "reminders", december);
        RoundTrip<InspectionRecord>(db, "inspections", july);
        RoundTrip<SupplyRecord>(db, "supplies", july);
        RoundTrip<TaxRecord>(db, "taxes", december);

        // Read raw storage in UTC to ensure the fix did not rewrite existing records
        // and that new calendar dates are canonical UTC midnight, not local midnight.
        db.UtcDate = true;
        Require(db.GetCollection("legacyservice").FindAll().Single()["Date"].AsDateTime == Utc(july), "Legacy service was rewritten");
        Require(db.GetCollection("legacyfuel").FindAll().Single()["Date"].AsDateTime == Utc(december.AddHours(6)), "Legacy fuel was rewritten");
        Require(db.GetCollection("service").FindAll().Single()["Date"].AsDateTime == Utc(july), "New service was not stored canonically");
        Require(db.GetCollection("fuel").FindAll().Single()["Date"].AsDateTime == Utc(december), "New fuel was not stored canonically");
        db.UtcDate = false;
    }

    // New calendar dates must be stable even if the server subsequently moves east or west.
    foreach (var timezone in new[] { "Etc/UTC", "Asia/Tokyo", "America/Los_Angeles", "America/Chicago" })
    {
        Zone(timezone);
        using var db = new LiteDatabase(path, CalendarDateMapper.Create());
        Require(db.GetCollection<ServiceRecord>("service").FindAll().Single().Date == july, $"Service date shifted in {timezone}");
        Require(db.GetCollection<GasRecord>("fuel").FindAll().Single().Date == december, $"Fuel date shifted in {timezone}");
        Require(db.GetCollection<ReminderRecord>("reminders").FindAll().Single().Date == december, $"Reminder date shifted in {timezone}");
        Require(db.GetCollection<PlanRecord>("plans").FindAll().Single().DateCreated == instant.ToLocalTime(), $"Timestamp behavior changed in {timezone}");
    }

    Console.WriteLine("Calendar date regression checks passed.");
}
finally
{
    Environment.SetEnvironmentVariable("TZ", oldZone);
    TimeZoneInfo.ClearCachedData();
    if (File.Exists(path)) File.Delete(path);
    var logPath = Path.Combine(Path.GetDirectoryName(path)!, $"{Path.GetFileNameWithoutExtension(path)}-log.db");
    if (File.Exists(logPath)) File.Delete(logPath);
}
