import Foundation

/// Where a drive stands on its way from CANary to Glovebox.
enum Stage: String {
    /// Part of it is on the phone (or nothing yet).
    case collecting = "COLLECTING"
    /// All of it is on the phone, checked, and waits to be delivered.
    case here = "HERE"
    /// Glovebox has it.
    case delivered = "DELIVERED"
}

/// A drive on its way, as the phone knows it.
struct Drive: Equatable, Identifiable {
    let id: String
    var start = 0
    var durationS = 0
    var km = 0.0
    /// The recording's own size and checksum: what the server checks the packed drive against.
    var raw = 0
    var rawCrc = ""
    /// "cnz" for a packed drive, empty for one that goes as it was recorded.
    var enc = ""
    /// What travels: its size and checksum. The size grows while the drive is being recorded or packed.
    var size = 0
    var crc = ""
    var stage = Stage.collecting
    /// How much of it is on the phone, and on the server.
    var have = 0
    var sent = 0
    /// Being recorded right now.
    var recording = false
    /// CANary knows it was delivered, so it can let go of its copy.
    var told = false
    var collectedAt = 0.0
    var deliveredAt = 0.0
    var tries = 0
    var retryAt = 0.0
    var error = ""
    /// The VIN of the car it was recorded in, empty when that car gave none. Nil: a CANary from before 0.10 doesn't say.
    var vin: String?
    /// Recorded after CANary had been unplugged, in a car that gives no VIN although the one before did.
    var unsure = false
    /// The car in Glovebox it went to, by its name.
    var wentTo = ""

    /// What the server is told about the car: its VIN, "-" for one that gives none, "?" when nobody can say. Nil: nothing.
    var car: String? { vin.map { !$0.isEmpty ? $0 : unsure ? "?" : "-" } }
}

/// A CANary this phone collects from. Times are seconds since 1970.
struct Carried: Equatable {
    let device: String
    var name = ""
    var vin = ""
    var firmware = ""
    /// The car in Glovebox its drives belong to; 0 while that isn't known.
    var vehicleId = 0
    var vehicleName = ""
    /// The person picked the car. That stands until CANary reads another VIN.
    var picked = false
    /// CANary was unplugged and hasn't read a VIN since: it may be in another car than `vehicleId`.
    var unsure = false
    /// A car that isn't in the garage yet: Glovebox's number for it, and what it makes of its VIN ("2016 BMW 435i").
    var newCar = 0
    var newCarName = ""
    /// What the server said last about where this CANary is: "vin", "setup", "not_mine", "not_yours"… Empty: it didn't (before 0.14).
    var how = ""
    var seenAt = 0.0
    var checkinAt = 0
    var checkinDelivered = false
    var checkinDeliveredAt = 0.0
    /// The vehicle profile CANary uses, whether the server needs one.
    var profile = ""
    var profileWanted = false
    /// Drives on CANary beyond the ones its last list had room for.
    var more = 0
    /// CANary's own uploads are set up for this address and car (so Wi-Fi at home works too).
    var setUpFor = ""
    /// Newest first.
    var drives: [Drive] = []
    /// Its last starts as the phone met them: which start it was (CANary counts them), and when (seconds).
    var starts: [Start] = []
    struct Start: Equatable { let boot: Int; let at: Double }

    /// How often CANary has restarted in a row, each time within two minutes of the time before: a device that cannot
    /// stay up. A start for every drive is no such row. 0 once the last one is `forget` seconds ago.
    func restarts(_ now: Double, forget: Double) -> Int {
        guard let last = starts.last, now - last.at <= forget else { return 0 }
        var first = last
        for s in starts.reversed().dropFirst() {
            let n = first.boot - s.boot
            if n <= 0 || first.at - s.at > Double(n) * 120 { break }
            first = s
        }
        return last.boot - first.boot
    }

    var here: Int { drives.filter { $0.stage == .here }.count }
    /// Finished drives that are still only on CANary.
    var waiting: Int { drives.filter { $0.stage == .collecting && !$0.recording }.count + more }
}

/// What CANary has, as GET /api/outbox says it.
struct Listed {
    var id: String
    var start = 0
    var durationS = 0
    var km = 0.0
    var raw = 0
    var state = ""
    var enc = ""
    var size = 0
    var final = false
    var crc = ""
    var rawCrc = ""
    var heldBy = ""
    var heldAt = 0
    var uploading = false
    /// A phone that is copying it right now.
    var copyingBy = ""
    /// The car it was recorded in, and whether that isn't certain; nil from a CANary before 0.10.
    var vin: String?
    var unsure = false
}

struct CanaryOutbox {
    var device: String
    var firmware = ""
    var time = 0
    var rev = 0
    var vin = ""
    var car = ""
    var driving = false
    var canSleep = false
    var awakeBecause = ""
    var profile = ""
    var debug = false
    var share = true
    var drives: [Listed] = []
    /// There are more drives than fit the list; they show up as these go.
    var more = 0
    /// Unplugged since it last read a VIN: `vin` is empty until it has read this car's.
    var unsure = false

    private static func isId(_ s: String) -> Bool {
        (6...48).contains(s.utf8.count) && s.utf8.first != UInt8(ascii: "-") && s.utf8.allSatisfy { ($0 >= 48 && $0 <= 57) || ($0 >= 65 && $0 <= 90) || ($0 >= 97 && $0 <= 122) || $0 == 45 }
    }

    static func parse(_ data: Data) -> CanaryOutbox? {
        guard let o = Json.object(data), let list = o["drives"] as? [Any] else { return nil }
        return CanaryOutbox(
            device: Json.str(o["device"]), firmware: Json.str(o["fw"]), time: Json.int(o["time"]), rev: Json.int(o["rev"]), vin: Json.str(o["vin"]).trimmingCharacters(in: .whitespaces),
            car: Json.str(o["car"]), driving: Json.bool(o["driving"]), canSleep: Json.bool(o["can_sleep"]), awakeBecause: Json.str(o["awake_because"]),
            profile: Json.str(o["profile"]), debug: Json.bool(o["debug"]), share: Json.bool(o["share"], true),
            drives: list.compactMap { $0 as? [String: Any] }.filter { isId(Json.str($0["id"])) }.map { d in
                Listed(id: Json.str(d["id"]), start: Json.int(d["start"]), durationS: Json.int(d["duration_s"]), km: { $0.isFinite ? $0 : 0 }(Json.dbl(d["distance_km"])), raw: Json.int(d["raw"]),
                       state: Json.str(d["state"]), enc: Json.str(d["enc"]), size: Json.int(d["size"]), final: Json.bool(d["final"]), crc: Json.str(d["crc"]).lowercased(), rawCrc: Json.str(d["rawcrc"]).lowercased(),
                       heldBy: Json.str(d["held_by"]), heldAt: Json.int(d["held_at"]), uploading: Json.bool(d["uploading"]), copyingBy: Json.str(d["copying_by"]),
                       vin: d["vin"] == nil ? nil : Json.str(d["vin"]).trimmingCharacters(in: .whitespaces), unsure: Json.bool(d["unsure"]))
            },
            more: Json.int(o["more"]), unsure: Json.bool(o["unsure"]))
    }
}

/// The phone's own copy of what it carries from CANary to Glovebox: drives (whole or in part), the last check-in
/// and the vehicle profile, in plain files that survive the app being closed, the phone restarting and a
/// connection dropping in the middle of a piece. Nothing here needs the car or the internet.
///
///     <root>/<device>/index.json      what is known about each drive
///     <root>/<device>/<drive>.part    what has been collected of one so far
///     <root>/<device>/<drive>.drive   all of it, its checksum right
///     <root>/<device>/checkin.json    CANary's last check-in, as it said it
///     <root>/<device>/profile-<hash>  the vehicle profile it uses
///
/// Plain Swift. The same as the Android app's `CourierStore.kt`; change both together.
final class CourierStore: @unchecked Sendable {
    private static let keepDelivered = 60
    private let root: URL
    private let clock: () -> Double
    private let lock = NSRecursiveLock()
    private var known: [(id: String, c: Carried)] = []
    /// Called with everything after each change, from whichever thread made it.
    var onChange: (([Carried]) -> Void)?

    init(_ root: URL, clock: @escaping () -> Double = { Date().timeIntervalSince1970 }) {
        self.root = root
        self.clock = { (clock() * 1000).rounded() / 1000 } // to the millisecond, as it is kept
        for d in ((try? FileManager.default.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)) ?? []).sorted(by: { $0.lastPathComponent < $1.lastPathComponent }) {
            if let c = load(d) { known.append((c.device, c)) }
        }
    }

    private func locked<T>(_ body: () -> T) -> T {
        lock.lock()
        defer { lock.unlock() }
        return body()
    }

    func get(_ device: String) -> Carried? { locked { known.first { $0.id == device }?.c } }
    func all() -> [Carried] { locked { known.map(\.c) } }

    private static func isDevice(_ s: String) -> Bool {
        (3...41).contains(s.utf8.count) && s.utf8.allSatisfy { ($0 >= 48 && $0 <= 57) || ($0 >= 65 && $0 <= 90) || ($0 >= 97 && $0 <= 122) || $0 == 45 || $0 == 95 } && s.first != "-" && s.first != "_"
    }

    private func dir(_ device: String) -> URL { root.appendingPathComponent(device, isDirectory: true) }
    private func part(_ device: String, _ id: String) -> URL { dir(device).appendingPathComponent("\(id).part") }
    func file(_ device: String, _ id: String) -> URL { dir(device).appendingPathComponent("\(id).drive") }
    private func checkinFile(_ device: String) -> URL { dir(device).appendingPathComponent("checkin.json") }
    func profileFile(_ device: String, _ hash: String) -> URL { dir(device).appendingPathComponent("profile-\(hash)") }
    private func size(_ url: URL) -> Int { ((try? FileManager.default.attributesOfItem(atPath: url.path))?[.size] as? NSNumber)?.intValue ?? 0 }
    private func exists(_ url: URL) -> Bool { FileManager.default.fileExists(atPath: url.path) }
    private func remove(_ url: URL) { try? FileManager.default.removeItem(at: url) }

    /// Changes what is known about a device and keeps it. Returns the new state.
    @discardableResult
    private func change(_ device: String, keep: Bool = true, _ block: (inout Carried) -> Void) -> Carried {
        let (after, all): (Carried, [Carried]?) = locked {
            let at = known.firstIndex { $0.id == device }
            var c = at.map { known[$0].c } ?? Carried(device: device)
            let before = c
            block(&c)
            guard Self.isDevice(device), at == nil || c != before else { return (c, nil) }
            if let at { known[at].c = c } else { known.append((device, c)) }
            if keep { save(c) }
            return (c, known.map(\.c))
        }
        if let all { onChange?(all) }
        return after
    }

    private func drive(_ device: String, _ id: String, keep: Bool = true, _ block: (inout Drive) -> Void) {
        change(device, keep: keep) { c in
            if let i = c.drives.firstIndex(where: { $0.id == id }) { block(&c.drives[i]) }
        }
    }

    // MARK: what CANary says

    /// Takes in the device's list: new drives, sizes that grew, drives it no longer has.
    @discardableResult
    func listed(_ box: CanaryOutbox) -> Carried {
        change(box.device) { c in
            var list: [String: (at: Int, l: Listed)] = [:]
            for (i, l) in box.drives.enumerated() where list[l.id] == nil { list[l.id] = (i, l) }
            var drives: [Drive] = []
            for d in c.drives {
                if let l = list[d.id]?.l {
                    drives.append(Self.with(d, l))
                } else if box.more > 0 {
                    drives.append(d)
                } else if d.stage != .collecting {
                    var x = d
                    x.recording = false
                    x.told = d.told || d.stage == .delivered
                    drives.append(x)
                } else {
                    remove(part(c.device, d.id)) // it went another way (Wi-Fi, another phone): nothing to collect
                }
            }
            let before = Set(c.drives.map(\.id))
            for l in box.drives where !before.contains(l.id) && !drives.contains(where: { $0.id == l.id }) { drives.append(Self.with(Drive(id: l.id), l)) }
            // newest first, by CANary's own order for what it has; delivered ones it no longer lists follow by date
            let order = drives.enumerated().sorted { a, b in
                let x = list[a.element.id]?.at ?? Int.max, y = list[b.element.id]?.at ?? Int.max
                return x != y ? x < y : a.element.start != b.element.start ? a.element.start > b.element.start : a.offset < b.offset
            }.map(\.element)
            let old = Set(order.filter { $0.stage == .delivered }.dropFirst(Self.keepDelivered).filter { list[$0.id] == nil }.map(\.id))
            // another VIN than before: whatever was known or picked about the car is about the last one
            if box.vin.count == 17, c.vin.count == 17, box.vin.uppercased() != c.vin.uppercased() {
                c.vehicleId = 0
                c.vehicleName = ""
                c.picked = false
                c.newCar = 0
                c.newCarName = ""
                c.how = ""
            }
            if !box.vin.isEmpty { c.vin = box.vin }
            c.unsure = box.unsure
            c.firmware = box.firmware
            c.seenAt = clock()
            if !box.profile.isEmpty { c.profile = box.profile }
            c.more = box.more
            c.drives = order.filter { !old.contains($0.id) }
        }
    }

    private static func with(_ d: Drive, _ l: Listed) -> Drive {
        var x = d
        x.vin = l.vin ?? d.vin
        x.unsure = l.unsure
        if d.stage != .collecting {
            x.recording = false
            return x
        }
        x.start = l.start
        x.durationS = l.durationS
        x.km = l.km
        x.raw = l.raw
        x.rawCrc = l.rawCrc
        x.enc = l.enc
        x.size = l.size
        x.crc = l.crc
        x.recording = l.state == "recording"
        return x
    }

    func named(_ device: String, _ name: String) { change(device) { if !name.isEmpty { $0.name = name } } }

    /// CANary said which start this is and how long it has been up.
    func started(_ device: String, boot: Int, uptime: Int) {
        let at = clock() - Double(uptime)
        change(device) {
            if boot <= 0 || $0.starts.last?.boot == boot { return }
            // a lower number: another device's count, or it was reset
            $0.starts = Array(($0.starts.filter { $0.boot < boot } + [Carried.Start(boot: boot, at: at)]).suffix(8))
        }
    }

    /// Which car in Glovebox this CANary's drives belong to.
    func belongsTo(_ device: String, vehicleId: Int, name: String, picked: Bool) {
        change(device) {
            if $0.vehicleId == vehicleId {
                if !name.isEmpty { $0.vehicleName = name }
                $0.picked = $0.picked || picked
            } else {
                $0.vehicleId = vehicleId
                $0.vehicleName = name
                $0.picked = picked
                $0.checkinDelivered = false
                $0.newCar = 0
                $0.newCarName = ""
            }
        }
    }

    /// What the server made of the last check-in: the car CANary is in, or one that isn't in the garage yet.
    func placed(_ device: String, vehicleId: Int, name: String, how: String, newCar: Int = 0, newCarName: String = "") {
        change(device) {
            $0.picked = $0.picked && $0.vehicleId == vehicleId
            $0.vehicleId = vehicleId
            $0.vehicleName = name
            $0.how = how
            $0.newCar = newCar
            $0.newCarName = newCarName
        }
    }

    func setUp(_ device: String, _ target: String) { change(device) { $0.setUpFor = target } }

    // MARK: collecting

    /// How much of a drive is on the phone.
    func have(_ device: String, _ id: String) -> Int { locked { size(part(device, id)) } }

    /// Adds what came for a drive at `from`; returns how much there is now. A piece that doesn't fit at the end
    /// (the answer to a request made before a drop) changes nothing.
    func append(_ device: String, _ id: String, from: Int, _ bytes: Data) -> Int {
        let now: Int = locked {
            let f = part(device, id)
            if from == size(f), !bytes.isEmpty {
                if let h = try? FileHandle(forWritingTo: f) {
                    h.seekToEndOfFile()
                    h.write(bytes)
                    try? h.close()
                } else {
                    try? FileManager.default.createDirectory(at: f.deletingLastPathComponent(), withIntermediateDirectories: true)
                    try? bytes.write(to: f)
                }
            }
            return size(f)
        }
        // kept in memory only: the file's length is the truth, and writing the list for every piece would be a lot of writing
        drive(device, id, keep: false) { $0.have = now }
        return now
    }

    /// All of a drive has come: true when its checksum is right. Otherwise what came is thrown away and it starts over.
    func finish(_ device: String, _ id: String) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard let d = get(device)?.drives.first(where: { $0.id == id }) else { return false }
        let f = part(device, id)
        let whole = size(f) == d.size
        // a drive that goes as it was recorded has no checksum of its own: its size is all there is to go by
        if whole && (d.crc.isEmpty ? d.enc.isEmpty : Crc32.of(f) == d.crc) {
            remove(file(device, id))
            guard (try? FileManager.default.moveItem(at: f, to: file(device, id))) != nil else { return false }
            drive(device, id) {
                $0.stage = .here
                $0.have = $0.size
                $0.collectedAt = clock()
                $0.recording = false
                $0.tries = 0
                $0.retryAt = 0
                $0.error = ""
            }
            return true
        }
        remove(f)
        drive(device, id) {
            $0.have = 0
            $0.tries += 1
        }
        return false
    }

    /// Throws away what there is of a drive, to collect it again.
    func startOver(_ device: String, _ id: String, _ why: String) {
        locked {
            remove(part(device, id))
            remove(file(device, id))
        }
        drive(device, id) {
            $0.stage = .collecting
            $0.have = 0
            $0.sent = 0
            $0.tries += 1
            $0.error = why
        }
    }

    func checkin(_ device: String, _ json: Data, at: Int) {
        locked { write(checkinFile(device), json) }
        change(device) {
            $0.checkinAt = at
            $0.checkinDelivered = false
        }
    }

    func checkinData(_ device: String) -> Data? { locked { try? Data(contentsOf: checkinFile(device)) } }

    func hasProfile(_ device: String, _ hash: String) -> Bool { !hash.isEmpty && exists(profileFile(device, hash)) }

    /// Keeps the vehicle profile if it is the one its `hash` says (FNV-1a over the text, as CANary makes it).
    func profile(_ device: String, _ hash: String, _ bytes: Data) -> Bool {
        guard Self.fnv(bytes) == hash else { return false }
        locked {
            for f in (try? FileManager.default.contentsOfDirectory(at: dir(device), includingPropertiesForKeys: nil)) ?? [] where f.lastPathComponent.hasPrefix("profile-") { remove(f) }
            write(profileFile(device, hash), bytes)
        }
        return true
    }

    // MARK: delivering

    func checkinDelivered(_ device: String, at: Int, haveProfile: Bool) {
        change(device) {
            // a newer check-in may have come in while this one was on its way
            $0.checkinDelivered = $0.checkinAt == at
            $0.checkinDeliveredAt = clock()
            $0.profileWanted = !haveProfile
        }
    }

    func profileDelivered(_ device: String) { change(device) { $0.profileWanted = false } }

    func sent(_ device: String, _ id: String, _ bytes: Int) { drive(device, id) { $0.sent = bytes } }

    func delivered(_ device: String, _ id: String, wentTo: String = "") {
        drive(device, id) {
            $0.stage = .delivered
            $0.deliveredAt = clock()
            $0.recording = false
            $0.error = ""
            $0.retryAt = 0
            $0.wentTo = wentTo
        }
        locked {
            remove(file(device, id))
            remove(part(device, id))
        }
    }

    func failed(_ device: String, _ id: String, _ why: String, retryIn: Double) {
        drive(device, id) {
            $0.tries += 1
            $0.error = why
            $0.retryAt = clock() + retryIn
        }
    }

    /// Not now: someone else is sending it. Nothing is wrong with it, so it isn't a failed try.
    func later(_ device: String, _ id: String, _ why: String, in seconds: Double) {
        drive(device, id) {
            $0.error = why
            $0.retryAt = clock() + seconds
        }
    }

    /// Try everything again now: the person asked, or whatever was in the way is gone.
    func retryNow() {
        for c in all() { change(c.device) { x in for i in x.drives.indices { x.drives[i].retryAt = 0 } } }
    }

    /// Drives the server already has (they came over Wi-Fi, or through another phone): no need to collect them.
    func serverHas(_ device: String, _ ids: Set<String>) {
        for d in get(device)?.drives ?? [] where ids.contains(d.id) && d.stage != .delivered { delivered(device, d.id) }
    }

    /// CANary was told about these.
    func told(_ device: String, _ ids: Set<String>) {
        change(device) { c in for i in c.drives.indices where ids.contains(c.drives[i].id) && c.drives[i].stage == .delivered { c.drives[i].told = true } }
    }

    func forget(_ device: String) {
        let all: [Carried] = locked {
            known.removeAll { $0.id == device }
            if Self.isDevice(device) { remove(dir(device)) }
            return known.map(\.c)
        }
        onChange?(all)
    }

    /// Bytes of drives on the phone.
    func bytes() -> Int {
        guard let e = FileManager.default.enumerator(at: root, includingPropertiesForKeys: nil) else { return 0 }
        return e.reduce(0) { $0 + (($1 as? URL).map(size) ?? 0) }
    }

    // MARK: files

    private func write(_ url: URL, _ data: Data) {
        try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? data.write(to: url, options: .atomic)
    }

    private func save(_ c: Carried) {
        let drives: [[String: Any]] = c.drives.map { d in
            var j: [String: Any] = ["id": d.id, "start": d.start, "durationS": d.durationS, "km": d.km, "raw": d.raw, "rawCrc": d.rawCrc, "enc": d.enc, "size": d.size, "crc": d.crc, "stage": d.stage.rawValue,
             "sent": d.sent, "told": d.told, "collectedAt": d.collectedAt, "deliveredAt": d.deliveredAt, "tries": d.tries, "retryAt": d.retryAt, "error": d.error]
            if let vin = d.vin { j["vin"] = vin }
            if d.unsure { j["unsure"] = true }
            if !d.wentTo.isEmpty { j["wentTo"] = d.wentTo }
            return j
        }
        write(dir(c.device).appendingPathComponent("index.json"), Json.data([
            "device": c.device, "name": c.name, "vin": c.vin, "firmware": c.firmware, "vehicleId": c.vehicleId, "vehicleName": c.vehicleName, "picked": c.picked, "seenAt": c.seenAt,
            "checkinAt": c.checkinAt, "checkinDelivered": c.checkinDelivered, "checkinDeliveredAt": c.checkinDeliveredAt, "profile": c.profile, "profileWanted": c.profileWanted, "more": c.more,
            "setUpFor": c.setUpFor, "drives": drives, "starts": c.starts.map { [Double($0.boot), $0.at] },
            "unsure": c.unsure, "newCar": c.newCar, "newCarName": c.newCarName, "how": c.how,
        ] as [String: Any]))
    }

    private func load(_ d: URL) -> Carried? {
        let device = d.lastPathComponent
        guard Self.isDevice(device), (try? FileManager.default.attributesOfItem(atPath: d.path))?[.type] as? FileAttributeType == .typeDirectory else { return nil }
        guard let data = try? Data(contentsOf: d.appendingPathComponent("index.json")), let o = Json.object(data) else { return Carried(device: device) }
        var c = Carried(device: device, name: Json.str(o["name"]), vin: Json.str(o["vin"]), firmware: Json.str(o["firmware"]), vehicleId: Json.int(o["vehicleId"]), vehicleName: Json.str(o["vehicleName"]),
                        picked: Json.bool(o["picked"]), seenAt: Json.dbl(o["seenAt"]), checkinAt: Json.int(o["checkinAt"]), checkinDelivered: Json.bool(o["checkinDelivered"]),
                        checkinDeliveredAt: Json.dbl(o["checkinDeliveredAt"]), profile: Json.str(o["profile"]), profileWanted: Json.bool(o["profileWanted"]), more: Json.int(o["more"]), setUpFor: Json.str(o["setUpFor"]))
        c.unsure = Json.bool(o["unsure"])
        c.newCar = Json.int(o["newCar"])
        c.newCarName = Json.str(o["newCarName"])
        c.how = Json.str(o["how"])
        c.starts = (o["starts"] as? [Any] ?? []).compactMap { $0 as? [Any] }.filter { $0.count == 2 }.map { Carried.Start(boot: Json.int($0[0]), at: Json.dbl($0[1])) }
        c.drives = (o["drives"] as? [Any] ?? []).compactMap { $0 as? [String: Any] }.map { j in
            let id = Json.str(j["id"])
            var stage = Stage(rawValue: Json.str(j["stage"])) ?? .collecting
            if stage == .here && !exists(file(device, id)) { stage = .collecting } // cleared by the system, or a restore
            var d = Drive(id: id, start: Json.int(j["start"]), durationS: Json.int(j["durationS"]), km: Json.dbl(j["km"]), raw: Json.int(j["raw"]), rawCrc: Json.str(j["rawCrc"]), enc: Json.str(j["enc"]),
                         size: Json.int(j["size"]), crc: Json.str(j["crc"]), stage: stage, have: stage == .collecting ? size(part(device, id)) : Json.int(j["size"]), sent: Json.int(j["sent"]), recording: false,
                         told: Json.bool(j["told"]), collectedAt: Json.dbl(j["collectedAt"]), deliveredAt: Json.dbl(j["deliveredAt"]), tries: Json.int(j["tries"]), retryAt: Json.dbl(j["retryAt"]), error: Json.str(j["error"]))
            if j["vin"] != nil { d.vin = Json.str(j["vin"]) }
            d.unsure = Json.bool(j["unsure"])
            d.wentTo = Json.str(j["wentTo"])
            return d
        }
        return c
    }

    static func fnv(_ bytes: Data) -> String {
        var h: UInt32 = 2_166_136_261
        for b in bytes { h = (h ^ UInt32(b)) &* 16_777_619 }
        return Crc32.hex(h)
    }
}

/// The checksum CANary, the server and zip files use.
enum Crc32 {
    private static let table: [UInt32] = (0..<256).map { n in (0..<8).reduce(UInt32(n)) { c, _ in c & 1 != 0 ? 0xEDB8_8320 ^ (c >> 1) : c >> 1 } }

    static func add(_ crc: UInt32, _ data: Data) -> UInt32 {
        table.withUnsafeBufferPointer { t in
            data.withUnsafeBytes { p in
                var c = ~crc
                for b in p { c = t[Int((c ^ UInt32(b)) & 0xFF)] ^ (c >> 8) }
                return ~c
            }
        }
    }

    static func of(_ data: Data) -> UInt32 { add(0, data) }

    static func of(_ file: URL) -> String? {
        guard let h = try? FileHandle(forReadingFrom: file) else { return nil }
        defer { try? h.close() }
        var c: UInt32 = 0
        while true {
            let d = h.readData(ofLength: 65536)
            if d.isEmpty { return hex(c) }
            c = add(c, d)
        }
    }

    static func hex(_ v: UInt32) -> String {
        let s = String(v, radix: 16)
        return String(repeating: "0", count: 8 - s.count) + s
    }
}
