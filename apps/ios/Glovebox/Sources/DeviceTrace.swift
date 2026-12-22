import Foundation

/// CANary's own detailed record, brought to the phone line by line while debug mode is on: its side of every
/// message, the radio, why it stays awake. Each line gets the phone's time, so both records fall into one order.
/// Switching the phone's debug mode on switches CANary's on with it, and off again the next time they meet.
///
/// The same as the Android app's `debug/DeviceTrace.kt`.
enum DeviceTrace {
    private static let history = 64 * 1024
    private static let part = 12_000
    private static let lock = NSLock()
    private static var positions: [String: (boot: Int, next: Int)] = [:]

    private static func field(_ head: Substring, _ name: String) -> Int? {
        guard let r = head.range(of: name + "=") else { return nil }
        return Int(head[r.upperBound...].drop { $0 == "+" }.prefix { $0.isASCII && $0.isNumber })
    }

    /// The lines of one answer with the phone's time (seconds) put in, and where to go on from. Nil when it isn't one.
    static func parse(_ text: String, phoneNow: Double) -> (lines: [String], next: Int, total: Int)? {
        let all = text.split(separator: "\n", omittingEmptySubsequences: true)
        guard let head = all.first, head.hasPrefix("# from="), let next = field(head, "next"), let total = field(head, "total"), let deviceNow = field(head, "now") else { return nil }
        let lines = all.dropFirst().map { l -> String in
            let digits = l.dropFirst().prefix { $0.isASCII && $0.isNumber }
            guard l.hasPrefix("+"), let ms = Int(digits), l.dropFirst(1 + digits.count).hasPrefix(" ") else { return "\(Trace.time(phoneNow)) \(l)" }
            return "\(Trace.time(phoneNow - Double(deviceNow - ms) / 1000)) \(l.dropFirst(2 + digits.count))"
        }
        return (lines, next, total)
    }

    /// Follows the record for as long as the connection lasts. `byUs` says whether it was this phone that switched the
    /// device's record on (kept by the app), so it only switches off what it switched on.
    static func follow(_ session: LinkSession, byUs: @escaping (String) -> Bool, setByUs: @escaping (String?) -> Void, until: @escaping () -> Int) async {
        guard let hello = session.hello else { return } // before 0.8 it keeps no such record
        var on = false
        while !Task.isCancelled {
            if Trace.on {
                // Its record is on already, or asking for it would make it restart (0.8.0, on any request for its settings).
                if hello.debug || hello.firmware == Checkup.restarts { on = true }
                if !on {
                    let r = await session.api("POST", "/api/config", body: Json.data(["debug": ["on": true, "until": until()] as [String: Any]]))
                    if r.status == 503 { return }
                    on = r.status == 200
                    if on && !hello.debug { setByUs(hello.device) }
                }
                await read(session, hello)
            } else if byUs(hello.device) && hello.firmware != Checkup.restarts {
                let r = await session.api("POST", "/api/config", body: Json.data(["debug": ["on": false]]))
                if r.status == 200 { setByUs(nil) }
                on = false
            }
            try? await Task.sleep(nanoseconds: Trace.on ? 5_000_000_000 : 15_000_000_000)
        }
    }

    private static func position(_ device: String, _ boot: Int) -> Int? {
        lock.lock()
        defer { lock.unlock() }
        guard let p = positions[device], p.boot == boot else { return nil }
        return p.next
    }

    private static func remember(_ device: String, _ boot: Int, _ next: Int) {
        lock.lock()
        positions[device] = (boot, next)
        lock.unlock()
    }

    private static func read(_ session: LinkSession, _ hello: Hello) async {
        await read(hello.device, hello.boot) { await session.api("GET", "/api/trace", query: $0).body }
    }

    /// The newest lines of an engine's record, wherever it runs: on a CANary device, or on this phone with a dongle.
    static func read(_ device: String, _ boot: Int, ask: (String) async -> Data) async {
        var at = position(device, boot) ?? -1
        for _ in 0..<6 {
            if at < 0 {
                let r = await ask("from=\(Int64.max)&max=1024")
                guard let p = parse(String(decoding: r, as: UTF8.self), phoneNow: 0) else { return }
                at = max(0, p.total - history)
            }
            let r = await ask("from=\(at)&max=\(part)")
            guard let p = parse(String(decoding: r, as: UTF8.self), phoneNow: Date().timeIntervalSince1970) else { return }
            Trace.device(p.lines)
            if p.next <= at { return }
            at = p.next
            remember(device, boot, at)
            if at >= p.total { return }
        }
    }
}
