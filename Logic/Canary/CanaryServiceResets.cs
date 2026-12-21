namespace CarCareTracker.Canary
{
    /// <summary>A service reset on the dash that CANary's recordings show: the counter since the service went back to near 0.</summary>
    public sealed class CanaryServiceReset
    {
        public string TripId { get; set; } = string.Empty;
        /// <summary>The drive where the counter first read low (unix seconds).</summary>
        public long Start { get; set; }
        public string Item { get; set; } = string.Empty;
        public string Name { get; set; } = string.Empty;
        public double From { get; set; }
        public double To { get; set; }
        public double? OdoKm { get; set; }
        /// <summary>Reset while the car was switched on, rather than between two drives.</summary>
        public bool During { get; set; }
    }

    /// <summary>
    /// Finds the car's own service counters going back to near 0 (Volkswagen's oil wear counter, "service":
    /// {"measures": "since"} in the profile): between two drives, or during one, as when a workshop resets the
    /// oil service with the ignition on. A drop counts when the counter had reached at least 20 and fell to a
    /// quarter of that or less.
    /// </summary>
    public static class CanaryServiceResets
    {
        public const double MinBefore = 20;

        public static List<CanaryServiceReset> Find(IEnumerable<CanaryTrip> trips)
        {
            var result = new List<CanaryServiceReset>();
            var last = new Dictionary<string, double>();
            foreach (var trip in trips.Where(t => t.Start > 0).OrderBy(t => t.Start))
            {
                foreach (var count in trip.ServiceCounts)
                {
                    double? from = null, to = null;
                    bool during = false;
                    if (count.First >= MinBefore && Dropped(count.First, count.Min))
                    {
                        (from, to, during) = (count.First, count.Min, true);
                    }
                    else if (last.TryGetValue(count.Item, out double before) && before >= MinBefore && Dropped(before, count.First))
                    {
                        (from, to) = (before, count.First);
                    }
                    if (from != null && to != null)
                    {
                        result.Add(new CanaryServiceReset
                        {
                            TripId = trip.Id,
                            Start = trip.Start,
                            Item = count.Item,
                            Name = count.Name,
                            From = from.Value,
                            To = to.Value,
                            OdoKm = trip.OdoStartKm is > 0 ? trip.OdoStartKm : null,
                            During = during
                        });
                    }
                    last[count.Item] = count.Last;
                }
            }
            return result;
        }

        private static bool Dropped(double before, double after) => after <= before * 0.25 && before - after >= MinBefore;
    }
}
