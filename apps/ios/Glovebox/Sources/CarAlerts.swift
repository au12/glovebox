import Foundation
import UserNotifications

/// What Glovebox said about where a CANary is that its person should hear about. Without a sound: it may be while driving.
enum CarAlerts {
    /// The notification's own name: a new one takes the last one's place.
    static let id = "cars"

    static func words(_ news: CarNews) -> (title: String, text: String) {
        switch news {
        case let .moved(_, from, to):
            return ("CANary moved to the \(to)", "It was in the \(from) before. It read the VIN by itself, so its drives and odometer go to the \(to) now.")
        case let .newCar(_, _, name):
            return ("CANary is in a car that isn't in your garage", (name.isEmpty ? "" : "It looks like a \(name). ") + "Its drives are kept. Tap to add the car.")
        }
    }

    @MainActor
    static func post(_ news: CarNews) {
        let (title, text) = words(news)
        EventLog.log("CANary: " + (title.hasPrefix("CANary ") ? String(title.dropFirst(7)) : title))
        Task { await AppModel.shared.sync() } // the garage shows it too
        let c = UNMutableNotificationContent()
        c.title = title
        c.body = text
        c.interruptionLevel = .passive
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: id, content: c, trigger: nil))
    }
}
