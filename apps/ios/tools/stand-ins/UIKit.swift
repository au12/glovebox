// Stands in for the few parts of UIKit the app's code without screens uses.
@_exported import Foundation
#if canImport(FoundationNetworking)
@_exported import FoundationNetworking
#endif

public struct UIBackgroundTaskIdentifier: Equatable { let n: Int; public static let invalid = UIBackgroundTaskIdentifier(n: 0) }
public enum UIBackgroundRefreshStatus: Int { case restricted, denied, available }

@MainActor public final class UIApplication {
    public enum State: Int { case active, inactive, background }
    public static let shared = UIApplication()
    public var applicationState = State.active
    public var backgroundRefreshStatus = UIBackgroundRefreshStatus.available
    /// How many the app has open: every one begun has to be ended.
    public private(set) var open = 0
    private var n = 0
    public func beginBackgroundTask(withName: String?, expirationHandler: (@MainActor @Sendable () -> Void)? = nil) -> UIBackgroundTaskIdentifier { n += 1; open += 1; return UIBackgroundTaskIdentifier(n: n) }
    public func endBackgroundTask(_ id: UIBackgroundTaskIdentifier) { open -= 1 }
}

@MainActor public final class UIDevice {
    public static let current = UIDevice()
    public nonisolated var name: String { "iPhone" }
    public var systemName = "Linux", systemVersion = "0", isBatteryMonitoringEnabled = false, batteryLevel: Float = 0.8
}
