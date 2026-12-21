import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

/// Adding or changing a record of any kind. The fields come from the server's own description of the kind
/// (/api/app/meta), so the form matches the web's. A new record is saved straight away when the server can be
/// reached and kept in the outbox when it can't; changing one needs the server. The Android app's EditScreen.kt
/// is the same form.
struct EditRecordView: View {
    let vehicleId: Int
    let kind: String
    var id = 0
    var prefill: [String: String] = [:]
    var reminderId = 0

    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var values: [String: String] = [:]
    @State private var extras: [String: String] = [:]
    @State private var tags = ""
    @State private var kept: [GFile] = []
    @State private var picked: [OutboxItem.Attachment] = []
    @State private var started = false
    @State private var tried = false
    @State private var busy = false
    @State private var problem: String?
    @State private var photoItems: [PhotosPickerItem] = []
    @State private var importing = false
    @State private var camera = false
    @State private var done: String?
    /// The goal lines ticked as done with the job being logged (0.9).
    @State private var ticked: Set<Int> = []

    private var editing: Bool { id > 0 }

    /// Logging a service goal's job (0.9): its lines, ticked when they're due with it, move on with it.
    private var job: GDue? {
        guard !editing, reminderId > 0, let v = model.garage.vehicle(vehicleId) else { return nil }
        return v.today().rows.first { $0.id == reminderId && $0.isGoalParent }
    }

    var body: some View {
        NavigationStack {
            Group {
                if let v = model.garage.vehicle(vehicleId), let k = model.meta.kind(kind) {
                    if editing && existing == nil {
                        EmptyState(title: "This record isn't on the phone", text: "Open it from its list first.", symbol: "tray")
                    } else {
                        form(v, k)
                    }
                } else {
                    EmptyState(title: "This can't be added from the app", text: "The server doesn't take \(Kinds.of(kind).many.lowercased()) from the app, or the vehicle is gone.", symbol: "nosign")
                }
            }
            .background(GB.bg)
            .navigationTitle(editing ? "Edit \(Kinds.of(kind).one.lowercased())" : Kinds.of(kind).add)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { discardPicked(); dismiss() }.disabled(busy) }
                ToolbarItem(placement: .confirmationAction) {
                    if busy { ProgressView() } else { Button("Save") { Task { await save() } }.font(.body.weight(.semibold)) }
                }
            }
        }
        .interactiveDismissDisabled(busy || !picked.isEmpty)
        .onAppear(perform: start)
        .overlay(alignment: .bottom) {
            if let done {
                Label(done, systemImage: "checkmark.circle.fill").font(.gbSub).foregroundStyle(GB.onInk).multilineTextAlignment(.center)
                    .padding(.horizontal, 16).padding(.vertical, 10).background(GB.ink, in: Capsule()).padding(30).transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
    }

    private var existing: Rec? { editing ? model.cachedRecords(vehicleId, kind)?.first { $0.id == id } : nil }

    private func start() {
        guard !started, let v = model.garage.vehicle(vehicleId), let k = model.meta.kind(kind) else { return }
        started = true
        if let r = existing {
            values = Self.values(of: r.json, k)
            tags = r.tags.joined(separator: " ")
            kept = r.files.filter { !$0.url.contains("::") }
            for (n, val) in r.extras { extras[n] = val }
        } else {
            values = Self.defaults(kind, v)
            for (key, val) in prefill where key != "tags" { values[key] = val }
            tags = prefill["tags"] ?? ""
            if let job { ticked = Set(job.goalLines.filter(\.dueWith).map(\.due.id)) }
        }
    }

    // MARK: the form

    private func form(_ v: GVehicle, _ k: MetaKind) -> some View {
        let fuel = fuelUnit(v, model.meta)
        let fields = Self.shown(k, v, values)
        return ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                if let problem { Notice(text: problem, symbol: "exclamationmark.circle", tone: .overdue) }
                if let job, !job.goalLines.isEmpty {
                    goalChecklist(job, v)
                } else if reminderId > 0 {
                    Notice(text: "Saving this also moves the reminder on to its next due date.", symbol: "arrow.triangle.2.circlepath", tone: .info)
                }
                ForEach(fields, id: \.name) { f in field(f, k, v, fuel) }
                if kind == "fuel", let cost = Numbers.parse(values["cost"] ?? ""), let amount = Numbers.parse(values["fuelConsumed"] ?? ""), amount > 0, cost > 0 {
                    let m = model.garage.money(cost / amount, decimals: 3)
                    if !m.isEmpty { Text("\(m) per \(fuel)").font(.gbFootnote).monospacedDigit().foregroundStyle(GB.text2) }
                }
                if !editing && ["fuel", "odometer"].contains(kind), let o = Numbers.whole(values["odometer"] ?? ""), o > 0, o < v.odometer {
                    Notice(text: "That's lower than the last reading, \(Due.distance(v.odometer, v.unit)).", symbol: "exclamationmark.triangle", tone: .soon)
                }
                if kind == "reminder" && tried && reminderNeeds {
                    Text(values["metric"] == "Odometer" ? "Say at what reading it is due." : values["metric"] == "Both" ? "Say both when and at what reading it is due." : "Say when it is due.")
                        .font(.gbFootnote).foregroundStyle(GB.redText)
                }
                ForEach(k.customFields, id: \.name) { c in
                    labeled(c.name + (c.required ? "" : " (optional)"), error: tried && c.required && (extras[c.name] ?? "").isEmpty ? "Needed" : nil) {
                        TextField("", text: Binding(get: { extras[c.name] ?? "" }, set: { extras[c.name] = $0 })).textFieldStyle(GBField())
                    }
                }
                if k.field("tags")?.readOnly == false {
                    labeled("Tags", hint: "Separate tags with spaces") {
                        TextField("oil warranty", text: $tags).textInputAutocapitalization(.never).autocorrectionDisabled().textFieldStyle(GBField())
                    }
                }
                if k.field("files")?.readOnly == false { attachments }
            }
            .padding(16)
        }
        .scrollDismissesKeyboard(.interactively)
    }

    @ViewBuilder private func field(_ f: MetaField, _ k: MetaKind, _ v: GVehicle, _ fuel: String) -> some View {
        let title = Self.label(kind, f.name, v, fuel) + (f.required || f.type == "boolean" ? "" : " (optional)")
        let err = tried ? bad(f) : nil
        let text = Binding(get: { values[f.name] ?? "" }, set: { values[f.name] = $0 })
        if !f.options.isEmpty {
            labeled(title) {
                Picker(title, selection: text) { ForEach(f.options, id: \.self) { Text(Self.optionLabel(f.name, $0)).tag($0) } }.pickerStyle(.segmented)
            }
        } else {
            switch f.type {
            case "boolean":
                Toggle(isOn: Binding(get: { values[f.name] == "true" }, set: { values[f.name] = $0 ? "true" : "false" })) { Text(title).font(.gbBody) }
                    .tint(GB.green).padding(.horizontal, 14).padding(.vertical, 10).card(radius: 12)
            case "date":
                labeled(title, error: err) {
                    HStack {
                        DatePicker(title, selection: Binding(get: { Due.date(values[f.name]) ?? Date() }, set: { values[f.name] = Due.iso($0) }), displayedComponents: .date)
                            .labelsHidden()
                        if !f.required && !(values[f.name] ?? "").isEmpty { Button("Clear") { values[f.name] = "" }.font(.gbFootnote) }
                        Spacer()
                    }
                }
            case "integer", "number":
                labeled(title, error: err) {
                    TextField("", text: text).keyboardType(f.type == "integer" ? .numberPad : .decimalPad).monospacedDigit().textFieldStyle(GBField())
                }
            default:
                if f.name == "notes" || f.name == "noteText" {
                    labeled(title, error: err) { MarkdownEditor(text: text) }
                } else if f.name == "description" && !editing && Self.suggesting.contains(kind) {
                    labeled(title, error: err) {
                        TextField("", text: text, axis: .vertical).lineLimit(1...4).textFieldStyle(GBField())
                        suggestionRow(v, text)
                    }
                } else {
                    labeled(title, error: err) { TextField("", text: text, axis: .vertical).lineLimit(1...4).textFieldStyle(GBField()) }
                }
            }
        }
    }

    /// The kinds whose description is the name of a job: the fields that suggest names.
    static let suggesting: Set<String> = ["service", "repair", "upgrade", "reminder", "plan"]

    /// What this car had done lately, then the shared list of service names (0.9). Free text still works.
    @ViewBuilder private func suggestionRow(_ v: GVehicle, _ text: Binding<String>) -> some View {
        let hints: [String] = Goals.suggestions(recent: v.recentDescriptions, catalog: model.garage.serviceNames, typed: text.wrappedValue)
        if !hints.isEmpty {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    ForEach(hints, id: \.self) { h in
                        Button { text.wrappedValue = h } label: {
                            Text(h).font(.gbSub).lineLimit(1).padding(.horizontal, 11).padding(.vertical, 6)
                                .background(GB.sunken, in: Capsule()).overlay(Capsule().stroke(GB.line, lineWidth: 1))
                        }
                        .buttonStyle(.plain).foregroundStyle(GB.text)
                    }
                }
            }
        }
    }

    /// The lines of a service goal being logged: ticked ones move on with the job, and the record's notes say
    /// which were done and which weren't. The web's checklist (glovebox.js) and the Android app's, the same words.
    private func goalChecklist(_ job: GDue, _ v: GVehicle) -> some View {
        let inspection: Bool = job.goalKind == "inspection"
        return VStack(alignment: .leading, spacing: 6) {
            Label(inspection ? "Inspection points" : "Done with it", systemImage: "checklist").font(.barlow(15, .semibold)).foregroundStyle(GB.text)
            ForEach(job.goalLines, id: \.due.id) { line in goalLineRow(line, v) }
            Text(inspection ? "Tick the points that passed. A point left unticked is noted as failed and stays due until it's fixed."
                            : "Ticked lines move on to their next interval with the job. Lines left unticked stay due.")
                .font(.gbFootnote).foregroundStyle(GB.text2)
        }
        .padding(14)
        .card(radius: 12)
    }

    private func goalLineRow(_ line: GoalLine, _ v: GVehicle) -> some View {
        let on: Bool = ticked.contains(line.due.id)
        let when: String = line.due.recurring ? Due.short(line.due, unit: v.unit) : "doesn't repeat"
        return Button {
            if on { ticked.remove(line.due.id) } else { ticked.insert(line.due.id) }
        } label: {
            HStack(alignment: .center, spacing: 10) {
                Image(systemName: on ? "checkmark.square.fill" : "square").font(.system(size: 22)).foregroundStyle(on ? GB.ink : GB.text3)
                VStack(alignment: .leading, spacing: 1) {
                    Text(line.due.description).font(.gbBody).foregroundStyle(GB.text)
                    Text(when).font(.gbFootnote).monospacedDigit().foregroundStyle(GB.text3)
                }
                Spacer(minLength: 0)
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(on ? .isSelected : [])
    }

    private func labeled<C: View>(_ title: String, hint: String? = nil, error: String? = nil, @ViewBuilder _ content: () -> C) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title).font(.barlow(14, .semibold)).foregroundStyle(GB.text2)
            content()
            if let error { Text(error).font(.gbFootnote).foregroundStyle(GB.redText) } else if let hint { Text(hint).font(.gbFootnote).foregroundStyle(GB.text3) }
        }
    }

    private var attachments: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Documents").font(.barlow(14, .semibold)).foregroundStyle(GB.text2)
            if !kept.isEmpty || !picked.isEmpty {
                VStack(spacing: 0) {
                    ForEach(kept) { f in
                        attachmentRow(f.title, symbol: fileSymbol(f)) { withAnimation { kept.removeAll { $0.url == f.url } } }
                    }
                    ForEach(picked, id: \.path) { a in
                        attachmentRow(a.name, symbol: "arrow.up.doc") {
                            try? FileManager.default.removeItem(atPath: a.path)
                            withAnimation { picked.removeAll { $0.path == a.path } }
                        }
                    }
                }
                .card(radius: 12)
            }
            HStack(spacing: 10) {
                PhotosPicker(selection: $photoItems, maxSelectionCount: 10, matching: .images) { Label("Photos", systemImage: "photo") }
                    .buttonStyle(QuietButtonStyle())
                if UIImagePickerController.isSourceTypeAvailable(.camera) {
                    Button { camera = true } label: { Label("Camera", systemImage: "camera") }.buttonStyle(QuietButtonStyle())
                }
                Button { importing = true } label: { Label("Files", systemImage: "folder") }.buttonStyle(QuietButtonStyle())
            }
            .labelStyle(.titleAndIcon)
            Text(editing ? "Changes need a connection." : "Picked files go up with the record, or later if you're offline.").font(.gbFootnote).foregroundStyle(GB.text3)
        }
        .onChange(of: photoItems) { _, items in
            guard !items.isEmpty else { return }
            photoItems = []
            Task { for (i, item) in items.enumerated() { await addPhoto(item, i) } }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.item], allowsMultipleSelection: true) { result in
            if case .success(let urls) = result { urls.forEach(addFile) }
        }
        .fullScreenCover(isPresented: $camera) {
            CameraView { image in
                camera = false
                guard let image, let data = image.jpegData(compressionQuality: 0.85) else { return }
                let name = "Photo \(Due.iso()).jpg"
                let target = model.newAttachment(name)
                if (try? data.write(to: target)) != nil { picked.append(.init(name: name, path: target.path)) }
            }
            .ignoresSafeArea()
        }
    }

    private func attachmentRow(_ name: String, symbol: String, remove: @escaping () -> Void) -> some View {
        HStack(spacing: 10) {
            Image(systemName: symbol).foregroundStyle(GB.text2).frame(width: 22)
            Text(name).font(.gbCallout).foregroundStyle(GB.text).lineLimit(1)
            Spacer()
            Button(action: remove) { Image(systemName: "xmark.circle.fill").foregroundStyle(GB.text3) }.buttonStyle(.plain).accessibilityLabel("Remove \(name)")
        }
        .padding(.horizontal, 12).padding(.vertical, 10)
    }

    private func addPhoto(_ item: PhotosPickerItem, _ index: Int) async {
        guard let data = try? await item.loadTransferable(type: Data.self) else { return }
        let ext = item.supportedContentTypes.first?.preferredFilenameExtension ?? "jpg"
        let name = "Photo \(Due.iso())\(index > 0 ? " \(index + 1)" : "").\(ext)"
        let target = model.newAttachment(name)
        if (try? data.write(to: target)) != nil { picked.append(.init(name: name, path: target.path)) }
    }

    private func addFile(_ url: URL) {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let name = url.lastPathComponent
        let target = model.newAttachment(name)
        if (try? FileManager.default.copyItem(at: url, to: target)) != nil { picked.append(.init(name: name, path: target.path)) }
    }

    private func discardPicked() {
        picked.forEach { try? FileManager.default.removeItem(atPath: $0.path) }
        picked = []
    }

    // MARK: checking and saving

    private func missing(_ f: MetaField) -> Bool { f.required && f.type != "boolean" && (values[f.name] ?? "").trimmingCharacters(in: .whitespaces).isEmpty }

    private func bad(_ f: MetaField) -> String? {
        let text = (values[f.name] ?? "").trimmingCharacters(in: .whitespaces)
        if text.isEmpty { return missing(f) ? "Needed" : nil }
        switch f.type {
        case "integer": return Numbers.whole(text) == nil ? "A whole number" : nil
        case "number": return Numbers.parse(text) == nil ? "A number, like 41.07" : nil
        case "date": return Due.parseDate(text) == nil ? "Pick a date" : nil
        default: return nil
        }
    }

    private var reminderNeeds: Bool {
        guard kind == "reminder" else { return false }
        let date = (values["dueDate"] ?? "").isEmpty, odo = (values["dueOdometer"] ?? "").isEmpty
        switch values["metric"] {
        case "Odometer": return odo
        case "Both": return odo || date
        default: return date
        }
    }

    private func body(_ k: MetaKind, _ v: GVehicle) -> [String: Any] {
        var b: [String: Any] = [:]
        for f in Self.shown(k, v, values) {
            let text = (values[f.name] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            if text.isEmpty { if editing && !f.required { b[f.name] = f.type == "text" ? "" : NSNull() }; continue }
            switch f.type {
            case "integer": b[f.name] = Numbers.whole(text) ?? 0
            case "number": b[f.name] = Numbers.parse(text) ?? 0
            case "boolean": b[f.name] = text == "true"
            default: b[f.name] = text
            }
        }
        if k.field("tags")?.readOnly == false {
            var seen = Set<String>()
            b["tags"] = tags.split(whereSeparator: { $0 == " " || $0 == "," }).map { $0.trimmingCharacters(in: CharacterSet(charactersIn: "# ")) }.filter { !$0.isEmpty && seen.insert($0).inserted }
        }
        if k.field("extraFields")?.readOnly == false && !k.customFields.isEmpty {
            b["extraFields"] = k.customFields.map { ["name": $0.name, "value": extras[$0.name] ?? "", "required": $0.required, "type": $0.type] as [String: Any] }
        }
        if editing && k.field("files")?.readOnly == false { b["files"] = kept.map { ["name": $0.name, "url": $0.url] } }
        return b
    }

    private func save() async {
        tried = true
        guard let v = model.garage.vehicle(vehicleId), let k = model.meta.kind(kind), !busy else { return }
        let fields = Self.shown(k, v, values)
        guard fields.allSatisfy({ bad($0) == nil }), !reminderNeeds, !k.customFields.contains(where: { $0.required && (extras[$0.name] ?? "").isEmpty }) else {
            problem = "Some fields need a look."
            return
        }
        busy = true
        problem = nil
        defer { busy = false }
        var record = body(k, v)
        var alsoDone: [Int] = []
        if let job, !job.goalLines.isEmpty {
            alsoDone = job.goalLines.filter { ticked.contains($0.due.id) && $0.due.recurring }.map(\.due.id)
            if k.field("notes")?.readOnly == false {
                let note = Goals.note(kind: job.goalKind, done: job.goalLines.filter { ticked.contains($0.due.id) }.map(\.due.description),
                                      notDone: job.goalLines.filter { $0.dueWith && !ticked.contains($0.due.id) }.map(\.due.description))
                record["notes"] = Goals.withNote(GarageParser.str(record["notes"]), note)
            }
        }
        do {
            let message: String
            if editing {
                if !picked.isEmpty {
                    let up = try await GloveboxClient().upload(picked.map { ($0.name, URL(fileURLWithPath: $0.path)) })
                    let added: [[String: Any]] = up.map { ["name": $0.name, "url": $0.url] }
                    record["files"] = ((record["files"] as? [[String: Any]]) ?? []) + added
                }
                try await GloveboxClient().updateRecord(vehicleId: vehicleId, kind: kind, id: id, body: record)
                discardPicked()
                model.changed()
                message = "Saved"
            } else {
                message = try await model.add(kind, vehicleId: vehicleId, body: record, attachments: picked, reminderId: reminderId, alsoDone: alsoDone)
                picked = []
            }
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            withAnimation(.snappy) { done = message }
            try? await Task.sleep(for: .milliseconds(message == "Saved" ? 550 : 1400))
            dismiss()
        } catch let e as GloveboxClient.HttpError {
            problem = e.code == 401 || e.code == 403 ? "This phone isn't allowed to change this vehicle. \(e.message)" : e.message
        } catch {
            problem = editing ? "The server couldn't be reached. Changes need a connection; try again when you're online." : error.localizedDescription
        }
    }

    // MARK: what the form shows

    /// Fields the form never shows: worked out by the server, set elsewhere, or handled on their own.
    private static let hidden: Set<String> = ["initialOdometer", "files", "extraFields", "tags"]

    static func shown(_ k: MetaKind, _ v: GVehicle, _ values: [String: String]) -> [MetaField] {
        k.editable.filter { f in
            !hidden.contains(f.name)
                && !((f.name == "startingSoc" || f.name == "endingSoc") && !v.electric)
                && !(k.name == "reminder" && f.name == "dueDate" && values["metric"] == "Odometer")
                && !(k.name == "reminder" && f.name == "dueOdometer" && values["metric"] == "Date")
        }
    }

    static func values(of json: [String: Any], _ k: MetaKind) -> [String: String] {
        var m: [String: String] = [:]
        for f in k.fields {
            guard let raw = json[f.name], !(raw is NSNull) else { continue }
            switch f.type {
            case "boolean": m[f.name] = GarageParser.bool(raw) ? "true" : "false"
            case "number": m[f.name] = Numbers.plain(GarageParser.dbl(raw))
            case "integer": m[f.name] = GarageParser.intOrNil(raw).map { String($0) } ?? ""
            case "date": m[f.name] = Due.parseDate(GarageParser.str(raw)) != nil ? String(GarageParser.str(raw).prefix(10)) : ""
            case "tags": m[f.name] = GarageParser.strings(raw).joined(separator: " ")
            default: m[f.name] = GarageParser.str(raw)
            }
        }
        return m
    }

    static func defaults(_ kind: String, _ v: GVehicle) -> [String: String] {
        let today = Due.iso()
        let odo = v.odometer > 0 ? String(v.odometer) : ""
        switch kind {
        case "fuel": return ["date": today, "isFillToFull": "true", "missedFuelUp": "false", "odometer": odo]
        case "odometer", "service", "repair", "upgrade", "inspection": return ["date": today, "odometer": odo]
        case "tax": return ["date": today]
        case "supply": return ["date": today, "partQuantity": "1"]
        case "note": return ["pinned": "false"]
        case "reminder": return ["metric": "Date", "dueDate": Due.iso(Calendar.current.date(byAdding: .month, value: 6, to: Date()) ?? Date())]
        case "plan": return ["type": "ServiceRecord", "priority": "Normal", "progress": "Backlog"]
        case "equipment": return ["isEquipped": "true"]
        default: return [:]
        }
    }

    static func label(_ kind: String, _ field: String, _ v: GVehicle, _ fuel: String) -> String {
        switch field {
        case "date": "Date"
        case "odometer": kind == "odometer" ? "Odometer reading" : "Odometer"
        case "description": kind == "note" ? "Title" : kind == "reminder" ? "What is due" : "Description"
        case "cost": "Cost"
        case "notes": "Notes"
        case "noteText": "Note"
        case "fuelConsumed": "Fuel (\(fuel))"
        case "isFillToFull": "Filled to full"
        case "missedFuelUp": "Missed logging the fill-up before this one"
        case "startingSoc": "Charge before (%)"
        case "endingSoc": "Charge after (%)"
        case "pinned": "Pin to the top"
        case "metric": "Due by"
        case "dueDate": "Due on"
        case "dueOdometer": "Due at (\(v.unit))"
        case "type": "Kind of work"
        case "priority": "Priority"
        case "progress": "Progress"
        case "partNumber": "Part number"
        case "partSupplier": "Supplier"
        case "partQuantity": "Quantity"
        case "isEquipped": "On the car now"
        default: field.prefix(1).uppercased() + field.dropFirst()
        }
    }

    static func optionLabel(_ field: String, _ option: String) -> String {
        switch (field, option) {
        case ("metric", "Odometer"): "Distance"
        case ("metric", "Both"): "Whichever first"
        case ("type", "ServiceRecord"): "Service"
        case ("type", "RepairRecord"): "Repair"
        case ("type", "UpgradeRecord"): "Upgrade"
        case ("progress", "Backlog"): "Planned"
        case ("progress", "InProgress"): "Doing"
        default: option
        }
    }
}

/// The web's text box.
struct GBField: TextFieldStyle {
    func _body(configuration: TextField<Self._Label>) -> some View {
        configuration.font(.gbBody).padding(.horizontal, 12).padding(.vertical, 11)
            .background(GB.surface, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).strokeBorder(GB.lineStrong))
    }
}

/// Notes are written in markdown and always shown as rich text: Write and Preview, with a few buttons for the marks
/// people forget.
struct MarkdownEditor: View {
    @Binding var text: String
    @State private var preview = false
    @StateObject private var editor = MarkdownTextController()

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Picker("", selection: $preview) { Text("Write").tag(false); Text("Preview").tag(true) }.pickerStyle(.segmented).frame(maxWidth: 220)
            if preview {
                Group {
                    if text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { Text("Nothing written yet.").font(.gbCallout).foregroundStyle(GB.text3) }
                    else { MarkdownText(source: text) }
                }
                .padding(14).frame(maxWidth: .infinity, minHeight: 140, alignment: .topLeading).card(radius: 12)
            } else {
                VStack(spacing: 0) {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 2) {
                            tool("bold", "Bold") { editor.wrap("**") }
                            tool("italic", "Italic") { editor.wrap("*") }
                            tool("textformat.size", "Heading") { editor.line("## ") }
                            tool("list.bullet", "List") { editor.line("- ") }
                            tool("checklist", "Checkbox") { editor.line("- [ ] ") }
                            tool("text.quote", "Quote") { editor.line("> ") }
                            tool("chevron.left.forwardslash.chevron.right", "Code") { editor.wrap("`") }
                            tool("link", "Link") { editor.link() }
                        }
                        .padding(.horizontal, 6).padding(.vertical, 4)
                    }
                    Divider().overlay(GB.line)
                    MarkdownTextView(text: $text, controller: editor).frame(minHeight: 160)
                }
                .background(GB.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).strokeBorder(GB.lineStrong))
                Text("Markdown works: **bold**, - lists, - [ ] checkboxes").font(.gbFootnote).foregroundStyle(GB.text3)
            }
        }
    }

    private func tool(_ symbol: String, _ label: String, _ action: @escaping () -> Void) -> some View {
        Button(action: action) { Image(systemName: symbol).font(.body).foregroundStyle(GB.text2).frame(width: 38, height: 34) }
            .buttonStyle(.plain).accessibilityLabel(label)
    }
}

/// Lets the toolbar work on the text view's selection.
@MainActor
final class MarkdownTextController: ObservableObject {
    weak var view: UITextView?
    var onChange: (String) -> Void = { _ in }

    func wrap(_ mark: String) {
        guard let v = view else { return }
        let r = v.selectedRange
        let ns = v.text as NSString
        let inner = r.length > 0 ? ns.substring(with: r) : ""
        replace(r, with: mark + inner + mark, select: NSRange(location: r.location + mark.count, length: (inner as NSString).length))
    }

    func line(_ prefix: String) {
        guard let v = view else { return }
        let ns = v.text as NSString
        let r = v.selectedRange
        let start = ns.lineRange(for: NSRange(location: r.location, length: 0)).location
        replace(NSRange(location: start, length: 0), with: prefix, select: NSRange(location: r.location + (prefix as NSString).length, length: r.length))
    }

    func link() {
        guard let v = view else { return }
        let r = v.selectedRange
        let ns = v.text as NSString
        let words = r.length > 0 ? ns.substring(with: r) : "link"
        let out = "[\(words)](https://)"
        replace(r, with: out, select: NSRange(location: r.location + (out as NSString).length - 1, length: 0))
    }

    private func replace(_ r: NSRange, with s: String, select: NSRange) {
        guard let v = view, r.location != NSNotFound, NSMaxRange(r) <= (v.text as NSString).length else { return }
        v.textStorage.replaceCharacters(in: r, with: s)
        v.selectedRange = select
        onChange(v.text)
        v.becomeFirstResponder()
    }
}

private struct MarkdownTextView: UIViewRepresentable {
    @Binding var text: String
    let controller: MarkdownTextController

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> UITextView {
        let v = UITextView()
        v.font = UIFont(name: "Barlow-Regular", size: 17).map { UIFontMetrics(forTextStyle: .body).scaledFont(for: $0) } ?? .preferredFont(forTextStyle: .body)
        v.adjustsFontForContentSizeCategory = true
        v.backgroundColor = .clear
        v.textContainerInset = UIEdgeInsets(top: 12, left: 8, bottom: 12, right: 8)
        v.isScrollEnabled = false
        v.text = text
        v.delegate = context.coordinator
        v.autocapitalizationType = .sentences
        controller.view = v
        controller.onChange = { context.coordinator.parent.text = $0 }
        return v
    }

    func updateUIView(_ v: UITextView, context: Context) {
        context.coordinator.parent = self
        if v.text != text { v.text = text }
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: UITextView, context: Context) -> CGSize? {
        let width = proposal.width ?? 320
        let size = uiView.sizeThatFits(CGSize(width: width, height: .greatestFiniteMagnitude))
        return CGSize(width: width, height: max(160, size.height))
    }

    final class Coordinator: NSObject, UITextViewDelegate {
        var parent: MarkdownTextView
        init(_ p: MarkdownTextView) { parent = p }
        func textViewDidChange(_ v: UITextView) { parent.text = v.text }
    }
}

/// The camera, for a photo of a receipt or the work.
struct CameraView: UIViewControllerRepresentable {
    let done: (UIImage?) -> Void
    func makeCoordinator() -> Coordinator { Coordinator(done) }
    func makeUIViewController(context: Context) -> UIImagePickerController {
        let p = UIImagePickerController()
        p.sourceType = .camera
        p.delegate = context.coordinator
        return p
    }
    func updateUIViewController(_ p: UIImagePickerController, context: Context) {}

    final class Coordinator: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate {
        let done: (UIImage?) -> Void
        init(_ done: @escaping (UIImage?) -> Void) { self.done = done }
        func imagePickerController(_ picker: UIImagePickerController, didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]) {
            done(info[.originalImage] as? UIImage)
        }
        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) { done(nil) }
    }
}
