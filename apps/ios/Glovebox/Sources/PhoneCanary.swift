import AVFoundation
import CoreBluetooth
import Foundation
import UIKit

/// CANary's engine on this phone, for a car with an OBD dongle instead of a CANary device: it reads the car while the
/// phone is there, records and checks the drives, and brings them and the odometer to Glovebox itself.
///
/// Getting in the car starts it, as far as the phone can know that: see `DongleWatch`. The Bluetooth connection keeps
/// the app running while the phone is locked; the uploads after a drive happen while it is still connected.
/// What the Android app's `canary/PhoneCanary.kt` and `service/TripService.kt` do.
@MainActor
final class PhoneCanary: ObservableObject {
    static let shared = PhoneCanary()

    enum Link: Equatable { case off, waiting, connected, failed(String) }
    @Published private(set) var link = Link.off
    @Published private(set) var now = EngineNow()
    /// What the dongle says it is.
    @Published private(set) var answersAs = ""
    /// Drives recorded here that aren't in Glovebox yet, and why the last one didn't get there.
    @Published private(set) var waiting = 0
    @Published private(set) var sendError = ""

    private var engine: PhoneEngine?
    private var radio: DongleRadio?
    private var run: DongleRun?
    private var sync: DispatchQueue?
    private var syncing = false
    private var background: UIBackgroundTaskIdentifier = .invalid
    private var uploads: UIBackgroundTaskIdentifier = .invalid
    private var looks = 0
    private var settings: AppSettings { .shared }

    private init() {}

    // MARK: what is on

    /// Everything it takes: a dongle, a car, an account, CANary on the server, and no CANary device in the car.
    var enabled: Bool { settings.dongle != nil && settings.phoneCanary && settings.signedIn && settings.vehicleId > 0 && AppModel.shared.garage.canaryOnServer && !carHasDevice }
    /// The car has a CANary device, which does all of this better. A car has one OBD port, so with a CANary in it the
    /// dongle is in another one; a server that goes by the VIN (0.14) finds out which. Unless this phone has that CANary
    /// connected right now: then both are here, on a splitter.
    var carHasDevice: Bool {
        let garage = AppModel.shared.garage
        guard let d = garage.vehicle(settings.vehicleId)?.canaryDevice, !d.onPhone else { return false }
        return !garage.canaryByVin || CanaryLink.shared.states.values.contains { $0.deviceId == d.id }
    }
    /// Whether "Open" means the engine on this phone or the CANary device in the car: whichever the phone is with.
    var pagesHere: Bool { enabled && !CanaryLink.shared.state.isReady || settings.canary == nil }

    /// Starts looking for the dongle, or stops, as the settings say now. Called at every start of the app, also when
    /// iOS brings it back for the dongle, and after every change.
    func refresh() {
        guard enabled, let d = settings.dongle, let id = UUID(uuidString: d.id) else { return stop() }
        guard ensure() else { return }
        configure()
        if radio == nil {
            let r = DongleRadio(restore: "com.au12.glovebox.dongle")
            r.onLink = { [weak self] s in DispatchQueue.main.async { MainActor.assumeIsolated { self?.connected(s) } } }
            r.onEnd = { [weak self] why in DispatchQueue.main.async { MainActor.assumeIsolated { self?.ended(why) } } }
            r.onPower = { [weak self] p in DispatchQueue.main.async { MainActor.assumeIsolated { self?.power(p) } } }
            radio = r
        }
        if run == nil {
            if link != .waiting { link = .waiting }
            radio?.connect(id, name: d.name)
        }
        observeRoute()
    }

    func stop() {
        run?.stop()
        run = nil
        now = EngineNow()
        end()
        radio?.disconnect()
        radio = nil
        if link != .off { link = .off }
    }

    /// Another dongle, or none.
    func use(_ d: PairedDongle?) {
        stop()
        settings.dongle = d
        settings.dongleReadAt = 0
        answersAs = ""
        if d != nil { CriticalAlerts.requestPermission() }
        refresh()
    }

    // MARK: getting in and out

    /// The person got in the car (an automation, CarPlay) or asked for it: connect now, and look for the car.
    func gotIn(_ why: String) {
        guard enabled else { return }
        EventLog.log("Dongle: in the car (\(why))")
        flags.inCar(until: Date().timeIntervalSince1970 + 600)
        refresh()
        if run == nil, let d = settings.dongle, let id = UUID(uuidString: d.id) { radio?.connect(id, name: d.name) } // not after its pause
        run?.nudge()
    }

    func gotOut(_ why: String) {
        EventLog.log("Dongle: out of the car (\(why))")
        flags.inCar(until: 0)
        run?.nudge()
    }

    /// Waits for a drive to be under way or the dongle to be out of reach: an automation gives the app only so long.
    func settled(within seconds: Double) async -> Bool {
        let end = Date().addingTimeInterval(seconds)
        while Date() < end {
            if now.awake && link == .connected { return true }
            try? await Task.sleep(nanoseconds: 300_000_000)
        }
        return link == .connected
    }

    /// CANary's pages are open: the engine reads the car although no drive is on.
    func looking(_ on: Bool) {
        looks = max(0, looks + (on ? 1 : -1))
        flags.looking(looks > 0)
        if on { gotIn("CANary's pages are open") }
    }

    private let flags = DongleFlags()
    private var routed = false
    private func observeRoute() {
        if !routed {
            routed = true
            _ = NotificationCenter.default.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { [weak self] _ in MainActor.assumeIsolated { self?.route() } }
        }
        route()
    }
    private func route() {
        let car = AVAudioSession.sharedInstance().currentRoute.outputs.contains { $0.portType == .carAudio }
        if car != flags.carPlay {
            flags.carPlay = car
            Trace.log("dongle", "CarPlay \(car ? "on" : "off")")
            if car { gotIn("CarPlay") } else { run?.nudge() }
        }
    }

    // MARK: the connection

    private func power(_ p: CBManagerState) {
        if p == .unauthorized { link = .failed("Glovebox isn't allowed to use Bluetooth. Allow it in the phone's Settings.") } else if p == .poweredOff { link = .failed("Bluetooth is off") } else if p == .poweredOn, run == nil, enabled { link = .waiting }
    }

    private func connected(_ s: DongleSerial) {
        guard let engine, enabled else { radio?.disconnect(); return }
        run?.stop()
        link = .connected
        begin()
        flags.byItself = settings.dongleByItself
        let r = DongleRun(s, engine, flags)
        r.said = { [weak self, weak r] e in DispatchQueue.main.async { MainActor.assumeIsolated { if let self, let r, self.run === r { self.heard(e) } } } }
        run = r
        r.start()
    }

    private func heard(_ e: DongleRun.Event) {
        switch e {
        case let .answers(id):
            answersAs = id
            sendSoon()
        case .silent(let another):
            if another { return again(1) }
            link = .failed("The dongle connects but doesn't answer. Help and support › Test an OBD dongle says more.")
            again(600)
        case let .now(n):
            if n != now { now = n }
            follow()
            if n.awake { settings.dongleReadAt = Date().timeIntervalSince1970 }
        case .ended:
            EventLog.log("Dongle: the drive is over")
            flags.inCar(until: 0)
            sendSoon()
        case .leave(let pause): again(Int(pause))
        }
    }

    /// The dongle may have gone to another car. When that car's VIN is one of the garage's, it is that car's dongle from
    /// here on. What it reads goes to the car with the VIN either way: the engine says it, and the server goes by it.
    private func follow() {
        guard let vin = engine?.vin, vin.utf8.count == 17 else { return }
        let garage = AppModel.shared.garage
        let car = garage.carOf(vin, mine: settings.vehicleId)
        guard car > 0, car != settings.vehicleId, let v = garage.vehicle(car) else { return }
        let from = garage.vehicle(settings.vehicleId)?.name ?? ""
        EventLog.log("The dongle is in the \(v.name) now, by its VIN" + (from.isEmpty ? "" : " (it was in the \(from))"))
        settings.vehicleId = car
        configure()
        if !from.isEmpty { CarAlerts.post(.moved(device: "dongle", from: from, to: v.name)) }
    }

    /// Lets go of the dongle and asks for it again after a while.
    private func again(_ pause: Int) {
        run?.stop()
        run = nil
        now = EngineNow()
        guard enabled, let d = settings.dongle, let id = UUID(uuidString: d.id) else { return stop() }
        if case .failed = link {} else { link = .waiting }
        radio?.disconnect()
        radio?.connect(id, name: d.name, delay: pause)
        end()
    }

    private func ended(_ why: String) {
        guard let r = run else {
            if case .failed = link {} else { Trace.log("dongle", "not connected: \(why)") }
            if why.hasPrefix("this phone") || why.hasPrefix("it has") { link = .failed(why.prefix(1).uppercased() + why.dropFirst() + ". Forget it and add it again.") } else if enabled, let d = settings.dongle, let id = UUID(uuidString: d.id), why != "Bluetooth is off" { radio?.connect(id, name: d.name, delay: 5) }
            return
        }
        EventLog.log("Dongle: disconnected (\(why))")
        let driving = now.driving
        r.stop()
        run = nil
        now = EngineNow()
        link = why == "Bluetooth is off" ? .failed(why) : .waiting
        if driving { // out of range for a moment; the drive goes on when it is back, or ends when it isn't
            let left = Date()
            DispatchQueue.main.asyncAfter(deadline: .now() + 120) { [weak self] in
                MainActor.assumeIsolated { if let self, self.run == nil, Date().timeIntervalSince(left) >= 119 { self.engineEnd("the dongle was gone") } }
            }
        }
        if why != "Bluetooth is off", enabled, let d = settings.dongle, let id = UUID(uuidString: d.id) { radio?.connect(id, name: d.name, delay: driving ? 0 : 5) }
        if !driving { end() }
    }

    private func engineEnd(_ why: String) {
        engine?.endDrive("phone: \(why)")
        sendSoon()
        end()
    }

    /// iOS gives a moment to get going, after which the talk with the dongle keeps the app running.
    private func begin() {
        guard background == .invalid else { return }
        background = UIApplication.shared.beginBackgroundTask(withName: "dongle") { [weak self] in self?.end() }
    }
    private func end() {
        guard background != .invalid else { return }
        UIApplication.shared.endBackgroundTask(background)
        background = .invalid
    }

    // MARK: the engine

    private func ensure() -> Bool {
        if engine != nil { return true }
        guard let profiles = Self.profiles() else { return false }
        engine = PhoneEngine(dir: Files.engine, profiles: profiles, device: Self.device())
        engine?.phoneName(Carrier.phone)
        if engine == nil { link = .failed("CANary's engine didn't start on this phone") }
        return engine != nil
    }

    /// What Glovebox calls this phone's engine: made up once, and said to be a phone's.
    private static func device() -> String {
        if let k = UserDefaults.standard.string(forKey: "engineId") { return k }
        let id = "phone-" + UUID().uuidString.lowercased().filter { $0 != "-" }.prefix(8)
        UserDefaults.standard.set(id, forKey: "engineId")
        return id
    }

    /// The vehicle profiles with the index the engine lists, put together once per version of the app.
    private static func profiles() -> URL? {
        guard let from = Bundle.main.url(forResource: "profiles", withExtension: nil) ?? profilesOverride else { return nil }
        let to = Files.engine.appendingPathComponent("profiles", isDirectory: true), stamp = to.appendingPathComponent(".version")
        let fm = FileManager.default
        if let v = try? String(contentsOf: stamp, encoding: .utf8), v == DebugMode.version { return to }
        try? fm.removeItem(at: to)
        try? fm.createDirectory(at: to, withIntermediateDirectories: true)
        var index: [[String: Any]] = []
        for f in ((try? fm.contentsOfDirectory(at: from, includingPropertiesForKeys: nil)) ?? []).sorted(by: { $0.lastPathComponent < $1.lastPathComponent }) where f.pathExtension == "json" {
            guard let d = try? Data(contentsOf: f), let o = Json.object(d), (try? d.write(to: to.appendingPathComponent(f.lastPathComponent))) != nil else { continue }
            index.append(["id": f.deletingPathExtension().lastPathComponent, "name": Json.str(o["name"]), "description": Json.str(o["description"])])
        }
        guard !index.isEmpty, let d = try? JSONSerialization.data(withJSONObject: index), (try? d.write(to: to.appendingPathComponent("index.json"))) != nil else { return nil }
        try? DebugMode.version.write(to: stamp, atomically: true, encoding: .utf8)
        return to
    }
    /// For running without an app bundle.
    static var profilesOverride: URL?

    /// Points the engine at this phone's Glovebox server, token and car.
    func configure() {
        guard let engine else { return }
        let car = AppModel.shared.garage.vehicle(settings.vehicleId)
        let c: [String: Any] = [
            "device_name": String((settings.dongle?.name ?? "OBD dongle").prefix(32)), "send_odometer": true, "units_imperial": car?.odometerUnit != "km",
            "glovebox": ["url": settings.server, "api_key": settings.token, "vehicle_id": settings.vehicleId, "upload_logs": true, "odometer_unit": car?.odometerUnit == "km" ? "km" : "mi"] as [String: Any],
            "vehicle": ["profile": "auto"], "log": ["enabled": true, "retention_days": 30] as [String: Any], "power": ["sleep_enabled": false],
            "tz_offset_min": TimeZone.current.secondsFromGMT() / 60, "debug": ["on": Trace.on, "until": Int(settings.debugUntil)] as [String: Any],
        ]
        _ = engine.api("POST", "/api/config", body: Json.data(c))
    }

    /// The engine's own API, the one a CANary device's pages use.
    func api(method: String, path: String, query: String? = nil, body: Data? = nil) async -> LinkCodec.ApiReply {
        guard ensure(), let engine else { return LinkSession.error(503, "CANary isn't running on this phone right now") }
        let r = await Task.detached { engine.api(method, path, query: query, body: body) }.value
        return LinkCodec.ApiReply(status: r.status, contentType: "", body: r.body)
    }

    // MARK: sending

    /// Brings finished drives and the odometer to Glovebox, now and until they are there or it can't.
    func sendSoon() {
        guard let engine, !syncing else { return }
        syncing = true
        flags.sending = true
        let q = sync ?? DispatchQueue(label: "com.au12.glovebox.engine-sync", qos: .utility)
        sync = q
        // what isn't sent when iOS takes the time away goes with the next connection, or when the app is opened
        uploads = UIApplication.shared.beginBackgroundTask(withName: "drives") { [weak self] in self?.uploadsOver() }
        q.async { [flags] in
            _ = engine.api("POST", "/api/sync")
            let until = Date().addingTimeInterval(170)
            var quiet = 0
            while Date() < until && quiet < 3 {
                engine.sync()
                let s = Self.sent(engine)
                quiet = s.busy || (s.waiting > 0 && s.error.isEmpty) ? 0 : quiet + 1
                DispatchQueue.main.async { MainActor.assumeIsolated { PhoneCanary.shared.sending(s.waiting, s.error) } }
                Thread.sleep(forTimeInterval: 1)
            }
            flags.sending = false
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    PhoneCanary.shared.syncing = false
                    PhoneCanary.shared.uploadsOver()
                }
            }
        }
    }

    private func uploadsOver() {
        guard uploads != .invalid else { return }
        UIApplication.shared.endBackgroundTask(uploads)
        uploads = .invalid
    }

    private func sending(_ n: Int, _ error: String) {
        if waiting != n { waiting = n }
        if sendError != error { sendError = error }
    }

    nonisolated private static func sent(_ e: PhoneEngine) -> (waiting: Int, error: String, busy: Bool) {
        let s = Json.object(e.api("GET", "/api/status").body)?["sync"] as? [String: Any]
        return (Json.int(s?["pending_trips"]), Json.str(s?["last_error"]), Json.bool(s?["busy"]))
    }

    /// Debug mode: the engine's record of its talk with the dongle, into the phone's own.
    func trace() async {
        guard let engine, Trace.on else { return }
        await DeviceTrace.read("phone", Int(ProcessInfo.processInfo.processIdentifier)) { q in engine.api("GET", "/api/trace", query: q).body }
    }

    /// The engine's side for a report; nil when there is none.
    func bundle() async -> String? {
        guard let engine else { return nil }
        let r = await Task.detached { engine.api("GET", "/api/support/bundle") }.value
        return r.status == 200 ? String(decoding: r.body, as: UTF8.self) : nil
    }
}

/// What the screens and iOS know that the thread with the dongle has to.
final class DongleFlags: @unchecked Sendable {
    private let lock = NSLock()
    private var until = 0.0, isLooking = false, isCarPlay = false, isSending = false, self_ = true
    private func get<T>(_ f: () -> T) -> T { lock.lock(); defer { lock.unlock() }; return f() }
    func inCar(until t: Double) { get { until = t } }
    func looking(_ on: Bool) { get { isLooking = on } }
    var inCar: Bool { get { isCarPlay || until > Date().timeIntervalSince1970 } }
    var looking: Bool { get { isLooking } }
    var carPlay: Bool { get { get { isCarPlay } } set { get { isCarPlay = newValue } } }
    var sending: Bool { get { get { isSending } } set { get { isSending = newValue } } }
    var byItself: Bool { get { get { self_ } } set { get { self_ = newValue } } }
}

/// The talk with the car over one connection to the dongle, on a thread of its own.
final class DongleRun: @unchecked Sendable {
    enum Event { case answers(String), silent(another: Bool), now(EngineNow), ended, leave(Double) }
    var said: (Event) -> Void = { _ in }
    private let serial: DongleSerial, engine: PhoneEngine, flags: DongleFlags
    private let bell = NSCondition()
    private var over = false, rung = false
    /// When the last connection ended, across connections.
    nonisolated(unsafe) private static var watch = DongleWatch()
    /// One conversation at a time: a new connection waits for the last one's thread to finish.
    private static let turn = NSLock()

    init(_ s: DongleSerial, _ e: PhoneEngine, _ f: DongleFlags) { serial = s; engine = e; flags = f }

    func start() {
        let t = Thread { [self] in work() }
        t.name = "dongle"
        t.stackSize = 1 << 20
        t.qualityOfService = .userInitiated
        t.start()
    }

    /// No more after the current request.
    func stop() { bell.lock(); over = true; bell.broadcast(); bell.unlock() }
    /// Something changed: look again now.
    func nudge() { bell.lock(); rung = true; bell.broadcast(); bell.unlock() }

    private var ended: Bool { bell.lock(); defer { bell.unlock() }; return over || !serial.connected }
    private func rest(_ s: Double) {
        let until = Date().addingTimeInterval(s)
        bell.lock()
        while !over && !rung && bell.wait(until: until) {}
        rung = false
        bell.unlock()
    }

    private func work() {
        let t = { Date().timeIntervalSince1970 }
        Self.turn.lock()
        engine.use(serial)
        defer { engine.use(nil); Self.watch.ended(t()); Self.turn.unlock() }
        guard let id = engine.start() else {
            if !ended { said(.silent(another: serial.wrongChannel())) }
            return
        }
        EventLog.log("Dongle: connected (\(id))")
        said(.answers(id))
        Self.watch.connected(t())
        Self.watch.byItself = flags.byItself
        var drove = false, told = 0.0, alerted = 0.0
        while !ended {
            let reading = Self.watch.reading
            let n = engine.now
            let volts = reading ? n.voltage : engine.voltage()
            let move = Self.watch.next(.init(now: t(), inCar: flags.inCar, looking: flags.looking, voltage: volts, engine: reading ? n : EngineNow(), sending: flags.sending))
            if Self.watch.wake { Self.watch.wake = false; engine.tell(.wake); Trace.log("dongle", "looking for the car, battery \(volts.map { String(format: "%.1f V", $0) } ?? "unknown")") }
            if n.driving && !drove { drove = true; EventLog.log("Dongle: a drive has begun") }
            if drove && !n.driving && !n.awake { drove = false; said(.ended) }
            if t() - told > 1 { told = t(); var s = n; if !reading { s.voltage = volts }; said(.now(s)) }
            switch move {
            case .read:
                engine.step()
                if n.driving && t() - alerted > 5 {
                    alerted = t()
                    let found = CriticalAlerts.fromFindings(engine.api("GET", "/api/findings").body)
                    if found.count > 2 { DispatchQueue.main.async { CriticalAlerts.post(found) } }
                    Task { await PhoneCanary.shared.trace() }
                }
            case let .listen(s): rest(s)
            case let .leave(pause):
                if engine.now.driving { engine.endDrive("phone: the car stopped answering") }
                return said(.leave(pause))
            }
        }
    }
}
