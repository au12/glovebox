import Foundation

/// What the server's /api/app/sync returns, kept on the phone for offline use (docs/apps.md).
struct GarageData {
    var version = ""
    var canaryOnServer = false
    var serverVersion = ""
    var vehicles: [GVehicle] = []

    func vehicle(_ id: Int) -> GVehicle? { vehicles.first { $0.id == id } }
}

enum Urgency: String, Comparable {
    case notUrgent = "NotUrgent", urgent = "Urgent", veryUrgent = "VeryUrgent", pastDue = "PastDue"

    static func of(_ s: String) -> Urgency { [.notUrgent, .urgent, .veryUrgent, .pastDue].first { $0.rawValue.lowercased() == s.lowercased() } ?? .notUrgent }
    private var rank: Int { switch self { case .notUrgent: 0; case .urgent: 1; case .veryUrgent: 2; case .pastDue: 3 } }
    static func < (a: Urgency, b: Urgency) -> Bool { a.rank < b.rank }
}

struct GDue: Identifiable {
    let id: Int
    let description: String
    let urgency: Urgency
    let dueDate: String?
    let dueOdometer: Int?
    let dueDays: Int
    let dueDistance: Int
    let notes: String
}

struct GFile: Identifiable, Hashable {
    let name: String
    let url: String
    var id: String { url }
    /// Where the downloaded copy lives on the phone.
    var cacheName: String {
        let last = url.split(separator: "/").last.map(String.init) ?? ""
        let clean = last.filter { $0.isLetter || $0.isNumber || "._-".contains($0) }
        return clean.isEmpty ? "file" : clean
    }
}

struct GNote: Identifiable { let id: Int; let title: String; let text: String; let pinned: Bool; let files: [GFile] }

struct GDocument: Identifiable {
    let kind: String
    let recordId: Int
    let date: String
    let odometer: Int
    let description: String
    let files: [GFile]
    var id: String { "\(kind)-\(recordId)" }
}

struct GCanaryDevice { let id: String; let name: String; let linkCode: String?; let firmware: String }

/// A safety recall for the model and year (NHTSA), from Glovebox's last check.
struct GRecall: Identifiable { let campaign: String; let component: String; let summary: String; let remedy: String; let date: String; let parkIt: Bool; var id: String { campaign } }

/// A fill-up CANary noticed that has no fuel record yet.
struct GFillUp: Identifiable { let tripId: String; let date: String; let odometer: Int?; let from: Int; let to: Int; var id: String { tripId } }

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
    let due: [GDue]
    let notes: [GNote]
    let documents: [GDocument]
    var fillUps: [GFillUp] = []
    var recalls: [GRecall] = []

    var name: String {
        let parts = [year > 0 ? String(year) : "", make, model].filter { !$0.isEmpty }
        return parts.isEmpty ? "Vehicle \(id)" : parts.joined(separator: " ")
    }
    /// Past due, very urgent and urgent: what the garage shows first.
    var pressing: [GDue] { due.filter { $0.urgency != .notUrgent } }
}

enum GarageParser {
    static func parse(_ data: Data) throws -> GarageData {
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw NSError(domain: "Glovebox", code: 1, userInfo: [NSLocalizedDescriptionKey: "The server sent something that isn't a garage"])
        }
        let server = root["server"] as? [String: Any] ?? [:]
        return GarageData(version: str(root["version"]), canaryOnServer: bool(server["canary"]), serverVersion: str(server["glovebox"]),
                          vehicles: list(root["vehicles"]).map(vehicle))
    }

    private static func vehicle(_ o: [String: Any]) -> GVehicle {
        var device: GCanaryDevice?
        if let d = o["canaryDevice"] as? [String: Any] {
            let code = str(d["linkCode"])
            device = GCanaryDevice(id: str(d["id"]), name: str(d["name"]),
                                   linkCode: code.count == 6 && code.allSatisfy(\.isNumber) ? code : nil, firmware: str(d["firmware"]))
        }
        let image = str(o["image"])
        return GVehicle(
            id: int(o["id"]), year: int(o["year"]), make: str(o["make"]), model: str(o["model"]), plate: str(o["plate"]),
            image: image.isEmpty ? nil : image, odometer: int(o["odometer"]), odometerUnit: str(o["odometerUnit"], "mi"),
            usesHours: bool(o["usesHours"]), canEdit: bool(o["canEdit"]), canary: bool(o["canary"]), canaryDevice: device,
            due: list(o["due"]).map { d in
                let date = str(d["dueDate"])
                return GDue(id: int(d["id"]), description: str(d["description"]), urgency: .of(str(d["urgency"])),
                            dueDate: date.isEmpty ? nil : date, dueOdometer: d["dueOdometer"] is NSNumber ? int(d["dueOdometer"]) : nil,
                            dueDays: int(d["dueDays"]), dueDistance: int(d["dueDistance"]), notes: str(d["notes"]))
            },
            notes: list(o["notes"]).map { n in
                GNote(id: int(n["id"]), title: str(n["title"]), text: str(n["text"]), pinned: bool(n["pinned"]), files: files(n["files"]))
            },
            documents: list(o["documents"]).map { d in
                GDocument(kind: str(d["kind"]), recordId: int(d["recordId"]), date: str(d["date"]), odometer: int(d["odometer"]),
                          description: str(d["description"]), files: files(d["files"]))
            },
            fillUps: list(o["fillUps"]).map { f in
                GFillUp(tripId: str(f["tripId"]), date: str(f["date"]), odometer: f["odometer"] is NSNumber ? int(f["odometer"]) : nil,
                        from: int(f["from"]), to: int(f["to"]))
            },
            recalls: list(o["recalls"]).map { r in
                GRecall(campaign: str(r["campaign"]), component: str(r["component"]), summary: str(r["summary"]), remedy: str(r["remedy"]),
                        date: str(r["date"]), parkIt: bool(r["parkIt"]))
            })
    }

    private static func files(_ a: Any?) -> [GFile] {
        list(a).map { GFile(name: str($0["name"]), url: str($0["url"])) }.filter { $0.url.hasPrefix("/") }
    }

    static func list(_ a: Any?) -> [[String: Any]] { (a as? [Any])?.compactMap { $0 as? [String: Any] } ?? [] }
    static func str(_ v: Any?, _ fallback: String = "") -> String {
        if let s = v as? String { return s }
        if let n = v as? NSNumber { return n.stringValue }
        return fallback
    }
    static func int(_ v: Any?) -> Int { (v as? NSNumber)?.intValue ?? Int(str(v)) ?? 0 }
    static func bool(_ v: Any?) -> Bool { (v as? NSNumber)?.boolValue ?? (str(v).lowercased() == "true") }
}

/// How a due item reads: "In 12 days", "In 1,988 mi", "Past due".
func dueWords(_ d: GDue, unit: String) -> String {
    let f = NumberFormatter()
    f.numberStyle = .decimal
    func n(_ v: Int) -> String { f.string(from: NSNumber(value: v)) ?? String(v) }
    var parts: [String] = []
    if d.dueDate != nil {
        if d.dueDays < 0 { parts.append("\(n(-d.dueDays)) \(-d.dueDays == 1 ? "day" : "days") ago") }
        else if d.dueDays == 0 { parts.append("Today") }
        else { parts.append("In \(n(d.dueDays)) \(d.dueDays == 1 ? "day" : "days")") }
    }
    if d.dueOdometer != nil {
        if d.dueDistance < 0 { parts.append("\(n(-d.dueDistance)) \(unit) over") }
        else { parts.append("In \(n(d.dueDistance)) \(unit)") }
    }
    if parts.isEmpty { return d.urgency == .pastDue ? "Past due" : "" }
    return parts.joined(separator: " or ")
}
