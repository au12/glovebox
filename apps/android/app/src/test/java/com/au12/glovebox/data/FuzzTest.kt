package com.au12.glovebox.data

import com.au12.glovebox.ui.Screen
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.LocalDate
import kotlin.random.Random

/**
 * Throws random and half-broken input at everything the app reads from outside: the server's replies, notes
 * people wrote, file names and addresses, numbers typed into forms, the outbox left on the phone by an older
 * version, the server's description of its records, and the saved navigation stack.
 *
 * Each target gets [seconds] split between them (8 s in CI; `-PfuzzSeconds=600` for a long run). A failure
 * prints the seed and the input, and `-PfuzzSeed=<seed>` replays it.
 */
class FuzzTest {
    private val seconds = System.getProperty("fuzz.seconds")?.toLongOrNull()?.coerceIn(1, 86_400) ?: 8
    private val fixedSeed = System.getProperty("fuzz.seed")?.toLongOrNull()

    private fun fuzz(name: String, share: Double, body: (Random) -> String) {
        val until = System.nanoTime() + (seconds * share * 1e9).toLong()
        var runs = 0
        var seed = fixedSeed ?: System.nanoTime()
        do {
            val rnd = Random(seed)
            var input = ""
            try {
                input = body(rnd)
            } catch (e: Throwable) {
                fail("$name failed with seed $seed (replay with -PfuzzSeed=$seed): ${e.toString().take(600)}\ninput: ${input.take(600)}")
            }
            runs++
            seed++
        } while (fixedSeed == null && System.nanoTime() < until)
        println("fuzz $name: $runs runs")
    }

    // ------------------------------------------------------------------ generators

    private val pieces = listOf("*", "**", "***", "_", "__", "~~", "`", "```", "[", "]", "(", ")", "![", "<", ">", "&", "&amp;", "&#x1F697;", "&#99999999;",
        "#", "## ", "- ", "- [ ] ", "- [x] ", "1. ", "> ", "|", "|---|", "\n", "\n\n", "    ", "\t", "\\", "https://example.com/a", "javascript:x", "<br>",
        "<https://x.y>", "word", " ", "é", "🚗", "\u0000", "\r", "\u202E", "---", "===", "x", "a_b", "*a*", "**b**", "[t](https://e.com)", "](", "](/documents/a.pdf)")

    private fun soup(rnd: Random, max: Int): String {
        val sb = StringBuilder()
        repeat(rnd.nextInt(max)) {
            when (rnd.nextInt(10)) {
                0 -> sb.append(rnd.nextInt(0, 0x2FFFF).let { if (it in 0xD800..0xDFFF) 'x'.code else it }.let { String(Character.toChars(it)) })
                1 -> sb.append(pieces[rnd.nextInt(pieces.size)].repeat(rnd.nextInt(1, 40)))
                else -> sb.append(pieces[rnd.nextInt(pieces.size)])
            }
        }
        return sb.toString()
    }

    private fun jsonValue(rnd: Random, depth: Int): Any? = when (if (depth > 3) rnd.nextInt(6) else rnd.nextInt(9)) {
        0 -> JSONObject.NULL
        1 -> rnd.nextBoolean()
        2 -> listOf(0, -1, 1, Int.MAX_VALUE, Int.MIN_VALUE, rnd.nextInt()).random(rnd)
        3 -> listOf(0.5, -1e308, 1e308, 3.14159, -0.0, rnd.nextDouble() * 1e6).random(rnd)
        4 -> listOf("", "2026-12-01", "9999-99-99", "/documents/a.pdf", "https://x.y/z", "//evil", "NaN", "Infinity", "1e999", "-5", "PastDue", "overdue", "Both", soup(rnd, 6)).random(rnd)
        5 -> soup(rnd, 4)
        6 -> JSONArray().also { a -> repeat(rnd.nextInt(4)) { a.put(jsonValue(rnd, depth + 1)) } }
        else -> JSONObject().also { o -> repeat(rnd.nextInt(5)) { o.put(listOf("id", "url", "name", "files", "due", "text", "x", soup(rnd, 2)).random(rnd), jsonValue(rnd, depth + 1)) } }
    }

    private val realSync = """{"version":"3f2a","server":{"glovebox":"0.7.0","canary":true,"locale":"en-US","currency":"$"},
      "account":{"name":"adam","permissions":["View","Edit"],"sections":["service","fuel"],"hideCosts":false},
      "vehicles":[{"id":1,"year":2016,"make":"BMW","model":"435i","plate":"ABC","identifier":"ABC","image":"/images/a.jpg","odometer":103017,"odometerDate":"2026-12-10",
        "odometerUnit":"mi","dailyDistance":31.5,"usesHours":false,"electric":false,"canEdit":true,"canDelete":false,"canary":true,
        "canaryDevice":{"id":"w","name":"n","linkCode":"482913","firmware":"0.3.0"},
        "due":[{"id":4,"description":"Oil","urgency":"Urgent","status":"soon","metric":"Odometer","dueDate":null,"dueOdometer":105005,"dueDays":0,"dueDistance":1988,
                "estimatedDays":63,"progress":0.8,"headsUpMark":0.9,"headsUpDistance":1000,"headsUpDays":30,"recurring":true,"muted":false,"notes":"","tags":["a"]}],
        "notes":[{"id":7,"title":"T","text":"# x","pinned":true,"tags":[],"files":[{"name":"t.jpg","url":"/documents/t.jpg","kind":"image"}]}],
        "documents":[{"kind":"service","recordId":12,"date":"2026-11-03","odometer":102400,"description":"B","files":[{"name":"i.pdf","url":"/documents/i.pdf","kind":"pdf"}]}],
        "history":[{"kind":"service","id":12,"date":"2026-11-03","odometer":102400,"description":"B","cost":412.5,"files":1}],
        "counts":{"service":12},"stats":{"fuelEconomy":"24.6","fuelEconomyUnit":"mpg","costTotal":5123.4},
        "fillUps":[{"tripId":"t1","date":"2026-12-01","odometer":61000,"from":12,"to":96}],
        "recalls":[{"campaign":"26V1","component":"Brakes","summary":"s","remedy":"r","date":"2026-01-01","parkIt":false}]}]}"""

    /** A real reply with one value somewhere swapped for something else. */
    private fun mutate(rnd: Random, node: Any?, depth: Int = 0): Any? = when {
        rnd.nextInt(14) == 0 -> jsonValue(rnd, depth)
        node is JSONObject -> JSONObject().also { o -> node.keys().forEach { k -> if (rnd.nextInt(25) != 0) o.put(k, mutate(rnd, node.opt(k), depth + 1)) } }
        node is JSONArray -> JSONArray().also { a -> for (i in 0 until node.length()) { a.put(mutate(rnd, node.opt(i), depth + 1)); if (rnd.nextInt(30) == 0) a.put(mutate(rnd, node.opt(i), depth + 1)) } }
        else -> node
    }

    // ------------------------------------------------------------------ targets

    @Test fun everything() {
        fuzz("sync", 0.25) { rnd ->
            val text = when (rnd.nextInt(5)) {
                0 -> soup(rnd, 30)
                1 -> realSync.let { s -> val cut = rnd.nextInt(s.length); s.substring(0, cut) + soup(rnd, 3) + s.substring(cut) }
                else -> mutate(rnd, JSONObject(realSync)).toString()
            }
            val g = try { GarageParser.parse(text) } catch (e: JSONException) { return@fuzz text }
            // what the app does with a garage must never throw either
            val day = LocalDate.of(2026, 12, 18)
            val t = g.today(day)
            t.attention()
            for (v in t.vehicles) {
                v.name; v.unit; v.plateText; v.pressing; v.documentCount
                assertTrue("due must be soonest first", v.due.zipWithNext().all { (a, b) -> a.sortKey <= b.sortKey })
                for (d in v.due) { Due.headline(d, v.unit); Due.short(d, v.unit); Due.target(d, v.unit); Due.pace(d); Due.headsUp(d, v.unit); d.progress?.let { assertTrue(it in 0.0..1.0) } }
                for (f in v.documents.flatMap { it.files } + v.notes.flatMap { it.files }) {
                    assertTrue("only server paths and web links: ${f.url}", (f.url.startsWith("/") && !f.url.startsWith("//")) || f.isLink)
                    f.title; f.type; f.cacheName()
                }
                v.image?.let { assertTrue(it.startsWith("/") && !it.startsWith("//")) }
                Due.monthDay(v.odometerDate)
                g.money(v.stats.costTotal)
                listOf("service", "fuel", "note", "x").forEach { v.count(it) }
            }
            text
        }
        fuzz("markdown", 0.25) { rnd ->
            val text = if (rnd.nextInt(20) == 0) soup(rnd, 4).repeat(rnd.nextInt(1, 3000)) else soup(rnd, 120)
            var blocks: List<MdBlock> = emptyList()
            fun timed(): Long { val start = System.nanoTime(); blocks = Markdown.parse(text); Markdown.plain(text); return (System.nanoTime() - start) / 1_000_000 }
            // slow once can be the machine (lint runs beside it, a garbage collection); slow three times is the reader
            val ms = generateSequence { timed() }.take(3).firstOrNull { it < 1500 } ?: 1500
            assertTrue("markdown took over $ms ms for ${text.length} characters, three times", ms < 1500)
            fun check(nodes: List<MdInline>) {
                for (n in nodes) when (n) {
                    is MdInline.Link -> { assertTrue("unsafe link ${n.url}", Markdown.safeUrl(n.url) == n.url); check(n.children) }
                    is MdInline.Image -> assertTrue(Markdown.safeUrl(n.url) == n.url)
                    is MdInline.Bold -> check(n.children)
                    is MdInline.Italic -> check(n.children)
                    is MdInline.Strike -> check(n.children)
                    else -> {}
                }
            }
            fun walk(bs: List<MdBlock>) {
                for (b in bs) when (b) {
                    is MdBlock.Heading -> { assertTrue(b.level in 1..6); check(b.text) }
                    is MdBlock.Paragraph -> check(b.text)
                    is MdBlock.Item -> { assertTrue(b.indent in 0..6); check(b.text) }
                    is MdBlock.Quote -> walk(b.blocks)
                    is MdBlock.Table -> { b.rows.forEach { r -> assertEquals(b.header.size, r.size) } }
                    else -> {}
                }
            }
            walk(blocks)
            // text with nothing special in it comes back exactly as written
            val plain = text.filter { it.isLetterOrDigit() && it.code < 128 }
            if (plain.isNotEmpty() && plain.length <= Markdown.MAX_INPUT && !plain.startsWith("http", ignoreCase = true)) assertEquals(listOf(MdBlock.Paragraph(listOf(MdInline.Text(plain)))), Markdown.parse(plain))
            text
        }
        fuzz("files", 0.1) { rnd ->
            val url = listOf("/documents/", "/images/", "https://e.com/", "", "//", "/").random(rnd) + soup(rnd, 6) + listOf("", ".pdf", ".JPG", ".", "..", "?a=.pdf", "#x").random(rnd)
            val name = soup(rnd, 5)
            val cache = DocumentNames.cacheName(url)
            assertTrue("cache name '$cache'", cache.isNotEmpty() && cache.length <= 130 && cache.all { (it.isLetterOrDigit() && it.code < 128) || it in "._-" } && cache != "." && cache != "..")
            val shown = DocumentNames.displayName(name, url)
            assertTrue("display name '$shown'", shown.isNotBlank() && shown.none { it in "/\\:*?\"<>|" || it.isISOControl() } && shown.length <= 110)
            val ext = DocumentNames.extension(url)
            if (ext.isNotEmpty()) assertTrue(shown.endsWith(".$ext"))
            DocumentNames.kindOf(url); DocumentNames.mime(url)
            val bytes = rnd.nextBytes(rnd.nextInt(0, 1500))
            DocumentNames.sniff(bytes); DocumentNames.plausible(bytes, bytes.size.toLong(), url)
            "$name | $url"
        }
        fuzz("numbers", 0.1) { rnd ->
            val text = buildString { repeat(rnd.nextInt(14)) { append("0123456789,.-' \u00A0e+x".random(rnd)) } }
            Numbers.parse(text, true)?.let { assertTrue(it.isFinite()) }
            Numbers.parse(text, false)?.let { assertTrue(it.isFinite()) }
            Numbers.whole(text)?.let { assertTrue(it >= 0) }
            val n = rnd.nextDouble(-1e9, 1e9)
            // a number written plainly reads back as itself
            assertEquals(n, Numbers.parse(Numbers.plain(n), rnd.nextBoolean())!!, 1e-6)
            Money.format(n, listOf("en-US", "de-DE", "fr-FR", "", "xx", "!!").random(rnd), listOf("$", "€", "", "¤").random(rnd))
            text
        }
        fuzz("outbox", 0.1) { rnd ->
            val sample = JSONArray(Outbox.write(listOf(Outbox.Item(1, "fuel", 2, JSONObject().put("date", "2026-12-01").put("odometer", 5), null,
                listOf(Outbox.Attachment("a", "/x")), 3)))).getJSONObject(0)
            val text = if (rnd.nextBoolean()) soup(rnd, 20) else JSONArray().also { a -> repeat(rnd.nextInt(4)) { a.put(mutate(rnd, sample)) } }.toString()
            val items = try { Outbox.parse(text) } catch (e: JSONException) { return@fuzz text }
            items.forEach { it.summary; assertTrue(it.vehicleId > 0 && it.kind.isNotBlank()) }
            assertEquals(items.map { it.id }, Outbox.parse(Outbox.write(items)).map { it.id })
            Outbox.upgrade(listOf("fuel", "service", "note", "odometer", "x").random(rnd), (jsonValue(rnd, 0) as? JSONObject) ?: JSONObject())
            text
        }
        fuzz("meta and records", 0.1) { rnd ->
            val text = JSONObject().put("kinds", JSONArray().also { a -> repeat(rnd.nextInt(4)) { a.put(mutate(rnd, JSONObject("""{"name":"fuel","visible":true,"writable":true,
                "fields":[{"name":"date","type":"date","required":true},{"name":"metric","type":"Date|Odometer|Both"}],"customFields":[{"name":"Shop","required":false,"type":"Text"}]}"""))) } })
                .put("units", jsonValue(rnd, 1)).toString()
            try { Meta.parse(text).kinds.forEach { k -> k.editable; k.fields.forEach { it.options } } } catch (e: IllegalArgumentException) { } catch (e: JSONException) { }
            val records = JSONObject().put("records", JSONArray().also { a -> repeat(rnd.nextInt(5)) { a.put(jsonValue(rnd, 1)) } }).toString()
            Rec.list("service", records).forEach { r -> r.id; r.date; r.title; r.tags; r.files; r.extras; r.num("cost"); r.int("odometer"); r.bool("x") }
            text
        }
        fuzz("navigation", 0.1) { rnd ->
            val o = (mutate(rnd, Screen.Edit(1, "fuel", 2, "{}", 3).encode()) as? JSONObject) ?: JSONObject()
            Screen.decode(o)?.let { s -> assertEquals(s, Screen.decode(s.encode())) }
            o.toString()
        }
    }
}
