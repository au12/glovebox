import CoreBluetooth
import SwiftUI

struct SettingsView: View {
    @EnvironmentObject private var settings: AppSettings
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var link: CanaryLink
    @State private var confirmSignOut = false
    @State private var pairing = false
    @State private var code = ""

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    HStack(spacing: 12) {
                        BrandMark().frame(width: 52, height: 38)
                        VStack(alignment: .leading, spacing: 1) {
                            Text("Glovebox").font(.display(22))
                            Text(settings.accountName.isEmpty ? "Signed in" : settings.accountName).font(.gbFootnote).foregroundStyle(GB.text2)
                        }
                    }
                    .padding(.vertical, 4)
                }
                Section {
                    LabeledContent("Server", value: settings.server.replacingOccurrences(of: "https://", with: ""))
                    if !settings.accountName.isEmpty { LabeledContent("Signed in as", value: settings.accountName) }
                    LabeledContent("Last synced", value: model.lastSync.map { $0.formatted(date: .abbreviated, time: .shortened) } ?? "Never")
                    if let e = model.lastError { Text(e).font(.footnote).foregroundStyle(.red) }
                    Button("Sync now") { Task { await model.sync(force: true) } }.disabled(model.syncing)
                    Button("Sign out", role: .destructive) { confirmSignOut = true }
                } header: { Text("Glovebox") }

                Section {
                    Picker("This phone's car", selection: $settings.vehicleId) {
                        Text("None").tag(0)
                        ForEach(model.garage.vehicles) { Text($0.name).tag($0.id) }
                    }
                    Toggle("Keep every document offline", isOn: $settings.offlineDocs)
                } footer: {
                    Text("The car you drive: CANary pairs with its device, and cleared codes are noted in its history.")
                }

                canarySection

                Section {
                    LabeledContent("Version", value: Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "")
                } footer: {
                    Text("Glovebox is open source (au12/glovebox). The CANary pages are from au12/CANary, GPL-3.0.")
                }
            }
            .navigationTitle("Settings")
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
                     (model.outbox.isEmpty ? "." : ", and \(model.outbox.count) unsent record\(model.outbox.count == 1 ? " is" : "s are") lost."))
            }
            .sheet(isPresented: $pairing) { PairSheet(code: code) }
        }
    }

    @ViewBuilder private var canarySection: some View {
        let device = model.garage.vehicle(settings.vehicleId)?.canaryDevice
        // Shown whenever the server has CANary on, not only once Glovebox knows the device: a device that
        // has never checked in over Wi-Fi pairs with the code from its Device page.
        if settings.canaryPeripheral != nil || device != nil || model.garage.canaryOnServer {
            Section {
                if settings.canaryPeripheral == nil {
                    if device?.linkCode == nil {
                        TextField("Pairing code from CANary's Device page", text: $code).keyboardType(.numberPad)
                    }
                    Button("Look for CANary") { pairing = true }
                        .disabled(device?.linkCode == nil && (code.count != 6 || !code.allSatisfy(\.isNumber)))
                } else {
                    LabeledContent(settings.canaryName ?? "CANary", value: status)
                    if case .refused = link.state {
                        TextField("Pairing code", text: $code).keyboardType(.numberPad)
                    }
                    Button("Connect now") { link.retry(code: code.count == 6 ? code : nil) }
                    Button("Forget", role: .destructive) { link.forget() }
                }
            } header: {
                Text("CANary in the car")
            } footer: {
                Text("A WiCAN Pro running CANary 0.3.0 or later. The phone connects by itself when the car is on: CANary's pages in the app, and its drives sent to Glovebox through the phone when it has no Wi-Fi, only to this server.")
            }
        }
    }

    private var status: String {
        switch link.state {
        case .ready: return "Connected"
        case .waiting: return "Connects in the car"
        case .connecting: return "Connecting"
        case .pairing: return "Signing in"
        case let .refused(reason, _): return reason
        case let .failed(why): return why
        case .off: return "Off"
        }
    }
}

/// Finds CANary devices nearby and pairs with the one picked.
struct PairSheet: View {
    let code: String
    @EnvironmentObject private var link: CanaryLink
    @EnvironmentObject private var settings: AppSettings
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                Section {
                    if link.found.isEmpty {
                        HStack { ProgressView(); Text("Looking for CANary. Switch the car's ignition on.").foregroundStyle(.secondary) }
                    }
                    ForEach(link.found, id: \.identifier) { p in
                        Button(p.name ?? "CANary") {
                            let fromGlovebox = model.garage.vehicle(settings.vehicleId)?.canaryDevice?.linkCode
                            link.pair(p, code: code.count == 6 ? code : fromGlovebox)
                            dismiss()
                        }
                    }
                } footer: {
                    Text("iOS may ask to pair with \"CANary-…\" the first time. Allow it: the link is encrypted.")
                }
            }
            .navigationTitle("Pair CANary")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
            .onAppear { link.scan() }
            .onDisappear { link.stopScan() }
        }
    }
}
