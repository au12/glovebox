import SwiftUI

/// Which CANary is in which car, for the screens: the list of the garage's devices, where one has been, and whose drives
/// those with this phone are. The same as the Android app's `ui/CanaryCars.kt`.

/// A device in one of the cars, as the list names it: by its car.
struct CarDevice: Identifiable {
    /// iOS's identifier for it; the list's own key for the dongle; empty for a CANary this phone isn't connected to yet.
    let key: String
    /// CANary's own id, for one to connect to.
    let device: String
    let car: String
    let what: String
    let color: Color
    var id: String { key.isEmpty ? device : key }
}

/// The CANarys of the garage's cars: those this phone is connected to, then those it isn't yet.
@MainActor
func carDevices() -> [CarDevice] {
    let s = AppSettings.shared, garage = AppModel.shared.garage, link = CanaryLink.shared
    let mine = s.canaries.map { p in
        let c = Carrier.shared.carried(p.device)
        let car = c.flatMap { $0.vehicleId > 0 ? $0.vehicleName : $0.newCarName } ?? ""
        let line = linkWords(link.states[p.id] ?? .off, garage)
        return CarDevice(key: p.id, device: p.device, car: car.isEmpty ? p.name : car, what: "CANary · \(line.text)", color: line.color)
    }
    let others = garage.vehicles.compactMap { v in
        unknownCanary(v).map { CarDevice(key: "", device: $0, car: v.name, what: "CANary · this phone isn't connected to it yet", color: GB.text3) }
    }
    return mine + others
}

/// The CANary in a car that this phone has never been connected to; nil when there is none, or it is connected.
@MainActor
func unknownCanary(_ v: GVehicle) -> String? {
    guard v.canEdit, let d = v.canaryDevice, !d.onPhone, !d.id.isEmpty, !AppSettings.shared.canaries.contains(where: { $0.device == d.id }) else { return nil }
    return d.id
}

/// What a CANary's link says in the list.
private func linkWords(_ l: LinkState, _ garage: GarageData) -> (text: String, color: Color) {
    switch l {
    case .ready: return ("connected", GB.green)
    case let .elsewhere(_, _, by, _): return ("\(garage.phoneWithCanary(by)) has it for this drive", GB.green)
    case .refused: return ("needs its code", GB.red)
    case .pairing: return ("signing in", GB.amber)
    case .failed(_, true): return ("needs a look", GB.red)
    default: return ("connects by itself in the car", GB.text3)
    }
}

/// A line that goes on after a name: small to begin with, unless it begins with a name itself.
func goingOn(_ line: String) -> String {
    ["Bluetooth", "CANary", "Glovebox"].contains { line.hasPrefix($0) } ? line : line.prefix(1).lowercased() + line.dropFirst()
}

/// "since Dec 12", "Sep 3 to Dec 12": when a CANary was in a car.
func stayDates(_ s: GStay, now: Date = Date()) -> String {
    let thisYear = Calendar.current.component(.year, from: now)
    func day(_ at: Int64) -> String {
        let d = Date(timeIntervalSince1970: Double(at)), base = Date.FormatStyle.dateTime.month(.abbreviated).day()
        return d.formatted(Calendar.current.component(.year, from: d) == thisYear ? base : base.year())
    }
    if s.to <= 0 { return "since \(day(s.from))" }
    let a = day(s.from), b = day(s.to)
    return a == b ? a : "\(a) to \(b)"
}

/// The row "Where it has been", and the page behind it.
struct StaysRow: View {
    let home: GCanaryHome

    var body: some View {
        NavigationLink { StaysView(home: home) } label: { LabeledContent("Where it has been") { Text(short) } }
    }

    private var short: String {
        if home.stays.count == 1, let now = home.stays.first, now.to <= 0 { return "Here \(stayDates(now))" }
        return "\(Set(home.stays.map(\.vehicleId)).count) cars"
    }
}

/// Every car a CANary was in, the newest first.
struct StaysView: View {
    let home: GCanaryHome

    var body: some View {
        List {
            Section {
                ForEach(Array(home.stays.enumerated()), id: \.offset) { _, s in
                    HStack(alignment: .firstTextBaseline, spacing: 12) {
                        Circle().fill(s.to <= 0 ? GB.green : GB.text3).frame(width: 9, height: 9)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(s.car.isEmpty ? "A car that isn't in the garage" : s.car).font(.gbSub)
                            Text([stayDates(s), s.said].filter { !$0.isEmpty }.joined(separator: ", ")).font(.gbFootnote).foregroundStyle(GB.text2)
                        }
                    }
                }
            } footer: {
                Text("Each drive is in Glovebox under the car it was made in, wherever CANary is now.")
            }
        }
        .navigationTitle("Where it has been")
        .navigationBarTitleDisplayMode(.inline)
        .scrollContentBackground(.hidden)
        .background(GB.bg)
    }
}

/// Whose drives those with this phone are: the name in the mileage log.
struct DriverRow: View {
    @EnvironmentObject private var model: AppModel
    @State private var asking = false
    @State private var name = ""
    @State private var problem: String?

    var body: some View {
        // not before a drive has come with this phone
        if let driver = model.garage.canaryPhones[Carrier.phone] {
            Button { name = driver; asking = true } label: {
                LabeledContent("Driver with this phone") { Text(driver.isEmpty ? "Not named yet" : driver).foregroundStyle(GB.text2) }
            }
            .tint(GB.text)
            .alert("Who drives with this phone?", isPresented: $asking) {
                TextField("Name", text: $name).textInputAutocapitalization(.words)
                Button("Save") { save() }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("The mileage log puts this name on every drive that had this phone along. One drive can still be changed in the log.")
            }
            if let problem { Text(problem).font(.gbFootnote).foregroundStyle(GB.redText) }
        }
    }

    private func save() {
        let now = String(name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(60))
        Task {
            do {
                let kept = try await GloveboxClient().namePhone(Carrier.phone, driver: now)
                AppModel.shared.setDriver(Carrier.phone, kept)
                problem = nil
                Task { await AppModel.shared.sync() }
            } catch { problem = whyNot(error) }
        }
    }
}

/// The car this phone is in, or was in last.
@MainActor
func carNow() -> CarNow {
    let s = AppSettings.shared, link = CanaryLink.shared, phone = PhoneCanary.shared
    return CarNow.of(garage: AppModel.shared.garage, carried: Carrier.shared.carried, link: link.state, shown: s.canary?.device,
                     dongleCar: s.vehicleId, hasDongle: s.dongle != nil, dongleDriving: phone.now.driving)
}
