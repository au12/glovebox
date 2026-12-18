import SwiftUI

/// A car's records of one kind as last fetched, refreshed from the server while the screen is open.
@MainActor
final class RecordsLoader: ObservableObject {
    @Published var records: [Rec]?
    @Published var loading = true
    @Published var error: String?
    @Published var fetchedAt: Date?
    let vehicleId: Int
    let kind: String

    init(vehicleId: Int, kind: String) {
        self.vehicleId = vehicleId
        self.kind = kind
        records = AppModel.shared.cachedRecords(vehicleId, kind)
        fetchedAt = AppModel.shared.cachedAt(vehicleId, kind)
    }

    func load() async {
        loading = true
        defer { loading = false }
        do {
            records = try await AppModel.shared.refreshRecords(vehicleId, kind)
            error = nil
            fetchedAt = Date()
        } catch let e as GloveboxClient.HttpError where e.code == 404 {
            error = "This needs Glovebox 0.6 or later on the server."
        } catch {
            self.error = error.localizedDescription
        }
    }
}

/// Every record of one kind for a car: service, fuel, notes, reminders and the rest, newest first.
struct RecordsView: View {
    let vehicleId: Int
    let kind: String
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var presenter: Presenter
    @StateObject private var loader: RecordsLoader
    @State private var tag: String?

    init(vehicleId: Int, kind: String) {
        self.vehicleId = vehicleId
        self.kind = kind
        _loader = StateObject(wrappedValue: RecordsLoader(vehicleId: vehicleId, kind: kind))
    }

    var body: some View {
        let data = model.garage
        let info = Kinds.of(kind)
        if let v = data.vehicle(vehicleId) {
            let all = loader.records ?? []
            let tags = Array(Set(all.flatMap(\.tags))).sorted()
            let shown = tag.map { t in all.filter { $0.tags.contains(t) } } ?? all
            let canAdd = v.canEdit && data.account.canEdit && (model.meta.kind(kind)?.writable ?? false)
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 10) {
                    Text(summary(shown, v, data)).font(.gbCallout).monospacedDigit().foregroundStyle(GB.text2)
                    if let e = loader.error {
                        Notice(text: loader.records == nil ? e : "Offline copy\(loader.fetchedAt.map { " from \($0.ago)" } ?? ""). \(e)", symbol: "icloud.slash")
                    }
                    if !tags.isEmpty {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 8) {
                                ForEach(tags, id: \.self) { t in
                                    Button { withAnimation(.snappy) { tag = tag == t ? nil : t } } label: {
                                        Text(t).font(.barlow(14, .semibold)).padding(.horizontal, 12).padding(.vertical, 6)
                                            .foregroundStyle(tag == t ? GB.onInk : GB.text)
                                            .background(tag == t ? GB.ink : GB.raised, in: Capsule())
                                            .overlay(Capsule().strokeBorder(tag == t ? .clear : GB.lineStrong))
                                    }
                                    .buttonStyle(.plain)
                                }
                            }
                        }
                    }
                    content(shown, v, data, info)
                }
                .padding(.horizontal, 16).padding(.top, 6).padding(.bottom, 100)
            }
            .background(GB.bg)
            .navigationTitle(info.many)
            .refreshable { await loader.load() }
            .task(id: model.recordsChanged) { await loader.load() }
            .onChange(of: tags) { _, list in if let t = tag, !list.contains(t) { tag = nil } }
            .overlay(alignment: .bottomTrailing) {
                if canAdd {
                    Button { presenter.open(.edit(vehicleId: v.id, kind: kind)) } label: {
                        Label(info.add, systemImage: "plus").font(.barlow(16, .semibold)).foregroundStyle(GB.onInk)
                            .padding(.horizontal, 18).frame(height: 52).background(GB.ink, in: Capsule())
                            .shadow(color: .black.opacity(0.18), radius: 10, y: 4)
                    }
                    .padding(18)
                }
            }
        } else {
            EmptyState(title: "This vehicle is no longer in your garage", text: "", symbol: "car.side")
        }
    }

    @ViewBuilder private func content(_ shown: [Rec], _ v: GVehicle, _ data: GarageData, _ info: KindInfo) -> some View {
        if loader.records == nil && loader.loading {
            ProgressView().frame(maxWidth: .infinity).padding(.top, 30)
        } else if shown.isEmpty && loader.records != nil {
            EmptyState(title: tag.map { "Nothing tagged \($0)" } ?? "No \(info.many.lowercased()) yet", text: Self.emptyHint(kind), symbol: info.symbol)
        } else if kind == "reminder" {
            let due = shown.map { Due.live(GarageParser.due($0.json), odometer: v.odometer) }
                .sorted { a, b in a.sortKey != b.sortKey ? a.sortKey < b.sortKey : a.description < b.description }
            VStack(spacing: 0) {
                ForEach(Array(due.enumerated()), id: \.element.id) { i, d in
                    if i > 0 { Divider().overlay(GB.line) }
                    DueItemRow(due: d, vehicle: v, canLog: v.canEdit && data.account.canEdit)
                }
            }
            .card()
        } else if kind == "plan" {
            let groups = [("Backlog", "Planned"), ("InProgress", "Doing"), ("Testing", "Testing"), ("Done", "Done")]
            ForEach(Array(groups.enumerated()), id: \.offset) { _, g in
                let rows = shown.filter { $0.str("progress") == g.0 }
                if !rows.isEmpty {
                    Text("\(g.1) · \(rows.count)").font(.gbSub).foregroundStyle(GB.text2).padding(.top, 6)
                    rowList(rows, v, data)
                }
            }
            let other = shown.filter { r in !groups.contains { $0.0 == r.str("progress") } }
            if !other.isEmpty { rowList(other, v, data) }
        } else if kind == "note" {
            ForEach(shown.sorted { $0.bool("pinned") && !$1.bool("pinned") }) { r in
                NavigationLink(value: Route.record(vehicleId, kind, r.id)) {
                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            if r.bool("pinned") { Image(systemName: "pin.fill").font(.footnote).foregroundStyle(GB.amber) }
                            Text(r.title.isEmpty ? "Note" : r.title).font(.gbHeadline).foregroundStyle(GB.text).lineLimit(2).multilineTextAlignment(.leading)
                            Spacer()
                            if !r.files.isEmpty { Image(systemName: "paperclip").font(.footnote).foregroundStyle(GB.text3) }
                        }
                        NotePreview(text: r.str("noteText"), maxHeight: 120)
                        TagRow(tags: r.tags)
                    }
                    .padding(14).frame(maxWidth: .infinity, alignment: .leading).card()
                }
                .buttonStyle(PressStyle())
            }
        } else {
            rowList(shown, v, data)
        }
    }

    private func rowList(_ rows: [Rec], _ v: GVehicle, _ data: GarageData) -> some View {
        VStack(spacing: 0) {
            ForEach(Array(rows.enumerated()), id: \.element.id) { i, r in
                if i > 0 { Divider().overlay(GB.line) }
                NavigationLink(value: Route.record(vehicleId, kind, r.id)) { RecordRow(record: r, vehicle: v, data: data) }.buttonStyle(.plain)
            }
        }
        .card()
    }

    private func summary(_ shown: [Rec], _ v: GVehicle, _ data: GarageData) -> String {
        var parts = [v.name]
        if !shown.isEmpty { parts.append("\(shown.count) \(shown.count == 1 ? "record" : "records")") }
        let total = shown.reduce(0.0) { $0 + ($1.num("cost") ?? 0) }
        if total > 0 && kind != "plan" { let m = data.money(total); if !m.isEmpty { parts.append(m) } }
        if kind == "fuel" && !v.stats.fuelEconomy.isEmpty { parts.append("average \(v.stats.fuelEconomy) \(v.stats.fuelEconomyUnit)") }
        return parts.joined(separator: " · ")
    }

    static func emptyHint(_ kind: String) -> String {
        switch kind {
        case "reminder": "Track oil changes, inspections and renewals so nothing sneaks up on you."
        case "service", "repair", "upgrade": "Log the work done on this vehicle to build its history."
        case "fuel": "Log a fill-up to start tracking fuel economy and cost."
        case "odometer": "Readings added here, or sent from the car, show up in this list."
        case "note": "Tire sizes, paint codes, the things you look up twice a year."
        case "plan": "Work you mean to do, from an idea to done."
        case "supply": "Parts and fluids you keep for this vehicle."
        case "equipment": "Things that go on and off the vehicle, like winter wheels."
        case "inspection": "Inspections are filled in on the web for now."
        default: ""
        }
    }
}

struct TagRow: View {
    let tags: [String]
    var body: some View {
        if !tags.isEmpty {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 6) { ForEach(tags.prefix(12), id: \.self) { Pill(text: $0, lamp: false) } }
                ScrollView(.horizontal, showsIndicators: false) { HStack(spacing: 6) { ForEach(tags.prefix(12), id: \.self) { Pill(text: $0, lamp: false) } } }
            }
        }
    }
}

/// What fuel is counted in on this server: gallons where economy is in mpg, litres otherwise, kWh for an electric car.
func fuelUnit(_ v: GVehicle, _ meta: Meta) -> String {
    let unit = v.stats.fuelEconomyUnit.isEmpty ? meta.fuelEconomyUnit : v.stats.fuelEconomyUnit
    if v.electric { return "kWh" }
    if unit.lowercased().contains("mpg") { return "gal" }
    if unit.isEmpty { return v.odometerUnit == "km" ? "L" : "gal" }
    return "L"
}

/// One record in a list: its day, what it is, and the figure that matters for its kind.
struct RecordRow: View {
    let record: Rec
    let vehicle: GVehicle
    let data: GarageData
    @EnvironmentObject private var model: AppModel

    var body: some View {
        let r = record, v = vehicle
        let kind = Kinds.of(r.kind)
        let odometer = r.int("odometer").flatMap { $0 > 0 ? Due.distance($0, v.unit) : nil }
        let cost = data.money(r.num("cost").flatMap { $0 != 0 ? $0 : nil })
        var title = r.title.isEmpty ? kind.one : r.title
        var detail: [String] = []
        var figure = cost
        var pill: (String, DueStatus?)?
        switch r.kind {
        case "fuel":
            let amount = r.num("fuelConsumed").map { "\(Numbers.plain($0)) \(fuelUnit(v, model.meta))" } ?? ""
            title = [amount, cost].filter { !$0.isEmpty }.joined(separator: " · ")
            if title.isEmpty { title = "Fuel" }
            detail = [odometer, r.num("distance").flatMap { $0 > 0 ? "+" + Due.distance(Int($0), v.unit) : nil }, r.bool("isFillToFull") ? nil : "partial fill"].compactMap { $0 }
            figure = r.num("fuelEconomy").flatMap { $0 > 0 ? "\(Numbers.plain(($0 * 10).rounded() / 10)) \(v.stats.fuelEconomyUnit)" : nil } ?? ""
        case "odometer":
            title = odometer ?? "Odometer"
            detail = [r.num("distance").flatMap { $0 > 0 ? "+" + Due.distance(Int($0), v.unit) : nil }, r.str("notes").isEmpty ? nil : Markdown.plain(r.str("notes"), max: 60)].compactMap { $0 }
            figure = ""
        case "plan":
            detail = [r.str("type") == "RepairRecord" ? "Repair" : r.str("type") == "UpgradeRecord" ? "Upgrade" : "Service"]
            if r.str("priority") == "Critical" { pill = ("Critical", DueStatus.overdue) } else if r.str("priority") == "Low" { pill = ("Low", nil) }
        case "supply":
            detail = [r.num("partQuantity").map { "× \(Numbers.plain($0))" }, r.str("partNumber").isEmpty ? nil : r.str("partNumber"), r.str("partSupplier").isEmpty ? nil : r.str("partSupplier")].compactMap { $0 }
        case "equipment":
            detail = [Markdown.plain(r.str("notes"), max: 60)].filter { !$0.isEmpty }
            pill = r.bool("isEquipped") ? ("On the car", DueStatus.ok) : ("Stored", nil)
            figure = ""
        case "inspection":
            detail = [odometer].compactMap { $0 }
            pill = r.bool("failed") ? ("Failed", DueStatus.overdue) : ("Passed", DueStatus.ok)
        default:
            detail = [odometer, r.tags.isEmpty ? nil : r.tags.map { "#\($0)" }.joined(separator: " ")].compactMap { $0 }
        }
        return HStack(spacing: 12) {
            if !r.date.isEmpty {
                let md = Due.monthDay(r.date)
                VStack(alignment: .leading, spacing: 1) {
                    Text(md.0).font(.gbSub).monospacedDigit().foregroundStyle(GB.text).lineLimit(1)
                    Text(md.1).font(.gbFootnote).monospacedDigit().foregroundStyle(GB.text2)
                }
                .frame(width: 54, alignment: .leading)
            } else {
                IconChip(symbol: kind.symbol)
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.gbSub).monospacedDigit().foregroundStyle(GB.text).lineLimit(2).multilineTextAlignment(.leading)
                if !detail.isEmpty { Text(detail.joined(separator: " · ")).font(.gbFootnote).monospacedDigit().foregroundStyle(GB.text3).lineLimit(1) }
            }
            Spacer(minLength: 6)
            if !r.files.isEmpty { Image(systemName: "paperclip").font(.footnote).foregroundStyle(GB.text3).accessibilityLabel("\(r.files.count) attached") }
            if let pill { Pill(text: pill.0, status: pill.1, lamp: pill.1 != nil) }
            if !figure.isEmpty { Text(figure).font(.gbSub).monospacedDigit().foregroundStyle(GB.text).multilineTextAlignment(.trailing) }
        }
        .padding(.horizontal, 14).padding(.vertical, 11).contentShape(Rectangle())
    }
}

/// A record in full: its figures, its notes as rich text, its documents, and Edit and Delete where the phone may.
struct RecordView: View {
    let vehicleId: Int
    let kind: String
    let id: Int
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var presenter: Presenter
    @Environment(\.openURL) private var openURL
    @Environment(\.dismiss) private var dismiss
    @StateObject private var loader: RecordsLoader
    @State private var busy = false
    @State private var problem: String?
    @State private var confirmDelete = false

    init(vehicleId: Int, kind: String, id: Int) {
        self.vehicleId = vehicleId
        self.kind = kind
        self.id = id
        _loader = StateObject(wrappedValue: RecordsLoader(vehicleId: vehicleId, kind: kind))
    }

    var body: some View {
        let data = model.garage
        let info = Kinds.of(kind)
        Group {
            if let v = data.vehicle(vehicleId) {
                if let r = loader.records?.first(where: { $0.id == id }) {
                    content(r, v, data, info)
                } else if loader.loading {
                    ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
                } else {
                    EmptyState(title: loader.error != nil ? "Couldn't load this \(info.one.lowercased())" : "This \(info.one.lowercased()) is gone",
                               text: loader.error ?? "It may have been deleted on the web.", symbol: info.symbol)
                }
            } else {
                EmptyState(title: "This vehicle is no longer in your garage", text: "", symbol: "car.side")
            }
        }
        .background(GB.bg)
        .navigationTitle(info.one)
        .navigationBarTitleDisplayMode(.inline)
        .task(id: model.recordsChanged) { await loader.load() }
    }

    private func content(_ r: Rec, _ v: GVehicle, _ data: GarageData, _ info: KindInfo) -> some View {
        let writable = v.canEdit && data.account.canEdit && (model.meta.kind(kind)?.writable ?? false)
        let deletable = v.canDelete && data.account.canDelete
        return ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                VStack(alignment: .leading, spacing: 6) {
                    HStack(spacing: 8) {
                        IconChip(symbol: info.symbol, size: 28)
                        if kind == "reminder" { let d = Due.live(GarageParser.due(r.json), odometer: v.odometer); Pill(text: d.status.label, status: d.status) }
                        if r.bool("pinned") { Pill(text: "Pinned", status: .soon) }
                        if !r.date.isEmpty && kind != "reminder" { Text(Due.shortDate(r.date)).font(.gbCallout).monospacedDigit().foregroundStyle(GB.text2) }
                    }
                    Text(r.title.isEmpty ? (kind == "fuel" ? "Fill-up" : info.one) : r.title).font(.display(28)).foregroundStyle(GB.text)
                    TagRow(tags: r.tags)
                }
                if let problem { Notice(text: problem, symbol: "exclamationmark.circle", tone: .overdue) }
                if kind == "reminder" {
                    let d = Due.live(GarageParser.due(r.json), odometer: v.odometer)
                    DueItemRow(due: d, vehicle: v, canLog: writable).card()
                }
                let figs = figures(r, v, data)
                if !figs.isEmpty {
                    LazyVGrid(columns: [GridItem(.flexible(), spacing: 10), GridItem(.flexible(), spacing: 10)], spacing: 10) {
                        ForEach(Array(figs.enumerated()), id: \.offset) { _, f in
                            VStack(alignment: .leading, spacing: 3) {
                                Text(f.0).font(.gbFootnote).foregroundStyle(GB.text2)
                                Text(f.1).font(.display(22)).monospacedDigit().foregroundStyle(GB.text).lineLimit(1).minimumScaleFactor(0.6)
                            }
                            .padding(14).frame(maxWidth: .infinity, alignment: .leading).card(radius: 14)
                        }
                    }
                }
                let fs = facts(r, v)
                if !fs.isEmpty {
                    VStack(spacing: 0) {
                        ForEach(Array(fs.enumerated()), id: \.offset) { i, f in
                            if i > 0 { Divider().overlay(GB.line) }
                            HStack(alignment: .firstTextBaseline) {
                                Text(f.0).font(.barlow(15, .medium)).foregroundStyle(GB.text2)
                                Spacer(minLength: 12)
                                Text(f.1).font(.gbSub).foregroundStyle(GB.text).multilineTextAlignment(.trailing)
                            }
                            .padding(.horizontal, 16).padding(.vertical, 11)
                        }
                    }
                    .card()
                }
                let text = kind == "note" ? r.str("noteText") : r.str("notes")
                if !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    VStack(alignment: .leading, spacing: 8) {
                        if kind != "note" { Text("Notes").font(.gbHeadline) }
                        MarkdownText(source: text) { presenter.link($0, openURL: openURL) }
                    }
                    .padding(16).frame(maxWidth: .infinity, alignment: .leading).card()
                }
                if !r.files.isEmpty {
                    VStack(alignment: .leading, spacing: 10) {
                        BlockHead(title: "Documents")
                        VStack(spacing: 0) {
                            ForEach(Array(r.files.enumerated()), id: \.element.id) { i, f in
                                if i > 0 { Divider().overlay(GB.line) }
                                FileRow(file: f)
                            }
                        }
                        .card()
                    }
                }
                VStack(spacing: 10) {
                    HStack(spacing: 10) {
                        if writable {
                            Button { presenter.open(.edit(vehicleId: vehicleId, kind: kind, id: id)) } label: { Label("Edit", systemImage: "pencil") }.buttonStyle(InkButtonStyle())
                        }
                        if writable && kind == "note" {
                            Button { Task { await togglePin(r) } } label: { Label(r.bool("pinned") ? "Unpin" : "Pin", systemImage: r.bool("pinned") ? "pin.slash" : "pin") }
                                .buttonStyle(QuietButtonStyle())
                        }
                    }
                    .disabled(busy)
                    if deletable {
                        Button(role: .destructive) { confirmDelete = true } label: { Label("Delete", systemImage: "trash") }
                            .font(.gbSub).foregroundStyle(GB.redText).padding(.top, 4)
                            .confirmationDialog("Delete this \(Kinds.of(kind).one.lowercased())?", isPresented: $confirmDelete, titleVisibility: .visible) {
                                Button("Delete", role: .destructive) { Task { await delete() } }
                            } message: { Text("It is deleted on the server too, for everyone who shares this vehicle.") }
                    }
                    Button { presenter.open(.web("/Vehicle/Index?vehicleId=\(vehicleId)&tab=\(Kinds.webTab(kind))")) } label: { Label("Open on the web", systemImage: "globe") }
                        .font(.gbSub).foregroundStyle(GB.text2).padding(.top, 2)
                }
                .padding(.top, 4)
            }
            .padding(16)
        }
        .refreshable { await loader.load() }
    }

    private func figures(_ r: Rec, _ v: GVehicle, _ data: GarageData) -> [(String, String)] {
        var out: [(String, String)] = []
        if let o = r.int("odometer"), o > 0 { out.append(("Odometer", Due.distance(o, v.unit))) }
        if let c = r.num("cost"), c != 0 { let m = data.money(c); if !m.isEmpty { out.append(("Cost", m)) } }
        switch kind {
        case "fuel":
            if let f = r.num("fuelConsumed") { out.append(("Fuel", "\(Numbers.plain(f)) \(fuelUnit(v, model.meta))")) }
            if let e = r.num("fuelEconomy"), e > 0 { out.append(("Economy", "\(Numbers.plain((e * 10).rounded() / 10)) \(v.stats.fuelEconomyUnit)")) }
            if let u = r.num("unitCost"), u > 0 { let m = data.money(u, decimals: 3); if !m.isEmpty { out.append(("Per \(fuelUnit(v, model.meta))", m)) } }
            if let d = r.num("distance"), d > 0 { out.append(("Since last", Due.distance(Int(d), v.unit))) }
        case "odometer":
            if let d = r.num("distance"), d > 0 { out.append(("Travelled", Due.distance(Int(d), v.unit))) }
        case "supply":
            if let q = r.num("partQuantity") { out.append(("Quantity", Numbers.plain(q))) }
        default: break
        }
        return out
    }

    private func facts(_ r: Rec, _ v: GVehicle) -> [(String, String)] {
        var out: [(String, String)] = []
        switch kind {
        case "fuel":
            out.append(("Filled to full", r.bool("isFillToFull") ? "Yes" : "No"))
            if r.bool("missedFuelUp") { out.append(("Missed a fill-up before", "Yes")) }
            if v.electric {
                if let s = r.int("startingSoc") { out.append(("Charge before", "\(s) %")) }
                if let s = r.int("endingSoc") { out.append(("Charge after", "\(s) %")) }
            }
        case "plan":
            out.append(("Kind of work", r.str("type") == "RepairRecord" ? "Repair" : r.str("type") == "UpgradeRecord" ? "Upgrade" : "Service"))
            out.append(("Priority", r.str("priority")))
            out.append(("Progress", r.str("progress") == "Backlog" ? "Planned" : r.str("progress") == "InProgress" ? "Doing" : r.str("progress")))
            if !r.str("dateCreated").isEmpty { out.append(("Created", Due.shortDate(r.str("dateCreated")))) }
        case "supply":
            if !r.str("partNumber").isEmpty { out.append(("Part number", r.str("partNumber"))) }
            if !r.str("partSupplier").isEmpty { out.append(("Supplier", r.str("partSupplier"))) }
        case "equipment": out.append(("On the car now", r.bool("isEquipped") ? "Yes" : "No"))
        case "inspection": out.append(("Result", r.bool("failed") ? "Failed" : "Passed"))
        case "tax": if r.bool("isRecurring") { out.append(("Repeats", "Yes")) }
        case "odometer": if let i = r.int("initialOdometer"), i > 0 { out.append(("Reading before", Due.distance(i, v.unit))) }
        default: break
        }
        out += r.extras
        return out.filter { !$0.1.isEmpty }
    }

    private func togglePin(_ r: Rec) async {
        busy = true
        defer { busy = false }
        do {
            try await GloveboxClient().updateRecord(vehicleId: vehicleId, kind: kind, id: id, body: ["pinned": !r.bool("pinned")])
            problem = nil
            model.changed()
        } catch let e as GloveboxClient.HttpError { problem = e.message } catch { problem = "The server couldn't be reached. Try again when you're online." }
    }

    private func delete() async {
        busy = true
        defer { busy = false }
        do {
            try await GloveboxClient().deleteRecord(vehicleId: vehicleId, kind: kind, id: id)
            model.changed()
            dismiss()
        } catch let e as GloveboxClient.HttpError {
            problem = e.code == 403 ? "This phone's sign-in can't delete records. Delete it on the web." : e.message
        } catch { problem = "The server couldn't be reached. Try again when you're online." }
    }
}
