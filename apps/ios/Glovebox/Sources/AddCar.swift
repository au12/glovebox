import CoreBluetooth
import SwiftUI

/// Cars that CANary found, adding one, and connecting this phone to a car's CANary. The same as the Android app's
/// `ui/AddCar.kt`.

/// Asks the server for something and syncs, so the garage shows what came of it. Nil when it worked, else why not.
@MainActor
private func ask(_ what: (GloveboxClient) async throws -> Void) async -> String? {
    do { try await what(GloveboxClient()) } catch { return whyNot(error) }
    await AppModel.shared.sync(force: true)
    return nil
}

/// A car CANary is in that isn't in the garage yet: add it, say which one it is, or that it isn't yours. As on the web.
struct NewCarCard: View {
    let car: GNewCar
    let data: GarageData
    let onAdd: () -> Void
    @State private var picking = false
    @State private var refusing = false
    @State private var busy = false
    @State private var problem: String?

    private var editable: [GVehicle] { data.vehicles.filter(\.canEdit) }
    private var near: GVehicle? { editable.first { $0.id == car.nearId } }
    /// Those without a VIN first, then the nearest in age: the likeliest on top.
    private var others: [GVehicle] {
        func age(_ v: GVehicle) -> Int { car.year > 0 && v.year > 0 ? abs(v.year - car.year) : 99 }
        return editable.filter { $0.id != car.nearId }.sorted { a, b in a.vin.isEmpty != b.vin.isEmpty ? a.vin.isEmpty : age(a) < age(b) }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 9) {
            HStack(spacing: 14) {
                IconChip(symbol: "car", size: 40)
                Text("CANary is in a car that isn't in your garage").font(.gbSub)
            }
            Text(car.title).font(.display(23)).foregroundStyle(GB.text)
            if !car.details.isEmpty { Text(car.details).font(.gbFootnote).foregroundStyle(GB.text2) }
            if !car.vin.isEmpty { Text(car.vin).font(.custom("BarlowSemiCondensed-SemiBold", size: 16, relativeTo: .callout)).tracking(1.3).textSelection(.enabled) }
            Text(kept).font(.gbCallout).foregroundStyle(GB.text2)
            if let problem { Text(problem).font(.gbFootnote).foregroundStyle(GB.redText) }
            if refusing { refuse } else { choices }
        }
        .padding(16).frame(maxWidth: .infinity, alignment: .leading)
        .card(fill: GB.blueSoft)
        .disabled(busy)
        .confirmationDialog("Which one is it?", isPresented: $picking, titleVisibility: .visible) {
            ForEach(others) { v in Button(v.plateText.isEmpty ? v.name : "\(v.name), \(v.plateText)") { act { try await $0.claimCar(car.id, vehicleId: v.id) } } }
        } message: {
            Text("Its drives join that car, which gets the VIN.")
        }
    }

    private var kept: String {
        if let near { return "Its VIN is nearly that of your \(near.name), so it is probably that one, mistyped." }
        return car.drives == 1 ? "1 drive is kept for it." : car.drives > 0 ? "\(car.drives) drives are kept for it." : "Its drives are kept until you say what it is."
    }

    @ViewBuilder private var choices: some View {
        if let near {
            Button { act { try await $0.claimCar(car.id, vehicleId: near.id) } } label: { Label(busy ? "Just a moment…" : "Yes, correct the VIN", systemImage: "checkmark") }.buttonStyle(InkButtonStyle())
            Button(action: onAdd) { Label("No, add it", systemImage: "plus") }.buttonStyle(QuietButtonStyle())
        } else {
            Button(action: onAdd) { Label("Add it to the garage", systemImage: "plus") }.buttonStyle(InkButtonStyle())
        }
        HStack(spacing: 10) {
            if !others.isEmpty { Button("It's one of mine") { picking = true }.buttonStyle(QuietButtonStyle()) }
            Button { refusing = true } label: { Text("Not my car").font(.gbSub).foregroundStyle(GB.text2).frame(maxWidth: .infinity, minHeight: 46).contentShape(Rectangle()) }.buttonStyle(.plain)
        }
    }

    @ViewBuilder private var refuse: some View {
        Text(car.drives > 0 ? "Its drives are deleted, and nothing more is kept while CANary is in this car." : "Nothing is kept while CANary is in this car.").font(.gbCallout)
        HStack(spacing: 10) {
            Button { act { try await $0.dismissCar(car.id) } } label: {
                Text("Not my car").font(.gbSub).foregroundStyle(.white).frame(maxWidth: .infinity, minHeight: 46).background(GB.red, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            }
            .buttonStyle(.plain)
            Button("Keep it") { refusing = false }.buttonStyle(QuietButtonStyle())
        }
    }

    private func act(_ what: @escaping (GloveboxClient) async throws -> Void) {
        busy = true
        Task {
            problem = await ask(what)
            busy = false
        }
    }
}

/// Adding a car. Its VIN, typed or scanned, fills in the year, the make and the model; what someone typed themselves
/// stays. `newCar`: one CANary found, whose drives join it.
struct AddCarView: View {
    let newCar: Int
    /// The new car's number in Glovebox; 0 when it isn't known.
    let onAdded: (Int) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var found: GNewCar?
    @State private var vin = ""
    @State private var year = ""
    @State private var make = ""
    @State private var model = ""
    @State private var plate = ""
    @State private var fuel = "Gasoline"
    /// The fields the VIN filled in, so that another VIN may change them again.
    @State private var filled: Set<Field> = [.fuel]
    @State private var good: String?
    @State private var said: Vin.Said?
    @State private var busy = false
    @State private var tried = false
    @State private var started = false
    @State private var problem: String?

    private enum Field { case year, make, model, fuel }

    init(newCar: Int = 0, onAdded: @escaping (Int) -> Void) {
        self.newCar = newCar
        self.onAdded = onAdded
    }

    private var yearOk: Bool { Int(year).map { (1900...Calendar.current.component(.year, from: Date()) + 2).contains($0) } ?? false }
    private var valid: Bool {
        yearOk && !make.trimmed.isEmpty && !model.trimmed.isEmpty && (!plate.trimmed.isEmpty || vin.count >= 5 || found != nil) && !Vin.hasStray(vin)
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    if let problem { Notice(text: problem, symbol: "exclamationmark.circle", tone: .overdue) }
                    if let found, found.drives > 0 {
                        Notice(text: "Its \(found.drives == 1 ? "drive joins" : "\(found.drives) drives join") it as soon as it's added.", symbol: "waveform.path.ecg", tone: .info)
                    }
                    labeled("VIN") { VinField(vin: $vin, said: said, good: good) }
                    HStack(alignment: .top, spacing: 12) {
                        labeled("Year", missing: !yearOk) { TextField("", text: own($year, .year)).keyboardType(.numberPad).monospacedDigit().textFieldStyle(GBField()) }.frame(maxWidth: 110)
                        labeled("Make", missing: make.trimmed.isEmpty) { words(own($make, .make)) }
                    }
                    labeled("Model", missing: model.trimmed.isEmpty) { words(own($model, .model)) }
                    labeled(vin.isEmpty && found == nil ? "License plate" : "License plate (optional)", missing: plate.trimmed.isEmpty && vin.isEmpty && found == nil) {
                        TextField("", text: $plate).textInputAutocapitalization(.characters).autocorrectionDisabled().textFieldStyle(GBField())
                    }
                    labeled("Fuel") {
                        Picker("Fuel", selection: own($fuel, .fuel)) { ForEach(["Gasoline", "Diesel", "Electric"], id: \.self) { Text($0) } }.pickerStyle(.segmented)
                    }
                    Button { save() } label: { Label(busy ? "Adding…" : "Add to the garage", systemImage: "checkmark") }.buttonStyle(InkButtonStyle()).disabled(busy)
                    Text(tried && !valid ? "A car needs a year, a make, a model, and a license plate or VIN." : "A photo, tags and the rest are on its full page.")
                        .font(.gbFootnote).foregroundStyle(tried && !valid ? GB.redText : GB.text3)
                }
                .padding(16)
            }
            .scrollDismissesKeyboard(.interactively)
            .background(GB.bg)
            .navigationTitle("Add a car")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.disabled(busy) } }
            .onAppear(perform: start)
            .task(id: vin) { await look() }
        }
        .interactiveDismissDisabled(busy)
    }

    private func words(_ text: Binding<String>) -> some View {
        TextField("", text: text).textInputAutocapitalization(.words).autocorrectionDisabled().textFieldStyle(GBField())
    }

    /// As in the record form (EditRecordView).
    private func labeled<C: View>(_ title: String, missing: Bool = false, @ViewBuilder _ content: () -> C) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title).font(.barlow(14, .semibold)).foregroundStyle(GB.text2)
            content()
            if tried && missing { Text("Needed").font(.gbFootnote).foregroundStyle(GB.redText) }
        }
    }

    /// The field, typed in by hand from now on when somebody changes it.
    private func own(_ text: Binding<String>, _ f: Field) -> Binding<String> {
        Binding(get: { text.wrappedValue }, set: { now in
            guard now != text.wrappedValue else { return }
            text.wrappedValue = f == .year ? String(now.filter { $0.isASCII && $0.isNumber }.prefix(4)) : now
            filled.remove(f)
        })
    }

    private func start() {
        guard !started else { return }
        started = true
        guard let c = AppModel.shared.garage.newCars.first(where: { $0.id == newCar }) else { return }
        found = c
        vin = c.vin
        year = c.year > 0 ? String(c.year) : ""
        make = c.make
        model = c.model
        if !c.fuelType.isEmpty { fuel = c.fuelType }
        filled = [.year, .make, .model, .fuel]
    }

    /// What the VIN says about the car, once it is complete.
    private func look() async {
        good = nil
        // the car said this one itself: whatever its check digit is, it's right
        said = vin == found?.vin ? nil : Vin.whileTyping(vin)
        guard Vin.isFull(vin) else { return }
        try? await Task.sleep(nanoseconds: 300_000_000)
        guard !Task.isCancelled, let d = try? await GloveboxClient().vin(vin), !Task.isCancelled else { return }
        if let v = d["vehicle"] as? [String: Any] {
            said = Vin.Said(text: "\(Json.str(v["name"])) is in Glovebox with this VIN already.", warn: true)
            return
        }
        func fill(_ to: Binding<String>, _ f: Field, _ value: String) {
            guard !value.isEmpty, to.wrappedValue.isEmpty || filled.contains(f) else { return }
            to.wrappedValue = value
            filled.insert(f)
        }
        let y = Json.int(d["year"]), named = [y > 0 ? String(y) : "", Json.str(d["make"]), Json.str(d["model"])]
        fill($year, .year, named[0])
        fill($make, .make, named[1])
        fill($model, .model, named[2])
        if filled.contains(.fuel), !Json.str(d["fuelType"]).isEmpty { fuel = Json.str(d["fuelType"]) }
        let name = named.filter { !$0.isEmpty }.joined(separator: " "), more = Json.str(d["details"])
        if said == nil, !name.isEmpty { good = more.isEmpty ? name : "\(name): \(more)" }
    }

    private func save() {
        tried = true
        guard valid, !busy, let y = Int(year) else { return }
        var car: [String: Any] = ["year": y, "make": make.trimmed, "model": model.trimmed, "vin": vin, "licensePlate": plate.trimmed, "fuelType": fuel]
        if let found { car["newCar"] = found.id }
        let body = car
        busy = true
        Task {
            var id = 0
            problem = await ask { id = try await $0.addVehicle(body) }
            busy = false
            guard problem == nil else { return }
            dismiss()
            onAdded(id)
        }
    }
}

private extension String {
    var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
}

// MARK: - connecting this phone to a car's CANary

/// For a car whose CANary this phone isn't connected to yet: one tap, and it collects the drives when it is along.
struct ConnectCard: View {
    let vehicle: GVehicle
    let onConnect: () -> Void

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: "waveform.path.ecg").font(.title3).foregroundStyle(GB.blueText).padding(.top, 2)
            VStack(alignment: .leading, spacing: 3) {
                Text("Connect to the \(vehicle.title)").font(.gbHeadline)
                Text("It has a CANary. Connect this phone once, in that car, and it brings its drives to Glovebox whenever it's along.").font(.gbFootnote).foregroundStyle(GB.text2)
            }
            Spacer(minLength: 4)
            Button("Connect", action: onConnect).font(.gbSub).buttonStyle(.bordered).tint(GB.text)
        }
        .padding(14).card(fill: GB.blueSoft)
    }
}

/// Finds one of the garage's CANarys and pairs with it. Glovebox knows its name and its code, so there is nothing to
/// choose or to type.
struct ConnectView: View {
    /// CANary's own id, and the car it is in.
    let device: String
    let car: String
    @ObservedObject private var link = CanaryLink.shared
    @ObservedObject private var model = AppModel.shared
    @Environment(\.dismiss) private var dismiss
    @State private var tapped: String?

    /// The one this phone has just paired with; found by the name it calls itself, or tapped.
    private var mine: String? { tapped ?? AppSettings.shared.canaries.first { $0.device == device }?.id }
    private var state: LinkState { mine.flatMap { link.states[$0] } ?? .off }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    VStack(alignment: .leading, spacing: 10) {
                        IconChip(symbol: "waveform.path.ecg", size: 40)
                        Text(title).font(.gbHeadline)
                        Text(text).font(.gbCallout).foregroundStyle(GB.text2)
                    }
                    .padding(.vertical, 4)
                    actions
                }
                if case .refused = state { CodeSection().environmentObject(link) }
            }
            .scrollContentBackground(.hidden)
            .background(GB.bg)
            .navigationTitle("Connect this phone")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } } }
            .onAppear { link.scan(for: device) }
            .onDisappear { link.stopScan() }
            .onChange(of: link.found.count) { pairWithIt() }
        }
    }

    private func pairWithIt() {
        guard mine == nil, let p = link.found.first(where: { CanaryLink.isIt($0, device) }) else { return }
        tapped = p.identifier.uuidString
        link.pair(p)
    }

    private var title: String {
        switch state {
        case .ready: return "Connected"
        case .elsewhere: return "This phone is set up"
        case .refused: return "It wants its code"
        case .failed(_, true): return "That didn't work"
        default: return mine == nil ? "Looking for the \(car)'s CANary" : "Connecting"
        }
    }

    private var text: String {
        switch state {
        case .ready: return "It collects the \(car)'s drives whenever it is along, and connects by itself from now on."
        case let .elsewhere(_, _, by, _): return "It goes along from now on. \(model.garage.phoneWithCanary(by)) has CANary right now, and it talks to one phone at a time."
        case .refused: return "Glovebox doesn't have the code of this one."
        case let .failed(why, true): return why
        default:
            if !link.allowed { return "Glovebox isn't allowed to use Bluetooth. Allow it in the phone's Settings." }
            if link.started && !link.bluetoothOn { return "Bluetooth is off. Switch it on first." }
            return mine == nil ? "Sit in the \(car) with the ignition on. This takes a few seconds." : "The phone may ask to pair with CANary: tap Pair."
        }
    }

    @ViewBuilder private var actions: some View {
        switch state {
        case .ready: Button("Done") { dismiss() }
        case .elsewhere:
            Button("Done") { dismiss() }
            Button("Use this phone instead") { link.take() }
        case .refused: EmptyView()
        case .failed(_, true): Button("Try again") { link.retry(code: nil) }
        default:
            if !link.allowed { Button("Open the phone's Settings") { Fixer().fix(.permission) } }
            else if link.started && !link.bluetoothOn { Button("Switch it on") { link.askForBluetooth() } }
            else {
                HStack(spacing: 10) {
                    ProgressView()
                    Text(mine == nil ? "Looking…" : "Signing in…").foregroundStyle(GB.text2)
                }
                // one with another name: an older CANary, or one renamed by hand
                if mine == nil {
                    ForEach(link.found.filter { p in !AppSettings.shared.canaries.contains { $0.id == p.identifier.uuidString } }, id: \.identifier) { p in
                        Button { tapped = p.identifier.uuidString; link.pair(p) } label: { Label("It's \(p.name ?? "this CANary")", systemImage: "dot.radiowaves.left.and.right") }
                    }
                }
            }
        }
    }
}

/// Another phone has CANary for this drive. Nothing is wrong; but its owner may want it on this one.
struct ElsewhereSection: View {
    let who: String

    var body: some View {
        Section {
            HStack(alignment: .top, spacing: 14) {
                IconChip(symbol: "waveform.path.ecg", size: 40)
                VStack(alignment: .leading, spacing: 3) {
                    Text("\(who) has CANary for this drive").font(.gbHeadline)
                    Text("It talks to one phone at a time. That one collects the drives; this phone steps in when it has been gone for a minute.").font(.gbFootnote).foregroundStyle(GB.text2)
                }
            }
            .padding(.vertical, 4)
            Button("Use this phone instead") { CanaryLink.shared.take() }
        }
    }
}
