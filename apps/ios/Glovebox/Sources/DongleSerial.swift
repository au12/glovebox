import CoreBluetooth
import Foundation

/// Bluetooth for OBD dongles, apart from CANary's own link: a dongle is a plain serial line over Bluetooth LE.
///
/// iOS keeps a pending connection to the dongle, also with the app closed, and can be told to wait before making it.
/// Everything here runs on its own queue, never on the main one, because the engine waits for answers on its thread.
/// iPhones can't use dongles with classic Bluetooth (only ones Apple has certified, through their maker's own app).
final class DongleRadio: NSObject, @unchecked Sendable {
    let queue: DispatchQueue
    /// All called on `queue`.
    var onPower: (CBManagerState) -> Void = { _ in }
    var onLink: (DongleSerial) -> Void = { _ in }
    /// Why a connection ended, or couldn't be used.
    var onEnd: (String) -> Void = { _ in }
    var onFound: (CBPeripheral, [String: Any], Int) -> Void = { _, _, _ in }

    private var central: CBCentralManager!
    private var link: DongleSerial?
    private var wanted: (id: UUID, name: String, delay: Int)?
    private var scanning = false
    private var restored: [CBPeripheral] = []
    private var number = 0
    /// What the last one that couldn't be used looked like, for a dongle report. Read on `queue`.
    private(set) var seen: [String: Any]?

    /// `restore`: the name iOS brings the app back under when the dongle shows up. Creating one makes iOS ask for the
    /// Bluetooth permission the first time.
    init(restore: String?) {
        queue = DispatchQueue(label: "com.au12.glovebox.dongle\(restore == nil ? ".test" : "")")
        super.init()
        var options: [String: Any] = [CBCentralManagerOptionShowPowerAlertKey: false]
        if let restore { options[CBCentralManagerOptionRestoreIdentifierKey] = restore }
        central = CBCentralManager(delegate: self, queue: queue, options: options)
    }

    /// Connects whenever the dongle is there, after `delay` seconds.
    func connect(_ id: UUID, name: String, delay: Int = 0) { queue.async { self.wanted = (id, name, delay); self.go() } }

    /// Ends the connection, or stops asking for one.
    func disconnect() {
        queue.async {
            self.wanted = nil
            self.number += 1
            if let l = self.link {
                self.link = nil
                l.over("ended by the phone")
                self.central.cancelPeripheralConnection(l.peripheral)
            }
        }
    }

    func scan(_ on: Bool) {
        queue.async {
            self.scanning = on
            if on { self.look() } else if self.central.isScanning { self.central.stopScan() }
        }
    }

    private func look() {
        guard scanning, central.state == .poweredOn else { return }
        central.scanForPeripherals(withServices: nil, options: [CBCentralManagerScanOptionAllowDuplicatesKey: false])
    }

    private func go() {
        guard central.state == .poweredOn, let w = wanted else { return }
        for p in restored {
            // kept by iOS from before the app was ended: what was said on it is lost, so it starts over
            central.cancelPeripheralConnection(p)
        }
        restored = []
        if let l = link {
            if l.peripheral.identifier == w.id && l.peripheral.state == .connected { return }
            central.cancelPeripheralConnection(l.peripheral)
            link = nil
        }
        guard let p = central.retrievePeripherals(withIdentifiers: [w.id]).first else { return onEnd("this phone doesn't know the dongle any more") }
        let l = DongleSerial(p, name: w.name, queue: queue)
        l.ready = { [weak self, weak l] in if let self, let l, self.link === l { self.onLink(l) } }
        l.useless = { [weak self, weak l] why in
            guard let self, let l, self.link === l else { return }
            self.link = nil
            self.seen = l.describe()
            self.central.cancelPeripheralConnection(l.peripheral)
            self.onEnd(why)
        }
        link = l
        central.connect(p, options: w.delay > 0 ? [CBConnectPeripheralOptionStartDelayKey: w.delay] : nil)
    }

    private func gone(_ p: CBPeripheral, _ why: String) {
        guard let l = link, l.peripheral === p else { return }
        link = nil
        l.over(why)
        onEnd(why)
    }
}

extension DongleRadio: CBCentralManagerDelegate {
    func centralManagerDidUpdateState(_ c: CBCentralManager) {
        if c.state == .poweredOn { go(); look() } else if c.state != .unknown && c.state != .resetting, let l = link {
            link = nil
            l.over("Bluetooth is off")
            onEnd("Bluetooth is off")
        }
        onPower(c.state)
    }

    func centralManager(_ c: CBCentralManager, willRestoreState dict: [String: Any]) {
        restored = dict[CBCentralManagerRestoredStatePeripheralsKey] as? [CBPeripheral] ?? []
        Trace.log("dongle", "iOS brought the app back for the dongle")
    }

    func centralManager(_ c: CBCentralManager, didDiscover p: CBPeripheral, advertisementData: [String: Any], rssi: NSNumber) { onFound(p, advertisementData, rssi.intValue) }

    func centralManager(_ c: CBCentralManager, didConnect p: CBPeripheral) {
        guard let l = link, l.peripheral === p else { return c.cancelPeripheralConnection(p) }
        number += 1
        let mine = number
        l.begin()
        queue.asyncAfter(deadline: .now() + 20) { [weak self, weak l] in
            guard let self, let l, self.number == mine, self.link === l, !l.isReady else { return }
            l.useless("nothing came after connecting")
        }
    }

    func centralManager(_ c: CBCentralManager, didFailToConnect p: CBPeripheral, error: Error?) { gone(p, error?.localizedDescription ?? "the connection could not be made") }
    func centralManager(_ c: CBCentralManager, didDisconnectPeripheral p: CBPeripheral, error: Error?) { gone(p, error?.localizedDescription ?? "ended by the phone") }
}

/// One connection to a dongle as a serial line.
final class DongleSerial: NSObject, BytePipe, @unchecked Sendable {
    let peripheral: CBPeripheral
    let name: String
    fileprivate var ready: () -> Void = {}
    fileprivate var useless: (String) -> Void = { _ in }
    fileprivate private(set) var isReady = false

    private let queue: DispatchQueue
    private var left = 0
    private var services: [[String: Any]] = []
    private var channels: [KnownDongles.Channel] = []
    private var used: KnownDongles.Channel?
    private var rx: CBCharacteristic?
    private var withResponse = true

    private let wait = NSCondition()
    private var incoming: [UInt8] = []
    private var alive = true
    private var acknowledged: Bool?

    /// Which of several possible characteristics a dongle turned out to answer on, while the app runs.
    nonisolated(unsafe) private static var tried: [UUID: Int] = [:]
    private static let triedLock = NSLock()

    fileprivate init(_ p: CBPeripheral, name: String, queue: DispatchQueue) {
        peripheral = p
        self.name = name.isEmpty ? p.name ?? "" : name
        self.queue = queue
        super.init()
        p.delegate = self
    }

    fileprivate func begin() { peripheral.discoverServices(nil) }

    fileprivate func over(_ why: String) {
        wait.lock()
        alive = false
        wait.broadcast()
        wait.unlock()
    }

    var connected: Bool { wait.lock(); defer { wait.unlock() }; return alive }

    // MARK: BytePipe, on the engine's thread

    func send(_ data: [UInt8]) -> Bool {
        let size = min(20, max(1, peripheral.maximumWriteValueLength(for: withResponse ? .withResponse : .withoutResponse)))
        var at = 0
        while at < data.count {
            let piece = Data(data[at..<min(at + size, data.count)])
            at += piece.count
            wait.lock()
            guard alive else { wait.unlock(); return false }
            acknowledged = nil
            wait.unlock()
            queue.async {
                guard let rx = self.rx, self.peripheral.state == .connected else { return self.wrote(false) }
                self.peripheral.writeValue(piece, for: rx, type: self.withResponse ? .withResponse : .withoutResponse)
                if !self.withResponse { self.wrote(true) } // a few bytes at a time, each answered by the dongle: it never fills up
            }
            let until = Date().addingTimeInterval(2)
            wait.lock()
            while alive && acknowledged == nil && wait.wait(until: until) {}
            let ok = alive && acknowledged == true
            wait.unlock()
            if !ok { return false }
        }
        return true
    }

    func receive(max: Int, wait ms: Int) -> [UInt8]? {
        let until = Date().addingTimeInterval(Double(ms) / 1000)
        wait.lock()
        defer { wait.unlock() }
        while incoming.isEmpty && alive && ms > 0 && wait.wait(until: until) {}
        if incoming.isEmpty { return alive ? [] : nil }
        let out = Array(incoming.prefix(max))
        incoming.removeFirst(out.count)
        return out
    }

    private func wrote(_ ok: Bool) {
        wait.lock()
        acknowledged = ok
        wait.broadcast()
        wait.unlock()
    }

    // MARK: what it is

    /// Nothing answered on this characteristic: the next connection uses the next one. False when there is no other.
    func wrongChannel() -> Bool {
        if channels.count < 2 { return false }
        Self.triedLock.lock()
        defer { Self.triedLock.unlock() }
        let next = (Self.tried[peripheral.identifier] ?? 0) + 1
        Self.tried[peripheral.identifier] = next
        EventLog.log("Dongle: nothing behind that characteristic; trying the next (\(next % channels.count + 1) of \(channels.count))")
        return next < channels.count
    }

    /// The connection, for a dongle report. No addresses: iOS doesn't give them, and nobody needs them.
    func describe() -> [String: Any] {
        ["kind": "ble", "name": name, "services": services,
         "used": used.map { ["service": $0.service, "notify": $0.notify, "write": $0.write, "response": withResponse] as [String: Any] } as Any? ?? NSNull()]
    }

    /// iOS shortens the standard ones ("FFF0"); the engine's rules and reports use the whole form.
    static func whole(_ u: CBUUID) -> String {
        let s = u.uuidString.lowercased()
        return s.count == 4 ? "0000\(s)-0000-1000-8000-00805f9b34fb" : s.count == 8 ? "\(s)-0000-1000-8000-00805f9b34fb" : s
    }

    private func words(_ p: CBCharacteristicProperties) -> [String] {
        [(.read, "read"), (.write, "write"), (.writeWithoutResponse, "writeNoResponse"), (.notify, "notify"), (.indicate, "indicate")].compactMap { (x: CBCharacteristicProperties, w: String) in p.contains(x) ? w : nil }
    }

    private func pick() {
        services = (peripheral.services ?? []).map { s in
            ["uuid": Self.whole(s.uuid), "chars": (s.characteristics ?? []).map { ["uuid": Self.whole($0.uuid), "props": words($0.properties)] as [String: Any] }] as [String: Any]
        }
        channels = KnownDongles.pick(name, services: String(decoding: (try? JSONSerialization.data(withJSONObject: services)) ?? Data("[]".utf8), as: UTF8.self))
        Self.triedLock.lock()
        let n = Self.tried[peripheral.identifier] ?? 0
        Self.triedLock.unlock()
        func find(_ c: KnownDongles.Channel) -> (CBCharacteristic, CBCharacteristic)? {
            guard let s = peripheral.services?.first(where: { Self.whole($0.uuid) == c.service }), let tx = s.characteristics?.first(where: { Self.whole($0.uuid) == c.notify }),
                  let rx = s.characteristics?.first(where: { Self.whole($0.uuid) == c.write }) else { return nil }
            return (tx, rx)
        }
        guard !channels.isEmpty, let (tx, rx) = find(channels[n % channels.count]) else {
            EventLog.log("Dongle: nothing in it to talk through (\((peripheral.services ?? []).map(\.uuid.uuidString).joined(separator: ", ")))")
            return useless("it has no serial line this app knows")
        }
        used = channels[n % channels.count]
        self.rx = rx
        withResponse = rx.properties.contains(.write)
        EventLog.log("Dongle: talking through \(tx.uuid.uuidString) and \(rx.uuid.uuidString)")
        peripheral.setNotifyValue(true, for: tx)
    }
}

extension DongleSerial: CBPeripheralDelegate {
    func peripheral(_ p: CBPeripheral, didDiscoverServices error: Error?) {
        guard let all = p.services, !all.isEmpty else { return useless("no services: \(error?.localizedDescription ?? "none")") }
        left = all.count
        all.forEach { p.discoverCharacteristics(nil, for: $0) }
    }

    func peripheral(_ p: CBPeripheral, didDiscoverCharacteristicsFor s: CBService, error: Error?) {
        left -= 1
        if left == 0 { pick() }
    }

    func peripheral(_ p: CBPeripheral, didUpdateNotificationStateFor ch: CBCharacteristic, error: Error?) {
        if isReady { return }
        guard error == nil, ch.isNotifying else { return useless("notifications: \(error?.localizedDescription ?? "not on")") }
        isReady = true
        ready()
    }

    func peripheral(_ p: CBPeripheral, didWriteValueFor ch: CBCharacteristic, error: Error?) { wrote(error == nil) }

    func peripheral(_ p: CBPeripheral, didUpdateValueFor ch: CBCharacteristic, error: Error?) {
        guard let v = ch.value, !v.isEmpty else { return }
        wait.lock()
        if incoming.count < 64 * 1024 { incoming.append(contentsOf: v) }
        wait.broadcast()
        wait.unlock()
    }

    func peripheral(_ p: CBPeripheral, didReadRSSI rssi: NSNumber, error: Error?) {}
    func peripheral(_ p: CBPeripheral, didModifyServices gone: [CBService]) {}
}
