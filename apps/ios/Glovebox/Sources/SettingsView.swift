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
                    if model.garage.canaryOnServer || settings.canaryPeripheral != nil {
                        NavigationLink { CanarySettingsView() } label: {
                            LabeledContent {
                                StatusLabel(canaryStatus.text, canaryStatus.color)
                            } label: {
                                Label("CANary", systemImage: "waveform.path.ecg")
                            }
                        }
                    }
                } header: {
                    Text("This phone")
                } footer: {
                    Text("The car you drive: CANary pairs with its device, and cleared codes are noted in its history.")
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
                Text("To sign this phone out from elsewhere, delete its key (\"Glovebox app · …\") under Settings > API keys on the web.")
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

/// Where CANary's uploads stand.
enum UploadState: Equatable {
    case unknown, checking, ours, notOurs, working
    case failed(String)
}

/// The CANary page: the guided setup until a device is paired, then how it stands and what can be done.
struct CanarySettingsView: View {
    @EnvironmentObject private var settings: AppSettings
    @EnvironmentObject private var link: CanaryLink
    @State private var uploads: UploadState = .unknown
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

    private var status: some View {
        Form {
            Section {
                LabeledContent(link.state.readyName ?? settings.canaryName ?? "CANary") {
                    StatusLabel(CanaryStatus.of(link.state, paired: true).text, CanaryStatus.of(link.state, paired: true).color)
                }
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
                    Text("Join the Wi-Fi network called \(wifiName) (password canary-setup); the code is on CANary's page under Device › Phone app. Glovebox fills it in by itself once CANary has checked in.")
                }
            }
            Section {
                LabeledContent("Sent to") { StatusLabel(uploadText.0, uploadText.1) }
                if canSend {
                    Button("Send drives to this Glovebox") { Task { await sendHere() } }
                }
            } header: {
                Text("Drives")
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
        .task(id: link.state.isReady) { await check(); networks = await CanarySetup.wifiNetworks() }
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
            Text("The phone stops connecting to it. CANary keeps recording; set it up again any time.")
        }
    }

    private var wifiName: String { (settings.canaryName ?? "").hasPrefix("CANary") ? settings.canaryName! : "CANary-…" }

    private var canSend: Bool {
        if case .failed = uploads { return true }
        return uploads == .notOurs
    }

    private var uploadText: (String, Color) {
        switch uploads {
        case .ours: return ("This Glovebox, for \(AppModel.shared.garage.vehicle(settings.vehicleId)?.name ?? "this car")", GB.green)
        case .notOurs: return ("Not this Glovebox yet", GB.amber)
        case .checking, .working: return ("Checking…", GB.amber)
        case .failed(let why): return (why, GB.red)
        case .unknown: return ("Shown while connected", GB.text3)
        }
    }

    private func check() async {
        guard link.state.isReady else { uploads = .unknown; return }
        uploads = .checking
        if let u = await CanarySetup.uploads() { uploads = CanarySetup.isOurs(u) ? .ours : .notOurs } else { uploads = .unknown }
    }

    private func sendHere() async {
        uploads = .working
        if let why = await CanarySetup.connect() { uploads = .failed(why) } else { uploads = .ours }
    }
}

/// Setting CANary up, one step at a time: which car, find it, connect (no code needed the first time on
/// CANary 0.4+, else the code from Glovebox or its own page), then tell it where to send drives.
struct CanarySetupView: View {
    @EnvironmentObject private var settings: AppSettings
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var link: CanaryLink
    /// Called from the last step, to show the CANary page (its Wi-Fi and the rest).
    private let onFinished: () -> Void
    init(onFinished: @escaping () -> Void = {}) { self.onFinished = onFinished }
    @State private var looking = false
    @State private var uploads: UploadState = .unknown
    @State private var code = ""

    private var haveCar: Bool { settings.vehicleId > 0 }
    private var found: Bool { settings.canaryPeripheral != nil }
    private var signedIn: Bool { link.state.isReady }
    private var sending: Bool { uploads == .ours }

    var body: some View {
        Form {
            Section {
                Text("CANary is a WiCAN Pro running CANary firmware. Once it's set up, the phone connects by itself whenever you're in the car: its live readings, checks and codes in the app, and its drives sent to Glovebox even without Wi-Fi.")
                    .font(.gbFootnote).foregroundStyle(GB.text2)
            }

            step(1, "Choose the car", done: haveCar, current: !haveCar,
                 summary: model.garage.vehicle(settings.vehicleId)?.name) {
                Picker("Car", selection: $settings.vehicleId) {
                    Text("Choose…").tag(0)
                    ForEach(model.garage.vehicles) { Text($0.name).tag($0.id) }
                }
            }

            step(2, "Find CANary", done: found, current: haveCar && !found, summary: settings.canaryName) {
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

            step(3, "Connect", done: signedIn, current: found && !signedIn, summary: link.state.readyName ?? settings.canaryName) {
                switch link.state {
                case let .refused(reason, _):
                    Text(reason + ".").foregroundStyle(GB.orangeText)
                    Text("CANary wants its 6-digit pairing code. Join the Wi-Fi network called \(wifiName) on this phone (password canary-setup); CANary's page opens and the code is under Device › Phone app. Or, if no phone has ever been paired with it: switch the car off and on again and tap Try again within 15 minutes. CANary 0.4 and later need no code then.")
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

            step(4, "Send drives to Glovebox", done: sending, current: signedIn && !sending,
                 summary: sending ? "To this Glovebox, for \(model.garage.vehicle(settings.vehicleId)?.name ?? "this car")" : nil) {
                if case let .failed(why) = uploads {
                    Text(why).foregroundStyle(GB.orangeText)
                    Button("Try again") { Task { await sendHere() } }
                } else {
                    HStack(spacing: 10) { ProgressView(); Text("Giving CANary this server's address and a key…").foregroundStyle(GB.text2) }
                }
            }

            if haveCar && found && signedIn && sending {
                Section {
                    Label("CANary is set up", systemImage: "checkmark.circle.fill").foregroundStyle(GB.greenText).font(.gbHeadline)
                    Text("From now on the phone connects in the car by itself, and CANary's drives reach Glovebox through it. Its pages are in the CANary tab. Give CANary your home Wi-Fi too, so drives go straight to Glovebox when you're home.")
                        .font(.gbFootnote).foregroundStyle(GB.text2)
                    Button("Add home Wi-Fi") { onFinished() }
                }
            }
        }
        .onDisappear { if looking { link.stopScan() } }
        .task(id: signedIn) {
            guard signedIn else { return }
            uploads = .checking
            if let u = await CanarySetup.uploads(), CanarySetup.isOurs(u) { uploads = .ours } else { await sendHere() }
        }
    }

    private var wifiName: String { (settings.canaryName ?? "").hasPrefix("CANary") ? settings.canaryName! : "CANary-…" }

    private func sendHere() async {
        uploads = .working
        if let why = await CanarySetup.connect() { uploads = .failed(why) } else { uploads = .ours }
    }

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
                    if done, let summary { Text(summary).font(.gbFootnote).foregroundStyle(GB.text2) }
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
