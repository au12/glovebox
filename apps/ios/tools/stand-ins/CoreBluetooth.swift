// Stands in for Apple's CoreBluetooth where there is none (Linux): the same calls, with a socket to CANary's
// simulator (`canary-sim --link PORT`) in place of the radio, or to its simulated OBD dongle (`canary-elm --port PORT`). It behaves as the real one does where the app's code
// depends on it: callbacks on the queue it was given, a pending connection that waits for the device to show up, one
// acknowledged write at a time, a cancelled connection that says so only if there was one.
import Dispatch
import Foundation
#if canImport(Glibc)
import Glibc
#else
import Darwin
#endif

public struct CBUUID: Hashable {
    public let uuidString: String
    public init(string: String) { uuidString = string.uppercased() }
}

public enum CBManagerState: Int { case unknown, resetting, unsupported, unauthorized, poweredOff, poweredOn }
public enum CBManagerAuthorization: Int { case notDetermined, restricted, denied, allowedAlways }
public enum CBPeripheralState: Int { case disconnected, connecting, connected, disconnecting }
public enum CBCharacteristicWriteType: Int { case withResponse, withoutResponse }

public let CBCentralManagerOptionRestoreIdentifierKey = "restore", CBCentralManagerOptionShowPowerAlertKey = "alert"
public let CBCentralManagerScanOptionAllowDuplicatesKey = "duplicates", CBAdvertisementDataServiceUUIDsKey = "uuids", CBAdvertisementDataLocalNameKey = "name", CBAdvertisementDataManufacturerDataKey = "maker"
public struct CBCharacteristicProperties: OptionSet {
    public let rawValue: UInt
    public init(rawValue: UInt) { self.rawValue = rawValue }
    public static let read = Self(rawValue: 2), writeWithoutResponse = Self(rawValue: 4), write = Self(rawValue: 8), notify = Self(rawValue: 16), indicate = Self(rawValue: 32)
}
public let CBCentralManagerRestoredStatePeripheralsKey = "peripherals", CBConnectPeripheralOptionStartDelayKey = "delay"

public struct CBError: Error, LocalizedError {
    public enum Code: Int {
        case unknown = 0, invalidParameters, invalidHandle, notConnected, outOfSpace, operationCancelled, connectionTimeout, peripheralDisconnected, uuidNotAllowed, alreadyAdvertising,
             connectionFailed, connectionLimitReached, unkownDevice, operationNotSupported, peerRemovedPairingInformation, encryptionTimedOut, tooManyLEPairedDevices
    }
    public let code: Code
    public init(_ c: Code) { code = c }
    public var errorDescription: String? { "CoreBluetooth: \(code)" }
}

public struct CBATTError: Error, LocalizedError {
    public enum Code: Int {
        case success = 0, invalidHandle, readNotPermitted, writeNotPermitted, invalidPdu, insufficientAuthentication, requestNotSupported, invalidOffset, insufficientAuthorization, prepareQueueFull,
             attributeNotFound, attributeNotLong, insufficientEncryptionKeySize, invalidAttributeValueLength, unlikelyError, insufficientEncryption, unsupportedGroupType, insufficientResources
    }
    public let code: Code
    public init(_ c: Code) { code = c }
    public var errorDescription: String? { "ATT: \(code)" }
}

/// What is around, and how the radio behaves. Set by whoever runs the app here.
public enum StandInRadio {
    public struct Device { public let id: UUID; public let name: String; public let host: String; public let port: UInt16
        /// An OBD dongle: plain bytes, and these services with [characteristic: properties]. Empty for a CANary.
        public let services: [String: [(String, CBCharacteristicProperties)]]
        public init(id: UUID, name: String, host: String, port: UInt16, services: [String: [(String, CBCharacteristicProperties)]] = [:]) { self.id = id; self.name = name; self.host = host; self.port = port; self.services = services } }
    public static var devices: [Device] = []
    /// One write in so many is answered with "full" and not taken.
    public static var fullEvery = 0
    public static var pieceSize = 244
    fileprivate static var managers: [CBCentralManager] = []
    /// Switches Bluetooth on or off, as in Control Center.
    public static func power(_ on: Bool) { managers.forEach { m in m.later { m.power(on) } } }
}

public final class CBService: NSObject {
    public let uuid: CBUUID
    public fileprivate(set) var characteristics: [CBCharacteristic]?
    init(_ u: CBUUID) { uuid = u }
}

public final class CBCharacteristic: NSObject {
    public let uuid: CBUUID
    public fileprivate(set) var value: Data?
    public fileprivate(set) var isNotifying = false
    public let properties: CBCharacteristicProperties
    init(_ u: CBUUID, _ p: CBCharacteristicProperties = [.write, .notify]) { uuid = u; properties = p }
}

public protocol CBCentralManagerDelegate: AnyObject {
    func centralManagerDidUpdateState(_ central: CBCentralManager)
    func centralManager(_ central: CBCentralManager, willRestoreState dict: [String: Any])
    func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral, advertisementData: [String: Any], rssi RSSI: NSNumber)
    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral)
    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?)
    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?)
}

public protocol CBPeripheralDelegate: AnyObject {
    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?)
    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?)
    func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?)
    func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?)
    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?)
    func peripheral(_ peripheral: CBPeripheral, didReadRSSI RSSI: NSNumber, error: Error?)
    func peripheral(_ peripheral: CBPeripheral, didModifyServices invalidatedServices: [CBService])
}

public final class CBPeripheral: NSObject {
    public let identifier: UUID
    public let name: String?
    public fileprivate(set) var state = CBPeripheralState.disconnected
    public weak var delegate: CBPeripheralDelegate?
    public fileprivate(set) var services: [CBService]?
    fileprivate let device: StandInRadio.Device
    /// Where the callbacks go: its central manager's queue.
    fileprivate let queue: DispatchQueue
    private var raw: Bool { !device.services.isEmpty }
    fileprivate var fd: Int32 = -1
    fileprivate var tx: CBCharacteristic?
    private var writes = 0
    private var writing = false
    private let out = DispatchQueue(label: "stand-in.write")

    fileprivate init(_ d: StandInRadio.Device, _ q: DispatchQueue) { device = d; queue = q; identifier = d.id; name = d.name }

    public func discoverServices(_ uuids: [CBUUID]?) {
        soon { p in
            p.services = p.raw ? p.device.services.keys.sorted().map { CBService(CBUUID(string: $0)) } : (uuids ?? []).map { CBService($0) }
            p.delegate?.peripheral(p, didDiscoverServices: nil)
        }
    }

    public func discoverCharacteristics(_ uuids: [CBUUID]?, for s: CBService) {
        soon { p in
            s.characteristics = p.raw ? p.device.services[s.uuid.uuidString]!.map { CBCharacteristic(CBUUID(string: $0.0), $0.1) } : (uuids ?? []).map { CBCharacteristic($0) }
            p.delegate?.peripheral(p, didDiscoverCharacteristicsFor: s, error: nil)
        }
    }

    public func setNotifyValue(_ on: Bool, for ch: CBCharacteristic) {
        soon { p in
            ch.isNotifying = on
            p.tx = ch
            p.delegate?.peripheral(p, didUpdateNotificationStateFor: ch, error: nil)
        }
    }

    public func maximumWriteValueLength(for: CBCharacteristicWriteType) -> Int { StandInRadio.pieceSize }

    public func writeValue(_ data: Data, for ch: CBCharacteristic, type: CBCharacteristicWriteType) {
        precondition(state == .connected, "written while not connected")
        precondition(!writing || type == .withoutResponse, "a second write before the first was acknowledged")
        precondition(data.count <= StandInRadio.pieceSize, "a piece of \(data.count) B doesn't fit")
        writing = true
        writes += 1
        let raw = raw, full = !raw && StandInRadio.fullEvery > 0 && writes % StandInRadio.fullEvery == 0, fd = fd
        out.async {
            var ok = true
            if !full {
                let framed = (raw ? [] : [UInt8(data.count >> 8), UInt8(data.count & 0xFF)]) + [UInt8](data)
                var off = 0
                while off < framed.count {
                    let n = framed.withUnsafeBytes { send(fd, $0.baseAddress! + off, framed.count - off, Int32(MSG_NOSIGNAL)) }
                    if n <= 0 { ok = false; break }
                    off += n
                }
            }
            self.queue.async {
                self.writing = false
                if type == .withoutResponse { return }
                guard self.fd == fd, self.state == .connected, ok else { return } // the disconnection says it
                self.delegate?.peripheral(self, didWriteValueFor: ch, error: full ? CBATTError(.insufficientResources) : nil)
            }
        }
    }

    public func readRSSI() { soon { p in p.delegate?.peripheral(p, didReadRSSI: -61, error: nil) } }

    private func soon(_ f: @escaping (CBPeripheral) -> Void) {
        let now = fd
        queue.asyncAfter(deadline: .now() + 0.01) { if self.fd == now, self.state == .connected { f(self) } }
    }

    fileprivate func listen(_ fd: Int32, _ ended: @escaping () -> Void) {
        Thread {
            func exactly(_ n: Int) -> [UInt8]? {
                var b = [UInt8](repeating: 0, count: n), got = 0
                while got < n {
                    let r = b.withUnsafeMutableBytes { recv(fd, $0.baseAddress! + got, n - got, 0) }
                    if r <= 0 { return nil }
                    got += r
                }
                return b
            }
            func some() -> [UInt8]? { var b = [UInt8](repeating: 0, count: 20); let r = recv(fd, &b, 20, 0); return r > 0 ? Array(b.prefix(r)) : nil }
            while let p = self.raw ? some() : exactly(2).flatMap({ exactly(Int($0[0]) << 8 | Int($0[1])) }) {
                self.queue.async {
                    guard self.fd == fd, let tx = self.tx, tx.isNotifying else { return }
                    tx.value = Data(p)
                    self.delegate?.peripheral(self, didUpdateValueFor: tx, error: nil)
                }
            }
            self.queue.async { ended() }
        }.start()
    }
}

open class CBManager: NSObject {
    public static var authorization = CBManagerAuthorization.allowedAlways
    public fileprivate(set) var state = CBManagerState.unknown
}

public final class CBCentralManager: CBManager {
    public weak var delegate: CBCentralManagerDelegate?
    public private(set) var isScanning = false
    private var known: [UUID: CBPeripheral] = [:]
    private var asked: [UUID: Int] = [:]
    private var number = 0
    private let queue: DispatchQueue

    public init(delegate: CBCentralManagerDelegate?, queue: DispatchQueue?, options: [String: Any]? = nil) {
        self.queue = queue ?? .main
        super.init()
        self.delegate = delegate
        StandInRadio.managers.append(self)
        self.queue.asyncAfter(deadline: .now() + 0.05) { self.power(true) }
    }

    fileprivate func later(_ f: @escaping () -> Void) { if queue === DispatchQueue.main { f() } else { queue.async(execute: f) } }
    fileprivate func power(_ on: Bool) {
        state = on ? .poweredOn : .poweredOff
        if !on {
            isScanning = false
            asked = [:]
            for p in known.values { hangUp(p) } // nobody is told, as on a phone
            known = [:]
        }
        delegate?.centralManagerDidUpdateState(self)
    }

    private func peripheral(_ d: StandInRadio.Device) -> CBPeripheral {
        if let p = known[d.id] { return p }
        let p = CBPeripheral(d, queue)
        known[d.id] = p
        return p
    }

    public func scanForPeripherals(withServices: [CBUUID]?, options: [String: Any]? = nil) {
        precondition(state == .poweredOn, "scanning while Bluetooth is not on")
        isScanning = true
        for d in StandInRadio.devices {
            queue.asyncAfter(deadline: .now() + 0.2) {
                if self.isScanning { self.delegate?.centralManager(self, didDiscover: self.peripheral(d), advertisementData: [CBAdvertisementDataLocalNameKey: d.name], rssi: -60) }
            }
        }
    }

    public func stopScan() { isScanning = false }

    public func retrievePeripherals(withIdentifiers ids: [UUID]) -> [CBPeripheral] {
        ids.compactMap { id in StandInRadio.devices.first { $0.id == id }.map(peripheral) }
    }

    public func connect(_ p: CBPeripheral, options: [String: Any]? = nil) {
        precondition(state == .poweredOn, "connecting while Bluetooth is not on")
        precondition(known[p.identifier] === p, "a peripheral from before Bluetooth was switched off")
        if p.state == .connected || p.state == .connecting { return }
        p.state = .connecting
        number += 1
        let mine = number
        asked[p.identifier] = mine
        let delay = (options?[CBConnectPeripheralOptionStartDelayKey] as? Int) ?? 0
        look(p, mine, after: Double(delay) + 0.1)
    }

    /// A pending connection has no end: it is made the moment the device is there.
    private func look(_ p: CBPeripheral, _ mine: Int, after: Double) {
        DispatchQueue.global().asyncAfter(deadline: .now() + after) {
            let fd = Self.dial(p.device.host, p.device.port)
            self.queue.async {
                guard self.asked[p.identifier] == mine else { if let fd { close(fd) }; return }
                guard let fd else { return self.look(p, mine, after: 0.3) }
                self.asked[p.identifier] = nil
                p.fd = fd
                p.state = .connected
                p.services = nil
                p.listen(fd) {
                    guard p.fd == fd else { return }
                    self.hangUp(p)
                    self.delegate?.centralManager(self, didDisconnectPeripheral: p, error: CBError(.connectionTimeout))
                }
                self.delegate?.centralManager(self, didConnect: p)
            }
        }
    }

    public func cancelPeripheralConnection(_ p: CBPeripheral) {
        asked[p.identifier] = nil
        let was = p.state
        hangUp(p)
        if was == .connected {
            queue.async { self.delegate?.centralManager(self, didDisconnectPeripheral: p, error: nil) }
        }
    }

    private func hangUp(_ p: CBPeripheral) {
        if p.fd >= 0 {
            let fd = p.fd
            shutdown(fd, Int32(SHUT_RDWR))
            DispatchQueue.global().asyncAfter(deadline: .now() + 0.5) { close(fd) }
        }
        p.fd = -1
        p.tx = nil
        p.state = .disconnected
    }

    private static func dial(_ host: String, _ port: UInt16) -> Int32? {
        #if canImport(Glibc)
        let fd = socket(AF_INET, Int32(SOCK_STREAM.rawValue), 0)
        #else
        let fd = socket(AF_INET, SOCK_STREAM, 0)
        #endif
        var a = sockaddr_in()
        a.sin_family = sa_family_t(AF_INET)
        a.sin_port = port.bigEndian
        inet_pton(AF_INET, host, &a.sin_addr)
        let r = withUnsafePointer(to: &a) { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { Glibc.connect(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size)) } }
        if r != 0 { close(fd); return nil }
        return fd
    }
}
