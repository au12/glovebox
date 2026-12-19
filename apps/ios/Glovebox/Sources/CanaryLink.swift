import CoreBluetooth
import Foundation
import UIKit

/// Where the Bluetooth link to the car's CANary device stands.
enum LinkState: Equatable {
    case off
    /// Waiting for CANary to appear: iOS connects by itself when it does (the car is on).
    case waiting
    case connecting
    case pairing
    case ready(deviceId: String, name: String)
    case refused(reason: String, needCode: Bool)
    case failed(String)

    var isReady: Bool { if case .ready = self { return true } else { return false } }
}

/// The Bluetooth LE link to a CANary device (au12/CANary `docs/phone-link.md`), the same protocol as
/// the Android app. It carries CANary's API (its pages in the app) and, the other way, CANary's own
/// uploads to Glovebox when it has no Wi-Fi: the phone makes those requests for it, only to the
/// Glovebox server this phone is signed in to.
///
/// iOS keeps a pending connection to the paired device and makes it when the device starts
/// advertising, which CANary only does while the car is on or just after: so the phone connects in
/// the car and not at home, with no scanning. State restoration brings the app back for it.
@MainActor
final class CanaryLink: NSObject, ObservableObject {
    static let shared = CanaryLink()

    static let service = CBUUID(string: "6e1c0001-a0b2-4d4e-9c1f-ca0a1e000000")
    static let rxUUID = CBUUID(string: "6e1c0002-a0b2-4d4e-9c1f-ca0a1e000000")
    static let txUUID = CBUUID(string: "6e1c0003-a0b2-4d4e-9c1f-ca0a1e000000")

    @Published private(set) var state: LinkState = .off
    /// Found while looking for a device to pair.
    @Published private(set) var found: [CBPeripheral] = []
    @Published private(set) var bluetoothOn = false

    private var central: CBCentralManager!
    private var peripheral: CBPeripheral?
    private var rx: CBCharacteristic?
    private var tx: CBCharacteristic?
    private let assembler = LinkCodec.Assembler()
    private var code: String?

    private var writeWaiter: CheckedContinuation<Bool, Never>?
    private var pairWaiter: CheckedContinuation<LinkCodec.PairReply?, Never>?
    private var apiWaiter: CheckedContinuation<LinkCodec.ApiReply, Never>?
    private var writing = false
    private var apiBusy = false
    /// Which request a timeout belongs to, so an old one never ends a newer request.
    private var apiSeq = 0
    private var wantScan = false
    private var pairSeq = 0

    private var settings: AppSettings { .shared }

    private override init() {
        super.init()
    }

    /// Starts Bluetooth; called once at launch. Restores a pending connection iOS kept for us.
    func start() {
        guard central == nil else { return }
        central = CBCentralManager(delegate: self, queue: nil, options: [CBCentralManagerOptionRestoreIdentifierKey: "com.au12.glovebox.canary",
                                                                        CBCentralManagerOptionShowPowerAlertKey: false])
    }

    // MARK: pairing

    func scan() {
        start()
        found = []
        wantScan = true
        guard central.state == .poweredOn else { return } // starts once Bluetooth is ready
        central.scanForPeripherals(withServices: [Self.service])
    }

    func stopScan() {
        wantScan = false
        if central?.isScanning == true { central.stopScan() }
    }

    /// Pairs with `p`: the code comes from Glovebox (sync) or was typed in.
    func pair(_ p: CBPeripheral, code: String?) {
        stopScan()
        settings.canaryPeripheral = p.identifier.uuidString
        settings.canaryName = p.name ?? "CANary"
        self.code = code
        CriticalAlerts.requestPermission()
        connect(p)
    }

    /// Tries again with a code typed in (the device asked for one).
    func retry(code: String?) {
        self.code = code
        connectIfPaired(force: true)
    }

    func forget() {
        if let p = peripheral { central?.cancelPeripheralConnection(p) }
        peripheral = nil
        settings.canaryPeripheral = nil
        settings.canaryName = nil
        state = .off
    }

    /// Keeps a pending connection to the paired device; iOS makes it when the car is on.
    func connectIfPaired(force: Bool = false) {
        start()
        guard central.state == .poweredOn, let idString = settings.canaryPeripheral, let id = UUID(uuidString: idString) else { return }
        if !force, let p = peripheral, p.state == .connected || p.state == .connecting { return }
        if case .refused(_, true) = state, !force { return } // a wrong code isn't retried by itself
        guard let p = central.retrievePeripherals(withIdentifiers: [id]).first else { return }
        connect(p)
    }

    private func connect(_ p: CBPeripheral) {
        if let old = peripheral, old.identifier != p.identifier { central.cancelPeripheralConnection(old) }
        peripheral = p
        p.delegate = self
        state = .waiting
        central.connect(p)
    }

    // MARK: the API, as CANary's pages use it

    func api(method: String, path: String, query: String?, body: Data?) async -> LinkCodec.ApiReply {
        guard state.isReady else { return Self.error(503, "CANary isn't connected") }
        while apiBusy { try? await Task.sleep(nanoseconds: 30_000_000) }
        apiBusy = true
        defer { apiBusy = false }
        apiSeq += 1
        let mine = apiSeq
        let reply: LinkCodec.ApiReply = await withCheckedContinuation { c in
            apiWaiter = c
            Task {
                let sent = await send("A", LinkCodec.apiRequest(method: method, path: path, query: query, body: body))
                if !sent, apiSeq == mine { finishApi(Self.error(503, "CANary disconnected")) }
                try? await Task.sleep(nanoseconds: 20_000_000_000)
                if apiSeq == mine { finishApi(Self.error(504, "CANary didn't answer in time")) }
            }
        }
        return reply
    }

    private func finishApi(_ r: LinkCodec.ApiReply) {
        apiWaiter?.resume(returning: r)
        apiWaiter = nil
    }

    static func error(_ status: Int, _ message: String) -> LinkCodec.ApiReply {
        LinkCodec.ApiReply(status: status, contentType: "application/json",
                           body: (try? JSONSerialization.data(withJSONObject: ["ok": false, "error": message])) ?? Data())
    }

    // MARK: sending

    private func send(_ kind: Character, _ payload: Data) async -> Bool {
        while writing { try? await Task.sleep(nanoseconds: 10_000_000) }
        writing = true
        defer { writing = false }
        guard let p = peripheral, let rx else { return false }
        let size = max(20, p.maximumWriteValueLength(for: .withResponse))
        for piece in LinkCodec.pieces(kind: kind, payload: payload, pieceSize: size) {
            guard p.state == .connected else { return false }
            let ok: Bool = await withCheckedContinuation { c in
                writeWaiter = c
                p.writeValue(piece, for: rx, type: .withResponse)
            }
            if !ok { return false }
        }
        return true
    }

    // MARK: after connecting

    private func signIn() async {
        state = .pairing
        let key = settings.canaryKey()
        var reply = await ask(LinkCodec.signIn(key))
        let code = self.code ?? codeFromGarage()
        if reply?.ok != true, let code { reply = await ask(LinkCodec.pairWithCode(code, key: key)) }
        // No code at all: a CANary that has never had a phone takes the first one without it, for a while after it starts.
        if reply != nil, reply?.ok != true, code == nil { reply = await ask(LinkCodec.pairSetup(key)) }
        guard let reply else {
            state = .failed("CANary didn't answer the sign-in")
            return
        }
        if reply.ok {
            self.code = nil
            state = .ready(deviceId: reply.deviceId, name: reply.name)
        } else {
            let reason = reply.reason.prefix(1).uppercased() + reply.reason.dropFirst()
            state = .refused(reason: reason, needCode: code == nil || reply.reason.contains("code"))
            if let p = peripheral { central.cancelPeripheralConnection(p) }
        }
    }

    private func ask(_ payload: Data) async -> LinkCodec.PairReply? {
        pairSeq += 1
        let mine = pairSeq
        return await withCheckedContinuation { (c: CheckedContinuation<LinkCodec.PairReply?, Never>) in
            pairWaiter = c
            Task {
                let sent = await send("P", payload)
                if !sent, pairSeq == mine { finishPair(nil) }
                try? await Task.sleep(nanoseconds: 10_000_000_000)
                if pairSeq == mine { finishPair(nil) }
            }
        }
    }

    private func finishPair(_ r: LinkCodec.PairReply?) {
        pairWaiter?.resume(returning: r)
        pairWaiter = nil
    }

    private func codeFromGarage() -> String? {
        AppModel.shared.garage.vehicle(settings.vehicleId)?.canaryDevice?.linkCode
    }

    private func received(_ kind: Character, _ payload: Data) {
        switch kind {
        case "p":
            let r = LinkCodec.pairReply(payload)
            if pairWaiter != nil { finishPair(r) } else if !r.ok {
                state = .refused(reason: r.reason, needCode: true)
                if let p = peripheral { central.cancelPeripheralConnection(p) }
            }
        case "a": finishApi(LinkCodec.apiReply(payload))
        case "H": Task { await relay(LinkCodec.httpRequest(payload)) }
        case "N": CriticalAlerts.post(payload)
        default: break
        }
    }

    /// Makes one of CANary's uploads for it, only to this phone's Glovebox server. Anything else is
    /// answered as a failure, so CANary keeps the drive and tries again later.
    private func relay(_ r: LinkCodec.HttpRequest) async {
        let bg = UIApplication.shared.beginBackgroundTask(withName: "CANary upload")
        defer { UIApplication.shared.endBackgroundTask(bg) }
        var reply = LinkCodec.httpReply(status: 0, serverTime: 0, location: "", body: Data())
        if ["GET", "POST", "PUT"].contains(r.method), LinkCodec.sameServer(r.url, base: settings.server), let url = URL(string: r.url) {
            var req = URLRequest(url: url, timeoutInterval: 30)
            req.httpMethod = r.method
            req.setValue("application/json", forHTTPHeaderField: "Accept")
            req.setValue("CANary via the Glovebox app", forHTTPHeaderField: "User-Agent")
            if !r.apiKey.isEmpty { req.setValue(r.apiKey, forHTTPHeaderField: "x-api-key") }
            if r.method != "GET" {
                req.httpBody = r.body
                req.setValue(r.contentType.isEmpty ? "application/octet-stream" : r.contentType, forHTTPHeaderField: "Content-Type")
            }
            if let result = try? await NoRedirect.session.data(for: req), let h = result.1 as? HTTPURLResponse {
                let data = result.0
                var time: Int64 = 0
                if let date = h.value(forHTTPHeaderField: "Date") {
                    let f = DateFormatter()
                    f.locale = Locale(identifier: "en_US_POSIX")
                    f.dateFormat = "EEE, dd MMM yyyy HH:mm:ss zzz"
                    time = Int64(f.date(from: date)?.timeIntervalSince1970 ?? 0)
                }
                let body = data.count > LinkCodec.maxMessage - 512 ? data.prefix(LinkCodec.maxMessage - 512) : data
                reply = LinkCodec.httpReply(status: h.statusCode, serverTime: time, location: h.value(forHTTPHeaderField: "Location") ?? "", body: Data(body))
            }
        }
        _ = await send("h", reply)
    }

    private func linkDown() {
        rx = nil
        tx = nil
        assembler.reset()
        writeWaiter?.resume(returning: false)
        writeWaiter = nil
        finishPair(nil)
        finishApi(Self.error(503, "CANary disconnected"))
    }
}

// MARK: - CoreBluetooth (callbacks come on the main queue)

extension CanaryLink: CBCentralManagerDelegate, CBPeripheralDelegate {
    nonisolated func centralManagerDidUpdateState(_ c: CBCentralManager) {
        MainActor.assumeIsolated {
            bluetoothOn = c.state == .poweredOn
            if c.state == .poweredOn {
                connectIfPaired()
                if wantScan { c.scanForPeripherals(withServices: [Self.service]) }
            } else if settings.canaryPeripheral != nil { state = .failed("Bluetooth is off") }
        }
    }

    nonisolated func centralManager(_ c: CBCentralManager, willRestoreState dict: [String: Any]) {
        MainActor.assumeIsolated {
            if let p = (dict[CBCentralManagerRestoredStatePeripheralsKey] as? [CBPeripheral])?.first {
                peripheral = p
                p.delegate = self
                if p.state == .connected { p.discoverServices([Self.service]) }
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
            state = .connecting
            p.discoverServices([Self.service])
        }
    }

    nonisolated func centralManager(_ c: CBCentralManager, didFailToConnect p: CBPeripheral, error: Error?) {
        MainActor.assumeIsolated {
            linkDown()
            state = .failed(error?.localizedDescription ?? "Couldn't connect to CANary")
        }
    }

    nonisolated func centralManager(_ c: CBCentralManager, didDisconnectPeripheral p: CBPeripheral, error: Error?) {
        MainActor.assumeIsolated {
            linkDown()
            if case .refused = state { return }
            // Wait for it again: the next time the car is on.
            if settings.canaryPeripheral == p.identifier.uuidString {
                state = .waiting
                c.connect(p)
            } else {
                state = .off
            }
        }
    }

    nonisolated func peripheral(_ p: CBPeripheral, didDiscoverServices error: Error?) {
        MainActor.assumeIsolated {
            guard let s = p.services?.first(where: { $0.uuid == Self.service }) else {
                state = .failed("No CANary service on this device. Is its firmware 0.3.0 or later?")
                central.cancelPeripheralConnection(p)
                return
            }
            p.discoverCharacteristics([Self.rxUUID, Self.txUUID], for: s)
        }
    }

    nonisolated func peripheral(_ p: CBPeripheral, didDiscoverCharacteristicsFor s: CBService, error: Error?) {
        MainActor.assumeIsolated {
            rx = s.characteristics?.first { $0.uuid == Self.rxUUID }
            tx = s.characteristics?.first { $0.uuid == Self.txUUID }
            guard let tx, rx != nil else {
                state = .failed("CANary's Bluetooth service is incomplete")
                return
            }
            // CANary only allows this over an encrypted link; iOS bonds the first time (it may ask to pair).
            p.setNotifyValue(true, for: tx)
        }
    }

    nonisolated func peripheral(_ p: CBPeripheral, didUpdateNotificationStateFor ch: CBCharacteristic, error: Error?) {
        MainActor.assumeIsolated {
            guard ch.uuid == Self.txUUID else { return }
            if error != nil || !ch.isNotifying {
                state = .failed("CANary's notifications could not be turned on" + (error.map { ": \($0.localizedDescription)" } ?? ""))
                return
            }
            Task { await signIn() }
        }
    }

    nonisolated func peripheral(_ p: CBPeripheral, didWriteValueFor ch: CBCharacteristic, error: Error?) {
        MainActor.assumeIsolated {
            writeWaiter?.resume(returning: error == nil)
            writeWaiter = nil
        }
    }

    nonisolated func peripheral(_ p: CBPeripheral, didUpdateValueFor ch: CBCharacteristic, error: Error?) {
        MainActor.assumeIsolated {
            guard ch.uuid == Self.txUUID, let v = ch.value, let m = assembler.feed(v) else { return }
            received(m.0, m.1)
        }
    }
}
