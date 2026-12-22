import Foundation

// Records of every kind, the server's description of them, the outbox, and the small helpers they share
// (money, typed numbers, file names). Foundation only, so it is tested and fuzzed on its own. The Android
// app's data/Records.kt, data/Documents.kt and data/Outbox.kt are the same; change them together.

/// One field of a record kind, as /api/app/meta describes it.
struct MetaField: Equatable {
    let name: String
    let type: String
    let required: Bool
    let readOnly: Bool
    /// The choices of a field like "Date|Odometer|Both"; empty for every other type.
    var options: [String] { type.contains("|") ? type.split(separator: "|").map(String.init).filter { !$0.isEmpty } : [] }
}

/// A field the owner added on the web (Settings > Extra fields).
struct CustomField: Equatable { let name: String; let required: Bool; let type: String }

struct MetaKind {
    let name: String
    let visible: Bool
    let writable: Bool
    let fields: [MetaField]
    let customFields: [CustomField]
    func field(_ n: String) -> MetaField? { fields.first { $0.name == n } }
    var editable: [MetaField] { fields.filter { !$0.readOnly } }
}

/// What the server offers: its record kinds and their fields. Kept on the phone so adding works offline.
struct Meta {
    let kinds: [MetaKind]
    var fuelEconomyUnit = ""
    func kind(_ n: String) -> MetaKind? { kinds.first { $0.name == n } }

    static func parse(_ data: Data) throws -> Meta {
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw RecordError.notRecords }
        let kinds = GarageParser.list(root["kinds"]).map { k in
            MetaKind(name: GarageParser.str(k["name"]), visible: GarageParser.bool(k["visible"]), writable: GarageParser.bool(k["writable"]),
                     fields: GarageParser.list(k["fields"]).map { f in
                         MetaField(name: GarageParser.str(f["name"]), type: GarageParser.str(f["type"]), required: GarageParser.bool(f["required"]), readOnly: GarageParser.bool(f["readOnly"]))
                     }.filter { !$0.name.isEmpty },
                     customFields: GarageParser.list(k["customFields"]).map { c in
                         CustomField(name: GarageParser.str(c["name"]), required: GarageParser.bool(c["required"]), type: GarageParser.str(c["type"]))
                     }.filter { !$0.name.isEmpty })
        }.filter { !$0.name.isEmpty }
        if kinds.isEmpty { throw RecordError.notRecords }
        return Meta(kinds: kinds, fuelEconomyUnit: GarageParser.str((root["units"] as? [String: Any])?["fuelEconomy"]))
    }

    private static func f(_ n: String, _ t: String, _ req: Bool = false, ro: Bool = false) -> MetaField { MetaField(name: n, type: t, required: req, readOnly: ro) }
    private static let common = [f("tags", "tags"), f("extraFields", "extraFields"), f("files", "files")]
    private static func generic(_ n: String) -> MetaKind {
        MetaKind(name: n, visible: true, writable: true, fields: [f("date", "date", true), f("odometer", "integer", true), f("description", "text", true), f("cost", "number", true), f("notes", "text")] + common, customFields: [])
    }

    /// Glovebox 0.7's kinds, for a phone that hasn't fetched the server's own description yet.
    static let builtIn = Meta(kinds: [
        generic("service"), generic("repair"), generic("upgrade"),
        MetaKind(name: "fuel", visible: true, writable: true, fields: [f("date", "date", true), f("odometer", "integer", true), f("fuelConsumed", "number", true), f("cost", "number", true),
            f("isFillToFull", "boolean", true), f("missedFuelUp", "boolean", true), f("startingSoc", "integer"), f("endingSoc", "integer"), f("notes", "text"),
            f("fuelEconomy", "number", ro: true), f("unitCost", "number", ro: true), f("distance", "integer", ro: true)] + common, customFields: []),
        MetaKind(name: "odometer", visible: true, writable: true, fields: [f("date", "date", true), f("initialOdometer", "integer"), f("odometer", "integer", true),
            f("distance", "integer", ro: true), f("notes", "text")] + common, customFields: []),
        MetaKind(name: "tax", visible: true, writable: true, fields: [f("date", "date", true), f("description", "text", true), f("cost", "number", true), f("notes", "text"),
            f("isRecurring", "boolean", ro: true)] + common, customFields: []),
        MetaKind(name: "note", visible: true, writable: true, fields: [f("description", "text", true), f("noteText", "text", true), f("pinned", "boolean")] + common, customFields: []),
        MetaKind(name: "reminder", visible: true, writable: true, fields: [f("description", "text", true), f("metric", "Date|Odometer|Both", true), f("dueDate", "date"),
            f("dueOdometer", "integer"), f("notes", "text"), f("tags", "tags"), f("isRecurring", "boolean", ro: true)], customFields: []),
        MetaKind(name: "plan", visible: true, writable: true, fields: [f("description", "text", true), f("type", "ServiceRecord|RepairRecord|UpgradeRecord", true),
            f("priority", "Critical|Normal|Low", true), f("progress", "Backlog|InProgress|Testing|Done", true), f("cost", "number", true), f("notes", "text"),
            f("extraFields", "extraFields"), f("files", "files")], customFields: []),
        MetaKind(name: "supply", visible: true, writable: true, fields: [f("date", "date", true), f("description", "text", true), f("partNumber", "text"), f("partSupplier", "text"),
            f("partQuantity", "number", true), f("cost", "number", true), f("notes", "text")] + common, customFields: []),
        MetaKind(name: "equipment", visible: true, writable: true, fields: [f("description", "text", true), f("isEquipped", "boolean", true), f("notes", "text")] + common, customFields: []),
        MetaKind(name: "inspection", visible: true, writable: false, fields: [f("date", "date", ro: true), f("odometer", "integer", ro: true), f("description", "text", ro: true),
            f("cost", "number", ro: true), f("failed", "boolean", ro: true), f("tags", "tags", ro: true), f("files", "files", ro: true)], customFields: []),
    ])
}

enum RecordError: LocalizedError {
    case notRecords
    var errorDescription: String? { "The server sent something that isn't records" }
}

/// One record of any kind, as /api/app sends it.
struct Rec: Identifiable {
    let kind: String
    let json: [String: Any]
    var id: Int { GarageParser.int(json["id"]) }
    func str(_ n: String) -> String { GarageParser.str(json[n]) }
    func num(_ n: String) -> Double? { GarageParser.dbl(json[n]) }
    func int(_ n: String) -> Int? { GarageParser.intOrNil(json[n]) }
    func bool(_ n: String) -> Bool { GarageParser.bool(json[n]) }
    var tags: [String] { GarageParser.strings(json["tags"]) }
    var files: [GFile] { GarageParser.files(json["files"]) }
    /// The owner's own fields that hold something.
    var extras: [(String, String)] {
        GarageParser.list(json["extraFields"]).map { (GarageParser.str($0["name"]), GarageParser.str($0["value"])) }.filter { !$0.0.isEmpty && !$0.1.isEmpty }
    }
    /// The day it belongs to, for kinds that have one.
    var date: String { [str("date"), str("dueDate"), str("dateModified")].first { !$0.isEmpty } ?? "" }
    var title: String { str("description") }

    /// The records out of a list reply ({"records": […]}); anything that isn't a record is left out.
    static func list(_ kind: String, _ data: Data) throws -> [Rec] {
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw RecordError.notRecords }
        var seen = Set<Int>()
        return GarageParser.list(root["records"]).map { Rec(kind: kind, json: $0) }.filter { $0.id > 0 && seen.insert($0.id).inserted }
    }
}

/// What a record kind is called and looks like; the same names and order as the web's sections.
struct KindInfo { let name: String; let one: String; let many: String; let symbol: String; let add: String }

enum Kinds {
    static let all: [KindInfo] = [
        KindInfo(name: "reminder", one: "Reminder", many: "Reminders", symbol: "bell", add: "Add reminder"),
        KindInfo(name: "service", one: "Service", many: "Service", symbol: "wrench.adjustable", add: "Add service"),
        KindInfo(name: "repair", one: "Repair", many: "Repairs", symbol: "hammer", add: "Add repair"),
        KindInfo(name: "upgrade", one: "Upgrade", many: "Upgrades", symbol: "sparkles", add: "Add upgrade"),
        KindInfo(name: "fuel", one: "Fuel", many: "Fuel", symbol: "fuelpump", add: "Log fuel-up"),
        KindInfo(name: "odometer", one: "Odometer", many: "Odometer", symbol: "gauge.with.dots.needle.33percent", add: "Update odometer"),
        KindInfo(name: "tax", one: "Tax", many: "Taxes", symbol: "doc.text", add: "Add tax"),
        KindInfo(name: "note", one: "Note", many: "Notes", symbol: "note.text", add: "Add note"),
        KindInfo(name: "plan", one: "Plan", many: "Planner", symbol: "rectangle.split.3x1", add: "Add plan"),
        KindInfo(name: "supply", one: "Supply", many: "Supplies", symbol: "shippingbox", add: "Add supply"),
        KindInfo(name: "equipment", one: "Equipment", many: "Equipment", symbol: "tirepressure", add: "Add equipment"),
        KindInfo(name: "inspection", one: "Inspection", many: "Inspections", symbol: "checklist", add: "Add inspection"),
    ]
    static func of(_ name: String) -> KindInfo {
        all.first { $0.name == name } ?? KindInfo(name: name, one: name.capitalized, many: name.capitalized, symbol: "doc", add: "Add")
    }
    /// The web page's name for a kind's tab (GloveboxFormat.TabId).
    static func webTab(_ kind: String) -> String {
        switch kind {
        case "service": "servicerecord"; case "repair": "accident"; case "upgrade": "upgrade"; case "fuel": "gas"; case "tax": "tax"; case "note": "notes"
        case "odometer": "odometer"; case "reminder": "reminder"; case "plan": "plan"; case "supply": "supply"; case "inspection": "inspection"; case "equipment": "equipment"
        default: "report"
        }
    }
}

/// Money the way the web pages write it: the server's own number style and currency sign.
enum Money {
    static func format(_ value: Double, locale: String, symbol: String, decimals: Int = 2) -> String {
        guard value.isFinite else { return "" }
        let f = NumberFormatter()
        let sign = symbol.isEmpty || symbol == "¤" ? nil : symbol
        // only a real language tag ("en-US", "de-DE"): the formatter can stop the app on anything else
        let tag = locale.count <= 20 && locale.first?.isLetter == true && locale.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-" || $0 == "_") }) ? locale : ""
        if !tag.isEmpty {
            f.locale = Locale(identifier: tag.replacingOccurrences(of: "-", with: "_"))
            f.numberStyle = .currency
            if let sign { f.currencySymbol = sign }
        } else {
            f.numberStyle = .decimal
            f.positivePrefix = sign ?? ""
            f.negativePrefix = "-" + (sign ?? "")
        }
        f.minimumFractionDigits = decimals
        f.maximumFractionDigits = decimals
        return f.string(from: NSNumber(value: value)) ?? String(value)
    }
}

/// Numbers people type, with a comma or a point for the decimals.
enum Numbers {
    /// "41.07" is 41.07 everywhere. With both signs the last one is the decimal ("1,234.5", "1.234,5"). A lone comma is
    /// the decimal on a phone that writes decimals with a comma; on one that doesn't, "1,250" is twelve hundred and fifty.
    static func parse(_ text: String, decimalComma: Bool = Locale.current.decimalSeparator == ",") -> Double? {
        var t = text.trimmingCharacters(in: .whitespaces).filter { $0 != " " && $0 != "\u{00A0}" && $0 != "\u{202F}" && $0 != "'" }
        if t.isEmpty || t.count > 24 { return nil }
        let comma = t.lastIndex(of: ","), dot = t.lastIndex(of: ".")
        if let comma, let dot {
            t = comma > dot ? t.replacingOccurrences(of: ".", with: "").replacingOccurrences(of: ",", with: ".") : t.replacingOccurrences(of: ",", with: "")
        } else if let comma {
            let single = t.firstIndex(of: ",") == comma
            let before = t.distance(from: t.startIndex, to: comma)
            let after = t.distance(from: comma, to: t.endIndex) - 1
            let thousands = !decimalComma && single && (1...3).contains(before) && after == 3 && !t.hasPrefix("0") && !t.hasPrefix("-0")
            t = (!single || thousands) ? t.replacingOccurrences(of: ",", with: "") : t.replacingOccurrences(of: ",", with: ".")
        }
        guard !t.isEmpty, t.allSatisfy({ $0.isASCII && ($0.isNumber || $0 == "." || $0 == "-") }), t.filter({ $0 == "." }).count <= 1 else { return nil }
        if let minus = t.lastIndex(of: "-"), minus != t.startIndex { return nil }
        guard let v = Double(t), v.isFinite, abs(v) < 1e12 else { return nil }
        return v
    }

    /// A whole number out of "61,207", "61 207" or "61207".
    static func whole(_ text: String) -> Int? {
        let digits = text.filter { $0.isASCII && $0.isNumber }
        if digits.isEmpty || digits.count > 12 { return nil }
        if text.contains(where: { !($0.isASCII && $0.isNumber) && !" ,.'\u{00A0}".contains($0) }) { return nil }
        return Int(digits)
    }

    /// 12.5 → "12.5", 12.0 → "12": what goes back into a text box.
    static func plain(_ v: Double?) -> String {
        guard let v, v.isFinite else { return "" }
        if v == v.rounded() && abs(v) < 1e15 { return String(Int64(v)) }
        var s = String(format: "%.6f", locale: Locale(identifier: "en_US_POSIX"), v)
        while s.hasSuffix("0") { s.removeLast() }
        if s.hasSuffix(".") { s.removeLast() }
        return s
    }
}

/// Names, kinds and checks for attachments.
enum DocumentNames {
    private static func last(_ url: String) -> Substring {
        let noQuery = url.split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false).first ?? ""
        let noFrag = noQuery.split(separator: "#", maxSplits: 1, omittingEmptySubsequences: false).first ?? ""
        return noFrag.split(separator: "/", omittingEmptySubsequences: false).last ?? ""
    }

    private static func hash(_ s: String) -> String {
        var h: UInt64 = 0xcbf29ce484222325
        for b in s.utf8 { h = (h ^ UInt64(b)) &* 0x100000001b3 }
        return String(h & 0x7fffffffffffffff, radix: 16)
    }

    /// The last part of a /documents/… address as a file name that is safe on any phone, and always the same for the same address.
    static func cacheName(_ url: String) -> String {
        let l = String(last(url))
        var clean = l.filter { ($0.isASCII && ($0.isLetter || $0.isNumber)) || "._-".contains($0) }
        while clean.hasPrefix(".") { clean.removeFirst() }
        while clean.hasSuffix(".") { clean.removeLast() }
        if clean.isEmpty { return "file-" + hash(url) }
        if clean.count > 100 || clean != l {
            var stem = String(clean.prefix(60))
            while stem.hasSuffix(".") { stem.removeLast() }
            let ext = extension_(url)
            return (stem.isEmpty ? "file" : stem) + "-" + hash(url) + (ext.isEmpty ? "" : "." + ext)
        }
        return clean
    }

    /// "pdf" for /documents/abc.PDF; empty when the address has no ending.
    static func extension_(_ url: String) -> String {
        let l = last(url)
        guard let dot = l.lastIndex(of: ".") else { return "" }
        let ext = l[l.index(after: dot)...].lowercased()
        return (1...8).contains(ext.count) && ext.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber) }) && ext.count < l.count ? ext : ""
    }

    /// What opens it: the same kinds as the web page's viewer (GloveboxFormat.FileKind).
    static func kindOf(_ url: String) -> String {
        switch extension_(url) {
        case "png", "jpg", "jpeg", "gif", "webp", "bmp", "avif", "svg", "heic", "heif": "image"
        case "pdf": "pdf"
        case "mp4", "webm", "mov", "m4v", "ogv": "video"
        case "mp3", "m4a", "wav", "ogg", "oga", "aac", "flac": "audio"
        case "md", "markdown": "markdown"
        case "csv", "tsv": "csv"
        case "txt", "log", "json", "xml", "yml", "yaml", "ini", "cfg", "conf", "gpx", "kml": "text"
        default: "other"
        }
    }

    /// The name to show and to save under: the ending that says what the file is comes from where the server keeps it.
    static func displayName(_ name: String, _ url: String) -> String {
        let ext = extension_(url)
        var base = name.trimmingCharacters(in: .whitespacesAndNewlines)
        if base.isEmpty { base = String(last(url)) }
        // by scalar: a slash with an accent on it is one character to Swift, and still a slash in a file's name
        base = String(String.UnicodeScalarView(base.unicodeScalars.map { u -> Unicode.Scalar in
            u.properties.generalCategory == .control || "\\/:*?\"<>|".unicodeScalars.contains(u) ? "_" : u
        })).trimmingCharacters(in: .whitespaces)
        while base.hasPrefix(".") { base.removeFirst() }
        while base.hasSuffix(".") { base.removeLast() }
        base = base.trimmingCharacters(in: .whitespaces)
        if base.isEmpty { base = "Document" }
        let has = !ext.isEmpty && base.lowercased().hasSuffix("." + ext)
        var stem = has ? String(base.dropLast(ext.count + 1)) : base
        if stem.count > 96 { stem = String(stem.prefix(96)).trimmingCharacters(in: .whitespaces) }
        if ext.isEmpty { return stem.isEmpty ? "Document" : stem }
        return (stem.isEmpty ? "Document" : stem) + "." + ext
    }

    /// Whether what came down can be the document: a server that signed the phone out answers with a web page instead.
    static func plausible(_ head: Data, size: Int, url: String) -> Bool {
        if size <= 0 { return false }
        if ["html", "htm", "xml", "svg"].contains(extension_(url)) { return true }
        let start = String(decoding: head.prefix(256), as: UTF8.self).drop { $0 == "\u{FEFF}" || $0.isWhitespace }.lowercased()
        return !(start.hasPrefix("<!doctype html") || start.hasPrefix("<html"))
    }
}

/// A record added while offline, with any photos and files attached to it; it goes at the next sync. Nothing is
/// dropped silently: one the server refuses stays with the reason, for the person to see and discard.
struct OutboxItem: Identifiable {
    struct Attachment: Equatable { let name: String; let path: String }

    let id: Double
    let kind: String
    let vehicleId: Int
    /// The record as /api/app takes it.
    var body: [String: Any]
    var error: String?
    var attachments: [Attachment] = []
    /// A repeating reminder to move on once the record is stored ("Log it").
    var reminderId = 0
    /// More of them: a service goal's lines that were done with it (0.9).
    var alsoDone: [Int] = []

    var summary: String {
        let more = attachments.isEmpty ? "" : " (\(attachments.count) \(attachments.count == 1 ? "file" : "files"))"
        switch kind {
        case "fuel": return "Fuel at \(GarageParser.int(body["odometer"]))" + more
        case "odometer": return "Odometer \(GarageParser.int(body["odometer"]))" + more
        default:
            let d = GarageParser.str(body["description"])
            return (d.isEmpty ? kind.capitalized : d) + more
        }
    }

    static func write(_ items: [OutboxItem]) -> Data {
        // JSONSerialization stops the app outright on anything that isn't JSON (a NaN, say), so each item is checked first.
        let list: [[String: Any]] = items.filter { JSONSerialization.isValidJSONObject($0.body) }.map { i in
            ["v": 2, "id": i.id, "kind": i.kind, "vehicleId": i.vehicleId, "body": i.body, "error": i.error ?? "",
             "attachments": i.attachments.map { ["name": $0.name, "path": $0.path] }, "reminderId": i.reminderId, "alsoDone": i.alsoDone]
        }
        guard JSONSerialization.isValidJSONObject(list) else { return Data("[]".utf8) }
        return (try? JSONSerialization.data(withJSONObject: list)) ?? Data("[]".utf8)
    }

    /// Reads the outbox, including one written by Glovebox 0.5 or 0.6 (which kept its own field names).
    static func parse(_ data: Data) -> [OutboxItem] {
        guard let list = (try? JSONSerialization.jsonObject(with: data)) as? [Any] else { return [] }
        var seen = Set<Double>()
        return list.compactMap { $0 as? [String: Any] }.compactMap { o -> OutboxItem? in
            let kind = GarageParser.str(o["kind"])
            let vehicleId = GarageParser.int(o["vehicleId"])
            guard !kind.isEmpty, vehicleId > 0 else { return nil }
            let id = GarageParser.dbl(o["id"]) ?? 0
            let body: [String: Any]
            if GarageParser.int(o["v"]) >= 2 { body = o["body"] as? [String: Any] ?? [:] }
            else {
                var fields: [String: String] = [:]
                for (k, v) in o["fields"] as? [String: Any] ?? [:] { fields[k] = GarageParser.str(v) }
                body = upgrade(kind, fields)
            }
            let err = GarageParser.str(o["error"])
            let atts = GarageParser.list(o["attachments"]).map { Attachment(name: GarageParser.str($0["name"]), path: GarageParser.str($0["path"])) }.filter { !$0.path.isEmpty }
            let alsoDone = ((o["alsoDone"] as? [Any]) ?? []).map { GarageParser.int($0) }.filter { $0 > 0 }
            return OutboxItem(id: id, kind: kind, vehicleId: vehicleId, body: body, error: err.isEmpty ? nil : err, attachments: atts,
                              reminderId: GarageParser.int(o["reminderId"]), alsoDone: alsoDone)
        }.filter { seen.insert($0.id).inserted }
    }

    /// A record from an older outbox as /api/app takes it.
    static func upgrade(_ kind: String, _ f: [String: String]) -> [String: Any] {
        let date = Due.parseDate(f["date"]) != nil ? String(f["date"]!.prefix(10)) : Due.iso()
        let odo = Numbers.whole(f["odometer"] ?? "") ?? 0
        let tags = (f["tags"] ?? "").split(separator: " ").map(String.init)
        switch kind {
        case "fuel":
            return ["date": date, "odometer": odo, "fuelConsumed": Numbers.parse(f["fuel"] ?? "", decimalComma: false) ?? 0,
                    "cost": Numbers.parse(f["cost"] ?? "", decimalComma: false) ?? 0, "isFillToFull": f["full"] != "false", "missedFuelUp": false, "notes": f["notes"] ?? ""]
        case "service":
            return ["date": date, "odometer": odo, "description": f["description"] ?? "", "cost": Numbers.parse(f["cost"] ?? "", decimalComma: false) ?? 0, "notes": f["notes"] ?? ""]
        case "note":
            let d = f["description"] ?? ""
            return ["description": d.isEmpty ? "Note" : d, "noteText": f["text"] ?? "", "tags": tags, "pinned": false]
        default:
            return ["date": date, "odometer": odo, "notes": f["notes"] ?? "", "tags": tags]
        }
    }
}
