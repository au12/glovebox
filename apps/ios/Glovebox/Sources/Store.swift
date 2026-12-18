import Foundation
import Security

/// The phone's token lives in the Keychain; everything else in UserDefaults.
enum Keychain {
    private static let service = "com.au12.glovebox"

    static func get(_ key: String) -> String? {
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
                                kSecAttrAccount as String: key, kSecReturnData as String: true]
        var out: AnyObject?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let d = out as? Data else { return nil }
        return String(data: d, encoding: .utf8)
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
    /// The car's CANary device, by the identifier iOS gives the Bluetooth peripheral.
    @Published var canaryPeripheral: String? { didSet { d.set(canaryPeripheral, forKey: "canaryPeripheral") } }
    @Published var canaryName: String? { didSet { d.set(canaryName, forKey: "canaryName") } }

    var signedIn: Bool { !server.isEmpty && !token.isEmpty }

    private init() {
        server = d.string(forKey: "server") ?? ""
        token = Keychain.get("token") ?? ""
        accountName = d.string(forKey: "accountName") ?? ""
        vehicleId = d.integer(forKey: "vehicleId")
        offlineDocs = d.object(forKey: "offlineDocs") as? Bool ?? true
        canaryPeripheral = d.string(forKey: "canaryPeripheral")
        canaryName = d.string(forKey: "canaryName")
    }

    /// This phone's key for CANary devices, made once; the device keeps it after the first pairing.
    func canaryKey() -> String {
        if let k = Keychain.get("canaryKey"), k.count >= 16 { return k }
        let chars = Array("ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789")
        var rng = SystemRandomNumberGenerator()
        let key = String((0..<32).map { _ in chars[Int(rng.next(upperBound: UInt64(chars.count)))] })
        Keychain.set("canaryKey", key)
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
    static var recordsDir: URL { dir("records") }
    /// Photos and files picked for a record, until the record has gone to the server.
    static var outboxFiles: URL { dir("outbox-files") }
    /// Copies under a document's own name, for sharing and saving.
    static var shared: URL { dir("shared") }
    static func records(_ vehicleId: Int, _ kind: String) -> URL { recordsDir.appendingPathComponent("\(vehicleId)-\(kind.filter(\.isLetter)).json") }
}
