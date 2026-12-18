package com.au12.glovebox.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.data.DocumentNames
import com.au12.glovebox.data.DocumentStore
import com.au12.glovebox.data.Due
import com.au12.glovebox.data.GFile
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

fun fileIcon(type: String): ImageVector = when (type) {
    "image" -> Icons.Outlined.Image
    "pdf" -> Icons.Outlined.PictureAsPdf
    "video" -> Icons.Outlined.Movie
    "audio" -> Icons.Outlined.AudioFile
    "text", "markdown" -> Icons.Outlined.Description
    "csv" -> Icons.Outlined.TableChart
    "link" -> Icons.Outlined.Link
    else -> Icons.AutoMirrored.Outlined.InsertDriveFile
}

/** Opens a document in the app's own viewer; a web link goes to the browser. */
fun openFile(context: Context, nav: Navigator, f: GFile) {
    if (f.isLink) openLink(context, nav, f.url) else nav.push(Screen.Viewer(f.title, f.url, f.type))
}

/** A link tapped in a note: a file on the Glovebox server opens in the viewer, a page of it inside the app, anything else in the browser. */
fun openLink(context: Context, nav: Navigator, url: String) {
    when {
        url.startsWith("/documents/") || url.startsWith("/images/") -> nav.push(Screen.Viewer(DocumentNames.displayName("", url), url, DocumentNames.kindOf(url)))
        url.startsWith("/") && !url.startsWith("//") -> nav.push(Screen.Web(url))
        else -> try {
            context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Toast.makeText(context, "Nothing on this phone opens that link", Toast.LENGTH_LONG).show()
        }
    }
}

/** One attachment: what it is, its name, and whether a copy is on the phone. */
@Composable
fun FileRow(f: GFile, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val tick by DocumentStore.changes.collectAsStateWithLifecycle()
    val local = remember(f.url, tick) { !f.isLink && DocumentStore.has(ctx, f) }
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconChip(fileIcon(f.type))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(f.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Text(when {
                f.isLink -> "Web link"
                local -> "On this phone"
                else -> "Downloads when opened"
            }, style = MaterialTheme.typography.bodySmall, color = gb.text3)
        }
        if (f.isLink) Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, tint = gb.text3, modifier = Modifier.size(18.dp))
        else if (local) Icon(Icons.Outlined.OfflinePin, "On this phone", tint = gb.green, modifier = Modifier.size(18.dp))
    }
}

/** Every document attached to a car's records and notes, newest first. */
@Composable
fun DocumentsScreen(vehicleId: Int, nav: Navigator) {
    val ctx = LocalContext.current
    val data by Garage.get(ctx).flow.collectAsStateWithLifecycle()
    val settings by Settings.get(ctx).flow.collectAsStateWithLifecycle()
    val v = data.vehicle(vehicleId) ?: run { EmptyState("This vehicle is no longer in your garage", ""); return }
    val notes = v.notes.filter { it.files.isNotEmpty() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 6.dp, 16.dp, 36.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "head") {
            Text("${v.name} · ${v.documentCount} ${if (v.documentCount == 1) "document" else "documents"}", style = MaterialTheme.typography.bodyMedium, color = gb.text2)
        }
        if (v.documentCount == 0) item(key = "empty") {
            EmptyState("No documents yet", "Receipts, invoices and photos attached to this vehicle's records and notes are collected here.", icon = Icons.Outlined.FolderOpen)
        } else item(key = "offline") {
            Hint(if (settings.offlineDocs) "Kept on this phone, so they open without a connection." else "A document is downloaded the first time you open it. Settings can keep them all on the phone.")
        }
        items(v.documents, key = { "${it.kind}-${it.recordId}" }) { d ->
            val kind = Kinds.of(d.kind)
            GbCard(Modifier.fillMaxWidth()) {
                Column {
                    Row(Modifier.fillMaxWidth().clickable { nav.push(Screen.Record(v.id, d.kind, d.recordId)) }.padding(14.dp, 12.dp, 14.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(d.description.ifBlank { kind.one }, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(listOf(kind.one, Due.shortDate(d.date)).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = gb.text3)
                        }
                        Icon(Icons.Outlined.ChevronRight, "Open the record", tint = gb.text3)
                    }
                    d.files.forEach { f -> RowLine(); FileRow(f) { openFile(ctx, nav, f) } }
                }
            }
        }
        items(notes, key = { "note-${it.id}" }) { n ->
            GbCard(Modifier.fillMaxWidth()) {
                Column {
                    Row(Modifier.fillMaxWidth().clickable { nav.push(Screen.Record(v.id, "note", n.id)) }.padding(14.dp, 12.dp, 14.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(n.title.ifBlank { "Note" }, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("Note", style = MaterialTheme.typography.bodySmall, color = gb.text3)
                        }
                        Icon(Icons.Outlined.ChevronRight, "Open the note", tint = gb.text3)
                    }
                    n.files.forEach { f -> RowLine(); FileRow(f) { openFile(ctx, nav, f) } }
                }
            }
        }
    }
}

// ------------------------------------------------------------------- the viewer

private sealed interface Viewing {
    data object Loading : Viewing
    data class Failed(val message: String) : Viewing
    data class Ready(val file: File, val type: String) : Viewing
}

/**
 * A document, shown inside the app: PDFs page by page, pictures you can pinch, text and notes as text.
 * From here it can be saved to the phone's Downloads, shared, or handed to another app.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewerScreen(screen: Screen.Viewer, nav: Navigator) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val f = remember(screen) { GFile(screen.name, screen.url, screen.kind) }
    var state by remember(screen) { mutableStateOf<Viewing>(Viewing.Loading) }
    var attempt by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(screen, attempt) {
        state = Viewing.Loading
        state = withContext(Dispatchers.IO) {
            try {
                val local = DocumentStore.fetch(ctx, GloveboxClient(Settings.get(ctx).current), f)
                val head = local.inputStream().use { s -> ByteArray(1024).let { b -> val n = s.read(b); if (n <= 0) ByteArray(0) else b.copyOf(n) } }
                // trust what the file is over what it is called
                Viewing.Ready(local, DocumentNames.sniff(head) ?: f.type)
            } catch (e: GloveboxClient.HttpError) {
                Viewing.Failed(e.message ?: "The server refused the download.")
            } catch (e: IOException) {
                Viewing.Failed("Couldn't download it. Is the phone online?")
            } catch (e: Exception) {
                Viewing.Failed(e.message ?: "This document couldn't be opened.")
            }
        }
    }

    val ready = state as? Viewing.Ready
    fun save() {
        val r = ready ?: return
        saving = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { DocumentStore.saveToDownloads(ctx, f, r.file) } }
            saving = false
            Toast.makeText(ctx, if (result.isSuccess) "Saved to Downloads, in the Glovebox folder" else "Couldn't save it: ${result.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
        }
    }
    fun hand(action: String) {
        val r = ready ?: return
        scope.launch {
            val uri = withContext(Dispatchers.IO) { runCatching { DocumentStore.shareUri(ctx, f, r.file) }.getOrNull() }
            if (uri == null) { Toast.makeText(ctx, "Couldn't prepare the file", Toast.LENGTH_LONG).show(); return@launch }
            val mime = DocumentNames.mime(f.url)
            val intent = if (action == Intent.ACTION_SEND) Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
            else Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            intent.clipData = android.content.ClipData.newRawUri(f.title, uri)
            try {
                ctx.startActivity(Intent.createChooser(intent, if (action == Intent.ACTION_SEND) "Share ${f.title}" else "Open ${f.title} with").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(ctx, "No app on this phone takes this kind of file", Toast.LENGTH_LONG).show()
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        GbTopBar(f.title, onBack = { nav.pop() }) {
            IconButton(onClick = ::save, enabled = ready != null && !saving) { Icon(Icons.Outlined.FileDownload, "Save to Downloads") }
            IconButton(onClick = { hand(Intent.ACTION_SEND) }, enabled = ready != null) { Icon(Icons.Outlined.Share, "Share") }
            IconButton(onClick = { hand(Intent.ACTION_VIEW) }, enabled = ready != null) { Icon(Icons.AutoMirrored.Outlined.OpenInNew, "Open with another app") }
        }
        Box(Modifier.fillMaxSize().background(gb.sunken)) {
            when (val s = state) {
                Viewing.Loading -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(color = gb.text2)
                    Hint("Getting ${f.title}…")
                }
                is Viewing.Failed -> EmptyState("Couldn't open this document", s.message, Modifier.align(Alignment.Center), icon = Icons.Outlined.CloudOff) {
                    QuietButton("Try again", icon = Icons.Outlined.Refresh) { attempt++ }
                }
                is Viewing.Ready -> when (s.type) {
                    "pdf" -> PdfPages(s.file) { Elsewhere(f, ::save) { hand(Intent.ACTION_VIEW) } }
                    "image" -> Picture(s.file) { Elsewhere(f, ::save) { hand(Intent.ACTION_VIEW) } }
                    "text", "markdown", "csv" -> TextFile(s.file, s.type) { openLink(ctx, nav, it) }
                    else -> Elsewhere(f, ::save) { hand(Intent.ACTION_VIEW) }
                }
            }
        }
    }
}

/** For a file the app has no viewer for (a video, a spreadsheet): hand it on. */
@Composable
private fun Elsewhere(f: GFile, onSave: () -> Unit, onOpen: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        EmptyState(f.title, "This kind of file opens in another app.", Modifier.align(Alignment.Center), icon = fileIcon(f.type)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                InkButton("Open with…", icon = Icons.AutoMirrored.Outlined.OpenInNew, onClick = onOpen)
                QuietButton("Save", icon = Icons.Outlined.FileDownload, onClick = onSave)
            }
        }
    }
}

/**
 * Pinch to zoom up to five times, drag to move around, double-tap to zoom in and back. Zoomed in, a drag past
 * the top or bottom edge scrolls [list], so a long PDF reads on without zooming out.
 */
@Composable
private fun Zoomable(list: LazyListState? = null, content: @Composable () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        fun settle(s: Float, o: Offset): Offset {
            val maxX = w * (s - 1f) / 2f
            val maxY = h * (s - 1f) / 2f
            return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
        }
        val transform = rememberTransformableState { zoom, pan, _ ->
            scale = (scale * zoom).coerceIn(1f, 5f)
            val wanted = offset + pan
            val placed = settle(scale, wanted)
            val beyond = wanted.y - placed.y
            if (list != null && beyond != 0f && scale > 1f) list.dispatchRawDelta(-beyond / scale)
            offset = placed
        }
        Box(
            Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = { tap ->
                        if (scale > 1.05f) { scale = 1f; offset = Offset.Zero } else {
                            scale = 2.5f
                            offset = settle(2.5f, Offset((w / 2f - tap.x) * 1.5f, (h / 2f - tap.y) * 1.5f))
                        }
                    })
                }
                .transformable(transform, canPan = { scale > 1f })
                .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y },
        ) { content() }
    }
}

@Composable
private fun Picture(file: File, fallback: @Composable () -> Unit) {
    var failed by remember(file) { mutableStateOf(false) }
    val bitmap by produceState<ImageBitmap?>(null, file) {
        value = withContext(Dispatchers.IO) { Photos.decode(file, 2600) }
        failed = value == null
    }
    val shown = bitmap
    when {
        shown != null -> Zoomable { Image(shown, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        failed -> fallback()
        else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = gb.text2) }
    }
}

/** Every page of a PDF, drawn by the phone itself as it scrolls into view. */
@Composable
private fun PdfPages(file: File, fallback: @Composable () -> Unit) {
    val lock = remember(file) { Mutex() }
    val renderer = remember(file) {
        runCatching { PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)) }.getOrNull()?.takeIf { runCatching { it.pageCount }.getOrDefault(0) > 0 }
    }
    DisposableEffect(renderer) {
        // closed only once no page is being drawn
        onDispose { if (renderer != null) CoroutineScope(Dispatchers.IO).launch { lock.withLock { runCatching { renderer.close() } } } }
    }
    if (renderer == null) { fallback(); return }
    val pages = remember(renderer) { runCatching { renderer.pageCount }.getOrDefault(0) }
    val list = rememberLazyListState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val widthPx = constraints.maxWidth
        Zoomable(list) {
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(pages) { index -> PdfPage(renderer, lock, index, widthPx) }
            }
        }
        if (pages > 1) {
            val current by remember { derivedStateOf { list.firstVisibleItemIndex + 1 } }
            Text("$current of $pages", color = Color.White, style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp).background(Color(0xB3080C12), MaterialTheme.shapes.small).padding(horizontal = 10.dp, vertical = 5.dp))
        }
    }
}

@Composable
private fun PdfPage(renderer: PdfRenderer, lock: Mutex, index: Int, widthPx: Int) {
    val page by produceState<ImageBitmap?>(null, renderer, index, widthPx) {
        value = withContext(Dispatchers.IO) {
            lock.withLock {
                runCatching {
                    renderer.openPage(index).use { p ->
                        // half again the screen's width keeps text sharp when zoomed a little; capped so a huge page can't exhaust memory
                        var w = (widthPx * 1.5f).toInt().coerceIn(1, 2400)
                        var h = (p.height.toLong() * w / p.width.coerceAtLeast(1)).coerceIn(1, 1_000_000).toInt()
                        // a very long page (a till receipt) keeps its shape: both sides shrink together
                        if (h > 5200) { w = (w.toLong() * 5200 / h).toInt().coerceAtLeast(1); h = 5200 }
                        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(android.graphics.Color.WHITE)
                        p.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bitmap.asImageBitmap()
                    }
                }.getOrNull()
            }
        }
    }
    val shown = page
    if (shown == null) {
        Box(Modifier.fillMaxWidth().aspectRatio(0.707f).background(Color.White), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Color(0xFF7B8899)) }
    } else {
        Image(shown, "Page ${index + 1}", Modifier.fillMaxWidth().aspectRatio(shown.width.toFloat() / shown.height.coerceAtLeast(1)), contentScale = ContentScale.FillWidth)
    }
}

@Composable
private fun TextFile(file: File, type: String, onLink: (String) -> Unit) {
    val text by produceState<String?>(null, file) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val limit = 400_000
                file.inputStream().use { s -> val b = ByteArray(limit); var n = 0; while (n < limit) { val r = s.read(b, n, limit - n); if (r <= 0) break; n += r }; String(b, 0, n, Charsets.UTF_8) } +
                    if (file.length() > limit) "\n\n… (the rest is in the file: save or open it to read on)" else ""
            }.getOrDefault("This file couldn't be read as text.")
        }
    }
    val shown = text ?: return
    Box(Modifier.fillMaxSize().background(gb.surface)) {
        if (type == "markdown") {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) { MarkdownText(shown, onLink = onLink) }
        } else {
            Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).then(if (type == "csv") Modifier.horizontalScroll(rememberScrollState()) else Modifier).padding(16.dp)) {
                Text(shown, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp), softWrap = type != "csv")
            }
        }
    }
}
