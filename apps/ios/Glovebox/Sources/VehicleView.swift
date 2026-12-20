import SwiftUI

/// A car's overview, like the web's: its photo and rolling odometer, the quick actions, what's coming up, recent
/// history, the figures at a glance, pinned notes, and every kind of record one tap away.
struct VehicleView: View {
    let vehicleId: Int
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var presenter: Presenter
    @Environment(\.openURL) private var openURL

    var body: some View {
        let data = model.garage
        if let raw = data.vehicle(vehicleId) {
            let v = raw.today()
            let canAdd = v.canEdit && data.account.canEdit
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    hero(v)
                    VStack(alignment: .leading, spacing: 16) {
                        if canAdd { actions(v).reveal(0) }
                        if canAdd { ForEach(v.fillUps) { f in fillUpCard(f, v) } }
                        ForEach(v.recalls) { r in RecallCard(recall: r) }
                        comingUp(v, canLog: canAdd).reveal(1)
                        if !v.history.isEmpty { history(v, data).reveal(2) }
                        if data.full { glance(v, data).reveal(3) }
                        let pinned = v.notes.filter(\.pinned)
                        if !pinned.isEmpty { pinnedNotes(pinned, v).reveal(4) }
                        tiles(v, data).reveal(5)
                        Button { presenter.open(.web("/Vehicle/Index?vehicleId=\(v.id)")) } label: { Label("Open the full page", systemImage: "globe") }
                            .buttonStyle(QuietButtonStyle())
                    }
                    .padding(.horizontal, 16)
                }
                .padding(.bottom, 28)
            }
            .background(GB.bg)
            .ignoresSafeArea(edges: .top)
            .refreshable { await model.sync(force: true) }
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.hidden, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .primaryAction) {
                    Menu {
                        if canAdd { ForEach(addable(v), id: \.name) { k in Button { presenter.open(.edit(vehicleId: v.id, kind: k.name)) } label: { Label(k.add, systemImage: k.symbol) } } }
                        if v.canary && data.canaryOnServer {
                            Section {
                                Button { presenter.open(.web("/Canary/Handoff?vehicleId=\(v.id)")) } label: { Label("For the mechanic", systemImage: "wrench.and.screwdriver") }
                                Button { presenter.open(.web("/Canary/MileageLog?vehicleId=\(v.id)")) } label: { Label("Mileage log", systemImage: "book.closed") }
                            }
                        }
                        Button { presenter.open(.web("/Vehicle/Index?vehicleId=\(v.id)")) } label: { Label("Open the full page", systemImage: "globe") }
                    } label: { Image(systemName: "ellipsis").font(.body.weight(.semibold)).foregroundStyle(.white).frame(width: 34, height: 34).background(.black.opacity(0.45), in: Circle()) }
                }
            }
        } else {
            EmptyState(title: "This vehicle is no longer in your garage", text: "It may have been deleted or shared with someone else on the web.", symbol: "car.side")
        }
    }

    private func addable(_ v: GVehicle) -> [KindInfo] {
        Kinds.all.filter { k in (model.meta.kind(k.name)?.writable ?? false) && shown(k.name) }
    }

    /// The kinds switched on for this server (Settings > Vehicles on the web); all of them on a server that doesn't say.
    private func shown(_ kind: String) -> Bool {
        let sections = model.garage.account.sections
        return sections.isEmpty || sections.contains(kind) || kind == "reminder" && sections.contains("reminders")
    }

    // MARK: the top

    private func hero(_ v: GVehicle) -> some View {
        ZStack(alignment: .bottomLeading) {
            VehiclePhoto(image: v.image, iconSize: 80)
            LinearGradient(colors: [.black.opacity(0.45), .clear], startPoint: .top, endPoint: .init(x: 0.5, y: 0.35)).allowsHitTesting(false)
            PhotoShade(strong: true)
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 8) {
                    if v.year > 0 { Text(String(v.year)).font(.barlow(15, .semibold)).foregroundStyle(.white.opacity(0.8)) }
                    if !v.plateText.isEmpty { PlateBadge(text: v.plateText) }
                    if v.canary && model.garage.canaryOnServer { Pill(text: "CANary", onPhoto: true, lamp: false) }
                }
                Text(v.title).font(.display(34, relativeTo: .largeTitle)).foregroundStyle(.white).lineLimit(2).minimumScaleFactor(0.7)
                if v.odometer > 0 {
                    HStack(alignment: .bottom, spacing: 10) {
                        Odometer(value: v.odometer, unit: v.unit, size: .large, roll: true, onPhoto: true)
                        if let d = v.odometerDate, Due.parseDate(d) != nil {
                            Text("as of \(Due.shortDate(d))").font(.gbFootnote).foregroundStyle(.white.opacity(0.75)).padding(.bottom, 4)
                        }
                    }
                }
            }
            .padding(16)
        }
        .frame(maxWidth: .infinity)
        .frame(height: 330)
        .clipped()
    }

    private func actions(_ v: GVehicle) -> some View {
        HStack(spacing: 10) {
            if shown("fuel") && model.meta.kind("fuel")?.writable == true {
                Button { presenter.open(.edit(vehicleId: v.id, kind: "fuel")) } label: { Label(v.electric ? "Log a charge" : "Log fuel-up", systemImage: v.electric ? "bolt.car" : "fuelpump") }
                    .buttonStyle(InkButtonStyle())
            }
            Button { presenter.open(.edit(vehicleId: v.id, kind: "odometer")) } label: { Label("Odometer", systemImage: "gauge.with.dots.needle.33percent") }
                .buttonStyle(QuietButtonStyle())
            Menu {
                ForEach(addable(v), id: \.name) { k in Button { presenter.open(.edit(vehicleId: v.id, kind: k.name)) } label: { Label(k.add, systemImage: k.symbol) } }
            } label: {
                Image(systemName: "plus").font(.body.weight(.semibold)).foregroundStyle(GB.text).frame(width: 46, height: 46)
                    .background(GB.raised, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).strokeBorder(GB.lineStrong))
            }
            .accessibilityLabel("Add a record")
        }
        .labelStyle(.titleAndIcon)
    }

    private func fillUpCard(_ f: GFillUp, _ v: GVehicle) -> some View {
        HStack(alignment: .top, spacing: 12) {
            IconChip(symbol: "fuelpump")
            VStack(alignment: .leading, spacing: 3) {
                Text("Filled up on \(Due.shortDate(f.date))?").font(.gbHeadline)
                Text("CANary saw the tank go from \(f.from) % to \(f.to) %\(f.odometer.map { " at \(Due.distance($0, v.unit))" } ?? ""). There's no fuel record yet.")
                    .font(.gbFootnote).foregroundStyle(GB.text2)
            }
            Spacer(minLength: 4)
            Button("Add") {
                var p: [String: String] = ["odometer": String(f.odometer ?? v.odometer), "notes": "Fill-up noticed by CANary (\(f.from) % to \(f.to) %)"]
                if Due.parseDate(f.date) != nil { p["date"] = String(f.date.prefix(10)) }
                presenter.open(.edit(vehicleId: v.id, kind: "fuel", prefill: p))
            }
            .font(.gbSub).buttonStyle(.bordered).tint(GB.text)
        }
        .padding(14).card()
    }

    // MARK: what's due

    private func comingUp(_ v: GVehicle, canLog: Bool) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            BlockHead(title: "Coming up", action: shown("reminder") ? "All reminders" : nil) { presenter.push(.records(v.id, "reminder")) }
            if v.due.isEmpty {
                VStack(alignment: .leading, spacing: 6) {
                    Text("No reminders yet").font(.gbHeadline)
                    Text("Track oil changes, inspections and renewals so nothing sneaks up on you.").font(.gbFootnote).foregroundStyle(GB.text2)
                    if canLog {
                        Button { presenter.open(.edit(vehicleId: v.id, kind: "reminder")) } label: { Label("Add reminder", systemImage: "bell") }
                            .buttonStyle(QuietButtonStyle()).frame(maxWidth: 220).padding(.top, 4)
                    }
                }
                .padding(16).frame(maxWidth: .infinity, alignment: .leading).card()
            } else {
                VStack(spacing: 0) {
                    ForEach(Array(v.due.prefix(5).enumerated()), id: \.element.id) { i, d in
                        if i > 0 { Divider().overlay(GB.line) }
                        DueItemRow(due: d, vehicle: v, canLog: canLog)
                    }
                }
                .card()
                if v.due.count > 5 {
                    NavigationLink(value: Route.records(v.id, "reminder")) {
                        Text("\(v.due.count - 5) more").font(.gbSub).foregroundStyle(GB.text2)
                    }
                }
            }
        }
    }

    private func history(_ v: GVehicle, _ data: GarageData) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            BlockHead(title: "Recent history", action: "Service log") { presenter.push(.records(v.id, "service")) }
            VStack(spacing: 0) {
                ForEach(Array(v.history.enumerated()), id: \.element.id) { i, h in
                    if i > 0 { Divider().overlay(GB.line) }
                    NavigationLink(value: Route.record(v.id, h.kind, h.recordId)) {
                        HStack(spacing: 12) {
                            IconChip(symbol: Kinds.of(h.kind).symbol)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(h.description.isEmpty ? Kinds.of(h.kind).one : h.description).font(.gbSub).foregroundStyle(GB.text).lineLimit(2).multilineTextAlignment(.leading)
                                Text([Due.shortDate(h.date), h.odometer > 0 ? Due.distance(h.odometer, v.unit) : ""].filter { !$0.isEmpty }.joined(separator: " · "))
                                    .font(.gbFootnote).monospacedDigit().foregroundStyle(GB.text3)
                            }
                            Spacer(minLength: 6)
                            if h.files > 0 { Image(systemName: "paperclip").font(.footnote).foregroundStyle(GB.text3) }
                            if let c = h.cost, c != 0 { Text(data.money(c)).font(.gbSub).monospacedDigit().foregroundStyle(GB.text) }
                        }
                        .padding(.horizontal, 14).padding(.vertical, 11).contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
            }
            .card()
        }
    }

    private func glance(_ v: GVehicle, _ data: GarageData) -> some View {
        let s = v.stats
        var rows: [(String, String)] = []
        if !s.fuelEconomy.isEmpty { rows.append(("Fuel economy", "\(s.fuelEconomy) \(s.fuelEconomyUnit)")) }
        if let d = s.lastFuelDate, !d.isEmpty { rows.append(("Last fill-up", Due.shortDate(d))) }
        if v.dailyDistance > 0 { rows.append(("Usual pace", "\(Due.distance(Int((v.dailyDistance * 7).rounded()), v.unit)) a week")) }
        let year = data.money(s.costThisYear), total = data.money(s.costTotal)
        if !year.isEmpty { rows.append(("Spent this year", year)) }
        if !total.isEmpty { rows.append(("Spent in all", total)) }
        if let per = s.costPerDistance, per > 0, !data.account.hideCosts { rows.append(("Cost per \(v.unit)", data.money(per, decimals: 2))) }
        if s.openPlans > 0 { rows.append(("Open plans", String(s.openPlans))) }
        return Group {
            if !rows.isEmpty {
                VStack(alignment: .leading, spacing: 10) {
                    BlockHead(title: "At a glance")
                    VStack(spacing: 0) {
                        ForEach(Array(rows.enumerated()), id: \.offset) { i, r in
                            if i > 0 { Divider().overlay(GB.line) }
                            HStack(alignment: .firstTextBaseline) {
                                Text(r.0).font(.barlow(15, .medium)).foregroundStyle(GB.text2)
                                Spacer()
                                Text(r.1).font(.gbSub).monospacedDigit().foregroundStyle(GB.text)
                            }
                            .padding(.horizontal, 16).padding(.vertical, 11)
                        }
                    }
                    .card()
                }
            }
        }
    }

    private func pinnedNotes(_ notes: [GNote], _ v: GVehicle) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            BlockHead(title: "Pinned notes", action: "All notes") { presenter.push(.records(v.id, "note")) }
            ForEach(notes) { n in
                NavigationLink(value: Route.record(v.id, "note", n.id)) {
                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            Image(systemName: "pin.fill").font(.footnote).foregroundStyle(GB.amber)
                            Text(n.title.isEmpty ? "Note" : n.title).font(.gbHeadline).foregroundStyle(GB.text).lineLimit(2)
                            Spacer()
                            if !n.files.isEmpty { Image(systemName: "paperclip").font(.footnote).foregroundStyle(GB.text3) }
                        }
                        NotePreview(text: n.text, maxHeight: 110)
                    }
                    .padding(14).frame(maxWidth: .infinity, alignment: .leading).card()
                }
                .buttonStyle(PressStyle())
            }
        }
    }

    private func tiles(_ v: GVehicle, _ data: GarageData) -> some View {
        struct Tile: Identifiable { let id: String; let label: String; let symbol: String; let count: Int?; let route: Route }
        var list = Kinds.all.filter { shown($0.name) && model.meta.kind($0.name)?.visible != false }
            .map { k in Tile(id: k.name, label: k.many, symbol: k.symbol, count: data.full ? v.count(k.name) : nil, route: .records(v.id, k.name)) }
        list.append(Tile(id: "documents", label: "Documents", symbol: "folder", count: v.documentCount, route: .documents(v.id)))
        if v.canary && data.canaryOnServer { list.append(Tile(id: "canary", label: "CANary", symbol: "waveform.path.ecg", count: nil, route: .canary(v.id))) }
        return VStack(alignment: .leading, spacing: 10) {
            BlockHead(title: "Records")
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 100), spacing: 10)], spacing: 10) {
                ForEach(list) { t in
                    NavigationLink(value: t.route) {
                        VStack(spacing: 5) {
                            Image(systemName: t.symbol).font(.title3).foregroundStyle(GB.text2).frame(height: 26)
                            Text(t.label).font(.barlow(14, .semibold)).foregroundStyle(GB.text).lineLimit(1).minimumScaleFactor(0.8)
                            if let c = t.count { Text(String(c)).font(.gbFootnote).monospacedDigit().foregroundStyle(GB.text3) }
                        }
                        .padding(.vertical, 12).frame(maxWidth: .infinity, minHeight: 86).card(radius: 14)
                    }
                    .buttonStyle(PressStyle())
                }
            }
        }
    }
}

/// A reminder the way the web's overview shows it: its telltale, when it is due in words, the target, how far through
/// its interval it is, and a button that logs the work and moves it on.
struct DueItemRow: View {
    let due: GDue
    let vehicle: GVehicle
    let canLog: Bool
    @EnvironmentObject private var presenter: Presenter
    @EnvironmentObject private var model: AppModel
    @State private var showGoalLog = false
    @State private var message = ""

    var body: some View {
        let d = due, v = vehicle
        VStack(alignment: .leading, spacing: 7) {
            HStack(spacing: 8) {
                Pill(text: d.status.label, status: d.status)
                if d.recurring { Image(systemName: "arrow.triangle.2.circlepath").font(.footnote).foregroundStyle(GB.text3).accessibilityLabel("Repeats") }
                if d.muted { Image(systemName: "bell.slash").font(.footnote).foregroundStyle(GB.text3).accessibilityLabel("Notifications muted") }
                Spacer()
                if canLog {
                    Button {
                        if d.goalId.isEmpty {
                            presenter.open(.edit(vehicleId: v.id, kind: "service", prefill: ["description": d.description], reminderId: d.recurring ? d.id : 0))
                        } else {
                            showGoalLog = true
                        }
                    } label: { Label("Log it", systemImage: "checkmark").font(.barlow(14, .semibold)) }
                        .buttonStyle(.bordered).tint(GB.text).controlSize(.small)
                }
            }
            Text(d.description).font(.barlow(18, .semibold)).foregroundStyle(GB.text).fixedSize(horizontal: false, vertical: true)
            if !d.goalItems.isEmpty {
                Text(d.goalItems.map(\.description).joined(separator: " · ")).font(.gbFootnote).foregroundStyle(GB.text2)
            }
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                Text(Due.headline(d, unit: v.unit)).font(.gbSub).monospacedDigit().foregroundStyle(GB.status(d.status).text)
                let target = Due.target(d, unit: v.unit)
                if !target.isEmpty { Text("· \(target)").font(.gbFootnote).monospacedDigit().foregroundStyle(GB.text3) }
            }
            if let p = d.progress { Gauge(progress: p, status: d.status, mark: d.headsUpMark).padding(.top, 2) }
            if let pace = Due.pace(d) { Text(pace.prefix(1).uppercased() + pace.dropFirst()).font(.gbFootnote).foregroundStyle(GB.text3) }
            else if let h = Due.headsUp(d, unit: v.unit) { Text(h).font(.gbFootnote).foregroundStyle(GB.text3) }
        }
        .padding(.horizontal, 16).padding(.vertical, 14)
        .contentShape(Rectangle())
        .onTapGesture { presenter.push(.record(v.id, "reminder", d.id)) }
        .sheet(isPresented: $showGoalLog) {
            GoalLogSheet(due: d, vehicleId: v.id, message: $message) {
                showGoalLog = false
                Task { await model.sync() }
            }
            .environmentObject(model)
        }
    }
}

/// Completes a service goal: checklist for its lines, then /api/app/.../goals/{id}/done.
struct GoalLogSheet: View {
    let due: GDue
    let vehicleId: Int
    @Binding var message: String
    var onSaved: () -> Void
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var checked: [Int: Bool] = [:]
    @State private var failed: [Int: Bool] = [:]
    @State private var busy = false

    var body: some View {
        NavigationStack {
            Form {
                if due.goalItems.isEmpty {
                    Text("This logs the work and moves the reminder on to its next interval.")
                        .font(.gbBody).foregroundStyle(GB.text2)
                } else if due.goalKind.lowercased() == "inspection" {
                    ForEach(due.goalItems) { item in
                        HStack {
                            Text(item.description)
                            Spacer()
                            Picker("", selection: Binding(
                                get: { failed[item.reminderId] == true },
                                set: { failed[item.reminderId] = $0 }
                            )) {
                                Text("Pass").tag(false)
                                Text("Fail").tag(true)
                            }
                            .pickerStyle(.segmented)
                            .frame(maxWidth: 160)
                        }
                    }
                } else {
                    ForEach(due.goalItems) { item in
                        Toggle(item.description, isOn: Binding(
                            get: { checked[item.reminderId] ?? true },
                            set: { checked[item.reminderId] = $0 }
                        ))
                    }
                }
                if !message.isEmpty {
                    Text(message).font(.gbFootnote).foregroundStyle(GB.red)
                }
            }
            .navigationTitle(due.description)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(busy ? "Saving…" : "Save") { Task { await save() } }.disabled(busy)
                }
            }
            .onAppear {
                due.goalItems.forEach { checked[$0.reminderId] = true; failed[$0.reminderId] = false }
            }
        }
    }

    private func save() async {
        busy = true
        message = ""
        var done: [Int] = []
        var fail: [Int] = []
        if due.goalKind.lowercased() == "inspection" {
            for item in due.goalItems {
                if failed[item.reminderId] == true { fail.append(item.reminderId) } else { done.append(item.reminderId) }
            }
        } else {
            done = due.goalItems.filter { checked[$0.reminderId] ?? true }.map(\.reminderId)
        }
        let body: [String: Any] = [
            "goalId": due.goalId,
            "date": Due.iso(),
            "odometer": due.dueOdometer ?? 0,
            "cost": 0,
            "doneItemIds": done,
            "failedItemIds": fail
        ]
        do {
            let result = try await model.add("goal", vehicleId: vehicleId, body: body, attachments: [], reminderId: 0)
            message = ""
            busy = false
            onSaved()
            _ = result
        } catch {
            message = error.localizedDescription
            busy = false
        }
    }
}

/// A safety recall for the car's model and year.
struct RecallCard: View {
    let recall: GRecall
    @State private var open = false
    var body: some View {
        let r = recall
        VStack(alignment: .leading, spacing: 6) {
            Button { withAnimation(.easeInOut(duration: 0.2)) { open.toggle() } } label: {
                HStack(alignment: .top, spacing: 10) {
                    Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(GB.orange)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Recall: \(r.component)").font(.gbHeadline).foregroundStyle(GB.text).multilineTextAlignment(.leading)
                        Text([Due.shortDate(r.date), r.campaign, r.parkIt ? "park it until repaired" : ""].filter { !$0.isEmpty }.joined(separator: " · "))
                            .font(.gbFootnote).foregroundStyle(r.parkIt ? GB.redText : GB.text3)
                    }
                    Spacer()
                    Image(systemName: "chevron.down").rotationEffect(.degrees(open ? 180 : 0)).foregroundStyle(GB.text3)
                }
            }
            .buttonStyle(.plain)
            if open {
                Text(r.summary).font(.gbFootnote).foregroundStyle(GB.text)
                if !r.remedy.isEmpty { Text("Remedy: \(r.remedy)").font(.gbFootnote).foregroundStyle(GB.text) }
                Text("For this model and year; a dealer can tell from the VIN whether it was already done on this car.").font(.caption).foregroundStyle(GB.text3)
            }
        }
        .padding(14).background(GB.orangeSoft, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
    }
}
