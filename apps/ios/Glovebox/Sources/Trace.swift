import Foundation

/// Debug mode's record on the phone: one line per event, with the time in UTC to the millisecond, a category
/// and what happened. Off (the normal state) it costs one check of `on` and writes nothing. Glovebox's server
/// and CANary write their records with the same kind of line, so the three can be put in one order by time.
///
/// CANary's own record is kept beside the phone's while the two are connected, so what led up to a lost
/// connection is on the phone even when CANary can't be reached afterwards.
///
/// Plain Swift; the same as the Android app's `debug/Trace.kt`, change both together.
enum Trace {
    private static let maxFile = 8 * 1024 * 1024
    private static let maxTotal = 48 * 1024 * 1024
    private static let keepDays = 14.0

    private(set) static var on = false

    private static var folder: URL?
    private static let lock = NSLock()
    private static var waiting: [(file: String, line: String)] = []
    private static var newest: [String] = []
    private static let writer = DispatchQueue(label: "com.au12.glovebox.trace", qos: .utility)
    private static var scheduled = false
    private static var pruned = 0.0

    private static let stamp: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = TimeZone(identifier: "UTC")
        f.dateFormat = "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'"
        return f
    }()

    static func open(_ folder: URL, enabled: Bool) {
        self.folder = folder
        on = enabled
    }

    static func set(_ enabled: Bool) {
        if enabled {
            on = true
            write("debug", "switched on")
        } else {
            write("debug", "switched off")
            on = false
            flush()
        }
    }

    /// Notes an event. The text is only put together while debug mode is on.
    static func log(_ category: String, _ text: @autoclosure () -> String) {
        if on { write(category, text()) }
    }

    /// `seconds` since 1970, as every record writes it.
    static func time(_ seconds: Double) -> String { stamp.string(from: Date(timeIntervalSince1970: seconds)) }

    static func write(_ category: String, _ text: String, at: Double = Date().timeIntervalSince1970) {
        guard on else { return }
        put("phone", "\(time(at)) \(category) \(clean(text))")
    }

    /// Lines of CANary's own record, already given the phone's time.
    static func device(_ lines: [String]) {
        if lines.isEmpty { return }
        let cleaned = lines.map { ("canary", clean($0)) }
        lock.lock()
        waiting += cleaned.map { (file: $0.0, line: $0.1) }
        lock.unlock()
        schedule()
    }

    private static func put(_ file: String, _ line: String) {
        lock.lock()
        waiting.append((file, line))
        newest.append(line)
        if newest.count > 300 { newest.removeFirst(newest.count - 300) }
        lock.unlock()
        schedule()
    }

    private static func schedule() {
        lock.lock()
        let already = scheduled
        scheduled = true
        lock.unlock()
        if !already { writer.asyncAfter(deadline: .now() + 0.4) { save() } }
    }

    /// Writes what is waiting. Happens by itself every moment; called before a report.
    static func flush() { writer.sync { save() } }

    private static func save() {
        lock.lock()
        scheduled = false
        let batch = waiting
        waiting = []
        lock.unlock()
        guard !batch.isEmpty, let folder else { return }
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let day = time(Date().timeIntervalSince1970).prefix(10).replacingOccurrences(of: "-", with: "")
        for (name, lines) in Dictionary(grouping: batch, by: \.file) {
            let url = folder.appendingPathComponent("\(name)-\(day).log")
            if size(url) > maxFile {
                let old = folder.appendingPathComponent("\(name)-\(day).log.1")
                try? FileManager.default.removeItem(at: old)
                try? FileManager.default.moveItem(at: url, to: old)
            }
            let data = Data((lines.map(\.line).joined(separator: "\n") + "\n").utf8)
            if let h = try? FileHandle(forWritingTo: url) {
                h.seekToEndOfFile()
                h.write(data)
                try? h.close()
            } else {
                // written while the phone is locked as well (the link works then), so not under the strictest protection
                try? data.write(to: url)
            }
        }
        prune(folder)
    }

    private static func size(_ url: URL) -> Int { ((try? FileManager.default.attributesOfItem(atPath: url.path))?[.size] as? NSNumber)?.intValue ?? 0 }
    private static func changed(_ url: URL) -> Date { ((try? FileManager.default.attributesOfItem(atPath: url.path))?[.modificationDate] as? Date) ?? .distantPast }

    private static func prune(_ folder: URL) {
        let now = Date().timeIntervalSince1970
        if now - pruned < 600 { return }
        pruned = now
        var total = 0
        for f in all().sorted(by: { changed($0) > changed($1) }) {
            total += size(f)
            if total > maxTotal || now - changed(f).timeIntervalSince1970 > keepDays * 86_400 { try? FileManager.default.removeItem(at: f) }
        }
    }

    private static func all() -> [URL] {
        guard let folder else { return [] }
        return ((try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? [])
            .filter { $0.lastPathComponent.hasSuffix(".log") || $0.lastPathComponent.hasSuffix(".log.1") }
    }

    /// The record's files of one kind ("phone", "canary"), oldest first.
    static func files(_ kind: String) -> [URL] {
        func day(_ u: URL) -> String { u.lastPathComponent.components(separatedBy: ".log")[0] }
        return all().filter { $0.lastPathComponent.hasPrefix("\(kind)-") }.sorted {
            day($0) != day($1) ? day($0) < day($1) : $0.lastPathComponent.hasSuffix(".1") && !$1.lastPathComponent.hasSuffix(".1")
        }
    }

    static func bytes() -> Int { all().reduce(0) { $0 + size($1) } }

    static func recent() -> [String] {
        lock.lock()
        defer { lock.unlock() }
        return newest
    }

    static func clear() {
        lock.lock()
        waiting = []
        newest = []
        lock.unlock()
        writer.sync { all().forEach { try? FileManager.default.removeItem(at: $0) } }
    }

    // MARK: what never goes into a file

    private static func regex(_ p: String, _ o: NSRegularExpression.Options = []) -> NSRegularExpression { try! NSRegularExpression(pattern: p, options: o) }
    private static let secretQuery = regex("\\b(api_?key|x-api-key|token|password|pass|secret|link_?code|email)([\"']?\\s*[=:]\\s*[\"']?)([^\\s&\"',}]+)", .caseInsensitive)
    private static let vin = regex("\\b([A-HJ-NPR-Z0-9]{11})[A-HJ-NPR-Z0-9]{6}\\b")
    private static let email = regex("[\\w.+-]{1,64}@[\\w-]{1,63}(\\.[\\w-]{1,63})+")
    private static let mac = regex("\\b(?:[0-9A-Fa-f]{2}:){4}([0-9A-Fa-f]{2}:[0-9A-Fa-f]{2})\\b")
    private static let notAName: Set<String> = ["admin", "administrator", "root", "user", "owner", "api", "app", "canary", "glovebox", "phone", "server", "http", "https", "web", "test", "home", "debug",
                                                "car", "vehicle", "guest", "demo", "log", "error", "warn", "get", "post", "put", "json", "true", "false", "null", "ble", "link", "courier", "deliver", "outbox"]
    private static var secrets: [String] = []
    private static var names: NSRegularExpression?

    /// Words that must never reach a file: the server's address, tokens, keys; and the account's name, left out where
    /// it stands as a word of its own unless it is one that says nothing about anyone. Set by whoever knows them.
    static func hide(secrets: [String], names: [String]) {
        self.secrets = secrets.filter { $0.count >= 4 }.sorted { $0.count > $1.count }
        let n = names.filter { $0.count >= 3 && !notAName.contains($0.lowercased()) }.sorted { $0.count > $1.count }
        self.names = n.isEmpty ? nil : regex("(?<![\\p{L}\\p{N}])(" + n.map(NSRegularExpression.escapedPattern(for:)).joined(separator: "|") + ")(?![\\p{L}\\p{N}])", .caseInsensitive)
    }

    /// One line, without keys, passwords, codes, addresses or a VIN's serial part.
    static func clean(_ text: String) -> String {
        var s = text.count > 4000 ? String(text.prefix(4000)) + "…" : text
        if s.unicodeScalars.contains(where: { $0.value < 0x20 || $0.value == 0x7F }) {
            s = String(String.UnicodeScalarView(s.unicodeScalars.map { $0 == "\n" ? "⏎" : $0.value < 0x20 || $0.value == 0x7F ? " " : $0 }))
        }
        for x in secrets { s = s.replacingOccurrences(of: x, with: "<hidden>", options: .caseInsensitive) }
        func replace(_ r: NSRegularExpression, _ with: String) { s = r.stringByReplacingMatches(in: s, range: NSRange(location: 0, length: (s as NSString).length), withTemplate: with) }
        if let names { replace(names, "<account>") }
        replace(secretQuery, "$1$2***")
        let ns = s as NSString
        for m in vin.matches(in: s, range: NSRange(location: 0, length: ns.length)).reversed() {
            let v = ns.substring(with: m.range)
            if v.contains(where: \.isNumber), v.contains(where: \.isUppercase) { s = (s as NSString).replacingCharacters(in: m.range, with: ns.substring(with: m.range(at: 1)) + "……") }
        }
        replace(email, "***@***")
        replace(mac, "…:$1")
        return s
    }
}
