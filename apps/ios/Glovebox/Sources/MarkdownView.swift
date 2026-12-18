import SwiftUI

/// Notes as rich text. Whatever a note holds is drawn as headings, lists, checkboxes, tables and so on, never as its raw
/// markdown; `onLink` gets a tapped address (a web link, or a path on the Glovebox server).
struct MarkdownText: View {
    let source: String
    var size: CGFloat = 17
    var color: Color = GB.text
    var onLink: (String) -> Void = { _ in }

    var body: some View {
        MarkdownBlocks(blocks: Markdown.parse(source), size: size, color: color)
            .environment(\.openURL, OpenURLAction { url in onLink(url.absoluteString); return .handled })
    }
}

struct MarkdownBlocks: View {
    let blocks: [MdBlock]
    var size: CGFloat = 17
    var color: Color = GB.text

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            ForEach(Array(groups().enumerated()), id: \.offset) { _, g in
                switch g {
                case .one(let b): block(b)
                case .list(let items):
                    VStack(alignment: .leading, spacing: 4) { ForEach(Array(items.enumerated()), id: \.offset) { _, it in item(it) } }
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private enum Group { case one(MdBlock), list([MdBlock]) }

    /// A run of list lines sits closer together than paragraphs do.
    private func groups() -> [Group] {
        var out: [Group] = []
        var run: [MdBlock] = []
        for b in blocks {
            if case .item = b { run.append(b); continue }
            if !run.isEmpty { out.append(.list(run)); run = [] }
            out.append(.one(b))
        }
        if !run.isEmpty { out.append(.list(run)) }
        return out
    }

    @ViewBuilder private func block(_ b: MdBlock) -> some View {
        switch b {
        case .heading(let level, let t):
            Text(Self.attributed(t, size: size)).font(level == 1 ? .display(26) : level == 2 ? .display(22) : .barlow(size + 1, .semibold)).foregroundStyle(color)
                .padding(.top, 4)
        case .paragraph(let t):
            Text(Self.attributed(t, size: size)).font(.barlow(size)).foregroundStyle(color).fixedSize(horizontal: false, vertical: true)
        case .quote(let inner):
            HStack(alignment: .top, spacing: 12) {
                RoundedRectangle(cornerRadius: 2).fill(GB.lineStrong).frame(width: 3)
                MarkdownBlocks(blocks: inner, size: size, color: GB.text2)
            }
        case .code(let text, _):
            ScrollView(.horizontal, showsIndicators: false) {
                Text(text).font(.system(size: 14, design: .monospaced)).foregroundStyle(GB.text).padding(.horizontal, 14).padding(.vertical, 12)
            }
            .background(GB.sunken, in: RoundedRectangle(cornerRadius: 12)).overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(GB.line))
        case .rule:
            Rectangle().fill(GB.line).frame(height: 1).padding(.vertical, 6)
        case .table(let header, let rows):
            ScrollView(.horizontal, showsIndicators: false) {
                Grid(alignment: .leading, horizontalSpacing: 0, verticalSpacing: 0) {
                    GridRow { ForEach(Array(header.enumerated()), id: \.offset) { _, h in cell(h, bold: true).background(GB.sunken) } }
                    ForEach(Array(rows.enumerated()), id: \.offset) { _, r in
                        Divider().gridCellUnsizedAxes(.horizontal)
                        GridRow { ForEach(Array(r.enumerated()), id: \.offset) { _, c in cell(c, bold: false) } }
                    }
                }
                .overlay(RoundedRectangle(cornerRadius: 8).strokeBorder(GB.line))
            }
        case .item:
            item(b)
        }
    }

    private func cell(_ t: [MdInline], bold: Bool) -> some View {
        Text(Self.attributed(t, size: 15)).font(.barlow(15, bold ? .semibold : .regular)).foregroundStyle(color)
            .frame(minWidth: 110, alignment: .leading).padding(.horizontal, 10).padding(.vertical, 7)
    }

    @ViewBuilder private func item(_ b: MdBlock) -> some View {
        if case .item(let indent, let ordered, let number, let checked, let t) = b {
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                if let checked {
                    Image(systemName: checked ? "checkmark.square.fill" : "square").foregroundStyle(checked ? GB.text : GB.text3)
                        .accessibilityLabel(checked ? "Done" : "Not done")
                } else if ordered {
                    Text("\(number).").font(.barlow(size)).monospacedDigit().foregroundStyle(GB.text2).frame(minWidth: 18, alignment: .trailing)
                } else {
                    Text("•").font(.barlow(size)).foregroundStyle(GB.text2)
                }
                Text(Self.attributed(t, size: size)).font(.barlow(size)).foregroundStyle(checked == true ? GB.text2 : color).fixedSize(horizontal: false, vertical: true)
            }
            .padding(.leading, CGFloat(indent) * 18)
        }
    }

    /// The inline text as one styled string: bold, italic, struck, code and links.
    static func attributed(_ nodes: [MdInline], size: CGFloat) -> AttributedString {
        var out = AttributedString()
        func walk(_ list: [MdInline], bold: Bool, italic: Bool, strike: Bool, link: URL?) {
            for n in list {
                switch n {
                case .text(let t): out += piece(t, bold, italic, strike, link)
                case .bold(let c): walk(c, bold: true, italic: italic, strike: strike, link: link)
                case .italic(let c): walk(c, bold: bold, italic: true, strike: strike, link: link)
                case .strike(let c): walk(c, bold: bold, italic: italic, strike: true, link: link)
                case .code(let t):
                    var a = AttributedString("\u{00A0}" + t + "\u{00A0}")
                    a.font = .system(size: size * 0.88, design: .monospaced)
                    a.backgroundColor = GB.sunken
                    if let link { a.link = link }
                    out += a
                case .link(let c, let u): walk(c, bold: bold, italic: italic, strike: strike, link: URL(string: u))
                case .image(let alt, let u): out += piece(alt.isEmpty ? "Picture" : alt, bold, italic, strike, URL(string: u))
                case .lineBreak: out += AttributedString("\n")
                }
            }
        }
        func piece(_ t: String, _ bold: Bool, _ italic: Bool, _ strike: Bool, _ link: URL?) -> AttributedString {
            var a = AttributedString(t)
            if bold || italic {
                var f = Font.barlow(size, bold ? .semibold : .regular)
                if italic { f = f.italic() }
                a.font = f
            }
            if strike { a.strikethroughStyle = Text.LineStyle(pattern: .solid) }
            if let link { a.link = link; a.underlineStyle = Text.LineStyle(pattern: .solid); a.foregroundColor = GB.text }
            return a
        }
        walk(nodes, bold: false, italic: false, strike: false, link: nil)
        return out
    }
}

/// A note's rich text, cut off softly after a few lines for lists and cards.
struct NotePreview: View {
    let text: String
    var maxHeight: CGFloat = 84
    var body: some View {
        if !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            MarkdownText(source: String(text.prefix(1500)), size: 15, color: GB.text2)
                .frame(maxHeight: maxHeight, alignment: .top).clipped()
                .mask(LinearGradient(stops: [.init(color: .black, location: 0.7), .init(color: .black.opacity(0), location: 1)], startPoint: .top, endPoint: .bottom))
                .allowsHitTesting(false)
        }
    }
}
