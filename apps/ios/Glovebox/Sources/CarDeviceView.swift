import SwiftUI
import UIKit

/// Settings > Car device: the one place for what is in the car's OBD port, be it a CANary device (a WiCAN Pro) or an
/// OBD dongle. The same as the Android app's `ui/CarDeviceScreen.kt`.
struct CarDeviceView: View {
    @EnvironmentObject private var settings: AppSettings
    @ObservedObject private var phone = PhoneCanary.shared
    /// The one picked from the list, when there are several: a CANary by its id, or the dongle.
    @State private var picked: String?

    private var showDongle: Bool {
        guard settings.dongle != nil else { return false }
        return settings.canaries.isEmpty || picked == dongleKey || (picked == nil && !phone.carHasDevice)
    }

    var body: some View {
        Group {
            if showDongle { DonglePage(picked: $picked) } else if settings.canary != nil { CanarySettingsView(picked: $picked) } else { nothing }
        }
        .navigationTitle("Car device")
        .navigationBarTitleDisplayMode(.inline)
        .scrollContentBackground(.hidden)
        .background(GB.bg)
    }

    private var nothing: some View {
        Form {
            Section {
                VStack(alignment: .leading, spacing: 10) {
                    IconChip(symbol: "sensor.tag.radiowaves.forward", size: 40)
                    Text("Nothing in the car yet").font(.gbHeadline)
                    Text("A small device in the car's OBD port records the odometer and every drive, and watches for problems. Two kinds work:").font(.gbCallout).foregroundStyle(GB.text2)
                    kind("An OBD dongle", "A Bluetooth LE adapter like the Veepeak. This phone reads the car through it while you drive.")
                    kind("A CANary device", "A WiCAN Pro with CANary's firmware. It records by itself, with any phone or none, and reads many times more often.")
                }
                .padding(.vertical, 4)
                NavigationLink { AddDeviceView(picked: $picked) } label: { Label("Add a device", systemImage: "plus") }
            }
        }
    }

    private func kind(_ title: String, _ text: String) -> some View {
        VStack(alignment: .leading, spacing: 1) {
            Text(title).font(.gbSub)
            Text(text).font(.gbFootnote).foregroundStyle(GB.text2)
        }
    }
}

let dongleKey = "dongle"

/// Every car's device in one list, when there is more than one, and the way to another: this phone goes with whichever
/// car you are in.
struct DevicesSection: View {
    @Binding var picked: String?
    @EnvironmentObject private var settings: AppSettings
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var link: CanaryLink
    @EnvironmentObject private var carrier: Carrier
    let dongleShown: Bool
    @State private var connecting: CarDevice?

    var body: some View {
        let all = devices, listed = all.count > 1 || all.contains { $0.key.isEmpty }
        Section {
            if listed { ForEach(all) { row($0) } }
            NavigationLink { AddDeviceView(picked: $picked) } label: { Label("Add another device", systemImage: "plus") }
                .sheet(item: $connecting) { d in ConnectView(device: d.device, car: d.car) }
        } header: {
            Text(listed ? "Your cars' devices" : "For a second car, or in place of this one")
        } footer: {
            if all.contains(where: { $0.key.isEmpty }) {
                Text("To connect this phone, sit in that car with the ignition on. Once is enough: from then on it collects the drives whenever it is along.")
            }
        }
    }

    private var devices: [CarDevice] {
        guard let d = settings.dongle else { return carDevices() }
        let line = dongleLine()
        return carDevices() + [CarDevice(key: dongleKey, device: "", car: model.garage.vehicle(settings.vehicleId)?.name ?? d.name,
                                         what: "\(d.name) · \(goingOn(line.text))", color: line.color)]
    }

    private func row(_ d: CarDevice) -> some View {
        let on = d.key == dongleKey ? dongleShown : !dongleShown && !d.key.isEmpty && d.key == settings.canaryPeripheral
        return Button { pick(d) } label: {
            HStack {
                VStack(alignment: .leading, spacing: 1) {
                    Text(d.car)
                    StatusLabel(d.what, d.color).font(.gbFootnote)
                }
                Spacer()
                if d.key.isEmpty { Text("Connect").font(.gbSub) } else if on { Image(systemName: "checkmark").foregroundStyle(GB.green).accessibilityLabel("Shown") }
            }
        }
        .tint(GB.text)
    }

    private func pick(_ d: CarDevice) {
        if d.key.isEmpty { connecting = d; return }
        picked = d.key
        if d.key != dongleKey { link.choose(d.key) }
    }
}

/// A dongle's row in one line, wherever it is listed.
@MainActor
func dongleLine() -> (text: String, color: Color) {
    let p = PhoneCanary.shared, s = AppSettings.shared
    if case let .failed(why) = p.link { return (why, GB.red) }
    if s.vehicleId <= 0 { return ("Choose the car it's in", GB.amber) }
    if p.carHasDevice { return ("Not used: this car has a CANary device", GB.text3) }
    if !AppModel.shared.garage.canaryOnServer { return ("Waits for CANary on your server", GB.amber) }
    if !s.phoneCanary { return ("Switched off", GB.text3) }
    if p.now.driving { return ("Connected, recording this drive", GB.green) }
    if p.link == .connected { return ("Connected", GB.green) }
    return ("Connects by itself in the car", GB.green)
}

/// A dongle's page: how it stands, what it does, and what belongs to it.
struct DonglePage: View {
    @Binding var picked: String?
    @EnvironmentObject private var settings: AppSettings
    @EnvironmentObject private var model: AppModel
    @ObservedObject private var phone = PhoneCanary.shared
    @State private var confirmForget = false
    @State private var enabling = false
    @State private var why: String?

    var body: some View {
        let line = dongleLine()
        Form {
            Section {
                HStack(alignment: .top, spacing: 12) {
                    IconChip(symbol: "sensor.tag.radiowaves.forward", size: 40)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(settings.dongle?.name ?? "OBD dongle").font(.gbHeadline)
                        StatusLabel(line.text, line.color).font(.gbFootnote)
                    }
                }
                if phone.enabled {
                    Button { Tabs.shared.tab = .canary } label: { Label("Live data", systemImage: "waveform.path.ecg") }
                    if phone.link != .connected { Button { phone.gotIn("asked for") } label: { Label("Connect now", systemImage: "arrow.clockwise") } }
                }
            }
            does
            knowing
            details
            DevicesSection(picked: $picked, dongleShown: true)
            Section {
                Button("Forget this dongle", role: .destructive) { confirmForget = true }
            } footer: {
                Text("It works while this phone is in the car. A CANary device would also record without this phone, check the battery after a night's rest, and read quick changes a dongle is too slow for.")
            }
        }
        .confirmationDialog("Forget this dongle?", isPresented: $confirmForget, titleVisibility: .visible) {
            Button("Forget", role: .destructive) { picked = nil; phone.use(nil) }
            Button("Keep", role: .cancel) {}
        } message: {
            Text("The phone stops connecting to it. What it recorded stays, and you can add it again any time.")
        }
        .onChange(of: settings.phoneCanary) { phone.refresh() }
        .onChange(of: settings.dongleByItself) { phone.refresh() }
        .onChange(of: settings.vehicleId) { phone.refresh() }
    }

    @ViewBuilder private var does: some View {
        let car = model.garage.vehicle(settings.vehicleId), dev = car?.canaryDevice
        Section("What it does") {
            if model.garage.canaryOnServer {
                Toggle(isOn: $settings.phoneCanary) {
                    title("Odometer, health checks and drive reports", phone.carHasDevice ? "This car's CANary device does this" : "Reads the engine on every drive and watches for problems")
                }
                .disabled(phone.carHasDevice)
            } else if model.garage.account.owner {
                title("CANary is off on your server", "It keeps the drives and does the checks. Switch it on, and the dongle can start.")
                Button {
                    Task {
                        enabling = true
                        why = await CanarySetup.enableOnServer()
                        await model.sync(force: true)
                        enabling = false
                    }
                } label: { Label(enabling ? "Switching it on…" : "Switch CANary on", systemImage: "power") }
                .disabled(enabling)
                if let why { Text(why).font(.gbFootnote).foregroundStyle(GB.redText) }
            } else {
                title("CANary is switched off on this server", "Ask whoever runs it to switch it on: on the web, Admin › CANary.")
            }
            if let dev, dev.onPhone, dev.odometer > 0 {
                LabeledContent("Odometer") { StatusLabel(dev.recordsOdometer ? CanarySetup.odometerText(dev.odometer, at: dev.odometerAt, unit: car?.odometerUnit) ?? "" : "Switched off for this car", dev.recordsOdometer ? GB.green : GB.amber) }
            }
            if phone.waiting > 0 { LabeledContent("On this phone") { StatusLabel("\(drives(phone.waiting)) to send", GB.amber) } }
        }
    }

    private var knowing: some View {
        Section {
            NavigationLink { AutomationView() } label: {
                title("Start it from Shortcuts", settings.automatedAt > 0 ? "Last ran \(Date(timeIntervalSince1970: settings.automatedAt).ago)" : "Not set up yet. It starts the moment you get in")
            }
            Toggle(isOn: $settings.dongleByItself) { title("Look for the car by itself", "Every few minutes while the dongle is near") }
        } header: {
            Text("Knowing you're in the car")
        } footer: {
            Text("A dongle always has power, so being near it doesn't mean you're driving. The phone looks whether the battery is being charged, which doesn't wake the car. That can take a few minutes; with CarPlay or an automation it knows at once.")
        }
    }

    private var details: some View {
        Section("Details") {
            Picker("The car it's in", selection: $settings.vehicleId) {
                Text("None").tag(0)
                ForEach(model.garage.vehicles) { Text($0.name).tag($0.id) }
            }
            if phone.link == .connected, let v = phone.now.voltage { LabeledContent("Car battery", value: String(format: "%.1f V", v)) }
            if !phone.answersAs.isEmpty { LabeledContent("Answers as", value: phone.answersAs) }
            if let ms = phone.now.msPerRequest { LabeledContent("One request takes") { StatusLabel("\(Int(ms)) ms", ms < 90 ? GB.green : ms < 220 ? GB.amber : GB.red) } }
            NavigationLink { DongleTestView() } label: { Text("Test this dongle") }
            NavigationLink { CheckView() } label: { Text("Check everything") }
        }
    }

    private func title(_ t: String, _ text: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(t)
            Text(text).font(.gbFootnote).foregroundStyle(GB.text2)
        }
    }
}

/// How to let Shortcuts say when somebody gets in. iOS lets no app make an automation, so it takes a minute by hand.
struct AutomationView: View {
    @EnvironmentObject private var settings: AppSettings
    @Environment(\.openURL) private var openURL

    var body: some View {
        Form {
            Section {
                Text("Two automations in Apple's Shortcuts app tell Glovebox when you get in the car and when you leave. After that it works by itself, with the phone locked too.").font(.gbCallout).foregroundStyle(GB.text2)
                if settings.automatedAt > 0 { Label("It works: last ran \(Date(timeIntervalSince1970: settings.automatedAt).ago)", systemImage: "checkmark.circle.fill").foregroundStyle(GB.greenText) }
                Button { if let u = URL(string: "shortcuts://") { openURL(u) } } label: { Label("Open Shortcuts", systemImage: "arrow.up.forward.app") }
            }
            Section("When you get in") {
                step(1, "In Shortcuts, tap Automation, then +.")
                step(2, "Choose CarPlay and tick Connects. Without CarPlay choose Bluetooth and your car.")
                step(3, "Choose Run Immediately, and leave Notify When Run off. Tap Next.")
                step(4, "Tap New Blank Automation, search for Glovebox and add \"I got in the car\". Tap Done.")
            }
            Section {
                step(1, "Tap + again, and choose the same with Disconnects ticked instead.")
                step(2, "This time add \"I left the car\".")
            } header: {
                Text("When you leave")
            } footer: {
                Text("With wireless CarPlay use CarPlay rather than Bluetooth: it connects when the car is really on.")
            }
        }
        .navigationTitle("Start it from Shortcuts")
        .navigationBarTitleDisplayMode(.inline)
        .scrollContentBackground(.hidden)
        .background(GB.bg)
    }

    private func step(_ n: Int, _ text: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 10) {
            Image(systemName: "\(n).circle.fill").foregroundStyle(GB.ink)
            Text(text)
        }
    }
}

// MARK: - finding one

/// Finding what is in the car, whichever kind it is.
struct AddDeviceView: View {
    @Binding var picked: String?
    @EnvironmentObject private var settings: AppSettings
    @StateObject private var scan = NearbyScan()
    @Environment(\.dismiss) private var dismiss
    @State private var canary: UUID?

    var body: some View {
        Group {
            if let canary {
                CanarySetupView(pairing: canary) { picked = settings.canaryPeripheral; dismiss() }
            } else {
                Form {
                    Section {
                        Text("Plug the CANary device or OBD dongle into the car's OBD port, switch the ignition on, and tap it here. Don't pair a dongle in the phone's Bluetooth settings.").font(.gbCallout).foregroundStyle(GB.text2)
                    }
                    NearbySections(scan: scan, canaries: true, hidden: Set(settings.canaries.map(\.id) + [settings.dongle?.id].compactMap { $0 })) { n in
                        scan.stop()
                        if n.isCanary { canary = n.id } else {
                            PhoneCanary.shared.use(PairedDongle(id: n.id.uuidString, name: n.label))
                            picked = dongleKey
                            dismiss()
                        }
                    }
                    Section {
                        NavigationLink { DongleTestView() } label: { Label("My dongle isn't there, or doesn't work", systemImage: "testtube.2") }
                    } footer: {
                        Text("iPhones can only use dongles with Bluetooth LE. Classic Bluetooth ones (the ones that ask for a code, 1234 or 0000) and Wi-Fi ones don't work with it; an Android phone can use the first kind.")
                    }
                }
                .onAppear { scan.start() }
                .onDisappear { scan.stop() }
            }
        }
        .navigationTitle("Add a device")
        .navigationBarTitleDisplayMode(.inline)
        .scrollContentBackground(.hidden)
        .background(GB.bg)
    }
}

/// What is around, the likeliest first; the rest of the neighbourhood only on request.
struct NearbySections: View {
    @ObservedObject var scan: NearbyScan
    let canaries: Bool
    var hidden: Set<String> = []
    let pick: (Nearby) -> Void
    @State private var all = false

    var body: some View {
        let list = scan.found.filter { !hidden.contains($0.id.uuidString) }
        let likely = list.filter { $0.score > 0 && (canaries || !$0.isCanary) }, rest = list.filter { $0.score == 0 }
        Section("Nearby") {
            if let p = scan.problem { Text(p).foregroundStyle(GB.orangeText) }
            ForEach(likely) { row($0) }
            HStack(spacing: 10) {
                ProgressView()
                Text(likely.isEmpty ? "Looking…" : "Still looking…").foregroundStyle(GB.text2)
                Spacer()
                if !rest.isEmpty && !all { Button("Not in the list?") { all = true }.buttonStyle(.borderless) }
            }
        }
        if all {
            Section("Everything else on Bluetooth") { ForEach(rest.sorted { !$0.name.isEmpty && $1.name.isEmpty }.prefix(40)) { row($0) } }
        }
    }

    private func row(_ n: Nearby) -> some View {
        Button { pick(n) } label: {
            HStack(spacing: 14) {
                IconChip(symbol: n.isCanary ? "waveform.path.ecg" : n.score > 0 ? "sensor.tag.radiowaves.forward" : "dot.radiowaves.left.and.right")
                VStack(alignment: .leading, spacing: 2) {
                    Text(n.label)
                    Text((n.isCanary ? "CANary device" : n.score >= 2 ? "OBD dongle" : n.score == 1 ? "May be an OBD dongle" : "Bluetooth LE") + (n.rssi > -60 ? ", very near" : n.rssi > -80 ? ", near" : ", further away"))
                        .font(.gbFootnote).foregroundStyle(GB.text2)
                }
            }
        }
        .tint(GB.text)
    }
}

// MARK: - testing one

/// Test an OBD dongle: find out what one is and can do, and send the result. For anyone with a dongle nobody has tried
/// yet; needs no account, no car device and, for the first half, no car.
struct DongleTestView: View {
    @ObservedObject private var tester = DongleTester.shared
    @StateObject private var scan = NearbyScan()
    @Environment(\.openURL) private var openURL
    @State private var withCar = true
    @State private var copied = false

    var body: some View {
        Form {
            switch tester.state {
            case .idle: idle
            case let .running(name, percent, doing):
                Section {
                    Text("Testing \(name)").font(.gbHeadline)
                    ProgressView(value: Double(percent), total: 100).tint(GB.amber)
                    Text(doing).font(.gbCallout).foregroundStyle(GB.text2)
                    Button("Stop") { tester.cancel() }
                } footer: { Text("Keep the phone near it, this page open and the ignition on.") }
            case let .failed(name, why):
                Section {
                    Label("The test of \(name) didn't work", systemImage: "exclamationmark.triangle.fill").font(.gbHeadline).foregroundStyle(GB.orangeText)
                    Text(why).font(.gbCallout).foregroundStyle(GB.text2)
                    Button("Try again") { tester.reset() }
                }
            case let .done(name, verdict, summary, file, sawCar): done(name, verdict, summary, file, sawCar)
            }
        }
        .navigationTitle("Test an OBD dongle")
        .navigationBarTitleDisplayMode(.inline)
        .scrollContentBackground(.hidden)
        .background(GB.bg)
        .onAppear { if tester.state == .idle { scan.start() } }
        .onDisappear { scan.stop(); UIApplication.shared.isIdleTimerDisabled = false }
        .onChange(of: tester.state) { _, s in
            if s == .idle { scan.start() } else { scan.stop() }
            if case .running = s { UIApplication.shared.isIdleTimerDisabled = true } else { UIApplication.shared.isIdleTimerDisabled = false }
        }
    }

    @ViewBuilder private var idle: some View {
        Section {
            Text("Have an OBD dongle that isn't supported, or acts up? This finds out how it connects, which commands it knows and how quick it is, and puts it in one file to send in. That file is what's needed to support it. It takes about a minute, only reads, and changes nothing in the car.")
                .font(.gbCallout).foregroundStyle(GB.text2)
            Toggle(isOn: $withCar) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Test it with the car")
                    Text(withCar ? "Plug it in and switch the ignition on, engine off" : "Only the dongle itself; the car half is what helps most").font(.gbFootnote).foregroundStyle(GB.text2)
                }
            }
        }
        NearbySections(scan: scan, canaries: false) { tester.start($0, withCar: withCar) }
        Section {} footer: {
            Text("Tap your dongle. Another app that's connected to it has to be closed. iPhones can't test classic Bluetooth and Wi-Fi dongles; the Android app can.")
        }
    }

    @ViewBuilder private func done(_ name: String, _ verdict: String, _ summary: String, _ file: URL, _ sawCar: Bool) -> some View {
        let good = verdict == "full" || verdict == "good"
        Section {
            Label(name, systemImage: good ? "checkmark.circle.fill" : "exclamationmark.triangle.fill").font(.gbHeadline).foregroundStyle(good ? GB.greenText : GB.orangeText)
            Text(summary)
            ShareLink(item: file) { Label("Share the file", systemImage: "square.and.arrow.up") }
            Button { openURL(DongleTester.issue(name)) } label: { Label("Send it on GitHub", systemImage: "arrow.up.forward.app") }
            Button { UIPasteboard.general.string = "\(name): \(summary)"; copied = true } label: { Label(copied ? "Copied" : "Copy the result", systemImage: "doc.on.doc") }
        } footer: {
            Text("\(file.lastPathComponent). It leaves out the last six characters of the VIN. For GitHub, first share it and choose Save to Files; then attach it to the form that opens.")
        }
        if !sawCar && withCar { Section { Label("No car answered. If it was plugged in, switch the ignition on and test again: that half says most.", systemImage: "car").font(.gbCallout).foregroundStyle(GB.orangeText) } }
        Section { Button("Test another") { copied = false; tester.reset() } }
    }
}
