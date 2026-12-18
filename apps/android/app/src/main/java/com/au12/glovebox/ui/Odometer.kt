package com.au12.glovebox.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.NumberFormat
import kotlin.math.floor

enum class OdoSize(val font: TextUnit, val pad: Dp, val radius: Dp, val drumRadius: Dp) {
    SM(18.sp, 2.dp, 7.dp, 3.dp), MD(27.sp, 3.dp, 9.dp, 4.dp), LG(36.sp, 3.dp, 9.dp, 4.dp)
}

private val RollEase = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)

/**
 * The odometer as drums, Glovebox's signature: six digits on dark rollers, the way the web pages show a car's
 * reading. With [roll] the drums spin up from zero when the reading first appears; a reading that changes
 * later rolls on from where it was.
 */
@Composable
fun Odometer(value: Int, unit: String, modifier: Modifier = Modifier, size: OdoSize = OdoSize.MD, roll: Boolean = false, onPhoto: Boolean = false, minDigits: Int = 6) {
    val c = gb
    val shown = value.coerceAtLeast(0)
    val digits = remember(shown, minDigits) { shown.toString().padStart(minDigits, '0') }
    val spoken = remember(shown, unit) { "${NumberFormat.getIntegerInstance().format(shown)} $unit" }
    val density = LocalDensity.current
    val w = with(density) { (size.font * 0.78f).toDp() }
    val h = with(density) { (size.font * 1.22f).toDp() }
    val shape = RoundedCornerShape(size.radius)
    Row(modifier.clearAndSetSemantics { contentDescription = spoken }, verticalAlignment = Alignment.Bottom) {
        Row(
            Modifier.clip(shape)
                .background(if (onPhoto) Color(0x9904080C) else c.drumWell)
                .border(1.dp, if (onPhoto) Color(0x1FFFFFFF) else c.drumWellLine, shape)
                .padding(size.pad),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // keyed from the right, so the units drum stays the units drum when a seventh digit arrives
            digits.forEachIndexed { i, ch -> key(digits.length - i) { Drum(ch - '0', i, w, h, size, roll) } }
        }
        Spacer(Modifier.width(if (size == OdoSize.SM) 5.dp else 8.dp))
        Text(
            unit,
            style = TextStyle(fontFamily = Barlow, fontWeight = FontWeight.SemiBold, fontSize = if (size == OdoSize.SM) 11.sp else size.font * 0.4f),
            color = if (onPhoto) Color(0xBFFFFFFF) else c.text2,
            modifier = Modifier.padding(bottom = if (size == OdoSize.SM) 2.dp else 5.dp),
        )
    }
}

@Composable
private fun Drum(digit: Int, index: Int, w: Dp, h: Dp, size: OdoSize, roll: Boolean) {
    val c = gb
    val target = digit.coerceIn(0, 9).toFloat()
    val position = remember { Animatable(if (roll) 0f else target) }
    val first = remember { booleanArrayOf(roll) }
    LaunchedEffect(target) {
        if (position.value != target) {
            val opening = first[0]
            first[0] = false
            position.animateTo(target, tween(if (opening) 1400 else 700, if (opening) index * 60 + 120 else 0, RollEase))
        }
    }
    val p = position.value.coerceIn(0f, 9f)
    val low = floor(p).toInt().coerceIn(0, 9)
    val turn = p - low
    Box(
        Modifier.size(w, h).clip(RoundedCornerShape(size.drumRadius))
            .background(Brush.verticalGradient(0f to c.drumEdge, 0.48f to c.drumFace, 0.52f to c.drumFace, 1f to c.drumEdge)),
    ) {
        // only two figures are ever in the window: the one leaving and the one arriving
        DrumDigit(low, w, h, size, c.drumText, Modifier.offset(y = -h * turn))
        if (turn > 0f && low < 9) DrumDigit(low + 1, w, h, size, c.drumText, Modifier.offset(y = h * (1f - turn)))
        Box(Modifier.size(w, h).background(Brush.verticalGradient(0f to Color(0x59000000), 0.28f to Color.Transparent, 0.72f to Color.Transparent, 1f to Color(0x59000000))))
    }
}

@Composable
private fun DrumDigit(digit: Int, w: Dp, h: Dp, size: OdoSize, color: Color, modifier: Modifier) {
    Box(modifier.size(w, h), contentAlignment = Alignment.Center) {
        Text(
            digit.toString(),
            color = color, textAlign = TextAlign.Center, maxLines = 1, softWrap = false,
            style = TextStyle(
                fontFamily = BarlowDrum, fontWeight = FontWeight.SemiBold, fontSize = size.font, lineHeight = size.font * 1.22f,
                platformStyle = PlatformTextStyle(includeFontPadding = false),
                lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
            ),
        )
    }
}
