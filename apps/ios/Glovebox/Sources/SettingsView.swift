import SwiftUI
import UIKit

/// Settings: one short list of what matters, each row saying where it stands, and a page behind each row
/// for the details. The same layout as the Android app's Settings.
struct SettingsView: View {
    @EnvironmentObject private var settings: AppSettings
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var link: CanaryLink
    @EnvironmentObject private var carrier: Carrier
    @ObservedObject private var phone = PhoneCanary.shared
    @State private var asked = FactsNow.Asked()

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
                    // a CANary says which car it is in; only a dongle's car, or that of an older server, is this phone's to know
                    if !model.garage.canaryByVin || settings.dongle != nil {
                        Picker(selection: $settings.vehicleId) {
                            Text("None").tag(0)
                            ForEach(model.garage.vehicles) { Text($0.name).tag($0.id) }
                        } label: {
                            Label(settings.dongle != nil ? "The dongle's car" : "This phone's car", systemImage: "car")
                        }
                    }
                    NavigationLink { CarDeviceView() } label: { deviceRow }
                    if let car = model.garage.vehicle(carNow().id), let dev = car.canaryDevice, !dev.onPhone {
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
                    Text("This phone goes with whichever car you are in. What's in the car's OBD port, a CANary device or an OBD dongle, writes the odometer and drives to Glovebox by itself.")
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
                    NavigationLink { HelpView() } label: {
                        let recording = settings.debugUntil > Date().timeIntervalSince1970
                        VStack(alignment: .leading, spacing: 2) {
                            Label("Help and support", systemImage: "questionmark.circle")
                            Text(recording ? "Debug mode is on" : "Check everything, send a report, debug mode")
                                .font(.gbFootnote).foregroundStyle(recording ? GB.orangeText : GB.text2)
                        }
                    }
                } header: {
                    Text("Help")
                } footer: {
                    Text("Glovebox \(DebugMode.version)" + (model.garage.serverVersion.isEmpty ? "" : ", server \(model.garage.serverVersion)") +
                         ". Glovebox is open source (au12/glovebox). The CANary pages are from au12/CANary, GPL-3.0.")
                }
            }
            .navigationTitle("Settings")
            .scrollContentBackground(.hidden)
            .background(GB.bg)
            .followed($asked)
        }
    }

    private var deviceRow: some View {
        let useDongle = settings.dongle != nil && (settings.canary == nil || !phone.carHasDevice)
        let facts = FactsNow.now(asked)
        let name = useDongle ? settings.dongle?.name ?? "" : facts.carName.isEmpty ? settings.canaryName ?? "CANary" : facts.carName
        let line = useDongle ? dongleLine() : settings.canary == nil ? (text: "Add one to record drives and the odometer", color: GB.text3) : canaryLine(facts)
        return VStack(alignment: .leading, spacing: 3) {
            Label(useDongle || settings.canary != nil ? "Car device: \(name)" : "Car device", systemImage: "sensor.tag.radiowaves.forward")
            StatusLabel(line.text, line.color).font(.gbFootnote)
        }
    }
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
                    PhoneCanary.shared.refresh()
                }
            }
        } message: {
            Text("The phone's copy of your garage and documents is deleted" +
                 (model.outbox.isEmpty ? "." : ", and \(model.outbox.count) unsent record\(model.outbox.count == 1 ? " is" : "s are") lost.") +
                 " The car's device stays paired.")
        }
    }
}
