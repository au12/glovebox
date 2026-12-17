import Foundation
import UserNotifications

/// "Critical findings alert once, with sound": CANary pushes a finding that turns critical during a
/// drive over Bluetooth ('N'); the phone alerts once per finding per drive, also in the background.
enum CriticalAlerts {
    private static var seen = Set<String>()

    static func requestPermission() {
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge]) { _, _ in }
    }

    static func post(_ payload: Data) {
        guard let list = (try? JSONSerialization.jsonObject(with: payload)) as? [[String: Any]] else { return }
        for f in list {
            let key = "\(f["trip"] as? String ?? "")/\(f["id"] as? String ?? "")"
            guard seen.insert(key).inserted else { continue }
            let c = UNMutableNotificationContent()
            let headline = f["headline"] as? String ?? ""
            c.title = headline.isEmpty ? (f["title"] as? String ?? "Critical problem") : headline
            c.body = f["text"] as? String ?? ""
            c.sound = .default
            c.interruptionLevel = .active
            UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: key, content: c, trigger: nil))
        }
    }
}
