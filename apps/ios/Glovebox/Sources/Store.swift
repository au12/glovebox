import Foundation
import Security

/// The phone's token lives in the Keychain; everything else in UserDefaults.
enum Keychain {
    private static let service = "com.au12.glovebox"

    static func get(_ key: String) -> String? { read(key).value }

    /// `missing`: there is no such item, as opposed to one that can't be read right now (before the first unlock).
    static func read(_ key: String) -> (value: String?, missing: Bool) {
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
                                kSecAttrAccount as String: key, kSecReturnData as String: true]
        var out: AnyObject?
        let status = SecItemCopyMatching(q as CFDictionary, &out)
        return ((out as? Data).flatMap { String(data: $0, encoding: .utf8) }, status == errSecItemNotFound)
    }

    static func set(_ key: String, _ value: String?) {
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: key]
        SecItemDelete(q as CFDictionary)
        guard let value, !value.isEmpty else { return }
        var add = q
        add[kSecValueData as String] = Data(value.utf8)
        // Readable after the first unlock, so the Bluetooth link can relay uploads with the phone locked.
        add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        SecItemAdd(add as CFDictionary, nil)
    }
}

/// A CANary (WiCAN Pro) this phone is paired with: iOS's identifier for it, its name, and its own id, known once
/// the two have connected.
struct PairedCanary: Codable, Equatable, Identifiable {
    let id: String
    var name: String
    var device = ""
}

/// The OBD dongle in this phone's car, by the identifier iOS gives it.
struct PairedDongle: Codable, Equatable {
    let id: String
    var name: String
}

/// Settings, published for the screens.
final class AppSettings: ObservableObject {
    static let shared = AppSettings()
    private let d = UserDefaults.standard

    @Published var server: String { didSet { d.set(server, forKey: "server") } }
    @Published var token: String { didSet { Keychain.set("token", token) } }
    @Published var accountName: String { didSet { d.set(accountName, forKey: "accountName") } }
    /// The car this phone is in: CANary's pairing code and quick add default to it.
    @Published var vehicleId: Int { didSet { d.set(vehicleId, forKey: "vehicleId") } }
    @Published var offlineDocs: Bool { didSet { d.set(offlineDocs, forKey: "offlineDocs") } }
    /// The CANarys this phone is paired with, one for each car that has one.
    @Published private(set) var canaries: [PairedCanary] { didSet { d.set(try? JSONEncoder().encode(canaries), forKey: "canaries") } }
    /// The one the screens show, by the identifier iOS gives the Bluetooth peripheral.
    @Published private(set) var canaryPeripheral: String? { didSet { d.set(canaryPeripheral, forKey: "canaryPeripheral") } }
    /// The OBD dongle in `vehicleId`'s car, for a car without a CANary.
    @Published var dongle: PairedDongle? { didSet { d.set(dongle.flatMap { try? JSONEncoder().encode($0) }, forKey: "dongle") } }
    /// CANary's checks and drive reports through the dongle. Off: it isn't used.
    @Published var phoneCanary: Bool { didSet { d.set(phoneCanary, forKey: "phoneCanary") } }
    /// Looks for the car whenever the dongle is near; otherwise only when an automation or CarPlay says so.
    @Published var dongleByItself: Bool { didSet { d.set(dongleByItself, forKey: "dongleByItself") } }
    /// When an automation in Shortcuts last ran.
    @Published var automatedAt: Double { didSet { d.set(automatedAt, forKey: "automatedAt") } }
    /// When the dongle last read the car.
    @Published var dongleReadAt: Double { didSet { d.set(dongleReadAt, forKey: "dongleReadAt") } }
    /// Debug mode is on until then (seconds since 1970); 0 when it is off.
    @Published var debugUntil: Double { didSet { d.set(debugUntil, forKey: "debugUntil") } }

    var canary: PairedCanary? { canaries.first { $0.id == canaryPeripheral } }
    var canaryName: String? { canary?.name }
    var signedIn: Bool { !server.isEmpty && !token.isEmpty }

    private init() {
        server = d.string(forKey: "server") ?? ""
        token = Keychain.get("token") ?? ""
        accountName = d.string(forKey: "accountName") ?? ""
        vehicleId = d.integer(forKey: "vehicleId")
        offlineDocs = d.object(forKey: "offlineDocs") as? Bool ?? true
        debugUntil = d.double(forKey: "debugUntil")
        dongle = d.data(forKey: "dongle").flatMap { try? JSONDecoder().decode(PairedDongle.self, from: $0) }
        phoneCanary = d.object(forKey: "phoneCanary") as? Bool ?? true
        dongleByItself = d.object(forKey: "dongleByItself") as? Bool ?? true
        automatedAt = d.double(forKey: "automatedAt")
        dongleReadAt = d.double(forKey: "dongleReadAt")
        let shown = d.string(forKey: "canaryPeripheral")
        var list = d.data(forKey: "canaries").flatMap { try? JSONDecoder().decode([PairedCanary].self, from: $0) } ?? []
        // Glovebox before 0.12 knew one
        if list.isEmpty, let shown { list = [PairedCanary(id: shown, name: d.string(forKey: "canaryName") ?? "CANary")] }
        canaries = list
        canaryPeripheral = list.contains { $0.id == shown } ? shown : list.first?.id
    }

    /// Paired, or connected: a new one becomes the one the screens show.
    func sawCanary(id: String, name: String, device: String) {
        if let i = canaries.firstIndex(where: { $0.id == id }) {
            var c = canaries[i]
            if !name.isEmpty { c.name = name }
            if !device.isEmpty { c.device = device }
            if c != canaries[i] { canaries[i] = c }
            // the phone goes with the car it is in: so do the screens
            if !device.isEmpty, canaryPeripheral != id { canaryPeripheral = id }
        } else {
            canaries.append(PairedCanary(id: id, name: name.isEmpty ? "CANary" : name, device: device))
            canaryPeripheral = id
        }
    }

    func dropCanary(_ id: String) {
        canaries.removeAll { $0.id == id }
        if canaryPeripheral == id { canaryPeripheral = canaries.first?.id }
    }

    func showCanary(_ id: String) { if canaries.contains(where: { $0.id == id }) { canaryPeripheral = id } }

    /// The token, if it couldn't be read when the app started (before the first unlock after a restart).
    func readAgain() { if token.isEmpty, let t = Keychain.get("token"), !t.isEmpty { token = t } }

    /// This phone's key for CANary devices, made once; the device keeps it after the first pairing.
    func canaryKey() -> String {
        let kept = Keychain.read("canaryKey")
        if let k = kept.value, k.count >= 16 { return k }
        let chars = Array("ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789")
        var rng = SystemRandomNumberGenerator()
        let key = String((0..<32).map { _ in chars[Int(rng.next(upperBound: UInt64(chars.count)))] })
        // one that only can't be read yet stays: CANary knows this phone by it
        if kept.missing || kept.value != nil { Keychain.set("canaryKey", key) }
        return key
    }
}

/// Files the app keeps: the garage, the guide, documents, the outbox.
enum Files {
    static var root: URL {
        let u = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("Glovebox", isDirectory: true)
        try? FileManager.default.createDirectory(at: u, withIntermediateDirectories: true)
        return u
    }
    static var garage: URL { root.appendingPathComponent("garage.json") }
    static var guide: URL { root.appendingPathComponent("guide.json") }
    static var outbox: URL { root.appendingPathComponent("outbox.json") }
    static var documents: URL {
        let u = root.appendingPathComponent("documents", isDirectory: true)
        try? FileManager.default.createDirectory(at: u, withIntermediateDirectories: true)
        return u
    }
    static func canary(_ vehicleId: Int) -> URL { root.appendingPathComponent("canary-\(vehicleId).json") }
    static var meta: URL { root.appendingPathComponent("meta.json") }
    private static func dir(_ name: String) -> URL {
        let u = root.appendingPathComponent(name, isDirectory: true)
        try? FileManager.default.createDirectory(at: u, withIntermediateDirectories: true)
        return u
    }
    static var photos: URL { dir("photos") }
    /// Drives on their way from CANary to the server. They are on CANary too until they have arrived, so they need no backup.
    static var courier: URL { unsaved(dir("courier")) }
    /// Debug mode's records and what is known about a crash.
    static var debug: URL { unsaved(dir("debug")) }
    static var activity: URL { root.appendingPathComponent("activity.log") }
    private static func unsaved(_ u: URL) -> URL {
        var x = u, v = URLResourceValues()
        v.isExcludedFromBackup = true
        try? x.setResourceValues(v)
        return x
    }
    /// Room left on the phone.
    static func freeBytes() -> Int {
        let v = try? root.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey])
        return Int(clamping: v?.volumeAvailableCapacityForImportantUsage ?? Int64.max)
    }
    /// CANary's engine on this phone: its drives until they are in Glovebox, what it has learned about the car.
    static var engine: URL { unsaved(dir("canary-engine")) }
    static var recordsDir: URL { dir("records") }
    /// Photos and files picked for a record, until the record has gone to the server.
    static var outboxFiles: URL { dir("outbox-files") }
    /// Copies under a document's own name, for sharing and saving.
    static var shared: URL { dir("shared") }
    static func records(_ vehicleId: Int, _ kind: String) -> URL { recordsDir.appendingPathComponent("\(vehicleId)-\(kind.filter(\.isLetter)).json") }
}
