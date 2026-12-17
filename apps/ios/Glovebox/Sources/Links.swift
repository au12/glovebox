import Foundation

/// Server addresses and the "Link a phone" code, shared by the app and its tests.
enum Links {
    /// "glovebox.example.com" → "https://glovebox.example.com"; trailing slashes dropped.
    static func normalise(_ url: String) -> String {
        var t = url.trimmingCharacters(in: .whitespacesAndNewlines)
        while t.hasSuffix("/") { t.removeLast() }
        if t.isEmpty { return t }
        return t.hasPrefix("http://") || t.hasPrefix("https://") ? t : "https://" + t
    }

    struct Link: Equatable { let server: String; let token: String }

    /// Reads the "Link a phone" code: glovebox://link?server=…&token=…
    static func parse(_ text: String) -> Link? {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard t.hasPrefix("glovebox://link?"), let c = URLComponents(string: t) else { return nil }
        let items = Dictionary((c.queryItems ?? []).map { ($0.name, $0.value ?? "") }, uniquingKeysWith: { a, _ in a })
        guard let server = items["server"], server.hasPrefix("http://") || server.hasPrefix("https://"),
              let token = items["token"], (16...128).contains(token.count), token.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber) })
        else { return nil }
        return Link(server: normalise(server), token: token)
    }
}
