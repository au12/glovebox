// Stands in for the small parts of other Apple frameworks the app's code without screens uses.
// Compiled into the app's own module: the frameworks' names are declared as empty modules by check-app.sh.
import Dispatch
import Foundation

// Combine
public protocol ObservableObject: AnyObject {}
@propertyWrapper public struct Published<Value> { public var wrappedValue: Value; public init(wrappedValue: Value) { self.wrappedValue = wrappedValue } }

// Security: a keychain that lasts as long as the process
let kSecClass = "class", kSecClassGenericPassword = "generic", kSecAttrService = "service", kSecAttrAccount = "account", kSecReturnData = "return", kSecValueData = "data"
let kSecAttrAccessible = "accessible", kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly = "after"
let errSecSuccess: Int32 = 0, errSecItemNotFound: Int32 = -25300
typealias CFDictionary = [String: Any]
private let keychainLock = NSLock()
private var keychain: [String: Data] = [:]
func SecItemCopyMatching(_ q: CFDictionary, _ out: inout AnyObject?) -> Int32 {
    keychainLock.lock(); defer { keychainLock.unlock() }
    guard let d = keychain[q[kSecAttrAccount] as? String ?? ""] else { return errSecItemNotFound }
    out = d as NSData
    return errSecSuccess
}
@discardableResult func SecItemDelete(_ q: CFDictionary) -> Int32 { keychainLock.lock(); defer { keychainLock.unlock() }; keychain[q[kSecAttrAccount] as? String ?? ""] = nil; return 0 }
@discardableResult func SecItemAdd(_ q: CFDictionary, _ out: UnsafeMutablePointer<AnyObject?>?) -> Int32 { keychainLock.lock(); defer { keychainLock.unlock() }; keychain[q[kSecAttrAccount] as? String ?? ""] = q[kSecValueData] as? Data; return 0 }

// BackgroundTasks
class BGTask { var expirationHandler: (() -> Void)?; func setTaskCompleted(success: Bool) {} }
class BGTaskRequest { let identifier: String; var earliestBeginDate: Date?; init(identifier: String) { self.identifier = identifier } }
final class BGAppRefreshTaskRequest: BGTaskRequest {}
final class BGProcessingTaskRequest: BGTaskRequest { var requiresNetworkConnectivity = false; var requiresExternalPower = false }
final class BGTaskScheduler {
    static let shared = BGTaskScheduler()
    private(set) var submitted: [String] = []
    @discardableResult func register(forTaskWithIdentifier: String, using: DispatchQueue?, launchHandler: @escaping (BGTask) -> Void) -> Bool { true }
    func submit(_ r: BGTaskRequest) throws { submitted.append(r.identifier) }
}

// AVFoundation: where the sound goes, by which the app knows CarPlay
final class AVAudioSession {
    struct Port: Equatable { static let carAudio = Port(n: 1); let n: Int }
    struct Output { let portType: Port }
    struct Route { let outputs: [Output] }
    nonisolated(unsafe) static let shared = AVAudioSession()
    static func sharedInstance() -> AVAudioSession { shared }
    static let routeChangeNotification = Notification.Name("route")
    var currentRoute = Route(outputs: [])
    /// Plugs CarPlay in, or out.
    static func carPlay(_ on: Bool) { shared.currentRoute = Route(outputs: on ? [Output(portType: .carAudio)] : []); NotificationCenter.default.post(name: routeChangeNotification, object: nil) }
}

// Network
struct NWPath { enum Status { case satisfied, unsatisfied, requiresConnection }; let status: Status }
final class NWPathMonitor: @unchecked Sendable {
    nonisolated(unsafe) static var all: [NWPathMonitor] = []
    var pathUpdateHandler: (@Sendable (NWPath) -> Void)?
    func start(queue: DispatchQueue) { Self.all.append(self) }
    /// Puts the phone online or offline.
    static func network(_ up: Bool) { DispatchQueue.main.async { all.forEach { $0.pathUpdateHandler?(NWPath(status: up ? .satisfied : .unsatisfied)) } } }
}

// MetricKit
class MXMetric { func jsonRepresentation() -> Data { Data() } }
final class MXAppExitMetric: MXMetric {}
final class MXMetricPayload { var applicationExitMetrics: MXAppExitMetric?; func jsonRepresentation() -> Data { Data() } }
final class MXCrashDiagnostic { var applicationVersion = ""; var exceptionType: NSNumber?; var signal: NSNumber?; var terminationReason: String? }
final class MXDiagnosticPayload { var crashDiagnostics: [MXCrashDiagnostic]?; func jsonRepresentation() -> Data { Data() } }
protocol MXMetricManagerSubscriber: NSObject { func didReceive(_ payloads: [MXMetricPayload]); func didReceive(_ payloads: [MXDiagnosticPayload]) }
final class MXMetricManager { nonisolated(unsafe) static let shared = MXMetricManager(); func add(_ s: MXMetricManagerSubscriber) {} }

// OSLog
final class OSLogEntryLog { let date = Date(); let subsystem = "", category = "", composedMessage = "" }
final class OSLogStore {
    enum Scope { case currentProcessIdentifier }
    struct Position {}
    init(scope: Scope) throws {}
    func position(date: Date) -> Position { Position() }
    func getEntries(at: Position) throws -> [OSLogEntryLog] { [] }
}

// UserNotifications
final class UNMutableNotificationContent { enum Level { case active, passive }; var title = "", body = "", sound: Sound?, interruptionLevel = Level.active; struct Sound { static let `default` = Sound() } }
struct UNNotificationRequest { let identifier: String; let content: UNMutableNotificationContent; let trigger: Int? }
struct UNAuthorizationOptions: OptionSet { let rawValue: Int; static let alert = Self(rawValue: 1), sound = Self(rawValue: 2), badge = Self(rawValue: 4) }
final class UNUserNotificationCenter {
    static func current() -> UNUserNotificationCenter { UNUserNotificationCenter() }
    func requestAuthorization(options: UNAuthorizationOptions, completionHandler: @escaping (Bool, Error?) -> Void) {}
    func add(_ r: UNNotificationRequest) { print("   notification: \(r.content.title)") }
}

// Foundation, where Linux lacks it
final class NSException { let name = Name(); struct Name { let rawValue = "" }; let reason: String? = nil; let callStackSymbols: [String] = [] }
func NSSetUncaughtExceptionHandler(_ h: @convention(thin) (NSException) -> Void) {}
extension NSData { enum CompressionAlgorithm { case zlib }; func compressed(using: CompressionAlgorithm) throws -> NSData { self } }
extension URLResourceKey { static let volumeAvailableCapacityForImportantUsageKey = URLResourceKey(rawValue: "important") }
extension URLResourceValues { var volumeAvailableCapacityForImportantUsage: Int64? { 20 << 30 } }
extension ProcessInfo { var isLowPowerModeEnabled: Bool { false } }
