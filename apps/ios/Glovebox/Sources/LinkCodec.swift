import Foundation

/// The CANary phone link's bytes (au12/CANary `docs/phone-link.md`, `link.c`), as in the Android app:
///
///     piece:    [flags][bytes...]          flags bit 7: first piece of a message
///     message:  [kind][length, 4 bytes, big endian][payload]
enum LinkCodec {
    /// The largest message a CANary takes.
    static let maxMessage = 64 * 1024 + 512
    /// The largest one the phone takes. CANary before 0.8 sends an upload through the phone as one message however
    /// big it is, and a vehicle profile is 146 KB: thrown away here as "too big" with no answer, it stopped every
    /// drive behind it from ever being sent.
    static let maxIncoming = 4 * 1024 * 1024

    /// What CANary calls a phone (23 characters at most): its model and three characters of its own. Without those,
    /// two phones of the same model in one car would pass for one, and an iPhone only ever says "iPhone".
    static func phoneName(_ model: String, key: String) -> String {
        let name = String(model.filter { $0.isASCII && $0 >= " " && $0 <= "~" }.prefix(19)).trimmingCharacters(in: .whitespaces)
        return (name.isEmpty ? "Phone" : name) + " " + CourierStore.fnv(Data(key.utf8)).suffix(3)
    }

    /// A phone's name towards CANary, for people: without the three characters that only tell two alike apart.
    static func shownPhone(_ name: String) -> String {
        let end = name.utf8.suffix(4)
        let marked = end.count == 4 && end.first == UInt8(ascii: " ") && end.dropFirst().allSatisfy { ($0 >= 48 && $0 <= 57) || ($0 >= 97 && $0 <= 102) }
        let shown = (marked ? String(name.dropLast(4)) : name).trimmingCharacters(in: .whitespaces)
        return shown.isEmpty ? "another phone" : shown
    }

    /// Splits one message into pieces of at most `pieceSize` bytes, flags byte included.
    static func pieces(kind: Character, payload: Data, pieceSize: Int) -> [Data] {
        let body = min(max(pieceSize, 9), 510) - 1
        var msg = Data()
        msg.append(kind.asciiValue ?? 0)
        let n = UInt32(payload.count)
        msg.append(contentsOf: [UInt8(n >> 24 & 0xFF), UInt8(n >> 16 & 0xFF), UInt8(n >> 8 & 0xFF), UInt8(n & 0xFF)])
        msg.append(payload)
        var out: [Data] = []
        var off = 0
        let bytes = [UInt8](msg)
        while off < bytes.count {
            let end = min(off + body, bytes.count)
            var piece = Data([off == 0 ? 0x80 : 0x00])
            piece.append(contentsOf: bytes[off..<end])
            out.append(piece)
            off = end
        }
        return out
    }

    /// Puts pieces back together, one message at a time, like the device.
    final class Assembler {
        private var head: [UInt8] = []
        private var want = -1
        private var body = Data()

        func reset() {
            head = []
            want = -1
            body = Data()
        }

        /// Feeds one piece; returns the message it completed, if it did.
        func feed(_ piece: Data) -> (Character, Data)? {
            let bytes = [UInt8](piece)
            guard let flags = bytes.first else { return nil }
            if flags & 0x80 != 0 { reset() } else if head.isEmpty { return nil }
            for b in bytes.dropFirst() {
                if head.count < 5 {
                    head.append(b)
                    if head.count == 5 {
                        want = Int(head[1]) << 24 | Int(head[2]) << 16 | Int(head[3]) << 8 | Int(head[4])
                        if want < 0 || want > LinkCodec.maxIncoming { reset(); return nil }
                        if want == 0 { return done() }
                    }
                    continue
                }
                body.append(b)
                if body.count == want { return done() }
            }
            return nil
        }

        private func done() -> (Character, Data) {
            let m = (Character(UnicodeScalar(head[0])), body)
            reset()
            return m
        }
    }

    /// Is `url` on the Glovebox server at `base`? Same scheme, host and port, under its path.
    static func sameServer(_ url: String, base: String) -> Bool {
        guard let u = URLComponents(string: url), let b = URLComponents(string: base.hasSuffix("/") ? base : base + "/"),
              let us = u.scheme?.lowercased(), let bs = b.scheme?.lowercased(), us == bs,
              let uh = u.host?.lowercased(), let bh = b.host?.lowercased(), uh == bh else { return false }
        func port(_ c: URLComponents, _ s: String) -> Int { c.port ?? (s == "https" ? 443 : 80) }
        // the address alone ("https://host", how a device keeps it) has an empty path: the same place as "/"
        let path = u.path.hasSuffix("/") ? u.path : u.path + "/"
        return port(u, us) == port(b, bs) && u.user == nil && path.hasPrefix(b.path) && !u.path.contains("..")
    }

    /// What `url` asks of the server at `base`: the path there and the query. Nil when it is somewhere else.
    static func pathOn(_ url: String, base: String) -> String? {
        guard sameServer(url, base: base), let u = URLComponents(string: url), let b = URLComponents(string: base.hasSuffix("/") ? base : base + "/") else { return nil }
        let p = u.percentEncodedPath.dropFirst(b.percentEncodedPath.count - 1) + (u.percentEncodedQuery.map { "?" + $0 } ?? "")
        return p.hasPrefix("/") ? String(p) : "/" + p
    }

    // MARK: payloads

    static func pairWithCode(_ code: String, key: String) -> Data { Data("code \(code)\n\(key)".utf8) }
    static func signIn(_ key: String) -> Data { Data("key \(key)".utf8) }
    /// First-time setup: a CANary with no phone yet takes the first one without a code (0.4 to 0.7: for 15 minutes after it starts).
    static func pairSetup(_ key: String) -> Data { Data("setup\n\(key)".utf8) }

    struct PairReply { let ok: Bool; let deviceId: String; let name: String; let reason: String }

    static func pairReply(_ payload: Data) -> PairReply {
        let s = String(decoding: payload, as: UTF8.self)
        if s.hasPrefix("ok ") {
            let rest = s.dropFirst(3)
            if let nl = rest.firstIndex(of: "\n") {
                return PairReply(ok: true, deviceId: String(rest[..<nl]), name: String(rest[rest.index(after: nl)...]), reason: "")
            }
            return PairReply(ok: true, deviceId: String(rest), name: "", reason: "")
        }
        let reason = s.hasPrefix("no ") ? String(s.dropFirst(3)) : s
        return PairReply(ok: false, deviceId: "", name: "", reason: reason.isEmpty ? "refused" : reason)
    }

    static func apiRequest(method: String, path: String, query: String?, body: Data?) -> Data {
        var d = Data("\(method)\n\(path)\n\(query ?? "")\n\n".utf8)
        if let body { d.append(body) }
        return d
    }

    struct ApiReply { let status: Int; let contentType: String; let body: Data }

    /// 'a': "<status>\n<content type>\n\n<body>".
    static func apiReply(_ payload: Data) -> ApiReply {
        let (lines, body) = split(payload, 3)
        return ApiReply(status: Int(lines.first ?? "") ?? 500, contentType: lines.count > 1 ? lines[1] : "", body: body)
    }

    // Protocol 2 (CANary 0.8): every request has a number, and its answer carries it back.

    /// 'Q': "<number>\n<method>\n<path>\n<query>\n\n<body>".
    static func numberedRequest(_ id: Int, method: String, path: String, query: String?, body: Data?) -> Data {
        Data("\(id)\n".utf8) + apiRequest(method: method, path: path, query: query, body: body)
    }

    /// 'q': "<number>\n<status>\n<content type>\n\n<body>". The number is -1 for something that isn't an answer.
    static func numberedReply(_ payload: Data) -> (id: Int, reply: ApiReply) {
        let bytes = [UInt8](payload.prefix(10))
        guard let nl = bytes.firstIndex(of: 0x0A), nl > 0, let id = Int(String(decoding: bytes[..<nl], as: UTF8.self)), id >= 0 else {
            return (-1, ApiReply(status: 500, contentType: "", body: Data()))
        }
        return (id, apiReply(Data(payload.dropFirst(nl + 1))))
    }

    struct HttpRequest { let method: String; let url: String; let apiKey: String; let contentType: String; let body: Data }

    /// 'H': "<method>\n<url>\n<api key>\n<content type>\n\n<body>".
    static func httpRequest(_ payload: Data) -> HttpRequest {
        let (l, body) = split(payload, 5)
        func at(_ i: Int) -> String { i < l.count ? l[i] : "" }
        return HttpRequest(method: at(0), url: at(1), apiKey: at(2), contentType: at(3), body: body)
    }

    /// 'h': "<status>\n<server time, unix seconds>\n<location>\n\n<body>". Status 0 means it failed.
    static func httpReply(status: Int, serverTime: Int64, location: String, body: Data) -> Data {
        var d = Data("\(status)\n\(serverTime)\n\(location.replacingOccurrences(of: "\n", with: ""))\n\n".utf8)
        d.append(body)
        return d
    }

    /// The first `n` lines as text (the last of them is the blank line), then the rest as bytes.
    private static func split(_ p: Data, _ n: Int) -> ([String], Data) {
        let bytes = [UInt8](p)
        var lines: [String] = []
        var start = 0
        var i = 0
        while i < bytes.count && lines.count < n {
            if bytes[i] == 0x0A {
                lines.append(String(decoding: bytes[start..<i], as: UTF8.self))
                start = i + 1
            }
            i += 1
        }
        if lines.count < n {
            lines.append(String(decoding: bytes[start...], as: UTF8.self))
            return (lines, Data())
        }
        return (lines, Data(bytes[start...]))
    }
}
