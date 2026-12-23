import BackgroundTasks
import Foundation
import Network
import UIKit

/// The phone as a courier between the car and Glovebox: what `Courier` copied from CANary is delivered from here as
/// soon as there is internet, whether or not the car is near or the app is open. A round starts the moment something
/// new is on the phone. When the server can't be reached it starts again when the phone is back online, after a while,
/// and, with the app closed, when iOS next gives it time.
///
/// The same as the Android app's `canary/Carrier.kt`.
@MainActor
final class Carrier: ObservableObject {
    static let shared = Carrier()
    nonisolated static let task = "com.au12.glovebox.deliver"

    /// What CANary and the server call this phone.
    nonisolated static let phone: String = {
        var u = utsname()
        uname(&u)
        let machine = withUnsafeBytes(of: &u.machine) { String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self) } // "iPhone17,1"
        let model = String(machine.prefix { $0.isLetter })
        return LinkCodec.phoneName(model.hasPrefix("iP") ? model : "iPhone", key: AppSettings.shared.canaryKey())
    }()

    nonisolated let store: CourierStore
    @Published private(set) var carried: [Carried]
    @Published private(set) var delivery = Delivery()
    /// The phone has a way out to the internet, or at least to its own network.
    @Published private(set) var online = true

    private let path = NWPathMonitor()
    private var rounds: Task<Void, Never>?
    private var again = false
    private var waiting: Task<Void, Never>?
    private var failures = 0
    /// A drive someone else is sending: looked at again when the server said.
    private var aside: Task<Void, Never>?

    private init() {
        let s = CourierStore(Files.courier)
        store = s
        carried = s.all()
        s.onChange = { all in DispatchQueue.main.async { MainActor.assumeIsolated { Carrier.shared.carried = all } } }
        path.pathUpdateHandler = { p in MainActor.assumeIsolated { Carrier.shared.network(p.status == .satisfied) } }
        path.start(queue: .main)
    }

    private func network(_ up: Bool) {
        if up == online { return }
        online = up
        Trace.log("app", up ? "online" : "offline")
        if up && !store.all().isEmpty { arrived() }
    }

    func carried(_ device: String?) -> Carried? { device.flatMap { d in carried.first { $0.device == d } } }

    // MARK: rounds

    /// Something is on the phone to be delivered: start now.
    func arrived() {
        again = true
        waiting?.cancel()
        waiting = nil
        guard rounds == nil else { return }
        rounds = Task {
            while again {
                again = false
                await round()
            }
            rounds = nil
            lookAtAside()
        }
    }

    /// A drive someone else was sending is looked at again when the server said, not whenever something else comes up.
    private func lookAtAside() {
        let now = Date().timeIntervalSince1970
        aside?.cancel()
        aside = nil
        guard let next = store.all().flatMap(\.drives).filter({ $0.stage == .here && $0.retryAt > now }).map(\.retryAt).min(), next - now < 15 * 60 else { return }
        aside = Task {
            try? await Task.sleep(nanoseconds: UInt64((next - now + 0.5) * 1_000_000_000))
            if !Task.isCancelled { arrived() }
        }
    }

    /// The person asked, or what was in the way is gone: everything again, now.
    func retry() {
        failures = 0
        store.retryNow()
        arrived()
    }

    private func arrivedDrives() -> Int { store.all().reduce(0) { n, c in n + c.drives.filter { $0.stage == .delivered }.count } }

    private func round() async {
        guard !store.all().isEmpty else { return }
        guard AppSettings.shared.signedIn else {
            delivery = Delivery(blocked: .signedOut)
            return
        }
        for c in store.all() where c.vehicleId <= 0 { await settle(c.device) }
        let before = arrivedDrives()
        let client = GloveboxClient(), store = store
        let work = Task.detached {
            await Deliverer(store, client, phone: Carrier.phone, progress: { d in
                DispatchQueue.main.async {
                    MainActor.assumeIsolated {
                        Carrier.shared.delivery = d
                        if d.busy && d.sent >= d.size { CanaryLink.shared.poke() } // CANary can be told
                    }
                }
            }, news: { n in DispatchQueue.main.async { MainActor.assumeIsolated { CarAlerts.post(n) } } }).run()
        }
        let time = BackgroundTime("Drives to Glovebox") { work.cancel() }
        let result = await work.value
        time.end()
        let new = arrivedDrives() - before
        delivery = result
        if new > 0 {
            EventLog.log("CANary: \(new) drive\(new == 1 ? "" : "s") delivered to Glovebox")
            CanaryLink.shared.poke()
            Task { await AppModel.shared.sync() } // the odometer and what's due have changed
        }
        let left = store.all().contains { c in (c.checkinAt > 0 && !c.checkinDelivered) || c.drives.contains { $0.stage == .here } }
        if left && (result.blocked == .nothing || result.blocked == .offline) { later() } else { failures = 0 }
    }

    /// Tries again in a while, and leaves word with iOS for when the app is no longer running.
    private func later() {
        failures += 1
        let pause = min(600, 20 * Double(1 << min(failures - 1, 5)))
        waiting = Task {
            try? await Task.sleep(nanoseconds: UInt64(pause * 1_000_000_000))
            if !Task.isCancelled { arrived() }
        }
        let r = BGProcessingTaskRequest(identifier: Self.task)
        r.requiresNetworkConnectivity = true
        r.earliestBeginDate = Date(timeIntervalSinceNow: 60)
        do { try BGTaskScheduler.shared.submit(r) } catch { Trace.log("deliver", "iOS takes no background task: \(error.localizedDescription)") }
    }

    /// Everything there is, once; for iOS's background tasks.
    func deliverAll() async {
        arrived()
        await rounds?.value
    }

    nonisolated static func registerBackground() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: task, using: .main) { t in
            MainActor.assumeIsolated {
                let work = Task { @MainActor in
                    Trace.log("deliver", "iOS gave time in the background")
                    await Carrier.shared.deliverAll()
                    t.setTaskCompleted(success: Carrier.shared.delivery.blocked == .nothing)
                }
                t.expirationHandler = { work.cancel() }
            }
        }
    }

    // MARK: which car

    /// Finds out which car in Glovebox a CANary is in: by its VIN, and nothing beats that. From 0.14 the server settles
    /// it when it gets the check-in (`Deliverer`); until then, and between check-ins, the phone shows what its copy of the
    /// garage says. With an older server the phone has to know: by this device having been there before, by the VIN's
    /// maker and model year, or because there is only one car. Never a guess between two: then the person is asked. A car
    /// they picked themselves stays until CANary reads another VIN.
    func settle(_ device: String) async {
        guard let c = store.get(device) else { return }
        let garage = AppModel.shared.garage
        let cars = garage.vehicles
        let vin = c.vin.uppercased()
        if garage.canaryByVin {
            // unplugged since: it may be in another car than the one whose VIN it read last. What the person picked goes with the next check-in.
            if c.unsure || c.picked && c.vehicleId > 0 && !c.checkinDelivered { return }
            let listed = garage.canary(device).flatMap { !$0.unsure && (vin.utf8.count != 17 || $0.vin.uppercased() == vin) ? $0 : nil }
            let there = listed.flatMap { garage.vehicle($0.vehicleId) }
            if let v = garage.byVin(vin).flatMap({ $0.canEdit ? $0 : nil }) ?? there {
                if v.id == c.vehicleId { return }
                Trace.log("carrier", "\(device) is in car \(v.id), by Glovebox's list")
                return store.placed(device, vehicleId: v.id, name: v.name, how: there?.id == v.id && !c.how.isEmpty ? c.how : "vin")
            }
            // a car that isn't in the garage: what Glovebox calls it by now, or that someone said it isn't theirs
            guard let listed, listed.vehicleId <= 0, c.vehicleId <= 0 else { return }
            if let new = garage.newCars.first(where: { $0.id == listed.newCar }) {
                if new.id != c.newCar || new.name != c.newCarName { store.placed(device, vehicleId: 0, name: "", how: "new", newCar: new.id, newCarName: new.name) }
            } else if listed.newCar == 0, c.newCar != 0 {
                store.placed(device, vehicleId: 0, name: "", how: "not_mine")
            }
            return
        }
        if c.picked && c.vehicleId > 0 { return }
        var found: (id: Int, name: String)?
        if vin.count == 17 {
            found = cars.first { $0.canaryDevice?.vin.uppercased() == vin }.map { ($0.id, $0.name) }
            if found == nil { found = await CanarySetup.vehicleFor(vin: vin) }
        }
        if found == nil { found = cars.first { $0.canaryDevice?.id == device && (vin.count != 17 || ($0.canaryDevice?.vin ?? "").isEmpty) }.map { ($0.id, $0.name) } }
        if found == nil {
            if c.vehicleId > 0 { return }
            if let m = VinGuess.match(vin, cars.map { VinGuess.Car(id: $0.id, year: $0.year, make: $0.make) }) { found = cars.first { $0.id == m.id }.map { ($0.id, $0.name) } }
        }
        if found == nil, cars.count == 1 { found = (cars[0].id, cars[0].name) }
        guard let found else { return Trace.log("carrier", "which car \(device) is in isn't known: asking") }
        if found.id != c.vehicleId {
            Trace.log("carrier", "\(device) belongs to car \(found.id)")
            store.belongsTo(device, vehicleId: found.id, name: found.name, picked: false)
            arrived()
        }
    }

    /// The garage was just synced: a car added on the web, or a CANary put in another one there, shows on the phone too.
    func settleAll() async { for c in store.all() { await settle(c.device) } }

    /// The person says which car. The server hears it at once if it can: the car's VIN is that car's from then on, and the
    /// drives recorded with it move along. Answers with the server's reason when it doesn't agree.
    @discardableResult
    func choose(_ device: String, vehicleId: Int, name: String) async -> String? {
        store.belongsTo(device, vehicleId: vehicleId, name: name, picked: true)
        var why: String?
        if AppModel.shared.garage.canaryByVin {
            do {
                try await GloveboxClient().canaryPut(device, vehicleId: vehicleId)
                Trace.log("carrier", "\(device) put in car \(vehicleId) by hand")
                Task { await AppModel.shared.sync() }
            } catch let e as GloveboxClient.HttpError {
                Trace.log("carrier", "\(device) in car \(vehicleId): the server said \(e.code) \(e.message)")
                if e.code != 404 { why = e.message } // 404: it has never checked in, and the first check-in names this car
            } catch {
                Trace.log("carrier", "\(device) in car \(vehicleId): the server can't be reached; it goes with the check-in")
            }
        }
        retry()
        return why
    }

    // MARK: for a CANary from before 0.8

    /// Makes one of its uploads for it, only to this phone's own Glovebox. Anything else is answered as a failure, so
    /// CANary keeps the drive and tries again later.
    nonisolated static func relay(_ r: LinkCodec.HttpRequest) async -> Data {
        let base = Links.normalise(AppSettings.shared.server)
        guard ["GET", "POST", "PUT"].contains(r.method), let path = LinkCodec.pathOn(r.url, base: base) else {
            EventLog.log("CANary: refused to send to \(URL(string: r.url)?.host ?? "?") (not this phone's Glovebox)")
            return LinkCodec.httpReply(status: 0, serverTime: 0, location: "", body: Data())
        }
        let time = await BackgroundTime("CANary upload")
        let client = GloveboxClient(base: base, token: r.apiKey)
        let type = r.contentType.isEmpty ? nil : r.contentType
        var a = await client.send(r.method, path, contentType: type, body: r.body)
        let until = Date().addingTimeInterval(15)
        while a.status == 0 && Date() < until {
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            a = await client.send(r.method, path, contentType: type, body: r.body)
        }
        await time.end()
        return LinkCodec.httpReply(status: a.status, serverTime: Int64(Date().timeIntervalSince1970), location: "", body: Data(a.body.prefix(LinkCodec.maxMessage - 512)))
    }
}

/// Keeps the app running for a moment (about half a minute) after it has gone into the background.
@MainActor
final class BackgroundTime {
    private var id = UIBackgroundTaskIdentifier.invalid

    init(_ name: String, over: @escaping () -> Void = {}) {
        id = UIApplication.shared.beginBackgroundTask(withName: name) { [weak self] in
            Trace.log("app", "iOS wants to suspend the app: \(name) stops")
            over()
            MainActor.assumeIsolated { self?.end() }
        }
    }

    func end() {
        guard id != .invalid else { return }
        UIApplication.shared.endBackgroundTask(id)
        id = .invalid
    }
}
