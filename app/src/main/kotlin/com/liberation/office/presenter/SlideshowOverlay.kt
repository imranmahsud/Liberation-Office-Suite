package com.liberation.office.presenter

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NavigateBefore
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

@Composable
fun SlideshowOverlay(
    deck: PresentationDeck,
    initialSlideIndex: Int,
    onExit: () -> Unit
) {
    var slideIndex by remember { mutableIntStateOf(initialSlideIndex.coerceIn(0, (deck.slides.size - 1).coerceAtLeast(0))) }
    var inkEnabled by remember { mutableStateOf(false) }
    var showNotes by remember { mutableStateOf(false) }
    val inkStrokes = remember { mutableStateListOf<List<Offset>>() }
    var currentStroke by remember { mutableStateOf<List<Offset>>(emptyList()) }

    val slide = deck.slides.getOrNull(slideIndex) ?: return
    val flickThresholdPx = with(LocalDensity.current) { 42.dp.toPx() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(inkEnabled, deck.slides.size) {
                if (!inkEnabled) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val start = down.position
                        var last = start
                        var maxPtrs = 1
                        while (true) {
                            val ev = awaitPointerEvent()
                            val pressed = ev.changes.filter { it.pressed }
                            if (pressed.isEmpty()) {
                                if (maxPtrs == 1) {
                                    val dx = last.x - start.x
                                    val dy = last.y - start.y
                                    if (abs(dx) > flickThresholdPx && abs(dx) > abs(dy) * 1.25f) {
                                        if (dx < 0f && slideIndex < deck.slides.lastIndex) {
                                            slideIndex++; inkStrokes.clear()
                                        } else if (dx > 0f && slideIndex > 0) {
                                            slideIndex--; inkStrokes.clear()
                                        }
                                    }
                                }
                                break
                            }
                            if (pressed.size > maxPtrs) maxPtrs = pressed.size
                            if (pressed.size == 1) last = pressed.first().position
                        }
                    }
                }
            }
    ) {
        AnimatedContent(
            targetState = slideIndex,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "slideTransition"
        ) { idx ->
            val currentSlide = deck.slides[idx]
            Canvas(modifier = Modifier.fillMaxSize()) {
                val pageW = deck.slideSetup.widthPt.toFloat()
                val pageH = deck.slideSetup.heightPt.toFloat()
                val scale = minOf(size.width / pageW, size.height / pageH)
                val ox = (size.width - pageW * scale) / 2f
                val oy = (size.height - pageH * scale) / 2f

                val nc = drawContext.canvas.nativeCanvas
                nc.save()
                nc.translate(ox, oy)
                nc.scale(scale, scale)
                SlidePdfRenderer.drawSlide(nc, currentSlide, deck.slideSetup, selectedElementId = null)
                nc.restore()
            }
        }

        // Ink annotation layer (S-Pen / finger)
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (inkEnabled) {
                        Modifier.pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { start -> currentStroke = listOf(start) },
                                onDrag = { change, _ ->
                                    change.consume()
                                    currentStroke = currentStroke + change.position
                                },
                                onDragEnd = {
                                    if (currentStroke.size > 1) inkStrokes.add(currentStroke)
                                    currentStroke = emptyList()
                                }
                            )
                        }
                    } else Modifier
                )
        ) {
            for (stroke in inkStrokes + listOf(currentStroke)) {
                if (stroke.size < 2) continue
                val path = Path().apply {
                    moveTo(stroke.first().x, stroke.first().y)
                    for (pt in stroke.drop(1)) lineTo(pt.x, pt.y)
                }
                drawPath(path, color = Color(0xFFEF4444), style = Stroke(width = 5f, cap = StrokeCap.Round))
            }
        }

        if (showNotes && slide.speakerNotes.isNotBlank()) {
            Surface(
                color = Color(0xCC0F172A),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 72.dp, start = 24.dp, end = 24.dp)
            ) {
                Text(
                    text = slide.speakerNotes,
                    color = Color.White,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        // Controls
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(16.dp)
                .background(Color(0xB31E293B), RoundedCornerShape(24.dp))
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IconButton(
                onClick = { if (slideIndex > 0) { slideIndex--; inkStrokes.clear() } },
                enabled = slideIndex > 0
            ) {
                Icon(Icons.AutoMirrored.Filled.NavigateBefore, contentDescription = "Prev", tint = Color.White)
            }
            Text("${slideIndex + 1} / ${deck.slides.size}", color = Color.White, fontSize = 13.sp)
            IconButton(
                onClick = { if (slideIndex < deck.slides.lastIndex) { slideIndex++; inkStrokes.clear() } },
                enabled = slideIndex < deck.slides.lastIndex
            ) {
                Icon(Icons.AutoMirrored.Filled.NavigateNext, contentDescription = "Next", tint = Color.White)
            }
            IconButton(onClick = { inkEnabled = !inkEnabled }) {
                Icon(
                    Icons.Default.Edit,
                    contentDescription = "S-Pen Ink",
                    tint = if (inkEnabled) Color(0xFFEF4444) else Color.White
                )
            }
            if (inkStrokes.isNotEmpty()) {
                IconButton(onClick = { inkStrokes.clear() }) {
                    Icon(Icons.Default.DeleteSweep, contentDescription = "Clear Ink", tint = Color.White)
                }
            }
            TextButton(onClick = { showNotes = !showNotes }) {
                Text("Notes", color = if (showNotes) Color(0xFF38BDF8) else Color.White, fontSize = 12.sp)
            }
            IconButton(onClick = onExit) {
                Icon(Icons.Default.Close, contentDescription = "Exit Slideshow", tint = Color.White)
            }
        }
    }
}
