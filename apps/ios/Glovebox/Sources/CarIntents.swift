import AppIntents
import Foundation

/// For an automation in Shortcuts: "When CarPlay connects" or "When my car's Bluetooth connects". An OBD dongle has
/// power day and night, so this is how the iPhone knows at once that somebody got in.
struct GotInIntent: AppIntent {
    static var title: LocalizedStringResource = "I got in the car"
    static var description = IntentDescription("Reads the car through its OBD dongle, records the drive and keeps the odometer in Glovebox. For an automation that runs when CarPlay or the car's Bluetooth connects.")
    static var openAppWhenRun = false

    @MainActor func perform() async throws -> some IntentResult {
        AppSettings.shared.automatedAt = Date().timeIntervalSince1970
        PhoneCanary.shared.gotIn("automation")
        // iOS gives this half a minute; once the dongle talks, that keeps the app running
        _ = await PhoneCanary.shared.settled(within: 22)
        return .result()
    }
}

struct GotOutIntent: AppIntent {
    static var title: LocalizedStringResource = "I left the car"
    static var description = IntentDescription("Lets go of the car's OBD dongle and brings the drive to Glovebox. For an automation that runs when CarPlay or the car's Bluetooth disconnects.")
    static var openAppWhenRun = false

    @MainActor func perform() async throws -> some IntentResult {
        AppSettings.shared.automatedAt = Date().timeIntervalSince1970
        PhoneCanary.shared.gotOut("automation")
        return .result()
    }
}
