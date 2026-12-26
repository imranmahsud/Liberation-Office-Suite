package com.liberation.office.presenter

import android.app.Activity
import android.content.res.Configuration
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.liberation.office.core.*
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PresenterScreen(
    viewModel: PresenterViewModel,
    onBackToHub: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as Activity
    val autoRotate by AutoRotateController.autoRotateEnabled.collectAsState()
    val nightCanvas by NightCanvasController.nightCanvasEnabled.collectAsState()
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val viewportState = rememberFixedPageViewportState(ViewportFitMode.FIT_PAGE)

    val deck = viewModel.deck
    val slide = deck.activeSlide
    val selectedEl = viewModel.selectedElement()

    var isEditMode by remember { mutableStateOf(false) }
    var isToolsExpanded by remember { mutableStateOf(false) }
    var isChromeHidden by remember { mutableStateOf(false) }
    var isRibbonExpanded by remember { mutableStateOf(true) }
    var showSlideSorter by remember { mutableStateOf(false) }
    var showSlideSetup by remember { mutableStateOf(false) }
    var showFileMenu by remember { mutableStateOf(false) }
    var showTextEditor by remember { mutableStateOf(false) }
    var showNotesDialog by remember { mutableStateOf(false) }
    var showShapesDialog by remember { mutableStateOf(false) }
    var activeRibbonTab by remember { mutableIntStateOf(0) }

    val imagePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            try {
                val bytes = DocumentIoManager.readBytes(context, uri)
                val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                val wPx = opts.outWidth.coerceAtLeast(100)
                val hPx = opts.outHeight.coerceAtLeast(100)
                val wPt = 260.0
                val hPt = wPt * (hPx.toDouble() / wPx.toDouble())
                val mime = context.contentResolver.getType(uri) ?: "image/png"
                viewModel.addImage(bytes, mime, wPt, hPt)
            } catch (_: Throwable) {
            }
        }
    }

    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            isEditMode = false
            viewportState.resetToFit(ViewportFitMode.FIT_PAGE)
            viewModel.loadFromUri(context, uri)
        }
    }
    val saveAsPptxLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.presentationml.presentation")
    ) { uri -> if (uri != null) viewModel.saveInPlaceOrInternal(context, uri, "pptx") }
    val saveAsPptLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.ms-powerpoint")
    ) { uri -> if (uri != null) viewModel.saveInPlaceOrInternal(context, uri, "ppt") }

    if (viewModel.isSlideshowActive) {
        SlideshowOverlay(
            deck = deck,
            initialSlideIndex = deck.activeSlideIndex,
            onExit = { viewModel.isSlideshowActive = false }
        )
        return
    }

    val slidePillLabel = "${deck.activeSlideIndex + 1}/${deck.slides.size} ▾"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LiberationColors.SlateBg)
    ) {
        if (!isChromeHidden) {
            CollapsibleTopChrome(
                title = deck.title + if (viewModel.isDirty) " *" else "",
                accentColor = LiberationColors.PresenterAccent,
                pillText = slidePillLabel,
                isToolsExpanded = isToolsExpanded,
                onBackToHub = onBackToHub,
                onPillClick = { showSlideSorter = true },
                onToggleTools = { isToolsExpanded = !isToolsExpanded },
                onCollapseToFullscreen = {
                    isChromeHidden = true
                    isToolsExpanded = false
                },
                quickActions = {
                    IconButton(
                        onClick = { viewModel.isSlideshowActive = true },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            Icons.Default.PlayArrow,
                            contentDescription = "Present",
                            tint = LiberationColors.PresenterAccent,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                },
                collapsibleContent = {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ChromeToolChip(
                            label = if (isEditMode) "Edit: ON" else "Edit",
                            selected = isEditMode,
                            accentColor = LiberationColors.PresenterAccent
                        ) {
                            isEditMode = !isEditMode
                            if (!isEditMode) viewModel.selectedElementId = null else isRibbonExpanded = true
                        }
                        AutoRotatePill(
                            autoRotateEnabled = autoRotate,
                            isLandscapeNow = isLandscape,
                            onToggleAutoRotate = { AutoRotateController.toggleAutoRotate(activity) },
                            onFlipLockedOrientation = { AutoRotateController.flipLockedOrientation(activity) }
                        )
                        ChromeToolChip(
                            label = viewportState.fitMode.label,
                            selected = viewportState.fitMode == ViewportFitMode.FIT_WIDTH,
                            accentColor = LiberationColors.PresenterAccent
                        ) {
                            val next = if (viewportState.fitMode == ViewportFitMode.FIT_PAGE) {
                                ViewportFitMode.FIT_WIDTH
                            } else ViewportFitMode.FIT_PAGE
                            viewportState.resetToFit(next)
                        }
                        ChromeToolChip(
                            label = viewportState.doubleTapMode.chipLabel,
                            selected = viewportState.doubleTapMode == DoubleTapZoomMode.PREVIOUS_ZOOM,
                            accentColor = LiberationColors.PresenterAccent
                        ) {
                            viewportState.toggleDoubleTapMode()
                        }
                        if (viewportState.userZoomMultiplier > 1.05f) {
                            ChromeToolChip(
                                label = "Reset 100%",
                                selected = false,
                                accentColor = LiberationColors.PresenterAccent
                            ) {
                                viewportState.resetToFit(viewportState.fitMode)
                            }
                        }
                        ChromeToolChip(
                            label = if (nightCanvas) "Night: ON" else "Night",
                            selected = nightCanvas,
                            accentColor = LiberationColors.PresenterAccent
                        ) {
                            NightCanvasController.toggle()
                        }
                        PageFormatBadge(
                            pageSetup = deck.slideSetup,
                            zoomPercent = (viewportState.userZoomMultiplier * 100).roundToInt(),
                            onClick = { showSlideSetup = true }
                        )
                        if (isEditMode) {
                            UndoRedoButtons(
                                canUndo = viewModel.canUndo,
                                canRedo = viewModel.canRedo,
                                onUndo = { viewModel.undo() },
                                onRedo = { viewModel.redo() }
                            )
                        }
                        Box {
                            ChromeToolChip(label = "File ▾", selected = showFileMenu, accentColor = LiberationColors.PresenterAccent) {
                                showFileMenu = true
                            }
                            DropdownMenu(expanded = showFileMenu, onDismissRequest = { showFileMenu = false }) {
                                DropdownMenuItem(text = { Text("New A4 Landscape Deck") }, onClick = {
                                    showFileMenu = false; isEditMode = true; viewModel.newBlankDeck()
                                })
                                DropdownMenuItem(text = { Text("Open (.pptx / .pptxx / .ppt)") }, onClick = {
                                    showFileMenu = false; openLauncher.launch(arrayOf("*/*"))
                                })
                                DropdownMenuItem(text = { Text("Save") }, onClick = {
                                    showFileMenu = false; viewModel.saveInPlaceOrInternal(context)
                                })
                                DropdownMenuItem(text = { Text("Save As .pptx") }, onClick = {
                                    showFileMenu = false; saveAsPptxLauncher.launch(deck.title.substringBeforeLast('.') + ".pptx")
                                })
                                DropdownMenuItem(text = { Text("Save As .ppt (Legacy Binary)") }, onClick = {
                                    showFileMenu = false; saveAsPptLauncher.launch(deck.title.substringBeforeLast('.') + ".ppt")
                                })
                                DropdownMenuItem(text = { Text("Export A4 Landscape PDF") }, onClick = {
                                    showFileMenu = false
                                    val pdf = viewModel.exportPdfBytes()
                                    val name = deck.title.substringBeforeLast('.') + ".pdf"
                                    DocumentIoManager.shareFile(context, name, "application/pdf", pdf)
                                })
                                DropdownMenuItem(text = { Text("Slide Sorter (${deck.slides.size} slides)") }, onClick = {
                                    showFileMenu = false; showSlideSorter = true
                                })
                                DropdownMenuItem(text = { Text("Slide Setup (A4 Landscape / 16:9)") }, onClick = {
                                    showFileMenu = false; showSlideSetup = true
                                })
                                DropdownMenuItem(text = { Text("AI Summarize") }, onClick = {
                                    showFileMenu = false
                                    viewModel.statusMessage = "Summarizing..."
                                })
                                DropdownMenuItem(text = { Text("Translate") }, onClick = {
                                    showFileMenu = false
                                    viewModel.statusMessage = "Translating..."
                                })
                                DropdownMenuItem(text = { Text("Bookmark") }, onClick = {
                                    showFileMenu = false
                                    BookmarksRepository.add(context, BookmarkEntry(
                                        uriString = "",
                                        displayName = deck.title + " - Bookmark",
                                        type = SuiteDocumentType.PRESENTER,
                                        extension = ".pptx"
                                    ))
                                    viewModel.statusMessage = "Bookmark added"
                                })
                                DropdownMenuItem(text = { Text("Clear Recent") }, onClick = {
                                    RecentFilesRepository.clear(context)
                                    showFileMenu = false
                                    viewModel.statusMessage = "Recent files cleared"
                                })
                                DropdownMenuItem(text = { Text("Speaker Notes") }, onClick = {
                                    showFileMenu = false; showNotesDialog = true
                                })
                            }
                        }
                    }
                }
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .then(
                    if (!isEditMode || !isRibbonExpanded || isChromeHidden) {
                        Modifier.windowInsetsPadding(
                            WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
                        )
                    } else {
                        Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    }
                )
        ) {
            FixedPageViewportContainer(
                pageSetup = deck.slideSetup,
                state = viewportState,
                showRuler = false,
                disableFlick = isEditMode && viewModel.selectedElementId != null,
                nightCanvasMode = nightCanvas,
                onFlickPrevious = {
                    viewportState.resetToFit(viewportState.fitMode)
                    viewModel.previousSlide()
                },
                onFlickNext = {
                    viewportState.resetToFit(viewportState.fitMode)
                    viewModel.nextSlide()
                }
            ) { pxPerPt, panOffset, _ ->
                SlideCanvas(
                    slide = slide,
                    slideSetup = deck.slideSetup,
                    selectedElementId = if (isEditMode) viewModel.selectedElementId else null,
                    isEditMode = isEditMode,
                    pxPerPt = pxPerPt,
                    panOffset = panOffset,
                    onSelectElement = { if (isEditMode) viewModel.selectedElementId = it },
                    onDoubleTapElement = {
                        if (isEditMode) {
                            viewModel.selectedElementId = it
                            if (viewModel.selectedElement() is SlideElement.ShapeElement) {
                                showTextEditor = true
                            }
                        }
                    },
                    onDragSelected = { dx, dy ->
                        if (isEditMode && viewModel.selectedElementId != null) {
                            viewModel.moveSelectedElement(dx, dy)
                        }
                    }
                )
            }

            if (isChromeHidden) {
                FloatingRestoreChromePill(
                    pillText = slidePillLabel,
                    accentColor = LiberationColors.PresenterAccent,
                    onRestore = { isChromeHidden = false },
                    modifier = Modifier.align(Alignment.TopEnd)
                )
            }

            if (isEditMode && selectedEl != null) {
                Surface(
                    color = Color(0xCC0F172A),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)
                ) {
                    Text(
                        text = "x:${selectedEl.xPt.roundToInt()}pt y:${selectedEl.yPt.roundToInt()}pt  ${selectedEl.widthPt.roundToInt()}×${selectedEl.heightPt.roundToInt()}pt",
                        color = Color(0xFFFDBA74),
                        fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            viewModel.statusMessage?.let { msg ->
                LaunchedEffect(msg) {
                    kotlinx.coroutines.delay(2500)
                    viewModel.statusMessage = null
                }
                Surface(
                    color = Color(0xE61E293B),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(10.dp)
                ) {
                    Text(msg, color = Color.White, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                }
            }
        }

        AnimatedVisibility(visible = isEditMode && isRibbonExpanded && !isChromeHidden) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(LiberationColors.SlateSurface)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .imePadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    listOf("Insert", "Arrange & Style", "Slide & Transitions").forEachIndexed { idx, label ->
                        Text(
                            text = label,
                            color = if (activeRibbonTab == idx) LiberationColors.PresenterAccent else Color(0xFF94A3B8),
                            fontSize = 12.sp,
                            fontWeight = if (activeRibbonTab == idx) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier
                                .clickable { activeRibbonTab = idx }
                                .padding(vertical = 4.dp)
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "Hide ▾",
                        color = Color(0xFF94A3B8),
                        fontSize = 11.sp,
                        modifier = Modifier
                            .clickable { isRibbonExpanded = false }
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }

                when (activeRibbonTab) {
                    0 -> Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SlideChip("+ Text Box", false) { viewModel.addShape(ShapeKind.TEXT_BOX) }
                        SlideChip("+ Shape", false) { showShapesDialog = true }
                        SlideChip("+ Image", false) { imagePickerLauncher.launch("image/*") }
                        SlideChip("+ Table", false) { viewModel.addTable(3, 3) }
                        SlideChip("+ Slide", false) { viewModel.addSlide("Title + Content") }
                        SlideChip("+ 2-Col Slide", false) { viewModel.addSlide("Two Column") }
                        SlideChip("+ Blank Slide", false) { viewModel.addSlide("Blank") }
                    }
                    1 -> Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            SlideChip("Edit Text", false) { if (selectedEl is SlideElement.ShapeElement) showTextEditor = true }
                            SlideChip("←", false) { viewModel.moveSelectedElement(-5.0, 0.0) }
                            SlideChip("↑", false) { viewModel.moveSelectedElement(0.0, -5.0) }
                            SlideChip("↓", false) { viewModel.moveSelectedElement(0.0, 5.0) }
                            SlideChip("→", false) { viewModel.moveSelectedElement(5.0, 0.0) }
                            SlideChip("Front", false) { viewModel.bringSelectedToFront() }
                            SlideChip("Back", false) { viewModel.sendSelectedToBack() }
                            SlideChip("W +20", false) { viewModel.resizeSelectedElement(20.0, 0.0) }
                            SlideChip("W -20", false) { viewModel.resizeSelectedElement(-20.0, 0.0) }
                            SlideChip("H +20", false) { viewModel.resizeSelectedElement(0.0, 20.0) }
                            SlideChip("H -20", false) { viewModel.resizeSelectedElement(0.0, -20.0) }
                            SlideChip("Delete", false) { viewModel.deleteSelectedElement() }
                        }
                        if (selectedEl is SlideElement.ShapeElement) {
                            Spacer(Modifier.height(6.dp))
                            ColorPaletteRow(selectedColorArgb = selectedEl.fillColorArgb) { argb ->
                                viewModel.updateSelectedShapeFill(argb)
                            }
                        }
                    }
                    2 -> Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            SlideChip("Duplicate", false) { viewModel.duplicateActiveSlide() }
                            SlideChip("Del Slide", false) { viewModel.deleteActiveSlide() }
                            SlideChip("Notes", false) { showNotesDialog = true }
                            for (t in SlideTransitionKind.entries) {
                                SlideChip(t.label, slide.transition.kind == t) {
                                    viewModel.updateSlideTransition(slide.transition.copy(kind = t))
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        ColorPaletteRow(
                            selectedColorArgb = (slide.background as? SlideBackgroundSpec.Solid)?.colorArgb
                        ) { argb ->
                            viewModel.updateSlideBackground(SlideBackgroundSpec.Solid(argb))
                        }
                    }
                }
            }
        }
    }

    if (showSlideSorter) {
        ModalBottomSheet(
            onDismissRequest = { showSlideSorter = false },
            containerColor = LiberationColors.SlateSurface
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Slides (${deck.slides.size})", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    TextButton(onClick = {
                        viewModel.addSlide("Title + Content")
                        showSlideSorter = false
                    }) {
                        Text("+ Add Slide", color = LiberationColors.PresenterAccent)
                    }
                }
                Spacer(Modifier.height(10.dp))
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.heightIn(max = 360.dp)
                ) {
                    itemsIndexed(deck.slides) { idx, s ->
                        val active = idx == deck.activeSlideIndex
                        val firstTitle = s.elements.filterIsInstance<SlideElement.ShapeElement>()
                            .firstOrNull { it.fullText().isNotBlank() }?.fullText()?.take(28).orEmpty()
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) Color(0xFF7C2D12) else Color(0xFF1E293B))
                                .border(
                                    1.5.dp,
                                    if (active) LiberationColors.PresenterAccent else Color(0xFF334155),
                                    RoundedCornerShape(10.dp)
                                )
                                .clickable {
                                    viewportState.resetToFit(viewportState.fitMode)
                                    viewModel.selectSlide(idx)
                                    showSlideSorter = false
                                }
                                .padding(10.dp)
                        ) {
                            Text("Slide ${idx + 1}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            if (firstTitle.isNotEmpty()) {
                                Spacer(Modifier.height(4.dp))
                                Text(firstTitle, color = Color(0xFFCBD5E1), fontSize = 10.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    if (showSlideSetup) {
        PageSetupDialog(
            initialSetup = deck.slideSetup,
            allowSlidePresets = true,
            onDismiss = { showSlideSetup = false },
            onApply = {
                viewModel.updateSlideSetup(it)
                showSlideSetup = false
            }
        )
    }

    if (showTextEditor && selectedEl is SlideElement.ShapeElement) {
        var text by remember(selectedEl.id) { mutableStateOf(selectedEl.fullText()) }
        AlertDialog(
            onDismissRequest = { showTextEditor = false },
            title = { Text("Edit Shape Text") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.updateSelectedShapeText(text)
                    showTextEditor = false
                }) { Text("Save") }
            },
            dismissButton = { OutlinedButton(onClick = { showTextEditor = false }) { Text("Cancel") } }
        )
    }

    if (showNotesDialog) {
        var notes by remember(deck.activeSlideIndex) { mutableStateOf(slide.speakerNotes) }
        AlertDialog(
            onDismissRequest = { showNotesDialog = false },
            title = { Text("Speaker Notes (Slide ${deck.activeSlideIndex + 1})") },
            text = {
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    minLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.updateSpeakerNotes(notes)
                    showNotesDialog = false
                }) { Text("Save") }
            },
            dismissButton = { OutlinedButton(onClick = { showNotesDialog = false }) { Text("Cancel") } }
        )
    }

    if (showShapesDialog) {
        AlertDialog(
            onDismissRequest = { showShapesDialog = false },
            title = { Text("Insert Vector Shape") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (rowKinds in ShapeKind.entries.chunked(3)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (k in rowKinds) {
                                FilterChip(
                                    selected = false,
                                    onClick = {
                                        viewModel.addShape(k)
                                        showShapesDialog = false
                                    },
                                    label = { Text(k.label, fontSize = 11.sp) }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showShapesDialog = false }) { Text("Close") } }
        )
    }
}

@Composable
private fun SlideChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) Color(0xFF7C2D12) else Color(0xFF1E293B))
            .border(1.dp, if (selected) LiberationColors.PresenterAccent else Color(0xFF334155), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(label, color = Color.White, fontSize = 12.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
    }
}
