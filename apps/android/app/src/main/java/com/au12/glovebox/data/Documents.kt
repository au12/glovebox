package com.au12.glovebox.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.au12.glovebox.api.GloveboxClient
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.io.IOException
import java.util.Locale

/** Names, kinds and checks for attachments. No Android in here, so it is tested and fuzzed on its own. */
object DocumentNames {
    /** The last part of a /documents/… address as a file name that is safe on any phone, and always the same for the same address. */
    fun cacheName(url: String): String {
        val last = url.substringBefore('?').substringBefore('#').substringAfterLast('/')
        val clean = last.filter { (it.isLetterOrDigit() && it.code < 128) || it in "._-" }.trim('.')
        if (clean.isEmpty()) return "file-" + java.lang.Long.toHexString(hash(url))
        // an address with characters that had to go, or a very long one: keep it apart from its neighbours
        if (clean.length > 100 || clean != last) return clean.take(60).trim('.').ifEmpty { "file" } + "-" + java.lang.Long.toHexString(hash(url)) + extension(url).let { if (it.isEmpty()) "" else ".$it" }
        return clean
    }

    private fun hash(s: String): Long {
        var h = -0x340d631b7bdddcdbL
        for (c in s) { h = h xor c.code.toLong(); h *= 0x100000001b3L }
        return h and Long.MAX_VALUE
    }

    /** "pdf" for /documents/abc.PDF; empty when the address has no ending. */
    fun extension(url: String): String {
        val last = url.substringBefore('?').substringBefore('#').substringAfterLast('/')
        val ext = last.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return if (ext.length in 1..8 && ext.all { (it in 'a'..'z') || (it in '0'..'9') } && ext.length < last.length) ext else ""
    }

    /** What opens it: the same kinds as the web page's viewer (GloveboxFormat.FileKind). */
    fun kindOf(url: String): String = when (extension(url)) {
        "png", "jpg", "jpeg", "gif", "webp", "bmp", "avif", "svg", "heic", "heif" -> "image"
        "pdf" -> "pdf"
        "mp4", "webm", "mov", "m4v", "ogv" -> "video"
        "mp3", "m4a", "wav", "ogg", "oga", "aac", "flac" -> "audio"
        "md", "markdown" -> "markdown"
        "csv", "tsv" -> "csv"
        "txt", "log", "json", "xml", "yml", "yaml", "ini", "cfg", "conf", "gpx", "kml" -> "text"
        else -> "other"
    }

    /**
     * The name to show and to save under. People rename attachments ("Insurance card"), so the ending that
     * says what the file is comes from where the server keeps it, not from the name.
     */
    fun displayName(name: String, url: String): String {
        val ext = extension(url)
        var base = name.trim().ifEmpty { url.substringBefore('?').substringAfterLast('/') }
        base = base.map { if (it.isISOControl() || it in "\\/:*?\"<>|") '_' else it }.joinToString("").trim().trim('.')
        if (base.isEmpty()) base = "Document"
        val has = ext.isNotEmpty() && base.lowercase(Locale.ROOT).endsWith(".$ext")
        val stem = if (has) base.substring(0, base.length - ext.length - 1) else base
        val cut = if (stem.length > 96) stem.substring(0, 96).trim() else stem
        return if (ext.isEmpty()) cut else "${cut.ifEmpty { "Document" }}.$ext"
    }

    fun mime(url: String): String = when (extension(url)) {
        "pdf" -> "application/pdf"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "bmp" -> "image/bmp"
        "svg" -> "image/svg+xml"
        "heic" -> "image/heic"
        "heif" -> "image/heif"
        "avif" -> "image/avif"
        "txt", "log", "ini", "cfg", "conf", "yml", "yaml" -> "text/plain"
        "md", "markdown" -> "text/markdown"
        "csv" -> "text/csv"
        "tsv" -> "text/tab-separated-values"
        "json" -> "application/json"
        "xml", "gpx", "kml" -> "application/xml"
        "html", "htm" -> "text/html"
        "mp4", "m4v" -> "video/mp4"
        "mov" -> "video/quicktime"
        "webm" -> "video/webm"
        "mp3" -> "audio/mpeg"
        "m4a", "aac" -> "audio/mp4"
        "wav" -> "audio/wav"
        "ogg", "oga" -> "audio/ogg"
        "flac" -> "audio/flac"
        "doc" -> "application/msword"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xls" -> "application/vnd.ms-excel"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "ppt" -> "application/vnd.ms-powerpoint"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "zip" -> "application/zip"
        else -> "application/octet-stream"
    }

    /** What the first bytes say the file is, when they say anything: pdf or image. */
    fun sniff(head: ByteArray): String? {
        fun at(i: Int) = if (i < head.size) head[i].toInt() and 0xFF else -1
        if (at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47) return "image"
        if (at(0) == 0xFF && at(1) == 0xD8) return "image"
        if (at(0) == 0x47 && at(1) == 0x49 && at(2) == 0x46 && at(3) == 0x38) return "image"
        if (at(0) == 0x52 && at(1) == 0x49 && at(2) == 0x46 && at(3) == 0x46 && at(8) == 0x57 && at(9) == 0x45 && at(10) == 0x42 && at(11) == 0x50) return "image"
        // a PDF's header may sit anywhere in its first kilobyte
        val limit = minOf(head.size, 1024) - 4
        for (i in 0..limit) {
            if (head[i] == '%'.code.toByte() && head[i + 1] == 'P'.code.toByte() && head[i + 2] == 'D'.code.toByte() && head[i + 3] == 'F'.code.toByte()) return "pdf"
        }
        return null
    }

    /**
     * Whether what came down can be the document. A server that has signed the phone out, or a proxy in
     * front of it, answers with a web page instead; kept as "the document" that is a file nothing can open.
     */
    fun plausible(head: ByteArray, size: Long, url: String): Boolean {
        if (size <= 0) return false
        val ext = extension(url)
        if (ext == "html" || ext == "htm" || ext == "xml" || ext == "svg") return true
        val start = String(head, 0, minOf(head.size, 256), Charsets.ISO_8859_1).trimStart('\uFEFF', ' ', '\n', '\r', '\t').lowercase(Locale.ROOT)
        return !(start.startsWith("<!doctype html") || start.startsWith("<html"))
    }
}

/**
 * Documents and photos kept on the phone. A file is written under a temporary name, checked, and only then
 * given its real name, so a copy on the phone is always a whole, real one.
 */
object DocumentStore {
    /** Goes up whenever a file lands or goes, so lists can show "on phone" straight away. */
    val changes = MutableStateFlow(0)

    fun dir(context: Context) = File(context.filesDir, "documents")
    fun photoDir(context: Context) = File(context.filesDir, "photos")

    fun file(context: Context, f: GFile) = File(dir(context), f.cacheName())
    fun photo(context: Context, image: String) = File(photoDir(context), DocumentNames.cacheName(image))

    fun has(context: Context, f: GFile): Boolean = good(file(context, f), f.url)

    /** A copy on the phone counts only if it passes the same check as a fresh download. */
    fun good(file: File, url: String): Boolean {
        if (!file.isFile || file.length() <= 0) return false
        val head = runCatching { file.inputStream().use { s -> ByteArray(1024).let { b -> val n = s.read(b); if (n <= 0) ByteArray(0) else b.copyOf(n) } } }.getOrNull() ?: return false
        return DocumentNames.plausible(head, file.length(), url)
    }

    /** The document's copy on the phone, downloading it first when needed. Throws with a message a person can read. */
    @Throws(IOException::class)
    fun fetch(context: Context, client: GloveboxClient, f: GFile): File = fetch(client, f.url, file(context, f))

    @Throws(IOException::class)
    fun fetch(client: GloveboxClient, url: String, target: File): File {
        if (good(target, url)) return target
        if (target.exists()) target.delete()
        client.download(url, target)
        changes.value++
        return target
    }

    /** Deletes copies of documents and photos the garage no longer lists. */
    fun prune(context: Context, data: GarageData) {
        val docs = data.vehicles.flatMap { v -> v.documents.flatMap { it.files } + v.notes.flatMap { it.files } }.filter { !it.isLink }.map { it.cacheName() }.toSet()
        var removed = false
        dir(context).listFiles()?.forEach { if (it.name !in docs && (!it.name.endsWith(".part") || System.currentTimeMillis() - it.lastModified() > 3_600_000)) removed = it.delete() || removed }
        val photos = data.vehicles.mapNotNull { it.image }.map { DocumentNames.cacheName(it) }.toSet()
        photoDir(context).listFiles()?.forEach { if (it.name !in photos && (!it.name.endsWith(".part") || System.currentTimeMillis() - it.lastModified() > 3_600_000)) removed = it.delete() || removed }
        if (removed) changes.value++
    }

    fun clear(context: Context) {
        dir(context).deleteRecursively()
        photoDir(context).deleteRecursively()
        File(context.cacheDir, "shared").deleteRecursively()
        changes.value++
    }

    /**
     * A copy under the document's own name, for handing to another app (share, open with): the receiving
     * app sees "Insurance card.pdf", not the server's internal file name.
     */
    fun shareUri(context: Context, f: GFile, source: File): Uri {
        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        // one folder per document, so two documents with the same name don't overwrite each other
        val folder = File(dir, f.cacheName().take(40)).apply { mkdirs() }
        val copy = File(folder, f.title)
        if (!copy.exists() || copy.length() != source.length()) source.copyTo(copy, overwrite = true)
        return FileProvider.getUriForFile(context, "${context.packageName}.files", copy)
    }

    /** Saves a copy in the phone's Downloads, in a Glovebox folder. Returns where it went. */
    @Throws(IOException::class)
    fun saveToDownloads(context: Context, f: GFile, source: File): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, f.title)
            put(MediaStore.MediaColumns.MIME_TYPE, DocumentNames.mime(f.url))
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Glovebox")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("The phone wouldn't make a file in Downloads")
        try {
            (resolver.openOutputStream(uri) ?: throw IOException("The phone wouldn't open the new file")).use { out -> source.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw if (e is IOException) e else IOException(e.message ?: "Couldn't save the file")
        }
    }
}
