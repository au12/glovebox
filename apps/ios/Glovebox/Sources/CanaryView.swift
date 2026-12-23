import CoreBluetooth
import SwiftUI
import UIKit

/// The CANary page in Settings and setting one up. The same as the Android app's `ui/CanaryScreen.kt`.

/// Which tab is showing, so that a button elsewhere can open CANary's pages.
@MainActor
final class Tabs: ObservableObject {
    static let shared = Tabs()
    enum Tab: Hashable { case garage, canary, settings }
    @Published var tab = Tab.garage
}

// MARK: - how things stand

/// Keeps what the server and CANary say about themselves current while a screen shows it.
struct Followed: ViewModifier {
    @Binding var asked: FactsNow.Asked
    @EnvironmentObject private var settings: AppSettings
    @EnvironmentObject private var link: CanaryLink
    @EnvironmentObject private var carrier: Carrier

    func body(content: Content) -> some View {
        content.task(id: "\(settings.canaryPeripheral ?? "") \(settings.signedIn) \(link.state.isReady) \(carrier.delivery.busy)") {
            while !Task.isCancelled {
                let now = await FactsNow.ask()
                if Task.isCancelled { return }
                asked = now
                try? await Task.sleep(nanoseconds: 15_000_000_000)
            }
        }
    }
}

extension View {
    func followed(_ asked: Binding<FactsNow.Asked>) -> some View { modifier(Followed(asked: asked)) }
}

func drives(_ n: Int) -> String { "\(n) drive\(n == 1 ? "" : "s")" }
private func percent(_ part: Int, _ whole: Int) -> Int { min(100, 100 * part / max(whole, 1)) }

/// What a CANary's row says in one line, wherever it is listed.
@MainActor
func canaryLine(_ f: Facts) -> (text: String, color: Color) {
    if let p = Checkup.problem(f), p.verdict == .bad { return (p.text.hasSuffix(".") ? String(p.text.dropLast()) : p.text, GB.red) }
    if let c = f.copying, !c.drive.isEmpty, c.have < c.size, !c.recording { return ("Copying a drive, \(percent(c.have, c.size))%", GB.amber) }
    if f.onPhone > 0 { return ("\(drives(f.onPhone)) on this phone, " + (f.online ? "on the way to Glovebox" : "waiting for internet"), GB.amber) }
    if f.link.isReady {
        if f.copying?.driving == true { return ("Connected, recording this drive", GB.green) }
        return f.onCanary > 0 ? ("Connected, \(drives(f.onCanary)) to go", GB.amber) : ("Connected, every drive is in Glovebox", GB.green)
    }
    if f.link.elsewhere != nil { return ("\(f.elsewhere) has it for this drive", GB.green) }
    if f.link == .pairing { return ("Signing in", GB.amber) }
    return f.seenAgo == nil ? ("Connects in the car", GB.text3) : ("Connects by itself in the car", GB.green)
}

func color(_ v: Verdict) -> Color {
    switch v {
    case .good: return GB.green
    case .bad: return GB.red
    case .unknown: return GB.text3
    case .busy, .warn: return GB.amber
    }
}

/// What a check's button is called.
func label(_ fix: Fix) -> String? {
    switch fix {
    case .none: return nil
    case .permission, .background: return "Open the phone's Settings"
    case .bluetooth: return "Switch it on"
    case .pair: return "Add it"
    case .code: return "Enter its code"
    case .connect: return "Look for it now"
    case .setUp: return "Set it up again"
    case .enable: return "Switch CANary on"
    case .signIn: return "Sign in"
    case .chooseCar: return "Choose the car"
    case .addCar: return "Add the car"
    case .take: return "Use this phone instead"
    case .update: return "Open CANary"
    case .retry: return "Try now"
    case .automate: return "Set it up"
    }
}

/// Does what a check's button says. What needs another screen is given by whoever shows it.
@MainActor
struct Fixer {
    var setUp: () -> Void = {}
    var chooseCar: () -> Void = {}
    var addCar: () -> Void = {}
    var signIn: () -> Void = {}
    var automate: () -> Void = {}

    func fix(_ f: Fix) {
        switch f {
        case .none: break
        case .permission, .background: if let u = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(u) }
        case .bluetooth: CanaryLink.shared.askForBluetooth()
        case .pair, .code, .setUp: setUp()
        case .connect: if AppSettings.shared.canary == nil { PhoneCanary.shared.gotIn("asked for") } else { CanaryLink.shared.retry(code: nil) }
        case .enable: Task { _ = await CanarySetup.enableOnServer(); Carrier.shared.retry(); await AppModel.shared.sync(force: true) }
        case .signIn: signIn()
        case .chooseCar: chooseCar()
        case .addCar: addCar()
        case .take: CanaryLink.shared.take()
        case .update: Tabs.shared.tab = .canary
        case .retry: Carrier.shared.retry(); CanaryLink.shared.poke(); PhoneCanary.shared.sendSoon()
        case .automate: automate()
        }
    }
}

// MARK: - the page

/// Where the drives are, what is in the way if anything, and the car it is in; or the guided setup until there is one.
struct CanarySettingsView: View {
    @Binding var picked: String?
    @EnvironmentObject private var settings: AppSettings
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var link: CanaryLink
    @EnvironmentObject private var carrier: Carrier
    @State private var asked = FactsNow.Asked()
    /// The guided setup stays on screen from the first step to the last, even once a device is picked.
    @State private var settingUp: Bool?
    @State private var choosing = false
    @State private var adding = false
    @State private var confirmForget = false
    @State private var account = false
    /// What the server said when it didn't take the car that was chosen.
    @State private var why: String?

    private var carried: Carried? { carrier.carried(settings.canary?.device) }

    var body: some View {
        Group {
            if settings.canary == nil || settingUp == true {
                CanarySetupView { settingUp = false }
            } else {
                page(FactsNow.now(asked))
            }
        }
        .onAppear { if settingUp == nil { settingUp = settings.canary == nil } }
        .followed($asked)
        .navigationDestination(isPresented: $account) { AccountSettingsView() }
        .confirmationDialog("Which car is it in?", isPresented: $choosing, titleVisibility: .visible) {
            ForEach(model.garage.vehicles) { v in Button(v.name) { choose(v) } }
        } message: {
            Text(model.garage.canaryByVin
                 ? "Glovebox goes by the VIN the car says, so this is only needed when it says none, or when Glovebox has it wrong. That VIN is then this car's, and its drives move along."
                 : "Its drives and odometer go to this car.")
        }
        .alert("Glovebox didn't take that", isPresented: Binding(get: { why != nil }, set: { if !$0 { why = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(why ?? "")
        }
        .sheet(isPresented: $adding) { AddCarView(newCar: carried?.newCar ?? 0) { _ in } }
    }

    private func choose(_ v: GVehicle) {
        if let device = settings.canary?.device, !device.isEmpty { Task { why = await carrier.choose(device, vehicleId: v.id, name: v.name) } }
        if settings.vehicleId <= 0 { settings.vehicleId = v.id }
    }

    private var fixer: Fixer { Fixer(setUp: { settingUp = true }, chooseCar: { choosing = true }, addCar: { adding = true }, signIn: { account = true }) }

    private func page(_ f: Facts) -> some View {
        Form {
            if f.link.elsewhere != nil { ElsewhereSection(who: f.elsewhere) }
            if let p = Checkup.problem(f), p.fix != .code { ProblemSection(problem: p, fixer: fixer) }
            if case .refused = f.link { CodeSection() }
            stands(f)
            if let c = carried, !c.drives.isEmpty { latest(c, f) }
            details(f)
            WifiSection(vehicleId: (carried?.vehicleId).flatMap { $0 > 0 ? $0 : nil } ?? settings.vehicleId)
            DevicesSection(picked: $picked, dongleShown: false)
            Section {
                Button("Forget this CANary", role: .destructive) { confirmForget = true }
            }
        }
        .confirmationDialog("Forget this CANary?", isPresented: $confirmForget, titleVisibility: .visible) {
            Button("Forget", role: .destructive) {
                link.forget()
                if settings.canary == nil { settingUp = true }
            }
            Button("Keep", role: .cancel) {}
        } message: {
            Text("The phone stops connecting to it. CANary goes on recording; set it up again any time. Drives already on the phone still go to Glovebox.")
        }
    }

    private func stands(_ f: Facts) -> some View {
        let canary = Checkup.run(f).first { $0.title == "CANary" }
        return Section {
            HStack(alignment: .top, spacing: 12) {
                IconChip(symbol: "waveform.path.ecg", size: 40)
                VStack(alignment: .leading, spacing: 3) {
                    Text(link.state.readyName ?? settings.canaryName ?? "CANary").font(.gbHeadline)
                    if let canary {
                        HStack(alignment: .firstTextBaseline, spacing: 6) {
                            Circle().fill(color(canary.verdict)).frame(width: 7, height: 7)
                            Text(f.link.elsewhere != nil ? "With another phone for this drive" : canary.text).font(.gbFootnote).foregroundStyle(GB.text2)
                        }
                    }
                }
            }
            RouteStrip(f: f)
            // its pages are the phone's that has it
            if f.link.elsewhere == nil {
                Button { Tabs.shared.tab = .canary } label: { Label("Open CANary", systemImage: "waveform.path.ecg") }
                if !f.link.isReady { Button { link.retry(code: nil) } label: { Label("Connect now", systemImage: "arrow.clockwise") } }
            }
        }
    }

    private func latest(_ c: Carried, _ f: Facts) -> some View {
        let car = model.garage.vehicle(c.vehicleId)
        return Section("Latest drives") {
            ForEach(c.drives.prefix(6)) { DriveRow(d: $0, f: f, km: car?.odometerUnit == "km", car: car?.name ?? "") }
        }
    }

    private func details(_ f: Facts) -> some View {
        let c = carried
        let car = c.flatMap { model.garage.vehicle($0.vehicleId) }
        let old = Checkup.run(f).contains { $0.fix == .update }
        let home = c.flatMap { model.garage.canary($0.device) }
        return Section("Details") {
            Button { choosing = c != nil } label: {
                LabeledContent("The car it's in") {
                    Text(whereItIs(f, car, known: c != nil))
                        .foregroundStyle(car == nil && c != nil && f.carName.isEmpty && f.newCar == nil ? GB.redText : GB.text2)
                }
            }
            .tint(GB.text)
            if let home, !home.stays.isEmpty { StaysRow(home: home) }
            DriverRow()
            if let dev = car?.canaryDevice, dev.odometer > 0 {
                LabeledContent("Odometer") {
                    if dev.recordsOdometer {
                        StatusLabel(CanarySetup.odometerText(dev.odometer, at: dev.odometerAt, unit: car?.odometerUnit) ?? "", GB.green)
                    } else {
                        StatusLabel("Switched off for this car", GB.amber)
                    }
                }
            }
            if !f.firmware.isEmpty { LabeledContent("Firmware") { StatusLabel(f.firmware, old ? GB.amber : GB.green) } }
            NavigationLink { CheckView() } label: { Text("Check everything") }
        }
    }

    private func whereItIs(_ f: Facts, _ car: GVehicle?, known: Bool) -> String {
        if let car { return f.byVin && f.carHow == "vin" ? "\(car.name), by its VIN" : car.name }
        if !f.carName.isEmpty { return f.carName }
        if let n = f.newCar { return "\(n.isEmpty ? "A car" : n), not in your garage yet" }
        return !known ? "Known once it has connected" : f.byVin && !f.heard ? "Glovebox tells from its VIN" : "Choose the car"
    }
}

/// What is in the way, in words, with the button that puts it right.
struct ProblemSection: View {
    let problem: Check
    let fixer: Fixer
    var body: some View {
        Section {
            HStack(alignment: .firstTextBaseline, spacing: 10) {
                Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(color(problem.verdict))
                VStack(alignment: .leading, spacing: 4) {
                    Text(problem.title).font(.gbHeadline)
                    Text(problem.text).font(.gbCallout).foregroundStyle(GB.text2)
                }
            }
            if let l = label(problem.fix) { Button(l) { fixer.fix(problem.fix) } }
        }
    }
}

/// CANary → this phone → Glovebox: how many drives are where, and the one that is moving.
struct RouteStrip: View {
    let f: Facts

    private var copying: Collecting? { f.copying.flatMap { !$0.drive.isEmpty && $0.size > 0 && $0.have < $0.size && !$0.recording ? $0 : nil } }

    var body: some View {
        VStack(spacing: 12) {
            HStack(alignment: .center, spacing: 4) {
                place("waveform.path.ecg", "CANary", "\(f.onCanary)", "to copy")
                arrow(copying != nil)
                place("iphone", "This phone", "\(f.onPhone)", "to deliver")
                arrow(f.delivery.busy)
                place("checkmark.icloud", "Glovebox", f.inGlovebox.map(String.init) ?? "–", f.inGlovebox == 1 ? "drive" : "drives")
            }
            if let c = copying { moving("Copying from CANary", c.have, c.size, c.bytesPerS > 1024 ? "\(c.bytesPerS / 1024) KB/s" : nil) }
            if f.delivery.busy && f.delivery.size > 0 { moving("Sending to Glovebox", f.delivery.sent, f.delivery.size, nil) }
            if f.copying?.driving == true && copying == nil {
                Text("This drive is recorded and copied as you go.").font(.gbFootnote).foregroundStyle(GB.text2).frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .padding(.horizontal, 10).padding(.vertical, 14)
        .background(GB.sunken, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .padding(.vertical, 4)
    }

    private func place(_ symbol: String, _ title: String, _ count: String, _ what: String) -> some View {
        VStack(spacing: 2) {
            Image(systemName: symbol).font(.system(size: 18)).foregroundStyle(GB.text2).frame(height: 22)
            Text(title).font(.gbFootnote).foregroundStyle(GB.text3)
            Text(count).font(.display(24)).foregroundStyle(GB.text)
            Text(what).font(.gbFootnote).foregroundStyle(GB.text2)
        }
        .lineLimit(1).minimumScaleFactor(0.8)
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .combine)
    }

    private func arrow(_ busy: Bool) -> some View {
        Image(systemName: "arrow.right").font(.system(size: 14, weight: .semibold)).foregroundStyle(busy ? GB.amber : GB.text3).accessibilityHidden(true)
    }

    private func moving(_ what: String, _ done: Int, _ all: Int, _ speed: String?) -> some View {
        VStack(spacing: 5) {
            HStack {
                Text(what)
                Spacer()
                Text("\(percent(done, all))%" + (speed.map { " · \($0)" } ?? "")).monospacedDigit()
            }
            .font(.gbFootnote).foregroundStyle(GB.text2)
            ProgressView(value: Double(min(done, all)), total: Double(max(all, 1))).tint(GB.amber)
        }
    }
}

private struct DriveRow: View {
    let d: Drive
    let f: Facts
    let km: Bool
    /// The car CANary is in now: a drive that went to another one says so.
    let car: String

    private var when: String {
        if d.start <= 0 { return "Date not known yet" }
        let t = Date(timeIntervalSince1970: Double(d.start))
        return -t.timeIntervalSinceNow < 6 * 86_400 ? t.formatted(.dateTime.weekday(.wide).hour().minute()) : t.formatted(.dateTime.month(.abbreviated).day().hour().minute())
    }

    private var stands: (String, Color) {
        switch d.stage {
        case .delivered: return (!d.wentTo.isEmpty && !car.isEmpty && d.wentTo != car ? "Went to the \(d.wentTo)" : "In Glovebox", GB.green)
        case .here:
            if f.delivery.busy && f.delivery.drive == d.id && f.delivery.size > 0 { return ("Sending, \(percent(f.delivery.sent, f.delivery.size))%", GB.amber) }
            return d.error.isEmpty ? ("On this phone", GB.amber) : (d.error, d.tries == 0 ? GB.amber : GB.red) // someone else sending it is nothing wrong
        case .collecting:
            if d.recording { return ("Recording", GB.amber) }
            if let c = f.copying, c.drive == d.id, c.size > 0 { return ("Copying, \(percent(c.have, c.size))%", GB.amber) }
            return d.have > 0 && d.size > 0 ? ("\(percent(d.have, d.size))% copied", GB.amber) : ("On CANary", GB.text3)
        }
    }

    var body: some View {
        let far = km ? String(format: "%.1f km", d.km) : String(format: "%.1f mi", d.km * 0.621371)
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(when)
                Text("\(far), \((d.durationS + 30) / 60) min").font(.gbFootnote).foregroundStyle(GB.text2)
            }
            Spacer()
            StatusLabel(stands.0, stands.1).font(.gbCallout).lineLimit(2).multilineTextAlignment(.trailing)
        }
    }
}

/// For a CANary that already belongs to another phone.
struct CodeSection: View {
    @EnvironmentObject private var link: CanaryLink
    @State private var code = ""

    var body: some View {
        Section {
            if case let .refused(reason, _) = link.state { Text(reason + ".").foregroundStyle(GB.orangeText) }
            TextField("6-digit code", text: $code).keyboardType(.numberPad)
                .onChange(of: code) { _, now in code = String(now.filter { $0.isASCII && $0.isNumber }.prefix(6)) }
            Button("Pair") { link.retry(code: code) }.disabled(code.count != 6)
            Button("Try again") { link.retry(code: nil) }
        } header: {
            Text("CANary wants its code")
        } footer: {
            Text("It already belongs to a phone, so another one shows it knows the code. Glovebox fills it in by itself as soon as the first phone has brought a check-in; you can also type it. It's on the web under Admin › CANary, or on the first phone: open CANary, then Settings › Phone app.")
        }
    }
}

/// CANary's own Wi-Fi, set from the phone. Not needed: it is for drives that should reach Glovebox with no phone around.
private struct WifiSection: View {
    let vehicleId: Int
    @EnvironmentObject private var link: CanaryLink
    @State private var networks: [String]?
    @State private var adding = false
    @State private var name = ""
    @State private var password = ""
    @State private var error: String?
    @State private var busy = false

    var body: some View {
        Section {
            if let networks {
                if networks.isEmpty { LabeledContent("None") { StatusLabel("The phone brings the drives", GB.green) } }
                ForEach(networks, id: \.self) { n in LabeledContent(n) { StatusLabel("Saved", GB.green) } }
            } else {
                LabeledContent("Networks") { StatusLabel("Shown while connected", GB.text3) }
            }
            if link.state.isReady {
                Button { error = nil; adding = true } label: { Label(busy ? "Saving…" : "Add your home Wi-Fi", systemImage: "wifi") }.disabled(busy)
            }
            if let error { Text(error).font(.gbFootnote).foregroundStyle(GB.redText) }
        } header: {
            Text("CANary's own Wi-Fi (optional)")
        } footer: {
            Text("With a network it knows in range, CANary also brings drives to Glovebox without the phone.")
        }
        .task(id: link.state.isReady) {
            networks = await CanarySetup.wifiNetworks()
            if link.state.isReady { await CanarySetup.ownWay(vehicleId) }
        }
        .alert("Add a Wi-Fi network", isPresented: $adding) {
            TextField("Network name", text: $name).textInputAutocapitalization(.never).autocorrectionDisabled()
            SecureField("Password", text: $password)
            Button("Save") { Task { await save() } }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("CANary joins it whenever it's in range, like your home network.")
        }
    }

    private func save() async {
        let n = name.trimmingCharacters(in: .whitespaces)
        guard !n.isEmpty, password.isEmpty || password.count >= 8 else {
            error = "It takes a name, and a password of 8 characters or more (or none)."
            return
        }
        busy = true
        error = await CanarySetup.addWifi(ssid: String(n.prefix(32)), password: String(password.prefix(64)))
        if error == nil { error = await CanarySetup.ownWay(vehicleId) }
        busy = false
        networks = await CanarySetup.wifiNetworks() ?? networks
        if error == nil {
            name = ""
            password = ""
        }
    }
}

// MARK: - setting it up

/// Setting a CANary up: find it, and the rest happens by itself. A step only asks when it can't know.
struct CanarySetupView: View {
    @EnvironmentObject private var settings: AppSettings
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var link: CanaryLink
    @EnvironmentObject private var carrier: Carrier
    /// Already found and tapped, in "Add a device".
    var pairing: UUID?
    let onDone: () -> Void
    @State private var looking = false
    /// The ones this phone had when it started: setting up another one is about a new one.
    @State private var before: Set<String>?
    @State private var old = CanarySetup.OldWay.idle
    @State private var enabling = false
    @State private var enableError: String?
    @State private var adding = false
    /// What the server said when it didn't take the car that was chosen.
    @State private var why: String?

    private var found: PairedCanary? { settings.canary.flatMap { before?.contains($0.id) == false ? $0 : nil } }
    private var state: LinkState { found.flatMap { link.states[$0.id] } ?? .off }
    private var ready: Bool { state.isReady }
    private var carried: Carried? { state.deviceId.flatMap(carrier.carried) }
    /// In the garage, or found by its VIN and not in it yet: then there is a car to add, not one to choose.
    private var carKnown: Bool { (carried?.vehicleId ?? 0) > 0 || (carried?.newCar ?? 0) != 0 }
    private var heard: Bool { ready && (state.collects ? carried?.checkinDelivered == true : old == .heard) }

    var body: some View {
        Form {
            Section {
                Text("CANary is a small device in the car's OBD port (a WiCAN Pro with CANary's firmware). It records the odometer and every drive and watches for problems. Once it's paired, this phone connects to it by itself in the car, collects its drives and brings them to Glovebox.")
                    .font(.gbFootnote).foregroundStyle(GB.text2)
            }
            step(1, "Find CANary", done: found != nil, current: found == nil, summary: found?.name) { find }
            step(2, "Connect", done: ready || state.elsewhere != nil, current: found != nil && !ready && state.elsewhere == nil, summary: state.readyName ?? found?.name) { connect }
            if case .refused = state { CodeSection() }
            if case let .elsewhere(_, _, by, _) = state { goesAlong(by) } else {
                if model.garage.canaryByVin && state.collects {
                    // Glovebox tells the car from its VIN: hearing from it and knowing the car are one step
                    step(3, "Glovebox knows the car", done: heard && carKnown, current: ready && !(heard && carKnown), summary: carSummary) { if heard { chooseCar } else { glovebox } }
                } else {
                    step(3, "The car", done: ready && carKnown, current: ready && !carKnown, summary: carSummary) { chooseCar }
                    step(4, "Glovebox hears from it", done: heard, current: ready && carKnown && !heard, summary: "It just did") { glovebox }
                }
                if heard && carKnown { works }
            }
        }
        .sheet(isPresented: $adding) { AddCarView(newCar: carried?.newCar ?? 0) { _ in } }
        .onAppear {
            if before == nil {
                before = Set(settings.canaries.map(\.id))
                if let pairing { link.pair(pairing) }
            }
        }
        .onDisappear { if looking { link.stopScan() } }
        .onChange(of: carried?.vehicleId ?? 0) { _, id in
            // the phone's own car follows, if it has none yet
            if id > 0 && settings.vehicleId <= 0 { settings.vehicleId = id }
        }
        .task(id: "\(state.deviceId ?? "") \(state.collects) \(carried?.vehicleId ?? 0)") {
            // a CANary from before 0.8 sends by itself, so it has to be told where to
            if ready && !state.collects && carKnown { await tellOld() }
        }
    }

    private var carSummary: String? {
        guard let c = carried else { return nil }
        if c.vehicleId <= 0 { return c.newCar == 0 ? nil : "\(c.newCarName.isEmpty ? "A new car" : c.newCarName), not in your garage yet" }
        let name = model.garage.vehicle(c.vehicleId)?.name ?? c.vehicleName
        return c.picked ? name : c.how == "vin" ? "\(name), by its VIN" : "\(name), by itself"
    }

    /// Set up, but another phone has it right now.
    private func goesAlong(_ by: String) -> some View {
        Section {
            Label("This phone is set up", systemImage: "checkmark.circle.fill").foregroundStyle(GB.greenText).font(.gbHeadline)
            Text("It goes along from now on. \(model.garage.phoneWithCanary(by)) has CANary right now, and it talks to one phone at a time.").font(.gbCallout).foregroundStyle(GB.text2)
            Button("Done") { onDone() }
            Button("Use this phone instead") { link.take() }
        }
    }

    private func tellOld() async { await CanarySetup.oldWay(carried?.vehicleId ?? 0) { old = $0 } }

    @ViewBuilder private var find: some View {
        bullet("Plug CANary into the car's OBD port and switch the ignition on.")
        bullet("Stay in or next to the car with this phone.")
        if !link.allowed {
            Text("Glovebox isn't allowed to use Bluetooth. Allow it in the phone's Settings.").foregroundStyle(GB.orangeText)
            Button("Open the phone's Settings") { Fixer().fix(.permission) }
        } else if looking {
            if !link.bluetoothOn {
                Text("Bluetooth is off. Switch it on first.").foregroundStyle(GB.orangeText)
                Button("Switch it on") { link.askForBluetooth() }
            }
            let new = link.found.filter { p in !settings.canaries.contains { $0.id == p.identifier.uuidString } }
            ForEach(new, id: \.identifier) { p in
                Button {
                    link.pair(p)
                    looking = false
                } label: {
                    Label(p.name ?? "CANary", systemImage: "dot.radiowaves.left.and.right")
                }
            }
            if new.isEmpty { busy("Looking for CANary…") }
        } else {
            Button("Look for CANary") {
                looking = true
                link.scan()
            }
        }
        Text("Nothing there? Check that its light is on.").font(.gbFootnote).foregroundStyle(GB.text2)
        if before?.isEmpty == false { Button("Cancel") { onDone() } }
    }

    @ViewBuilder private var connect: some View {
        switch state {
        case .refused: EmptyView() // the code has a section of its own
        case let .failed(why, true):
            Text(why).foregroundStyle(GB.redText)
            Button("Try again") { link.retry(code: nil) }
        case .failed: busy("Looking for it. Is the ignition on?")
        case .pairing: busy("Signing in…")
        default: busy("Connecting… The phone may ask to pair with \(found?.name ?? "CANary"): tap Pair.")
        }
    }

    @ViewBuilder private var chooseCar: some View {
        Text("Which car is it plugged into? Glovebox couldn't tell from the car's VIN.").foregroundStyle(GB.text2)
        ForEach(model.garage.vehicles) { v in
            Button(v.name) { if let d = state.deviceId { Task { why = await carrier.choose(d, vehicleId: v.id, name: v.name) } } }
        }
        if let why { Text(why).font(.gbFootnote).foregroundStyle(GB.redText) }
        if model.garage.vehicles.isEmpty { Text("No cars on this phone yet. Add one in Glovebox, then sync.").foregroundStyle(GB.orangeText) }
    }

    @ViewBuilder private var glovebox: some View {
        let d = carrier.delivery
        if case let .off(canEnable) = old { off(canEnable) }
        else if d.blocked == .canaryOff { off(model.garage.account.owner) }
        else if d.blocked == .offline {
            Text("The phone can't reach your server right now\(d.detail.isEmpty ? "" : " (\(d.detail))"). What CANary has is on the phone and goes as soon as it can. You're done here.").foregroundStyle(GB.text2)
            Button("Try now") { carrier.retry() }
            Button("Finish") { onDone() }
        }
        else if d.blocked == .notAllowed { Text("Your account can see this car but not add to it. Ask for the Editor role.").foregroundStyle(GB.redText) }
        else if d.blocked == .signedOut { Text("This phone is signed out of Glovebox. Sign in again first.").foregroundStyle(GB.redText) }
        else if case let .failed(why) = old {
            Text(why).foregroundStyle(GB.orangeText)
            Button("Try again") { Task { await tellOld() } }
        }
        else if case let .working(line) = old { busy(line) }
        else { busy("Bringing its first check-in to Glovebox…") }
    }

    @ViewBuilder private func off(_ canEnable: Bool) -> some View {
        if canEnable {
            Text("CANary is switched off on your Glovebox server, so it can't take CANary's drives yet. You're signed in as the owner: switch it on from here.").foregroundStyle(GB.orangeText)
            Button {
                Task {
                    enabling = true
                    enableError = await CanarySetup.enableOnServer()
                    enabling = false
                    carrier.retry()
                    if ready && !state.collects { await tellOld() }
                }
            } label: { Label(enabling ? "Switching it on…" : "Switch CANary on", systemImage: "power") }
            .disabled(enabling)
            if let enableError { Text(enableError).foregroundStyle(GB.redText) }
        } else {
            Text("CANary is switched off on this Glovebox server. Ask whoever runs it to switch it on (on the web, Admin › CANary), then tap Try again.").foregroundStyle(GB.orangeText)
            Button("Try again") { carrier.retry() }
        }
    }

    private var works: some View {
        Section {
            Label("It works", systemImage: "checkmark.circle.fill").foregroundStyle(GB.greenText).font(.gbHeadline)
            if let c = carried, c.vehicleId <= 0, c.newCar != 0 {
                Text("It is in a car that isn't in your garage yet. Its drives are kept until you add it.").font(.gbCallout).foregroundStyle(GB.text2)
                Button { adding = true } label: { Label("Add the car", systemImage: "plus") }
            }
            Text("Nothing else to set up. In the car the phone connects by itself, and every drive and the odometer reach Glovebox, now or as soon as the phone is online." +
                 (state.collects ? "" : " This CANary runs older firmware that needs the phone the whole time: update it from its page when you're parked, Settings › Update CANary."))
                .font(.gbCallout).foregroundStyle(GB.text2)
            Button("Open CANary") {
                onDone()
                Tabs.shared.tab = .canary
            }
            Button("Done") { onDone() }
        }
    }

    // MARK: pieces

    /// One numbered step: a green tick once done, its instructions only while it is the current one.
    private func step<Content: View>(_ n: Int, _ title: String, done: Bool, current: Bool, summary: String?, @ViewBuilder content: () -> Content) -> some View {
        Section {
            HStack(spacing: 12) {
                Image(systemName: done ? "checkmark.circle.fill" : "\(n).circle\(current ? ".fill" : "")")
                    .font(.title2).foregroundStyle(done ? GB.green : current ? GB.ink : GB.text3)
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

    private func busy(_ text: String) -> some View {
        HStack(spacing: 10) {
            ProgressView()
            Text(text).foregroundStyle(GB.text2)
        }
    }
}
