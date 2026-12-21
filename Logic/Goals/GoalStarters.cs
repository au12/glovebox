using CarCareTracker.Models;

namespace CarCareTracker.Logic
{
    /// <summary>
    /// The built-in starters for service goals, with schedules in the vehicle's own unit. They are a
    /// sensible place to begin, not a manufacturer's schedule: every interval and line can be changed
    /// before the goal is made, and afterwards on the reminders themselves.
    /// </summary>
    public static class GoalStarters
    {
        public const string Custom = "custom";

        /// <param name="unit">"mi", "km" or "h" (a vehicle that counts hours).</param>
        public static List<GoalStarter> For(string unit)
        {
            bool km = unit == "km";
            bool hours = unit == "h";
            int D(int miles, int kilometres, int hrs) => hours ? hrs : km ? kilometres : miles;
            GoalInterval Every(int miles, int kilometres, int hrs, int months) => new GoalInterval { Distance = D(miles, kilometres, hrs), Months = months };
            GoalInterval Months(int months) => new GoalInterval { Months = months };

            return new List<GoalStarter>
            {
                new GoalStarter
                {
                    Key = "oil",
                    Name = "Oil change",
                    Help = "Oil and filter, with the jobs that usually ride along.",
                    Every = Every(5000, 8000, 100, 6),
                    Lines = new List<GoalStarterLine>
                    {
                        new GoalStarterLine { Name = "Oil filter" },
                        new GoalStarterLine { Name = "Tire rotation" },
                        new GoalStarterLine { Name = "Engine air filter", Every = Every(15000, 24000, 300, 24) },
                        new GoalStarterLine { Name = "Cabin air filter", Every = Every(15000, 24000, 300, 12), Suggested = false }
                    }
                },
                new GoalStarter
                {
                    Key = "brakes",
                    Name = "Brake check",
                    Help = "Pads looked at on a schedule, fluid on its own.",
                    Every = Every(12000, 20000, 250, 12),
                    Lines = new List<GoalStarterLine>
                    {
                        new GoalStarterLine { Name = "Front brake pads" },
                        new GoalStarterLine { Name = "Rear brake pads" },
                        new GoalStarterLine { Name = "Brake fluid flush", Every = Months(24) }
                    }
                },
                new GoalStarter
                {
                    Key = "inspection",
                    Name = "State inspection",
                    Kind = ServiceGoalKinds.Inspection,
                    Help = "Each inspection point is a line. One that fails stays due until it is fixed.",
                    Every = Months(12),
                    Lines = new List<GoalStarterLine>
                    {
                        new GoalStarterLine { Name = "Lights and signals" },
                        new GoalStarterLine { Name = "Horn" },
                        new GoalStarterLine { Name = "Wipers and washers" },
                        new GoalStarterLine { Name = "Tires and tread" },
                        new GoalStarterLine { Name = "Brakes" },
                        new GoalStarterLine { Name = "Emissions" }
                    }
                },
                new GoalStarter
                {
                    Key = "major",
                    Name = "Major service",
                    Help = "The big interval: plugs, fluids and belts.",
                    Every = Every(60000, 100000, 1000, 60),
                    Lines = new List<GoalStarterLine>
                    {
                        new GoalStarterLine { Name = "Spark plugs" },
                        new GoalStarterLine { Name = "Coolant flush" },
                        new GoalStarterLine { Name = "Transmission fluid" },
                        new GoalStarterLine { Name = "Drive belts" }
                    }
                },
                new GoalStarter
                {
                    Key = Custom,
                    Name = string.Empty,
                    Help = "Your own job and lines.",
                    Every = Every(5000, 8000, 100, 6),
                    Lines = new List<GoalStarterLine>()
                }
            };
        }

        public static GoalStarter? Find(string unit, string? key) =>
            string.IsNullOrWhiteSpace(key) ? null : For(unit).FirstOrDefault(x => string.Equals(x.Key, key.Trim(), StringComparison.OrdinalIgnoreCase));

        /// <summary>Upstream's interval fields for a distance and a number of months.</summary>
        public static void ApplyInterval(ReminderRecordInput input, GoalInterval every)
        {
            input.Metric = every.Metric;
            if (every.HasDistance && Enum.IsDefined(typeof(ReminderMileageInterval), every.Distance) && every.Distance != 0)
            {
                input.ReminderMileageInterval = (ReminderMileageInterval)every.Distance;
                input.CustomMileageInterval = 0;
            }
            else
            {
                input.ReminderMileageInterval = ReminderMileageInterval.Other;
                input.CustomMileageInterval = every.HasDistance ? every.Distance : 0;
            }
            if (every.HasMonths && Enum.IsDefined(typeof(ReminderMonthInterval), every.Months) && every.Months != 0)
            {
                input.ReminderMonthInterval = (ReminderMonthInterval)every.Months;
                input.CustomMonthInterval = 0;
            }
            else
            {
                input.ReminderMonthInterval = ReminderMonthInterval.Other;
                input.CustomMonthInterval = every.HasMonths ? every.Months : 0;
                input.CustomMonthIntervalUnit = ReminderIntervalUnit.Months;
            }
        }

        /// <summary>The interval a reminder repeats at, in the same terms (null when it doesn't repeat).</summary>
        public static GoalInterval? IntervalOf(ReminderRecord reminder)
        {
            if (!reminder.IsRecurring)
            {
                return null;
            }
            int distance = reminder.Metric == ReminderMetric.Date ? 0
                : reminder.ReminderMileageInterval != ReminderMileageInterval.Other ? (int)reminder.ReminderMileageInterval : reminder.CustomMileageInterval;
            int months = 0;
            if (reminder.Metric != ReminderMetric.Odometer)
            {
                if (reminder.ReminderMonthInterval != ReminderMonthInterval.Other)
                {
                    months = (int)reminder.ReminderMonthInterval;
                }
                else if (reminder.CustomMonthIntervalUnit == ReminderIntervalUnit.Months)
                {
                    months = reminder.CustomMonthInterval;
                }
                else if (reminder.CustomMonthInterval > 0)
                {
                    months = Math.Max(1, (int)Math.Round(reminder.CustomMonthInterval / 30.4375));
                }
            }
            return new GoalInterval { Distance = Math.Max(0, distance), Months = Math.Max(0, months) };
        }

        /// <summary>
        /// When a new reminder is first due: counted from the last time the same job was logged on this car
        /// (a service, repair or upgrade record with the same description), otherwise from today and the
        /// current odometer. A job last done longer ago than its interval comes out due now, which is true.
        /// </summary>
        public static (DateTime Date, int Odometer) FirstDue(GoalInterval every, DateTime today, int odometer, (DateTime Date, int Odometer)? lastDone)
        {
            var fromDate = lastDone?.Date.Date ?? today.Date;
            var fromOdometer = lastDone.HasValue && lastDone.Value.Odometer > 0 ? lastDone.Value.Odometer : odometer;
            var date = every.HasMonths ? fromDate.AddMonths(every.Months) : today.Date.AddYears(1);
            var due = every.HasDistance ? Math.Max(0, fromOdometer) + every.Distance : 0;
            return (date, due);
        }
    }
}
