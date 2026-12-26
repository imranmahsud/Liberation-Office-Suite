package com.liberation.office.presenter

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.liberation.office.core.FixedPageViewportContainer
import com.liberation.office.core.ViewportFitMode
import com.liberation.office.core.rememberFixedPageViewportState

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
    val viewportState = rememberFixedPageViewportState(ViewportFitMode.FIT_PAGE)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        FixedPageViewportContainer(
            pageSetup = deck.slideSetup,
            state = viewportState,
            backgroundColor = Color.Black,
            paddingDp = 0.dp,
            disableFlick = inkEnabled,
            onFlickPrevious = {
                if (slideIndex > 0) {
                    viewportState.resetToFit(ViewportFitMode.FIT_PAGE)
                    slideIndex--
                    inkStrokes.clear()
                }
            },
            onFlickNext = {
                if (slideIndex < deck.slides.lastIndex) {
                    viewportState.resetToFit(ViewportFitMode.FIT_PAGE)
                    slideIndex++
                    inkStrokes.clear()
                }
            }
        ) { pxPerPt, panOffset, _ ->
            AnimatedContent(
                targetState = slideIndex,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "slideTransition"
            ) { idx ->
                val currentSlide = deck.slides[idx]
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val pageW = deck.slideSetup.widthPt.toFloat()
                    val pageH = deck.slideSetup.heightPt.toFloat()
                    val ox = (size.width - pageW * pxPerPt) / 2f + panOffset.x
                    val oy = (size.height - pageH * pxPerPt) / 2f + panOffset.y

                    val nc = drawContext.canvas.nativeCanvas
                    nc.save()
                    nc.translate(ox, oy)
                    nc.scale(pxPerPt, pxPerPt)
                    SlidePdfRenderer.drawSlide(nc, currentSlide, deck.slideSetup, selectedElementId = null)
                    nc.restore()
                }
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
                onClick = {
                    if (slideIndex > 0) {
                        viewportState.resetToFit(ViewportFitMode.FIT_PAGE)
                        slideIndex--
                        inkStrokes.clear()
                    }
                },
                enabled = slideIndex > 0
            ) {
                Icon(Icons.AutoMirrored.Filled.NavigateBefore, contentDescription = "Prev", tint = Color.White)
            }
            Text("${slideIndex + 1} / ${deck.slides.size}", color = Color.White, fontSize = 13.sp)
            IconButton(
                onClick = {
                    if (slideIndex < deck.slides.lastIndex) {
                        viewportState.resetToFit(ViewportFitMode.FIT_PAGE)
                        slideIndex++
                        inkStrokes.clear()
                    }
                },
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
