package com.au12.glovebox.data

/**
 * Markdown as Glovebox's notes use it, read into blocks the screens draw as rich text. The web page renders
 * notes with marked (GitHub-flavoured, a line break is a line break); this reads the same things: headings,
 * bold, italic, strikethrough, code, links, lists with checkboxes, quotes, tables and rules.
 *
 * It never throws and its work is bounded, whatever the text: a note is something a person typed, pasted or
 * synced from anywhere. `apps/ios/Glovebox/Sources/Markdown.swift` is the same parser; change both together.
 */
sealed interface MdInline {
    data class Text(val text: String) : MdInline
    data class Bold(val children: List<MdInline>) : MdInline
    data class Italic(val children: List<MdInline>) : MdInline
    data class Strike(val children: List<MdInline>) : MdInline
    data class Code(val text: String) : MdInline
    data class Link(val children: List<MdInline>, val url: String) : MdInline
    data class Image(val alt: String, val url: String) : MdInline
    data object Break : MdInline
}

sealed interface MdBlock {
    data class Heading(val level: Int, val text: List<MdInline>) : MdBlock
    data class Paragraph(val text: List<MdInline>) : MdBlock
    /** One list line. `checked` is null for an ordinary item, true or false for a checkbox. */
    data class Item(val indent: Int, val ordered: Boolean, val number: Int, val checked: Boolean?, val text: List<MdInline>) : MdBlock
    data class Quote(val blocks: List<MdBlock>) : MdBlock
    data class Code(val text: String, val lang: String) : MdBlock
    data object Rule : MdBlock
    data class Table(val header: List<List<MdInline>>, val rows: List<List<List<MdInline>>>) : MdBlock
}

object Markdown {
    const val MAX_INPUT = 200_000
    private const val MAX_DEPTH = 6
    private const val MAX_INDENT = 6
    private const val MAX_COLS = 12
    private const val MAX_ROWS = 400
    /** How many characters the inline scanner may look ahead in total before it stops looking for pairs. */
    private const val MAX_WORK = 400_000

    fun parse(source: String): List<MdBlock> = try {
        val blocks = blocks(lines(source), 0, Budget())
        // A note longer than anything a person writes: say that it goes on, rather than end as if it were whole.
        if (source.length > MAX_INPUT) blocks + MdBlock.Paragraph(listOf(MdInline.Text("…"))) else blocks
    } catch (e: StackOverflowError) {
        listOf(MdBlock.Paragraph(listOf(MdInline.Text(source.take(MAX_INPUT)))))
    }

    /** The text without its markup, on one line, for previews and for reading aloud. */
    fun plain(source: String, max: Int = 240): String {
        val sb = StringBuilder()
        fun walk(nodes: List<MdInline>) {
            for (n in nodes) {
                if (sb.length > max * 2) return
                when (n) {
                    is MdInline.Text -> sb.append(n.text)
                    is MdInline.Bold -> walk(n.children)
                    is MdInline.Italic -> walk(n.children)
                    is MdInline.Strike -> walk(n.children)
                    is MdInline.Code -> sb.append(n.text)
                    is MdInline.Link -> walk(n.children)
                    is MdInline.Image -> sb.append(n.alt)
                    MdInline.Break -> sb.append(' ')
                }
            }
        }
        fun walkBlocks(blocks: List<MdBlock>) {
            for (b in blocks) {
                if (sb.length > max * 2) return
                when (b) {
                    is MdBlock.Heading -> walk(b.text)
                    is MdBlock.Paragraph -> walk(b.text)
                    is MdBlock.Item -> walk(b.text)
                    is MdBlock.Quote -> walkBlocks(b.blocks)
                    is MdBlock.Code -> sb.append(b.text)
                    MdBlock.Rule -> {}
                    is MdBlock.Table -> { b.header.forEach { walk(it); sb.append(' ') }; b.rows.forEach { r -> r.forEach { walk(it); sb.append(' ') } } }
                }
                sb.append(' ')
            }
        }
        walkBlocks(parse(source))
        val text = sb.toString().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        return if (text.length > max) text.substring(0, max).trimEnd() + "…" else text
    }

    /** Only addresses that are safe to open: web, mail and phone links, and paths on the Glovebox server. */
    fun safeUrl(raw: String): String? {
        val url = raw.trim().removeSurrounding("<", ">").trim()
        if (url.isEmpty() || url.length > 2000 || url.any { it.isISOControl() || it == ' ' }) return null
        val lower = url.lowercase()
        return when {
            lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("mailto:") || lower.startsWith("tel:") -> url
            url.startsWith("/") && !url.startsWith("//") -> url
            else -> null
        }
    }

    // ------------------------------------------------------------------------------------- blocks

    private class Budget { var work = 0 }

    private fun lines(source: String): List<String> {
        val cut = if (source.length > MAX_INPUT) source.substring(0, MAX_INPUT) else source
        return cut.replace("\r\n", "\n").replace('\r', '\n').replace("\t", "    ").replace("\u0000", "").split('\n')
    }

    private fun blocks(lines: List<String>, depth: Int, budget: Budget): List<MdBlock> {
        val out = ArrayList<MdBlock>()
        val para = ArrayList<String>()
        fun flush() {
            if (para.isNotEmpty()) {
                out += MdBlock.Paragraph(inline(para.joinToString("\n"), budget))
                para.clear()
            }
        }
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            val fence = fenceOf(line)
            if (fence != null) {
                flush()
                val lang = trimmed.drop(fence.length).trim().takeWhile { !it.isWhitespace() }.take(40)
                val body = StringBuilder()
                i++
                while (i < lines.size && !closesFence(lines[i], fence)) {
                    if (body.isNotEmpty()) body.append('\n')
                    body.append(lines[i])
                    i++
                }
                i++
                out += MdBlock.Code(body.toString(), lang)
                continue
            }
            if (trimmed.isEmpty()) { flush(); i++; continue }
            if (para.isNotEmpty() && (trimmed.all { it == '=' } || (trimmed.length >= 2 && trimmed.all { it == '-' }))) {
                out += MdBlock.Heading(if (trimmed[0] == '=') 1 else 2, inline(para.joinToString("\n"), budget))
                para.clear()
                i++
                continue
            }
            if (isRule(trimmed)) { flush(); out += MdBlock.Rule; i++; continue }
            val heading = headingOf(line)
            if (heading != null) {
                flush()
                out += MdBlock.Heading(heading.first, inline(heading.second, budget))
                i++
                continue
            }
            if (trimmed.startsWith(">")) {
                flush()
                val inner = ArrayList<String>()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    inner += lines[i].trim().substring(1).removePrefix(" ")
                    i++
                }
                out += if (depth < MAX_DEPTH) MdBlock.Quote(blocks(inner, depth + 1, budget)) else MdBlock.Paragraph(listOf(MdInline.Text(inner.joinToString(" "))))
                continue
            }
            val item = itemOf(line)
            if (item != null) {
                flush()
                val text = StringBuilder(item.text)
                i++
                while (i < lines.size) {
                    val next = lines[i]
                    if (next.isBlank() || !next.startsWith("  ") || itemOf(next) != null || fenceOf(next) != null) break
                    text.append('\n').append(next.trim())
                    i++
                }
                out += MdBlock.Item(item.indent, item.ordered, item.number, item.checked, inline(text.toString(), budget))
                continue
            }
            if (line.contains('|') && i + 1 < lines.size && isDivider(lines[i + 1])) {
                val header = cells(line)
                if (header.size in 1..MAX_COLS && cells(lines[i + 1]).size == header.size) {
                    flush()
                    i += 2
                    val rows = ArrayList<List<List<MdInline>>>()
                    while (i < lines.size && lines[i].isNotBlank() && lines[i].contains('|')) {
                        if (rows.size < MAX_ROWS) {
                            val c = cells(lines[i])
                            rows += (0 until header.size).map { inline(c.getOrElse(it) { "" }, budget) }
                        }
                        i++
                    }
                    out += MdBlock.Table(header.map { inline(it, budget) }, rows)
                    continue
                }
            }
            para += trimmed
            i++
        }
        flush()
        return out
    }

    private fun fenceOf(line: String): String? {
        var p = 0
        while (p < line.length && p < 3 && line[p] == ' ') p++
        if (p >= line.length) return null
        val c = line[p]
        if (c != '`' && c != '~') return null
        var q = p
        while (q < line.length && line[q] == c) q++
        return if (q - p >= 3) line.substring(p, q) else null
    }

    private fun closesFence(line: String, fence: String): Boolean {
        val t = line.trim()
        return t.length >= fence.length && t.all { it == fence[0] }
    }

    private fun isRule(trimmed: String): Boolean {
        val c = trimmed.firstOrNull() ?: return false
        if (c != '-' && c != '*' && c != '_') return false
        var n = 0
        for (ch in trimmed) {
            if (ch == c) n++ else if (ch != ' ') return false
        }
        return n >= 3
    }

    private fun headingOf(line: String): Pair<Int, String>? {
        var p = 0
        while (p < line.length && p < 3 && line[p] == ' ') p++
        var level = 0
        while (p < line.length && line[p] == '#' && level < 7) { level++; p++ }
        if (level !in 1..6) return null
        if (p < line.length && line[p] != ' ') return null
        var text = line.substring(p).trim()
        // closing hashes: "## Title ##"
        val stripped = text.trimEnd('#')
        if (stripped.length < text.length && (stripped.isEmpty() || stripped.last() == ' ')) text = stripped.trim()
        return level to text
    }

    private class ItemStart(val indent: Int, val ordered: Boolean, val number: Int, val checked: Boolean?, val text: String)

    private fun itemOf(line: String): ItemStart? {
        var p = 0
        while (p < line.length && line[p] == ' ') p++
        if (p >= line.length) return null
        val indent = (p / 2).coerceAtMost(MAX_INDENT)
        var ordered = false
        var number = 0
        val c = line[p]
        if (c == '-' || c == '*' || c == '+') {
            p++
        } else if (c in '0'..'9') {
            var q = p
            var n = 0L
            while (q < line.length && line[q] in '0'..'9' && q - p < 9) { n = n * 10 + (line[q] - '0'); q++ }
            if (q >= line.length || (line[q] != '.' && line[q] != ')')) return null
            ordered = true
            number = n.toInt()
            p = q + 1
        } else {
            return null
        }
        if (p >= line.length || line[p] != ' ') return null
        var text = line.substring(p + 1).trim()
        var checked: Boolean? = null
        if (text.length >= 3 && text[0] == '[' && text[2] == ']' && (text.length == 3 || text[3] == ' ')) {
            checked = when (text[1]) { ' ' -> false; 'x', 'X' -> true; else -> null }
            if (checked != null) text = text.substring(3).trim()
        }
        return ItemStart(indent, ordered, number, checked, text)
    }

    private fun cells(line: String): List<String> {
        var t = line.trim()
        if (t.startsWith("|")) t = t.substring(1)
        if (t.endsWith("|") && !t.endsWith("\\|")) t = t.substring(0, t.length - 1)
        val out = ArrayList<String>()
        val cell = StringBuilder()
        var k = 0
        while (k < t.length) {
            val ch = t[k]
            if (ch == '\\' && k + 1 < t.length && t[k + 1] == '|') { cell.append('|'); k += 2; continue }
            if (ch == '|') { out += cell.toString().trim(); cell.setLength(0) } else cell.append(ch)
            k++
        }
        out += cell.toString().trim()
        return if (out.size > MAX_COLS + 1) out.subList(0, MAX_COLS + 1) else out
    }

    private fun isDivider(line: String): Boolean {
        if (!line.contains('-')) return false
        val c = cells(line)
        if (c.isEmpty()) return false
        for (cell in c) {
            val core = cell.removePrefix(":").removeSuffix(":")
            if (core.isEmpty() || !core.all { it == '-' }) return false
        }
        return true
    }

    // ------------------------------------------------------------------------------------- inline

    fun inline(text: String): List<MdInline> = inline(text, Budget())

    private fun inline(text: String, budget: Budget): List<MdInline> = Inline(text, 0, budget).parse()

    private class Inline(private val s: String, private val depth: Int, private val budget: Budget) {
        private val out = ArrayList<MdInline>()
        private val buf = StringBuilder()
        private var i = 0

        private fun flush() {
            if (buf.isNotEmpty()) {
                out += MdInline.Text(buf.toString())
                buf.setLength(0)
            }
        }

        private fun emit(node: MdInline) { flush(); out += node }

        private fun sub(text: String): List<MdInline> = Inline(text, depth + 1, budget).parse()

        /** True while pairs may still be looked for; once the budget is spent the rest reads as plain text. */
        private val searching: Boolean get() = depth <= MAX_DEPTH && budget.work < MAX_WORK

        fun parse(): List<MdInline> {
            while (i < s.length) {
                val c = s[i]
                if (c == '\n') { emit(MdInline.Break); i++; continue }
                if (!searching) { buf.append(c); i++; continue }
                when (c) {
                    '\\' -> escape()
                    '`' -> code()
                    '!' -> if (!(i + 1 < s.length && s[i + 1] == '[' && link(image = true))) { buf.append(c); i++ }
                    '[' -> if (!link(image = false)) { buf.append(c); i++ }
                    '<' -> if (!angle()) { buf.append(c); i++ }
                    '&' -> entity()
                    '*', '_' -> emphasis(c)
                    '~' -> strike()
                    'h', 'H' -> if (!bareUrl()) { buf.append(c); i++ }
                    else -> { buf.append(c); i++ }
                }
            }
            flush()
            return out
        }

        private fun escape() {
            if (i + 1 < s.length) {
                val n = s[i + 1]
                if (n == '\n') { emit(MdInline.Break); i += 2; return }
                if (n in "\\`*_{}[]()#+-.!~|<>&\"'") { buf.append(n); i += 2; return }
            }
            buf.append('\\')
            i++
        }

        private fun runLength(at: Int, c: Char): Int {
            var q = at
            while (q < s.length && s[q] == c) q++
            return q - at
        }

        private fun code() {
            val n = runLength(i, '`')
            var j = i + n
            while (j < s.length) {
                budget.work++
                if (s[j] == '`') {
                    val m = runLength(j, '`')
                    if (m == n) {
                        var body = s.substring(i + n, j).replace('\n', ' ')
                        if (body.length >= 2 && body.startsWith(" ") && body.endsWith(" ") && body.isNotBlank()) body = body.substring(1, body.length - 1)
                        emit(MdInline.Code(body))
                        i = j + m
                        return
                    }
                    j += m
                } else {
                    j++
                }
            }
            buf.append(s, i, i + n)
            i += n
        }

        /** [text](url) and ![alt](url). Leaves `i` alone and answers false when this isn't one. */
        private fun link(image: Boolean): Boolean {
            val open = if (image) i + 1 else i
            var j = open + 1
            var nest = 1
            while (j < s.length) {
                budget.work++
                val ch = s[j]
                if (ch == '\\') { j += 2; continue }
                if (ch == '[') nest++
                if (ch == ']') { nest--; if (nest == 0) break }
                j++
            }
            if (j >= s.length || nest != 0) return false
            if (j + 1 >= s.length || s[j + 1] != '(') return false
            var k = j + 2
            var parens = 1
            while (k < s.length) {
                budget.work++
                val ch = s[k]
                if (ch == '\\') { k += 2; continue }
                if (ch == '\n') return false
                if (ch == '(') parens++
                if (ch == ')') { parens--; if (parens == 0) break }
                k++
            }
            if (k >= s.length || parens != 0) return false
            val label = s.substring(open + 1, j)
            // the address, without an optional "title" after it
            var target = s.substring(j + 2, k).trim()
            val space = target.indexOf(' ')
            if (space > 0) target = target.substring(0, space)
            val url = safeUrl(target) ?: return false
            if (image) emit(MdInline.Image(label, url)) else {
                val children = sub(label)
                emit(MdInline.Link(children.ifEmpty { listOf(MdInline.Text(url)) }, url))
            }
            i = k + 1
            return true
        }

        /** <https://…>, <br> and nothing else: other tags show as they were typed. */
        private fun angle(): Boolean {
            var close = i + 1
            while (close < s.length && s[close] != '>' && s[close] != '\n' && close - i <= 2000) close++
            if (close >= s.length || s[close] != '>') return false
            val inside = s.substring(i + 1, close)
            val lower = inside.lowercase().trim()
            if (lower == "br" || lower == "br/" || lower == "br /") { emit(MdInline.Break); i = close + 1; return true }
            if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("mailto:")) {
                val url = safeUrl(inside) ?: return false
                emit(MdInline.Link(listOf(MdInline.Text(inside.removePrefix("mailto:"))), url))
                i = close + 1
                return true
            }
            return false
        }

        private fun entity() {
            var end = i + 1
            while (end < s.length && end <= i + 9 && s[end] != ';') end++
            if (end < s.length && s[end] == ';' && end >= i + 2) {
                val name = s.substring(i + 1, end)
                val ch: String? = when (name) {
                    "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "nbsp" -> "\u00A0"
                    else -> if (name.startsWith("#")) {
                        val code = if (name.length > 1 && (name[1] == 'x' || name[1] == 'X')) name.substring(2).toIntOrNull(16) else name.substring(1).toIntOrNull()
                        if (code != null && code in 0x20..0x10FFFF && code !in 0xD800..0xDFFF) String(Character.toChars(code)) else null
                    } else null
                }
                if (ch != null) { buf.append(ch); i = end + 1; return }
            }
            buf.append('&')
            i++
        }

        private fun wordChar(at: Int): Boolean = at in s.indices && s[at].isLetterOrDigit()

        private fun emphasis(c: Char) {
            val run = runLength(i, c)
            val after = i + run
            val canOpen = after < s.length && !s[after].isWhitespace() && !(c == '_' && wordChar(i - 1))
            if (canOpen) {
                for (k in minOf(run, 3) downTo 1) {
                    // a longer run opens with its last k characters; the ones before stay as typed
                    val start = i + run - k
                    val close = closer(c, k, start + k)
                    if (close < 0) continue
                    val inner = sub(s.substring(start + k, close))
                    if (inner.isEmpty()) continue
                    buf.append(s, i, start)
                    emit(when (k) {
                        3 -> MdInline.Bold(listOf(MdInline.Italic(inner)))
                        2 -> MdInline.Bold(inner)
                        else -> MdInline.Italic(inner)
                    })
                    i = close + k
                    return
                }
            }
            buf.append(s, i, i + run)
            i += run
        }

        /** Where a run of exactly-or-more `k` of `c` closes, from `from`; -1 when nothing does. */
        private fun closer(c: Char, k: Int, from: Int): Int {
            var j = from
            while (j < s.length) {
                budget.work++
                val ch = s[j]
                if (ch == '\\') { j += 2; continue }
                if (ch == '`') {
                    // code spans keep their stars
                    val n = runLength(j, '`')
                    var end = j + n
                    while (end < s.length && !(s[end] == '`' && runLength(end, '`') == n)) { end++; budget.work++ }
                    j = if (end < s.length) end + n else j + n
                    continue
                }
                if (ch == c) {
                    val m = runLength(j, c)
                    val fits = if (k == 1) m == 1 || m == 3 else m >= k
                    // a longer run closes with its last k characters ("**bold *both***")
                    if (fits && j + (m - k) > from && !s[j - 1].isWhitespace() && !(c == '_' && wordChar(j + m))) {
                        return j + (m - k)
                    }
                    j += m
                    continue
                }
                j++
            }
            return -1
        }

        private fun strike() {
            val run = runLength(i, '~')
            if (run == 2 && i + 2 < s.length && !s[i + 2].isWhitespace()) {
                var j = i + 2
                while (j < s.length) {
                    budget.work++
                    if (s[j] == '\\') { j += 2; continue }
                    if (s[j] == '~' && runLength(j, '~') == 2 && !s[j - 1].isWhitespace()) {
                        val inner = sub(s.substring(i + 2, j))
                        if (inner.isNotEmpty()) {
                            emit(MdInline.Strike(inner))
                            i = j + 2
                            return
                        }
                        break
                    }
                    j++
                }
            }
            buf.append(s, i, i + run)
            i += run
        }

        /** A bare https://… in running text. */
        private fun bareUrl(): Boolean {
            if (wordChar(i - 1)) return false
            val rest = s.regionMatches(i, "https://", 0, 8, ignoreCase = true) || s.regionMatches(i, "http://", 0, 7, ignoreCase = true)
            if (!rest) return false
            var j = i
            while (j < s.length && !s[j].isWhitespace() && s[j] != '<' && s[j] != '>' && j - i < 2000) j++
            while (j > i && s[j - 1] in ".,;:!?)]}'\"*_~") j--
            val text = s.substring(i, j)
            if (text.length < 10) return false
            val url = safeUrl(text) ?: return false
            emit(MdInline.Link(listOf(MdInline.Text(text)), url))
            i = j
            return true
        }
    }
}
