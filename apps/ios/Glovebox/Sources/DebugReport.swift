import Foundation
import OSLog
import UIKit

/// The one file to send when something is wrong. It starts with a summary that already says where a drive gets
/// stuck; then the records of the phone, CANary and the server in one timeline, and how each of them stands.
/// Works with debug mode off too, with less to tell.
///
/// The same as the Android app's `debug/DebugReport.kt`; the words are `ReportText`'s.
@MainActor
enum DebugReport {
    /// Makes the report. `progress` says what it is doing.
    static func make(_ progress: @escaping (String) -> Void = { _ in }) async throws -> URL {
        DebugMode.hide()
        progress("Looking at each step")
        let checks = Checkup.run(FactsNow.now(await FactsNow.ask(), names: false))
        Trace.log("app", "report: " + checks.map { "\($0.title): \($0.verdict.rawValue)" }.joined(separator: "; "))

        var parts: [(name: String, text: String)] = []
        if CanaryLink.shared.state.isReady {
            progress("Asking CANary for its side")
            parts += await canary(progress).map { ("canary/" + $0.name, $0.text) }
        }
        await PhoneCanary.shared.trace()
        if let b = await PhoneCanary.shared.bundle() { parts.append(("dongle/bundle.json", Trace.clean(b))) }
        progress("Asking the server for its side")
        let (server, missing) = await server()
        parts += server.map { ("server/" + $0.name, $0.text) }

        progress("Putting it together")
        parts.append(("phone/state.json", state()))
        parts.append(("phone/activity.log", EventLog.shared.lines.map(Trace.clean).joined(separator: "\n")))
        parts += Crashes.files().map { ("phone/" + $0.name, $0.text) }
        let steps = checks.map { ["step": $0.title, "verdict": $0.verdict.rawValue, "text": $0.text] }
        parts.append(("checks.json", pretty(steps)))
        let head = head(missing) + ReportText.crashes(parts), carried = Carrier.shared.store.all()
        let name = "glovebox-report-\(Carrier.phone.replacingOccurrences(of: "[^A-Za-z0-9]+", with: "-", options: .regularExpression))-\(stamp()).zip"
        // sorting a week of lines and packing them takes a moment: not on the main thread
        return try await Task.detached { [parts] in
            Trace.flush()
            var files = parts
            files.append(("phone/system.log", systemLog()))
            let records = [("phone", read(Trace.files("phone"))), ("canary", read(Trace.files("canary"))), ("server", server.first { $0.name == "server.log" }?.text ?? "")]
            let timeline = ReportText.timeline(records.map { (who: $0.0, text: $0.1) })
            files.append(("timeline.log", timeline))
            files.sort { $0.name < $1.name }
            files.insert(("summary.md", ReportText.summary(head: head, checks: checks, carried: carried, timeline: timeline, files: files.map(\.name))), at: 0)
            files.append(("README.txt", ReportText.readme))
            let zip = ZipFile.make(files.map { (name: $0.name, data: Data($0.text.utf8)) }) { try? ($0 as NSData).compressed(using: .zlib) as Data }
            let folder = FileManager.default.temporaryDirectory.appendingPathComponent("reports", isDirectory: true)
            try? FileManager.default.removeItem(at: folder)
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            let file = folder.appendingPathComponent(name)
            try zip.write(to: file)
            return file
        }.value
    }

    /// The first part on its own, for pasting into a message.
    static func summary() async -> String {
        DebugMode.hide()
        let checks = Checkup.run(FactsNow.now(await FactsNow.ask(), names: false))
        let head = head(nil)
        return await Task.detached {
            Trace.flush()
            return ReportText.summary(head: head, checks: checks, carried: [], timeline: ReportText.timeline([(who: "phone", text: read(Trace.files("phone")))]), files: [])
        }.value
    }

    /// To the person's own server, where it shows up under Admin > Help and diagnostics. Nil when it arrived.
    static func toServer(_ file: URL) async -> String? {
        guard AppSettings.shared.signedIn else { return "This phone is signed out of Glovebox." }
        guard let data = try? Data(contentsOf: file) else { return "The report is gone. Make it again." }
        let r = await GloveboxClient().send("POST", "/api/app/debug/report", contentType: "application/zip", body: data)
        switch r.status {
        case 200: return nil
        case 0: return "The server can't be reached: \(r.text)"
        case 404, 405: return "The server is older than 0.12. Update it, or share the report another way."
        case 413: return "Something in front of the server won't take a file this big. Share it another way."
        default: return Json.str(r.json["error"]).isEmpty ? "HTTP \(r.status)" : Json.str(r.json["error"])
        }
    }

    // MARK: the parts

    private static func head(_ missing: String?) -> [String] {
        let s = AppSettings.shared, version = AppModel.shared.garage.serverVersion
        var h = ["Glovebox \(DebugMode.version) on \(Crashes.machine), \(UIDevice.current.systemName) \(UIDevice.current.systemVersion); server \(version.isEmpty ? "unknown" : version). The phone's clock is \(TimeZone.current.secondsFromGMT() / 60) minutes from UTC."]
        if Trace.on {
            h.append("Debug mode is on until \(Trace.time(s.debugUntil).prefix(16).replacingOccurrences(of: "T", with: " "))Z; \(Trace.bytes() / 1024) KB recorded.")
        } else {
            h.append("Debug mode is off, so there is little detail." + (Trace.bytes() > 0 ? " What was recorded before is included." : ""))
        }
        if let missing { h.append("The server's side is missing: \(missing)") }
        return h
    }

    private nonisolated static func stamp() -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyyMMdd-HHmm"
        return f.string(from: Date())
    }

    private nonisolated static func read(_ files: [URL]) -> String { files.compactMap { try? String(contentsOf: $0, encoding: .utf8) }.joined() }

    private nonisolated static func pretty(_ o: Any) -> String {
        (try? JSONSerialization.data(withJSONObject: o, options: [.prettyPrinted, .sortedKeys])).map { String(decoding: $0, as: UTF8.self) } ?? "{}"
    }

    private static func canary(_ progress: @escaping (String) -> Void) async -> [(name: String, text: String)] {
        let end = Date().addingTimeInterval(90)
        var out: [(name: String, text: String)] = []
        for (name, path) in [("outbox.json", "/api/outbox"), ("link.json", "/api/link"), ("bundle.json", "/api/support/bundle")] {
            var whole = Data()
            while Date() < end {
                let r = await CanaryLink.shared.api(method: "GET", path: path, query: "offset=\(whole.count)&length=49152")
                if r.status != 200 {
                    out.append((name, "HTTP \(r.status) \(String(decoding: r.body, as: UTF8.self))"))
                    break
                }
                whole.append(r.body)
                let total = r.total ?? whole.count
                if r.body.isEmpty || whole.count >= total {
                    out.append((name, ReportText.withoutCode(String(decoding: whole, as: UTF8.self))))
                    break
                }
                progress("CANary's side, \(100 * whole.count / total)%")
            }
        }
        return out
    }

    private static func server() async -> ([(name: String, text: String)], String?) {
        guard AppSettings.shared.signedIn else { return ([], "the phone is signed out.") }
        let r = await GloveboxClient().send("GET", "/api/app/debug/server?since=\(Int(Date().timeIntervalSince1970) - 2 * 86_400)")
        switch r.status {
        case 200: return ((r.json["files"] as? [Any] ?? []).compactMap { $0 as? [String: Any] }.map { (Json.str($0["name"]), Json.str($0["text"])) }, nil)
        case 0: return ([], "it can't be reached (\(r.text)).")
        case 403: return ([], "only an admin's phone may ask for it.")
        case 404: return ([], "it is older than 0.12.")
        default: return ([], "HTTP \(r.status).")
        }
    }

    private static func state() -> String {
        let s = AppSettings.shared, link = CanaryLink.shared, carrier = Carrier.shared, device = UIDevice.current
        device.isBatteryMonitoringEnabled = true
        let canaries: [[String: Any]] = s.canaries.map { c in
            ["id": String(c.id.suffix(6)), "name": c.name, "device": c.device, "link": "\(link.states[c.id] ?? .off)", "ended": link.endings[c.id] ?? ""]
        }
        let o: [String: Any] = [
            "app": ["version": DebugMode.version, "build": Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "", "pid": Int(ProcessInfo.processInfo.processIdentifier)] as [String: Any],
            "phone": ["model": Crashes.machine, "system": "\(device.systemName) \(device.systemVersion)", "freeMb": Files.freeBytes() / (1024 * 1024), "locale": Locale.current.identifier,
                      "timeZone": TimeZone.current.identifier, "battery": Int(device.batteryLevel * 100)] as [String: Any],
            "may": ["bluetooth": FactsNow.permission, "backgroundRefresh": UIApplication.shared.backgroundRefreshStatus == .available, "lowPower": ProcessInfo.processInfo.isLowPowerModeEnabled] as [String: Any],
            "bluetoothOn": link.bluetoothOn, "online": carrier.online, "signedIn": s.signedIn, "phonesCar": s.vehicleId, "canaries": canaries,
            "dongle": s.dongle.map { d in ["name": Trace.clean(d.name), "link": "\(PhoneCanary.shared.link)", "answersAs": PhoneCanary.shared.answersAs, "now": "\(PhoneCanary.shared.now)", "checks": PhoneCanary.shared.enabled, "waiting": PhoneCanary.shared.waiting,
                                           "automated": s.automatedAt > 0, "byItself": s.dongleByItself] as [String: Any] } as Any? ?? NSNull(),
            "delivery": "\(carrier.delivery)", "courierBytes": carrier.store.bytes(), "recordsWaiting": AppModel.shared.outbox.count,
            "lastSync": AppModel.shared.lastSync.map { Trace.time($0.timeIntervalSince1970) } ?? "never", "lastSyncError": Trace.clean(AppModel.shared.lastError ?? ""),
        ]
        return pretty(o)
    }

    /// What the system itself said in this app, its Bluetooth calls included.
    private nonisolated static func systemLog() -> String {
        guard let log = try? OSLogStore(scope: .currentProcessIdentifier),
              let all = try? log.getEntries(at: log.position(date: Date(timeIntervalSinceNow: -2 * 3600))) else { return "not available" }
        var lines: [String] = []
        for case let e as OSLogEntryLog in all {
            lines.append("\(Trace.time(e.date.timeIntervalSince1970)) \(e.subsystem) \(e.category) \(Trace.clean(e.composedMessage))")
            if lines.count > 6000 { lines.removeFirst(2000) }
        }
        return lines.joined(separator: "\n")
    }
}
