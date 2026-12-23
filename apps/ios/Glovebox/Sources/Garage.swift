import Foundation

// What the server's /api/app/sync returns, kept on the phone for offline use (docs/apps.md).
// The same model as the Android app's data/Garage.kt; change both together. No UIKit in here, so it is
// tested and fuzzed on its own.

struct GarageData {
    var version = ""
    var canaryOnServer = false
    /// The server asks for a login, so a CANary device needs an API key to send it anything.
    var serverAuth = false
    var serverVersion = ""
    /// The server's language tag and currency sign, for writing money the way the web pages do.
    var locale = ""
    var currency = ""
    var account = GAccount()
    var vehicles: [GVehicle] = []
    /// The shared list of service names description fields suggest (Settings > Records > Service types; 0.9).
    var serviceNames: [String] = []
    /// The server works out which car a CANary is in from the VIN it reads (0.14): the phone needn't know.
    var canaryByVin = false
    /// Cars CANary was in that aren't in the garage yet.
    var newCars: [GNewCar] = []
    /// Where each CANary is, and where it has been.
    var canaries: [GCanaryHome] = []
    /// Whose the phones are that CANary talks to: a phone's name towards CANary, and its driver's (0.14).
    var canaryPhones: [String: String] = [:]

    func vehicle(_ id: Int) -> GVehicle? { vehicles.first { $0.id == id } }

    /// The car with this VIN.
    func byVin(_ vin: String) -> GVehicle? { vin.utf8.count != 17 ? nil : vehicles.first { $0.vin.uppercased() == vin.uppercased() } }

    /// Whose odometer the dongle on this phone reads: the car with the VIN its car said, else `mine`, the one it belongs
    /// to. -1 when that can't be right: the VIN isn't that car's and nobody's here, or ("?") its car says none although
    /// the one before did.
    func carOf(_ vin: String, mine: Int) -> Int {
        if vin == "?" { return -1 }
        if vin.utf8.count != 17 { return mine }
        return byVin(vin)?.id ?? (vehicle(mine)?.vin.utf8.count == 17 ? -1 : mine)
    }

    /// Where a CANary is, as Glovebox knows it: over Wi-Fi or through another phone it may have heard from it since.
    func canary(_ device: String) -> GCanaryHome? { device.isEmpty ? nil : canaries.first { $0.device == device } }

    /// The pairing code Glovebox has for a CANary: by its own id once that is known, else by what it calls itself over
    /// Bluetooth ("CANary-0a7b", the end of its id). One that Glovebox doesn't know gets none, since another one's code
    /// is only a wrong one. A name that says nothing leaves this phone's car's, or the only one there is.
    func codeFor(device: String, name: String, mine: Int) -> String? {
        var known: [(id: String, code: String)] = []
        for (id, code) in canaries.map({ ($0.device, $0.linkCode) }) + vehicles.compactMap({ $0.canaryDevice }).filter({ !$0.onPhone }).map({ ($0.id, $0.linkCode) }) {
            if let code, !id.isEmpty, !known.contains(where: { $0.id == id }) { known.append((id, code)) }
        }
        if !device.isEmpty { return known.first { $0.id == device }?.code }
        let n = name.trimmingCharacters(in: .whitespaces).lowercased()
        if n.hasPrefix("canary-"), n.utf8.count == 11 {
            let same = known.filter { $0.id.lowercased().hasSuffix(n.suffix(4)) }
            return same.count == 1 ? same[0].code : nil
        }
        return vehicle(mine)?.canaryDevice?.linkCode ?? (known.count == 1 ? known[0].code : nil)
    }

    /// Whoever has CANary, for a sentence: "Sarah" when Glovebox knows whose phone it is, else "Another phone (iPhone)".
    func phoneWithCanary(_ phone: String) -> String {
        if let driver = canaryPhones[phone], !driver.isEmpty { return driver }
        let shown = LinkCodec.shownPhone(phone)
        return shown == "another phone" ? "Another phone" : "Another phone (\(shown))"
    }

    /// A server older than Glovebox 0.7 doesn't say who is signed in; its cars have no figures, photos or history.
    var full: Bool { account.known }

    /// Every car's pressing items in one list, soonest first: the garage's "Needs attention".
    func attention(limit: Int = 6) -> [(vehicle: GVehicle, due: GDue)] {
        let all = vehicles.flatMap { v in v.rows.filter { $0.status != .ok }.map { (vehicle: v, due: $0) } }
        return Array(all.sorted { a, b in a.due.sortKey != b.due.sortKey ? a.due.sortKey < b.due.sortKey : a.due.description < b.due.description }.prefix(limit))
    }

    /// Money the way this server writes it; empty when costs are hidden.
    func money(_ value: Double?, decimals: Int = 2) -> String {
        guard let value, !account.hideCosts else { return "" }
        return Money.format(value, locale: locale, symbol: currency, decimals: decimals)
    }

    /// The cars with what's due as it stands today, soonest first.
    func today(_ day: Date = Date()) -> GarageData {
        var g = self
        g.vehicles = vehicles.map { $0.today(day) }
        return g
    }
}

/// Who the phone is signed in as, and what its token may do.
struct GAccount {
    var known = false
    var name = ""
    var permissions: Set<String> = ["View", "Edit"]
    /// The record kinds switched on in Settings > Vehicles on the web. Empty on a new server: then the app shows them all.
    var sections: [String] = []
    var hideCosts = false
    /// Signed in as the owner account: may switch CANary on for the server from the phone.
    var owner = false
    /// An admin (or the owner): manages people, phones and keys on the web's Admin page.
    var admin = false
    var canEdit: Bool { permissions.contains("Edit") }
    var canDelete: Bool { permissions.contains("Delete") }
}

enum Urgency: String, Comparable {
    case notUrgent = "NotUrgent", urgent = "Urgent", veryUrgent = "VeryUrgent", pastDue = "PastDue"

    static func of(_ s: String) -> Urgency { [.notUrgent, .urgent, .veryUrgent, .pastDue].first { $0.rawValue.lowercased() == s.lowercased() } ?? .notUrgent }
    private var rank: Int { switch self { case .notUrgent: 0; case .urgent: 1; case .veryUrgent: 2; case .pastDue: 3 } }
    static func < (a: Urgency, b: Urgency) -> Bool { a.rank < b.rank }
}

/// How a due item looks: the same five states, colours and order as the web pages.
enum DueStatus: Int, Comparable {
    case overdue = 0, urgent, soon, info, ok

    var label: String {
        switch self { case .overdue: "Overdue"; case .urgent: "Urgent"; case .soon: "Due soon"; case .info: "Heads-up"; case .ok: "Upcoming" }
    }
    static func parse(_ s: String) -> DueStatus? {
        switch s.lowercased() { case "overdue": .overdue; case "urgent": .urgent; case "soon": .soon; case "info": .info; case "ok": .ok; default: nil }
    }
    static func of(_ u: Urgency) -> DueStatus {
        switch u { case .pastDue: .overdue; case .veryUrgent: .urgent; case .urgent: .soon; case .notUrgent: .ok }
    }
    static func < (a: DueStatus, b: DueStatus) -> Bool { a.rawValue < b.rawValue }
}

struct GDue: Identifiable, Equatable {
    var id: Int
    var description: String
    var urgency: Urgency
    var dueDate: String?
    var dueOdometer: Int?
    var dueDays: Int
    var dueDistance: Int
    var notes: String
    /// The colour the web page gives it: overdue, urgent, soon, info (inside its heads-up window) or ok.
    var status: DueStatus
    /// Roughly how many days until it is due, with distance counted at the car's own pace.
    var estimatedDays: Int? = nil
    /// How much of its interval is used up (0...1), for reminders that repeat.
    var progress: Double? = nil
    var headsUpMark: Double? = nil
    var headsUpDistance = 0
    var headsUpDays = 0
    var recurring = false
    var muted = false
    var tags: [String] = []
    /// The service goal this reminder belongs to (0.9), as its job (no goalParentId) or one of its lines.
    var goalId: String? = nil
    /// "service" or "inspection".
    var goalKind = ""
    /// For a line: the job's reminder id.
    var goalParentId: Int? = nil
    /// For a line shown on its own row: the job's name.
    var goalName = ""
    /// For a job, after Goals.nest: every line, with whether it is due with the job and folded into its row.
    var goalLines: [GoalLine] = []

    var isGoalParent: Bool { goalId != nil && goalParentId == nil }
    var isGoalLine: Bool { goalId != nil && goalParentId != nil }
    /// The lines folded into this job's row.
    var nestedLines: [GDue] { goalLines.filter(\.nested).map(\.due) }
    var hasDate: Bool { dueDate != nil }
    var hasOdometer: Bool { dueOdometer != nil }
    /// Lower is sooner: the same order as the web garage.
    var sortKey: Double { Double(status.rawValue) * 1_000_000 + Double(estimatedDays ?? 99_999) }
}

/// One line of a service goal, as its job's row and checklist show it.
struct GoalLine: Equatable {
    var due: GDue
    var dueWith: Bool
    var nested: Bool
}

struct GFile: Identifiable, Hashable {
    let name: String
    let url: String
    var kind = ""
    var id: String { url }
    /// A web link rather than a file kept on the Glovebox server.
    var isLink: Bool { url.hasPrefix("http://") || url.hasPrefix("https://") }
    /// Where the downloaded copy lives on the phone.
    var cacheName: String { DocumentNames.cacheName(url) }
    /// image, pdf, video, audio, text, markdown, csv, link or other: what opens it.
    var type: String { isLink ? "link" : (kind.isEmpty ? DocumentNames.kindOf(url) : kind) }
    /// The name to show and to save it under, always with the file's real ending.
    var title: String { DocumentNames.displayName(name, url) }
}

struct GNote: Identifiable { let id: Int; let title: String; let text: String; let pinned: Bool; let files: [GFile]; var tags: [String] = [] }

struct GDocument: Identifiable {
    let kind: String
    let recordId: Int
    let date: String
    let odometer: Int
    let description: String
    let files: [GFile]
    var id: String { "\(kind)-\(recordId)" }
}

/// A line of the car's recent history: a service, repair or upgrade.
struct GHistory: Identifiable {
    let kind: String
    let recordId: Int
    let date: String
    let odometer: Int
    let description: String
    let cost: Double?
    let files: Int
    var id: String { "\(kind)-\(recordId)" }
}

/// The web overview's "At a glance".
struct GStats {
    var fuelEconomy = ""
    var fuelEconomyUnit = ""
    var lastFuelDate: String?
    var openPlans = 0
    var costThisYear: Double?
    var costTotal: Double?
    var costPerDistance: Double?
}

/// The car's CANary device as Glovebox knows it. `seenAt`: unix seconds of its last check-in (0 from a server before 0.8).
/// `odometer` is the last reading CANary wrote to the car (the car's unit), at `odometerAt` (unix seconds); 0 for none yet.
struct GCanaryDevice {
    let id: String; let name: String; let linkCode: String?; let firmware: String; var seenAt: Int64 = 0; var vin = ""
    var odometer = 0; var odometerAt: Int64 = 0; var recordsOdometer = true
    /// CANary's engine on somebody's phone, reading the car through an OBD dongle, rather than a device in the car.
    var onPhone: Bool { id.hasPrefix("phone-") || id.hasPrefix("iphone-") }
}

/// A car CANary is in, or was in, that isn't in the garage yet. `near`: a car of yours whose VIN is a character or two off.
struct GNewCar: Identifiable {
    let id: Int; let vin: String; let name: String; let year: Int; let make: String; let model: String; let fuelType: String; let details: String
    let device: String; let deviceName: String; let drives: Int; let seenAt: Int64
    var nearId = 0
    var nearName = ""
    var title: String { !name.isEmpty ? name : vin.isEmpty ? "A car that gives no VIN" : "A car whose maker isn't known" }
}

/// A CANary and the cars it has been in, newest first.
struct GCanaryHome {
    let device: String; let name: String; let firmware: String; let vehicleId: Int; let newCar: Int; let vin: String; let seenAt: Int64; let unsure: Bool
    let stays: [GStay]
    /// Its Bluetooth pairing code.
    var linkCode: String?
}

/// `to` 0: it is there now. `how`: "vin", "person", "setup", "guess", "only", "new"…
struct GStay {
    let vehicleId: Int; let car: String; let from: Int64; let to: Int64; let how: String; let by: String
    /// How that was known, for people.
    var said: String {
        switch how {
        case "vin": return "by its VIN"
        case "person": return by.isEmpty ? "put there by hand" : "put there by \(by)"
        case "setup": return "set up for it"
        case "guess": return "the only car it could be"
        case "only": return "the only car there was"
        case "new": return vehicleId > 0 ? "found there by its VIN" : "not in the garage"
        default: return by.isEmpty ? "" : "put there by \(by)"
        }
    }
}

/// A safety recall for the model and year (NHTSA), from Glovebox's last check.
struct GRecall: Identifiable { let campaign: String; let component: String; let summary: String; let remedy: String; let date: String; let parkIt: Bool; var id: String { campaign } }

/// A service reset on the dash that CANary saw (Volkswagen's oil wear counter back to 0), with no service record yet.
struct GServiceReset: Identifiable {
    let tripId: String; let date: String; let odometer: Int?; let item: String; let name: String; let description: String
    var id: String { tripId + item }
}

/// A fill-up CANary noticed that has no fuel record yet.
struct GFillUp: Identifiable {
    let tripId: String; let date: String; let odometer: Int?; let from: Int; let to: Int
    /// The engine computer's count of the fuel used since the fill-up before, in the person's volume unit.
    var estFuel: Double? = nil; var estFuelUnit: String = ""
    var id: String { tripId }
}

struct GVehicle: Identifiable {
    let id: Int
    let year: Int
    let make: String
    let model: String
    let plate: String
    let image: String?
    let odometer: Int
    let odometerUnit: String
    let usesHours: Bool
    let canEdit: Bool
    let canary: Bool
    let canaryDevice: GCanaryDevice?
    var due: [GDue]
    let notes: [GNote]
    let documents: [GDocument]
    var fillUps: [GFillUp] = []
    var serviceResets: [GServiceReset] = []
    var recalls: [GRecall] = []
    var identifier = ""
    var tags: [String] = []
    var electric = false
    var canDelete = false
    /// The day of the last odometer reading (yyyy-MM-dd).
    var odometerDate: String?
    /// How far the car goes in a day lately; 0 when there isn't enough history to say.
    var dailyDistance = 0.0
    var history: [GHistory] = []
    var counts: [String: Int] = [:]
    var stats = GStats()
    /// What was logged on this car lately, most recent first: what its description fields suggest first (0.9).
    var recentDescriptions: [String] = []
    /// Empty when it isn't known (or the server is older than 0.14).
    var vin = ""

    /// What's due as the web overview lists it: a service goal's lines folded into their job's row (Goals.nest).
    var rows: [GDue] { Goals.nest(due) }

    var name: String {
        let parts = [year > 0 ? String(year) : "", make, model].filter { !$0.isEmpty }
        return parts.isEmpty ? "Vehicle \(id)" : parts.joined(separator: " ")
    }
    var title: String {
        let parts = [make, model].filter { !$0.isEmpty }
        return parts.isEmpty ? "Vehicle \(id)" : parts.joined(separator: " ")
    }
    var unit: String { usesHours ? "h" : (odometerUnit.isEmpty ? "mi" : odometerUnit) }
    var plateText: String { identifier.isEmpty ? plate : identifier }
    /// Past due, very urgent and urgent reminders.
    var pressing: [GDue] { due.filter { $0.urgency != .notUrgent } }
    func count(_ kind: String) -> Int { counts[kind] ?? 0 }
    var documentCount: Int { documents.reduce(0) { $0 + $1.files.count } + notes.reduce(0) { $0 + $1.files.count } }

    /// What's due as it stands today, soonest first.
    func today(_ day: Date = Date()) -> GVehicle {
        var v = self
        v.due = due.map { Due.live($0, odometer: odometer, today: day) }
            .sorted { a, b in a.sortKey != b.sortKey ? a.sortKey < b.sortKey : a.description < b.description }
        return v
    }
}

enum GarageParser {
    static func parse(_ data: Data) throws -> GarageData {
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw NSError(domain: "Glovebox", code: 1, userInfo: [NSLocalizedDescriptionKey: "The server sent something that isn't a garage"])
        }
        let server = root["server"] as? [String: Any] ?? [:]
        var account = GAccount()
        if let a = root["account"] as? [String: Any] {
            account = GAccount(known: true, name: str(a["name"]), permissions: Set(strings(a["permissions"])), sections: strings(a["sections"]), hideCosts: bool(a["hideCosts"]),
                               owner: bool(a["owner"]), admin: bool(a["admin"]))
        }
        func code(_ v: Any?) -> String? { let s = str(v); return s.utf8.count == 6 && s.allSatisfy { $0.isASCII && $0.isNumber } ? s : nil }
        func at(_ v: Any?) -> Int64 { max(0, (v as? NSNumber)?.int64Value ?? 0) }
        var seen = Set<Int>(), seenNew = Set<Int>(), seenDevices = Set<String>(), phones: [String: String] = [:]
        for p in list(root["canaryPhones"]) where !str(p["phone"]).isEmpty { phones[str(p["phone"])] = str(p["driver"]) }
        return GarageData(version: str(root["version"]), canaryOnServer: bool(server["canary"]), serverAuth: bool(server["auth"]), serverVersion: str(server["glovebox"]),
                          locale: str(server["locale"]), currency: str(server["currency"]), account: account,
                          vehicles: list(root["vehicles"]).map(vehicle).filter { seen.insert($0.id).inserted },
                          serviceNames: names(root["serviceNames"]), canaryByVin: bool(server["canaryByVin"]),
                          newCars: list(root["newCars"]).map { c in
                              let near = c["near"] as? [String: Any] ?? [:]
                              return GNewCar(id: int(c["id"]), vin: str(c["vin"]), name: str(c["name"]), year: int(c["year"]), make: str(c["make"]), model: str(c["model"]), fuelType: str(c["fuelType"]),
                                             details: str(c["details"]), device: str(c["device"]), deviceName: str(c["deviceName"]), drives: max(0, int(c["drives"])), seenAt: at(c["seenAt"]),
                                             nearId: int(near["id"]), nearName: str(near["name"]))
                          }.filter { $0.id > 0 && seenNew.insert($0.id).inserted },
                          canaries: list(root["canaries"]).map { c in
                              GCanaryHome(device: str(c["device"]), name: str(c["name"]), firmware: str(c["firmware"]), vehicleId: int(c["vehicleId"]), newCar: int(c["newCar"]), vin: str(c["vin"]),
                                          seenAt: at(c["seenAt"]), unsure: bool(c["unsure"]),
                                          stays: list(c["stays"]).map { s in GStay(vehicleId: int(s["vehicleId"]), car: str(s["car"]), from: at(s["from"]), to: at(s["to"]), how: str(s["how"]), by: str(s["by"])) },
                                          linkCode: code(c["linkCode"]))
                          }.filter { !$0.device.isEmpty && seenDevices.insert($0.device).inserted },
                          canaryPhones: phones)
    }

    private static func vehicle(_ o: [String: Any]) -> GVehicle {
        var device: GCanaryDevice?
        if let d = o["canaryDevice"] as? [String: Any] {
            let code = str(d["linkCode"])
            device = GCanaryDevice(id: str(d["id"]), name: str(d["name"]),
                                   linkCode: code.count == 6 && code.allSatisfy { $0.isASCII && $0.isNumber } ? code : nil, firmware: str(d["firmware"]),
                                   seenAt: max(0, (d["seenAt"] as? NSNumber)?.int64Value ?? 0), vin: str(d["vin"]),
                                   odometer: max(0, (d["odometer"] as? NSNumber)?.intValue ?? 0),
                                   odometerAt: max(0, (d["odometerAt"] as? NSNumber)?.int64Value ?? 0),
                                   recordsOdometer: (d["recordsOdometer"] as? Bool) ?? true)
        }
        let image = str(o["image"])
        let stats = o["stats"] as? [String: Any] ?? [:]
        var counts: [String: Int] = [:]
        for (k, v) in o["counts"] as? [String: Any] ?? [:] { counts[k] = max(0, int(v)) }
        var dues = Set<Int>(), noteIds = Set<Int>(), docIds = Set<String>(), recallIds = Set<String>(), fillIds = Set<String>()
        return GVehicle(
            id: int(o["id"]), year: int(o["year"]), make: str(o["make"]), model: str(o["model"]), plate: str(o["plate"]),
            image: image.hasPrefix("/") && !image.hasPrefix("//") ? image : nil, odometer: max(0, int(o["odometer"])),
            odometerUnit: str(o["odometerUnit"], "mi").isEmpty ? "mi" : str(o["odometerUnit"], "mi"),
            usesHours: bool(o["usesHours"]), canEdit: bool(o["canEdit"]), canary: bool(o["canary"]), canaryDevice: device,
            due: list(o["due"]).map(due).filter { dues.insert($0.id).inserted },
            notes: list(o["notes"]).map { n in
                GNote(id: int(n["id"]), title: str(n["title"]), text: str(n["text"]), pinned: bool(n["pinned"]), files: files(n["files"]), tags: strings(n["tags"]))
            }.filter { noteIds.insert($0.id).inserted },
            documents: list(o["documents"]).map { d in
                GDocument(kind: str(d["kind"]), recordId: int(d["recordId"]), date: str(d["date"]), odometer: int(d["odometer"]),
                          description: str(d["description"]), files: files(d["files"]))
            }.filter { !$0.files.isEmpty && docIds.insert($0.id).inserted },
            fillUps: list(o["fillUps"]).map { f in
                GFillUp(tripId: str(f["tripId"]), date: str(f["date"]), odometer: intOrNil(f["odometer"]), from: int(f["from"]), to: int(f["to"]),
                        estFuel: dbl(f["estFuel"]).flatMap { $0 > 0 && $0 < 1000 ? $0 : nil }, estFuelUnit: str(f["estFuelUnit"]))
            }.filter { fillIds.insert($0.id).inserted },
            serviceResets: list(o["serviceResets"]).map { r in
                GServiceReset(tripId: str(r["tripId"]), date: str(r["date"]), odometer: intOrNil(r["odometer"]), item: str(r["item"]),
                              name: str(r["name"]), description: str(r["description"]))
            },
            recalls: list(o["recalls"]).map { r in
                GRecall(campaign: str(r["campaign"]), component: str(r["component"]), summary: str(r["summary"]), remedy: str(r["remedy"]),
                        date: str(r["date"]), parkIt: bool(r["parkIt"]))
            }.filter { recallIds.insert($0.id).inserted },
            identifier: str(o["identifier"]),
            tags: strings(o["tags"]),
            electric: bool(o["electric"]),
            canDelete: bool(o["canDelete"]),
            odometerDate: str(o["odometerDate"]).isEmpty ? nil : str(o["odometerDate"]),
            dailyDistance: min(max(dbl(o["dailyDistance"]) ?? 0, 0), 100_000),
            history: list(o["history"]).map { h in
                GHistory(kind: str(h["kind"]), recordId: int(h["id"]), date: str(h["date"]), odometer: int(h["odometer"]), description: str(h["description"]),
                         cost: dbl(h["cost"]), files: int(h["files"]))
            },
            counts: counts,
            stats: GStats(fuelEconomy: str(stats["fuelEconomy"]), fuelEconomyUnit: str(stats["fuelEconomyUnit"]),
                          lastFuelDate: str(stats["lastFuelDate"]).isEmpty ? nil : str(stats["lastFuelDate"]), openPlans: int(stats["openPlans"]),
                          costThisYear: dbl(stats["costThisYear"]), costTotal: dbl(stats["costTotal"]), costPerDistance: dbl(stats["costPerDistance"])),
            recentDescriptions: names(o["recentDescriptions"]),
            vin: str(o["vin"]))
    }

    /// A list of names, trimmed, each once whatever its letters' case, none empty or overlong.
    static func names(_ a: Any?) -> [String] {
        var seen = Set<String>()
        return strings(a).map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty && $0.count <= 120 && seen.insert($0.lowercased()).inserted }
    }

    static func due(_ d: [String: Any]) -> GDue {
        let urgency = Urgency.of(str(d["urgency"]))
        let date = str(d["dueDate"])
        return GDue(id: int(d["id"]), description: str(d["description"]), urgency: urgency,
                    dueDate: date.isEmpty ? nil : date, dueOdometer: intOrNil(d["dueOdometer"]),
                    dueDays: int(d["dueDays"]), dueDistance: int(d["dueDistance"]), notes: str(d["notes"]),
                    status: DueStatus.parse(str(d["status"])) ?? .of(urgency), estimatedDays: intOrNil(d["estimatedDays"]),
                    progress: dbl(d["progress"]).map { min(max($0, 0), 1) }, headsUpMark: dbl(d["headsUpMark"]).map { min(max($0, 0), 1) },
                    headsUpDistance: max(0, int(d["headsUpDistance"])), headsUpDays: max(0, int(d["headsUpDays"])),
                    recurring: bool(d["recurring"]) || bool(d["isRecurring"]), muted: bool(d["muted"]), tags: strings(d["tags"]),
                    goalId: str(d["goalId"]).isEmpty ? nil : str(d["goalId"]), goalKind: str(d["goalKind"]),
                    goalParentId: intOrNil(d["goalParentId"]).flatMap { $0 > 0 ? $0 : nil })
    }

    /// Stored files and web links; anything else (another site's path, a script) is left out.
    static func files(_ a: Any?) -> [GFile] {
        var seen = Set<String>()
        return list(a).map { GFile(name: str($0["name"]), url: str($0["url"]), kind: str($0["kind"])) }
            .filter { ($0.url.hasPrefix("/") && !$0.url.hasPrefix("//")) || $0.isLink }
            .filter { seen.insert($0.url).inserted }
    }

    // Reading what a server sent without ever failing: a missing or wrong-typed value reads as empty, 0 or false.

    static func list(_ a: Any?) -> [[String: Any]] { (a as? [Any])?.compactMap { $0 as? [String: Any] } ?? [] }
    static func strings(_ a: Any?) -> [String] { ((a as? [Any]) ?? []).compactMap { $0 as? String }.filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty } }
    static func str(_ v: Any?, _ fallback: String = "") -> String {
        if let s = v as? String { return s }
        if let n = v as? NSNumber, !isBool(n) { return n.stringValue }
        return fallback
    }
    /// JSON's true and false arrive as numbers; this tells them apart from 1 and 0.
    static func isBool(_ n: NSNumber) -> Bool { let t = String(cString: n.objCType); return t == "c" || t == "B" }
    static func dbl(_ v: Any?) -> Double? {
        let d: Double?
        if let n = v as? NSNumber, !isBool(n) { d = n.doubleValue } else if let s = v as? String { d = Double(s.trimmingCharacters(in: .whitespaces)) } else { d = nil }
        guard let d, d.isFinite else { return nil }
        return d
    }
    static func intOrNil(_ v: Any?) -> Int? {
        guard let d = dbl(v) else { return nil }
        return Int(min(max(d.rounded(), Double(Int32.min)), Double(Int32.max)))
    }
    static func int(_ v: Any?) -> Int { intOrNil(v) ?? 0 }
    static func bool(_ v: Any?) -> Bool {
        if let n = v as? NSNumber { return isBool(n) ? n.boolValue : false }
        return (v as? String)?.lowercased() == "true"
    }
}
