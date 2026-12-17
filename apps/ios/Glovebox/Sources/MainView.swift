import SwiftUI

struct MainView: View {
    @EnvironmentObject private var settings: AppSettings
    @EnvironmentObject private var link: CanaryLink

    var body: some View {
        TabView {
            GarageView()
                .tabItem { Label("Garage", systemImage: "car.2") }
            if settings.canaryPeripheral != nil {
                NavigationStack { CanaryPagesView() }
                    .tabItem { Label("CANary", systemImage: "waveform.path.ecg") }
            }
            SettingsView()
                .tabItem { Label("Settings", systemImage: "gearshape") }
        }
    }
}

struct GarageView: View {
    @EnvironmentObject private var model: AppModel

    var body: some View {
        NavigationStack {
            List {
                if !model.outbox.isEmpty {
                    Section("Waiting to send") {
                        ForEach(model.outbox) { item in
                            VStack(alignment: .leading) {
                                Text(item.summary)
                                if let e = item.error { Text(e).font(.footnote).foregroundStyle(.red) }
                            }
                            .swipeActions { Button("Discard", role: .destructive) { model.discard(item) } }
                        }
                    }
                }
                ForEach(model.garage.vehicles) { v in
                    NavigationLink(value: v.id) { VehicleRow(vehicle: v) }
                }
                if model.garage.vehicles.isEmpty {
                    Text(model.syncing ? "Loading your garage…" : (model.lastError ?? "No vehicles yet.")).foregroundStyle(.secondary)
                }
            }
            .navigationTitle("Garage")
            .navigationDestination(for: Int.self) { id in VehicleView(vehicleId: id) }
            .refreshable { await model.sync(force: true) }
            .safeAreaInset(edge: .bottom) {
                if let e = model.lastError, !model.garage.vehicles.isEmpty {
                    Text(e).font(.footnote).padding(8).frame(maxWidth: .infinity).background(.bar)
                }
            }
        }
    }
}

struct VehicleRow: View {
    let vehicle: GVehicle

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(vehicle.name).font(.headline)
            if let top = vehicle.due.max(by: { $0.urgency < $1.urgency }), top.urgency != .notUrgent {
                Label("\(top.description): \(dueWords(top, unit: vehicle.odometerUnit))", systemImage: "exclamationmark.circle.fill")
                    .font(.subheadline).foregroundStyle(top.urgency >= .veryUrgent ? .red : .orange)
                if vehicle.pressing.count > 1 {
                    Text("and \(vehicle.pressing.count - 1) more").font(.footnote).foregroundStyle(.secondary)
                }
            } else {
                Text("Nothing due soon").font(.subheadline).foregroundStyle(.secondary)
            }
        }
        .padding(.vertical, 2)
    }
}
