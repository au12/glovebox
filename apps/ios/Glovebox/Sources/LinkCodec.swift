import Foundation

/// The CANary phone link's bytes (au12/CANary `docs/phone-link.md`, `link.c`), as in the Android app:
///
///     piece:    [flags][bytes...]          flags bit 7: first piece of a message
///     message:  [kind][length, 4 bytes, big endian][payload]
enum LinkCodec {
    static let maxMessage = 64 * 1024 + 512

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
                        if want < 0 || want > LinkCodec.maxMessage { reset(); return nil }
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
        return port(u, us) == port(b, bs) && u.user == nil && u.path.hasPrefix(b.path) && !u.path.contains("..")
    }

    // MARK: payloads

    static func pairWithCode(_ code: String, key: String) -> Data { Data("code \(code)\n\(key)".utf8) }
    static func signIn(_ key: String) -> Data { Data("key \(key)".utf8) }
    /// First-time setup: CANary 0.4+ takes the first phone without a code for a while after it starts.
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
