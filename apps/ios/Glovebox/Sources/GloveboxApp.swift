import SwiftUI

final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        AppModel.registerBackground()
        Carrier.registerBackground()
        // Also when iOS relaunches the app for the CANary link (Bluetooth state restoration), which has to be ready
        // before this returns. Without a CANary, Bluetooth isn't touched: it would ask for the permission.
        MainActor.assumeIsolated {
            DebugMode.start()
            if !AppSettings.shared.canaries.isEmpty { CanaryLink.shared.start() }
            Carrier.shared.arrived()
            if AppSettings.shared.dongle != nil { PhoneCanary.shared.refresh() }
        }
        return true
    }
}

@main
struct GloveboxApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    @StateObject private var settings = AppSettings.shared
    @StateObject private var model = AppModel.shared
    @StateObject private var link = CanaryLink.shared
    @StateObject private var carrier = Carrier.shared
    @Environment(\.scenePhase) private var phase
    @State private var pendingLink: Links.Link?

    var body: some Scene {
        WindowGroup {
            Group {
                if settings.signedIn {
                    MainView()
                } else {
                    SignInView(prefilled: pendingLink)
                }
            }
            .environmentObject(settings)
            .environmentObject(model)
            .environmentObject(link)
            .environmentObject(carrier)
            .tint(GB.text)
            .onOpenURL { url in
                // glovebox://link?server=…&token=… from "Link a phone"
                if let l = Links.parse(url.absoluteString) {
                    if settings.signedIn { pendingLink = l } else { SignInView.use(l) }
                }
            }
        }
        .onChange(of: phase) { _, p in
            Trace.log("app", p == .active ? "on screen" : p == .background ? "in the background" : "not active")
            Crashes.onScreen(p == .active)
            if p == .active {
                settings.readAgain()
                DebugMode.endIfOver()
                link.connectAll()
                carrier.retry()
                if settings.dongle != nil { PhoneCanary.shared.refresh() }
                Task { await model.sync() }
            }
            if p == .background { AppModel.scheduleBackground() }
        }
    }
}
