import Foundation

/// The Glovebox server, as the deliverer sees it.
protocol GloveboxServer {
    func send(_ method: String, _ path: String, contentType: String?, body: Data?) async -> ServerAnswer
}

/// `status` 0: it couldn't be reached at all, and `body` says why.
struct ServerAnswer {
    let status: Int
    let body: Data
    init(_ status: Int, _ body: Data) { self.status = status; self.body = body }
    init(_ status: Int, _ text: String) { self.init(status, Data(text.utf8)) }
    var json: [String: Any] { Json.object(body) ?? [:] }
    var text: String { String(decoding: body, as: UTF8.self) }
}

/// Why nothing more can be delivered right now.
enum Blocked: String {
    case nothing = "NOTHING"
    /// The phone is offline, or the server can't be reached or is having trouble. Goes on by itself.
    case offline = "OFFLINE"
    /// The phone's sign-in no longer works.
    case signedOut = "SIGNED_OUT"
    /// The person can see the car but not change it.
    case notAllowed = "NOT_ALLOWED"
    /// CANary is switched off on the server.
    case canaryOff = "CANARY_OFF"
    /// It isn't known which car this CANary is in.
    case noCar = "NO_CAR"
}

struct Delivery: Equatable {
    var busy = false
    var drive = ""
    var sent = 0
    var size = 0
    var blocked = Blocked.nothing
    /// The server's own words, when it said something.
    var detail = ""
}

/// Something the server said that its person should hear about.
enum CarNews: Equatable {
    /// CANary was in `from` and is in `to` now; its drives go there.
    case moved(device: String, from: String, to: String)
    /// CANary is in a car that isn't in the garage: Glovebox's number for it, and what it makes of its VIN.
    case newCar(device: String, id: Int, name: String)
}

/// Brings what the phone carries to Glovebox: check-ins first, then drives, newest first, each going on from
/// where the server says it stopped. Works with or without the car nearby. A server that can't be reached, or
/// says it is busy, ends the round; whoever runs it tries again later.
///
/// Which car something belongs to is the server's to say, by the VIN CANary read (0.14): the phone only passes on what
/// it knows, for each drive its own. An older server goes by the car the phone names. A drive that someone else is
/// sending, or that is of a car this account may not add to, waits by itself and never holds up the others.
///
/// Plain Swift. The same as the Android app's `Deliverer.kt`; change both together.
final class Deliverer {
    /// Under the 1 MB many reverse proxies allow unless told otherwise.
    private static let fullChunk = 768 * 1024
    private static let smallestChunk = 32 * 1024
    /// One round at a time, whoever starts it: two would send the same drive twice.
    private static let round = Turn()

    private struct Stop: Error { let blocked: Blocked; let detail: String }

    private let store: CourierStore
    private let server: GloveboxServer
    private let phone: String
    private let clock: () -> Double
    private let progress: (Delivery) -> Void
    private let news: (CarNews) -> Void
    private var chunk = Deliverer.fullChunk
    /// The server works out the car by itself (0.14); nil until it was asked.
    private var byVin: Bool?

    init(_ store: CourierStore, _ server: GloveboxServer, phone: String, clock: @escaping () -> Double = { Date().timeIntervalSince1970 }, progress: @escaping (Delivery) -> Void = { _ in },
         news: @escaping (CarNews) -> Void = { _ in }) {
        self.store = store
        self.server = server
        self.phone = phone
        self.clock = clock
        self.progress = progress
        self.news = news
    }

    private static func enc(_ s: String) -> String { s.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? s }

    /// Delivers what there is. Says what got in the way, if anything.
    func run() async -> Delivery {
        await Self.round.take()
        defer { Self.round.give() }
        var last = Delivery()
        for c in store.all() where hasWork(c) {
            do {
                try await device(c.device)
                last = Delivery()
            } catch let s as Stop {
                Trace.log("deliver", "stopped: \(s.blocked.rawValue) \(s.detail)")
                last = Delivery(blocked: s.blocked, detail: s.detail)
            } catch {
                last = Delivery(blocked: .offline, detail: "interrupted")
            }
            if last.blocked == .offline || last.blocked == .signedOut { break }
        }
        progress(last)
        return last
    }

    /// Whether there is anything of this CANary's to deliver now.
    func hasWork(_ c: Carried) -> Bool {
        (c.checkinAt > 0 && !c.checkinDelivered) || (c.profileWanted && store.hasProfile(c.device, c.profile)) || c.drives.contains { $0.stage == .here && $0.retryAt <= clock() }
    }

    private func device(_ id: String) async throws {
        guard let c = store.get(id) else { return }
        if c.vehicleId <= 0, try await !findsTheCar() { throw Stop(blocked: .noCar, detail: "") }
        if c.checkinAt > 0 && !c.checkinDelivered { try await checkin(c) }
        if let now = store.get(id), now.profileWanted, store.hasProfile(id, now.profile) { try await profile(now) }
        // looked up again each time: a newer drive may have come in meanwhile
        while let now = store.get(id), let d = now.drives.first(where: { $0.stage == .here && $0.retryAt <= clock() }) {
            try Task.checkCancellation()
            try await drive(now, d)
        }
    }

    private func findsTheCar() async throws -> Bool {
        if let byVin { return byVin }
        let a = await server.send("GET", "/api/canary/hello", contentType: nil, body: nil)
        try check(a)
        let yes = Json.int(a.json["routes_by_vin"]) > 0
        byVin = yes
        return yes
    }

    private func checkin(_ c: Carried) async throws {
        guard let text = store.checkinData(c.device) else { return }
        let a = await server.send("POST", "/api/canary/checkin?vehicleId=\(c.vehicleId)&via=phone&at=\(c.checkinAt)&phone=\(Self.enc(phone))", contentType: "application/json", body: text)
        if notYours(a) {
            // it is in someone else's car; the drives it made elsewhere still go where they belong
            store.placed(c.device, vehicleId: 0, name: Json.str(a.json["vehicle"]), how: "not_yours")
            store.checkinDelivered(c.device, at: c.checkinAt, haveProfile: true)
            Trace.log("deliver", "check-in of \(c.device): its car isn't this account's to add to")
            return
        }
        try check(a)
        if a.status != 200 { throw Stop(blocked: .offline, detail: said(a)) }
        let o = a.json
        whereItIs(c, o)
        store.checkinDelivered(c.device, at: c.checkinAt, haveProfile: Json.bool(o["have_profile"], true))
        let car = o["vehicle_id"] == nil ? c.vehicleId : Json.int(o["vehicle_id"]), how = Json.str(o["how"])
        Trace.log("deliver", "check-in of \(c.device) for car \(car) (\(how.isEmpty ? "as the phone said" : how)), \(Int(clock()) - c.checkinAt) s old: taken")
    }

    /// The car the server filed the check-in under, and what about that is news.
    private func whereItIs(_ c: Carried, _ o: [String: Any]) {
        let how = Json.str(o["how"]), id = Json.int(o["vehicle_id"]), name = Json.str(o["vehicle"])
        if how.isEmpty { return }
        let new = o["new_car"] as? [String: Any]
        if id > 0 {
            store.placed(c.device, vehicleId: id, name: name, how: how)
        } else if let new {
            store.placed(c.device, vehicleId: 0, name: "", how: how, newCar: Json.int(new["id"]), newCarName: Json.str(new["name"]))
        } else {
            store.placed(c.device, vehicleId: 0, name: "", how: how)
        }
        let left = Json.str((o["moved_from"] as? [String: Any])?["vehicle"])
        if let new, Json.int(new["id"]) != c.newCar {
            news(.newCar(device: c.device, id: Json.int(new["id"]), name: Json.str(new["name"])))
        } else if !left.isEmpty, !name.isEmpty {
            news(.moved(device: c.device, from: left, to: name))
        }
    }

    private func profile(_ c: Carried) async throws {
        guard let data = try? Data(contentsOf: store.profileFile(c.device, c.profile)) else { return }
        let a = await server.send("PUT", "/api/canary/profile?hash=\(c.profile)", contentType: "application/json", body: data)
        try check(a)
        if a.status == 200 { store.profileDelivered(c.device) }
        Trace.log("deliver", "profile \(c.profile): \(a.status)")
    }

    private func drive(_ c: Carried, _ d: Drive) async throws {
        let file = store.file(c.device, d.id)
        let size = ((try? FileManager.default.attributesOfItem(atPath: file.path))?[.size] as? NSNumber)?.intValue ?? 0
        if size <= 0 { return store.startOver(c.device, d.id, "its copy on the phone is gone") }
        let packed = !d.enc.isEmpty
        let base = "/api/canary/trips/\(d.id)"
        let car = "vehicleId=\(c.vehicleId)&device=\(Self.enc(c.device))\(d.car.map { "&vin=" + Self.enc($0) } ?? "")&phone=\(Self.enc(phone))"
        let st = await server.send("GET", "\(base)/status?\(car)\(packed ? "&enc=\(d.enc)" : "")", contentType: nil, body: nil)
        if setAside(c, d, st) { return }
        try check(st)
        if st.status != 200 { throw Stop(blocked: .offline, detail: said(st)) }
        if Json.bool(st.json["complete"]) { return done(c, d, Json.bool(st.json["kept"], true) ? "was there already" : "was of a car that isn't yours and not kept", st.json) }
        var at = min(max(Json.int(st.json["received"]), 0), size)
        progress(Delivery(busy: true, drive: d.id, sent: at, size: size))
        var stuck = 0
        while true {
            try Task.checkCancellation()
            guard let body = Self.piece(file, at, min(chunk, size - at)) else { return store.startOver(c.device, d.id, "its copy on the phone can't be read") }
            let a = await server.send("POST", "\(base)/chunk?\(car)&offset=\(at)&total=\(size)&crc=\(Crc32.hex(Crc32.of(body)))&start=\(d.start)" +
                (packed ? "&enc=\(d.enc)&rawsize=\(d.raw)&rawcrc=\(d.rawCrc)" : ""), contentType: "application/octet-stream", body: body)
            if a.status == 413 && chunk > Self.smallestChunk { // something in between takes less at once
                chunk /= 2
                Trace.log("deliver", "413: pieces of \(chunk / 1024) KB from now on")
                continue
            }
            if a.status == 422 {
                // it doesn't unpack to the recording: collect it again, once; after that it waits a day
                Trace.log("deliver", "\(d.id) did not unpack on the server")
                if d.tries < 1 { store.startOver(c.device, d.id, "it didn't unpack on the server") } else { store.failed(c.device, d.id, "Glovebox couldn't unpack it", retryIn: 24 * 3600) }
                return
            }
            if setAside(c, d, a) { return }
            try check(a)
            let o = a.json
            if a.status == 200 && Json.bool(o["complete"]) { return done(c, d, Json.bool(o["kept"], true) ? "arrived" : "was of another car and not kept", o) }
            if a.status != 200 && a.status != 400 { throw Stop(blocked: .offline, detail: said(a)) }
            let now = o["received"] == nil ? at : min(max(Json.int(o["received"]), 0), size)
            if now <= at {
                stuck += 1
                if stuck >= 4 { return store.failed(c.device, d.id, said(a), retryIn: 30 * 60) }
            } else {
                stuck = 0
            }
            at = now
            store.sent(c.device, d.id, at)
            progress(Delivery(busy: true, drive: d.id, sent: at, size: size))
        }
    }

    /// This one drive has to wait, and the others go on: someone else is sending it, or it is of a car that isn't this
    /// account's to add to.
    private func setAside(_ c: Carried, _ d: Drive, _ a: ServerAnswer) -> Bool {
        let o = a.json
        if a.status == 409, Json.str(o["code"]) == "busy" {
            let by = Json.str(o["by"])
            let wait = min(600, max(5, o["retry_s"] == nil ? 90 : Json.int(o["retry_s"])))
            Trace.log("deliver", "\(d.id) is on its way from \(by); again in \(wait) s")
            store.later(c.device, d.id, "Being sent by \(LinkCodec.shownPhone(by))", in: Double(wait))
            return true
        }
        if notYours(a) {
            Trace.log("deliver", "\(d.id) is of a car that isn't this account's to add to")
            let car = Json.str(o["vehicle"])
            store.failed(c.device, d.id, "Made in the \(car.isEmpty ? "car of someone else" : car), which isn't shared with you", retryIn: 24 * 3600)
            return true
        }
        return false
    }

    private func notYours(_ a: ServerAnswer) -> Bool { a.status == 403 && Json.str(a.json["code"]) == "not_yours" }

    private func done(_ c: Carried, _ d: Drive, _ how: String, _ answer: [String: Any]) {
        let car = Json.str(answer["vehicle"])
        store.delivered(c.device, d.id, wentTo: car.isEmpty ? Json.str((answer["new_car"] as? [String: Any])?["name"]) : car)
        let id = Json.int(answer["vehicle_id"])
        Trace.log("deliver", "\(d.id) \(how)\(id > 0 ? " on car \(id)" : "")")
        progress(Delivery(busy: true, drive: d.id, sent: d.size, size: d.size))
    }

    private static func piece(_ file: URL, _ from: Int, _ length: Int) -> Data? {
        guard let h = try? FileHandle(forReadingFrom: file) else { return nil }
        defer { try? h.close() }
        h.seek(toFileOffset: UInt64(from))
        let d = h.readData(ofLength: length)
        return d.count == length ? d : nil
    }

    private func said(_ a: ServerAnswer) -> String {
        if a.status == 0 { return a.text }
        let o = a.json
        let s = Json.str(o["error"]).isEmpty ? Json.str(o["message"]) : Json.str(o["error"])
        return s.isEmpty ? "HTTP \(a.status)" : s
    }

    /// What stops everything, not just this request.
    private func check(_ a: ServerAnswer) throws {
        // Glovebox answers in JSON; anything else came from something in between (a proxy, a firewall, a login page)
        let ours = a.body.first { $0 > 0x20 } == UInt8(ascii: "{")
        switch a.status {
        case 0: throw Stop(blocked: .offline, detail: a.text)
        case 401: throw Stop(blocked: .signedOut, detail: "")
        case 200..<400 where !ours, 403 where !ours, 404 where !ours: throw Stop(blocked: .offline, detail: "something in front of the server answered in its place, HTTP \(a.status)")
        case 403: throw Stop(blocked: .notAllowed, detail: said(a))
        case 404: throw said(a).contains("no such vehicle") ? Stop(blocked: .noCar, detail: "") : Stop(blocked: .canaryOff, detail: said(a))
        case 429, 500...: throw Stop(blocked: .offline, detail: said(a))
        default: return
        }
    }
}
