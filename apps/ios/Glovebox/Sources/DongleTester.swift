import CoreBluetooth
import Foundation
import UIKit

/// Something nearby that could be in the car's OBD port.
struct Nearby: Identifiable, Equatable {
    let id: UUID
    let name: String
    /// What to call it: a known dongle's product name, else its own.
    let label: String
    /// 4 a CANary device, 3 a known dongle, 2 named like one, 1 perhaps, 0 something else.
    let score: Int
    var rssi: Int
    /// What it advertises, for a dongle report.
    var services: [String]
    var maker: Int?
    var isCanary: Bool { score == 4 }
}

/// Looks for CANary devices and OBD dongles while a screen shows the list. The same as the Android app's `dongle/Nearby.kt`,
/// without classic Bluetooth and Wi-Fi: iPhones can't use the one, and the other would take the phone off every network.
@MainActor
final class NearbyScan: ObservableObject {
    @Published private(set) var found: [Nearby] = []
    @Published private(set) var problem: String?
    private var radio: DongleRadio?

    func start() {
        guard radio == nil else { return }
        let r = DongleRadio(restore: nil)
        r.onFound = { [weak self] p, ad, rssi in
            let id = p.identifier, name = ad[CBAdvertisementDataLocalNameKey] as? String ?? p.name ?? ""
            let services = (ad[CBAdvertisementDataServiceUUIDsKey] as? [CBUUID] ?? []).map(DongleSerial.whole)
            let maker = (ad[CBAdvertisementDataManufacturerDataKey] as? Data).flatMap { $0.count >= 2 ? Int($0[$0.startIndex]) | Int($0[$0.startIndex + 1]) << 8 : nil }
            DispatchQueue.main.async { MainActor.assumeIsolated { self?.seen(id, name, services, maker, rssi) } }
        }
        r.onPower = { [weak self] s in
            let why = s == .unauthorized ? "Glovebox isn't allowed to use Bluetooth. Allow it in the phone's Settings." : s == .poweredOff ? "Bluetooth is off." : nil
            DispatchQueue.main.async { MainActor.assumeIsolated { self?.problem = why } }
        }
        radio = r
        r.scan(true)
    }

    func stop() {
        radio?.scan(false)
        radio = nil
    }

    private func seen(_ id: UUID, _ name: String, _ services: [String], _ maker: Int?, _ rssi: Int) {
        let old = found.first { $0.id == id }
        let all = Array(Set(services + (old?.services ?? []))).sorted(), known = name.isEmpty ? old?.name ?? "" : name
        let n: Nearby
        if all.contains(CanaryLink.service.uuidString.lowercased()) {
            n = Nearby(id: id, name: known, label: known.isEmpty ? "CANary" : known, score: 4, rssi: rssi, services: all, maker: maker)
        } else {
            let (score, label) = KnownDongles.likely(known, services: all)
            n = Nearby(id: id, name: known, label: label, score: score, rssi: rssi, services: all, maker: maker ?? old?.maker)
        }
        found = (found.filter { $0.id != id } + [n]).sorted { a, b in a.score != b.score ? a.score > b.score : a.rssi / 8 != b.rssi / 8 ? a.rssi / 8 > b.rssi / 8 : a.label < b.label }
    }
}

/// "Test an OBD dongle": connects to one, lets the engine question it (canary_core/src/dongle.c) and makes one file of
/// what came out, for someone to send. Works without an account and without a car. The same as on Android.
@MainActor
final class DongleTester: ObservableObject {
    enum State: Equatable {
        case idle
        case running(String, percent: Int, doing: String)
        case done(String, verdict: String, summary: String, file: URL, sawCar: Bool)
        case failed(String, String)
    }
    static let shared = DongleTester()
    @Published private(set) var state = State.idle
    private var work: Task<Void, Never>?

    func start(_ what: Nearby, withCar: Bool) {
        guard work == nil else { return }
        state = .running(what.label, percent: 0, doing: "Connecting")
        work = Task {
            PhoneCanary.shared.stop() // one at a time: a drive's connection to the same dongle would keep this one out
            let s = await run(what, withCar)
            if !Task.isCancelled { state = s }
            work = nil
            PhoneCanary.shared.refresh()
        }
    }

    func cancel() { work?.cancel(); state = .idle }
    func reset() { if work == nil { state = .idle } }

    private func run(_ what: Nearby, _ withCar: Bool) async -> State {
        let radio = DongleRadio(restore: nil)
        defer { radio.disconnect() }
        let app = "Glovebox \(DebugMode.version), \(Crashes.machine), iOS \(UIDevice.current.systemVersion)"
        var tried: [Any] = []
        for attempt in 1...8 {
            if Task.isCancelled { return .idle }
            state = .running(what.label, percent: 0, doing: attempt == 1 ? "Connecting" : "Trying another way in")
            let (link, why) = await Self.connect(radio, what)
            guard let link else {
                if attempt < 2 { try? await Task.sleep(nanoseconds: 1_500_000_000); continue }
                return Self.nothing(what, radio.queue.sync { radio.seen }, why, app)
            }
            var facts = link.describe()
            facts["advertised"] = what.services
            facts["maker"] = what.maker as Any? ?? NSNull()
            facts["rssi"] = what.rssi
            facts["tried"] = tried
            guard let q = DongleQuestions(link, connection: facts, app: app, withCar: withCar) else { return .failed(what.label, "The test couldn't start.") }
            let report: String? = await withTaskCancellationHandler {
                await Self.ask(q) { pc, doing in DispatchQueue.main.async { MainActor.assumeIsolated { if case .running = self.state { self.state = .running(what.label, percent: pc, doing: doing) } } } }
            } onCancel: { radio.disconnect() }
            radio.disconnect()
            guard let report, let o = Json.object(Data(report.utf8)) else { return .failed(what.label, "The test was stopped.") }
            let verdict = Json.str(o["verdict"])
            if verdict == "no_answer" && link.wrongChannel() { // it may answer on other characteristics
                if let u = facts["used"] { tried.append(u) }
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                continue
            }
            guard let file = Self.write(what, report) else { return .failed(what.label, "The phone wouldn't save the result.") }
            Trace.log("dongle", "tested \(what.label): \(verdict)")
            return .done(what.label, verdict: verdict, summary: Json.str(o["summary"]), file: file, sawCar: o["car"] is [String: Any])
        }
        return .failed(what.label, "It connects but nothing in it answers.")
    }

    /// What there is to say about one that can't be talked to: how it presents itself is what's needed to find out how.
    private static func nothing(_ what: Nearby, _ seen: [String: Any]?, _ why: String?, _ app: String) -> State {
        let empty = (seen?["services"] as? [Any])?.isEmpty ?? true
        let summary = empty ? "The phone couldn't connect to it\(why.map { " (\($0))" } ?? ""). Is it lit, and not connected to another app or phone?"
            : "The phone connects to it, but found nothing in it that this app knows how to talk through. The file says what it has."
        var c = seen ?? ["kind": "ble", "name": what.name, "services": [Any](), "used": NSNull()]
        c["advertised"] = what.services
        c["maker"] = what.maker as Any? ?? NSNull()
        c["rssi"] = what.rssi
        let verdict = empty ? "no_connection" : "no_channel"
        let o: [String: Any] = ["format": "canary-dongle", "version": 1, "summary": summary, "verdict": verdict, "app": app, "connection": c, "dongle": NSNull(), "car": NSNull(), "limits": [Any](), "talk": [Any]()]
        Trace.log("dongle", "tested \(what.label): \(verdict)")
        guard let file = write(what, Json.text(o)) else { return .failed(what.label, summary) }
        return .done(what.label, verdict: verdict, summary: summary, file: file, sawCar: true)
    }

    private static func connect(_ radio: DongleRadio, _ what: Nearby) async -> (DongleSerial?, String?) {
        let once = Once()
        return await withCheckedContinuation { c in
            radio.onLink = { l in once.run { c.resume(returning: (l, nil)) } }
            radio.onEnd = { why in once.run { c.resume(returning: (nil, why)) } }
            radio.connect(what.id, name: what.name)
            radio.queue.asyncAfter(deadline: .now() + 25) { once.run { radio.disconnect(); c.resume(returning: (nil, "it didn't answer")) } }
        }
    }

    /// The questions wait for answers, so they get a thread of their own.
    private static func ask(_ q: DongleQuestions, _ said: @escaping @Sendable (Int, String) -> Void) async -> String? {
        let box = Unchecked(q)
        return await withCheckedContinuation { c in
            let t = Thread {
                var last = ""
                while box.value.step() {
                    let s = box.value.status
                    if "\(s)" != last { last = "\(s)"; said(s.percent, s.doing) }
                }
                c.resume(returning: box.value.report)
            }
            t.stackSize = 1 << 20
            t.start()
        }
    }

    private static func write(_ what: Nearby, _ report: String) -> URL? {
        let dir = FileManager.default.temporaryDirectory
        for f in (try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil)) ?? [] where f.lastPathComponent.hasPrefix("glovebox-dongle-") { try? FileManager.default.removeItem(at: f) }
        let slug = String((what.name.isEmpty ? what.label : what.name).lowercased().map { $0.isASCII && ($0.isLetter || $0.isNumber) ? $0 : "-" }).split(separator: "-").joined(separator: "-").prefix(24)
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyyMMdd-HHmm"
        let file = dir.appendingPathComponent("glovebox-dongle-\(slug.isEmpty ? "unnamed" : slug)-\(f.string(from: Date())).json")
        return (try? report.write(to: file, atomically: true, encoding: .utf8)) == nil ? nil : file
    }

    /// A new issue at CANary with the title filled in; the file is attached there by hand.
    static func issue(_ name: String) -> URL {
        var c = URLComponents(string: "https://github.com/au12/CANary/issues/new")!
        c.queryItems = [URLQueryItem(name: "template", value: "dongle.yml"), URLQueryItem(name: "title", value: "Dongle: \(name)")]
        return c.url!
    }
}

private final class Once: @unchecked Sendable {
    private let lock = NSLock()
    private var done = false
    func run(_ f: () -> Void) {
        lock.lock()
        let first = !done
        done = true
        lock.unlock()
        if first { f() }
    }
}
private struct Unchecked<T>: @unchecked Sendable { let value: T; init(_ v: T) { value = v } }
