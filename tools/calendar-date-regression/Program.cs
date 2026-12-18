// Calendar dates across server time zone changes, against the real LiteDB engine.
// Started as vegasit's harness for pull request #11; reworked for the rule Glovebox ships:
// reading is fixed, writing stays exactly what upstream LubeLogger writes.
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

// What Glovebox does when it opens its database.
static LiteDatabase Glovebox(string path)
{
    var db = new LiteDatabase(path);
    CalendarDateMapper.LearnZones(db);
    return db;
}

// What upstream LubeLogger does: the default mapping, no knowledge of zones.
static LiteDatabase Upstream(string path) => new(path, new BsonMapper());

static void RoundTrip<T>(LiteDatabase database, string collection, DateTime date) where T : class, new()
{
    var record = new T();
    var property = typeof(T).GetProperty("Date")!;
    property.SetValue(record, date);
    var records = database.GetCollection<T>(collection);
    var id = records.Insert(record);
    var loaded = (DateTime)property.GetValue(records.FindById(id))!;
    Require(loaded == date, $"{typeof(T).Name}: calendar date did not round-trip");
}

var path = Path.Combine(Path.GetTempPath(), $"glovebox-calendar-test-{Guid.NewGuid():N}.db");
var denverPath = Path.Combine(Path.GetTempPath(), $"glovebox-calendar-test-{Guid.NewGuid():N}.db");
var oldZone = Environment.GetEnvironmentVariable("TZ");
var july = Day(2024, 7, 24);
var december = Day(2026, 12, 16);
var instant = new DateTime(2026, 12, 16, 23, 45, 0, DateTimeKind.Utc);
var withTime = new DateTime(2026, 12, 16, 14, 30, 15, DateTimeKind.Unspecified);

CalendarDateMapper.Install();

try
{
    // A server without a TZ setting runs in UTC and stores calendar days as midnight UTC.
    Zone("Etc/UTC");
    using (var legacy = Upstream(path))
    {
        legacy.GetCollection<ServiceRecord>("legacyservice").Insert(new ServiceRecord { Date = july, Mileage = 12345 });
        legacy.GetCollection<ReminderRecord>("legacyreminder").Insert(new ReminderRecord { Date = december });
        legacy.GetCollection<PlanRecord>("plans").Insert(new PlanRecord { DateCreated = instant, DateModified = instant });
        legacy.GetCollection<SupplyRecord>("legacysupply").Insert(new SupplyRecord
        {
            Date = july,
            RequisitionHistory = new List<SupplyUsageHistory> { new() { Date = july, Description = "used" } }
        });
    }

    // The owner sets TZ=America/Chicago. Upstream now shows every older date a day early.
    Zone("America/Chicago");
    using (var upstream = Upstream(path))
    {
        Require(upstream.GetCollection<ServiceRecord>("legacyservice").FindAll().Single().Date.Date == july.AddDays(-1),
            "Expected upstream's off-by-one after the zone change");
        // ...and goes on writing new records at Chicago midnight.
        upstream.GetCollection<GasRecord>("legacyfuel").Insert(new GasRecord { Date = december, Mileage = 12000 });
        upstream.GetCollection<OdometerRecord>("timed").Insert(new OdometerRecord { Date = withTime, Mileage = 12001 });
    }

    using (var db = Glovebox(path))
    {
        // Glovebox reads the day that was entered, for dates written in either zone.
        Require(db.GetCollection<ServiceRecord>("legacyservice").FindAll().Single().Date == july, "UTC-era service shows the wrong day");
        Require(db.GetCollection<ReminderRecord>("legacyreminder").FindAll().Single().Date == december, "UTC-era reminder shows the wrong day");
        Require(db.GetCollection<GasRecord>("legacyfuel").FindAll().Single().Date == december, "Chicago-era fuel shows the wrong day");
        var supply = db.GetCollection<SupplyRecord>("legacysupply").FindAll().Single();
        Require(supply.Date == july && supply.RequisitionHistory.Single().Date == july, "A date inside a record's usage history shows the wrong day");
        // A value with a real time of day is not a calendar day; it is left as it is.
        Require(db.GetCollection<OdometerRecord>("timed").FindAll().Single().Date == withTime, "A date with a time of day was changed");
        // Real timestamps keep their behaviour.
        var plan = db.GetCollection<PlanRecord>("plans").FindAll().Single();
        Require(plan.DateCreated == instant.ToLocalTime() && plan.DateModified == instant.ToLocalTime(), "Real timestamps were changed");
        Require(!db.UtcDate, "The fix must not change LiteDB's UTC_DATE setting");

        RoundTrip<ServiceRecord>(db, "service", july);
        RoundTrip<CollisionRecord>(db, "repairs", july);
        RoundTrip<UpgradeRecord>(db, "upgrades", july);
        RoundTrip<OdometerRecord>(db, "odometer", july);
        RoundTrip<GasRecord>(db, "fuel", december);
        RoundTrip<ReminderRecord>(db, "reminders", december);
        RoundTrip<InspectionRecord>(db, "inspections", july);
        RoundTrip<SupplyRecord>(db, "supplies", july);
        RoundTrip<TaxRecord>(db, "taxes", december);

        // Reading rewrote nothing, and new records are stored exactly as upstream stores them:
        // local midnight (05:00 UTC in July, 06:00 UTC in December for Chicago).
        db.UtcDate = true;
        Require(db.GetCollection("legacyservice").FindAll().Single()["Date"].AsDateTime == Utc(july), "A legacy record was rewritten by being read");
        Require(db.GetCollection("legacyfuel").FindAll().Single()["Date"].AsDateTime == Utc(december.AddHours(6)), "A legacy record was rewritten by being read");
        Require(db.GetCollection("service").FindAll().Single()["Date"].AsDateTime == Utc(july.AddHours(5)), "New records must be stored the way upstream stores them");
        Require(db.GetCollection("fuel").FindAll().Single()["Date"].AsDateTime == Utc(december.AddHours(6)), "New records must be stored the way upstream stores them");
        db.UtcDate = false;

        // Saving a legacy record stores it the normal way for today's zone.
        var services = db.GetCollection<ServiceRecord>("legacyservice");
        var edited = services.FindAll().Single();
        edited.Mileage = 12400;
        services.Update(edited);
    }

    // Switching the image back to LubeLogger on the same server: everything Glovebox wrote reads correctly there.
    using (var upstream = Upstream(path))
    {
        Require(upstream.GetCollection<ServiceRecord>("service").FindAll().Single().Date == july, "Upstream reads a Glovebox record on the wrong day");
        Require(upstream.GetCollection<GasRecord>("fuel").FindAll().Single().Date == december, "Upstream reads a Glovebox record on the wrong day");
        Require(upstream.GetCollection<ServiceRecord>("legacyservice").FindAll().Single().Date == july, "A legacy record saved by Glovebox still reads a day early upstream");
        Require(upstream.GetCollection(CalendarDateMapper.MetaCollection).Count() == 1, "The zone history should be one small document upstream ignores");
    }

    // The server moves again, east and west. Dates written in every earlier zone stay put,
    // because the database remembers the zones it was written in.
    foreach (var timezone in new[] { "Asia/Tokyo", "America/Los_Angeles", "Etc/UTC", "Europe/Berlin", "America/Chicago" })
    {
        Zone(timezone);
        using var db = Glovebox(path);
        Require(db.GetCollection<ServiceRecord>("service").FindAll().Single().Date == july, $"Service date shifted in {timezone}");
        Require(db.GetCollection<ServiceRecord>("legacyservice").FindAll().Single().Date == july, $"Legacy service date shifted in {timezone}");
        Require(db.GetCollection<GasRecord>("fuel").FindAll().Single().Date == december, $"Fuel date shifted in {timezone}");
        Require(db.GetCollection<GasRecord>("legacyfuel").FindAll().Single().Date == december, $"Legacy fuel date shifted in {timezone}");
        Require(db.GetCollection<ReminderRecord>("reminders").FindAll().Single().Date == december, $"Reminder date shifted in {timezone}");
        Require(db.GetCollection<ReminderRecord>("legacyreminder").FindAll().Single().Date == december, $"Legacy reminder date shifted in {timezone}");
        Require(db.GetCollection<PlanRecord>("plans").FindAll().Single().DateCreated == instant.ToLocalTime(), $"Timestamp behaviour changed in {timezone}");
        db.GetCollection<TaxRecord>("moved").Insert(new TaxRecord { Date = december, Description = timezone });
    }
    using (var db = Glovebox(path))
    {
        Require(db.GetCollection<TaxRecord>("moved").FindAll().All(x => x.Date == december), "A date written while the server was elsewhere shifted");
    }

    // A server that ran somewhere other than UTC before Glovebox kept track: the owner names the zone.
    Zone("America/Denver");
    using (var legacy = Upstream(denverPath))
    {
        legacy.GetCollection<ServiceRecord>("service").Insert(new ServiceRecord { Date = july });
    }
    Zone("America/Chicago");
    using (var db = Glovebox(denverPath))
    {
        Require(db.GetCollection<ServiceRecord>("service").FindAll().Single().Date != july, "Expected the Denver-era date to be unknown without help");
    }
    Environment.SetEnvironmentVariable("GLOVEBOX_PREVIOUS_TIMEZONES", "America/Denver");
    using (var db = Glovebox(denverPath))
    {
        Require(db.GetCollection<ServiceRecord>("service").FindAll().Single().Date == july, "GLOVEBOX_PREVIOUS_TIMEZONES did not recover the Denver-era date");
    }

    Console.WriteLine("Calendar date regression checks passed.");
}
finally
{
    Environment.SetEnvironmentVariable("TZ", oldZone);
    Environment.SetEnvironmentVariable("GLOVEBOX_PREVIOUS_TIMEZONES", null);
    TimeZoneInfo.ClearCachedData();
    foreach (var file in new[] { path, denverPath })
    {
        if (File.Exists(file)) File.Delete(file);
        var logPath = Path.Combine(Path.GetDirectoryName(file)!, $"{Path.GetFileNameWithoutExtension(file)}-log.db");
        if (File.Exists(logPath)) File.Delete(logPath);
    }
}
