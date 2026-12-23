import CoreBluetooth
import Foundation
import UIKit

/// The Bluetooth LE links to this phone's CANarys (au12/CANary `docs/phone-link.md`), one for each car that has one.
///
/// iOS keeps a pending connection to every paired device and makes it the moment the device shows up, which CANary
/// only does while the car is on or just after: so the phone connects in the car and not at home, with no scanning
/// and with the app closed too. State restoration brings the app back for it. A connection that ends is asked for
/// again at once.
///
/// What is said on a connection is `LinkSession`'s, what is copied `Courier`'s and what goes to Glovebox `Carrier`'s.
@MainActor
final class CanaryLink: NSObject, ObservableObject {
    static let shared = CanaryLink()

    nonisolated static let service = CBUUID(string: "6e1c0001-a0b2-4d4e-9c1f-ca0a1e000000")
    nonisolated static let rxUUID = CBUUID(string: "6e1c0002-a0b2-4d4e-9c1f-ca0a1e000000")
    nonisolated static let txUUID = CBUUID(string: "6e1c0003-a0b2-4d4e-9c1f-ca0a1e000000")
    nonisolated static let bluetoothOff = "Bluetooth is off"

    /// Every paired CANary's link, by the identifier iOS gives it.
    @Published private(set) var states: [String: LinkState] = [:]
    /// The link to the CANary the screens show.
    @Published private(set) var state: LinkState = .off
    /// What is being copied from it.
    @Published private(set) var collecting: Collecting?
    /// Found while looking for a device to pair.
    @Published private(set) var found: [CBPeripheral] = []
    @Published private(set) var bluetoothOn = false
    /// False when the person turned the app's Bluetooth permission down.
    @Published private(set) var allowed = true
    /// Why each CANary's last connection ended: "asleep" when it said goodbye, otherwise the radio's reason in words.
    private(set) var endings: [String: String] = [:]

    private var central: CBCentralManager?
    /// False until the first CANary is paired or looked for: before that Bluetooth isn't asked about.
    var started: Bool { central != nil }
    private var links: [String: CanaryConnection] = [:]
    private var asking: CBCentralManager?
    private var wantScan = false
    private var typed: [String: String] = [:]
    private var toPair: UUID?
    /// The one to pair with, by Glovebox's name for it, while looking for it.
    private var wanted: String?
    private var settings: AppSettings { .shared }

    private override init() { super.init() }

    /// Starts Bluetooth. Not before a CANary is paired or looked for: it makes iOS ask for the permission. Restores
    /// what iOS kept for us when it brings the app back.
    func start() {
        guard central == nil else { return }
        central = CBCentralManager(delegate: self, queue: nil, options: [CBCentralManagerOptionRestoreIdentifierKey: "com.au12.glovebox.canary",
                                                                        CBCentralManagerOptionShowPowerAlertKey: false])
    }

    /// iOS's own question to switch Bluetooth on, which has a button for it. Only asked for by the person.
    func askForBluetooth() {
        asking = CBCentralManager(delegate: nil, queue: nil, options: [CBCentralManagerOptionShowPowerAlertKey: true])
        DispatchQueue.main.asyncAfter(deadline: .now() + 10) { [weak self] in MainActor.assumeIsolated { self?.asking = nil } }
    }

    // MARK: pairing

    func scan(for device: String? = nil) {
        start()
        found = []
        wanted = device
        wantScan = true
        guard let central, central.state == .poweredOn else { return } // starts once Bluetooth is ready
        central.scanForPeripherals(withServices: [Self.service])
    }

    func stopScan() {
        wantScan = false
        if let central, central.isScanning { central.stopScan() }
    }

    /// Pairs with `p`. The code comes from Glovebox, or is typed in when the device asks for one.
    func pair(_ p: CBPeripheral) {
        stopScan()
        let id = p.identifier.uuidString
        settings.sawCanary(id: id, name: p.name ?? "CANary", device: wanted.flatMap { Self.isIt(p, $0) ? $0 : nil } ?? "")
        wanted = nil
        CriticalAlerts.requestPermission()
        guard let central else { return }
        links[id]?.end()
        let l = CanaryConnection(p, central, self)
        links[id] = l
        l.connect()
    }

    /// Pairs with one that was found in "Add a device", as soon as Bluetooth is ready.
    func pair(_ id: UUID) {
        toPair = id
        start()
        guard let central, central.state == .poweredOn, let p = central.retrievePeripherals(withIdentifiers: [id]).first else { return }
        toPair = nil
        pair(p)
    }

    /// Whether this one calls itself by the end of that CANary's id ("CANary-0a7b").
    static func isIt(_ p: CBPeripheral, _ device: String) -> Bool {
        device.count > 4 && (p.name ?? "").lowercased() == "canary-" + device.suffix(4).lowercased()
    }

    /// "Use this phone instead": takes CANary over from the phone that has it: the one the screens show, or the one that is elsewhere.
    func take() {
        guard let id = states.first(where: { $0.value.elsewhere != nil })?.key ?? settings.canaryPeripheral else { return }
        links[id]?.again(take: true)
    }

    /// The app came to the front: a CANary that another phone had is asked again, though not all the time.
    func lookAgain() {
        connectAll()
        links.values.forEach { $0.askAgain() }
    }

    /// Connects now: the person asked, or typed a code in.
    func retry(code: String?) {
        guard let id = settings.canaryPeripheral else { return }
        if let code { typed[id] = code }
        if links[id] == nil { connectAll() } else { links[id]?.again() }
    }

    /// Forgets the CANary the screens show. Drives already on the phone still go to Glovebox.
    func forget() {
        guard let id = settings.canaryPeripheral else { return }
        links.removeValue(forKey: id)?.leave()
        states[id] = nil
        endings[id] = nil
        typed[id] = nil
        settings.dropCanary(id)
        show()
    }

    /// Which CANary the screens show.
    func choose(_ id: String) {
        settings.showCanary(id)
        show()
    }

    /// Keeps a pending connection to every paired CANary. Costs nothing when they are there already.
    func connectAll() {
        guard !settings.canaries.isEmpty else { return }
        start()
        guard let central, central.state == .poweredOn else { return }
        for c in settings.canaries {
            if links[c.id] == nil, let id = UUID(uuidString: c.id), let p = central.retrievePeripherals(withIdentifiers: [id]).first {
                links[c.id] = CanaryConnection(p, central, self)
            }
            links[c.id]?.connect()
        }
    }

    // MARK: the API, as CANary's pages use it

    /// The connected one the screens show, or whichever is connected.
    private var shown: CanaryConnection? {
        settings.canaryPeripheral.flatMap { links[$0] }.flatMap { $0.state.isReady ? $0 : nil } ?? links.values.first { $0.state.isReady }
    }

    func api(method: String, path: String, query: String? = nil, body: Data? = nil) async -> LinkCodec.ApiReply {
        guard let s = shown?.session else { return LinkSession.error(503, "CANary isn't connected") }
        return await s.api(method, path, query: query, body: body)
    }

    /// Waits a moment for a connection that dropped to come back.
    func ready(within seconds: Double) async -> Bool {
        let end = Date().addingTimeInterval(seconds)
        while shown == nil {
            if Date() >= end { return false }
            try? await Task.sleep(nanoseconds: 200_000_000)
        }
        return true
    }

    /// Looks at what the CANarys have again, now.
    func poke() { links.values.forEach { $0.courier?.poke() } }

    // MARK: what the connections say

    fileprivate func changed(_ l: CanaryConnection) {
        guard links[l.id] === l else { return }
        if states[l.id] != l.state { states[l.id] = l.state }
        show()
    }

    fileprivate func ended(_ l: CanaryConnection, _ why: String?) { endings[l.id] = why }

    private func show() {
        let mine = settings.canaryPeripheral
        let best = mine.flatMap { states[$0] }.flatMap { $0.isReady ? $0 : nil } ?? states.values.first { $0.isReady } ?? states.values.first { $0.elsewhere != nil } ?? mine.flatMap { states[$0] } ?? states.values.first ?? .off
        if state != best { state = best }
        let c = shown?.collecting
        if collecting != c { collecting = c }
    }

    /// The pairing code for a CANary: typed in, or the one Glovebox has for it.
    fileprivate func code(_ id: String) -> String? {
        if let t = typed[id] { return t }
        let c = settings.canaries.first { $0.id == id }
        return AppModel.shared.garage.codeFor(device: c?.device ?? "", name: c?.name ?? "", mine: settings.vehicleId)
    }

    fileprivate func signedIn(_ id: String) { typed[id] = nil }
}

// MARK: - CoreBluetooth (callbacks come on the main queue)

extension CanaryLink: CBCentralManagerDelegate {
    nonisolated func centralManagerDidUpdateState(_ c: CBCentralManager) {
        MainActor.assumeIsolated {
            Trace.log("app", "Bluetooth \(c.state == .poweredOn ? "on" : "not on (\(c.state.rawValue))")")
            bluetoothOn = c.state == .poweredOn
            allowed = c.state != .unauthorized
            if c.state == .poweredOn {
                connectAll()
                if let toPair { pair(toPair) }
                if wantScan { c.scanForPeripherals(withServices: [Self.service]) }
            } else if c.state != .unknown && c.state != .resetting {
                // iOS says nothing about connections that end this way, and its objects are no good afterwards
                let all = links
                links = [:]
                for (id, l) in all {
                    l.end()
                    endings[id] = Self.bluetoothOff
                    states[id] = .failed(Self.bluetoothOff, stuck: true)
                }
                show()
            }
        }
    }

    nonisolated func centralManager(_ c: CBCentralManager, willRestoreState dict: [String: Any]) {
        MainActor.assumeIsolated {
            for p in dict[CBCentralManagerRestoredStatePeripheralsKey] as? [CBPeripheral] ?? [] {
                let id = p.identifier.uuidString
                Trace.log("app", "iOS brought the app back for CANary (\(p.state.rawValue))")
                if settings.canaries.contains(where: { $0.id == id }) { links[id] = CanaryConnection(p, c, self) }
            }
        }
    }

    nonisolated func centralManager(_ c: CBCentralManager, didDiscover p: CBPeripheral, advertisementData: [String: Any], rssi: NSNumber) {
        MainActor.assumeIsolated {
            if !found.contains(where: { $0.identifier == p.identifier }) { found.append(p) }
        }
    }

    nonisolated func centralManager(_ c: CBCentralManager, didConnect p: CBPeripheral) {
        MainActor.assumeIsolated {
            if let l = links[p.identifier.uuidString] { l.connected() } else { c.cancelPeripheralConnection(p) }
        }
    }

    nonisolated func centralManager(_ c: CBCentralManager, didFailToConnect p: CBPeripheral, error: Error?) {
        MainActor.assumeIsolated { links[p.identifier.uuidString]?.down(error) }
    }

    nonisolated func centralManager(_ c: CBCentralManager, didDisconnectPeripheral p: CBPeripheral, error: Error?) {
        MainActor.assumeIsolated { links[p.identifier.uuidString]?.down(error) }
    }
}

// MARK: - one connection

/// The link to one CANary, from the pending connection through sign-in to the courier's work, and back again when it ends.
@MainActor
final class CanaryConnection: NSObject {
    let id: String
    private let peripheral: CBPeripheral
    private let central: CBCentralManager
    private unowned let owner: CanaryLink

    private(set) var state: LinkState = .off { didSet { if state != oldValue { owner.changed(self) } } }
    private(set) var session: LinkSession?
    private(set) var courier: Courier?
    private(set) var collecting: Collecting? { didSet { if collecting != oldValue { owner.changed(self) } } }

    private var pipe: BlePipe?
    private var host: Host?
    private var rx: CBCharacteristic?
    private var tasks: [Task<Void, Never>] = []
    private var over = false
    private var slept = false
    /// It said it was about to restart: a connection that ends now is no surprise.
    private var restarting = false
    /// iOS was asked to connect and hasn't answered.
    private var pending = false
    private var connectedAt = Date.distantPast
    /// Connections in a row that ended almost at once.
    private var quick = 0
    private var triedCode: String?
    /// "Use this phone instead" was tapped: the next hello takes CANary over, once.
    private var taking = false
    /// When this phone last heard that another one has CANary.
    private var turnedAwayAt = Date.distantPast
    private static let askAgainAfter = 20.0

    init(_ p: CBPeripheral, _ central: CBCentralManager, _ owner: CanaryLink) {
        id = p.identifier.uuidString
        peripheral = p
        self.central = central
        self.owner = owner
        super.init()
        p.delegate = self
    }

    // MARK: asking for it

    /// Asks iOS to connect whenever the device is there. Changes nothing when it is asked or connected already, or
    /// when the device wants a code nobody has.
    func connect(after delay: Int = 0) {
        if over { return }
        switch state {
        case .ready, .pairing: return
        case .refused: if owner.code(id) == nil || owner.code(id) == triedCode { return }
        default: break
        }
        if pending { return }
        switch peripheral.state {
        case .connected where session == nil && rx == nil && state == .off:
            // kept by iOS from before the app was ended: what was said on it is lost, so it starts over
            central.cancelPeripheralConnection(peripheral)
            state = .connecting
            return
        case .connected: return
        case .connecting: break // a pending one from before: asking again is harmless
        default: break
        }
        pending = true
        // while another phone has it that stays on the screens, not that this one waits to ask again
        if state.elsewhere == nil || delay == 0 { state = .connecting }
        central.connect(peripheral, options: delay > 0 ? [CBConnectPeripheralOptionStartDelayKey: delay] : nil)
    }

    /// Another phone had it: asks again now, but not more often than every twenty seconds.
    func askAgain() {
        if state.elsewhere != nil, Date().timeIntervalSince(turnedAwayAt) > Self.askAgainAfter { again() }
    }

    /// Leaves for good and on purpose, so CANary is told: the next phone need not wait whether this one comes back.
    func leave() {
        guard state.isReady, let s = session else { return end() }
        Task {
            await s.leave()
            end()
        }
    }

    /// Drops what there is and connects anew, now. `take`: although another phone has it.
    func again(take: Bool = false) {
        taking = take
        quick = 0
        triedCode = nil
        let was = peripheral.state
        state = .off
        pending = false
        central.cancelPeripheralConnection(peripheral)
        // a live one says when it has ended, and is asked for again then; a pending one says nothing
        if was != .connected { connect() } else { state = .connecting }
    }

    /// For good: forgotten, or Bluetooth is off.
    func end() {
        over = true
        close()
        pending = false
        if peripheral.state != .disconnected { central.cancelPeripheralConnection(peripheral) }
    }

    // MARK: what iOS says

    func connected() {
        pending = false
        slept = false
        restarting = false
        connectedAt = Date()
        rx = nil
        owner.ended(self, nil)
        Trace.log("ble", "connected; services next")
        if case .refused = state { state = .connecting }
        if case .failed = state { state = .connecting }
        peripheral.discoverServices([CanaryLink.service])
        run { [weak self] in
            try? await Task.sleep(nanoseconds: 20_000_000_000)
            guard let self, !Task.isCancelled, self.session == nil, self.peripheral.state == .connected else { return }
            self.drop("nothing came after connecting")
        }
    }

    func down(_ error: Error?) {
        pending = false
        let words = slept ? "asleep" : restarting ? "CANary restarted" : Self.words(error)
        Trace.log("ble", "state=0 status=\((error as? CBError)?.code.rawValue ?? 0) (\(words)) after \(Int(Date().timeIntervalSince(connectedAt).clamped(0, 1e6))) s")
        let lived = Date().timeIntervalSince(connectedAt)
        if state.isReady { EventLog.log("CANary: \(slept ? "asleep" : restarting ? "it restarted" : "connection lost (\(words))")") }
        close()
        if over { return }
        owner.ended(self, words)
        if let e = error as? CBError {
            if e.code == .peerRemovedPairingInformation {
                state = .failed("This phone remembers an old pairing that CANary has forgotten. In Settings › Bluetooth tap the ⓘ next to CANary, then Forget This Device, and try again here.", stuck: true)
                return
            }
            if e.code == .encryptionTimedOut { return pairingRefused() }
        }
        if case .refused = state { return }
        if case .failed(_, true) = state { return }
        // Another phone has it for this drive: this one keeps off, and asks again when CANary said. It frees its place a
        // minute after that phone is gone; the pause is iOS's to count, so this works in the background too.
        if case let .elsewhere(_, _, _, wait) = state { return connect(after: taking ? 0 : wait) }
        // Straight back. One that keeps ending at once gets longer and longer pauses, one that said it goes to sleep a
        // moment to do so. iOS counts the pause itself, so this works with the app in the background too.
        quick = !slept && lived < 8 ? quick + 1 : 0
        state = .connecting
        connect(after: slept ? 5 : quick == 0 ? 0 : min(60, 1 << min(quick, 6)))
    }

    private func pairingRefused() {
        state = .failed("The iPhone's request to pair wasn't accepted. Try again and tap Pair when it asks.", stuck: true)
        if peripheral.state == .connected { central.cancelPeripheralConnection(peripheral) }
    }

    private func drop(_ why: String) {
        Trace.log("ble", "dropping the connection: \(why)")
        central.cancelPeripheralConnection(peripheral)
    }

    /// Lets go of everything that belonged to the last connection.
    private func close() {
        session?.close()
        session = nil
        courier?.close()
        courier = nil
        pipe?.close()
        pipe = nil
        host = nil
        rx = nil
        tasks.forEach { $0.cancel() }
        tasks = []
        collecting = nil
    }

    private func run(_ work: @escaping @MainActor () async -> Void) { tasks.append(Task { await work() }) }

    // MARK: the conversation

    private func talk(_ rx: CBCharacteristic) {
        let pipe = BlePipe(peripheral, rx), host = Host(self)
        let s = LinkSession(pipe, host: host)
        self.pipe = pipe
        self.host = host
        session = s
        state = .pairing
        Trace.log("ble", "ready after \(Int(Date().timeIntervalSince(connectedAt) * 1000)) ms, pieces of \(pipe.pieceSize) B")
        let code = owner.code(id), key = AppSettings.shared.canaryKey(), take = taking
        triedCode = code
        taking = false
        run { [weak self] in
            let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? ""
            let r = await s.signIn(key: key, code: code, me: ["phone": Carrier.phone, "app": version, "os": "ios", "courier": true], take: take)
            guard let self, self.session === s else { return }
            switch r {
            case let .ok(device, name, hello): self.signedIn(s, pipe, device, name, hello)
            case let .taken(device, name, seat):
                self.owner.signedIn(self.id)
                AppSettings.shared.sawCanary(id: self.id, name: name, device: device)
                self.elsewhere(device, name, seat.by, seat.waitS)
            case let .refused(reason):
                self.state = .refused(reason: Self.friendly(reason), needCode: true)
                EventLog.log("CANary turned this phone away: \(reason)")
                self.drop("turned away: \(reason)")
            case .noAnswer:
                if pipe.pairingFailed { self.pairingRefused() } else { self.drop("no answer to the sign-in") }
            }
        }
    }

    /// Another phone has CANary: hang up, and say who.
    private func elsewhere(_ device: String, _ name: String, _ by: String, _ wait: Int) {
        turnedAwayAt = Date()
        state = .elsewhere(deviceId: device, name: name, by: by, waitS: wait)
        drop("another phone has CANary")
    }

    private func signedIn(_ s: LinkSession, _ pipe: BlePipe, _ device: String, _ name: String, _ hello: Hello?) {
        quick = 0
        owner.signedIn(id)
        pipe.sendAgainWhenFull = hello != nil
        AppSettings.shared.sawCanary(id: id, name: name, device: device)
        let store = Carrier.shared.store
        store.named(device, name)
        if let hello { store.started(device, boot: hello.boot, uptime: hello.uptimeS) }
        state = .ready(deviceId: device, name: name, firmware: hello?.firmware ?? "", collects: hello != nil)
        EventLog.log("CANary: connected to \(name.isEmpty ? "it" : name)\(hello.map { ", firmware \($0.firmware)" } ?? "")")
        run { await Carrier.shared.settle(device) }
        run { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 10_000_000_000)
                if Trace.on, let self, self.peripheral.state == .connected { self.peripheral.readRSSI() }
            }
        }
        guard hello != nil else { return }
        let c = Courier(store, s, me: Carrier.phone, room: { Files.freeBytes() }, changed: { [weak self] x in
            DispatchQueue.main.async { if let self, self.session === s { self.collecting = x } }
        }, arrived: {
            DispatchQueue.main.async { Carrier.shared.arrived() }
        })
        courier = c
        tasks.append(Task.detached { await c.run() })
        tasks.append(Task.detached {
            await DeviceTrace.follow(s, byUs: { DebugMode.canaryByUs == $0 }, setByUs: { DebugMode.canaryByUs = $0 ?? "" }, until: { Int(Date().timeIntervalSince1970) + DebugMode.autoOffDays * 86_400 })
        })
    }

    fileprivate func event(_ ev: String, _ why: String, _ by: String) {
        if ev == "bye", why == "taken" {
            EventLog.log("CANary: \(LinkCodec.shownPhone(by)) has it now")
            guard case let .ready(device, name, _, _) = state else { return }
            return elsewhere(device, name, by, 120)
        }
        if ev == "bye" {
            restarting = why == "restart"
            slept = !restarting
        }
        courier?.poke()
    }

    fileprivate func signedOut(_ reason: String) {
        state = .refused(reason: Self.friendly(reason), needCode: true)
        drop("signed out: \(reason)")
    }

    fileprivate func broken(_ s: LinkSession?, _ why: String) { if s === session { drop(why) } }

    /// What the device calls "no", in words that say what to do.
    private static func friendly(_ reason: String) -> String {
        if reason.contains("too many wrong codes") { return "Too many wrong codes. Wait a minute, then try again" }
        if reason.contains("wrong pairing code") { return "That isn't CANary's code" }
        if reason.contains("already paired") || reason.contains("isn't paired") { return "This CANary already belongs to a phone, so it wants its code" }
        if reason.contains("15 minutes") { return "This CANary wants its code, or a restart" }
        if reason.contains("just forgotten") { return "CANary was told to forget its phones, so it wants its code" }
        return reason.prefix(1).uppercased() + reason.dropFirst()
    }

    /// Why a connection ended, in words.
    private static func words(_ error: Error?) -> String {
        guard let error else { return "ended by the phone" }
        guard let e = error as? CBError else { return error.localizedDescription }
        switch e.code {
        case .connectionTimeout: return "out of range, or CANary's radio went quiet"
        case .peripheralDisconnected: return "ended by CANary"
        case .connectionFailed: return "the connection could not be made"
        case .connectionLimitReached: return "the phone has too many Bluetooth connections"
        case .peerRemovedPairingInformation: return "CANary has forgotten the pairing"
        case .encryptionTimedOut: return "the pairing was not finished"
        default: return e.localizedDescription
        }
    }

    // MARK: -

    /// Hands what the session says over to the connection, on the main queue.
    private final class Host: LinkHost, @unchecked Sendable {
        private weak var link: CanaryConnection?
        init(_ l: CanaryConnection) { link = l }
        private func main(_ f: @escaping @MainActor (CanaryConnection) -> Void) {
            DispatchQueue.main.async { [weak link] in MainActor.assumeIsolated { if let link, link.host === self { f(link) } } }
        }
        func relay(_ request: LinkCodec.HttpRequest) async -> Data { await Carrier.relay(request) }
        func critical(_ json: Data) { DispatchQueue.main.async { MainActor.assumeIsolated { CriticalAlerts.post(json) } } }
        func event(_ event: [String: Any]) {
            let ev = Json.str(event["ev"]), why = Json.str(event["why"]), by = Json.str(event["by"])
            main { $0.event(ev, why, by) }
        }
        func signedOut(_ reason: String) { main { $0.signedOut(reason) } }
        func broken(_ why: String) { main { l in l.broken(l.session, why) } }
    }
}

extension CanaryConnection: CBPeripheralDelegate {
    nonisolated func peripheral(_ p: CBPeripheral, didDiscoverServices error: Error?) {
        MainActor.assumeIsolated {
            guard let s = p.services?.first(where: { $0.uuid == CanaryLink.service }) else {
                Trace.log("ble", "no CANary among \(p.services?.count ?? 0) services: \(error?.localizedDescription ?? "no error")")
                if error == nil { state = .failed("This CANary's firmware is too old for the phone. Update it on its own page to 0.8 or later.", stuck: true) }
                return drop("no phone link")
            }
            p.discoverCharacteristics([CanaryLink.rxUUID, CanaryLink.txUUID], for: s)
        }
    }

    nonisolated func peripheral(_ p: CBPeripheral, didDiscoverCharacteristicsFor s: CBService, error: Error?) {
        MainActor.assumeIsolated {
            guard let tx = s.characteristics?.first(where: { $0.uuid == CanaryLink.txUUID }), let rx = s.characteristics?.first(where: { $0.uuid == CanaryLink.rxUUID }) else {
                return drop("the phone link is not complete: \(error?.localizedDescription ?? "no error")")
            }
            self.rx = rx
            p.setNotifyValue(true, for: tx)
        }
    }

    nonisolated func peripheral(_ p: CBPeripheral, didUpdateNotificationStateFor ch: CBCharacteristic, error: Error?) {
        MainActor.assumeIsolated {
            guard ch.uuid == CanaryLink.txUUID, session == nil else { return }
            if let error, BlePipe.wantsPairing(error) { return pairingRefused() }
            guard error == nil, ch.isNotifying, let rx else { return drop("notifications: \(error?.localizedDescription ?? "not on")") }
            // CANary only talks over an encrypted link: the first thing written makes iOS pair, and ask the person once
            talk(rx)
        }
    }

    nonisolated func peripheral(_ p: CBPeripheral, didWriteValueFor ch: CBCharacteristic, error: Error?) {
        MainActor.assumeIsolated { pipe?.wrote(error) }
    }

    nonisolated func peripheral(_ p: CBPeripheral, didUpdateValueFor ch: CBCharacteristic, error: Error?) {
        MainActor.assumeIsolated {
            guard ch.uuid == CanaryLink.txUUID, let v = ch.value else { return }
            session?.feed(v)
        }
    }

    nonisolated func peripheral(_ p: CBPeripheral, didReadRSSI rssi: NSNumber, error: Error?) {
        MainActor.assumeIsolated {
            if error == nil { Trace.log("ble", "signal=\(rssi) dBm in=\(session?.received ?? 0) out=\(session?.sent ?? 0)") }
        }
    }

    nonisolated func peripheral(_ p: CBPeripheral, didModifyServices gone: [CBService]) {
        MainActor.assumeIsolated {
            // CANary was updated: what the phone knew about it is out of date
            if gone.contains(where: { $0.uuid == CanaryLink.service }) { drop("CANary's services changed") }
        }
    }
}

/// The radio's side of a conversation: one piece at a time, each acknowledged by CANary. Its state is touched on the
/// main queue only, where CoreBluetooth calls back.
private final class BlePipe: LinkPipe, @unchecked Sendable {
    private let peripheral: CBPeripheral
    private let rx: CBCharacteristic
    /// What fits one packet: longer writes go in several and are slower.
    let pieceSize: Int
    /// CANary 0.8 says "full" for a piece it didn't take; before that the same answer came for pieces it did.
    var sendAgainWhenFull = false
    private(set) var pairingFailed = false
    private var waiting: CheckedContinuation<Bool, Never>?
    private var piece = Data()
    private var tries = 0
    private var closed = false

    init(_ p: CBPeripheral, _ rx: CBCharacteristic) {
        peripheral = p
        self.rx = rx
        pieceSize = min(max(20, p.maximumWriteValueLength(for: .withoutResponse)), 512)
    }

    func write(_ piece: Data) async -> Bool {
        await withCheckedContinuation { c in
            DispatchQueue.main.async {
                if self.closed || self.peripheral.state != .connected { return c.resume(returning: false) }
                self.waiting = c
                self.piece = piece
                self.tries = 0
                self.peripheral.writeValue(piece, for: self.rx, type: .withResponse)
            }
        }
    }

    static func wantsPairing(_ error: Error) -> Bool {
        guard let e = error as? CBATTError else { return false }
        return e.code == .insufficientAuthentication || e.code == .insufficientEncryption || e.code == .insufficientEncryptionKeySize
    }

    func wrote(_ error: Error?) {
        guard waiting != nil else { return }
        if let error {
            if (error as? CBATTError)?.code == .insufficientResources, sendAgainWhenFull, tries < 40 {
                tries += 1
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) {
                    if self.waiting != nil, !self.closed { self.peripheral.writeValue(self.piece, for: self.rx, type: .withResponse) }
                }
                return
            }
            Trace.log("ble", "a write failed: \(error.localizedDescription)")
            if Self.wantsPairing(error) { pairingFailed = true }
        }
        done(error == nil)
    }

    func close() {
        closed = true
        done(false)
    }

    private func done(_ ok: Bool) {
        let c = waiting
        waiting = nil
        c?.resume(returning: ok)
    }
}

private extension Double {
    func clamped(_ low: Double, _ high: Double) -> Double { min(max(self, low), high) }
}
