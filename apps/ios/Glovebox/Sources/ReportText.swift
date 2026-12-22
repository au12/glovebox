import Foundation

/// The words of a debug report: the records of the phone, CANary and the server in one order, and a summary that
/// already says where a drive gets stuck. Plain Swift; the same report as the Android app's `debug/DebugReport.kt`.
enum ReportText {
    private static let timelineBytes = 12 * 1024 * 1024

    /// All records in one order by time, each line saying whose it is. The newest that fit.
    static func timeline(_ records: [(who: String, text: String)]) -> String {
        var all: [(time: Substring, line: String)] = []
        for (who, text) in records {
            let name = who.padding(toLength: 6, withPad: " ", startingAt: 0)
            for l in text.split(separator: "\n") where l.utf8.count > 24 {
                let time = l.prefix(24)
                all.append((time, "\(time) \(name)\(l.dropFirst(24))"))
            }
        }
        // in the order they came where the times are equal
        let sorted = all.enumerated().sorted { a, b in a.element.time != b.element.time ? a.element.time < b.element.time : a.offset < b.offset }
        var size = 0, from = sorted.count
        while from > 0 && size < timelineBytes {
            from -= 1
            size += sorted[from].element.line.utf8.count + 1
        }
        return sorted[from...].map(\.element.line).joined(separator: "\n")
    }

    /// `head`: what is known about the app and the phone, a sentence each.
    static func summary(head: [String], checks: [Check], carried: [Carried], timeline: String, files: [String], now: Double = Date().timeIntervalSince1970) -> String {
        var b: [String] = []
        func l(_ s: String = "") { b.append(s) }
        l("# Glovebox phone report, \(Trace.time(now).prefix(16).replacingOccurrences(of: "T", with: " "))Z")
        l()
        head.forEach { l($0) }
        l()
        l("## From the car to Glovebox, step by step")
        l()
        l("| Step | | What it says |")
        l("|---|---|---|")
        for c in checks { l("| \(c.title) | \(word(c.verdict)) | \(c.text) |") }
        for c in carried {
            l()
            l("## Carried from \(c.device)")
            l()
            l("Car \(c.vehicleId)\(c.picked ? " (picked by hand)" : ""), CANary \(c.firmware.isEmpty ? "?" : c.firmware), last list \(c.seenAt > 0 ? Trace.time(c.seenAt) : "never"), check-in taken " +
                "\(c.checkinAt > 0 ? Trace.time(Double(c.checkinAt)) : "never") and \(c.checkinDelivered ? "delivered" : "NOT delivered"); \(c.waiting) still on CANary.")
            if c.drives.isEmpty { continue }
            l()
            l("| Drive | Stage | On the phone | At the server | Tries | Error |")
            l("|---|---|---|---|---|---|")
            for d in c.drives.prefix(25) {
                l("| \(d.id)\(d.recording ? " (recording)" : "") | \(d.stage.rawValue)\(d.told ? ", CANary told" : "") | \(d.have) of \(d.size) B | \(d.sent) B | \(d.tries) | \(d.error) |")
            }
        }
        let lines = timeline.split(separator: "\n")
        if let first = lines.first, let last = lines.last {
            let drops = lines.filter { $0.contains(" ble state=0 ") || $0.contains("dropping the connection") }
            var reasons: [String: Int] = [:]
            for d in drops {
                if let r = d.range(of: "dropping the connection: ") { reasons[String(d[r.upperBound...]), default: 0] += 1 }
                else if let a = d.firstIndex(of: "("), let z = d.lastIndex(of: ")"), a < z { reasons[String(d[d.index(after: a)..<z]), default: 0] += 1 }
            }
            let why = reasons.sorted { $0.value != $1.value ? $0.value > $1.value : $0.key < $1.key }.map { "\($0.value)x \($0.key)" }.joined(separator: "; ")
            l()
            l("## In the record")
            l()
            l("\(lines.count) lines, from \(first.prefix(24)) to \(last.prefix(24)).")
            l("Connections made: \(lines.filter { $0.contains(" ble ready after ") }.count); ended: \(drops.count)\(why.isEmpty ? "" : " (\(why))").")
            let slow = lines.filter { $0.contains(" link ") && (milliseconds($0) ?? 0) > 8000 }.count
            if slow > 0 { l("Answers that took over 8 s: \(slow).") }
            let http = lines.filter { $0.contains("phone ") && $0.contains(" http id=") }
            l("Requests to the server: \(http.count), failed: \(http.filter { $0.range(of: "-> (0|[45][0-9][0-9]) ", options: .regularExpression) != nil }.count).")
            let trouble = ["stopped:", "failed", "refused", "no answer", "starting over", "crash", "damaged", " error ", "dropping"]
            let bad = lines.filter { x in trouble.contains { x.contains($0) } }.suffix(25)
            if !bad.isEmpty {
                l()
                l("The newest lines that look like trouble:")
                l()
                bad.forEach { l("    \($0.prefix(260))") }
            }
        }
        if !files.isEmpty {
            l()
            l("## Files")
            l()
            files.forEach { l("- `\($0)`") }
        }
        return b.joined(separator: "\n") + "\n"
    }

    private static func word(_ v: Verdict) -> String {
        switch v {
        case .good: return "good"
        case .busy: return "busy"
        case .warn: return "**look**"
        case .bad: return "**PROBLEM**"
        case .unknown: return "unknown"
        }
    }

    /// "… in 1234 ms" at the end of a line.
    private static func milliseconds(_ l: Substring) -> Int? {
        guard l.hasSuffix(" ms"), let r = l.range(of: " in ", options: .backwards) else { return nil }
        return Int(l[r.upperBound...].dropLast(3))
    }

    /// The last crashes in a line each, for the top of the summary: what the app's and CANary's own parts of the report say.
    static func crashes(_ parts: [(name: String, text: String)]) -> [String] {
        func part(_ name: String) -> String? { parts.first { $0.name == name }?.text }
        var out: [String] = []
        if let line = part("phone/crash-stack.txt")?.split(separator: "\n").first { out.append("The app's last crash: \(line). Where in the code is in `phone/crash-stack.txt`.") }
        if let line = part("phone/crash.txt")?.split(separator: "\n").prefix(2).joined(separator: ": "), !line.isEmpty { out.append("The app's last unexpected end: \(line).") }
        if let bundle = part("canary/bundle.json"), let o = (try? JSONSerialization.jsonObject(with: Data(bundle.utf8))) as? [String: Any], let line = (o["crash"] as? [String])?.first {
            out.append("CANary's last crash: \(line). Where in the code is in `canary/bundle.json`.")
        }
        return out
    }

    /// The pairing code is a key too.
    static func withoutCode(_ json: String) -> String {
        json.replacingOccurrences(of: "(\"(?:code|link_code)\"\\s*:\\s*\")[0-9]{6}", with: "$1······", options: .regularExpression)
    }

    static let readme = """
    Glovebox debug report from a phone. Start with summary.md: it goes through a drive's way from the car to
    Glovebox and says where it gets stuck.

    summary.md            the steps, what the phone carries, and the newest lines that look like trouble
    timeline.log          the phone's record, CANary's and the server's in one order. UTC, whose line it is, a
                          category, what happened:
                            phone   ble (the radio: states, signal, how often the two talk), link (every request to
                                    CANary, its size and time), courier (drives copied), deliver and http (the
                                    server), app (starts, Bluetooth, being nearby), mark, crash
                            canary  link, ble, outbox, http, net, car, pwr, sys (memory, stacks, the longest step)
                            server  http (id= is the number in the phone's line), canary, log, warn, error
    checks.json           the steps as data
    phone/                state of the app and the phone, the activity list, the system's own log of this app, and if
                          there was one the last crash (crash-stack.txt says where; `swift demangle` reads the names)
    canary/               what CANary had to hand over, its connections, and its support bundle
    server/               the server's own report

    Left out: the server's address, keys, passwords, pairing codes, Wi-Fi names, the account's name, email
    addresses, full Bluetooth addresses and the last six characters of a VIN.
    """
}
