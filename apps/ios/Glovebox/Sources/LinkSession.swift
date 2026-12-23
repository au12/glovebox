import Foundation

/// Where the Bluetooth link to a car's CANary stands, for the screens.
enum LinkState: Equatable {
    case off
    /// Looking for it, or waiting for it to come into range: iOS connects by itself when the car is on.
    case connecting
    case pairing
    /// Signed in: the device's pages work and drives are on their way. `collects`: CANary 0.8, whose drives the phone collects.
    case ready(deviceId: String, name: String, firmware: String, collects: Bool)
    /// The device turned the phone away; `needCode` when a pairing code would help.
    case refused(reason: String, needCode: Bool)
    /// The device knows this phone, but another one has it for this drive (`by`, its name towards CANary). This one
    /// keeps off it and asks again after `waitS` seconds.
    case elsewhere(deviceId: String, name: String, by: String, waitS: Int = 120)
    /// Something only the person can put right (`stuck`), or a try that failed, in plain words.
    case failed(String, stuck: Bool)

    var isReady: Bool { if case .ready = self { return true } else { return false } }
    var readyName: String? { if case let .ready(_, name, _, _) = self { return name.isEmpty ? nil : name } else { return nil } }
    var deviceId: String? { if case let .ready(id, _, _, _) = self { return id } else { return nil } }
    /// The phone that has it, when that isn't this one.
    var elsewhere: (deviceId: String, by: String)? { if case let .elsewhere(id, _, by, _) = self { return (id, by) } else { return nil } }
    /// Connected to a CANary whose drives the phone collects (0.8 and later).
    var collects: Bool { if case let .ready(_, _, _, c) = self { return c } else { return false } }
}

/// What carries the link's pieces: Bluetooth on a phone, a socket in the tests.
protocol LinkPipe: AnyObject {
    /// The most bytes one piece can have.
    var pieceSize: Int { get }
    /// Sends one piece and returns once the other side has it. False: the connection is gone.
    func write(_ piece: Data) async -> Bool
}

/// What a link needs from the app around it.
protocol LinkHost: AnyObject {
    /// Makes an upload for a CANary from before 0.8, which sends through the phone. The answer is a 'h' payload.
    func relay(_ request: LinkCodec.HttpRequest) async -> Data
    /// Findings that just turned critical, a JSON array.
    func critical(_ json: Data)
    /// Something changed on the device: a drive is ready, the car went off, it is about to sleep.
    func event(_ event: [String: Any])
    /// The device turned the phone away in the middle of things (it was told to forget its phones).
    func signedOut(_ reason: String)
    /// The two are out of step or the other side has gone quiet: this connection is no use any more.
    func broken(_ why: String)
}

/// What a CANary said about itself when the phone said hello (0.8 and later).
struct Hello {
    let device: String; let name: String; let firmware: String; let boot: Int; let uptimeS: Int; let debug: Bool
    /// It lets one phone have it at a time (0.10) and this one is it; it wants to hear when the phone leaves on purpose.
    var onePhone = false
}

/// The phone that has CANary, when this one doesn't: its name towards CANary, whether it is connected right now, and when to ask again.
struct Seat: Equatable {
    let by: String; let here: Bool; let waitS: Int
    static func of(_ v: Any?) -> Seat? {
        guard let o = v as? [String: Any], o["yours"] != nil, !Json.bool(o["yours"]) else { return nil }
        return Seat(by: Json.str(o["phone"]), here: Json.bool(o["here"]), waitS: min(600, max(5, o["wait_s"] == nil ? 120 : Json.int(o["wait_s"]))))
    }
}

enum SignIn {
    /// `hello` is nil for a CANary from before 0.8: the old way of working.
    case ok(deviceId: String, name: String, hello: Hello?)
    /// The device said no; its code is what helps. The reason is in the device's words.
    case refused(String)
    /// The device knows this phone, but another one has it for this drive. The thing to do is hang up.
    case taken(deviceId: String, name: String, seat: Seat)
    case noAnswer
}

/// One signed-in conversation with a CANary over any `LinkPipe` (au12/CANary `docs/phone-link.md`).
///
/// With CANary 0.8 every request has a number and the answer carries it, so an answer that comes late is
/// recognised as late. Before 0.8 there is no number: one request at a time, and when an answer doesn't come the
/// connection is started over, because the next thing to arrive could be the answer to the wrong question.
///
/// Waiting is measured in silence, not in total time: an answer that is still coming in, however slowly, is
/// never given up on.
///
/// Plain Swift, no Bluetooth. The same as the Android app's `LinkSession.kt`; change both together.
final class LinkSession: @unchecked Sendable {
    /// How long the device may be silent before a request is given up on, in seconds.
    static let quiet = 20.0
    /// The first message also makes the phone and CANary pair, which the person may have to agree to.
    static let first = 75.0

    private let pipe: LinkPipe
    private weak var host: LinkHost?
    private let lock = NSLock()
    private let assembler = LinkCodec.Assembler()
    private let sending = Turn()
    private let oneAtATime = Turn()
    private let places = Turn(4)
    private var number = 0
    private var asked: [Int: Waiter<LinkCodec.ApiReply>] = [:]
    private var askedOldWay: Waiter<LinkCodec.ApiReply>?
    private var askedToPair: Waiter<LinkCodec.PairReply>?
    private var heardAt = 0.0
    private var silences = 0
    private var _closed = false
    private var _hello: Hello?
    private var _received = 0
    private var _sent = 0

    init(_ pipe: LinkPipe, host: LinkHost) {
        self.pipe = pipe
        self.host = host
    }

    private func locked<T>(_ body: () -> T) -> T {
        lock.lock()
        defer { lock.unlock() }
        return body()
    }

    /// The device's answer to the phone's hello; nil before that, and for a CANary from before 0.8.
    var hello: Hello? { locked { _hello } }
    var received: Int { locked { _received } }
    var sent: Int { locked { _sent } }
    private var closed: Bool { locked { _closed } }
    private static func now() -> Double { Date().timeIntervalSince1970 }

    static func error(_ status: Int, _ text: String) -> LinkCodec.ApiReply {
        LinkCodec.ApiReply(status: status, contentType: "application/json", body: (try? JSONSerialization.data(withJSONObject: ["ok": false, "error": text])) ?? Data())
    }

    func close() {
        let waiting: ([Waiter<LinkCodec.ApiReply>], Waiter<LinkCodec.PairReply>?)? = locked {
            if _closed { return nil }
            _closed = true
            let w = Array(asked.values) + (askedOldWay.map { [$0] } ?? [])
            asked = [:]
            return (w, askedToPair)
        }
        waiting?.0.forEach { $0.complete(Self.error(503, "CANary disconnected")) }
        waiting?.1?.complete(LinkCodec.PairReply(ok: false, deviceId: "", name: "", reason: ""))
    }

    // MARK: signing in

    /// Signs in with this phone's `key`; a device that doesn't know it yet gets the `code`, if there is one, and
    /// then is asked whether it takes a first phone without one. Then says hello, which is how the two find out
    /// what the other can do. `me` is what the device shows for this phone. `take`: its owner wants CANary on this phone
    /// although another one has it.
    func signIn(key: String, code: String?, me: [String: Any], take: Bool = false) async -> SignIn {
        guard var reply = await pair("key", LinkCodec.signIn(key), Self.first) else { return .noAnswer }
        if !reply.ok, let code {
            guard let r = await pair("code", LinkCodec.pairWithCode(code, key: key), Self.quiet) else { return .noAnswer }
            reply = r
        }
        if !reply.ok {
            guard let first = await pair("setup", LinkCodec.pairSetup(key), Self.quiet) else { return .noAnswer }
            if first.ok || code == nil { reply = first }
        }
        if !reply.ok { return .refused(reply.reason) }
        var hi = me
        if take { hi["take"] = true }
        let r = await api("POST", "/api/link/hello", body: (try? JSONSerialization.data(withJSONObject: hi)) ?? Data("{}".utf8))
        if r.status == 200, let o = (try? JSONSerialization.jsonObject(with: r.body)) as? [String: Any], Json.int(o["v"]) >= 2 {
            if let seat = Seat.of(o["seat"]) {
                Trace.log("link", "signed in to \(reply.deviceId), but \(seat.by) has it (\(seat.here ? "here" : "gone a moment ago")); again in \(seat.waitS) s")
                return .taken(deviceId: reply.deviceId, name: reply.name, seat: seat)
            }
            let h = Hello(device: Json.str(o["device"]), name: Json.str(o["name"]), firmware: Json.str(o["fw"]), boot: Json.int(o["boot"]), uptimeS: Json.int(o["uptime_s"]), debug: Json.bool(o["debug"]),
                          onePhone: o["seat"] != nil)
            locked { _hello = h }
        } else if r.status == 503 || r.status == 504 {
            return .noAnswer
        }
        let h = hello
        Trace.log("link", "signed in to \(reply.deviceId) " + (h.map { "CANary \($0.firmware), protocol 2, up \($0.uptimeS) s, start \($0.boot)" } ?? "(before 0.8: uploads go through the phone)"))
        return .ok(deviceId: reply.deviceId, name: reply.name, hello: h)
    }

    /// Says goodbye, so that the next phone need not wait whether this one comes back. Only when the phone leaves on purpose.
    func leave() async { if hello?.onePhone == true { _ = await api("POST", "/api/link/leave", quiet: 1.5) } }

    private func pair(_ how: String, _ payload: Data, _ quiet: Double) async -> LinkCodec.PairReply? {
        let wait = Waiter<LinkCodec.PairReply>()
        locked { askedToPair = wait }
        let r = await send("P", payload) ? await self.wait(wait, quiet) : nil
        locked { askedToPair = nil }
        Trace.log("link", "sign-in with \(how): " + (r.map { $0.ok ? "ok" : $0.reason.isEmpty ? "disconnected" : $0.reason } ?? "no answer"))
        return closed ? nil : r
    }

    // MARK: the device's API

    /// Asks the device for something. Always answers: 503 when it isn't connected, 504 when it stayed silent.
    func api(_ method: String, _ path: String, query: String? = nil, body: Data? = nil, quiet: Double = LinkSession.quiet) async -> LinkCodec.ApiReply {
        if closed { return Self.error(503, "CANary isn't connected") }
        let started = Self.now()
        let reply: LinkCodec.ApiReply
        if hello != nil {
            await places.take()
            reply = await numbered(method, path, query, body, quiet)
            places.give()
        } else {
            await oneAtATime.take()
            reply = await oldWay(method, path, query, body, quiet)
            oneAtATime.give()
        }
        if path != "/api/trace" {
            Trace.log("link", "\(method) \(path)\(query.map { "?" + $0 } ?? "") -> \(reply.status) \(reply.body.count) B in \(Int((Self.now() - started) * 1000)) ms")
        }
        return reply
    }

    private func numbered(_ method: String, _ path: String, _ query: String?, _ body: Data?, _ quiet: Double) async -> LinkCodec.ApiReply {
        let wait = Waiter<LinkCodec.ApiReply>()
        let id: Int? = locked {
            if _closed { return nil }
            number += 1
            asked[number] = wait
            return number
        }
        guard let id else { return Self.error(503, "CANary disconnected") }
        defer { locked { asked[id] = nil } }
        guard await send("Q", LinkCodec.numberedRequest(id, method: method, path: path, query: query, body: body)) else { return Self.error(503, "CANary disconnected") }
        if let r = await self.wait(wait, quiet) {
            locked { silences = 0 }
            return r
        }
        Trace.log("link", "no answer to \(id) \(method) \(path) for \(Int(quiet)) s")
        // twice in a row with nothing at all coming in: the connection is there in name only
        let often = locked { () -> Int in silences += 1; return silences }
        if often >= 2 { host?.broken("CANary stopped answering") }
        return Self.error(504, "CANary didn't answer in time")
    }

    private func oldWay(_ method: String, _ path: String, _ query: String?, _ body: Data?, _ quiet: Double) async -> LinkCodec.ApiReply {
        let wait = Waiter<LinkCodec.ApiReply>()
        let open = locked { () -> Bool in askedOldWay = wait; return !_closed }
        defer { locked { askedOldWay = nil } }
        guard open, await send("A", LinkCodec.apiRequest(method: method, path: path, query: query, body: body)) else { return Self.error(503, "CANary disconnected") }
        if let r = await self.wait(wait, quiet) { return r }
        host?.broken("no answer to \(path)")
        return Self.error(504, "CANary didn't answer in time")
    }

    /// Waits while the other side keeps sending; nil after `quiet` seconds of silence.
    private func wait<T>(_ w: Waiter<T>, _ quiet: Double) async -> T? {
        let started = Self.now()
        while true {
            let left = max(started, locked { heardAt }) + quiet - Self.now()
            if left > 0 {
                if let v = await w.value(within: left) { return v }
                continue
            }
            // The phone may have been asleep, with the answer about to be handed over now that it is awake again.
            let before = locked { heardAt }
            if let v = await w.value(within: 0.7) { return v }
            if locked({ heardAt }) == before { return nil }
        }
    }

    // MARK: the bytes

    private func send(_ kind: Character, _ payload: Data) async -> Bool {
        await sending.take()
        defer { sending.give() }
        for piece in LinkCodec.pieces(kind: kind, payload: payload, pieceSize: pipe.pieceSize) {
            if closed { return false }
            guard await pipe.write(piece) else { return false }
            locked { _sent += piece.count }
        }
        return true
    }

    /// A piece arrived. Pieces have to be fed in the order they came, from one thread at a time.
    func feed(_ piece: Data) {
        let message: (Character, Data)? = locked {
            if _closed { return nil }
            heardAt = Self.now()
            _received += piece.count
            return assembler.feed(piece)
        }
        guard let (kind, payload) = message else { return }
        switch kind {
        case "p":
            let r = LinkCodec.pairReply(payload)
            if let w = locked({ askedToPair }) { w.complete(r) } else if !r.ok { host?.signedOut(r.reason) }
        case "q":
            let (id, r) = LinkCodec.numberedReply(payload)
            if let w = locked({ asked[id] }) { w.complete(r) } else { Trace.log("link", "a late answer to \(id) was let go (\(r.status), \(r.body.count) B)") }
        case "a":
            if let w = locked({ askedOldWay }) { w.complete(LinkCodec.apiReply(payload)) } else { Trace.log("link", "an answer nobody asked for was let go") }
        case "H":
            Task { [weak self] in
                guard let self, let host = self.host else { return }
                let answer = await host.relay(LinkCodec.httpRequest(payload))
                if !self.closed { _ = await self.send("h", answer) }
            }
        case "N": host?.critical(payload)
        case "E":
            if let e = (try? JSONSerialization.jsonObject(with: payload)) as? [String: Any] {
                Trace.log("link", "event \(String(decoding: payload, as: UTF8.self))")
                host?.event(e)
            }
        default: Trace.log("link", "a message of an unknown kind was let go (\(kind), \(payload.count) B)")
        }
    }
}

// MARK: - waiting for things

/// Something that will be there once.
final class Waiter<T>: @unchecked Sendable {
    private let lock = NSLock()
    private var value: T?
    private var waiting: CheckedContinuation<T?, Never>?
    private var timer: Task<Void, Never>?
    private var round = 0

    func complete(_ v: T) {
        lock.lock()
        guard value == nil else { lock.unlock(); return }
        value = v
        let c = waiting, t = timer
        waiting = nil
        timer = nil
        lock.unlock()
        t?.cancel()
        c?.resume(returning: v)
    }

    /// The value, or nil when it isn't there within `seconds`. One waits at a time.
    func value(within seconds: Double) async -> T? {
        await withCheckedContinuation { c in
            lock.lock()
            if let v = value {
                lock.unlock()
                c.resume(returning: v)
                return
            }
            waiting = c
            round += 1
            let mine = round
            timer = Task { [weak self] in
                try? await Task.sleep(nanoseconds: UInt64(max(0, seconds) * 1_000_000_000))
                self?.giveUp(mine)
            }
            lock.unlock()
        }
    }

    private func giveUp(_ mine: Int) {
        lock.lock()
        guard round == mine, let c = waiting else { lock.unlock(); return }
        waiting = nil
        timer = nil
        lock.unlock()
        c.resume(returning: nil)
    }
}

/// So many at a time, first come first served.
final class Turn: @unchecked Sendable {
    private let lock = NSLock()
    private var free: Int
    private var line: [CheckedContinuation<Void, Never>] = []
    init(_ places: Int = 1) { free = places }

    func take() async {
        await withCheckedContinuation { c in
            lock.lock()
            if free > 0 {
                free -= 1
                lock.unlock()
                c.resume()
            } else {
                line.append(c)
                lock.unlock()
            }
        }
    }

    func give() {
        lock.lock()
        if line.isEmpty {
            free += 1
            lock.unlock()
        } else {
            let c = line.removeFirst()
            lock.unlock()
            c.resume()
        }
    }
}

/// A nudge that isn't lost when nobody is waiting for it yet. Several count as one.
final class Nudge: @unchecked Sendable {
    private let lock = NSLock()
    private var there = false
    private var waiting: CheckedContinuation<Bool, Never>?
    private var timer: Task<Void, Never>?
    private var round = 0

    func send() {
        lock.lock()
        let c = waiting, t = timer
        waiting = nil
        timer = nil
        if c == nil { there = true }
        lock.unlock()
        t?.cancel()
        c?.resume(returning: true)
    }

    /// Takes one that is already there.
    func take() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        let was = there
        there = false
        return was
    }

    /// True when a nudge came within `seconds`.
    func wait(within seconds: Double) async -> Bool {
        await withCheckedContinuation { c in
            lock.lock()
            if there {
                there = false
                lock.unlock()
                c.resume(returning: true)
                return
            }
            waiting = c
            round += 1
            let mine = round
            timer = Task { [weak self] in
                try? await Task.sleep(nanoseconds: UInt64(max(0, seconds) * 1_000_000_000))
                self?.giveUp(mine)
            }
            lock.unlock()
        }
    }

    private func giveUp(_ mine: Int) {
        lock.lock()
        guard round == mine, let c = waiting else { lock.unlock(); return }
        waiting = nil
        timer = nil
        lock.unlock()
        c.resume(returning: false)
    }
}

/// Reading loosely typed JSON.
enum Json {
    static func object(_ d: Data) -> [String: Any]? { (try? JSONSerialization.jsonObject(with: d)) as? [String: Any] }
    static func str(_ v: Any?) -> String { v as? String ?? "" }
    static func int(_ v: Any?) -> Int {
        guard let n = v as? NSNumber else { return 0 }
        let d = n.doubleValue
        return d.isFinite && abs(d) < 9e18 ? n.intValue : 0
    }
    static func dbl(_ v: Any?) -> Double { (v as? NSNumber)?.doubleValue ?? 0 }
    static func bool(_ v: Any?, _ otherwise: Bool = false) -> Bool { (v as? NSNumber)?.boolValue ?? otherwise }
    static func text(_ o: Any) -> String { (try? JSONSerialization.data(withJSONObject: o, options: [.sortedKeys])).map { String(decoding: $0, as: UTF8.self) } ?? "{}" }
    static func data(_ o: Any) -> Data { (try? JSONSerialization.data(withJSONObject: o, options: [.sortedKeys])) ?? Data("{}".utf8) }
}
