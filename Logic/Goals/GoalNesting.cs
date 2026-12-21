using CarCareTracker.Models;

namespace CarCareTracker.Logic
{
    /// <summary>
    /// How a goal's reminders show up in a list of what's due. Pure functions over the due items that
    /// GloveboxHelper.GetDueItems already worked out, so every page, the phone sync and ntfy agree.
    ///
    /// The rules, mirrored in the phone apps (Due.kt / Due.swift, change all three together):
    /// - A line is nested inside its main reminder's row when it isn't due any sooner than the main
    ///   reminder (its sort key is the same or later). A line that comes up sooner keeps a row of its
    ///   own, so nothing that needs doing first is ever hidden.
    /// - A line is "due with" the main reminder (ticked when the job is logged) when it is already due,
    ///   or comes up within <see cref="TogetherDays"/> days (or <see cref="TogetherDistance"/> miles,
    ///   kilometres or hours) of it.
    /// - A goal whose main reminder no longer exists does nothing: its lines show as ordinary reminders.
    /// </summary>
    public static class GoalNesting
    {
        public const int TogetherDays = 30;
        public const int TogetherDistance = 1000;

        /// <summary>
        /// Marks the goal reminders in <paramref name="items"/> (sorted soonest first) and, when
        /// <paramref name="nest"/> is set, moves lines that aren't due any sooner into their main
        /// reminder's row. Returns the list to show, still soonest first.
        /// </summary>
        public static List<DueItem> Apply(List<DueItem> items, IReadOnlyList<ServiceGoal> goals, bool nest)
        {
            if (goals.Count == 0 || items.Count == 0)
            {
                return items;
            }
            var byId = new Dictionary<int, DueItem>();
            foreach (var item in items)
            {
                byId[item.Id] = item;
            }
            var hidden = new HashSet<int>();
            foreach (var goal in goals)
            {
                if (!byId.TryGetValue(goal.ParentReminderId, out var parent) || parent.GoalId != null)
                {
                    continue;
                }
                parent.GoalId = goal.Id;
                parent.GoalKind = ServiceGoalKinds.Normalize(goal.Kind);
                parent.GoalParentId = 0;
                parent.GoalItems = new List<DueItem>();
                parent.GoalLines = new List<DueItem>();
                foreach (var lineId in goal.Items)
                {
                    if (lineId == parent.Id || !byId.TryGetValue(lineId, out var line) || line.GoalId != null)
                    {
                        continue;
                    }
                    line.GoalId = goal.Id;
                    line.GoalKind = parent.GoalKind;
                    line.GoalParentId = parent.Id;
                    line.GoalName = parent.Description;
                    line.DueWithParent = DueTogether(parent, line);
                    parent.GoalLines.Add(line);
                    if (nest && line.SortKey >= parent.SortKey)
                    {
                        parent.GoalItems.Add(line);
                        hidden.Add(line.Id);
                    }
                }
                parent.GoalLines = parent.GoalLines.OrderBy(x => x.SortKey).ThenBy(x => x.Description).ToList();
                parent.GoalItems = parent.GoalItems.OrderBy(x => x.SortKey).ThenBy(x => x.Description).ToList();
            }
            return hidden.Count == 0 ? items : items.Where(x => !hidden.Contains(x.Id)).ToList();
        }

        /// <summary>Is the line due close enough to the main reminder to be done in the same visit?</summary>
        public static bool DueTogether(DueItem parent, DueItem line)
        {
            if (line.Urgency != ReminderUrgency.NotUrgent)
            {
                return true;
            }
            if (parent.EstimatedDays.HasValue && line.EstimatedDays.HasValue)
            {
                return line.EstimatedDays.Value - parent.EstimatedDays.Value <= TogetherDays;
            }
            if (parent.HasOdometer && line.HasOdometer)
            {
                return line.DueMileage - parent.DueMileage <= TogetherDistance;
            }
            if (parent.HasDate && line.HasDate)
            {
                return line.DueDays - parent.DueDays <= TogetherDays;
            }
            return false;
        }

        /// <summary>
        /// The lines a goal's notes should list when it is logged: which were done and which weren't
        /// ("not done" for a service, "failed" for an inspection). Callers pass as "not done" only lines that
        /// were due with the job. Empty when there's nothing to say.
        /// </summary>
        public static string ChecklistNote(string kind, IEnumerable<string> done, IEnumerable<string> notDone, Func<string, string>? translate = null)
        {
            translate ??= x => x;
            var doneList = done.Where(x => !string.IsNullOrWhiteSpace(x)).ToList();
            var notDoneList = notDone.Where(x => !string.IsNullOrWhiteSpace(x)).ToList();
            var lines = new List<string>();
            if (doneList.Count > 0)
            {
                lines.Add(translate(kind == ServiceGoalKinds.Inspection ? "Passed" : "Done") + ": " + string.Join(", ", doneList));
            }
            if (notDoneList.Count > 0)
            {
                lines.Add(translate(kind == ServiceGoalKinds.Inspection ? "Failed (still due)" : "Not done (still due)") + ": " + string.Join(", ", notDoneList));
            }
            return string.Join("\n", lines);
        }
    }
}
