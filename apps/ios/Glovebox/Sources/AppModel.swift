import BackgroundTasks
import Foundation

/// A record added while offline; it goes at the next sync. Nothing is dropped silently: one the
/// server refuses stays with the reason, for the person to see and discard.
struct OutboxItem: Codable, Identifiable {
    let id: Double
    let kind: String // odometer, fuel, service, note
    let vehicleId: Int
    let fields: [String: String]
    var error: String?

    var summary: String {
        switch kind {
        case "fuel": return "Fuel at \(fields["odometer"] ?? "")"
        case "service": return fields["description"] ?? "Service"
        case "note": return fields["description"] ?? "Note"
        default: return "Odometer \(fields["odometer"] ?? "")"
        }
    }
}

/// The garage as last synced, the outbox, and syncing. One for the app.
@MainActor
final class AppModel: ObservableObject {
    static let shared = AppModel()
    static let syncTask = "com.au12.glovebox.sync"

    @Published private(set) var garage = GarageData()
    @Published private(set) var outbox: [OutboxItem] = []
    @Published private(set) var lastSync: Date?
    @Published private(set) var lastError: String?
    @Published private(set) var syncing = false

    private init() {
        if let d = try? Data(contentsOf: Files.garage), let g = try? GarageParser.parse(d) {
            garage = g
            lastSync = (try? Files.garage.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate
        }
        if let d = try? Data(contentsOf: Files.outbox), let o = try? JSONDecoder().decode([OutboxItem].self, from: d) { outbox = o }
    }

    var settings: AppSettings { .shared }

    // MARK: outbox

    func queue(_ kind: String, vehicleId: Int, fields: [String: String]) {
        outbox.append(OutboxItem(id: Date().timeIntervalSince1970, kind: kind, vehicleId: vehicleId, fields: fields))
        saveOutbox()
    }

    func discard(_ item: OutboxItem) {
        outbox.removeAll { $0.id == item.id }
        saveOutbox()
    }

    private func saveOutbox() {
        if let d = try? JSONEncoder().encode(outbox) { try? d.write(to: Files.outbox, options: .atomic) }
    }

    private func send(_ item: OutboxItem, _ c: GloveboxClient) async throws {
        let f = item.fields
        let date: Date = {
            let p = DateFormatter()
            p.locale = Locale(identifier: "en_US_POSIX")
            p.dateFormat = "yyyy-MM-dd"
            return f["date"].flatMap(p.date(from:)) ?? Date()
        }()
        let odo = Int(f["odometer"] ?? "") ?? 0
        switch item.kind {
        case "fuel":
            try await c.addFuel(vehicleId: item.vehicleId, odometer: odo, fuel: Double(f["fuel"] ?? "") ?? 0, cost: Double(f["cost"] ?? "") ?? 0,
                                full: f["full"] != "false", notes: f["notes"] ?? "", date: date)
        case "service":
            try await c.addService(vehicleId: item.vehicleId, odometer: odo, description: f["description"] ?? "", cost: Double(f["cost"] ?? "") ?? 0,
                                   notes: f["notes"] ?? "", date: date)
        case "note":
            try await c.addNote(vehicleId: item.vehicleId, description: f["description"] ?? "Note", text: f["text"] ?? "", tags: f["tags"] ?? "")
        default:
            try await c.addOdometer(vehicleId: item.vehicleId, odometer: odo, notes: f["notes"] ?? "", tags: f["tags"] ?? "", date: date)
        }
    }

    // MARK: sync

    /// Outbox first, then the garage, the guide and the documents.
    func sync(force: Bool = false) async {
        guard settings.signedIn, !syncing else { return }
        syncing = true
        defer { syncing = false }
        let c = GloveboxClient()
        do {
            for item in outbox {
                do {
                    try await send(item, c)
                    outbox.removeAll { $0.id == item.id }
                } catch let e as GloveboxClient.HttpError where (400..<500).contains(e.code) && e.code != 401 && e.code != 403 {
                    if let i = outbox.firstIndex(where: { $0.id == item.id }) { outbox[i].error = e.message }
                }
                saveOutbox()
            }
            if let data = try await c.sync(version: force ? nil : garage.version) {
                let g = try GarageParser.parse(data)
                try data.write(to: Files.garage, options: .atomic)
                garage = g
            } else {
                try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: Files.garage.path)
            }
            lastSync = Date()
            lastError = nil
            if let guide = try? await c.guide() { try? guide.write(to: Files.guide, options: .atomic) }
            if settings.offlineDocs { await fetchDocuments(c) }
            CanaryLink.shared.connectIfPaired()
        } catch {
            lastError = error.localizedDescription
        }
    }

    private func fetchDocuments(_ c: GloveboxClient) async {
        let files = garage.vehicles.flatMap { v in v.notes.flatMap(\.files) + v.documents.flatMap(\.files) }
        var keep = Set<String>()
        for f in files {
            keep.insert(f.cacheName)
            let target = Files.documents.appendingPathComponent(f.cacheName)
            if FileManager.default.fileExists(atPath: target.path) { continue }
            try? await c.download(f.url, to: target)
        }
        // Files no longer on any record go.
        for name in (try? FileManager.default.contentsOfDirectory(atPath: Files.documents.path)) ?? [] where !keep.contains(name) {
            try? FileManager.default.removeItem(at: Files.documents.appendingPathComponent(name))
        }
    }

    func signedOut() {
        outbox = []
        saveOutbox()
        garage = GarageData()
        try? FileManager.default.removeItem(at: Files.garage)
        try? FileManager.default.removeItem(at: Files.documents)
        lastSync = nil
    }

    // MARK: background refresh, every few hours when iOS allows

    nonisolated static func registerBackground() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: syncTask, using: nil) { task in
            scheduleBackground()
            let work = Task { @MainActor in
                await AppModel.shared.sync()
                task.setTaskCompleted(success: AppModel.shared.lastError == nil)
            }
            task.expirationHandler = { work.cancel() }
        }
    }

    nonisolated static func scheduleBackground() {
        let r = BGAppRefreshTaskRequest(identifier: syncTask)
        r.earliestBeginDate = Date(timeIntervalSinceNow: 6 * 3600)
        try? BGTaskScheduler.shared.submit(r)
    }
}
