package com.au12.glovebox.debug

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Debug mode's record on the phone: one line per event, with the time in UTC to the millisecond, a category
 * and what happened. Off (the normal state) it costs one check of [on] and writes nothing. Glovebox's server
 * and CANary write their records with the same kind of line, so the three can be put in one order by time.
 *
 * CANary's own record is kept beside the phone's while the two are connected, so what led up to a lost
 * connection is on the phone even when CANary can't be reached afterwards.
 *
 * Plain Kotlin, no Android; the same in the iPhone app (`Trace.swift`).
 */
object Trace {
    private const val MAX_FILE = 8L * 1024 * 1024
    private const val MAX_TOTAL = 48L * 1024 * 1024
    private const val KEEP_DAYS = 14

    @Volatile var on = false
        private set

    /** Words that must never reach a file: the server's address, tokens, Wi-Fi names. Set by whoever knows them. */
    @Volatile var secrets: List<String> = emptyList()
        set(value) { field = value.filter { it.length >= 4 }.sortedByDescending { it.length } }

    /** The account's name: left out where it stands as a word of its own, unless it is one that says nothing about anyone. */
    @Volatile var names: List<String> = emptyList()
        set(value) {
            field = value.filter { it.length >= 3 && it.lowercase() !in NOT_A_NAME }.sortedByDescending { it.length }
            nameWords = if (field.isEmpty()) null else Regex("(?<![\\p{L}\\p{N}])(" + field.joinToString("|") { Regex.escape(it) } + ")(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
        }
    @Volatile private var nameWords: Regex? = null
    private val NOT_A_NAME = setOf("admin", "administrator", "root", "user", "owner", "api", "app", "canary", "glovebox", "phone", "server", "http", "https", "web", "test", "home", "debug",
        "car", "vehicle", "guest", "demo", "log", "error", "warn", "get", "post", "put", "json", "true", "false", "null", "ble", "link", "courier", "deliver", "outbox")

    private var dir: File? = null
    private val lock = Any()
    private val waiting = ArrayList<Pair<String, String>>() // which file, the line
    private val newest = ArrayDeque<String>()
    private val writer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "trace").apply { isDaemon = true } }
    private var scheduled = false
    private val stamp = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    }

    fun open(folder: File, enabled: Boolean) {
        dir = folder
        on = enabled
    }

    fun set(enabled: Boolean) {
        if (enabled) { on = true; write("debug", "switched on") }
        else { write("debug", "switched off"); on = false; flush() }
    }

    /** Notes an event. The text is only put together while debug mode is on. */
    inline fun log(category: String, text: () -> String) {
        if (on) write(category, text())
    }

    fun time(ms: Long): String = stamp.get()!!.format(Date(ms))

    fun write(category: String, text: String, at: Long = System.currentTimeMillis()) {
        if (!on) return
        put("phone", "${time(at)} $category ${clean(text)}")
    }

    /** Lines of CANary's own record, already given the phone's time. */
    fun device(lines: List<String>) {
        if (lines.isEmpty()) return
        synchronized(lock) { lines.forEach { waiting += "canary" to clean(it) } }
        schedule()
    }

    private fun put(file: String, line: String) {
        synchronized(lock) {
            waiting += file to line
            newest.addLast(line)
            while (newest.size > 300) newest.removeFirst()
        }
        schedule()
    }

    private fun schedule() {
        synchronized(lock) {
            if (scheduled) return
            scheduled = true
        }
        writer.schedule({ flush() }, 400, TimeUnit.MILLISECONDS)
    }

    /** Writes what is waiting. Called by itself every moment, and before a report or a crash. */
    fun flush() {
        val batch: List<Pair<String, String>>
        synchronized(lock) {
            scheduled = false
            if (waiting.isEmpty()) return
            batch = waiting.toList()
            waiting.clear()
        }
        val folder = dir ?: return
        runCatching {
            synchronized(writer) {
                folder.mkdirs()
                val day = time(System.currentTimeMillis()).substring(0, 10).replace("-", "")
                for ((name, lines) in batch.groupBy({ it.first }, { it.second })) {
                    val f = File(folder, "$name-$day.log")
                    if (f.length() > MAX_FILE) {
                        File(folder, "$name-$day.log.1").delete()
                        f.renameTo(File(folder, "$name-$day.log.1"))
                    }
                    File(folder, "$name-$day.log").appendText(lines.joinToString("\n", postfix = "\n"))
                }
                prune(folder)
            }
        }
    }

    private var pruned = 0L

    private fun prune(folder: File) {
        val now = System.currentTimeMillis()
        if (now - pruned < 600_000) return
        pruned = now
        var total = 0L
        files(folder).sortedByDescending { it.lastModified() }.forEach { f ->
            total += f.length()
            if (total > MAX_TOTAL || now - f.lastModified() > KEEP_DAYS * 86_400_000L) f.delete()
        }
    }

    private fun files(folder: File): List<File> = folder.listFiles { f -> f.name.endsWith(".log") || f.name.endsWith(".log.1") }?.toList().orEmpty()

    /** The record's files of one kind ("phone", "canary"), oldest first. */
    fun files(kind: String): List<File> = dir?.let(::files).orEmpty().filter { it.name.startsWith("$kind-") }
        .sortedWith(compareBy({ it.name.substringBefore(".log") }, { !it.name.endsWith(".1") }))

    fun bytes(): Long = dir?.let(::files).orEmpty().sumOf { it.length() }

    fun recent(): List<String> = synchronized(lock) { newest.toList() }

    fun clear() {
        synchronized(lock) { waiting.clear(); newest.clear() }
        dir?.let(::files).orEmpty().forEach { it.delete() }
    }

    // ───────── what never goes into a file ─────────

    private val secretQuery = Regex("(?i)\\b(api_?key|x-api-key|token|password|pass|secret|link_?code|email)([\"']?\\s*[=:]\\s*[\"']?)([^\\s&\"',}]+)")
    private val vin = Regex("\\b([A-HJ-NPR-Z0-9]{11})[A-HJ-NPR-Z0-9]{6}\\b")
    private val email = Regex("[\\w.+-]{1,64}@[\\w-]{1,63}(\\.[\\w-]{1,63})+")
    private val mac = Regex("\\b(?:[0-9A-Fa-f]{2}:){4}([0-9A-Fa-f]{2}:[0-9A-Fa-f]{2})\\b")

    /** One line, without keys, passwords, codes, addresses or a VIN's serial part. */
    fun clean(text: String): String {
        var s = if (text.length > 4000) text.take(4000) + "…" else text
        s = buildString(s.length) { s.forEach { append(if (it == '\n') '⏎' else if (it.isISOControl()) ' ' else it) } }
        secrets.forEach { s = s.replace(it, "<hidden>", ignoreCase = true) }
        nameWords?.let { s = it.replace(s, "<account>") }
        s = secretQuery.replace(s) { "${it.groupValues[1]}${it.groupValues[2]}***" }
        s = vin.replace(s) { m -> if (m.value.any(Char::isDigit) && m.value.any(Char::isUpperCase)) m.groupValues[1] + "……" else m.value }
        s = email.replace(s, "***@***")
        return mac.replace(s) { "…:${it.groupValues[1]}" }
    }
}
