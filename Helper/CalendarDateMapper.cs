using System.Reflection;
using LiteDB;

namespace CarCareTracker.Helper;

/// <summary>
/// Glovebox: a record's Date is a calendar day, but LiteDB keeps it as an instant (local midnight,
/// converted to UTC) and converts it back with whatever time zone the server has today. Move the
/// server from UTC to America/Chicago and every older date shows a day early.
///
/// Reading is fixed here; writing is left exactly as upstream does it, so LubeLogger reads every record
/// Glovebox writes (storing UTC midnight instead would show a day early there on servers west of UTC).
///
/// A stored Date that is not midnight in today's zone is checked against the zones this database was
/// written in before (remembered in the database itself, see <see cref="LearnZones"/>) and against
/// UTC, where containers without a TZ setting run. If it is midnight in one of them, that zone's
/// calendar day is the date. Records are not rewritten by being read; saving one stores it the normal
/// way for today's zone. Real timestamps (plans, tokens) are not touched.
///
/// Started from vegasit's pull request #11.
/// </summary>
public static class CalendarDateMapper
{
    public const string MetaCollection = "gloveboxmeta";
    private const string ZonesId = "zones";
    private static volatile TimeZoneInfo[] _otherZones = Array.Empty<TimeZoneInfo>();
    private static int _installed;

    /// <summary>Zones checked after today's, most recent first. UTC is always among them.</summary>
    public static IReadOnlyList<string> OtherZones => _otherZones.Select(z => z.Id).ToList();

    /// <summary>Applies the reading rule to every LiteDB file this process opens. Call before the first one.</summary>
    public static void Install()
    {
        if (Interlocked.Exchange(ref _installed, 1) == 1)
        {
            return;
        }
        var previous = BsonMapper.Global.ResolveMember;
        BsonMapper.Global.ResolveMember = (type, member, mapping) =>
        {
            previous?.Invoke(type, member, mapping);
            if (IsCalendarDate(type, member, mapping.DataType))
            {
                mapping.Deserialize = (value, _) => value.IsDateTime ? FromStorage(value.AsDateTime) : default(DateTime);
            }
        };
        SetZones(Array.Empty<string>());
    }

    // Every stored model names its calendar day "Date"; timestamps have other names (DateCreated, ExpiresOn).
    private static bool IsCalendarDate(Type type, MemberInfo member, Type dataType) =>
        member.Name == "Date" && dataType == typeof(DateTime) && type.Namespace == "CarCareTracker.Models";

    /// <summary>
    /// Reads the zones this database has been written in, adds today's if it is new, and uses them for
    /// reading. Kept in the database file so it travels with backups, restores and copied files.
    /// </summary>
    public static void LearnZones(LiteDatabase db, bool remember = true, ILogger? logger = null)
    {
        try
        {
            var zones = new List<string>();
            if (db.CollectionExists(MetaCollection))
            {
                var doc = db.GetCollection(MetaCollection).FindById(ZonesId);
                if (doc != null && doc["Zones"].IsArray)
                {
                    zones.AddRange(doc["Zones"].AsArray.Where(x => x.IsString).Select(x => x.AsString));
                }
            }
            var today = TimeZoneInfo.Local.Id;
            if (remember && IsRealZone(today) && (zones.Count == 0 || zones[^1] != today))
            {
                zones.Remove(today);
                zones.Add(today);
                db.GetCollection(MetaCollection).Upsert(new BsonDocument
                {
                    ["_id"] = ZonesId,
                    ["Zones"] = new BsonArray(zones.Select(z => new BsonValue(z)))
                });
            }
            SetZones(zones);
        }
        catch (Exception ex)
        {
            logger?.LogWarning(ex, "Could not read the database's time zone history");
        }
    }

    private static bool IsRealZone(string id) => !string.IsNullOrWhiteSpace(id) && id != "Local";

    private static void SetZones(IEnumerable<string> remembered)
    {
        // GLOVEBOX_PREVIOUS_TIMEZONES names zones a server ran in before Glovebox started keeping track.
        var named = (Environment.GetEnvironmentVariable("GLOVEBOX_PREVIOUS_TIMEZONES") ?? string.Empty)
            .Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
        var result = new List<TimeZoneInfo>();
        foreach (var id in remembered.Reverse().Concat(named).Append("UTC"))
        {
            try
            {
                var zone = id == "UTC" ? TimeZoneInfo.Utc : TimeZoneInfo.FindSystemTimeZoneById(id);
                if (!result.Any(z => z.Id == zone.Id))
                {
                    result.Add(zone);
                }
            }
            catch (Exception)
            {
                // A zone this system doesn't know can't be applied; skip it.
            }
        }
        _otherZones = result.ToArray();
    }

    public static DateTime FromStorage(DateTime stored)
    {
        if (stored == DateTime.MinValue || stored == DateTime.MaxValue)
        {
            return stored;
        }
        var local = stored.Kind == DateTimeKind.Utc ? stored.ToLocalTime() : stored;
        if (local.TimeOfDay == TimeSpan.Zero)
        {
            return stored; // midnight here: written in today's zone, the normal case
        }
        var utc = local.ToUniversalTime();
        foreach (var zone in _otherZones)
        {
            var there = TimeZoneInfo.ConvertTimeFromUtc(utc, zone);
            if (there.TimeOfDay == TimeSpan.Zero)
            {
                return new DateTime(there.Year, there.Month, there.Day, 0, 0, 0, DateTimeKind.Local);
            }
        }
        return stored; // carries a real time of day (set through the API); leave it alone
    }
}
