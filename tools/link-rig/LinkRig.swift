import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
#if canImport(Glibc)
import Glibc
#else
import Darwin
#endif

// The iPhone app's own link, courier and deliverer against the real CANary engine and the real server, without a phone
// or a radio. The same program, options and output as the Android app's `LinkRig.kt`; tools/link-rig/run.sh uses it
// with RIG_APP. Build: tools/link-rig/build-swift.sh OUT

private final class SocketPipe: LinkPipe, @unchecked Sendable {
    let fd: Int32
    let pieceSize: Int
    init(_ fd: Int32, _ pieceSize: Int) { self.fd = fd; self.pieceSize = pieceSize }
    func write(_ piece: Data) async -> Bool {
        let framed = [UInt8(piece.count >> 8), UInt8(piece.count & 0xFF)] + [UInt8](piece)
        var off = 0
        while off < framed.count {
            let n = framed.withUnsafeBytes { send(fd, $0.baseAddress! + off, framed.count - off, Int32(MSG_NOSIGNAL)) }
            if n <= 0 { return false }
            off += n
        }
        return true
    }
}

private struct HttpServer: GloveboxServer, @unchecked Sendable {
    let base: String
    let offlineUntil: Date
    func send(_ method: String, _ path: String, contentType: String?, body: Data?) async -> ServerAnswer {
        if Date() < offlineUntil { return ServerAnswer(0, "offline on purpose") }
        var r = URLRequest(url: URL(string: base + path)!, timeoutInterval: 60)
        r.httpMethod = method
        if let body { r.httpBody = body; r.setValue(contentType, forHTTPHeaderField: "Content-Type") }
        let request = r
        return await withCheckedContinuation { c in
            URLSession.shared.dataTask(with: request) { data, response, error in
                c.resume(returning: (response as? HTTPURLResponse).map { ServerAnswer($0.statusCode, data ?? Data()) } ?? ServerAnswer(0, "\(error.map { "\($0)" } ?? "no answer")"))
            }.resume()
        }
    }
}

private final class RigHost: LinkHost, @unchecked Sendable {
    let server: HttpServer
    let gone: Nudge
    var courier: Courier?
    var relays = 0
    init(_ server: HttpServer, _ gone: Nudge) { self.server = server; self.gone = gone }
    func relay(_ q: LinkCodec.HttpRequest) async -> Data {
        relays += 1
        let path = "/" + (q.url.components(separatedBy: "//").last ?? "").split(separator: "/").dropFirst().joined(separator: "/")
        let a = await server.send(q.method, path, contentType: q.contentType, body: q.method == "GET" ? nil : q.body)
        return LinkCodec.httpReply(status: a.status, serverTime: Int64(Date().timeIntervalSince1970), location: "", body: a.body)
    }
    func critical(_ json: Data) { print("   critical: \(String(decoding: json.prefix(120), as: UTF8.self))") }
    func event(_ event: [String: Any]) { courier?.poke() }
    func signedOut(_ reason: String) { print("   signed out: \(reason)"); gone.send() }
    func broken(_ why: String) { print("   broken: \(why)"); gone.send() }
}

private func connectTo(_ host: String, _ port: UInt16) -> Int32? {
    #if canImport(Glibc)
    let fd = socket(AF_INET, Int32(SOCK_STREAM.rawValue), 0)
    #else
    let fd = socket(AF_INET, SOCK_STREAM, 0)
    #endif
    var a = sockaddr_in()
    a.sin_family = sa_family_t(AF_INET)
    a.sin_port = port.bigEndian
    inet_pton(AF_INET, host, &a.sin_addr)
    let ok = withUnsafePointer(to: &a) { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { connect(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size)) } }
    if ok != 0 { close(fd); return nil }
    return fd
}

private func readExactly(_ fd: Int32, _ n: Int) -> [UInt8]? {
    var b = [UInt8](repeating: 0, count: n), got = 0
    while got < n {
        let r = b.withUnsafeMutableBytes { recv(fd, $0.baseAddress! + got, n - got, 0) }
        if r <= 0 { return nil }
        got += r
    }
    return b
}

@main
struct LinkRig {
    static func main() async {
        setvbuf(stdout, nil, _IOLBF, 0)
        var o: [String: String] = [:]
        for a in CommandLine.arguments.dropFirst() { let p = a.split(separator: "=", maxSplits: 1).map(String.init); o[p[0]] = p.count > 1 ? p[1] : "" }
        let link = o["link"]!.split(separator: ":").map(String.init)
        let dir = URL(fileURLWithPath: o["dir"] ?? "/tmp/link-rig-phone")
        let want = Int(o["want"] ?? "1")!, me = o["phone"] ?? "RigPhone"
        let started = Date()
        let until = started.addingTimeInterval(Double(o["seconds"] ?? "120")!)
        if o["trace"] != nil { Trace.open(dir.appendingPathComponent("trace"), enabled: true) }
        let store = CourierStore(dir.appendingPathComponent("courier"))
        let server = HttpServer(base: o["server"] ?? "http://127.0.0.1:8080", offlineUntil: started.addingTimeInterval(Double(o["offline"] ?? "0")!))
        let work = Nudge(), gone = Nudge()
        let host = RigHost(server, gone)
        let deliverer = Deliverer(store, server, phone: me)
        Task {
            while true {
                _ = await work.wait(within: 3)
                let r = await deliverer.run()
                if r.blocked != .nothing { print("   deliver: \(r.blocked.rawValue) \(r.detail)"); try? await Task.sleep(nanoseconds: 1_000_000_000) } else { host.courier?.poke() }
            }
        }
        func confirmed() -> Int { store.all().flatMap(\.drives).filter { $0.stage == .delivered && $0.told }.count }
        // with another phone at work too ("shared"), it is over when CANary has nothing left to hand to anyone
        let shared = o["shared"] != nil
        func finished() -> Bool {
            let all = store.all()
            if shared { return all.contains { $0.seenAt > 0 && $0.more == 0 } && all.allSatisfy { $0.checkinDelivered && $0.drives.allSatisfy { $0.stage == .delivered && $0.told } } }
            return confirmed() >= want && all.allSatisfy(\.checkinDelivered)
        }
        var connections = 0
        while Date() < until && !finished() {
            guard let fd = connectTo(link[0], UInt16(link[1])!) else { try? await Task.sleep(nanoseconds: 500_000_000); continue }
            connections += 1
            _ = gone.take()
            let session = LinkSession(SocketPipe(fd, Int(o["mtu"] ?? "244")!), host: host)
            Thread {
                while let h = readExactly(fd, 2), let p = readExactly(fd, Int(h[0]) << 8 | Int(h[1])) { session.feed(Data(p)) }
                session.close()
                gone.send()
            }.start()
            switch await session.signIn(key: o["key"] ?? "rigphonekey0123456789", code: o["code"], me: ["phone": me, "app": "0.12.0", "os": "rig", "courier": true]) {
            case let .ok(device, name, hello):
                store.named(device, name)
                if store.get(device)!.vehicleId == 0 { store.belongsTo(device, vehicleId: Int(o["vehicle"] ?? "1")!, name: "the rig's car", picked: false) }
                if hello != nil {
                    let c = Courier(store, session, me: me, arrived: { work.send() })
                    host.courier = c
                    let ended = Nudge()
                    Task { await c.run(); ended.send() }
                    while Date() < until && !finished() {
                        if await ended.wait(within: 0.2) || gone.take() { break }
                    }
                    c.close()
                    host.courier = nil
                } else {
                    print("   before 0.8: waiting while it sends through the phone")
                    while Date() < until, !(await gone.wait(within: 0.5)) {}
                }
            case let r: print("   sign-in: \(r)")
            }
            session.close()
            shutdown(fd, Int32(SHUT_RDWR))
            try? await Task.sleep(nanoseconds: 300_000_000)
            close(fd)
        }
        Trace.flush()
        let good = confirmed(), ok = shared ? finished() : good >= want
        print("\(ok ? "OK" : "NOT DONE"): \(good) drives delivered and confirmed of \(want) wanted, \(connections) connections, \(host.relays) relays, \(String(format: "%.1f", Date().timeIntervalSince(started))) s")
        for d in store.all().flatMap(\.drives) where d.stage != .delivered { print("   \(d.id) \(d.stage.rawValue) \(d.have)/\(d.size) \(d.error)") }
        exit(ok ? 0 : 1)
    }
}
