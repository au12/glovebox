using CarCareTracker.Models;
using LiteDB;

namespace CarCareTracker.Helper;

public static class CalendarDateMapper
{
    public static BsonMapper Create()
    {
        var mapper = new BsonMapper();
        mapper.ResolveMember = (type, member, mapping) =>
        {
            // These Date properties are calendar days, not instants. Do not apply this
            // mapping to timestamps (tokens, plans, notification state, etc.).
            if (member.Name != nameof(GenericRecord.Date) ||
                mapping.DataType != typeof(DateTime) ||
                !(typeof(GenericRecord).IsAssignableFrom(type) ||
                  type == typeof(GasRecord) ||
                  type == typeof(OdometerRecord) ||
                  type == typeof(ReminderRecord) ||
                  type == typeof(InspectionRecord) ||
                  type == typeof(SupplyRecord) ||
                  type == typeof(TaxRecord)))
            {
                return;
            }

            mapping.Serialize = (value, _) => new BsonValue(ToStorage((DateTime)value));
            mapping.Deserialize = (value, _) => FromStorage(value.AsDateTime);
        };
        return mapper;
    }

    private static DateTime ToStorage(DateTime date)
    {
        if (date == DateTime.MinValue || date == DateTime.MaxValue)
        {
            return date;
        }

        // Keep the selected calendar day; no local-to-UTC time conversion.
        return DateTime.SpecifyKind(date.Date, DateTimeKind.Utc);
    }

    private static DateTime FromStorage(DateTime stored)
    {
        if (stored == DateTime.MinValue || stored == DateTime.MaxValue)
        {
            return stored;
        }

        // LiteDB may return a local time for a UTC BSON value. Recover its UTC
        // representation to recognize midnight dates, including older records
        // written while the application ran in UTC.
        var utc = stored.ToUniversalTime();
        var day = utc.TimeOfDay == TimeSpan.Zero
            ? utc.Date
            // Backward compatibility for legacy dates saved at local midnight.
            : stored.ToLocalTime().Date;
        return DateTime.SpecifyKind(day, DateTimeKind.Unspecified);
    }
}
