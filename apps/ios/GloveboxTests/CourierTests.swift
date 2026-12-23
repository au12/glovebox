import XCTest

/// A CANary that never was: speaks the link as the device does, and misbehaves on request. The same tests as the
/// Android app's `CourierTest.kt`.
private final class FakeCanary: @unchecked Sendable {
    let lock = NSRecursiveLock()
    var drives: [(id: String, bytes: Data)]
    let old: Bool
    var hangUpAfterPieces = Int.max
    var lateFor = 0.0
    var damageOnce = false
    var held: [String: String] = [:]
    var copying: [String: String] = [:]
    var askedBy = Set<String>()
    var delivered = Set<String>()
    var asked: [String] = []
    var growing: String?
    var grown = 0
    var clock = 0
    var firmware = "0.8.0"
    /// The car it is in, and for a CANary since 0.10 the car each drive was made in.
    var vin = "3VV2B7AX5JM012345"
    var unsure = false
    var vins: [String: String] = [:]
    /// One phone at a time (0.10): who has it, nil for nobody; `onePhone` false for a CANary from before.
    var onePhone = false
    var seat: String?
    let profile = Data(#"{"id":"fake","monitors":[]}"#.utf8)

    init(_ drives: [(String, Data)], old: Bool = false) {
        self.drives = drives.map { (id: $0.0, bytes: $0.1) }
        self.old = old
    }

    func with<T>(_ f: () -> T) -> T {
        lock.lock()
        defer { lock.unlock() }
        return f()
    }

    /// One connection to it.
    final class Line: LinkPipe, @unchecked Sendable {
        let canary: FakeCanary
        weak var session: LinkSession?
        private let queue = DispatchQueue(label: "fake canary")
        private let assembler = LinkCodec.Assembler()
        private var pieces = 0
        private var _up = true
        let pieceSize = 100
        init(_ c: FakeCanary) { canary = c }
        var up: Bool {
            get { canary.with { _up } }
            set { canary.with { _up = newValue } }
        }

        func write(_ piece: Data) async -> Bool {
            guard up else { return false }
            queue.async { if let (k, b) = self.assembler.feed(piece) { self.handle(k, b) } }
            return true
        }

        private func say(_ kind: Character, _ payload: Data) {
            for p in LinkCodec.pieces(kind: kind, payload: payload, pieceSize: 244) {
                guard up else { return }
                pieces += 1
                if pieces > canary.with({ canary.hangUpAfterPieces }) {
                    canary.with { canary.hangUpAfterPieces = Int.max }
                    up = false
                    session?.close()
                    return
                }
                session?.feed(p)
            }
        }

        private func handle(_ kind: Character, _ b: Data) {
            let text = String(decoding: b, as: UTF8.self)
            switch kind {
            case "P": say("p", Data((text.hasPrefix("setup\n") || text.hasPrefix("code 123456") ? "ok canary-fake01\nFake" : "no wrong pairing code").utf8))
            case "A":
                let r = canary.answer(text)
                say("a", Data("\(r.0)\n\(r.1)\n\n".utf8) + r.2)
            case "Q":
                let nl = text.firstIndex(of: "\n")!
                let r = canary.answer(String(text[text.index(after: nl)...]))
                let reply = Data("\(text[..<nl])\n\(r.0)\n\(r.1)\n\n".utf8) + r.2
                let late = canary.with { () -> Double in let l = canary.lateFor; canary.lateFor = 0; return l }
                if late > 0 { queue.asyncAfter(deadline: .now() + late) { self.say("q", reply) } } else { say("q", reply) }
            default: break
            }
        }
    }

    private func json(_ o: Any, _ status: Int = 200) -> (Int, String, Data) { (status, "application/json", Json.data(o)) }

    fileprivate func answer(_ request: String) -> (Int, String, Data) {
        let l = request.split(separator: "\n", maxSplits: 4, omittingEmptySubsequences: false).map(String.init)
        let method = l[0], path = l[1], body = l.count > 4 ? l[4] : ""
        var q: [String: String] = [:]
        for kv in l[2].split(separator: "&") { let p = kv.split(separator: "=", maxSplits: 1).map(String.init); if p.count == 2 { q[p[0]] = p[1] } }
        return with {
            asked.append("\(method) \(path)")
            if old && (path.hasPrefix("/api/outbox") || path == "/api/link/hello" || path == "/api/checkin") { return json(["ok": false], 404) }
            switch path {
            case "/api/link/hello":
                let who = Json.object(Data(body.utf8)) ?? [:]
                if seat == nil || Json.bool(who["take"]) { seat = Json.str(who["phone"]) }
                var o: [String: Any] = ["ok": true, "v": 2, "device": "canary-fake01", "name": "Fake", "fw": firmware, "boot": 3, "uptime_s": 40, "debug": false]
                if onePhone { o["seat"] = seat == Json.str(who["phone"]) ? ["yours": true] : ["yours": false, "phone": seat!, "here": true, "wait_s": 120] as [String: Any] }
                return json(o)
            case "/api/link/leave":
                seat = nil
                return json(["ok": true])
            case "/api/outbox":
                let list: [[String: Any]] = drives.filter { !delivered.contains($0.id) }.map { d in
                    let now = d.id == growing
                    var o: [String: Any] = ["id": d.id, "start": 1_797_800_000, "duration_s": 600, "distance_km": 12.5, "raw": d.bytes.count * 6, "state": now ? "recording" : "ready", "enc": "cnz",
                                            "size": now ? grown : d.bytes.count, "final": !now]
                    if !now { o["crc"] = Crc32.hex(Crc32.of(d.bytes)); o["rawcrc"] = "0badcafe" }
                    if let h = held[d.id] { o["held_by"] = h; o["held_at"] = 1_797_800_000 }
                    if let c = copying[d.id] { o["copying_by"] = c }
                    if let v = vins[d.id] { o["vin"] = v == "?" ? "" : v; o["unsure"] = v == "?" }
                    return o
                }
                return json(["device": "canary-fake01", "fw": firmware, "time": clock, "rev": 1, "vin": unsure ? "" : vin, "unsure": unsure, "car": "running", "driving": growing != nil, "can_sleep": false,
                             "awake_because": "vehicle is awake", "profile": CourierStore.fnv(profile), "share": true, "drives": list, "more": 0] as [String: Any])
            case "/api/outbox/file":
                guard let d = drives.first(where: { $0.id == q["id"] }) else { return json(["ok": false], 404) }
                askedBy.insert(q["by"] ?? "")
                let from = Int(q["from"]!)!, to = min(from + Int(q["max"]!)!, d.id == growing ? grown : d.bytes.count)
                var part = Data(d.bytes[from..<max(from, to)])
                if damageOnce && from == 0 { damageOnce = false; part[0] = part[0] &+ 1 }
                return (200, "application/octet-stream; enc=cnz", part)
            case "/api/outbox/ack":
                let o = Json.object(Data(body.utf8))!
                for d in o["drives"] as! [[String: Any]] {
                    if Json.str(d["state"]) == "delivered" { delivered.insert(Json.str(d["id"])) } else { held[Json.str(d["id"])] = Json.str(o["by"]) }
                }
                return json(["ok": true])
            case "/api/checkin": return json(["device": "canary-fake01", "fw": "0.8.0", "profile": ["hash": CourierStore.fnv(profile)]] as [String: Any])
            case "/api/profile": return (200, "application/json; total=\(profile.count)", profile)
            case "/api/time":
                clock = Json.int(Json.object(Data(body.utf8))!["unix"])
                return json(["ok": true])
            default: return json(["ok": true])
            }
        }
    }
}

/// A server that keeps what it is sent, and says no on request.
private final class FakeServer: GloveboxServer, @unchecked Sendable {
    var got: [String: Data] = [:]
    var done: [String] = []
    var log: [String] = []
    var offline = false
    var takesAtMost = Int.max
    var refuse: (String) -> ServerAnswer? = { _ in nil }
    var profiles = 0
    /// A server since 0.14 works out the car from the VIN: what it says about a check-in, and where a drive with a VIN goes.
    var byVin = false
    var checkin = ""
    var cars: [String: String] = [:]

    func send(_ method: String, _ path: String, contentType: String?, body: Data?) async -> ServerAnswer {
        log.append("\(method) \(path)")
        if offline { return ServerAnswer(0, "no network") }
        if let r = refuse(path) { return r }
        if (body?.count ?? 0) > takesAtMost { return ServerAnswer(413, "too big") }
        var q: [String: String] = [:]
        for kv in path.split(separator: "?").dropFirst().first?.split(separator: "&") ?? [] { let p = kv.split(separator: "=", maxSplits: 1).map(String.init); if p.count == 2 { q[p[0]] = p[1] } }
        let id = String(path.components(separatedBy: "/trips/").dropFirst().first?.split(separator: "/").first ?? "")
        let car = cars[q["vin"] ?? ""].map { "," + $0 } ?? ""
        if path == "/api/canary/hello" { return ServerAnswer(200, #"{"canary_api":1,"server":"Glovebox"\#(byVin ? #","routes_by_vin":1"# : "")}"#) }
        if path.hasPrefix("/api/canary/checkin") { return ServerAnswer(200, #"{"ok":true,"have_profile":\#(profiles > 0)\#(checkin.isEmpty ? "" : "," + checkin)}"#) }
        if path.hasPrefix("/api/canary/profile") { profiles += 1; return ServerAnswer(200, #"{"ok":true}"#) }
        if path.contains("/status") { return ServerAnswer(200, #"{"ok":true,"received":\#(got[id]?.count ?? 0),"complete":\#(done.contains(id))\#(car)}"#) }
        if Int(q["offset"]!) == got[id]?.count ?? 0 { got[id, default: Data()].append(body!) }
        let complete = got[id]!.count == Int(q["total"]!)
        if complete { done.append(id) }
        return ServerAnswer(200, #"{"ok":true,"received":\#(got[id]!.count),"complete":\#(complete)\#(car)}"#)
    }
}

private final class Quiet: LinkHost, @unchecked Sendable {
    var broken = 0
    func relay(_ request: LinkCodec.HttpRequest) async -> Data { Data() }
    func critical(_ json: Data) {}
    func event(_ event: [String: Any]) {}
    func signedOut(_ reason: String) {}
    func broken(_ why: String) { broken += 1 }
}

final class CourierTests: XCTestCase {
    private var dir: URL!
    private let key = "phonekey0123456789"
    private let me: [String: Any] = ["phone": "Test", "courier": true]
    private let quietHost = Quiet()

    override func setUp() { dir = FileManager.default.temporaryDirectory.appendingPathComponent("courier-\(UUID().uuidString)") }
    override func tearDown() { try? FileManager.default.removeItem(at: dir) }

    private func drive(_ size: Int) -> Data { var g = SystemRandomNumberGenerator(); return Data((0..<size).map { _ in UInt8.random(in: 0...255, using: &g) }) }
    private func sleep(_ s: Double) async { try? await Task.sleep(nanoseconds: UInt64(s * 1e9)) }

    /// Connects again and again, as the app does, until `until` or it takes too long.
    @discardableResult
    private func carry(_ d: FakeCanary, _ store: CourierStore, _ until: () -> Bool) async -> Int {
        var connections = 0
        let end = Date().addingTimeInterval(30)
        while !until() {
            if Date() > end { XCTFail("took too long"); return connections }
            connections += 1
            let line = FakeCanary.Line(d)
            let s = LinkSession(line, host: quietHost)
            line.session = s
            if case .ok = await s.signIn(key: key, code: nil, me: me) {
                let c = Courier(store, s, me: "Test")
                let ended = Nudge()
                Task { await c.run(); ended.send() }
                while !until(), !ended.take(), Date() < end { await sleep(0.02); c.poke() }
                c.close()
            }
            s.close()
            line.up = false
        }
        return connections
    }

    private let a1 = "20261221T170000Z-aaaa", b1 = "20261220T170000Z-bbbb", device = "canary-fake01"

    func testDrivesReachThePhoneWholeAndInOrder() async throws {
        let d = FakeCanary([(a1, drive(90_000)), (b1, drive(30_000))])
        let store = CourierStore(dir.appendingPathComponent("a"))
        await carry(d, store) { store.get(device)?.here == 2 }
        let c = try XCTUnwrap(store.get(device))
        XCTAssertEqual([a1, b1], c.drives.map(\.id))
        for x in d.drives { XCTAssertEqual(x.bytes, try? Data(contentsOf: store.file(device, x.id))) }
        XCTAssertEqual(["Test"], Set(d.held.values), "CANary knows who holds them")
        XCTAssertEqual("3VV2B7AX5JM012345", c.vin)
        XCTAssertTrue(String(decoding: store.checkinData(device)!, as: UTF8.self).contains("0.8.0") && store.hasProfile(device, CourierStore.fnv(d.profile)), "the check-in and the profile came along")
        XCTAssertLessThan(abs(d.clock - Int(Date().timeIntervalSince1970)), 5, "a clock that was off is set")
        // a new start of the app finds everything where it was
        let again = CourierStore(dir.appendingPathComponent("a"))
        XCTAssertEqual(c.drives, again.get(device)!.drives)
        XCTAssertEqual(c.vin, again.get(device)!.vin)
    }

    func testGoesOnWhereItWasAfterEveryDrop() async {
        let d = FakeCanary([(a1, drive(120_000))])
        let store = CourierStore(dir.appendingPathComponent("b"))
        var drops = 0
        let n = await carry(d, store) {
            d.with { if d.hangUpAfterPieces == Int.max && drops < 6 { drops += 1; d.hangUpAfterPieces = 40 + 45 * drops } }
            return store.get(device)?.here == 1
        }
        XCTAssertGreaterThan(n, 3, "it dropped a few times")
        XCTAssertEqual(d.drives[0].bytes, try? Data(contentsOf: store.file(device, a1)))
    }

    func testADamagedCopyIsMadeAgain() async {
        let d = FakeCanary([(a1, drive(20_000))])
        d.damageOnce = true
        let store = CourierStore(dir.appendingPathComponent("c"))
        await carry(d, store) { store.get(device)?.here == 1 }
        XCTAssertEqual(d.drives[0].bytes, try? Data(contentsOf: store.file(device, a1)))
    }

    func testADriveIsCopiedWhileItIsRecorded() async {
        let bytes = drive(60_000)
        let d = FakeCanary([(a1, bytes)])
        d.growing = a1
        d.grown = 25_000
        let store = CourierStore(dir.appendingPathComponent("d"))
        await carry(d, store) { store.have(device, a1) > 25_000 - 4096 }
        XCTAssertEqual(true, store.get(device)?.drives.first?.recording)
        XCTAssertEqual(0, store.get(device)?.here, "nothing to deliver before it is over")
        d.with { d.growing = nil }
        let before = d.with { d.asked.filter { $0 == "GET /api/outbox/file" }.count }
        await carry(d, store) { store.get(device)?.here == 1 }
        XCTAssertEqual(bytes, try? Data(contentsOf: store.file(device, a1)))
        XCTAssertLessThanOrEqual(d.with { d.asked.filter { $0 == "GET /api/outbox/file" }.count } - before, 6, "only the rest was fetched")
    }

    func testWhatAnotherPhoneHoldsIsLeftToIt() async {
        let now = Double(1_797_800_000 + 3600)
        let d = FakeCanary([(a1, drive(9_000)), (b1, drive(9_000))])
        d.held[a1] = "Other"
        d.clock = Int(now)
        let store = CourierStore(dir.appendingPathComponent("e"), clock: { now })
        let line = FakeCanary.Line(d)
        let s = LinkSession(line, host: quietHost)
        line.session = s
        _ = await s.signIn(key: key, code: nil, me: me)
        let c = Courier(store, s, me: "Test", clock: { now })
        Task { await c.run() }
        for _ in 0..<400 where store.get(device)?.here != 1 { await sleep(0.02) }
        await sleep(0.2)
        c.close()
        s.close()
        XCTAssertEqual([b1], store.get(device)?.drives.filter { $0.stage == .here }.map(\.id))
    }

    func testTwoPhonesAtOnceTakeDifferentDrives() async {
        let d = FakeCanary([(a1, drive(9_000)), (b1, drive(9_000))])
        d.copying[a1] = "Other"
        let store = CourierStore(dir.appendingPathComponent("e2"))
        await carry(d, store) { store.get(device)?.here == 1 }
        XCTAssertEqual([b1], store.get(device)?.drives.filter { $0.stage == .here }.map(\.id))
        XCTAssertEqual(["Test"], d.with { d.askedBy }, "it says who is asking")
        d.with { d.copying = [:] } // the other one went away
        await carry(d, store) { store.get(device)?.here == 2 }
    }

    // MARK: the conversation

    func testALateAnswerIsNeverTakenForAnother() async {
        let d = FakeCanary([])
        let line = FakeCanary.Line(d)
        let s = LinkSession(line, host: quietHost)
        line.session = s
        guard case let .ok(_, _, hello) = await s.signIn(key: key, code: nil, me: me), hello != nil else { return XCTFail("no protocol 2") }
        d.with { d.lateFor = 1.5 }
        let first = await s.api("GET", "/api/checkin", quiet: 0.3)
        XCTAssertEqual(504, first.status, "given up on")
        let next = await s.api("GET", "/api/outbox")
        XCTAssertEqual(200, next.status)
        XCTAssertTrue(String(decoding: next.body, as: UTF8.self).contains("\"drives\""), "the answer is its own")
        await sleep(1)
        let last = await s.api("GET", "/api/outbox")
        XCTAssertTrue(String(decoding: last.body, as: UTF8.self).contains("\"drives\""))
    }

    func testBeforeProtocolTwoAMissedAnswerStartsOver() async {
        let line = FakeCanary.Line(FakeCanary([], old: true))
        let s = LinkSession(line, host: quietHost)
        line.session = s
        guard case let .ok(_, _, hello) = await s.signIn(key: key, code: nil, me: me) else { return XCTFail("not signed in") }
        XCTAssertNil(hello, "an older CANary has no protocol 2")
        let r = await s.api("GET", "/api/status")
        XCTAssertEqual(200, r.status)
        final class Silent: LinkPipe { let pieceSize = 100; func write(_ piece: Data) async -> Bool { true } }
        let host = Quiet(), silent = Silent()
        let s2 = LinkSession(silent, host: host)
        let r2 = await s2.api("GET", "/api/status", quiet: 0.2)
        XCTAssertEqual(504, r2.status)
        XCTAssertEqual(1, host.broken)
    }

    func testSignsInWithTheCodeWhenTheKeyIsUnknown() async {
        let line = FakeCanary.Line(FakeCanary([]))
        let s = LinkSession(line, host: quietHost)
        line.session = s
        guard case .ok = await s.signIn(key: key, code: "123456", me: me) else { return XCTFail("not signed in") }
    }

    func testARequestOnAClosedConnectionAnswersAtOnce() async {
        let line = FakeCanary.Line(FakeCanary([]))
        let s = LinkSession(line, host: quietHost)
        line.session = s
        _ = await s.signIn(key: key, code: nil, me: me)
        line.canary.with { line.canary.lateFor = 5 }
        let began = Date()
        async let r = s.api("GET", "/api/checkin")
        await sleep(0.2)
        s.close()
        let status = await r.status
        XCTAssertEqual(503, status)
        XCTAssertLessThan(Date().timeIntervalSince(began), 2)
    }

    /// A CANary before 0.8 sends its 146 KB vehicle profile through the phone in one message. Thrown away as too big, it held up every drive.
    func testABigUploadThroughThePhoneArrives() {
        let body = drive(200_000)
        let a = LinkCodec.Assembler()
        var got: (Character, Data)?
        for p in LinkCodec.pieces(kind: "H", payload: Data("PUT\nhttps://g.example/api/canary/profile\nkey\napplication/json\n\n".utf8) + body, pieceSize: 244) { got = a.feed(p) ?? got }
        XCTAssertEqual("H", got?.0)
        XCTAssertEqual(body, LinkCodec.httpRequest(got!.1).body)
    }

    func testFindsThePathOnTheServer() {
        XCTAssertEqual(LinkCodec.pathOn("https://g.example/api/canary/checkin?vehicleId=1", base: "https://g.example"), "/api/canary/checkin?vehicleId=1")
        XCTAssertEqual(LinkCodec.pathOn("https://G.example:443/cars/api/canary/profile", base: "https://g.example/cars/"), "/api/canary/profile")
        XCTAssertEqual(LinkCodec.pathOn("https://g.example", base: "https://g.example/"), "/")
        XCTAssertNil(LinkCodec.pathOn("https://other.example/api/canary/checkin", base: "https://g.example"))
    }

    func testEveryPhoneHasANameOfItsOwn() {
        XCTAssertEqual(LinkCodec.phoneName("Pixel 9", key: "abcdefghijkmnopqrstuvwxyz2345678"), "Pixel 9 a0d")
        XCTAssertNotEqual(LinkCodec.phoneName("iPhone", key: "one key"), LinkCodec.phoneName("iPhone", key: "another"))
        XCTAssertLessThanOrEqual(LinkCodec.phoneName("moto g power 5G - 2024 Édition", key: "k").utf8.count, 23) // what CANary has room for
        XCTAssertTrue(LinkCodec.phoneName("", key: "k").hasPrefix("Phone "))
    }

    func testTheServersOwnAddressIsTheServer() {
        XCTAssertTrue(LinkCodec.sameServer("https://g.example.com", base: "https://g.example.com"), "how CANary keeps it: no slash")
        XCTAssertTrue(LinkCodec.sameServer("https://g.example.com/", base: "https://g.example.com/"))
        XCTAssertTrue(LinkCodec.sameServer("https://g.example.com/api/canary/checkin", base: "https://g.example.com"))
        XCTAssertTrue(LinkCodec.sameServer("https://x.example.com/glovebox", base: "https://x.example.com/glovebox/"))
        XCTAssertFalse(LinkCodec.sameServer("https://x.example.com/other", base: "https://x.example.com/glovebox"))
        XCTAssertFalse(LinkCodec.sameServer("https://evil.example.com", base: "https://g.example.com"))
        XCTAssertFalse(LinkCodec.sameServer("http://g.example.com", base: "https://g.example.com"))
        XCTAssertFalse(LinkCodec.sameServer("https://g.example.com@evil.example/", base: "https://g.example.com"))
    }

    // MARK: to Glovebox

    private func filled(_ name: String, _ drives: [(String, Data)]) -> CourierStore {
        let store = CourierStore(dir.appendingPathComponent(name))
        store.listed(CanaryOutbox(device: device, firmware: "0.8.0", drives: drives.map { id, b in
            Listed(id: id, start: 1_797_800_000, durationS: 600, km: 12.5, raw: b.count * 6, state: "ready", enc: "cnz", size: b.count, final: true, crc: Crc32.hex(Crc32.of(b)), rawCrc: "0badcafe")
        }))
        for (id, b) in drives {
            _ = store.append(device, id, from: 0, b)
            XCTAssertTrue(store.finish(device, id))
        }
        store.checkin(device, Data("{}".utf8), at: 1_797_800_000)
        store.belongsTo(device, vehicleId: 3, name: "Tiguan", picked: false)
        return store
    }

    func testDrivesArriveAndResumeWhereTheServerStopped() async {
        let a = drive(2_000_000), b = drive(5_000)
        let store = filled("f", [(a1, a), (b1, b)])
        let server = FakeServer()
        server.got[a1] = Data(a[..<1_000_000])
        let r = await Deliverer(store, server, phone: "Test").run()
        XCTAssertEqual(.nothing, r.blocked)
        XCTAssertEqual(a, server.got[a1])
        XCTAssertEqual(b, server.got[b1])
        XCTAssertEqual([a1, b1], server.done, "newest first")
        XCTAssertTrue(server.log[0].hasPrefix("POST /api/canary/checkin?vehicleId=3&via=phone&at=1797800000"))
        XCTAssertFalse(FileManager.default.fileExists(atPath: store.file(device, a1).path), "no copy stays behind")
        XCTAssertFalse(Deliverer(store, server, phone: "Test").hasWork(store.get(device)!))
    }

    func testAServerThatTakesLittleAtOnceGetsSmallerPieces() async {
        let a = drive(900_000)
        let store = filled("g", [(a1, a)])
        let server = FakeServer()
        server.takesAtMost = 200_000
        let r = await Deliverer(store, server, phone: "Test").run()
        XCTAssertEqual(.nothing, r.blocked)
        XCTAssertEqual(a, server.got[a1])
    }

    func testNothingIsLostWhileTheServerIsAway() async {
        let a = drive(50_000)
        let store = filled("h", [(a1, a)])
        let server = FakeServer()
        server.offline = true
        var r = await Deliverer(store, server, phone: "Test").run()
        XCTAssertEqual(.offline, r.blocked)
        XCTAssertEqual(1, store.get(device)!.here)
        server.offline = false
        r = await Deliverer(store, server, phone: "Test").run()
        XCTAssertEqual(.nothing, r.blocked)
        XCTAssertEqual(a, server.got[a1])
    }

    func testSaysWhyItIsStuck() async {
        func why(_ status: Int, _ body: String, _ name: String) async -> Blocked {
            let server = FakeServer()
            server.refuse = { _ in ServerAnswer(status, body) }
            return await Deliverer(filled(name, [(a1, drive(900))]), server, phone: "Test").run().blocked
        }
        for (status, body, blocked) in [
            (401, "", Blocked.signedOut), (403, #"{"success":false,"message":"Access Denied"}"#, .notAllowed), (404, #"{"ok":false,"error":"CANary is switched off on this server"}"#, .canaryOff),
            (404, #"{"ok":false,"error":"no such vehicle"}"#, .noCar), (502, "<html>", .offline), (403, "<html>Blocked</html>", .offline), (200, "OK", .offline),
            (200, "<html>Welcome</html>", .offline), (302, "", .offline), (404, "<html>nginx</html>", .offline),
        ] {
            let got = await why(status, body, "i\(status)\(body.count)")
            XCTAssertEqual(blocked, got, "\(status) \(body)")
        }
        let noCar = filled("i6", [])
        noCar.belongsTo(device, vehicleId: 0, name: "", picked: false)
        let r = await Deliverer(noCar, FakeServer(), phone: "Test").run()
        XCTAssertEqual(.noCar, r.blocked)
    }

    func testOneThatDoesNotUnpackIsCollectedAgain() async {
        let store = filled("j", [(a1, drive(5_000))])
        let server = FakeServer()
        server.refuse = { $0.contains("/chunk") ? ServerAnswer(422, #"{"ok":false}"#) : nil }
        _ = await Deliverer(store, server, phone: "Test").run()
        XCTAssertEqual(.collecting, store.get(device)!.drives[0].stage)
        XCTAssertEqual(0, store.get(device)!.drives[0].have)
    }

    func testWhatTheServerHasAlreadyIsNotCollected() {
        let store = CourierStore(dir.appendingPathComponent("k"))
        store.listed(CanaryOutbox(device: device, drives: [a1, b1].map { Listed(id: $0, start: 1, size: 10, final: true) }))
        XCTAssertEqual(2, store.get(device)?.waiting)
        store.serverHas(device, [b1])
        XCTAssertEqual([.collecting, .delivered], store.get(device)!.drives.map(\.stage))
        XCTAssertEqual(1, store.get(device)?.waiting)
    }

    // MARK: which car, and the record

    // MARK: one phone at a time

    func testAnotherPhoneHasItUntilThisOneTakesOver() async {
        let d = FakeCanary([])
        d.firmware = "0.10.0"
        d.onePhone = true
        d.seat = "iPhone 3c4d"
        func session() -> (LinkSession, FakeCanary.Line) { let l = FakeCanary.Line(d), s = LinkSession(l, host: quietHost); l.session = s; return (s, l) }
        let (first, l1) = session()
        guard case let .taken(id, name, seat) = await first.signIn(key: key, code: nil, me: me) else { return XCTFail("it has a phone already") }
        XCTAssertEqual("canary-fake01 Fake", "\(id) \(name)")
        XCTAssertEqual(Seat(by: "iPhone 3c4d", here: true, waitS: 120), seat)
        XCTAssertFalse(d.asked.contains { $0.contains("outbox") }, "nothing was asked of it")
        let (s, l2) = session()
        guard case let .ok(_, _, hello) = await s.signIn(key: key, code: nil, me: me, take: true) else { return XCTFail("its owner wants it here") }
        XCTAssertEqual(true, hello?.onePhone)
        XCTAssertEqual("Test", d.seat)
        await s.leave()
        XCTAssertNil(d.seat, "the next one need not wait")
        _ = (l1, l2)
    }

    func testAPhoneIsCalledWhatItIs() {
        XCTAssertEqual("Pixel 9", LinkCodec.shownPhone(LinkCodec.phoneName("Pixel 9", key: key)))
        XCTAssertEqual("iPhone", LinkCodec.shownPhone("iPhone 3c4"))
        XCTAssertEqual("another phone", LinkCodec.shownPhone(""))
    }

    // MARK: to the car it was made in

    private let tiguan = "3VV2B7AX5JM012345", bmw = "WBA4B3C57GG000001"

    /// Drives on the phone from a CANary since 0.10 that was moved in between: each says its car.
    private func moved(_ name: String, _ vins: String...) -> CourierStore {
        let store = CourierStore(dir.appendingPathComponent(name))
        let drives = vins.enumerated().map { i, v in (id: "2026122\(9 - i)T170000Z-aaa\(i)", bytes: drive(5_000), vin: v) }
        store.listed(CanaryOutbox(device: device, firmware: "0.10.0", vin: vins[0].count == 17 ? vins[0] : "", drives: drives.map { d in
            Listed(id: d.id, start: 1_797_800_000, durationS: 600, km: 12.5, raw: d.bytes.count * 6, state: "ready", enc: "cnz", size: d.bytes.count, final: true, crc: Crc32.hex(Crc32.of(d.bytes)),
                   rawCrc: "0badcafe", vin: d.vin == "?" ? "" : d.vin, unsure: d.vin == "?")
        }))
        for d in drives {
            _ = store.append(device, d.id, from: 0, d.bytes)
            XCTAssertTrue(store.finish(device, d.id))
        }
        store.checkin(device, Data("{}".utf8), at: 1_797_800_000)
        return store
    }

    func testTheServerSaysWhichCar() async {
        let store = moved("m1", bmw, tiguan, "", "?")
        var news: [CarNews] = []
        let server = FakeServer()
        server.byVin = true
        server.checkin = #""how":"vin","vehicle_id":2,"vehicle":"2016 BMW 435i","moved_from":{"vehicle_id":1,"vehicle":"2018 VW Tiguan"}"#
        server.cars = [bmw: #""vehicle_id":2,"vehicle":"2016 BMW 435i""#, tiguan: #""vehicle_id":1,"vehicle":"2018 VW Tiguan""#]
        let r = await Deliverer(store, server, phone: "Pixel 9 a1b", news: { news.append($0) }).run()
        XCTAssertEqual(.nothing, r.blocked, "no car is needed before it goes")
        XCTAssertTrue(server.log.contains("GET /api/canary/hello"))
        XCTAssertTrue(server.log.filter { $0.contains("checkin") || $0.contains("trips") }.allSatisfy { $0.contains("phone=Pixel%209%20a1b") }, "the phone says which one it is")
        let asked = server.log.filter { $0.contains("/status") }.compactMap { $0.components(separatedBy: "vin=").last?.components(separatedBy: "&").first }
        XCTAssertEqual([bmw, tiguan, "%2D", "%3F"], asked, "each drive with its own car, or that it isn't known")
        let c = store.get(device)
        XCTAssertEqual(2, c?.vehicleId)
        XCTAssertEqual("2016 BMW 435i", c?.vehicleName)
        XCTAssertEqual(["2016 BMW 435i", "2018 VW Tiguan"], c?.drives.prefix(2).map(\.wentTo))
        XCTAssertEqual([.moved(device: device, from: "2018 VW Tiguan", to: "2016 BMW 435i")], news, "its person hears of the move, once")
        XCTAssertEqual("2018 VW Tiguan", CourierStore(dir.appendingPathComponent("m1")).get(device)?.drives[1].wentTo, "and it is still so after a restart")
    }

    func testACarThatIsNotInTheGarageIsAskedAbout() async {
        let store = moved("m2", bmw)
        var news: [CarNews] = []
        let server = FakeServer()
        server.byVin = true
        server.checkin = #""how":"new","new_car":{"id":4,"vin":"\#(bmw)","name":"2016 BMW 435i"}"#
        server.cars = [bmw: #""new_car":{"id":4,"name":"2016 BMW 435i"}"#]
        func round() async -> Blocked { await Deliverer(store, server, phone: "Test", news: { news.append($0) }).run().blocked }
        var said = await round()
        XCTAssertEqual(.nothing, said)
        let c = store.get(device)
        XCTAssertEqual([0, 4], [c?.vehicleId, c?.newCar])
        XCTAssertEqual(.delivered, c?.drives.first?.stage, "its drive is kept there")
        XCTAssertEqual([.newCar(device: device, id: 4, name: "2016 BMW 435i")], news)
        store.checkin(device, Data("{}".utf8), at: 1_797_800_100)
        said = await round()
        XCTAssertEqual(.nothing, said)
        XCTAssertEqual(1, news.count, "said once, not with every check-in")
    }

    func testOneThatAnotherPhoneIsSendingWaitsAlone() async {
        let store = moved("m3", tiguan, tiguan)
        store.belongsTo(device, vehicleId: 1, name: "Tiguan", picked: false)
        let ids = store.get(device)!.drives.map(\.id)
        let server = FakeServer()
        server.refuse = { $0.contains(ids[0]) ? ServerAnswer(409, #"{"ok":false,"code":"busy","by":"iPhone 3c4","retry_s":74,"received":2048}"#) : nil }
        var now = Date().timeIntervalSince1970
        func round() async -> Blocked { await Deliverer(store, server, phone: "Test", clock: { now }).run().blocked }
        var said = await round()
        XCTAssertEqual(.nothing, said)
        XCTAssertEqual([ids[1]], server.done, "the other one arrived")
        let d = store.get(device)!.drives.first { $0.id == ids[0] }!
        XCTAssertEqual(.here, d.stage)
        XCTAssertEqual("Being sent by iPhone", d.error)
        XCTAssertEqual(0, d.tries, "no failed try")
        XCTAssertEqual(now + 74, d.retryAt, accuracy: 3)
        XCTAssertFalse(Deliverer(store, server, phone: "Test", clock: { now }).hasWork(store.get(device)!), "nothing to do until then")
        now += 80
        server.refuse = { $0.contains("\(ids[0])/status") ? ServerAnswer(200, #"{"ok":true,"received":5000,"complete":true}"#) : nil }
        said = await round()
        XCTAssertEqual(.nothing, said)
        XCTAssertEqual(0, store.get(device)?.here, "the other phone brought it")
    }

    func testADriveInSomeoneElsesCarHoldsNothingUp() async {
        let store = moved("m4", bmw, tiguan)
        let server = FakeServer(), theirs = bmw
        server.byVin = true
        server.refuse = { $0.contains(theirs) || $0.contains("checkin") ? ServerAnswer(403, #"{"ok":false,"code":"not_yours","vehicle":"2016 BMW 435i"}"#) : nil }
        server.cars = [tiguan: #""vehicle_id":1,"vehicle":"2018 VW Tiguan""#]
        let r = await Deliverer(store, server, phone: "Test").run()
        XCTAssertEqual(.nothing, r.blocked)
        let c = store.get(device)!
        XCTAssertEqual("not_yours", c.how)
        XCTAssertTrue(c.checkinDelivered, "the check-in isn't tried for ever")
        XCTAssertEqual([.here, .delivered], c.drives.map(\.stage))
        XCTAssertTrue(c.drives[0].error.contains("2016 BMW 435i") && c.drives[0].error.contains("isn't shared with you"))
    }

    func testAnotherVinForgetsWhatWasPicked() {
        let store = moved("m5", tiguan)
        store.belongsTo(device, vehicleId: 1, name: "Tiguan", picked: true)
        func box(_ vin: String, _ unsure: Bool) -> Carried { store.listed(CanaryOutbox(device: device, firmware: "0.10.0", vin: vin, unsure: unsure)) }
        var c = box("", true)
        XCTAssertTrue(c.unsure)
        XCTAssertEqual(1, c.vehicleId, "until it has read one, the last car stays")
        XCTAssertEqual(tiguan, c.vin)
        c = box(tiguan, false)
        XCTAssertFalse(c.unsure)
        XCTAssertTrue(c.picked, "the same car: what was picked stands")
        c = box(bmw, false)
        XCTAssertEqual(0, c.vehicleId)
        XCTAssertFalse(c.picked)
        XCTAssertEqual(bmw, c.vin)
    }

    func testAnOlderServerStillGetsTheCarFromThePhone() async {
        let store = moved("m6", bmw)
        let none = await Deliverer(store, FakeServer(), phone: "Test").run()
        XCTAssertEqual(.noCar, none.blocked, "it has to know")
        store.belongsTo(device, vehicleId: 2, name: "BMW", picked: false)
        let server = FakeServer()
        let r = await Deliverer(store, server, phone: "Test").run()
        XCTAssertEqual(.nothing, r.blocked)
        XCTAssertTrue(server.log.filter { $0.contains("canary/") && !$0.contains("profile") }.allSatisfy { $0.contains("vehicleId=2") })
        XCTAssertEqual("", store.get(device)?.how, "nothing is claimed about the server's mind")
    }

    // MARK: which car, and the record

    func testAVinFindsItsCarOnlyWhenItIsCertain() {
        let tiguan = VinGuess.Car(id: 1, year: 2018, make: "Volkswagen"), bmw = VinGuess.Car(id: 2, year: 2016, make: "BMW")
        XCTAssertEqual(tiguan, VinGuess.match("3VV2B7AX5JM012345", [tiguan, bmw]))
        XCTAssertEqual(bmw, VinGuess.match("WBA4B3C50GG012345", [tiguan, bmw]))
        XCTAssertNil(VinGuess.match("1HGCM82633A004352", [tiguan, bmw]), "another make")
        XCTAssertNil(VinGuess.match("3VV2B7AX5JM012345", [tiguan, VinGuess.Car(id: 3, year: 2018, make: "Volkswagen")]), "two of the same")
        XCTAssertEqual(4, VinGuess.match("3VV2B7AX5JM012345", [VinGuess.Car(id: 4, year: 2018, make: "Volkswagen"), VinGuess.Car(id: 5, year: 2021, make: "VW")])?.id, "the right year of two")
        XCTAssertNil(VinGuess.match("3VV2B7AX5JM012345", [VinGuess.Car(id: 5, year: 2021, make: "VW")]), "the wrong year")
        XCTAssertNil(VinGuess.match("", [tiguan]))
    }

    func testCanarysRecordGetsThePhonesTime() throws {
        let now = 1_797_800_000.0
        let p = try XCTUnwrap(DeviceTrace.parse("# from=0 next=138 total=400 boot=1 now=+90000 wall=0 on=1\n+80000 ble slot=0 mtu=247\n+89999 link rx 4 GET\n", phoneNow: now))
        XCTAssertEqual([" ble slot=0 mtu=247", " link rx 4 GET"], p.lines.map { String($0.dropFirst(24)) })
        XCTAssertEqual(Trace.time(now - 10), String(p.lines[0].prefix(24)))
        XCTAssertEqual(138, p.next)
        XCTAssertEqual(400, p.total)
        XCTAssertNil(DeviceTrace.parse("{\"ok\":false}", phoneNow: now))
    }

    func testNothingSecretIsWrittenDown() {
        Trace.hide(secrets: ["glovebox.example.com", "s3cr3tt0k3n"], names: ["max", "home"])
        defer { Trace.hide(secrets: [], names: []) }
        let s = Trace.clean("POST https://glovebox.example.com/x?apiKey=abc123&vin=3VV2B7AX5JM012345 \"api_key\":\"zzz\" s3cr3tt0k3n sam@example.org\n34:85:18:AB:CD:EF")
        for x in ["glovebox.example.com", "abc123", "JM012345", "zzz", "s3cr3tt0k3n", "sam@", "34:85:18", "\n"] { XCTAssertFalse(s.contains(x), "\(x) in \(s)") }
        XCTAssertTrue(s.contains("3VV2B7AX5JM"))
        XCTAssertEqual("<account> took a maximum of 5 home drives; signed in as <account>.", Trace.clean("Max took a maximum of 5 home drives; signed in as max."))
    }

    func testTheRecordGoesToAFileOnlyWhileItIsOn() throws {
        let folder = dir.appendingPathComponent("trace")
        Trace.open(folder, enabled: false)
        Trace.log("app", "not this")
        Trace.flush()
        XCTAssertFalse(FileManager.default.fileExists(atPath: folder.path))
        Trace.set(true)
        Trace.log("app", "but this")
        Trace.device(["2026-12-21T00:00:00.000Z sys heap=1"])
        Trace.set(false)
        Trace.log("app", "nor this")
        Trace.flush()
        let phone = try String(contentsOf: try XCTUnwrap(Trace.files("phone").first), encoding: .utf8)
        XCTAssertTrue(phone.contains(" app but this\n") && !phone.contains("not this") && !phone.contains("nor this"))
        XCTAssertEqual(1, Trace.files("canary").count)
        Trace.clear()
        XCTAssertEqual(0, Trace.bytes())
    }

    // MARK: what the checks say

    func testTheChecksNameTheOneThingInTheWay() {
        let good = Facts(link: .ready(deviceId: "d", name: "CANary", firmware: "0.8.1", collects: true), seenAgo: 0, firmware: "0.8.1", serverMs: 40, canaryOn: true, carName: "2018 VW Tiguan", inGlovebox: 14, heardAgo: 60)
        XCTAssertNil(Checkup.problem(good))
        XCTAssertTrue(Checkup.run(good).allSatisfy { $0.verdict == .good })
        func fix(_ change: (inout Facts) -> Void) -> Fix? { var f = good; change(&f); return Checkup.problem(f)?.fix }
        XCTAssertEqual(.permission, fix { $0.permission = false })
        XCTAssertEqual(.bluetooth, fix { $0.bluetooth = false })
        XCTAssertEqual(.pair, fix { $0.paired = false })
        XCTAssertEqual(.code, fix { $0.link = .refused(reason: "It wants its code", needCode: true) })
        XCTAssertEqual(.chooseCar, fix { $0.carName = "" })
        XCTAssertEqual(.enable, fix { $0.canaryOn = false; $0.canEnable = true })
        XCTAssertEqual(.signIn, fix { $0.signedIn = false })
        XCTAssertEqual(.update, fix { $0.firmware = "0.7.0" })
        XCTAssertNil(fix { $0.link = .off; $0.ended = "asleep"; $0.seenAgo = 7200 }, "parked is not a problem")
        XCTAssertNil(fix { $0.copying = Collecting(drive: "x", have: 10, size: 100); $0.onCanary = 3 }, "nor is a copy under way")
        var f = good
        f.online = false
        f.onPhone = 2
        f.delivery = Delivery(blocked: .offline)
        XCTAssertEqual(.warn, Checkup.problem(f)?.verdict, "offline with drives on the phone")
        var loop = good
        loop.link = .connecting
        loop.restarts = 3
        loop.ended = "CANary restarted"
        loop.seenAgo = 240
        loop.onCanary = 18
        XCTAssertEqual(.bad, Checkup.problem(loop)?.verdict, "four starts in a minute are not \"looking for it\"")
        XCTAssertEqual(.update, fix { $0.restarts = 3 })
        XCTAssertEqual(.update, fix { $0.firmware = "0.8.0" }, "the firmware known to do it")
        XCTAssertEqual("All is well, from the car to Glovebox.", Checkup.allWell(good))
        loop.restarts = 0
        loop.ended = ""
        XCTAssertNil(Checkup.problem(loop))
        XCTAssertFalse(Checkup.allWell(loop).contains("All is well"), "18 drives waiting and nothing moving isn't \"on its way\"")
        var copying = good
        copying.copying = Collecting(drive: "x", have: 10, size: 100)
        XCTAssertTrue(Checkup.allWell(copying).contains("on its way"))
    }

    func testTheChecksKnowWhereCanaryIs() {
        let good = Facts(link: .ready(deviceId: "d", name: "CANary", firmware: "0.10.0", collects: true), seenAgo: 0, firmware: "0.10.0", serverMs: 40, canaryOn: true, carName: "2018 VW Tiguan", byVin: true, carHow: "vin",
                         inGlovebox: 14, heardAgo: 60)
        XCTAssertNil(Checkup.problem(good))
        func problem(_ change: (inout Facts) -> Void) -> Check? { var f = good; change(&f); return Checkup.problem(f) }
        // another phone has it: nothing is wrong, and nothing is this phone's to do
        var other = good
        other.link = .elsewhere(deviceId: "d", name: "CANary", by: "iPhone 3c4")
        other.elsewhere = "Sarah"
        other.onCanary = 2
        other.seenAgo = 600
        XCTAssertNil(Checkup.problem(other))
        XCTAssertEqual("All is well. Sarah has CANary for this drive.", Checkup.allWell(other))
        XCTAssertEqual(.take, Checkup.run(other).first { $0.title == "CANary" }?.fix)
        XCTAssertFalse(Checkup.run(other).contains { $0.text.contains("Copied the next time") })
        // which car
        let new = problem { $0.carName = ""; $0.newCar = "2016 BMW 435i"; $0.carHow = "new" }
        XCTAssertEqual(.addCar, new?.fix)
        XCTAssertEqual(true, new?.text.contains("2016 BMW 435i"))
        XCTAssertNil(problem { $0.carName = ""; $0.carHow = ""; $0.heard = false }, "the server hasn't heard yet: it will say")
        XCTAssertEqual(.chooseCar, problem { $0.carName = ""; $0.carHow = "unknown" }?.fix)
        XCTAssertEqual(.chooseCar, problem { $0.unsure = true; $0.carHow = "unsure" }?.fix, "moved, and this car says no VIN")
        XCTAssertEqual(true, problem { $0.carName = ""; $0.carHow = "not_yours" }?.text.contains("someone else"))
        XCTAssertEqual(true, problem { $0.carName = ""; $0.carHow = "not_mine" }?.text.contains("not yours"))
    }

    func testThePhoneGoesWithTheCarItIsIn() throws {
        func car(_ id: Int, _ name: String, _ vin: String) -> String { #"{"id":\#(id),"make":"\#(name)","vin":"\#(vin)","canEdit":true}"# }
        let garage = try GarageParser.parse(Data(#"{"server":{"canaryByVin":true},"canaryPhones":[{"phone":"iPhone 3c4","driver":"Sarah"}],"vehicles":[\#(car(1, "Tiguan", tiguan)),\#(car(2, "BMW", bmw))]}"#.utf8))
        var one = Carried(device: "canary-1"), two = Carried(device: "canary-2"), three = Carried(device: "canary-3")
        one.vehicleId = 1
        two.vehicleId = 2
        three.newCar = 5
        three.newCarName = "2020 Kia Soul"
        func now(_ link: LinkState, shown: String? = "canary-2", dongle: Int = 0, driving: Bool = false) -> CarNow {
            CarNow.of(garage: garage, carried: [one, two, three], link: link, shown: shown, dongleCar: dongle, hasDongle: dongle > 0, dongleDriving: driving)
        }
        func ready(_ d: String) -> LinkState { .ready(deviceId: d, name: "CANary", firmware: "0.10.0", collects: true) }
        XCTAssertEqual(CarNow(id: 1, name: "Tiguan", here: true), now(ready("canary-1")))
        XCTAssertEqual(CarNow(id: 1, name: "Tiguan", here: true), now(.elsewhere(deviceId: "canary-1", name: "CANary", by: "iPhone 3c4")), "riding along while her phone has it")
        XCTAssertEqual(CarNow(id: 2, name: "BMW", here: false), now(.off), "parked: the one it was with last")
        XCTAssertEqual(CarNow(id: 0, name: "2020 Kia Soul", here: true), now(ready("canary-3")))
        XCTAssertEqual(CarNow(id: 2, name: "BMW", here: true), now(.off, shown: nil, dongle: 2, driving: true))
        XCTAssertEqual(CarNow(id: 2, name: "BMW", here: true), now(.off, shown: "canary-1", dongle: 2, driving: true), "a dongle in one car, CANary in the other")
        XCTAssertEqual(CarNow(id: 1, name: "Tiguan", here: true), now(ready("canary-1"), shown: "canary-1", dongle: 2, driving: true))
        // whose odometer a dongle reads
        XCTAssertEqual(2, garage.carOf("", mine: 2))
        XCTAssertEqual(1, garage.carOf(tiguan, mine: 2))
        XCTAssertEqual(-1, garage.carOf("1HGCM82633A004352", mine: 2), "a car nobody has")
        XCTAssertEqual(-1, garage.carOf("?", mine: 2), "away since, and it says nothing")
        XCTAssertEqual(2, try GarageParser.parse(Data(#"{"vehicles":[\#(car(2, "BMW", ""))]}"#.utf8)).carOf(bmw, mine: 2), "a server that knows no VINs")
        XCTAssertEqual("Sarah", garage.phoneWithCanary("iPhone 3c4"))
        XCTAssertEqual("Another phone (Pixel 9)", garage.phoneWithCanary("Pixel 9 a1b"))
    }

    func testStartsInARowAreCounted() {
        func c(_ s: (Int, Double)...) -> Carried { var c = Carried(device: "canary-1"); c.starts = s.map { Carried.Start(boot: $0.0, at: $0.1) }; return c }
        let loop = c((33, 1000), (34, 1010), (35, 1018), (36, 1054))
        XCTAssertEqual(3, loop.restarts(1060, forget: 1800))
        XCTAssertEqual(0, loop.restarts(1054 + 1801, forget: 1800), "long ago")
        XCTAssertEqual(4, c((33, 1000), (37, 1100)).restarts(1100, forget: 1800), "one the phone never met counts too")
        XCTAssertEqual(0, c((10, 0), (11, 1200), (12, 2400), (13, 3600)).restarts(3600, forget: 1800), "a start for every drive is no row")
        XCTAssertEqual(1, c((10, 0), (11, 1200), (12, 1210)).restarts(1210, forget: 1800))
        XCTAssertEqual(0, c().restarts(1, forget: 1800))
        let root = FileManager.default.temporaryDirectory.appendingPathComponent("starts-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: root) }
        var now = 1000.0
        let store = CourierStore(root, clock: { now })
        for (boot, up) in [(33, 6), (34, 5), (34, 7), (35, 6), (36, 5)] { store.started("canary-1", boot: boot, uptime: up); now += 10 }
        XCTAssertEqual([33, 34, 35, 36], CourierStore(root, clock: { now }).get("canary-1")?.starts.map(\.boot))
        XCTAssertEqual(3, CourierStore(root, clock: { now }).get("canary-1")?.restarts(now, forget: 1800))
        store.started("canary-1", boot: 2, uptime: 1)
        XCTAssertEqual(0, store.get("canary-1")?.restarts(now, forget: 1800), "another count: it was reset")
    }

    func testAReportPutsThreeRecordsInOneOrderAndNamesTheTrouble() {
        let phone = "2026-12-21T17:00:01.000Z ble ready after 812 ms, pieces of 244 B\n2026-12-21T17:00:09.500Z ble state=0 status=6 (out of range, or CANary's radio went quiet) after 8 s\n" +
            "2026-12-21T17:00:03.000Z http id=ab12 POST /api/canary/checkin out=9 -> 502 in 80 ms \n2026-12-21T17:00:08.000Z link GET /api/outbox -> 200 90 B in 9100 ms"
        let canary = "2026-12-21T17:00:02.000Z link Q 1 GET /api/outbox"
        let t = ReportText.timeline([(who: "phone", text: phone), (who: "canary", text: canary), (who: "server", text: "2026-12-21T17:00:03.040Z http id=ab12 checkin 502\nshort")])
        XCTAssertEqual(t.split(separator: "\n").map { String($0.dropFirst(17).prefix(14)) }, ["01.000Z phone ", "02.000Z canary", "03.000Z phone ", "03.040Z server", "08.000Z phone ", "09.500Z phone "])
        let checks = [Check(title: "CANary", verdict: .good, text: "Connected."), Check(title: "Glovebox", verdict: .bad, text: "The server doesn't answer.", fix: .retry)]
        var c = Carried(device: "canary-1")
        c.vehicleId = 2
        c.drives = [Drive(id: "20261221-170000", size: 90, stage: .here, have: 90, error: "HTTP 502")]
        let s = ReportText.summary(head: ["Glovebox 1 on iPhone."], checks: checks, carried: [c], timeline: t, files: ["timeline.log"], now: 1_766_336_410)
        for want in ["| Glovebox | **PROBLEM** | The server doesn't answer. |", "| 20261221-170000 | HERE | 90 of 90 B | 0 B | 0 | HTTP 502 |", "Connections made: 1; ended: 1 (1x out of range, or CANary's radio went quiet).",
                     "Answers that took over 8 s: 1.", "Requests to the server: 1, failed: 1.", "- `timeline.log`"] {
            XCTAssertTrue(s.contains(want), "\(want)\n\(s)")
        }
        XCTAssertEqual(ReportText.crashes([(name: "phone/crash-stack.txt", text: "Crash of Glovebox 1\n  #00 x"), (name: "canary/bundle.json", text: #"{"crash":["CANary 0.8.0 crashed after 12 s: LoadProhibited","build 1"]}"#)]),
                       ["The app's last crash: Crash of Glovebox 1. Where in the code is in `phone/crash-stack.txt`.", "CANary's last crash: CANary 0.8.0 crashed after 12 s: LoadProhibited. Where in the code is in `canary/bundle.json`."])
        XCTAssertEqual(ReportText.crashes([(name: "canary/bundle.json", text: "HTTP 504")]), [])
        XCTAssertEqual(ReportText.withoutCode(#"{"code": "123456","n":123456}"#), #"{"code": "······","n":123456}"#)
    }

    // MARK: what iOS says about a crash

    /// As in Apple's documentation of MXDiagnosticPayload, with a second thread and a longer stack.
    private let crash = #"""
    {"timeStampBegin":"2026-12-21 08:00:00","crashDiagnostics":[{"version":"1.0.0","callStackTree":{"callStackPerThread":true,"callStacks":[
      {"threadAttributed":false,"callStackRootFrames":[{"binaryUUID":"70B89F27","offsetIntoBinaryTextSegment":9,"sampleCount":1,"binaryName":"other","address":74565}]},
      {"threadAttributed":true,"callStackRootFrames":[{"binaryUUID":"70B89F27","offsetIntoBinaryTextSegment":4660,"sampleCount":1,"binaryName":"libswiftCore.dylib","address":7456,
        "subFrames":[{"binaryUUID":"70B89F28","offsetIntoBinaryTextSegment":74565,"sampleCount":1,"binaryName":"Glovebox","address":4309}]}]}]},
     "diagnosticMetaData":{"appVersion":"0.12.0","appBuildVersion":"61.1","osVersion":"iPhone OS 18.2 (22C152)","deviceType":"iPhone17,1","exceptionType":6,"exceptionCode":1,"signal":5,
       "terminationReason":"Namespace SIGNAL, Code 0x5"}}]}
    """#

    func testACrashSaysWhereItWas() throws {
        let payload = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(crash.utf8)) as? [String: Any])
        let names: (String, UInt) -> String? = { "\($0 == "Glovebox" ? "carrierRound" : "fatalError")+\($1 % 100)" }
        XCTAssertEqual(CrashText.text(payload, build: "61.1", system: "Version 18.2 (Build 22C152)", name: names), """
        Crash of Glovebox 0.12.0 (build 61.1) on iPhone OS 18.2 (22C152), iPhone17,1, type 6, code 1, signal 5
        ended because: Namespace SIGNAL, Code 0x5
          #00 libswiftCore.dylib 0x1234 fatalError+60
          #01 Glovebox 0x12345 carrierRound+65

        """)
        // names from another build or another iOS would be wrong ones
        let updated = CrashText.text(payload, build: "62.1", system: "Version 18.3 (Build 22D60)", name: names)
        XCTAssertTrue(updated.contains("#01 Glovebox 0x12345\n") && updated.contains("#00 libswiftCore.dylib 0x1234\n"), updated)
        XCTAssertEqual(CrashText.text([:], build: "", system: "", name: names), "")
        XCTAssertTrue(CrashText.text(["crashDiagnostics": [["callStackTree": 3, "diagnosticMetaData": []]]], build: "", system: "", name: names).contains("no stack"))
    }

    #if canImport(MachO)
    func testTheAppKnowsItsOwnFunctions() throws {
        var info = Dl_info()
        let here = try XCTUnwrap(Thread.callStackReturnAddresses.first { dladdr(UnsafeRawPointer(bitPattern: $0.uintValue), &info) != 0 && String(cString: info.dli_fname).hasSuffix("GloveboxTests") })
        let name = try XCTUnwrap(Symbols().name("GloveboxTests", here.uintValue - UInt(bitPattern: info.dli_fbase)))
        XCTAssertTrue(name.contains("testTheAppKnowsItsOwnFunctions"), name)
        XCTAssertNil(Symbols().name("nothing of that name", 100))
    }
    #endif

    func testAReportIsAZipFile() {
        let z = ZipFile.make([("summary.md", Data("# hello".utf8)), ("phone/state.json", Data("{}".utf8))])
        XCTAssertEqual([0x50, 0x4B, 3, 4], [UInt8](z.prefix(4)))
        XCTAssertEqual([0x50, 0x4B, 5, 6], [UInt8](z.suffix(22).prefix(4)))
        XCTAssertNotNil(z.range(of: Data("phone/state.json".utf8)))
        if let out = ProcessInfo.processInfo.environment["ZIP_OUT"] { try? z.write(to: URL(fileURLWithPath: out)) }
    }

    func testADongleIsCheckedStepByStepToo() {
        let d = DongleFacts(name: "Veepeak", state: "connected", driving: true, seenAgo: 0, ms: 70, checks: true, automated: true)
        var f = Facts()
        f.paired = false; f.dongle = d; f.carName = "2016 BMW 435i"; f.serverMs = 40; f.canaryOn = true
        XCTAssertNil(Checkup.problem(f))
        XCTAssertTrue(Checkup.run(f).allSatisfy { $0.verdict == .good })
        XCTAssertEqual("All is well, from the dongle to Glovebox.", Checkup.allWell(f))
        func problem(_ change: (inout DongleFacts) -> Void) -> Check? { var x = d, g = f; change(&x); g.dongle = x; return Checkup.problem(g) }
        XCTAssertEqual(.connect, problem { $0.state = "error"; $0.said = "No answer" }?.fix)
        XCTAssertEqual(.connect, problem { $0.state = "off"; $0.seenAgo = nil }?.fix, "nothing read yet")
        XCTAssertNil(problem { $0.state = "off"; $0.driving = false; $0.seenAgo = 40_000 }, "parked is fine")
        XCTAssertEqual("Its speed", problem { $0.ms = 400 }?.title)
        XCTAssertEqual(.retry, problem { $0.waiting = 2; $0.sendError = "The server can't be reached." }?.fix)
        var g = f
        g.carName = ""
        XCTAssertEqual(.chooseCar, Checkup.problem(g)?.fix)
        g = f
        g.dongle?.automated = false
        XCTAssertEqual(.automate, Checkup.run(g).last?.fix, "the iPhone without its automation")
        g = f
        g.paired = true
        XCTAssertEqual("CANary", Checkup.run(g)[1].title, "a CANary device goes first")
        g = Facts()
        g.paired = false
        XCTAssertEqual(.pair, Checkup.problem(g)?.fix, "nothing at all")
    }
}
