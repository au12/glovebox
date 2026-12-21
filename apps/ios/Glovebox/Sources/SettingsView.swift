import CoreBluetooth
import SwiftUI
import UIKit

/// Settings: one short list of what matters, each row saying where it stands, and a page behind each row
/// for the details. The same layout as the Android app's Settings.
struct SettingsView: View {
    @EnvironmentObject private var settings: AppSettings
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var link: CanaryLink

    var body: some View {
        NavigationStack {
            List {
                if let e = model.lastError {
                    Section {
                        Label(e, systemImage: "exclamationmark.icloud").font(.gbFootnote).foregroundStyle(GB.redText)
                    }
                }
                let refused = model.outbox.filter { $0.error != nil }.count
                if refused > 0 {
                    Section {
                        NavigationLink { AccountSettingsView() } label: {
                            Label("Glovebox refused \(refused) record\(refused == 1 ? "" : "s") from this phone", systemImage: "exclamationmark.triangle")
                                .font(.gbFootnote).foregroundStyle(GB.redText)
                        }
                    }
                }

                Section {
                    NavigationLink { AccountSettingsView() } label: {
                        HStack(spacing: 14) {
                            BrandMark().frame(width: 46, height: 34)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(settings.accountName.isEmpty ? "Glovebox" : settings.accountName).font(.gbHeadline)
                                Text(host(settings.server)).font(.gbFootnote).foregroundStyle(GB.text2).lineLimit(1)
                                HStack(spacing: 6) {
                                    Circle().fill(model.lastError != nil ? GB.red : model.outbox.isEmpty ? GB.green : GB.amber).frame(width: 7, height: 7)
                                    Text(model.lastError != nil ? "Sync failed" : !model.outbox.isEmpty ? "\(model.outbox.count) waiting to send"
                                         : "Synced \(model.lastSync.map { $0.formatted(.relative(presentation: .named)) } ?? "never")")
                                        .font(.gbFootnote).foregroundStyle(GB.text2)
                                }
                            }
                        }
                        .padding(.vertical, 4)
                    }
                }

                Section {
                    Picker(selection: $settings.vehicleId) {
                        Text("None").tag(0)
                        ForEach(model.garage.vehicles) { Text($0.name).tag($0.id) }
                    } label: {
                        Label("This phone's car", systemImage: "car")
                    }
                    // The owner account sees CANary even while it is off on the server: setting it up switches it on.
                    if model.garage.canaryOnServer || settings.canaryPeripheral != nil || model.garage.account.owner {
                        NavigationLink { CanarySettingsView() } label: {
                            LabeledContent {
                                StatusLabel(canaryStatus.text, canaryStatus.color)
                            } label: {
                                Label("CANary", systemImage: "waveform.path.ecg")
                            }
                        }
                    }
                    if let car = model.garage.vehicle(settings.vehicleId), let dev = car.canaryDevice {
                        LabeledContent {
                            Text(!dev.recordsOdometer ? "Switched off on the web"
                                 : CanarySetup.odometerText(dev.odometer, at: dev.odometerAt, unit: car.odometerUnit) ?? "After CANary's next check-in")
                                .foregroundStyle(GB.text2)
                        } label: {
                            Label("Odometer, by CANary", systemImage: "gauge.with.dots.needle.33percent")
                        }
                    }
                } header: {
                    Text("This phone")
                } footer: {
                    Text("Choose the car you drive. Its CANary writes the odometer and drives to Glovebox by itself; trouble codes you clear from the phone are noted in the car's history.")
                }

                Section {
                    Toggle(isOn: $settings.offlineDocs) {
                        Label("Keep documents on the phone", systemImage: "arrow.down.circle")
                    }
                    Button {
                        if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                    } label: {
                        LabeledContent {
                            Image(systemName: "arrow.up.forward").foregroundStyle(GB.text3)
                        } label: {
                            Label("Notifications and Bluetooth", systemImage: "bell")
                        }
                    }
                    .tint(GB.text)
                } header: {
                    Text("App")
                } footer: {
                    Text("Documents not kept on the phone download the first time you open them.")
                }

                Section {
                    LabeledContent("Version", value: Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "")
                    if !model.garage.serverVersion.isEmpty { LabeledContent("Server", value: "Glovebox \(model.garage.serverVersion)") }
                } footer: {
                    Text("Glovebox is open source (au12/glovebox). The CANary pages are from au12/CANary, GPL-3.0.")
                }
            }
            .navigationTitle("Settings")
            .scrollContentBackground(.hidden)
            .background(GB.bg)
        }
    }

    private var canaryStatus: (text: String, color: Color) { CanaryStatus.of(link.state, paired: settings.canaryPeripheral != nil) }
}

func host(_ server: String) -> String {
    server.replacingOccurrences(of: "https://", with: "").replacingOccurrences(of: "http://", with: "")
}

/// "● Connected" and the like.
struct StatusLabel: View {
    let text: String
    let color: Color
    init(_ text: String, _ color: Color) { self.text = text; self.color = color }
    var body: some View {
        HStack(spacing: 6) {
            Circle().fill(color).frame(width: 7, height: 7)
            Text(text).foregroundStyle(GB.text2)
        }
    }
}

enum CanaryStatus {
    static func of(_ state: LinkState, paired: Bool) -> (text: String, color: Color) {
        guard paired else { return ("Set up", GB.text3) }
        switch state {
        case .ready: return ("Connected", GB.green)
        case .connecting: return ("Connecting", GB.amber)
        case .pairing: return ("Signing in", GB.amber)
        case .refused: return ("Needs its code", GB.red)
        case .waiting, .failed, .off: return ("Connects in the car", GB.text3)
        }
    }
}

// MARK: - Account

struct AccountSettingsView: View {
    @EnvironmentObject private var settings: AppSettings
    @EnvironmentObject private var model: AppModel
    @State private var confirmSignOut = false

    var body: some View {
        Form {
            Section {
                LabeledContent("Server", value: host(settings.server))
                LabeledContent("Signed in as", value: settings.accountName.isEmpty ? "a token" : settings.accountName)
                LabeledContent("Last synced", value: model.lastSync.map { $0.formatted(date: .abbreviated, time: .shortened) } ?? "Never")
                if !model.garage.serverVersion.isEmpty { LabeledContent("Server version", value: "Glovebox \(model.garage.serverVersion)") }
                if let e = model.lastError { Text(e).font(.gbFootnote).foregroundStyle(GB.redText) }
            }
            if !model.outbox.isEmpty {
                Section("Waiting to send") {
                    ForEach(model.outbox) { item in
                        VStack(alignment: .leading, spacing: 2) {
                            Text(item.summary)
                            if let e = item.error { Text("Refused: \(e)").font(.gbFootnote).foregroundStyle(GB.redText) }
                        }
                        .swipeActions {
                            if item.error != nil { Button("Discard", role: .destructive) { model.discard(item) } }
                        }
                    }
                }
            }
            Section {
                Button("Sync now") { Task { await model.sync(force: true) } }.disabled(model.syncing)
                Button("Sign out", role: .destructive) { confirmSignOut = true }
            } footer: {
                Text("To sign this phone out from elsewhere: on the web, Admin › Phones & keys (or Phones & keys in your account menu), then Remove.")
            }
        }
        .navigationTitle("Glovebox account")
        .navigationBarTitleDisplayMode(.inline)
        .scrollContentBackground(.hidden)
        .background(GB.bg)
        .confirmationDialog("Sign out of Glovebox?", isPresented: $confirmSignOut, titleVisibility: .visible) {
            Button("Sign out", role: .destructive) {
                Task {
                    await GloveboxClient().signOut()
                    model.signedOut()
                    PhotoCache.shared.clear()
                    settings.token = ""
                    settings.accountName = ""
                }
            }
        } message: {
            Text("The phone's copy of your garage and documents is deleted" +
                 (model.outbox.isEmpty ? "." : ", and \(model.outbox.count) unsent record\(model.outbox.count == 1 ? " is" : "s are") lost.") +
                 " CANary stays paired.")
        }
    }
}

// MARK: - CANary

/// Where CANary's uploads stand, as its own settings say.
enum UploadState: Equatable {
    case unknown, checking, ours, notOurs
}

/// The Glovebox step: giving CANary this server's details and hearing back from it.
enum GloveboxStep: Equatable {
    case idle, sending, enabling, heard
    case verifying(String)
    case off(canEnable: Bool, message: String)
    case notYet(String?)
    case failed(String)

    var working: Bool {
        switch self {
        case .sending, .enabling, .verifying: return true
        default: return false
        }
    }
}

@MainActor
enum CanaryFlow {
    /// Gives CANary this server's address and a key, then waits for its first check-in to reach Glovebox.
    static func connectAndVerify(_ set: @escaping (GloveboxStep) -> Void) async {
        set(.sending)
        switch await CanarySetup.connect() {
        case let .off(canEnable, message): set(.off(canEnable: canEnable, message: message))
        case let .failed(why): set(.failed(why))
        case let .sent(since):
            set(.verifying("Waiting for CANary to check in…"))
            switch await CanarySetup.verify(since: since, progress: { set(.verifying($0)) }) {
            case .heard: set(.heard)
            case let .notYet(why): set(.notYet(why))
            }
        }
    }

    /// For a CANary that already sends here: asks it to check in now and waits for Glovebox to hear it.
    static func checkAndVerify(_ set: @escaping (GloveboxStep) -> Void) async {
        set(.verifying("Checking that Glovebox hears from CANary…"))
        let server = await CanarySetup.serverView()
        if let server, !server.enabled {
            set(.off(canEnable: server.canEnable, message: "CANary is switched off on this server."))
            return
        }
        let since = server.map { $0.serverTime - 5 } ?? Int64(Date().timeIntervalSince1970) - 60
        _ = await CanaryLink.shared.api(method: "POST", path: "/api/sync", query: nil, body: Data("{}".utf8))
        switch await CanarySetup.verify(since: since, seconds: 45, progress: { set(.verifying($0)) }) {
        case .heard: set(.heard)
        case let .notYet(why): set(.notYet(why))
        }
    }

    /// Switches CANary on for the server, then sets the device up.
    static func enableThenConnect(_ set: @escaping (GloveboxStep) -> Void) async {
        set(.enabling)
        if let why = await CanarySetup.enableOnServer() { set(.failed(why)) } else { await connectAndVerify(set) }
    }
}

/// What the Glovebox step shows while it works, and what to do when it can't finish.
struct GloveboxStepView: View {
    let state: GloveboxStep
    let onEnable: () -> Void
    let onRetry: () -> Void
    var onFinishAnyway: (() -> Void)?

    var body: some View {
        switch state {
        case .idle, .sending: busy("Giving CANary this server's address and a key of its own…")
        case let .verifying(line): busy(line)
        case .enabling: busy("Switching CANary on for this Glovebox…")
        case .heard: Label("Glovebox heard from CANary just now", systemImage: "checkmark.circle.fill").foregroundStyle(GB.greenText)
        case let .off(canEnable, _):
            if canEnable {
                Text("CANary is switched off on your Glovebox server, so it can't take CANary's drives yet. You're signed in as the owner account: switch it on from here.")
                    .foregroundStyle(GB.orangeText)
                Button { onEnable() } label: { Label("Switch CANary on", systemImage: "power") }
            } else {
                Text("CANary is switched off on this Glovebox server. Ask whoever runs it to switch it on (on the web, Admin › CANary), then tap Try again.")
                    .foregroundStyle(GB.orangeText)
                Button("Try again") { onRetry() }
            }
        case let .notYet(why):
            Text("CANary has its settings, but Glovebox hasn't heard from it yet." + (why.map { " \($0)" } ?? " It may still be starting up."))
                .foregroundStyle(GB.orangeText)
            Button("Try again") { onRetry() }
            if let onFinishAnyway { Button("Finish anyway") { onFinishAnyway() } }
        case let .failed(why):
            Text(why).foregroundStyle(GB.redText)
            Button("Try again") { onRetry() }
        }
    }

    private func busy(_ text: String) -> some View {
        HStack(spacing: 10) { ProgressView(); Text(text).foregroundStyle(GB.text2) }
    }
}

/// The CANary page: the guided setup until a device is paired, then how it stands at both ends and fixing it in one tap.
struct CanarySettingsView: View {
    @EnvironmentObject private var settings: AppSettings
    @EnvironmentObject private var link: CanaryLink
    @State private var uploads: UploadState = .unknown
    @State private var device: CanarySetup.DeviceSync?
    @State private var server: CanarySetup.ServerView?
    @State private var serverLoaded = false
    @State private var fix: GloveboxStep = .idle
    @State private var code = ""
    @State private var confirmForget = false
    @State private var networks: [String]?
    @State private var addingWifi = false
    @State private var wifiName2 = ""
    @State private var wifiPass = ""
    @State private var wifiError: String?
    /// The guided setup stays on screen from the first step to the last, even once a device is picked.
    @State private var settingUp: Bool?

    var body: some View {
        Group {
            if settings.canaryPeripheral == nil || settingUp == true {
                CanarySetupView { settingUp = false }
            } else {
                status
            }
        }
        .onAppear { if settingUp == nil { settingUp = settings.canaryPeripheral == nil } }
        .navigationTitle("CANary")
        .navigationBarTitleDisplayMode(.inline)
        .scrollContentBackground(.hidden)
        .background(GB.bg)
    }

    private var problem: String? {
        if let e = device?.lastError, !e.isEmpty { return CanarySetup.friendly(e) }
        if let server, server.keyless, server.auth { return "CANary has no key, and Glovebox turns it away since sign-in is on. Tap Fix it." }
        return nil
    }

    private var needsFix: Bool {
        link.state.isReady && (uploads == .notOurs || problem != nil || (server.map { $0.enabled && !$0.hasDevice } ?? false))
    }

    private var status: some View {
        Form {
            Section {
                LabeledContent(link.state.readyName ?? settings.canaryName ?? "CANary") {
                    StatusLabel(CanaryStatus.of(link.state, paired: true).text, CanaryStatus.of(link.state, paired: true).color)
                }
                if let fw = server?.firmware, !fw.isEmpty { LabeledContent("Firmware", value: "CANary \(fw)") }
                if !link.state.isReady { Button("Connect now") { link.retry(code: nil) } }
            } footer: {
                switch link.state {
                case .ready: Text("Live readings, checks and codes are in the CANary tab. When CANary has no Wi-Fi, its drives go to Glovebox through this phone.")
                case .refused: Text("CANary turned this phone away. Pair it again with its code below.")
                default: Text("The phone connects by itself when the car is on, and lets go after you leave. Nothing runs at home.")
                }
            }
            if case .refused = link.state {
                Section {
                    TextField("Pairing code", text: $code).keyboardType(.numberPad)
                    Button("Pair") { link.retry(code: code) }.disabled(code.count != 6 || !code.allSatisfy(\.isNumber))
                } header: {
                    Text("CANary's code")
                } footer: {
                    Text("It's on the web under Admin › CANary once CANary has checked in, and Glovebox fills it in here by itself. Otherwise join the Wi-Fi network called \(wifiName) (password canary-setup); the code is on CANary's page under Settings › Phone app.")
                }
            }
            if serverLoaded, let server, !server.enabled, fix != .enabling {
                Section {
                    Text(server.canEnable
                         ? "Glovebox won't take CANary's drives or show its reports until it's switched on. You're the owner account, so you can do it from here."
                         : "Glovebox won't take CANary's drives until it's switched on. Ask whoever runs this Glovebox to switch it on (on the web, Admin › CANary).")
                        .foregroundStyle(GB.text2)
                    if server.canEnable {
                        Button {
                            Task {
                                fix = .enabling
                                if let why = await CanarySetup.enableOnServer() { fix = .failed(why) } else { fix = .idle; await refresh() }
                            }
                        } label: { Label("Switch CANary on", systemImage: "power") }
                    }
                } header: {
                    Text("CANary is off on your Glovebox")
                }
            }
            Section {
                LabeledContent("Sends to") { StatusLabel(uploadText.0, uploadText.1) }
                LabeledContent("Last heard from it") { StatusLabel(seenText.0, seenText.1) }
                if let server, server.enabled, server.hasDevice {
                    let unit = AppModel.shared.garage.vehicle(settings.vehicleId)?.odometerUnit
                    if !server.recordsOdometer {
                        LabeledContent("Odometer") { StatusLabel("Switched off for this car", GB.amber) }
                    } else if let odo = CanarySetup.odometerText(server.odometer, at: server.odometerAt, unit: unit) {
                        LabeledContent("Odometer") { StatusLabel(odo, GB.green) }
                    } else {
                        LabeledContent("Odometer") { StatusLabel("Comes with its next check-in", GB.text3) }
                    }
                }
                let pending = device?.pending ?? server?.pending ?? 0
                if pending > 0 { LabeledContent("Drives waiting to send") { StatusLabel("\(pending)", GB.amber) } }
                if let drives = server?.drives, drives > 0 { LabeledContent("Drives in Glovebox", value: "\(drives)") }
                if let problem, fix == .idle { Text(problem).font(.gbFootnote).foregroundStyle(GB.orangeText) }
                if fix != .idle {
                    GloveboxStepView(state: fix,
                                     onEnable: { Task { await CanaryFlow.enableThenConnect(setFix) } },
                                     onRetry: { Task { await CanaryFlow.connectAndVerify(setFix) } })
                }
                if link.state.isReady && !fix.working {
                    if needsFix {
                        Button { Task { await CanaryFlow.connectAndVerify(setFix) } } label: { Label("Fix it", systemImage: "wrench.and.screwdriver") }
                    } else {
                        Button { Task { await CanaryFlow.checkAndVerify(setFix) } } label: { Label("Check the connection", systemImage: "arrow.clockwise") }
                    }
                }
            } header: {
                Text("Glovebox")
            } footer: {
                Text("CANary writes the car's odometer to Glovebox each time it checks in, so this car needs no other odometer device. Fix it gives CANary this server's address and a new key, then waits until Glovebox hears from it.")
            }
            Section {
                if let networks {
                    if networks.isEmpty { LabeledContent("No network yet") { StatusLabel("Drives go through the phone", GB.amber) } }
                    ForEach(networks, id: \.self) { n in LabeledContent(n) { StatusLabel("Saved", GB.green) } }
                    Button("Add a network") { wifiError = nil; addingWifi = true }
                } else {
                    LabeledContent("Networks") { StatusLabel("Shown while connected", GB.text3) }
                }
            } header: {
                Text("CANary's Wi-Fi")
            } footer: {
                Text("At home CANary sends its drives straight to Glovebox over Wi-Fi. Anywhere else they go through this phone.")
            }
            Section {
                Button("Forget this CANary", role: .destructive) { confirmForget = true }
            }
        }
        .task(id: settings.vehicleId) { server = await CanarySetup.serverView(); serverLoaded = true }
        .task(id: link.state.isReady) { await refresh(); networks = await CanarySetup.wifiNetworks() }
        .alert("Add a Wi-Fi network", isPresented: $addingWifi) {
            TextField("Network name", text: $wifiName2).textInputAutocapitalization(.never).autocorrectionDisabled()
            SecureField("Password", text: $wifiPass)
            Button("Save") {
                Task {
                    let name = wifiName2.trimmingCharacters(in: .whitespaces)
                    guard !name.isEmpty, wifiPass.isEmpty || wifiPass.count >= 8 else {
                        wifiError = "A name, and a password of 8 characters or more (or none)."
                        addingWifi = true
                        return
                    }
                    wifiError = await CanarySetup.addWifi(ssid: String(name.prefix(32)), password: String(wifiPass.prefix(64)))
                    if wifiError == nil { wifiName2 = ""; wifiPass = ""; networks = await CanarySetup.wifiNetworks() } else { addingWifi = true }
                }
            }
            Button("Cancel", role: .cancel) { }
        } message: {
            Text(wifiError ?? "CANary joins it whenever it's in range, like your home network.")
        }
        .confirmationDialog("Forget this CANary?", isPresented: $confirmForget, titleVisibility: .visible) {
            Button("Forget", role: .destructive) { link.forget() }
        } message: {
            Text("The phone stops connecting to it. CANary keeps recording and keeps its Glovebox settings; set it up again any time.")
        }
    }

    private func setFix(_ step: GloveboxStep) {
        fix = step
        switch step {
        case .heard, .notYet, .failed: Task { await refresh() }
        default: break
        }
    }

    private func refresh() async {
        server = await CanarySetup.serverView()
        serverLoaded = true
        guard link.state.isReady else { uploads = .unknown; device = nil; return }
        if uploads == .unknown { uploads = .checking }
        if let u = await CanarySetup.uploads() { uploads = CanarySetup.isOurs(u) ? .ours : .notOurs } else { uploads = .unknown }
        device = await CanarySetup.deviceSync()
    }

    private var wifiName: String { (settings.canaryName ?? "").hasPrefix("CANary") ? settings.canaryName! : "CANary-…" }

    private var uploadText: (String, Color) {
        switch uploads {
        case .ours: return ("This Glovebox, for \(AppModel.shared.garage.vehicle(settings.vehicleId)?.name ?? "this car")", GB.green)
        case .notOurs: return ("Not this Glovebox yet", GB.amber)
        case .checking: return ("Checking…", GB.amber)
        case .unknown: return ("Shown while connected", GB.text3)
        }
    }

    private var seenText: (String, Color) {
        guard let server else { return (serverLoaded ? "Glovebox can't be reached" : "Checking…", GB.text3) }
        guard server.enabled else { return ("CANary is off on the server", GB.text3) }
        guard server.seenAt > 0 else { return ("Never", GB.amber) }
        let when = Date(timeIntervalSince1970: TimeInterval(server.seenAt))
        let old = Date().timeIntervalSince(when) > 14 * 86_400
        return (when.formatted(.relative(presentation: .named)), old ? GB.amber : GB.green)
    }
}

/// Setting CANary up, one step at a time and mostly by itself: find it, connect (no code needed the first time on
/// CANary 0.4+), the car (picked by CANary's VIN when Glovebox knows it, or the only car), then Glovebox: CANary gets
/// this server's address and a key, switched on first if the owner account needs to, and the step goes green only
/// once Glovebox has actually heard from it.
struct CanarySetupView: View {
    @EnvironmentObject private var settings: AppSettings
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var link: CanaryLink
    /// Called from the last step, to show the CANary page (its Wi-Fi and the rest).
    private let onFinished: () -> Void
    init(onFinished: @escaping () -> Void = {}) { self.onFinished = onFinished }
    @State private var looking = false
    @State private var gb: GloveboxStep = .idle
    @State private var code = ""
    @State private var carHint: String?
    @State private var suggested: (id: Int, name: String)?
    @State private var finishedAnyway = false

    private var haveCar: Bool { settings.vehicleId > 0 }
    private var found: Bool { settings.canaryPeripheral != nil }
    private var signedIn: Bool { link.state.isReady }
    private var carSettled: Bool { haveCar && suggested == nil }
    private var heard: Bool { gb == .heard }
    private var carName: String { model.garage.vehicle(settings.vehicleId)?.name ?? "this car" }

    var body: some View {
        Form {
            Section {
                Text("CANary is a small device that plugs into the car's OBD port (a WiCAN Pro running CANary firmware). It records the odometer and every drive, and watches for problems. Once it's set up, the phone connects to it by itself whenever you're in the car, shows its live readings, checks and codes, and carries its drives to Glovebox when there's no Wi-Fi.")
                    .font(.gbFootnote).foregroundStyle(GB.text2)
            }

            step(1, "Find CANary", done: found, current: !found, summary: settings.canaryName) {
                bullet("Plug CANary into the car's OBD port.")
                bullet("Switch the ignition on. The engine can be running.")
                bullet("Stay in or next to the car with this phone.")
                if !link.bluetoothOn && looking { Text("Bluetooth is off. Switch it on first.").foregroundStyle(GB.orangeText) }
                if looking {
                    if link.found.isEmpty {
                        HStack(spacing: 10) { ProgressView(); Text("Looking for CANary…").foregroundStyle(GB.text2) }
                    }
                    ForEach(link.found, id: \.identifier) { p in
                        Button {
                            link.pair(p, code: nil)
                            looking = false
                        } label: {
                            Label(p.name ?? "CANary", systemImage: "dot.radiowaves.left.and.right")
                        }
                    }
                } else {
                    Button("Look for CANary") { looking = true; link.scan() }
                }
                Text("Nothing shows up? Check that its light is on and that it runs CANary 0.3.0 or later.")
                    .font(.gbFootnote).foregroundStyle(GB.text2)
            }

            step(2, "Connect", done: signedIn, current: found && !signedIn, summary: link.state.readyName ?? settings.canaryName) {
                switch link.state {
                case let .refused(reason, _):
                    Text(reason + ".").foregroundStyle(GB.orangeText)
                    Text("CANary wants its 6-digit pairing code. If it has checked in with Glovebox before, the code is on the web under Admin › CANary. Or join the Wi-Fi network called \(wifiName) on this phone (password canary-setup); CANary's page opens and the code is under Settings › Phone app. Or, if no phone has ever been paired with it: switch the car off and on again and tap Try again within 15 minutes. CANary 0.4 and later need no code then.")
                        .font(.gbFootnote).foregroundStyle(GB.text2)
                    TextField("Pairing code", text: $code).keyboardType(.numberPad)
                    Button("Pair") { link.retry(code: code) }.disabled(code.count != 6 || !code.allSatisfy(\.isNumber))
                    Button("Try again") { link.retry(code: nil) }
                case let .failed(why):
                    Text(why).foregroundStyle(GB.orangeText)
                    Button("Try again") { link.retry(code: nil) }
                case .pairing:
                    HStack(spacing: 10) { ProgressView(); Text("Signing in…").foregroundStyle(GB.text2) }
                default:
                    HStack(spacing: 10) { ProgressView(); Text("Connecting over Bluetooth. iOS may ask to pair with \(settings.canaryName ?? "CANary"): allow it.").foregroundStyle(GB.text2) }
                }
            }

            step(3, "The car", done: signedIn && carSettled, current: signedIn && !carSettled,
                 summary: [haveCar ? carName : nil, carHint].compactMap { $0 }.joined(separator: " · ")) {
                if let suggested {
                    let name = model.garage.vehicle(suggested.id)?.name ?? suggested.name
                    Text("CANary is in the \(name), by its VIN. This phone's car is the \(carName).").foregroundStyle(GB.text2)
                    Button("Use the \(name)") {
                        settings.vehicleId = suggested.id
                        carHint = "Found by its VIN"
                        self.suggested = nil
                    }
                    Button("Keep the \(carName)") { self.suggested = nil }
                } else {
                    Text("Which car is CANary plugged into? It becomes this phone's car too.").foregroundStyle(GB.text2)
                    Picker("Car", selection: $settings.vehicleId) {
                        Text("Choose…").tag(0)
                        ForEach(model.garage.vehicles) { Text($0.name).tag($0.id) }
                    }
                }
            }

            step(4, "Send drives to Glovebox", done: heard || finishedAnyway, current: signedIn && carSettled && !heard && !finishedAnyway,
                 summary: heard ? "Glovebox heard from it just now" : finishedAnyway ? "Set up; Glovebox hasn't heard from it yet" : nil) {
                GloveboxStepView(state: gb,
                                 onEnable: { Task { await CanaryFlow.enableThenConnect { gb = $0 } } },
                                 onRetry: { Task { await CanaryFlow.connectAndVerify { gb = $0 } } },
                                 onFinishAnyway: { finishedAnyway = true })
            }

            if found && signedIn && carSettled && (heard || finishedAnyway) {
                Section {
                    Label("CANary is set up", systemImage: "checkmark.circle.fill").foregroundStyle(GB.greenText).font(.gbHeadline)
                    Text((heard ? "Glovebox heard from CANary just now. " : "CANary has this server's details and sends its drives as soon as it can. ") +
                         "From now on the phone connects in the car by itself and lets go after you leave, and CANary's drives and odometer reach Glovebox through it. There's nothing else to set up for the odometer. Its pages are in the CANary tab. Add your home Wi-Fi too, so drives go straight to Glovebox when you're home.")
                        .font(.gbFootnote).foregroundStyle(GB.text2)
                    Button("Add home Wi-Fi") { onFinished() }
                }
            }
        }
        .onDisappear { if looking { link.stopScan() } }
        .task(id: signedIn) {
            // The car: by CANary's VIN when Glovebox knows it, else the only car there is.
            guard signedIn else { return }
            let vin = await CanarySetup.deviceSync()?.vin ?? ""
            let match = await CanarySetup.vehicleFor(vin: vin)
            if let match, settings.vehicleId <= 0 {
                settings.vehicleId = match.id
                carHint = "Found by its VIN"
            } else if let match, match.id != settings.vehicleId {
                suggested = match
            } else if settings.vehicleId <= 0, model.garage.vehicles.count == 1 {
                settings.vehicleId = model.garage.vehicles[0].id
                carHint = "Your only car"
            }
        }
        .task(id: "\(signedIn)-\(settings.vehicleId)-\(carSettled)") {
            // Glovebox: once connected with the car settled, make sure CANary sends here and Glovebox hears it.
            guard signedIn, carSettled else { return }
            if let u = await CanarySetup.uploads(), CanarySetup.isOurs(u) {
                await CanaryFlow.checkAndVerify { gb = $0 }
            } else {
                await CanaryFlow.connectAndVerify { gb = $0 }
            }
        }
    }

    private var wifiName: String { (settings.canaryName ?? "").hasPrefix("CANary") ? settings.canaryName! : "CANary-…" }

    @ViewBuilder
    private func step<Content: View>(_ n: Int, _ title: String, done: Bool, current: Bool, summary: String?,
                                     @ViewBuilder content: () -> Content) -> some View {
        Section {
            HStack(spacing: 12) {
                Image(systemName: done ? "checkmark.circle.fill" : "\(n).circle\(current ? ".fill" : "")")
                    .font(.title2)
                    .foregroundStyle(done ? GB.green : current ? GB.ink : GB.text3)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(.gbHeadline).foregroundStyle(done || current ? GB.text : GB.text3)
                    if done, let summary, !summary.isEmpty { Text(summary).font(.gbFootnote).foregroundStyle(GB.text2) }
                }
            }
            if current { content() }
        }
    }

    private func bullet(_ text: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Text("•").foregroundStyle(GB.text2)
            Text(text).foregroundStyle(GB.text2)
        }
    }
}

extension LinkState {
    /// The device's own name once signed in.
    var readyName: String? { if case let .ready(_, name) = self, !name.isEmpty { return name } else { return nil } }
}
