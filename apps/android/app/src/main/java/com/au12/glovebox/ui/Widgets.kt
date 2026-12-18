package com.au12.glovebox.ui

import android.content.Context
import android.graphics.ImageDecoder
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Construction
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.FactCheck
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.LocalGasStation
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.StickyNote2
import androidx.compose.material.icons.outlined.TireRepair
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ViewKanban
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.au12.glovebox.R
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.data.DocumentStore
import com.au12.glovebox.data.DueStatus
import com.au12.glovebox.data.GarageData
import com.au12.glovebox.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

// ------------------------------------------------------------------- surfaces

/** The web's card: a surface with a hairline border. Springs in a touch when pressed. */
@Composable
fun GbCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, radius: Dp = 16.dp, color: Color = gb.surface, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(radius)
    if (onClick == null) {
        Surface(modifier, shape = shape, color = color, border = BorderStroke(1.dp, gb.line), content = content)
    } else {
        val source = remember { MutableInteractionSource() }
        val pressed by source.collectIsPressedAsState()
        val scale by animateFloatAsState(if (pressed) 0.985f else 1f, spring(dampingRatio = 0.7f, stiffness = 600f), label = "press")
        Surface(onClick = onClick, modifier = modifier.graphicsLayer { scaleX = scale; scaleY = scale }, shape = shape, color = color,
            border = BorderStroke(1.dp, gb.line), interactionSource = source, content = content)
    }
}

/** A hairline between the rows of a card. */
@Composable
fun RowLine() = Box(Modifier.fillMaxWidth().height(1.dp).background(gb.line))

/** "Coming up ................ All reminders" */
@Composable
fun BlockHead(title: String, action: String? = null, modifier: Modifier = Modifier, onAction: () -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        if (action != null) {
            TextButton(onClick = onAction, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                Text(action, style = MaterialTheme.typography.labelLarge.copy(textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline))
            }
        }
    }
}

/** Content that eases in the first time it is shown; later rows wait a beat longer, so a list arrives as a cascade. */
@Composable
fun Reveal(index: Int = 0, content: @Composable () -> Unit) {
    val shown = remember { Animatable(0f) }
    LaunchedEffect(Unit) { shown.animateTo(1f, tween(420, (index.coerceIn(0, 8)) * 45, FastOutSlowInEasing)) }
    Box(Modifier.graphicsLayer { alpha = shown.value; translationY = (1f - shown.value) * 18.dp.toPx() }) { content() }
}

// ------------------------------------------------------------------- telltales

/** A telltale lamp. The pressing ones carry a soft halo, as on the web; an overdue one breathes slowly. */
@Composable
fun Dot(status: DueStatus, modifier: Modifier = Modifier, size: Dp = 9.dp, breathe: Boolean = false) {
    val colors = statusColors(status)
    val halo = status == DueStatus.OVERDUE || status == DueStatus.URGENT || status == DueStatus.SOON
    val glow = if (breathe && status == DueStatus.OVERDUE) {
        val t = rememberInfiniteTransition(label = "lamp")
        t.animateFloat(0.55f, 1f, infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "glow").value
    } else 1f
    Box(modifier.size(size + 6.dp), contentAlignment = Alignment.Center) {
        if (halo) Box(Modifier.size(size + 6.dp).graphicsLayer { alpha = glow }.background(colors.soft, CircleShape))
        Box(Modifier.size(size).background(colors.fill, CircleShape))
    }
}

/** A status pill: lamp and word. On a photo it is dark glass with the telltale's colour as text. */
@Composable
fun Pill(text: String, status: DueStatus? = null, modifier: Modifier = Modifier, onPhoto: Boolean = false, lamp: Boolean = true) {
    val c = gb
    val (bg, fg) = when {
        onPhoto -> Color(0xBB0A0E14) to when (status) {
            DueStatus.OVERDUE -> Color(0xFFFF8278); DueStatus.URGENT -> Color(0xFFFFAA62); DueStatus.SOON -> Color(0xFFF6CF5E)
            DueStatus.OK -> Color(0xFF6FE3A6); else -> Color(0xFFDDE5EE)
        }
        status == null -> c.sunken to c.text2
        else -> statusColors(status).let { it.soft to it.text }
    }
    Row(modifier.background(bg, CircleShape).padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (lamp) {
            Box(Modifier.size(7.dp).background(fg, CircleShape))
            Spacer(Modifier.width(6.dp))
        }
        Text(text, color = fg, style = TextStyle(fontFamily = Barlow, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 17.sp), maxLines = 1)
    }
}

/** The licence plate, as on the web card. */
@Composable
fun PlateBadge(text: String, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(5.dp)
    Text(
        text.uppercase(), maxLines = 1, overflow = TextOverflow.Ellipsis, color = Color(0xFF121A24),
        style = TextStyle(fontFamily = BarlowDisplay, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 18.sp, letterSpacing = 0.9.sp),
        modifier = modifier.background(Color(0xFFF4F7FB), shape).border(1.5.dp, Color(0xFF121A24), shape).padding(horizontal = 7.dp, vertical = 1.dp),
    )
}

/**
 * How much of a reminder's interval is used up: the web's gauge, with a tick every tenth and a blue mark where
 * the heads-up falls. The fill sweeps in when it first shows.
 */
@Composable
fun Gauge(progress: Float, status: DueStatus, mark: Float?, modifier: Modifier = Modifier) {
    val c = gb
    val fill = if (status == DueStatus.INFO) c.green else statusColors(status).fill
    val target = progress.coerceIn(0f, 1f)
    val sweep = remember { Animatable(0f) }
    LaunchedEffect(target) { sweep.animateTo(target, tween(700, 120, FastOutSlowInEasing)) }
    val description = "${(target * 100).toInt()}% of the interval used"
    Box(modifier.fillMaxWidth().height(16.dp).semantics { contentDescription = description }.drawBehind {
        val h = 8.dp.toPx()
        val top = (size.height - h) / 2
        val r = CornerRadius(h / 2)
        drawRoundRect(c.sunken, Offset(0f, top), Size(size.width, h), r)
        val w = (size.width * sweep.value).coerceAtLeast(6.dp.toPx()).coerceAtMost(size.width)
        drawRoundRect(fill, Offset(0f, top), Size(w, h), r)
        for (i in 1..9) {
            val x = size.width * i / 10f
            drawRect(c.bg.copy(alpha = 0.7f), Offset(x - 1.dp.toPx(), top), Size(1.dp.toPx(), h))
        }
        if (mark != null && mark > 0.02f && mark < 0.98f) {
            val x = size.width * mark
            drawRoundRect(c.blue, Offset(x - 1.dp.toPx(), top - 4.dp.toPx()), Size(2.dp.toPx(), h + 8.dp.toPx()), CornerRadius(1.dp.toPx()))
            drawCircle(c.surface, 5.dp.toPx(), Offset(x, top - 4.dp.toPx()))
            drawCircle(c.blue, 3.5.dp.toPx(), Offset(x, top - 4.dp.toPx()))
        }
    })
}

// ------------------------------------------------------------------- buttons

/** The web's primary button: ink on paper (or paper on ink at night). */
@Composable
fun InkButton(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true, busy: Boolean = false, onClick: () -> Unit) {
    androidx.compose.material3.Button(
        onClick = onClick, enabled = enabled && !busy, modifier = modifier.heightIn(min = 48.dp), shape = RoundedCornerShape(10.dp),
        colors = ButtonDefaults.buttonColors(containerColor = gb.ink, contentColor = gb.onInk, disabledContainerColor = gb.sunken, disabledContentColor = gb.text3),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    ) { ButtonContent(text, icon, busy) }
}

/** The web's secondary button: a raised surface with a hairline. */
@Composable
fun QuietButton(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true, busy: Boolean = false, onClick: () -> Unit) {
    androidx.compose.material3.OutlinedButton(
        onClick = onClick, enabled = enabled && !busy, modifier = modifier.heightIn(min = 48.dp), shape = RoundedCornerShape(10.dp),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = gb.raised, contentColor = gb.text, disabledContentColor = gb.text3),
        border = BorderStroke(1.dp, gb.lineStrong), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    ) { ButtonContent(text, icon, busy) }
}

@Composable
private fun RowScope.ButtonContent(text: String, icon: ImageVector?, busy: Boolean) {
    if (busy) {
        androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = androidx.compose.material3.LocalContentColor.current)
        if (text.isNotEmpty()) Spacer(Modifier.width(10.dp))
    } else if (icon != null) {
        Icon(icon, null, Modifier.size(20.dp))
        if (text.isNotEmpty()) Spacer(Modifier.width(8.dp))
    }
    if (text.isNotEmpty()) Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** A round button that sits on a photo. */
@Composable
fun GlassButton(icon: ImageVector, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.size(42.dp).clip(CircleShape).background(Color(0x99080C12)).clickable(role = Role.Button, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Icon(icon, label, tint = Color.White, modifier = Modifier.size(22.dp))
    }
}

// ------------------------------------------------------------------- empty states and the mark

@Composable
fun BrandMark(modifier: Modifier = Modifier) {
    Image(painterResource(R.drawable.glovebox_mark), null, modifier, contentScale = ContentScale.Fit)
}

@Composable
fun EmptyState(title: String, text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, action: (@Composable () -> Unit)? = null) {
    Column(modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (icon != null) Icon(icon, null, tint = gb.text3, modifier = Modifier.size(40.dp)) else BrandMark(Modifier.width(120.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = gb.text2, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (action != null) { Spacer(Modifier.height(6.dp)); action() }
    }
}

/** "Offline copy from 2 h ago." and the like: a quiet line that says the list may be behind. */
@Composable
fun Notice(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, tone: DueStatus? = null) {
    val c = gb
    val colors = tone?.let { statusColors(it) }
    Row(modifier.fillMaxWidth().background(colors?.soft ?: c.sunken, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Icon(icon, null, tint = colors?.text ?: c.text2, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(9.dp))
        }
        Text(text, style = MaterialTheme.typography.bodySmall, color = colors?.text ?: c.text2)
    }
}

// ------------------------------------------------------------------- car photos

/** A car's photo, or the web's empty frame with a car in it. The photo fades in once it is decoded. */
@Composable
fun VehiclePhoto(image: String?, modifier: Modifier = Modifier, maxPx: Int = 1280, iconSize: Dp = 54.dp) {
    val c = gb
    val bitmap = rememberPhoto(image, maxPx)
    Box(modifier.background(Brush.linearGradient(listOf(c.raised, c.sunken))), contentAlignment = Alignment.Center) {
        if (bitmap == null) {
            Icon(Icons.Outlined.DirectionsCar, null, tint = c.text3.copy(alpha = 0.7f), modifier = Modifier.size(iconSize))
        } else {
            // a photo that was already in memory is simply there; one that had to be read from disk fades in
            val fade = remember(image) { Animatable(if (image != null && Photos.cached(image, maxPx) != null) 1f else 0f) }
            LaunchedEffect(image) { fade.animateTo(1f, tween(260)) }
            Image(bitmap, null, Modifier.fillMaxSize().graphicsLayer { alpha = fade.value }, contentScale = ContentScale.Crop)
        }
    }
}

/** The darkening at the foot of a photo that keeps the plate and odometer readable. */
@Composable
fun BoxScope.PhotoShade(strong: Boolean) {
    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxSize(if (strong) 0.55f else 0.38f)
        .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xFF060A10).copy(alpha = if (strong) 0.72f else 0.28f)))))
}

@Composable
fun rememberPhoto(image: String?, maxPx: Int = 1280): ImageBitmap? {
    val context = LocalContext.current
    val tick by DocumentStore.changes.collectAsStateWithLifecycle()
    val state = produceState(initialValue = image?.let { Photos.cached(it, maxPx) }, image, maxPx, tick) {
        value = if (image == null) null else Photos.cached(image, maxPx) ?: withContext(Dispatchers.IO) { Photos.load(context, image, maxPx) }
    }
    return state.value
}

/** Decoded car photos, sized for where they are shown and kept in memory while there is room. */
object Photos {
    private val cache = object : LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }
    /** Photos already asked for from the server in this run, so a missing one isn't asked for on every scroll. */
    private val asked = HashSet<String>()

    fun cached(image: String, maxPx: Int): ImageBitmap? = cache.get("$image@$maxPx")

    fun load(context: Context, image: String, maxPx: Int): ImageBitmap? {
        val file = DocumentStore.photo(context, image)
        if (!DocumentStore.good(file, image)) {
            val first = synchronized(asked) { asked.add(image) }
            val settings = Settings.get(context).current
            if (!first || !settings.signedIn) return null
            if (runCatching { DocumentStore.fetch(GloveboxClient(settings), image, file) }.isFailure) return null
        }
        val bitmap = decode(file, maxPx) ?: return null
        cache.put("$image@$maxPx", bitmap)
        return bitmap
    }

    /** Decodes no bigger than needed, upright (the camera's rotation applied), without ever throwing. */
    fun decode(file: File, maxPx: Int): ImageBitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            var sample = 1
            while (maxOf(info.size.width, info.size.height) / (sample * 2) >= maxPx) sample *= 2
            decoder.setTargetSampleSize(sample)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }.asImageBitmap()
    }.getOrNull()

    fun forget() {
        cache.evictAll()
        synchronized(asked) { asked.clear() }
    }
}

// ------------------------------------------------------------------- record kinds

/** What a record kind is called and looks like; the same names and order as the web's sections. */
data class KindInfo(val name: String, val one: String, val many: String, val icon: ImageVector, val add: String)

object Kinds {
    val all: List<KindInfo> = listOf(
        KindInfo("reminder", "Reminder", "Reminders", Icons.Outlined.NotificationsNone, "Add reminder"),
        KindInfo("service", "Service", "Service", Icons.Outlined.Build, "Add service"),
        KindInfo("repair", "Repair", "Repairs", Icons.Outlined.Construction, "Add repair"),
        KindInfo("upgrade", "Upgrade", "Upgrades", Icons.Outlined.AutoAwesome, "Add upgrade"),
        KindInfo("fuel", "Fuel", "Fuel", Icons.Outlined.LocalGasStation, "Log fuel-up"),
        KindInfo("odometer", "Odometer", "Odometer", Icons.Outlined.Speed, "Update odometer"),
        KindInfo("tax", "Tax", "Taxes", Icons.Outlined.ReceiptLong, "Add tax"),
        KindInfo("note", "Note", "Notes", Icons.Outlined.StickyNote2, "Add note"),
        KindInfo("plan", "Plan", "Planner", Icons.Outlined.ViewKanban, "Add plan"),
        KindInfo("supply", "Supply", "Supplies", Icons.Outlined.Inventory2, "Add supply"),
        KindInfo("equipment", "Equipment", "Equipment", Icons.Outlined.TireRepair, "Add equipment"),
        KindInfo("inspection", "Inspection", "Inspections", Icons.Outlined.FactCheck, "Add inspection"),
    )
    fun of(name: String): KindInfo = all.firstOrNull { it.name == name } ?: KindInfo(name, name.replaceFirstChar { it.uppercase() }, name.replaceFirstChar { it.uppercase() }, Icons.Outlined.StickyNote2, "Add")
}


/** A small square with an icon in it, as in the web's history rows. */
@Composable
fun IconChip(icon: ImageVector, modifier: Modifier = Modifier, size: Dp = 32.dp) {
    Box(modifier.size(size).background(gb.sunken, RoundedCornerShape(9.dp)), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = gb.text2, modifier = Modifier.size(size * 0.56f))
    }
}

/** A column of rows inside one card, with hairlines between them. */
@Composable
fun <T> CardList(items: List<T>, modifier: Modifier = Modifier, row: @Composable ColumnScope.(T) -> Unit) {
    GbCard(modifier.fillMaxWidth()) {
        Column {
            items.forEachIndexed { i, item ->
                if (i > 0) RowLine()
                row(item)
            }
        }
    }
}

/** The bar at the top of a screen below the garage: back, a title that stays on one line, and the screen's own actions. */
@Composable
fun GbTopBar(title: String, subtitle: String? = null, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().background(gb.bg).padding(start = if (onBack == null) 16.dp else 4.dp, end = 4.dp).heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) {
            androidx.compose.material3.IconButton(onClick = onBack) { Icon(androidx.compose.material.icons.Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
        }
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = gb.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        actions()
    }
}
