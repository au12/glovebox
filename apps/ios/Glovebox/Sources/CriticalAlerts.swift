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

    /// The phone engine's findings (GET /api/findings): the critical ones, shaped like CANary's 'N' message.
    static func fromFindings(_ findings: Data) -> Data {
        guard let o = Json.object(findings), Json.bool(o["trip_active"]) else { return Data("[]".utf8) }
        let all = (o["monitors"] as? [[String: Any]] ?? []).filter { Json.str($0["status"]) == "critical" }
        let out = all.map { m -> [String: Any] in ["trip": Json.str(o["trip"]), "id": Json.str(m["id"]), "title": Json.str(m["title"]), "headline": Json.str(m["headline"]), "text": Json.str(m["text"])] }
        return (try? JSONSerialization.data(withJSONObject: out)) ?? Data("[]".utf8)
    }
}
