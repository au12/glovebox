import Foundation

/// When things are due, in words. A port of the web's GloveboxFormat (Helper/GloveboxFormat.cs) and the
/// Android app's data/Due.kt, so the phone and the web page say the same thing about the same reminder.
enum Due {
    private static var utc: Calendar = {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone(identifier: "UTC")!
        return c
    }()

    /// yyyy-MM-dd (the first ten characters) as a day, or nil.
    static func parseDate(_ s: String?) -> DateComponents? {
        guard let s, s.count >= 10 else { return nil }
        let parts = s.prefix(10).split(separator: "-", omittingEmptySubsequences: false)
        guard parts.count == 3, parts[0].count == 4, parts[1].count == 2, parts[2].count == 2,
              let y = Int(parts[0]), let m = Int(parts[1]), let d = Int(parts[2]), (1...12).contains(m), (1...31).contains(d), y > 0 else { return nil }
        let comps = DateComponents(year: y, month: m, day: d)
        guard let date = utc.date(from: comps), utc.component(.day, from: date) == d else { return nil }
        return comps
    }

    /// Days from [today] (in the phone's own calendar) to the day [comps] names.
    static func daysBetween(_ today: Date, _ comps: DateComponents) -> Int {
        let local = Calendar.current.dateComponents([.year, .month, .day], from: today)
        guard let a = utc.date(from: local), let b = utc.date(from: comps) else { return 0 }
        let days = (b.timeIntervalSince(a) / 86_400).rounded()
        return Int(min(max(days, -100_000), 100_000))
    }

    /// The item as it stands today. The phone may have synced days ago: the days left are counted from the due
    /// date, the distance from the car's odometer, and an item whose day or distance has come is overdue.
    static func live(_ d: GDue, odometer: Int, today: Date = Date()) -> GDue {
        var out = d
        let date = parseDate(d.dueDate)
        if let date { out.dueDays = daysBetween(today, date) }
        if let target = d.dueOdometer, odometer > 0 { out.dueDistance = Int(min(max(Int64(target) - Int64(odometer), -10_000_000), 10_000_000)) }
        // The server calls a reminder overdue from the morning of its day, and once the odometer has passed its mark.
        let passed = (d.hasDate && (date != nil ? out.dueDays <= 0 : out.dueDays < 0)) || (d.hasOdometer && out.dueDistance < 0)
        let drift = d.hasDate ? d.dueDays - out.dueDays : 0
        out.estimatedDays = d.estimatedDays.map { $0 - drift }
        if passed { out.urgency = .pastDue; out.status = .overdue }
        return out
    }

    private static let integer: NumberFormatter = { let f = NumberFormatter(); f.numberStyle = .decimal; f.maximumFractionDigits = 0; return f }()

    static func distance(_ value: Int, _ unit: String) -> String { "\(integer.string(from: NSNumber(value: value)) ?? String(value)) \(unit)" }

    private static func years(_ days: Int) -> String {
        let y = (Double(days) / 365.25 * 10).rounded() / 10
        return y == y.rounded() ? String(Int(y)) : String(y)
    }

    /// "in 12 days", "in 3 weeks", "tomorrow", "today".
    static func inDays(_ days: Int) -> String {
        if days <= 0 { return "today" }
        if days == 1 { return "tomorrow" }
        if days < 14 { return "in \(days) days" }
        if days < 60 { return "in \(Int((Double(days) / 7).rounded())) weeks" }
        if days < 730 { let m = Int((Double(days) / 30.4375).rounded()); return m <= 1 ? "in 1 month" : "in \(m) months" }
        return "in \(years(days)) years"
    }

    /// "3 days", "2 weeks", "4 months" (for overdue phrasing).
    static func span(_ days: Int) -> String {
        let n = days == Int.min ? Int.max : min(abs(days), 1_000_000)
        if n == 1 { return "1 day" }
        if n < 14 { return "\(n) days" }
        if n < 60 { return "\(Int((Double(n) / 7).rounded())) weeks" }
        if n < 730 { let m = Int((Double(n) / 30.4375).rounded()); return m <= 1 ? "1 month" : "\(m) months" }
        return "\(years(n)) years"
    }

    /// "Due in 480 mi", "Overdue by 3 days", "Due in 480 mi or 3 weeks".
    static func headline(_ d: GDue, unit: String) -> String {
        if d.status == .overdue || d.urgency == .pastDue {
            // by its date when the day has come, otherwise by distance
            if d.hasDate && d.dueDays <= 0 { return d.dueDays == 0 ? "Due today" : "Overdue by \(span(d.dueDays))" }
            if d.hasOdometer { return d.dueDistance == 0 ? "Due now" : "Overdue by \(distance(d.dueDistance == Int.min ? Int.max : abs(d.dueDistance), unit))" }
            return "Overdue"
        }
        var parts: [String] = []
        if d.hasOdometer { parts.append(d.dueDistance <= 0 ? "now" : distance(d.dueDistance, unit)) }
        if d.hasDate { parts.append(String(inDays(d.dueDays).trimmingPrefix("in "))) }
        if parts.isEmpty { return "Due" }
        let joined = parts.joined(separator: " or ")
        return ["today", "tomorrow", "now"].contains(joined) ? "Due \(joined)" : "Due in \(joined)"
    }

    /// Compact phrase for tight spaces: "in 2,353 mi", "today", "overdue by 3 days".
    static func short(_ d: GDue, unit: String) -> String {
        let h = headline(d, unit: unit)
        if h.hasPrefix("Due in ") { return String(h.dropFirst(4)) }
        if h.hasPrefix("Due ") { return String(h.dropFirst(4)) }
        return h.prefix(1).lowercased() + h.dropFirst()
    }

    /// "at 49,000 mi or on 3/12/2027".
    static func target(_ d: GDue, unit: String) -> String {
        var parts: [String] = []
        if let o = d.dueOdometer { parts.append("at \(distance(o, unit))") }
        if let c = parseDate(d.dueDate) { parts.append("on \(shortDate(c))") }
        return parts.joined(separator: " or ")
    }

    /// "about 4 months at your pace", for an item due by distance only.
    static func pace(_ d: GDue) -> String? {
        guard let est = d.estimatedDays, d.hasOdometer, !d.hasDate, d.status != .overdue, est > 0 else { return nil }
        return "about \(inDays(est).trimmingPrefix("in ")) at your pace"
    }

    /// "Heads-up 1,000 mi early", shown while an item is still far off.
    static func headsUp(_ d: GDue, unit: String) -> String? {
        guard d.status == .info || d.status == .ok else { return nil }
        var parts: [String] = []
        if d.hasOdometer && d.headsUpDistance > 0 { parts.append(distance(d.headsUpDistance, unit)) }
        if d.hasDate && d.headsUpDays > 0 { parts.append("\(d.headsUpDays) days") }
        return parts.isEmpty ? nil : "Heads-up \(parts.joined(separator: " / ")) early"
    }

    static func shortDate(_ c: DateComponents) -> String {
        guard let date = utc.date(from: c) else { return "" }
        let f = DateFormatter()
        f.timeZone = TimeZone(identifier: "UTC")
        f.dateStyle = .short
        return f.string(from: date)
    }

    /// A yyyy-MM-dd from the server the way this phone writes dates; anything else comes back as it was.
    static func shortDate(_ iso: String?) -> String { parseDate(iso).map { shortDate($0) } ?? (iso ?? "") }

    /// "Nov 3" and "2026", for the date column of a list.
    static func monthDay(_ iso: String?) -> (String, String) {
        guard let c = parseDate(iso), let date = utc.date(from: c) else { return (iso ?? "", "") }
        let f = DateFormatter()
        f.timeZone = TimeZone(identifier: "UTC")
        f.setLocalizedDateFormatFromTemplate("MMMd")
        return (f.string(from: date), String(c.year ?? 0))
    }

    /// Today as yyyy-MM-dd in the phone's calendar.
    static func iso(_ date: Date = Date()) -> String {
        let c = Calendar.current.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", c.year ?? 0, c.month ?? 0, c.day ?? 0)
    }

    /// A yyyy-MM-dd as a Date at noon in the phone's calendar (for date pickers).
    static func date(_ iso: String?) -> Date? {
        guard let c = parseDate(iso) else { return nil }
        var comps = c
        comps.hour = 12
        return Calendar.current.date(from: comps)
    }
}

/// Service goals (0.9): a port of the server's Logic/Goals/GoalNesting.cs, so the phone folds and ticks the same
/// lines as the web page, counted for today even offline. Change it, Due.kt (Goals) and GoalNesting.cs together.
///
/// - A line folds into its job's row when it isn't due any sooner than the job; one that comes up sooner keeps
///   its own row, so nothing that needs doing first is hidden.
/// - A line is due with the job (ticked when the job is logged) when it is already due, or comes up within
///   `togetherDays` days (or `togetherDistance` of the car's unit) of it.
enum Goals {
    static let togetherDays = 30
    static let togetherDistance = 1000

    static func together(_ job: GDue, _ line: GDue) -> Bool {
        if line.urgency != .notUrgent { return true }
        if let j = job.estimatedDays, let l = line.estimatedDays { return l - j <= togetherDays }
        if job.hasOdometer && line.hasOdometer { return line.dueDistance - job.dueDistance <= togetherDistance }
        if job.hasDate && line.hasDate { return line.dueDays - job.dueDays <= togetherDays }
        return false
    }

    /// `items` soonest first, as the sync sends them (every reminder on its own row). Returns the rows to show.
    static func nest(_ items: [GDue]) -> [GDue] {
        guard items.contains(where: \.isGoalParent) else { return items }
        var jobs: [Int: GDue] = [:]
        for d in items where d.isGoalParent { jobs[d.id] = d }
        var folded = Set<Int>()
        var jobRows: [Int: GDue] = [:]
        for (id, job) in jobs {
            let lines = items
                .filter { $0.isGoalLine && $0.goalParentId == id && $0.goalId == job.goalId }
                .sorted { a, b in a.sortKey != b.sortKey ? a.sortKey < b.sortKey : a.description < b.description }
                .map { GoalLine(due: $0, dueWith: together(job, $0), nested: $0.sortKey >= job.sortKey) }
            for line in lines where line.nested { folded.insert(line.due.id) }
            var row = job
            row.goalLines = lines
            jobRows[id] = row
        }
        return items.filter { !folded.contains($0.id) }.map { d in
            if let row = jobRows[d.id] { return row }
            if d.isGoalLine, let parent = d.goalParentId, let job = jobs[parent] {
                var line = d
                line.goalName = job.description
                return line
            }
            return d
        }
    }

    /// What a logged job's notes say about its lines. `notDone` holds only lines that were due with the job.
    static func note(kind: String, done: [String], notDone: [String]) -> String {
        let inspection = kind == "inspection"
        var parts: [String] = []
        if !done.isEmpty { parts.append((inspection ? "Passed: " : "Done: ") + done.joined(separator: ", ")) }
        if !notDone.isEmpty { parts.append((inspection ? "Failed (still due): " : "Not done (still due): ") + notDone.joined(separator: ", ")) }
        return parts.joined(separator: "\n")
    }

    /// Notes the person wrote, then the checklist, a blank line apart.
    static func withNote(_ notes: String, _ checklist: String) -> String {
        [notes.trimmingCharacters(in: .whitespacesAndNewlines), checklist].filter { !$0.isEmpty }.joined(separator: "\n\n")
    }

    /// What a description field suggests for `typed`: names that contain it (those that start with it first), from
    /// what the car had done lately and then the shared list, without repeats or the name already typed.
    static func suggestions(recent: [String], catalog: [String], typed: String, limit: Int = 6) -> [String] {
        var seen = Set<String>()
        let all = (recent + catalog).filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty && seen.insert($0.lowercased()).inserted }
        let t = typed.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if t.isEmpty { return Array(all.prefix(limit)) }
        let matches = all.filter { $0.lowercased().contains(t) && $0.lowercased() != t }
        let starts = matches.filter { $0.lowercased().hasPrefix(t) }
        let rest = matches.filter { !$0.lowercased().hasPrefix(t) }
        return Array((starts + rest).prefix(limit))
    }
}
