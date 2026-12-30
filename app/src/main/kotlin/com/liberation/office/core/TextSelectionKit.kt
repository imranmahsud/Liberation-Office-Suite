package com.liberation.office.core

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Shared visual helpers for long-press text selection: highlight fill, selection
 * arrow handles, and a floating Copy bar. All drawing is in screen pixels.
 */
object TextSelectionPainter {
    const val HIGHLIGHT_ARGB: Int = 0x553B82F6
    const val HANDLE_ARGB: Int = 0xFF2563EB.toInt()

    /** Stem length from the text anchor point to the centre of the round handle knob. */
    const val STEM_FACTOR: Float = 2.0f

    fun drawHandle(
        canvas: Canvas,
        anchorPx: Offset,
        radiusPx: Float,
        stemDirection: Int = 1,
        colorArgb: Int = HANDLE_ARGB
    ) {
        val stemLen = radiusPx * STEM_FACTOR
        val knob = Offset(anchorPx.x, anchorPx.y + stemDirection * stemLen)
        val stemPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorArgb
            style = Paint.Style.STROKE
            strokeWidth = radiusPx * 0.42f
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(anchorPx.x, anchorPx.y, knob.x, knob.y, stemPaint)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorArgb
            style = Paint.Style.FILL
        }
        canvas.drawCircle(knob.x, knob.y, radiusPx, fill)
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = radiusPx * 0.26f
        }
        canvas.drawCircle(knob.x, knob.y, radiusPx, ring)
    }

    fun knobCenter(anchorPx: Offset, radiusPx: Float, stemDirection: Int = 1): Offset =
        Offset(anchorPx.x, anchorPx.y + stemDirection * radiusPx * STEM_FACTOR)

    fun isHandleHit(downPx: Offset, anchorPx: Offset, radiusPx: Float, stemDirection: Int = 1): Boolean {
        val knob = knobCenter(anchorPx, radiusPx, stemDirection)
        return (downPx - anchorPx).getDistance() <= radiusPx * 3.0f ||
            (downPx - knob).getDistance() <= radiusPx * 2.4f
    }
}

/**
 * Long-press detector that does NOT consume the initial down event, so the parent
 * FixedPageViewportContainer double-tap zoom keeps working in view mode.
 */
suspend fun PointerInputScope.detectLongPressOnly(onLongPress: (Offset) -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val slop = viewConfiguration.touchSlop
        val timeoutMillis = viewConfiguration.longPressTimeoutMillis.coerceAtLeast(250L)
        val startTime = SystemClock.uptimeMillis()
        var fired = false
        while (true) {
            val remaining = timeoutMillis - (SystemClock.uptimeMillis() - startTime)
            if (remaining <= 0L) {
                fired = true
                onLongPress(down.position)
                break
            }
            val event = withTimeoutOrNull(remaining) { awaitPointerEvent() }
            if (event == null) {
                fired = true
                onLongPress(down.position)
                break
            }
            val change = event.changes.firstOrNull { it.id == down.id }
            if (change == null || !change.pressed) break
            if ((change.position - down.position).getDistance() > slop) break
        }
        if (fired) {
            // Wait for the finger to lift so the release is not treated as a page flick.
            var guard = 0
            while (guard < 400) {
                val event = withTimeoutOrNull(50L) { awaitPointerEvent() } ?: break
                if (event.changes.none { it.pressed }) break
                guard++
            }
        }
    }
}

/** Expand a character index inside [text] to the whole word (or a single char for symbols). */
fun expandWordBounds(text: String, charIndex: Int): Pair<Int, Int> {
    if (text.isEmpty()) return 0 to 0
    val idx = charIndex.coerceIn(0, text.length - 1)
    fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_' || c == '\''
    if (!isWordChar(text[idx])) return idx to (idx + 1).coerceAtMost(text.length)
    var s = idx
    while (s > 0 && isWordChar(text[s - 1])) s--
    var e = idx + 1
    while (e < text.length && isWordChar(text[e])) e++
    return s to e
}

/** Floating Copy / Cancel bar shown while a text selection is active. */
@Composable
fun SelectionActionBar(
    text: String,
    accentColor: ComposeColor,
    onCopied: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboardManager.current
    Surface(
        color = ComposeColor(0xF21E293B),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.padding(8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = "Copy",
                color = ComposeColor.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(accentColor.copy(alpha = 0.28f))
                    .clickable {
                        clipboard.setText(AnnotatedString(text))
                        onCopied()
                    }
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            )
            Text(
                text = "Cancel",
                color = ComposeColor(0xFFCBD5E1),
                fontSize = 12.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onDismiss() }
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            )
        }
    }
}
