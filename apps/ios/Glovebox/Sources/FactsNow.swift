import CoreBluetooth
import Foundation
import UIKit

/// How things stand on this phone, on CANary and on the server right now: what `Checkup` judges.
///
/// The same as the Android app's `debug/FactsNow.kt`.
@MainActor
enum FactsNow {
    /// What the server and CANary say when asked; kept between looks, since asking takes a moment.
    struct Asked: Equatable {
        var serverMs: Int?
        var serverError = ""
        var serverVersion = ""
        var canaryOn: Bool?
        var canEnable = false
        var inGlovebox: Int?
        var heardAt = 0
        var clockOff: Int?
        var storage: Bool?
        var storageFreePct: Int?
        var canaryError = ""
        var waiting: Int?
        /// Room on the phone; finding out takes a moment too.
        var freeMb = 1000
    }

    static var permission: Bool { CBManager.authorization != .denied && CBManager.authorization != .restricted }

    /// Asks the server and, when it is connected, CANary.
    static func ask() async -> Asked {
        let s = AppSettings.shared, store = Carrier.shared.store
        let device = s.canary?.device ?? ""
        // for a CANary in a car that isn't in the garage there is no car to ask about, only the server itself
        let c = store.get(device), known = c?.vehicleId ?? 0
        let car = known > 0 || c?.how.isEmpty == false ? known : s.vehicleId
        var a = Asked()
        a.freeMb = await Task.detached { Files.freeBytes() / (1024 * 1024) }.value
        if s.signedIn {
            let started = Date()
            let r = await GloveboxClient().send("GET", "/api/app/canary/status?vehicleId=\(car)")
            let ms = Int(Date().timeIntervalSince(started) * 1000), o = r.json
            if r.status == 0 {
                a.serverError = r.text
            } else if r.status == 401 {
                a.serverError = "it doesn't know this phone any more"
            } else if o.isEmpty {
                a.serverError = "something else answers in its place (HTTP \(r.status)), such as a Wi-Fi's sign-in page"
            } else if r.status == 200 || (r.status == 404 && car <= 0) {
                let d = o["device"] as? [String: Any]
                a.serverMs = ms
                a.serverVersion = AppModel.shared.garage.serverVersion
                a.canaryOn = o["enabled"] == nil ? nil : Json.bool(o["enabled"])
                a.canEnable = Json.bool(o["canEnable"])
                a.inGlovebox = d.map { Json.int($0["drives"]) }
                a.heardAt = Json.int(d?["seenAt"])
                // drives that came another way: neither the phone nor CANary has to bring those
                if !device.isEmpty, let ids = d?["driveIds"] as? [Any] { store.serverHas(device, Set(ids.compactMap { $0 as? String })) }
            } else {
                a.serverMs = ms
                a.serverError = "HTTP \(r.status)"
            }
        }
        guard CanaryLink.shared.state.isReady else { return a }
        let r = await CanaryLink.shared.api(method: "GET", path: "/api/status")
        guard r.status == 200, let st = Json.object(r.body) else { return a }
        let storage = st["storage"] as? [String: Any], sync = st["sync"] as? [String: Any]
        let time = Json.int((st["device"] as? [String: Any])?["time"]), total = Json.int(storage?["total"])
        if time > 0 { a.clockOff = time - Int(Date().timeIntervalSince1970) }
        a.storage = storage.map { Json.bool($0["present"]) }
        if total > 0 { a.storageFreePct = 100 * Json.int(storage?["free"]) / total }
        a.canaryError = CanarySetup.friendly(Json.str(sync?["last_error"]))
        a.waiting = sync.map { Json.int($0["pending_trips"]) }
        return a
    }

    private static func dongle(_ d: PairedDongle) -> DongleFacts {
        let s = AppSettings.shared, p = PhoneCanary.shared
        var f = DongleFacts(name: d.name.isEmpty ? "OBD dongle" : d.name)
        switch p.link {
        case .off: f.state = "off"
        case .waiting: f.state = "off"
        case .connected: f.state = "connected"
        case let .failed(why): f.state = "error"; f.said = why.hasSuffix(".") ? why : why + "."
        }
        f.driving = p.now.driving || p.now.awake
        f.seenAgo = f.driving ? 0 : s.dongleReadAt > 0 ? Int(max(0, Date().timeIntervalSince1970 - s.dongleReadAt)) : nil
        f.ms = p.now.msPerRequest.map { Int($0) }
        f.checks = p.enabled
        f.waiting = p.waiting
        f.sendError = CanarySetup.friendly(p.sendError)
        f.automated = s.automatedAt > 0
        return f
    }

    /// Everything there is to know without asking anyone, with the last answers put in. `names`: people's too; never for a report.
    static func now(_ asked: Asked = Asked(), names: Bool = true) -> Facts {
        let s = AppSettings.shared, link = CanaryLink.shared, carrier = Carrier.shared, garage = AppModel.shared.garage
        let now = Date().timeIntervalSince1970
        let c = carrier.carried(s.canary?.device)
        let ready = link.state.isReady, collects = link.state.collects
        func ago(_ t: Double) -> Int? { t > 0 ? Int(max(0, now - t)) : nil }
        var f = Facts()
        f.permission = permission && link.allowed
        f.bluetooth = (link.bluetoothOn || !link.started) && PhoneCanary.shared.link != .failed("Bluetooth is off")
        f.dongle = s.canary == nil ? s.dongle.map(dongle) : nil
        f.paired = s.canary != nil
        f.link = link.state
        f.ended = s.canaryPeripheral.flatMap { link.endings[$0] } ?? ""
        f.restarts = c?.restarts(now, forget: ready ? 5 * 60 : 30 * 60) ?? 0
        f.seenAgo = ready ? 0 : c.flatMap { ago($0.seenAt) }
        if case let .ready(_, _, firmware, _) = link.state, !firmware.isEmpty { f.firmware = firmware } else { f.firmware = ready && !collects ? "Before 0.8" : c?.firmware ?? "" }
        f.copying = link.collecting
        f.car = link.collecting?.car ?? ""
        f.awake = link.collecting?.awake ?? ""
        if ready {
            f.clockOff = asked.clockOff
            f.storage = asked.storage
            f.storageFreePct = asked.storageFreePct
        }
        f.canaryError = asked.canaryError
        f.onCanary = ready && !collects ? asked.waiting ?? 0 : c?.waiting ?? 0
        f.packing = link.collecting?.packing ?? 0
        f.onPhone = c?.here ?? 0
        f.phoneFreeMb = asked.freeMb
        f.delivery = carrier.delivery
        f.lastDeliveredAgo = c.flatMap { ago(max($0.checkinDeliveredAt, $0.drives.map(\.deliveredAt).max() ?? 0)) }
        f.online = carrier.online
        f.signedIn = s.signedIn
        f.serverMs = asked.serverMs
        f.serverError = asked.serverError
        f.serverVersion = asked.serverVersion
        f.canaryOn = asked.canaryOn
        f.canEnable = asked.canEnable
        f.byVin = garage.canaryByVin
        f.carHow = c?.how ?? ""
        f.newCar = c.flatMap { $0.newCar != 0 ? $0.newCarName : nil }
        f.unsure = c?.unsure ?? false
        f.heard = c.map { $0.checkinAt == 0 || $0.checkinDelivered } ?? true
        f.elsewhere = link.state.elsewhere.map { (names ? garage : GarageData()).phoneWithCanary($0.by) } ?? ""
        if let c, c.vehicleId > 0 {
            f.carName = garage.vehicle(c.vehicleId)?.name ?? (c.vehicleName.isEmpty ? "car \(c.vehicleId)" : c.vehicleName)
        } else if ready && !collects || f.dongle != nil {
            f.carName = AppModel.shared.garage.vehicle(s.vehicleId)?.name ?? ""
        }
        f.inGlovebox = asked.inGlovebox
        f.heardAgo = ago(Double(asked.heardAt))
        f.backgroundRefresh = UIApplication.shared.backgroundRefreshStatus == .available
        return f
    }
}
