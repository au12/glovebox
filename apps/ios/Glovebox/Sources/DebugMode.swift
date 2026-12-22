import Foundation
import MetricKit
import UIKit

/// Debug mode: one switch that makes this phone, the CANary it is connected to and (for an admin) the Glovebox server
/// record in detail what they do. Off until someone switches it on, and off again by itself after a week. What it
/// records is in `Trace`; `DebugReport` puts everything into the one file to send.
///
/// The same as the Android app's `debug/DebugMode.kt`.
enum DebugMode {
    static let autoOffDays = 7
    private static var kept: UserDefaults { .standard }

    /// The CANary whose record this phone switched on, by its id, so that it only switches off what it switched on.
    static var canaryByUs: String {
        get { kept.string(forKey: "canaryDebugByUs") ?? "" }
        set { kept.set(newValue, forKey: "canaryDebugByUs") }
    }
    private static var serverByUs: Bool {
        get { kept.bool(forKey: "serverDebugByUs") }
        set { kept.set(newValue, forKey: "serverDebugByUs") }
    }

    static var version: String { Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "?" }

    /// At every start of the app: goes on recording if it was, and keeps what a crash looked like, debug mode or not.
    @MainActor static func start() {
        let s = AppSettings.shared
        let on = s.debugUntil > Date().timeIntervalSince1970
        if !on && s.debugUntil > 0 { s.debugUntil = 0 }
        hide()
        Trace.open(Files.debug, enabled: on)
        Trace.log("app", "started: Glovebox \(version), \(Crashes.machine), iOS \(UIDevice.current.systemVersion), process \(ProcessInfo.processInfo.processIdentifier), \(UIApplication.shared.applicationState == .background ? "in the background" : "on screen")")
        Crashes.start()
    }

    /// What must never be written down: where the server is, every key, and who is signed in.
    static func hide() {
        let s = AppSettings.shared
        Trace.hide(secrets: [URL(string: Links.normalise(s.server))?.host ?? "", s.token, s.canaryKey()], names: [s.accountName])
    }

    /// Switches it on for a week, or off. The server's follows if this account may; CANary's follows when it is
    /// connected. Says why when the server doesn't record too.
    @MainActor static func set(_ on: Bool) async -> String? {
        hide()
        AppSettings.shared.debugUntil = on ? Date().timeIntervalSince1970 + Double(autoOffDays) * 86_400 : 0
        Trace.set(on)
        EventLog.log("Debug mode \(on ? "on" : "off")")
        PhoneCanary.shared.configure()
        return await server(on)
    }

    /// One that someone else switched on stays on when this phone is done.
    private static func server(_ on: Bool) async -> String? {
        let s = AppSettings.shared
        if !s.signedIn { return on ? "Signed out: only this phone records." : nil }
        if !on && !serverByUs { return nil }
        let client = GloveboxClient()
        if on {
            let now = await client.send("GET", "/api/app/debug")
            if now.status == 200 && Json.bool(now.json["on"]) { return nil }
        }
        let r = await client.send("POST", "/api/app/debug", contentType: "application/json", body: Json.data(["on": on]))
        if r.status == 200 { serverByUs = on }
        if !on { return nil }
        switch r.status {
        case 200: return nil
        case 0: return "The server can't be reached, so only this phone and CANary record."
        case 403: return "Only an admin can make the server record too. This phone and CANary do."
        case 404, 405: return "The server is older than 0.12 and keeps no such record. This phone and CANary do."
        default: return "The server didn't switch its record (\(r.status)). This phone and CANary do."
        }
    }

    /// Switches itself off when its week is over, for an app that runs that long.
    @MainActor static func endIfOver() {
        let until = AppSettings.shared.debugUntil
        if until > 0 && until < Date().timeIntervalSince1970 { Task { _ = await set(false) } }
    }

    /// Marks this moment in the record, so what happened then is easy to find.
    @MainActor static func mark(_ note: String) {
        Trace.write("mark", note.isEmpty ? "moment marked" : note)
        let body = Json.data(["note": String(note.prefix(60))])
        Task {
            if PhoneCanary.shared.pagesHere { _ = await PhoneCanary.shared.api(method: "POST", path: "/api/mark", body: body) } else { _ = await CanaryLink.shared.api(method: "POST", path: "/api/mark", body: body) }
        }
    }
}

/// What the last crash looked like. An app can't look at itself while it goes down, but iOS writes a report and hands
/// it over at the next start (MetricKit); and a note kept while the app is on screen shows that it ended there.
final class Crashes: NSObject, MXMetricManagerSubscriber {
    private static let shared = Crashes()
    private static var note: URL { Files.debug.appendingPathComponent("on-screen") }
    private static var report: URL { Files.debug.appendingPathComponent("crash.json") }
    private static var words: URL { Files.debug.appendingPathComponent("crash.txt") }
    private static var stack: URL { Files.debug.appendingPathComponent("crash-stack.txt") }
    private static var ends: URL { Files.debug.appendingPathComponent("ends.json") }

    /// "iPhone17,1".
    static let machine: String = {
        var u = utsname()
        uname(&u)
        return withUnsafeBytes(of: &u.machine) { String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self) }
    }()

    static func start() {
        if let since = try? String(contentsOf: note, encoding: .utf8) {
            Trace.log("crash", "the last run ended while the app was on screen (there since \(since))")
            EventLog.log("The app ended unexpectedly the last time it was open")
            try? Data("\(Trace.time(Date().timeIntervalSince1970)) Glovebox \(DebugMode.version) found that its last run ended while it was on screen, there since \(since)\n".utf8).write(to: words)
        }
        onScreen(false)
        NSSetUncaughtExceptionHandler { e in
            let text = "\(e.name.rawValue): \(e.reason ?? "")\n" + e.callStackSymbols.joined(separator: "\n")
            Trace.write("crash", text)
            Trace.flush()
            try? Data("\(Trace.time(Date().timeIntervalSince1970)) Glovebox \(DebugMode.version)\n\(Trace.clean(text).replacingOccurrences(of: "⏎", with: "\n"))\n\n\(Trace.recent().suffix(60).joined(separator: "\n"))".utf8).write(to: Crashes.words)
        }
        MXMetricManager.shared.add(shared)
    }

    static func onScreen(_ yes: Bool) {
        if yes { try? Data(Trace.time(Date().timeIntervalSince1970).utf8).write(to: note) } else { try? FileManager.default.removeItem(at: note) }
    }

    /// For the report: the files there are, by name.
    static func files() -> [(name: String, text: String)] {
        [("crash.txt", words), ("crash-stack.txt", stack), ("crash.json", report), ("ends.json", ends)].compactMap { name, url in
            (try? String(contentsOf: url, encoding: .utf8)).map { (name, String($0.prefix(400_000))) }
        }
    }

    static func clear() { [words, stack, report, ends].forEach { try? FileManager.default.removeItem(at: $0) } }

    func didReceive(_ payloads: [MXMetricPayload]) {
        // once a day: how often iOS ended the app, and why
        guard let exits = payloads.last?.applicationExitMetrics else { return }
        try? exits.jsonRepresentation().write(to: Self.ends)
    }

    func didReceive(_ payloads: [MXDiagnosticPayload]) {
        guard let last = payloads.last(where: { !($0.crashDiagnostics ?? []).isEmpty }) ?? payloads.last else { return }
        let json = last.jsonRepresentation()
        try? json.write(to: Self.report)
        if let payload = (try? JSONSerialization.jsonObject(with: json)) as? [String: Any] {
            let symbols = Symbols(), build = Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? ""
            let text = CrashText.text(payload, build: build, system: ProcessInfo.processInfo.operatingSystemVersionString, name: symbols.name)
            try? Data(text.utf8).write(to: Self.stack)
        }
        for c in last.crashDiagnostics ?? [] {
            Trace.log("crash", "iOS reports a crash of \(c.applicationVersion): type \(c.exceptionType ?? -1), signal \(c.signal ?? -1), \(c.terminationReason ?? "")")
        }
    }
}
