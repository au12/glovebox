import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
#if canImport(CanaryEngine)
import CanaryEngine // tools/check-app.sh; in the app it comes through the bridging header
#endif

/// The bytes to and from an OBD dongle, however it is connected. Called from the engine's threads; both calls may block.
protocol BytePipe: AnyObject {
    /// False when the connection is gone.
    func send(_ data: [UInt8]) -> Bool
    /// What has come, at most `max` bytes; empty when nothing did within `wait` ms; nil when the connection is gone.
    func receive(max: Int, wait: Int) -> [UInt8]?
}

/// CANary's engine (C, from au12/CANary, the same as in the Android app) on this phone: `phone_engine.h`.
final class PhoneEngine: @unchecked Sendable {
    enum Tell: Int32 { case gone, connected, shared, release, wake, odometer }
    private var h: OpaquePointer?
    private let lock = NSLock()
    private var held: BytePipe?

    /// `profiles`: the folder with the vehicle profiles and their index.
    init?(dir: URL, profiles: URL, device: String) {
        var phone = pe_phone()
        phone.pipe.ctx = Unmanaged.passUnretained(self).toOpaque()
        phone.pipe.write = { ctx, data, n in
            guard let ctx, let data, let p = Unmanaged<PhoneEngine>.fromOpaque(ctx).takeUnretainedValue().pipe else { return -1 }
            return p.send(bytes(data, n)) ? 0 : -1
        }
        phone.pipe.read = { ctx, buf, cap, wait in
            guard let ctx, let buf, let p = Unmanaged<PhoneEngine>.fromOpaque(ctx).takeUnretainedValue().pipe else { return -1 }
            return fill(buf, cap, p.receive(max: Int(cap), wait: Int(wait)))
        }
        phone.http = { _, req, out in
            guard let req, let out else { return }
            ask(req.pointee, out)
        }
        h = pe_create(dir.path, profiles.path, device, "Glovebox app (OBD dongle)", &phone)
        if h == nil { return nil }
    }

    deinit { if let h { pe_destroy(h) } }

    private var pipe: BytePipe? { lock.lock(); defer { lock.unlock() }; return held }

    /// The dongle's new connection, or nil once it is gone.
    func use(_ p: BytePipe?) {
        pe_dongle(h, Tell.gone.rawValue)
        lock.lock()
        held = p
        lock.unlock()
        if p != nil { pe_dongle(h, Tell.connected.rawValue) }
    }

    func tell(_ what: Tell) { pe_dongle(h, what.rawValue) }
    /// One round with the car; blocks for a few hundred milliseconds, longer while it looks for a new car's bus.
    func step() { pe_step(h) }
    /// One round of uploads.
    func sync() { pe_sync(h) }
    func endDrive(_ why: String) { pe_end_drive(h, why) }
    /// What this phone is called: on every drive it records, and in the check-ins.
    func phoneName(_ name: String) { pe_phone_name(h, name) }
    /// The VIN of the car the dongle is in; "?" while it may be another car than before, "" when the car says none.
    var vin: String {
        var v = [CChar](repeating: 0, count: 24)
        return pe_vin(h, &v, v.count) ? String(cString: v) : "?"
    }
    /// The supply voltage, measured by the dongle without a word on the car's bus.
    func voltage() -> Double? { let v = pe_voltage(h); return v.isNaN ? nil : v }

    /// Asks the dongle who it is; nil when it doesn't answer as one.
    func start() -> String? {
        var id = [CChar](repeating: 0, count: 64)
        return pe_dongle_start(h, &id, id.count) ? String(cString: id) : nil
    }

    var now: EngineNow {
        var n = pe_now()
        pe_get_now(h, &n)
        func known(_ v: Double) -> Double? { v.isNaN ? nil : v }
        return EngineNow(state: Int(n.state), driving: n.driving, rpm: known(n.rpm), odometerKm: n.odometer_km, odometerAt: Int(n.odometer_at), readsOdometer: n.reads_odometer,
                         voltage: known(n.voltage), distanceKm: n.distance_km, msPerRequest: known(n.ms))
    }

    func api(_ method: String, _ path: String, query: String? = nil, body: Data? = nil) -> (status: Int, body: Data) {
        var status: Int32 = 500, len = 0
        let text = body.map { String(decoding: $0, as: UTF8.self) }
        guard let r = pe_api(h, method, path, query, text, text?.utf8.count ?? 0, &status, &len) else { return (Int(status), Data()) }
        return (Int(status), Data(bytesNoCopy: r, count: len, deallocator: .free))
    }
}

private func bytes(_ p: UnsafePointer<CChar>, _ n: Int32) -> [UInt8] { p.withMemoryRebound(to: UInt8.self, capacity: Int(n)) { Array(UnsafeBufferPointer(start: $0, count: Int(n))) } }

private func fill(_ buf: UnsafeMutablePointer<CChar>, _ cap: Int32, _ got: [UInt8]?) -> Int32 {
    guard let got else { return -1 }
    let n = min(Int(cap), got.count)
    for i in 0..<n { buf[i] = CChar(bitPattern: got[i]) }
    return Int32(n)
}

/// One request of the engine to the Glovebox server; waits for the answer on the engine's thread.
private func ask(_ q: pe_request, _ out: UnsafeMutablePointer<pe_reply>) {
    guard let url = URL(string: String(cString: q.url)) else { return }
    var r = URLRequest(url: url, timeoutInterval: min(60, max(5, Double(q.timeout_ms) / 1000)))
    r.httpMethod = String(cString: q.method)
    if let k = q.key, k.pointee != 0 { r.setValue(String(cString: k), forHTTPHeaderField: "x-api-key") }
    r.setValue("true", forHTTPHeaderField: "culture-invariant")
    if let b = q.body, q.body_len > 0 { r.httpBody = Data(bytes: b, count: q.body_len) }
    if r.httpBody != nil { r.setValue(q.type.map { String(cString: $0) } ?? "application/octet-stream", forHTTPHeaderField: "Content-Type") }
    let done = DispatchSemaphore(value: 0)
    let box = Answer()
    EngineHttp.session.dataTask(with: r) { d, resp, _ in
        box.data = d
        box.response = resp as? HTTPURLResponse
        done.signal()
    }.resume()
    done.wait()
    guard let resp = box.response else { return }
    out.pointee.status = Int32(resp.statusCode)
    if let date = resp.value(forHTTPHeaderField: "Date"), let t = EngineHttp.date.date(from: date) { out.pointee.server_time = Int64(t.timeIntervalSince1970) }
    if let to = resp.value(forHTTPHeaderField: "Location") {
        withUnsafeMutableBytes(of: &out.pointee.location) { room in
            for (i, b) in to.utf8.prefix(room.count - 1).enumerated() { room[i] = b }
        }
    }
    if let d = box.data, !d.isEmpty, let m = malloc(d.count + 1) {
        d.copyBytes(to: m.assumingMemoryBound(to: UInt8.self), count: d.count)
        m.storeBytes(of: 0, toByteOffset: d.count, as: UInt8.self)
        out.pointee.body = m.assumingMemoryBound(to: CChar.self)
        out.pointee.body_len = d.count
    }
}

private final class Answer: @unchecked Sendable { var data: Data?; var response: HTTPURLResponse? }

/// Redirects are the engine's to judge: a sign-in page in the server's place isn't an answer.
private final class EngineHttp: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    static let session: URLSession = {
        let c = URLSessionConfiguration.ephemeral
        return URLSession(configuration: c, delegate: EngineHttp(), delegateQueue: nil)
    }()
    static let date: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = TimeZone(identifier: "GMT")
        f.dateFormat = "EEE, dd MMM yyyy HH:mm:ss zzz"
        return f
    }()
    func urlSession(_ s: URLSession, task: URLSessionTask, willPerformHTTPRedirection r: HTTPURLResponse, newRequest: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }
}

// MARK: - recognising and testing dongles

/// CANary's list of OBD dongles (dongles/known.json there), and its rules for recognising one. The same as on Android.
enum KnownDongles {
    static let text: String = (Bundle.main.url(forResource: "dongles", withExtension: "json").flatMap { try? String(contentsOf: $0, encoding: .utf8) }) ?? override ?? "{}"
    /// For running without an app bundle.
    nonisolated(unsafe) static var override: String?

    /// 3: a known one, 2: named like one, 1: has a service they use, 0: something else. And what to call it.
    static func likely(_ name: String?, services: [String]) -> (score: Int, label: String) {
        var label = [CChar](repeating: 0, count: 80)
        let score = pe_dongle_likely(text, name, services.isEmpty ? nil : services.joined(separator: ","), &label, label.count)
        return (Int(score), String(cString: label))
    }

    struct Channel: Equatable { let service: String, notify: String, write: String }
    /// Which characteristics to talk to it through, best first.
    static func pick(_ name: String?, services: String) -> [Channel] {
        guard let r = pe_dongle_pick(text, name, services) else { return [] }
        defer { free(r) }
        let all = (try? JSONSerialization.jsonObject(with: Data(String(cString: r).utf8))) as? [[String: Any]] ?? []
        return all.map { Channel(service: Json.str($0["service"]), notify: Json.str($0["notify"]), write: Json.str($0["write"])) }
    }
}

/// The engine's questions for a dongle nobody knows yet (canary_core/src/dongle.c).
final class DongleQuestions {
    private let t: OpaquePointer
    private let pipe: BytePipe

    init?(_ pipe: BytePipe, connection: [String: Any], app: String, withCar: Bool) {
        self.pipe = pipe
        var io = pe_pipe()
        io.ctx = Unmanaged.passUnretained(pipe as AnyObject).toOpaque()
        io.write = { ctx, data, n in
            guard let ctx, let data, let p = Unmanaged<AnyObject>.fromOpaque(ctx).takeUnretainedValue() as? BytePipe else { return -1 }
            return p.send(bytes(data, n)) ? 0 : -1
        }
        io.read = { ctx, buf, cap, wait in
            guard let ctx, let buf, let p = Unmanaged<AnyObject>.fromOpaque(ctx).takeUnretainedValue() as? BytePipe else { return -1 }
            return fill(buf, cap, p.receive(max: Int(cap), wait: Int(wait)))
        }
        guard let t = pe_test_new(&io, String(decoding: Json.data(connection), as: UTF8.self), app, withCar) else { return nil }
        self.t = t
    }

    deinit { pe_test_free(t) }

    /// False when it is done.
    func step() -> Bool { pe_test_step(t) }
    var status: (percent: Int, doing: String) {
        var doing = [CChar](repeating: 0, count: 96)
        let pc = pe_test_status(t, &doing, doing.count)
        return (Int(pc), String(cString: doing))
    }
    var report: String {
        guard let r = pe_test_report(t) else { return "{}" }
        defer { free(r) }
        return String(cString: r)
    }
}
