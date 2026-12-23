import BackgroundTasks
import Foundation

/// The garage as last synced, the outbox, records and documents kept for offline use, and syncing. One for the app.
@MainActor
final class AppModel: ObservableObject {
    static let shared = AppModel()
    nonisolated static let syncTask = "com.au12.glovebox.sync"

    @Published private(set) var garage = GarageData()
    @Published private(set) var outbox: [OutboxItem] = []
    @Published private(set) var lastSync: Date?
    @Published private(set) var lastError: String?
    @Published private(set) var syncing = false
    /// Goes up when a record is added, changed or deleted, so open lists reload.
    @Published private(set) var recordsChanged = 0
    /// Goes up when a document or photo lands on the phone or goes.
    @Published private(set) var filesChanged = 0
    @Published private(set) var meta: Meta = .builtIn

    private init() {
        if let d = try? Data(contentsOf: Files.garage), let g = try? GarageParser.parse(d) {
            garage = g
            lastSync = (try? Files.garage.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate
        }
        if let d = try? Data(contentsOf: Files.outbox) { outbox = OutboxItem.parse(d) }
        if let d = try? Data(contentsOf: Files.meta), let m = try? Meta.parse(d) { meta = m }
    }

    var settings: AppSettings { .shared }

    // MARK: what was just saved, shown without waiting for the next sync

    private func amend(_ change: (inout [String: Any]) -> Void) {
        guard let d = try? Data(contentsOf: Files.garage), var root = Json.object(d) else { return }
        change(&root)
        root["version"] = "" // the next sync brings the server's own
        guard let out = try? JSONSerialization.data(withJSONObject: root), let g = try? GarageParser.parse(out) else { return }
        try? out.write(to: Files.garage, options: .atomic)
        garage = g
    }

    func setVin(_ vehicleId: Int, _ vin: String) {
        amend { root in
            root["vehicles"] = GarageParser.list(root["vehicles"]).map { v in
                var v = v
                if GarageParser.int(v["id"]) == vehicleId { v["vin"] = vin }
                return v
            }
        }
    }

    func setDriver(_ phone: String, _ driver: String) {
        amend { root in
            root["canaryPhones"] = GarageParser.list(root["canaryPhones"]).map { p in
                var p = p
                if GarageParser.str(p["phone"]) == phone { p["driver"] = driver }
                return p
            }
        }
    }

    // MARK: outbox

    func queue(_ kind: String, vehicleId: Int, body: [String: Any], attachments: [OutboxItem.Attachment] = [], reminderId: Int = 0, alsoDone: [Int] = []) {
        let id = max(Date().timeIntervalSince1970, (outbox.map(\.id).max() ?? 0) + 0.001)
        outbox.append(OutboxItem(id: id, kind: kind, vehicleId: vehicleId, body: body, attachments: attachments, reminderId: reminderId, alsoDone: alsoDone))
        saveOutbox()
    }

    func discard(_ item: OutboxItem) {
        item.attachments.forEach { try? FileManager.default.removeItem(atPath: $0.path) }
        outbox.removeAll { $0.id == item.id }
        saveOutbox()
    }

    private func saveOutbox() { try? OutboxItem.write(outbox).write(to: Files.outbox, options: .atomic) }

    /// Uploads the item's files, then stores the record, then moves its reminder (and a goal's lines done with it) on.
    func send(_ item: OutboxItem, _ c: GloveboxClient) async throws {
        var ready = item
        let present = item.attachments.filter { FileManager.default.fileExists(atPath: $0.path) }
        if !present.isEmpty {
            let stored = try await c.upload(present.map { ($0.name, URL(fileURLWithPath: $0.path)) })
            var files = (item.body["files"] as? [Any]) ?? []
            files += stored.map { ["name": $0.name, "url": $0.url] as [String: Any] }
            ready.body["files"] = files
            ready.attachments = []
            present.forEach { try? FileManager.default.removeItem(atPath: $0.path) }
            // what the server stored is written down before the record goes, so a retry doesn't send them twice
            if let i = outbox.firstIndex(where: { $0.id == item.id }) { outbox[i] = ready; saveOutbox() }
        } else {
            ready.attachments = []
        }
        try await c.addRecord(vehicleId: ready.vehicleId, kind: ready.kind, body: ready.body)
        var moved = Set<Int>()
        for reminderId in [ready.reminderId] + ready.alsoDone where reminderId > 0 && moved.insert(reminderId).inserted {
            // the record is in; a reminder deleted or changed meanwhile is no reason to keep it waiting
            try? await c.reminderDone(vehicleId: ready.vehicleId, id: reminderId, date: GarageParser.str(ready.body["date"]),
                                      odometer: GarageParser.intOrNil(ready.body["odometer"]))
        }
    }

    /// Saves a new record: straight to the server when it can be reached, into the outbox when it can't.
    /// Answers what happened, for the person to read; throws when the server refused it (so they can fix it).
    func add(_ kind: String, vehicleId: Int, body: [String: Any], attachments: [OutboxItem.Attachment], reminderId: Int, alsoDone: [Int] = []) async throws -> String {
        let item = OutboxItem(id: Date().timeIntervalSince1970, kind: kind, vehicleId: vehicleId, body: body, attachments: attachments, reminderId: reminderId, alsoDone: alsoDone)
        do {
            try await send(item, GloveboxClient())
            recordsChanged += 1
            Task { await sync() }
            return "Saved"
        } catch let e as GloveboxClient.HttpError where (400..<500).contains(e.code) && e.code != 408 && e.code != 429 {
            throw e
        } catch {
            queue(kind, vehicleId: vehicleId, body: body, attachments: attachments, reminderId: reminderId, alsoDone: alsoDone)
            return "Saved on the phone. It goes to the server when it can be reached."
        }
    }

    func changed() {
        recordsChanged += 1
        Task { await sync(force: true) }
    }

    /// Where a picked or photographed file waits until its record has gone up.
    func newAttachment(_ name: String) -> URL {
        Files.outboxFiles.appendingPathComponent("\(Int(Date().timeIntervalSince1970 * 1000))-\(DocumentNames.cacheName("/x/" + name))")
    }

    // MARK: records, kept for offline reading

    func cachedRecords(_ vehicleId: Int, _ kind: String) -> [Rec]? {
        (try? Data(contentsOf: Files.records(vehicleId, kind))).flatMap { try? Rec.list(kind, $0) }
    }

    func cachedAt(_ vehicleId: Int, _ kind: String) -> Date? {
        (try? Files.records(vehicleId, kind).resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate
    }

    func refreshRecords(_ vehicleId: Int, _ kind: String) async throws -> [Rec] {
        let data = try await GloveboxClient().records(vehicleId: vehicleId, kind: kind)
        let list = try Rec.list(kind, data)
        try? data.write(to: Files.records(vehicleId, kind), options: .atomic)
        return list
    }

    // MARK: documents and photos

    func localFile(_ f: GFile) -> URL { Files.documents.appendingPathComponent(f.cacheName) }
    func photoFile(_ image: String) -> URL { Files.photos.appendingPathComponent(DocumentNames.cacheName(image)) }

    /// A copy on the phone counts only if it passes the same check as a fresh download.
    nonisolated static func good(_ url: URL, _ path: String) -> Bool {
        guard let size = try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? Int, size > 0,
              let head = try? FileHandle(forReadingFrom: url).readData(ofLength: 1024) else { return false }
        return DocumentNames.plausible(head, size: size, url: path)
    }

    func has(_ f: GFile) -> Bool { !f.isLink && Self.good(localFile(f), f.url) }

    /// The document's copy on the phone, downloading it first when needed.
    func fetch(_ f: GFile) async throws -> URL {
        let target = localFile(f)
        if Self.good(target, f.url) { return target }
        try await GloveboxClient().download(f.url, to: target)
        filesChanged += 1
        return target
    }

    private var askedPhotos = Set<String>()

    /// A car's photo on the phone, downloaded once per run when it's missing.
    func photo(_ image: String) async -> URL? {
        let target = photoFile(image)
        if Self.good(target, image) { return target }
        guard settings.signedIn, askedPhotos.insert(image).inserted else { return nil }
        do { try await GloveboxClient().download(image, to: target); filesChanged += 1; return target } catch { return nil }
    }

    // MARK: sync

    /// Outbox first, then the garage, the records' description, the guide, photos and documents.
    func sync(force: Bool = false) async {
        guard settings.signedIn, !syncing else { return }
        syncing = true
        defer { syncing = false }
        let c = GloveboxClient()
        do {
            var sent = 0
            for item in outbox {
                do {
                    try await send(item, c)
                    outbox.removeAll { $0.id == item.id }
                    sent += 1
                } catch let e as GloveboxClient.HttpError where (400..<500).contains(e.code) && ![401, 403, 408, 429].contains(e.code) {
                    if let i = outbox.firstIndex(where: { $0.id == item.id }) { outbox[i].error = e.message }
                }
                saveOutbox()
            }
            if let data = try await c.sync(version: force ? nil : garage.version) {
                let g = try GarageParser.parse(data)
                try data.write(to: Files.garage, options: .atomic)
                garage = g
                recordsChanged += 1
                await Carrier.shared.settleAll() // a car added on the web, or a CANary put in another one there
            } else {
                try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: Files.garage.path)
                if sent > 0 { recordsChanged += 1 }
            }
            lastSync = Date()
            lastError = nil
            if let m = try? await c.meta(), let parsed = try? Meta.parse(m) { meta = parsed; try? m.write(to: Files.meta, options: .atomic) }
            if garage.canaryOnServer, let guide = try? await c.guide() { try? guide.write(to: Files.guide, options: .atomic) }
            prune()
            for image in Set(garage.vehicles.compactMap(\.image)) {
                let target = photoFile(image)
                if !Self.good(target, image) { if (try? await c.download(image, to: target)) != nil { filesChanged += 1 } }
            }
            if settings.offlineDocs { await fetchDocuments(c) }
            CanaryLink.shared.connectAll()
            if settings.dongle != nil { PhoneCanary.shared.refresh() }
        } catch {
            lastError = error.localizedDescription
        }
    }

    /// Deletes copies of documents and photos the garage no longer lists.
    private func prune() {
        let docs = Set(garage.vehicles.flatMap { v in v.notes.flatMap(\.files) + v.documents.flatMap(\.files) }.filter { !$0.isLink }.map(\.cacheName))
        let photos = Set(garage.vehicles.compactMap(\.image).map { DocumentNames.cacheName($0) })
        var removed = false
        for (dir, keep) in [(Files.documents, docs), (Files.photos, photos)] {
            for name in (try? FileManager.default.contentsOfDirectory(atPath: dir.path)) ?? [] where !keep.contains(name) {
                removed = (try? FileManager.default.removeItem(at: dir.appendingPathComponent(name))) != nil || removed
            }
        }
        if removed { filesChanged += 1 }
    }

    private func fetchDocuments(_ c: GloveboxClient) async {
        var failures = 0
        var seen = Set<String>()
        for f in garage.vehicles.flatMap({ v in v.notes.flatMap(\.files) + v.documents.flatMap(\.files) }) where !f.isLink && seen.insert(f.url).inserted {
            if has(f) { continue }
            do { try await c.download(f.url, to: localFile(f)); filesChanged += 1 } catch {
                // signed out, or no connection: the rest would fail the same way
                failures += 1
                if failures >= 3 { return }
            }
        }
    }

    func signedOut() {
        outbox = []
        saveOutbox()
        garage = GarageData()
        meta = .builtIn
        for u in [Files.garage, Files.documents, Files.photos, Files.recordsDir, Files.outboxFiles, Files.meta, Files.shared] { try? FileManager.default.removeItem(at: u) }
        askedPhotos = []
        lastSync = nil
        filesChanged += 1
    }

    // MARK: background refresh, every few hours when iOS allows

    nonisolated static func registerBackground() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: syncTask, using: nil) { task in
            scheduleBackground()
            let work = Task { @MainActor in
                await AppModel.shared.sync()
                await Carrier.shared.deliverAll()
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
