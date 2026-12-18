import Foundation

/// Markdown as Glovebox's notes use it, read into blocks the screens draw as rich text. A port of the Android
/// app's data/Markdown.kt (change both together): headings, bold, italic, strikethrough, code, links, lists
/// with checkboxes, quotes, tables and rules; a line break is a line break, as on the web page.
///
/// It never fails and its work is bounded, whatever the text: a note is something a person typed, pasted or
/// synced from anywhere.
indirect enum MdInline: Equatable {
    case text(String)
    case bold([MdInline])
    case italic([MdInline])
    case strike([MdInline])
    case code(String)
    case link([MdInline], String)
    case image(String, String)
    case lineBreak
}

indirect enum MdBlock: Equatable {
    case heading(Int, [MdInline])
    case paragraph([MdInline])
    /// One list line: indent, ordered, number, checkbox (nil for an ordinary item), text.
    case item(Int, Bool, Int, Bool?, [MdInline])
    case quote([MdBlock])
    case code(String, String)
    case rule
    case table([[MdInline]], [[[MdInline]]])
}

enum Markdown {
    static let maxInput = 200_000
    private static let maxDepth = 6
    private static let maxIndent = 6
    private static let maxCols = 12
    private static let maxRows = 400
    private static let maxWork = 400_000

    final class Budget { var work = 0 }

    static func parse(_ source: String) -> [MdBlock] {
        let cut = source.count > maxInput
        var b = blocks(lines(source), 0, Budget())
        if cut { b.append(.paragraph([.text("…")])) }
        return b
    }

    /// The text without its markup, on one line, for previews.
    static func plain(_ source: String, max: Int = 240) -> String {
        var out = ""
        func walk(_ nodes: [MdInline]) {
            for n in nodes {
                if out.count > max * 2 { return }
                switch n {
                case .text(let t): out += t
                case .bold(let c), .italic(let c), .strike(let c): walk(c)
                case .code(let t): out += t
                case .link(let c, _): walk(c)
                case .image(let alt, _): out += alt
                case .lineBreak: out += " "
                }
            }
        }
        func walkBlocks(_ bs: [MdBlock]) {
            for b in bs {
                if out.count > max * 2 { return }
                switch b {
                case .heading(_, let t), .paragraph(let t): walk(t)
                case .item(_, _, _, _, let t): walk(t)
                case .quote(let inner): walkBlocks(inner)
                case .code(let t, _): out += t
                case .rule: break
                case .table(let h, let rows): h.forEach { walk($0); out += " " }; rows.forEach { $0.forEach { walk($0); out += " " } }
                }
                out += " "
            }
        }
        walkBlocks(parse(source))
        let text = out.split(whereSeparator: { $0.isWhitespace }).joined(separator: " ")
        return text.count > max ? String(text.prefix(max)).trimmingCharacters(in: .whitespaces) + "…" : text
    }

    /// Only addresses that are safe to open: web, mail and phone links, and paths on the Glovebox server.
    static func safeUrl(_ raw: String) -> String? {
        var url = raw.trimmingCharacters(in: .whitespaces)
        if url.hasPrefix("<") && url.hasSuffix(">") && url.count >= 2 { url = String(url.dropFirst().dropLast()).trimmingCharacters(in: .whitespaces) }
        if url.isEmpty || url.count > 2000 || url.unicodeScalars.contains(where: { $0.properties.generalCategory == .control || $0 == " " }) { return nil }
        let lower = url.lowercased()
        if lower.hasPrefix("http://") || lower.hasPrefix("https://") || lower.hasPrefix("mailto:") || lower.hasPrefix("tel:") { return url }
        if url.hasPrefix("/") && !url.hasPrefix("//") { return url }
        return nil
    }

    // MARK: blocks

    private static func lines(_ source: String) -> [[Character]] {
        let cut = source.count > maxInput ? String(source.prefix(maxInput)) : source
        let clean = cut.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
            .replacingOccurrences(of: "\t", with: "    ").replacingOccurrences(of: "\u{0}", with: "")
        return clean.split(separator: "\n", omittingEmptySubsequences: false).map { Array($0) }
    }

    private static func trimmed(_ l: [Character]) -> [Character] {
        var a = 0, b = l.count
        while a < b && l[a].isWhitespace { a += 1 }
        while b > a && l[b - 1].isWhitespace { b -= 1 }
        return Array(l[a..<b])
    }

    private static func blocks(_ lines: [[Character]], _ depth: Int, _ budget: Budget) -> [MdBlock] {
        var out: [MdBlock] = []
        var para: [String] = []
        func flush() {
            if !para.isEmpty { out.append(.paragraph(inline(para.joined(separator: "\n"), budget))); para.removeAll() }
        }
        var i = 0
        while i < lines.count {
            let line = lines[i]
            let t = trimmed(line)
            if let fence = fenceOf(line) {
                flush()
                let lang = String(t.dropFirst(fence.count).drop { $0 == " " }.prefix { !$0.isWhitespace }.prefix(40))
                var body: [String] = []
                i += 1
                while i < lines.count && !closesFence(lines[i], fence) { body.append(String(lines[i])); i += 1 }
                i += 1
                out.append(.code(body.joined(separator: "\n"), lang))
                continue
            }
            if t.isEmpty { flush(); i += 1; continue }
            if !para.isEmpty && (t.allSatisfy { $0 == "=" } || (t.count >= 2 && t.allSatisfy { $0 == "-" })) {
                out.append(.heading(t[0] == "=" ? 1 : 2, inline(para.joined(separator: "\n"), budget)))
                para.removeAll()
                i += 1
                continue
            }
            if isRule(t) { flush(); out.append(.rule); i += 1; continue }
            if let h = headingOf(line) { flush(); out.append(.heading(h.0, inline(h.1, budget))); i += 1; continue }
            if t.first == ">" {
                flush()
                var inner: [[Character]] = []
                while i < lines.count, let first = trimmed(lines[i]).first, first == ">" {
                    var rest = Array(trimmed(lines[i]).dropFirst())
                    if rest.first == " " { rest.removeFirst() }
                    inner.append(rest)
                    i += 1
                }
                out.append(depth < maxDepth ? .quote(blocks(inner, depth + 1, budget)) : .paragraph([.text(inner.map { String($0) }.joined(separator: " "))]))
                continue
            }
            if let item = itemOf(line) {
                flush()
                var text = item.text
                i += 1
                while i < lines.count {
                    let next = lines[i]
                    if trimmed(next).isEmpty || !(next.count >= 2 && next[0] == " " && next[1] == " ") || itemOf(next) != nil || fenceOf(next) != nil { break }
                    text += "\n" + String(trimmed(next))
                    i += 1
                }
                out.append(.item(item.indent, item.ordered, item.number, item.checked, inline(text, budget)))
                continue
            }
            if line.contains("|") && i + 1 < lines.count && isDivider(lines[i + 1]) {
                let header = cells(line)
                if (1...maxCols).contains(header.count) && cells(lines[i + 1]).count == header.count {
                    flush()
                    i += 2
                    var rows: [[[MdInline]]] = []
                    while i < lines.count && !trimmed(lines[i]).isEmpty && lines[i].contains("|") {
                        if rows.count < maxRows {
                            let c = cells(lines[i])
                            rows.append((0..<header.count).map { inline($0 < c.count ? c[$0] : "", budget) })
                        }
                        i += 1
                    }
                    out.append(.table(header.map { inline($0, budget) }, rows))
                    continue
                }
            }
            para.append(String(t))
            i += 1
        }
        flush()
        return out
    }

    private static func fenceOf(_ line: [Character]) -> String? {
        var p = 0
        while p < line.count && p < 3 && line[p] == " " { p += 1 }
        guard p < line.count, line[p] == "`" || line[p] == "~" else { return nil }
        let c = line[p]
        var q = p
        while q < line.count && line[q] == c { q += 1 }
        return q - p >= 3 ? String(line[p..<q]) : nil
    }

    private static func closesFence(_ line: [Character], _ fence: String) -> Bool {
        let t = trimmed(line)
        return t.count >= fence.count && t.allSatisfy { $0 == fence.first }
    }

    private static func isRule(_ t: [Character]) -> Bool {
        guard let c = t.first, c == "-" || c == "*" || c == "_" else { return false }
        var n = 0
        for ch in t { if ch == c { n += 1 } else if ch != " " { return false } }
        return n >= 3
    }

    private static func headingOf(_ line: [Character]) -> (Int, String)? {
        var p = 0
        while p < line.count && p < 3 && line[p] == " " { p += 1 }
        var level = 0
        while p < line.count && line[p] == "#" && level < 7 { level += 1; p += 1 }
        guard (1...6).contains(level) else { return nil }
        if p < line.count && line[p] != " " { return nil }
        var text = trimmed(Array(line[p...]))
        var end = text.count
        while end > 0 && text[end - 1] == "#" { end -= 1 }
        if end < text.count && (end == 0 || text[end - 1] == " ") { text = trimmed(Array(text[0..<end])) }
        return (level, String(text))
    }

    private struct ItemStart { let indent: Int; let ordered: Bool; let number: Int; let checked: Bool?; let text: String }

    private static func itemOf(_ line: [Character]) -> ItemStart? {
        var p = 0
        while p < line.count && line[p] == " " { p += 1 }
        guard p < line.count else { return nil }
        let indent = min(p / 2, maxIndent)
        var ordered = false, number = 0
        let c = line[p]
        if c == "-" || c == "*" || c == "+" {
            p += 1
        } else if let d = c.wholeNumberValue, c.isASCII {
            var q = p, n = 0
            while q < line.count, q - p < 9, line[q].isASCII, let dv = line[q].wholeNumberValue { n = n * 10 + dv; q += 1 }
            _ = d
            guard q < line.count, line[q] == "." || line[q] == ")" else { return nil }
            ordered = true
            number = n
            p = q + 1
        } else {
            return nil
        }
        guard p < line.count, line[p] == " " else { return nil }
        var text = trimmed(Array(line[(p + 1)...]))
        var checked: Bool?
        if text.count >= 3 && text[0] == "[" && text[2] == "]" && (text.count == 3 || text[3] == " ") {
            switch text[1] { case " ": checked = false; case "x", "X": checked = true; default: checked = nil }
            if checked != nil { text = trimmed(Array(text[3...])) }
        }
        return ItemStart(indent: indent, ordered: ordered, number: number, checked: checked, text: String(text))
    }

    private static func cells(_ line: [Character]) -> [String] {
        var t = trimmed(line)
        if t.first == "|" { t.removeFirst() }
        if t.last == "|" && !(t.count >= 2 && t[t.count - 2] == "\\") { t.removeLast() }
        var out: [String] = []
        var cell: [Character] = []
        var k = 0
        while k < t.count {
            let ch = t[k]
            if ch == "\\" && k + 1 < t.count && t[k + 1] == "|" { cell.append("|"); k += 2; continue }
            if ch == "|" { out.append(String(trimmed(cell))); cell.removeAll() } else { cell.append(ch) }
            k += 1
        }
        out.append(String(trimmed(cell)))
        return out.count > maxCols + 1 ? Array(out.prefix(maxCols + 1)) : out
    }

    private static func isDivider(_ line: [Character]) -> Bool {
        guard line.contains("-") else { return false }
        let c = cells(line)
        if c.isEmpty { return false }
        for cell in c {
            var core = Substring(cell)
            if core.hasPrefix(":") { core = core.dropFirst() }
            if core.hasSuffix(":") { core = core.dropLast() }
            if core.isEmpty || !core.allSatisfy({ $0 == "-" }) { return false }
        }
        return true
    }

    // MARK: inline

    static func inline(_ text: String) -> [MdInline] { inline(text, Budget()) }

    private static func inline(_ text: String, _ budget: Budget) -> [MdInline] { Inline(Array(text), 0, budget).parse() }

    private final class Inline {
        let s: [Character]
        let depth: Int
        let budget: Budget
        var out: [MdInline] = []
        var buf = ""
        var i = 0

        init(_ s: [Character], _ depth: Int, _ budget: Budget) { self.s = s; self.depth = depth; self.budget = budget }

        func flush() { if !buf.isEmpty { out.append(.text(buf)); buf = "" } }
        func emit(_ n: MdInline) { flush(); out.append(n) }
        func sub(_ from: Int, _ to: Int) -> [MdInline] { from < to ? Inline(Array(s[from..<to]), depth + 1, budget).parse() : [] }
        var searching: Bool { depth <= Markdown.maxDepth && budget.work < Markdown.maxWork }
        func append(_ from: Int, _ to: Int) { if from < to { buf += String(s[from..<to]) } }

        func parse() -> [MdInline] {
            while i < s.count {
                let c = s[i]
                if c == "\n" { emit(.lineBreak); i += 1; continue }
                if !searching { buf.append(c); i += 1; continue }
                switch c {
                case "\\": escape()
                case "`": code()
                case "!": if !(i + 1 < s.count && s[i + 1] == "[" && link(image: true)) { buf.append(c); i += 1 }
                case "[": if !link(image: false) { buf.append(c); i += 1 }
                case "<": if !angle() { buf.append(c); i += 1 }
                case "&": entity()
                case "*", "_": emphasis(c)
                case "~": strike()
                case "h", "H": if !bareUrl() { buf.append(c); i += 1 }
                default: buf.append(c); i += 1
                }
            }
            flush()
            return out
        }

        func escape() {
            if i + 1 < s.count {
                let n = s[i + 1]
                if n == "\n" { emit(.lineBreak); i += 2; return }
                if "\\`*_{}[]()#+-.!~|<>&\"'".contains(n) { buf.append(n); i += 2; return }
            }
            buf.append("\\")
            i += 1
        }

        func run(_ at: Int, _ c: Character) -> Int { var q = at; while q < s.count && s[q] == c { q += 1 }; return q - at }

        func code() {
            let n = run(i, "`")
            var j = i + n
            while j < s.count {
                budget.work += 1
                if s[j] == "`" {
                    let m = run(j, "`")
                    if m == n {
                        var body = String(s[(i + n)..<j]).replacingOccurrences(of: "\n", with: " ")
                        if body.count >= 2 && body.hasPrefix(" ") && body.hasSuffix(" ") && !body.trimmingCharacters(in: .whitespaces).isEmpty {
                            body = String(body.dropFirst().dropLast())
                        }
                        emit(.code(body))
                        i = j + m
                        return
                    }
                    j += m
                } else { j += 1 }
            }
            append(i, i + n)
            i += n
        }

        /// [text](url) and ![alt](url). Leaves `i` alone and answers false when this isn't one.
        func link(image: Bool) -> Bool {
            let open = image ? i + 1 : i
            var j = open + 1, nest = 1
            while j < s.count {
                budget.work += 1
                let ch = s[j]
                if ch == "\\" { j += 2; continue }
                if ch == "[" { nest += 1 }
                if ch == "]" { nest -= 1; if nest == 0 { break } }
                j += 1
            }
            guard j < s.count, nest == 0, j + 1 < s.count, s[j + 1] == "(" else { return false }
            var k = j + 2, parens = 1
            while k < s.count {
                budget.work += 1
                let ch = s[k]
                if ch == "\\" { k += 2; continue }
                if ch == "\n" { return false }
                if ch == "(" { parens += 1 }
                if ch == ")" { parens -= 1; if parens == 0 { break } }
                k += 1
            }
            guard k < s.count, parens == 0 else { return false }
            var target = String(s[(j + 2)..<k]).trimmingCharacters(in: .whitespaces)
            if let space = target.firstIndex(of: " ") { target = String(target[..<space]) }
            guard let url = Markdown.safeUrl(target) else { return false }
            if image { emit(.image(String(s[(open + 1)..<j]), url)) } else {
                let children = sub(open + 1, j)
                emit(.link(children.isEmpty ? [.text(url)] : children, url))
            }
            i = k + 1
            return true
        }

        /// <https://…>, <br> and nothing else: other tags show as they were typed.
        func angle() -> Bool {
            var close = i + 1
            while close < s.count && s[close] != ">" && s[close] != "\n" && close - i <= 2000 { close += 1 }
            guard close < s.count, s[close] == ">" else { return false }
            let inside = String(s[(i + 1)..<close])
            let lower = inside.lowercased().trimmingCharacters(in: .whitespaces)
            if lower == "br" || lower == "br/" || lower == "br /" { emit(.lineBreak); i = close + 1; return true }
            if lower.hasPrefix("http://") || lower.hasPrefix("https://") || lower.hasPrefix("mailto:") {
                guard let url = Markdown.safeUrl(inside) else { return false }
                emit(.link([.text(inside.hasPrefix("mailto:") ? String(inside.dropFirst(7)) : inside)], url))
                i = close + 1
                return true
            }
            return false
        }

        func entity() {
            var end = i + 1
            while end < s.count && end <= i + 9 && s[end] != ";" { end += 1 }
            if end < s.count && s[end] == ";" && end >= i + 2 {
                let name = String(s[(i + 1)..<end])
                var ch: String?
                switch name {
                case "amp": ch = "&"; case "lt": ch = "<"; case "gt": ch = ">"; case "quot": ch = "\""; case "apos": ch = "'"; case "nbsp": ch = "\u{00A0}"
                default:
                    if name.hasPrefix("#") {
                        let digits = name.dropFirst()
                        let code = digits.lowercased().hasPrefix("x") ? UInt32(digits.dropFirst(), radix: 16) : UInt32(digits)
                        if let code, code >= 0x20, let scalar = Unicode.Scalar(code) { ch = String(Character(scalar)) }
                    }
                }
                if let ch { buf += ch; i = end + 1; return }
            }
            buf.append("&")
            i += 1
        }

        func word(_ at: Int) -> Bool { at >= 0 && at < s.count && (s[at].isLetter || s[at].isNumber) }

        func emphasis(_ c: Character) {
            let r = run(i, c)
            let after = i + r
            let canOpen = after < s.count && !s[after].isWhitespace && !(c == "_" && word(i - 1))
            if canOpen {
                for k in stride(from: min(r, 3), through: 1, by: -1) {
                    let start = i + r - k
                    let close = closer(c, k, start + k)
                    if close < 0 { continue }
                    let inner = sub(start + k, close)
                    if inner.isEmpty { continue }
                    append(i, start)
                    emit(k == 3 ? .bold([.italic(inner)]) : k == 2 ? .bold(inner) : .italic(inner))
                    i = close + k
                    return
                }
            }
            append(i, i + r)
            i += r
        }

        /// Where a run of k (or, closing a longer run, its last k) of `c` closes, from `from`; -1 when nothing does.
        func closer(_ c: Character, _ k: Int, _ from: Int) -> Int {
            var j = from
            while j < s.count {
                budget.work += 1
                let ch = s[j]
                if ch == "\\" { j += 2; continue }
                if ch == "`" {
                    let n = run(j, "`")
                    var end = j + n
                    while end < s.count && !(s[end] == "`" && run(end, "`") == n) { end += 1; budget.work += 1 }
                    j = end < s.count ? end + n : j + n
                    continue
                }
                if ch == c {
                    let m = run(j, c)
                    let fits = k == 1 ? (m == 1 || m == 3) : m >= k
                    if fits && j + (m - k) > from && !s[j - 1].isWhitespace && !(c == "_" && word(j + m)) { return j + (m - k) }
                    j += m
                    continue
                }
                j += 1
            }
            return -1
        }

        func strike() {
            let r = run(i, "~")
            if r == 2 && i + 2 < s.count && !s[i + 2].isWhitespace {
                var j = i + 2
                while j < s.count {
                    budget.work += 1
                    if s[j] == "\\" { j += 2; continue }
                    if s[j] == "~" && run(j, "~") == 2 && !s[j - 1].isWhitespace {
                        let inner = sub(i + 2, j)
                        if !inner.isEmpty { emit(.strike(inner)); i = j + 2; return }
                        break
                    }
                    j += 1
                }
            }
            append(i, i + r)
            i += r
        }

        /// A bare https://… in running text.
        func bareUrl() -> Bool {
            if word(i - 1) { return false }
            func starts(_ p: String) -> Bool {
                let a = Array(p)
                guard i + a.count <= s.count else { return false }
                for (n, ch) in a.enumerated() where s[i + n].lowercased() != String(ch) { return false }
                return true
            }
            guard starts("https://") || starts("http://") else { return false }
            var j = i
            while j < s.count && !s[j].isWhitespace && s[j] != "<" && s[j] != ">" && j - i < 2000 { j += 1 }
            while j > i && ".,;:!?)]}'\"*_~".contains(s[j - 1]) { j -= 1 }
            let text = String(s[i..<j])
            guard text.count >= 10, let url = Markdown.safeUrl(text) else { return false }
            emit(.link([.text(text)], url))
            i = j
            return true
        }
    }
}
