import SwiftUI

final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        AppModel.registerBackground()
        // Also when iOS relaunches the app for the CANary link (Bluetooth state restoration).
        Task { @MainActor in CanaryLink.shared.start() }
        return true
    }
}

@main
struct GloveboxApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    @StateObject private var settings = AppSettings.shared
    @StateObject private var model = AppModel.shared
    @StateObject private var link = CanaryLink.shared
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
            .tint(GB.text)
            .onOpenURL { url in
                // glovebox://link?server=…&token=… from "Link a phone"
                if let l = Links.parse(url.absoluteString) {
                    if settings.signedIn { pendingLink = l } else { SignInView.use(l) }
                }
            }
        }
        .onChange(of: phase) { _, p in
            if p == .active { Task { await model.sync() } }
            if p == .background { AppModel.scheduleBackground() }
        }
    }
}
