import QuickLook
import SwiftUI

struct VehicleView: View {
    let vehicleId: Int
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var settings: AppSettings
    @State private var tab = 0
    @State private var adding = false
    @State private var fillUp: GFillUp?
    @State private var preview: URL?
    @State private var webPage: String?

    private var vehicle: GVehicle? { model.garage.vehicle(vehicleId) }

    var body: some View {
        Group {
            if let v = vehicle {
                List {
                    Picker("", selection: $tab) {
                        Text("Due").tag(0)
                        Text("Notes").tag(1)
                        Text("Documents").tag(2)
                        if v.canary && model.garage.canaryOnServer { Text("CANary").tag(3) }
                    }
                    .pickerStyle(.segmented)
                    .listRowBackground(Color.clear)
                    switch tab {
                    case 1: notes(v)
                    case 2: documents(v)
                    case 3: CanaryReportView(vehicleId: v.id)
                    default: due(v)
                    }
                }
                .navigationTitle(v.name)
                .toolbar {
                    ToolbarItem(placement: .primaryAction) {
                        Menu {
                            if v.canEdit { Button { adding = true } label: { Label("Add a record", systemImage: "plus") } }
                            if v.canary && model.garage.canaryOnServer {
                                Button { webPage = "/Canary/Handoff?vehicleId=\(v.id)" } label: { Label("For the mechanic", systemImage: "wrench.and.screwdriver") }
                                Button { webPage = "/Canary/MileageLog?vehicleId=\(v.id)" } label: { Label("Mileage log", systemImage: "book.closed") }
                            }
                            Button { webPage = "/Vehicle/Index?vehicleId=\(v.id)" } label: { Label("Open the full page", systemImage: "globe") }
                        } label: { Image(systemName: "ellipsis.circle") }
                    }
                }
                .sheet(isPresented: $adding) { QuickAddView(vehicle: v) }
                .sheet(item: $fillUp) { f in QuickAddView(vehicle: v, fillUp: f) }
                .sheet(item: Binding(get: { webPage.map { WebPage(path: $0) } }, set: { webPage = $0?.path })) { WebPageView(page: $0.path) }
                .quickLookPreview($preview)
            } else {
                Text("This vehicle is no longer in your garage.").foregroundStyle(.secondary)
            }
        }
    }

    @ViewBuilder private func due(_ v: GVehicle) -> some View {
        if v.canEdit {
            ForEach(v.fillUps) { f in
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Filled up on \(f.date)?").font(.body.weight(.medium))
                        Text("CANary saw the tank go from \(f.from) % to \(f.to) %\(f.odometer.map { " at \($0) \(v.odometerUnit)" } ?? ""). No fuel record yet.")
                            .font(.footnote).foregroundStyle(.secondary)
                    }
                    Spacer()
                    Button("Add") { fillUp = f }.buttonStyle(.borderless)
                }
            }
        }
        ForEach(v.recalls) { r in
            DisclosureGroup {
                Text(r.summary).font(.footnote)
                if !r.remedy.isEmpty { Text("Remedy: \(r.remedy)").font(.footnote) }
                Text("For this model and year; a dealer can tell from the VIN whether it was already done on this car.").font(.caption).foregroundStyle(.secondary)
            } label: {
                VStack(alignment: .leading, spacing: 2) {
                    Label("Recall: \(r.component)", systemImage: "exclamationmark.triangle.fill").foregroundStyle(.orange)
                    Text("\(r.date) · \(r.campaign)\(r.parkIt ? " · park it until repaired" : "")").font(.caption).foregroundStyle(.secondary)
                }
            }
        }
        if v.due.isEmpty { Text("No reminders.").foregroundStyle(.secondary) }
        ForEach(v.due.sorted { $0.urgency > $1.urgency }) { d in
            VStack(alignment: .leading, spacing: 3) {
                HStack {
                    Circle().fill(color(d.urgency)).frame(width: 8, height: 8)
                    Text(d.description).font(.body.weight(.medium))
                }
                Text(dueWords(d, unit: v.odometerUnit)).font(.subheadline).foregroundStyle(.secondary)
                if !d.notes.isEmpty { Text(d.notes).font(.footnote).foregroundStyle(.secondary) }
            }
        }
    }

    @ViewBuilder private func notes(_ v: GVehicle) -> some View {
        if v.notes.isEmpty { Text("No notes.").foregroundStyle(.secondary) }
        ForEach(v.notes.sorted { $0.pinned && !$1.pinned }) { n in
            VStack(alignment: .leading, spacing: 4) {
                HStack {
                    if n.pinned { Image(systemName: "pin.fill").foregroundStyle(.orange) }
                    Text(n.title).font(.body.weight(.medium))
                }
                if !n.text.isEmpty { Text(n.text).font(.subheadline).foregroundStyle(.secondary) }
                ForEach(n.files) { f in fileButton(f) }
            }
        }
    }

    @ViewBuilder private func documents(_ v: GVehicle) -> some View {
        if v.documents.isEmpty { Text("No documents on this vehicle's records.").foregroundStyle(.secondary) }
        ForEach(v.documents) { d in
            VStack(alignment: .leading, spacing: 4) {
                Text(d.description.isEmpty ? d.kind.capitalized : d.description).font(.body.weight(.medium))
                Text("\(d.kind.capitalized) · \(d.date)").font(.footnote).foregroundStyle(.secondary)
                ForEach(d.files) { f in fileButton(f) }
            }
        }
    }

    private func fileButton(_ f: GFile) -> some View {
        Button {
            let target = Files.documents.appendingPathComponent(f.cacheName)
            if FileManager.default.fileExists(atPath: target.path) {
                preview = target
            } else {
                Task {
                    try? await GloveboxClient().download(f.url, to: target)
                    if FileManager.default.fileExists(atPath: target.path) { preview = target }
                }
            }
        } label: {
            Label(f.name.isEmpty ? "Document" : f.name, systemImage: "doc")
        }
        .buttonStyle(.borderless)
    }

    private func color(_ u: Urgency) -> Color {
        switch u {
        case .pastDue: return .red
        case .veryUrgent: return .orange
        case .urgent: return .yellow
        case .notUrgent: return .green
        }
    }
}

struct WebPage: Identifiable { let path: String; var id: String { path } }

struct QuickAddView: View {
    let vehicle: GVehicle
    var fillUp: GFillUp? = nil
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var model: AppModel
    @State private var kind = "fuel"
    @State private var odometer = ""
    @State private var fuel = ""
    @State private var cost = ""
    @State private var full = true
    @State private var description = ""
    @State private var notes = ""
    @State private var date = Date()

    var body: some View {
        NavigationStack {
            Form {
                Picker("Record", selection: $kind) {
                    Text("Fuel").tag("fuel")
                    Text("Odometer").tag("odometer")
                    Text("Service").tag("service")
                }
                .pickerStyle(.segmented)
                DatePicker("Date", selection: $date, displayedComponents: .date)
                TextField("Odometer (\(vehicle.odometerUnit))", text: $odometer).keyboardType(.numberPad)
                if kind == "fuel" {
                    TextField("Fuel", text: $fuel).keyboardType(.decimalPad)
                    TextField("Cost", text: $cost).keyboardType(.decimalPad)
                    Toggle("Filled to full", isOn: $full)
                }
                if kind == "service" {
                    TextField("What was done", text: $description)
                    TextField("Cost", text: $cost).keyboardType(.decimalPad)
                }
                TextField("Notes", text: $notes, axis: .vertical)
            }
            .navigationTitle("Add to \(vehicle.name)")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("Save", action: save).disabled(!valid) }
            }
            .onAppear {
                if let f = fillUp {
                    kind = "fuel"
                    if let o = f.odometer { odometer = String(o) } else if vehicle.odometer > 0 { odometer = String(vehicle.odometer) }
                    let p = DateFormatter()
                    p.locale = Locale(identifier: "en_US_POSIX")
                    p.dateFormat = "yyyy-MM-dd"
                    if let d = p.date(from: f.date) { date = d }
                    notes = "Fill-up noticed by CANary (\(f.from) % to \(f.to) %)"
                } else if vehicle.odometer > 0 {
                    odometer = String(vehicle.odometer)
                }
            }
        }
    }

    private var valid: Bool {
        guard Int(odometer) != nil else { return false }
        if kind == "fuel" { return Double(fuel.replacingOccurrences(of: ",", with: ".")) != nil }
        if kind == "service" { return !description.isEmpty }
        return true
    }

    private func save() {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd"
        var fields = ["date": f.string(from: date), "odometer": odometer, "notes": notes]
        switch kind {
        case "fuel":
            fields["fuel"] = fuel.replacingOccurrences(of: ",", with: ".")
            fields["cost"] = cost.replacingOccurrences(of: ",", with: ".")
            fields["full"] = full ? "true" : "false"
        case "service":
            fields["description"] = description
            fields["cost"] = cost.replacingOccurrences(of: ",", with: ".")
        default:
            fields["tags"] = "app"
        }
        // Through the outbox, so it is never lost offline; the sync sends it straight away.
        model.queue(kind, vehicleId: vehicle.id, fields: fields)
        Task { await model.sync() }
        dismiss()
    }
}
