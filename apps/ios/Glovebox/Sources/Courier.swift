import Foundation

/// What the phone is doing with CANary right now, for the screens.
struct Collecting: Equatable {
    /// The drive being copied over, how much of it is here and how big it is.
    var drive = ""
    var have = 0
    var size = 0
    var bytesPerS = 0
    /// It is still being recorded: this is what there is of it so far.
    var recording = false
    /// CANary is still packing drives; there is nothing to copy until it is done with one.
    var packing = 0
    var car = ""
    var driving = false
    /// Why CANary stays awake, in its words; empty when it is about to sleep.
    var awake = ""
    /// False when someone switched "Upload recorded drives" off on CANary: it keeps them to itself.
    var shares = true
}

/// Copies everything CANary has for Glovebox to the phone while the two are connected (CANary 0.8 and later):
/// the check-in, the vehicle profile once, and the drives, newest first, in small pieces it can go on from after
/// any drop. A drive that is still being recorded is copied as it grows, so nearly all of it is on the phone by
/// the time the engine stops. It then tells CANary which drives the phone holds and which ones Glovebox has.
///
/// It never talks to the internet: `Deliverer` takes it from there, whenever there is any.
///
/// Plain Swift. The same as the Android app's `Courier.kt`; change both together.
final class Courier: @unchecked Sendable {
    private static let smallest = 2 * 1024
    private static let largest = 32 * 1024
    /// What a piece should take: short enough that whoever is looking at CANary's pages hardly notices.
    private static let pieceSeconds = 0.9
    private static let checkinEvery = 600.0
    /// Another phone said it holds a drive: it has this long to deliver it before this one collects it too.
    private static let othersHave = 24 * 3600
    private static let roomWanted = 200 * 1024 * 1024

    private let store: CourierStore
    private let session: LinkSession
    /// What CANary calls this phone in its lists.
    private let me: String
    private let clock: () -> Double
    /// Room on the phone, so a full one is left alone.
    private let room: () -> Int
    /// Something new is on the phone: there may be something to deliver.
    private let arrived: () -> Void
    private let changed: (Collecting) -> Void

    private let wake = Nudge()
    private var piece = 8 * 1024
    private var checkedInAt = 0.0
    private var checkedInRev = -1
    private var wasDriving = false
    private let lock = NSLock()
    private var _closed = false
    private var state = Collecting() { didSet { if state != oldValue { changed(state) } } }

    init(_ store: CourierStore, _ session: LinkSession, me: String, clock: @escaping () -> Double = { Date().timeIntervalSince1970 }, room: @escaping () -> Int = { Int.max },
         changed: @escaping (Collecting) -> Void = { _ in }, arrived: @escaping () -> Void = {}) {
        self.store = store
        self.session = session
        self.me = me
        self.clock = clock
        self.room = room
        self.changed = changed
        self.arrived = arrived
    }

    private var closed: Bool {
        lock.lock()
        defer { lock.unlock() }
        return _closed
    }

    /// The device said something changed, a drive was delivered, or the person asked.
    func poke() { wake.send() }

    func close() {
        lock.lock()
        _closed = true
        lock.unlock()
        poke()
    }

    private static func sleep(_ seconds: Double) async { try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000)) }

    /// Copies until the connection ends.
    func run() async {
        var silent = 0
        while !closed {
            let r = await session.api("GET", "/api/outbox")
            guard r.status == 200, let box = CanaryOutbox.parse(r.body) else {
                silent += 1
                if r.status == 503 || silent > 5 { return }
                await Self.sleep(1.5)
                continue
            }
            silent = 0
            let c = store.listed(box)
            await setClock(box)
            await tell(box)
            await checkIn(box)
            await profile(box)
            let next = next(box, store.get(c.device) ?? c)
            state = Collecting(packing: box.drives.filter { $0.state == "packing" }.count, car: box.car, driving: box.driving, awake: box.canSleep ? "" : box.awakeBecause, shares: box.share)
            guard let next else {
                // the device speaks up when something changes; the wait is for the case it can't
                _ = await wake.wait(within: box.driving || box.drives.contains { $0.state == "packing" } ? 15 : 30)
                continue
            }
            if !(await copy(box, next)) { return }
        }
    }

    /// The drive to copy next: whole ones first, newest first; then what there is of the ones still growing.
    private func next(_ box: CanaryOutbox, _ c: Carried) -> Listed? {
        if room() < Self.roomWanted {
            Trace.log("courier", "the phone is nearly full: nothing is collected")
            return nil
        }
        let mine = Dictionary(c.drives.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        let open = box.drives.filter { l in
            mine[l.id]?.stage == .collecting && !l.uploading && (l.heldBy.isEmpty || l.heldBy == me || box.time - l.heldAt > Self.othersHave)
                && (l.copyingBy.isEmpty || l.copyingBy == me) // another phone in the car is at it: take a different one
        }
        return open.first { $0.final } ?? open.first { $0.size - store.have(box.device, $0.id) >= 4096 }
    }

    /// Copies what there is of a drive. False when the connection is gone.
    private func copy(_ box: CanaryOutbox, _ l: Listed) async -> Bool {
        var have = store.have(box.device, l.id)
        if have > l.size { // packed again and shorter for now: what is here is still right, more will come
            if !l.final { return true }
            store.startOver(box.device, l.id, "it changed on CANary")
            have = 0
        }
        let began = clock()
        let from0 = have
        let name = me.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""
        var stuck = 0
        while have < l.size && !closed {
            let t0 = clock()
            let r = await session.api("GET", "/api/outbox/file", query: "id=\(l.id)&from=\(have)&max=\(piece)&by=\(name)")
            if r.status == 503 { return false }
            if r.status != 200 || r.body.isEmpty {
                Trace.log("courier", "\(l.id) at \(have): \(r.status)")
                stuck += 1
                if r.status == 404 || r.status == 410 || stuck > 3 { return true } // look at the list again
                piece = max(piece / 2, Self.smallest)
                await Self.sleep(0.4)
                continue
            }
            stuck = 0
            let now = store.append(box.device, l.id, from: have, r.body)
            if now == have { return true }
            have = now
            let took = max(clock() - t0, 0.001)
            // aim for pieces of about a second, changing a little at a time
            let fit = Int(Double(r.body.count) / took * Self.pieceSeconds)
            piece = min(max(min(max(fit, piece / 2), piece * 2), Self.smallest), Self.largest)
            state.drive = l.id
            state.have = have
            state.size = l.size
            state.bytesPerS = Int(Double(have - from0) / max(clock() - began, 0.001))
            state.recording = l.state == "recording"
            // a drive that just became ready goes before the rest of an old one
            if !l.final && wake.take() {
                poke()
                return true
            }
        }
        if l.final && have == l.size {
            let right = store.finish(box.device, l.id)
            Trace.log("courier", "\(l.id) \(right ? "is here" : "came over damaged; again from the start"): \(l.size) B, \(Int((clock() - began) * 1000)) ms for \(have - from0) B")
            if right {
                await tellHeld(l.id)
                arrived()
            }
        }
        return true
    }

    // MARK: the rest of what is said

    /// CANary's clock comes from the phone when it is off: drives are dated by it.
    private func setClock(_ box: CanaryOutbox) async {
        let now = clock()
        if abs(box.time - Int(now)) <= 5 { return }
        let r = await session.api("POST", "/api/time", body: Json.data(["unix": Int(clock()), "tz_offset_min": TimeZone.current.secondsFromGMT(for: Date(timeIntervalSince1970: now)) / 60]))
        Trace.log("courier", "CANary's clock was \(box.time - Int(now)) s off; set (\(r.status))")
    }

    /// Which of its drives are on the phone, and which ones Glovebox has.
    private func tell(_ box: CanaryOutbox) async {
        guard let c = store.get(box.device) else { return }
        let mine = Dictionary(c.drives.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        var say: [[String: Any]] = []
        var delivered = Set<String>()
        for l in box.drives {
            guard let d = mine[l.id] else { continue }
            if d.stage == .delivered {
                say.append(["id": l.id, "state": "delivered"])
                delivered.insert(l.id)
            } else if d.stage == .here && l.heldBy != me {
                say.append(["id": l.id, "state": "held"])
            }
        }
        if say.isEmpty { return }
        let r = await session.api("POST", "/api/outbox/ack", body: Json.data(["by": me, "drives": say] as [String: Any]))
        Trace.log("courier", "told CANary about \(say.count) drives (\(delivered.count) delivered): \(r.status)")
        if r.status == 200 { store.told(box.device, delivered) }
    }

    private func tellHeld(_ id: String) async {
        _ = await session.api("POST", "/api/outbox/ack", body: Json.data(["by": me, "drives": [["id": id, "state": "held"]]] as [String: Any]))
    }

    /// The check-in: at the start, when a drive ends, when something changed, and now and then.
    private func checkIn(_ box: CanaryOutbox) async {
        let now = clock()
        let ended = wasDriving && !box.driving
        wasDriving = box.driving
        let changed = box.rev != checkedInRev && now - checkedInAt > 60 && !box.driving
        if checkedInAt != 0 && !ended && !changed && now - checkedInAt < Self.checkinEvery { return }
        let r = await session.api("GET", "/api/checkin")
        if r.status != 200 { return }
        store.checkin(box.device, r.body, at: Int(now))
        checkedInAt = now
        checkedInRev = box.rev
        arrived()
    }

    /// The vehicle profile, once: Glovebox needs it to make sense of the drives.
    private func profile(_ box: CanaryOutbox) async {
        if box.profile.isEmpty || store.hasProfile(box.device, box.profile) { return }
        var whole = Data()
        while true {
            let r = await session.api("GET", "/api/profile", query: "offset=\(whole.count)&length=\(Self.largest)")
            if r.status != 200 { return }
            whole.append(r.body)
            if r.body.isEmpty || whole.count >= r.total ?? whole.count { break }
        }
        let right = store.profile(box.device, box.profile, whole)
        Trace.log("courier", "profile \(box.profile): \(whole.count) B \(right ? "kept" : "does not match its hash")")
        if right { arrived() }
    }
}

extension LinkCodec.ApiReply {
    /// "…; total=N" on a part of a bigger answer: how big the whole of it is.
    var total: Int? {
        guard let r = contentType.range(of: "total=") else { return nil }
        return Int(contentType[r.upperBound...].prefix { $0.isASCII && $0.isNumber })
    }
}
