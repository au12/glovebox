import SwiftUI

/// Where the Garage tab can go.
enum Route: Hashable {
    case vehicle(Int)
    case records(Int, String)
    case record(Int, String, Int)
    case documents(Int)
    case canary(Int)
}

/// Sheets over everything: adding or changing a record, a document, a web page.
enum Sheet: Identifiable {
    case edit(vehicleId: Int, kind: String, id: Int = 0, prefill: [String: String] = [:], reminderId: Int = 0)
    case viewer(GFile)
    case web(String)
    /// Adding a car: one CANary found (its number), or any (0).
    case addCar(Int = 0)
    /// Connecting this phone to a car's CANary, by its own id.
    case connect(device: String, car: String)

    var id: String {
        switch self {
        case .edit(let v, let k, let i, _, let r): "edit-\(v)-\(k)-\(i)-\(r)"
        case .viewer(let f): "viewer-\(f.url)"
        case .web(let p): "web-\(p)"
        case .addCar(let c): "add-\(c)"
        case .connect(let d, _): "connect-\(d)"
        }
    }
}

/// Opens sheets from anywhere below the garage.
@MainActor
final class Presenter: ObservableObject {
    @Published var sheet: Sheet?
    @Published var path = NavigationPath()
    func open(_ s: Sheet) { sheet = s }
    func push(_ r: Route) { path.append(r) }

    /// A link tapped in a note: a file on the Glovebox server opens in the viewer, a page of it inside the app, anything else in Safari.
    func link(_ url: String, openURL: OpenURLAction) {
        if url.hasPrefix("/documents/") || url.hasPrefix("/images/") {
            sheet = .viewer(GFile(name: "", url: url))
        } else if url.hasPrefix("/") && !url.hasPrefix("//") {
            sheet = .web(url)
        } else if let u = URL(string: url) {
            openURL(u)
        }
    }

    func file(_ f: GFile, openURL: OpenURLAction) {
        if f.isLink { if let u = URL(string: f.url) { openURL(u) } } else { sheet = .viewer(f) }
    }
}

struct MainView: View {
    @EnvironmentObject private var settings: AppSettings
    @ObservedObject private var tabs = Tabs.shared
    @ObservedObject private var phone = PhoneCanary.shared
    @EnvironmentObject private var model: AppModel

    var body: some View {
        TabView(selection: $tabs.tab) {
            GarageTab()
                .tabItem { Label("Garage", systemImage: "car.2") }
                .tag(Tabs.Tab.garage)
            if settings.canary != nil || phone.enabled {
                NavigationStack { CanaryPagesView() }
                    .tabItem { Label("CANary", systemImage: "waveform.path.ecg") }
                    .tag(Tabs.Tab.canary)
            }
            SettingsView()
                .tabItem { Label("Settings", systemImage: "gearshape") }
                .tag(Tabs.Tab.settings)
        }
        .tint(GB.text)
    }
}

struct GarageTab: View {
    @EnvironmentObject private var model: AppModel
    @StateObject private var presenter = Presenter()

    var body: some View {
        NavigationStack(path: $presenter.path) {
            GarageView()
                .navigationDestination(for: Route.self) { route in
                    switch route {
                    case .vehicle(let id): VehicleView(vehicleId: id)
                    case .records(let v, let k): RecordsView(vehicleId: v, kind: k)
                    case .record(let v, let k, let id): RecordView(vehicleId: v, kind: k, id: id)
                    case .documents(let v): DocumentsView(vehicleId: v)
                    case .canary(let v): List { CanaryReportView(vehicleId: v) }.navigationTitle("CANary")
                    }
                }
        }
        .environmentObject(presenter)
        .sheet(item: $presenter.sheet) { sheet in
            switch sheet {
            case .edit(let v, let k, let id, let prefill, let r):
                EditRecordView(vehicleId: v, kind: k, id: id, prefill: prefill, reminderId: r).environmentObject(model)
            case .viewer(let f): DocumentViewer(file: f).environmentObject(model)
            case .web(let p): WebPageView(page: p)
            case .addCar(let c): AddCarView(newCar: c) { id in if model.garage.vehicle(id) != nil { presenter.push(.vehicle(id)) } }
            case .connect(let d, let car): ConnectView(device: d, car: car)
            }
        }
    }
}

/// Every car you can see, with what needs attention first: the same garage as on the web.
struct GarageView: View {
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var presenter: Presenter

    var body: some View {
        let data = model.garage.today()
        let all = data.vehicles.flatMap(\.due)
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 14) {
                HStack(spacing: 10) {
                    BrandMark().frame(width: 46, height: 33)
                    Text("Glovebox").font(.display(22))
                    Spacer()
                    Button { presenter.open(.web("/")) } label: { Image(systemName: "globe").font(.title3) }.accessibilityLabel("Open Glovebox on the web")
                }
                VStack(alignment: .leading, spacing: 6) {
                    Text("Garage").font(.display(38, relativeTo: .largeTitle))
                    tallies(all, vehicles: data.vehicles.count)
                }
                if let e = model.lastError {
                    Notice(text: "Offline copy\(model.lastSync.map { " from \($0.ago)" } ?? ""). \(e)", symbol: "icloud.slash")
                }
                if !model.outbox.isEmpty { outboxCard }
                if !data.full && !data.vehicles.isEmpty {
                    Notice(text: "This server runs Glovebox \(data.serverVersion.isEmpty ? "0.6 or earlier" : data.serverVersion). Update it to 0.7 for photos, every kind of record and the rest of this app.",
                           symbol: "arrow.down.app", tone: .info)
                }
                // a car CANary found: add it, or say which one it is (0.14)
                ForEach(data.newCars) { c in NewCarCard(car: c, data: data) { presenter.open(.addCar(c.id)) } }
                let attention = data.attention()
                if !attention.isEmpty { attentionCard(attention).reveal(0) }
                if data.vehicles.isEmpty {
                    if model.syncing { ProgressView("Loading your garage…").frame(maxWidth: .infinity).padding(.top, 30) }
                    else if canAdd(data) {
                        EmptyState(title: "Your garage is empty", text: "Add your car: its VIN fills in the rest.") {
                            Button { presenter.open(.addCar()) } label: { Label("Add a car", systemImage: "plus") }.buttonStyle(InkButtonStyle()).frame(maxWidth: 240)
                        }
                    } else {
                        EmptyState(title: "Your garage is empty", text: "Add a vehicle in Glovebox on the web, then pull down to refresh.") {
                            Button { presenter.open(.web("/")) } label: { Label("Open Glovebox", systemImage: "globe") }.buttonStyle(QuietButtonStyle()).frame(maxWidth: 240)
                        }
                    }
                }
                ForEach(Array(data.vehicles.enumerated()), id: \.element.id) { i, v in
                    NavigationLink(value: Route.vehicle(v.id)) { VehicleCard(vehicle: v) }.buttonStyle(PressStyle()).reveal(i + 1)
                }
                if !data.vehicles.isEmpty && canAdd(data) {
                    Button { presenter.open(.addCar()) } label: { Label("Add a car", systemImage: "plus") }.buttonStyle(QuietButtonStyle())
                }
            }
            .padding(.horizontal, 16).padding(.top, 8).padding(.bottom, 28)
        }
        .background(GB.bg)
        .refreshable { await model.sync(force: true) }
        .toolbar(.hidden, for: .navigationBar)
    }

    /// Cars are added in the app from Glovebox 0.14.
    private func canAdd(_ data: GarageData) -> Bool { data.canaryByVin && data.account.canEdit }

    @ViewBuilder private func tallies(_ all: [GDue], vehicles: Int) -> some View {
        let counts: [(DueStatus, Int, String)] = [(.overdue, all.filter { $0.status == .overdue }.count, "overdue"), (.urgent, all.filter { $0.status == .urgent }.count, "urgent"),
                                                   (.soon, all.filter { $0.status == .soon }.count, "due soon"), (.info, all.filter { $0.status == .info }.count, "coming up")]
        let shown = counts.filter { $0.1 > 0 }
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 14) { tallyItems(shown, vehicles); howMany(vehicles) }
            VStack(alignment: .leading, spacing: 4) { HStack(spacing: 14) { tallyItems(shown, vehicles) }; howMany(vehicles) }
            VStack(alignment: .leading, spacing: 4) { tallyItems(shown, vehicles); howMany(vehicles) }
        }
    }

    @ViewBuilder private func tallyItems(_ shown: [(DueStatus, Int, String)], _ vehicles: Int) -> some View {
        ForEach(Array(shown.enumerated()), id: \.offset) { _, s in
            HStack(spacing: 5) { Dot(status: s.0); Text("\(s.1) \(s.2)").font(.gbBody).foregroundStyle(GB.text2) }
        }
        if shown.isEmpty && vehicles > 0 { HStack(spacing: 5) { Dot(status: .ok); Text("Nothing needs attention right now").font(.gbBody).foregroundStyle(GB.text2) } }
    }

    @ViewBuilder private func howMany(_ vehicles: Int) -> some View {
        if vehicles > 0 { Text("\(vehicles) \(vehicles == 1 ? "vehicle" : "vehicles")").font(.gbBody).foregroundStyle(GB.text2) }
    }

    private var outboxCard: some View {
        let refused = model.outbox.filter { $0.error != nil }
        return VStack(alignment: .leading, spacing: 8) {
            Notice(text: refused.isEmpty
                   ? "\(model.outbox.count) \(model.outbox.count == 1 ? "record is" : "records are") saved on the phone and will go to the server when it can be reached."
                   : "\(refused.count) of \(model.outbox.count) saved \(model.outbox.count == 1 ? "record" : "records") couldn't be sent.",
                   symbol: "icloud.and.arrow.up", tone: refused.isEmpty ? nil : .urgent)
            ForEach(refused) { item in
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(item.summary).font(.gbSub)
                        Text(item.error ?? "").font(.gbFootnote).foregroundStyle(GB.redText)
                    }
                    Spacer()
                    Button("Discard", role: .destructive) { model.discard(item) }.font(.gbSub)
                }
                .padding(12).card(radius: 12)
            }
        }
    }

    private func attentionCard(_ items: [(vehicle: GVehicle, due: GDue)]) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text("Needs attention").font(.gbHeadline).padding(.horizontal, 16).padding(.top, 14).padding(.bottom, 6)
            ForEach(Array(items.enumerated()), id: \.offset) { i, item in
                if i > 0 { Divider().overlay(GB.line) }
                NavigationLink(value: Route.vehicle(item.vehicle.id)) {
                    HStack(spacing: 10) {
                        Dot(status: item.due.status, breathe: true)
                        VehiclePhoto(image: item.vehicle.image, iconSize: 18, maxPixels: 256).frame(width: 46, height: 34).clipShape(RoundedRectangle(cornerRadius: 7))
                        VStack(alignment: .leading, spacing: 1) {
                            Text(item.due.description).font(.gbSub).foregroundStyle(GB.text).lineLimit(2).multilineTextAlignment(.leading)
                            Text(item.vehicle.name).font(.gbFootnote).foregroundStyle(GB.text3).lineLimit(1)
                        }
                        Spacer(minLength: 8)
                        Text(Due.headline(item.due, unit: item.vehicle.unit)).font(.barlow(13, .semibold)).monospacedDigit()
                            .foregroundStyle(GB.status(item.due.status).text).multilineTextAlignment(.trailing)
                    }
                    .padding(.horizontal, 14).padding(.vertical, 10).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
        }
        .card()
    }
}

/// A car as the web's garage card shows it: photo with plate and odometer, then the two things due soonest.
struct VehicleCard: View {
    let vehicle: GVehicle

    var body: some View {
        let v = vehicle
        VStack(alignment: .leading, spacing: 0) {
            ZStack {
                VehiclePhoto(image: v.image)
                PhotoShade(strong: v.image != nil)
                VStack {
                    HStack {
                        if let f = flag { Pill(text: f.1, status: f.0, onPhoto: true) }
                        Spacer()
                        HereMark(vehicle: v)
                    }
                    Spacer()
                    HStack(alignment: .bottom) {
                        if !v.plateText.isEmpty { PlateBadge(text: v.plateText) }
                        Spacer()
                        if v.odometer > 0 { Odometer(value: v.odometer, unit: v.unit, size: .small, onPhoto: true) }
                    }
                }
                .padding(12)
            }
            // a car without a photo gets a lower frame, so two of them don't fill the screen with grey
            .aspectRatio(v.image != nil ? 16 / 9 : 16 / 6.5, contentMode: .fit)
            VStack(alignment: .leading, spacing: 2) {
                if v.year > 0 { Text(String(v.year)).font(.barlow(13, .semibold)).foregroundStyle(GB.text3) }
                Text(v.title).font(.display(23)).foregroundStyle(GB.text).lineLimit(1)
                Divider().overlay(GB.line).padding(.vertical, 9)
                let rows: [GDue] = v.rows
                if rows.isEmpty { Text("No reminders yet").font(.gbCallout).foregroundStyle(GB.text3) }
                ForEach(rows.prefix(2)) { d in DueLine(due: d, unit: v.unit) }
                if rows.count > 2 { Text("and \(rows.count - 2) more").font(.gbFootnote).foregroundStyle(GB.text3).padding(.top, 3) }
            }
            .padding(.horizontal, 16).padding(.top, 13).padding(.bottom, 15)
        }
        .card(radius: 22)
    }

    /// What the card's corner says, as on the web: the worst thing first.
    private var flag: (DueStatus, String)? {
        let due = vehicle.rows
        let overdue = due.filter { $0.status == .overdue }.count
        if overdue > 0 { return (.overdue, "\(overdue) overdue") }
        if due.contains(where: { $0.status == .urgent }) { return (.urgent, "Urgent") }
        if due.contains(where: { $0.status == .soon }) { return (.soon, "Due soon") }
        if due.contains(where: { $0.status == .info }) { return (.info, "Coming up") }
        return due.isEmpty ? nil : (.ok, "All good")
    }
}

/// The corner of a car's card: that this phone is in it right now, or that it has a CANary. On its own, so that only
/// this is drawn again while drives are being copied.
private struct HereMark: View {
    let vehicle: GVehicle
    @EnvironmentObject private var link: CanaryLink
    @EnvironmentObject private var carrier: Carrier
    @ObservedObject private var phone = PhoneCanary.shared

    var body: some View {
        let car = carNow()
        if car.here && car.id == vehicle.id { Pill(text: "You're in it", status: .ok, onPhoto: true) }
        else if vehicle.canary {
            Image(systemName: "waveform.path.ecg").font(.system(size: 13, weight: .semibold)).foregroundStyle(.white)
                .padding(.horizontal, 9).padding(.vertical, 6).background(Color(red: 0.04, green: 0.055, blue: 0.08).opacity(0.73), in: Capsule())
                .accessibilityLabel("CANary")
        }
    }
}

/// ● Registration ............ overdue by 2 weeks
struct DueLine: View {
    let due: GDue
    let unit: String
    var body: some View {
        HStack(spacing: 7) {
            Dot(status: due.status)
            Text(due.description).font(.gbSub).foregroundStyle(GB.text).lineLimit(1)
            // a service goal's job: how many lines ride along (0.9)
            if !due.nestedLines.isEmpty {
                Text("+\(due.nestedLines.count)").font(.barlow(12, .bold)).monospacedDigit().foregroundStyle(GB.text2)
                    .padding(.horizontal, 6).padding(.vertical, 1).background(GB.sunken, in: Capsule())
            }
            Spacer(minLength: 8)
            Text(Due.short(due, unit: unit)).font(.gbCallout).monospacedDigit().foregroundStyle(GB.text2).lineLimit(1)
        }
        .padding(.vertical, 3)
    }
}
