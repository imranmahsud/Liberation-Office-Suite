package com.liberation.office.presenter

import android.app.Activity
import android.content.res.Configuration
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.liberation.office.core.*
import kotlinx.coroutines.launch
import kotlin.math.abs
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
    val slideTextCache = remember(slide) { SlideTextLayoutCache() }

    var isEditMode by remember { mutableStateOf(false) }
    var textSelection by remember { mutableStateOf<SlideTextSelection?>(null) }
    LaunchedEffect(slide.id) { textSelection = null }
    var isToolsExpanded by remember { mutableStateOf(false) }
    var isChromeHidden by remember { mutableStateOf(false) }
    var showFileName by remember { mutableStateOf(false) }
    var isRibbonExpanded by remember { mutableStateOf(true) }
    var showSlideSorter by remember { mutableStateOf(false) }
    var showSlideSetup by remember { mutableStateOf(false) }
    var showFileMenu by remember { mutableStateOf(false) }
    var showTextEditor by remember { mutableStateOf(false) }
    var showNotesDialog by remember { mutableStateOf(false) }
    var showShapesDialog by remember { mutableStateOf(false) }
    var aiDialogTitle by remember { mutableStateOf<String?>(null) }
    var aiDialogText by remember { mutableStateOf("") }
    var pendingTranslateText by remember { mutableStateOf<String?>(null) }
    val aiScope = rememberCoroutineScope()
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

    LaunchedEffect(isLandscape) {
        if (!isLandscape) showFileName = false
    }

    val openFilePicker: () -> Unit = {
        openLauncher.launch(SupportedFormats.presenterPickerMimes)
    }

    val fileMenuContent: @Composable () -> Unit = {
        PresenterFileDropdownMenu(
            expanded = showFileMenu,
            onDismiss = { showFileMenu = false },
            slideCount = deck.slides.size,
            onNewDeck = {
                isEditMode = true
                viewModel.newBlankDeck()
            },
            onOpen = openFilePicker,
            onSave = { viewModel.saveInPlaceOrInternal(context) },
            onSaveAsPptx = { saveAsPptxLauncher.launch(deck.title.substringBeforeLast('.') + ".pptx") },
            onSaveAsPpt = { saveAsPptLauncher.launch(deck.title.substringBeforeLast('.') + ".ppt") },
            onExportPdf = {
                val pdf = viewModel.exportPdfBytes()
                val name = deck.title.substringBeforeLast('.') + ".pdf"
                DocumentIoManager.shareFile(context, name, "application/pdf", pdf)
            },
            onShowSlideSorter = { showSlideSorter = true },
            onShowSlideSetup = { showSlideSetup = true },
            onAiSummarize = {
                val plain = viewModel.extractPlainText()
                if (plain.isBlank()) {
                    viewModel.statusMessage = "Nothing to summarize"
                } else {
                    aiDialogTitle = "Presentation Summary"
                    aiDialogText = AiService.formatSummary(AiService.summarize(plain))
                }
            },
            onTranslate = {
                val plain = viewModel.extractPlainText()
                if (plain.isBlank()) {
                    viewModel.statusMessage = "Nothing to translate"
                } else {
                    pendingTranslateText = plain
                }
            },
            onBookmark = {
                BookmarksRepository.add(
                    context,
                    BookmarkEntry(
                        uriString = "",
                        displayName = deck.title + " - Bookmark",
                        type = SuiteDocumentType.PRESENTER,
                        extension = ".pptx"
                    )
                )
                viewModel.statusMessage = "Bookmark added"
            },
            onClearRecent = {
                RecentFilesRepository.clear(context)
                viewModel.statusMessage = "Recent files cleared"
            },
            onSpeakerNotes = { showNotesDialog = true }
        )
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(LiberationColors.SlateBg)
    ) {
        if (isLandscape && !isChromeHidden) {
            PresenterLandscapeLeftRail(
                slidePill = "${deck.activeSlideIndex + 1}/${deck.slides.size}",
                showFileName = showFileName,
                isEditMode = isEditMode,
                canUndo = viewModel.canUndo,
                canRedo = viewModel.canRedo,
                fitMode = viewportState.fitMode,
                doubleTapMode = viewportState.doubleTapMode,
                zoomPercent = (viewportState.userZoomMultiplier * 100).roundToInt(),
                showResetZoom = abs(viewportState.userZoomMultiplier - 1f) > 0.05f,
                autoRotateEnabled = autoRotate,
                nightCanvas = nightCanvas,
                onBackToHub = { showFileName = false; onBackToHub() },
                onToggleFileName = { showFileName = !showFileName },
                onOpenSlideSorter = { showFileName = false; showSlideSorter = true },
                onStartSlideshow = { showFileName = false; viewModel.isSlideshowActive = true },
                onOpenFileMenu = { showFileName = false; showFileMenu = true },
                fileMenuContent = fileMenuContent,
                onToggleEdit = {
                    showFileName = false
                    isEditMode = !isEditMode
                    if (!isEditMode) viewModel.selectedElementId = null else isRibbonExpanded = true
                },
                onUndo = { showFileName = false; viewModel.undo() },
                onRedo = { showFileName = false; viewModel.redo() },
                onToggleFit = {
                    showFileName = false
                    val next = if (viewportState.fitMode == ViewportFitMode.FIT_PAGE) {
                        ViewportFitMode.FIT_WIDTH
                    } else ViewportFitMode.FIT_PAGE
                    viewportState.resetToFit(next)
                },
                onToggleDoubleTapMode = { showFileName = false; viewportState.toggleDoubleTapMode() },
                onResetZoom = { showFileName = false; viewportState.resetToFit(viewportState.fitMode) },
                onOpenSlideSetup = { showFileName = false; showSlideSetup = true },
                onToggleAutoRotate = { showFileName = false; AutoRotateController.toggleAutoRotate(activity) },
                onFlipOrientation = { showFileName = false; AutoRotateController.flipLockedOrientation(activity) },
                onToggleNight = { showFileName = false; NightCanvasController.toggle() },
                onFullscreen = {
                    showFileName = false
                    isChromeHidden = true
                    isToolsExpanded = false
                },
                onDismissFileName = { showFileName = false }
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        ) {
            if (!isLandscape && !isChromeHidden) {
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
                                fileMenuContent()
                            }
                        }
                    }
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .pointerInput(showFileName) {
                        if (showFileName) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                showFileName = false
                            }
                        }
                    }
                    .then(
                        when {
                            isLandscape && isChromeHidden -> Modifier.windowInsetsPadding(
                                WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
                            )
                            isLandscape -> Modifier.windowInsetsPadding(
                                WindowInsets.safeDrawing.only(WindowInsetsSides.End)
                            )
                            !isEditMode || !isRibbonExpanded || isChromeHidden -> Modifier.windowInsetsPadding(
                                WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
                            )
                            else -> Modifier.windowInsetsPadding(
                                WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
                            )
                        }
                    )
            ) {
                FixedPageViewportContainer(
                    pageSetup = deck.slideSetup,
                    state = viewportState,
                    showRuler = false,
                    disableFlick = (isEditMode && viewModel.selectedElementId != null) || textSelection != null,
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
                        },
                        textSelection = textSelection,
                        textLayoutCache = slideTextCache,
                        onStartTextSelection = { sel ->
                            textSelection = sel
                        },
                        onDragTextSelection = { sel ->
                            val next = sel.ordered()
                            textSelection = next.takeIf { !it.isEmpty() }
                        }
                    )

                    textSelection?.let { sel ->
                        val copied = slideTextCache.textForSelection(sel)
                        if (copied.isNotEmpty()) {
                            SelectionActionBar(
                                text = copied,
                                accentColor = LiberationColors.PresenterAccent,
                                onCopied = {
                                    textSelection = null
                                    viewModel.statusMessage = "Copied"
                                },
                                onDismiss = { textSelection = null },
                                modifier = Modifier.align(Alignment.TopCenter)
                            )
                        }
                    }
                }

                if (isChromeHidden) {
                    FloatingRestoreChromePill(
                        pillText = slidePillLabel,
                        accentColor = LiberationColors.PresenterAccent,
                        onRestore = { isChromeHidden = false },
                        modifier = Modifier.align(Alignment.TopEnd)
                    )
                }

                if (showFileName) {
                    Surface(
                        color = Color(0xEE0F172A),
                        shape = RoundedCornerShape(8.dp),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            LiberationColors.PresenterAccent.copy(alpha = 0.7f)
                        ),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp)
                            .clickable { showFileName = false }
                    ) {
                        Text(
                            text = deck.title + if (viewModel.isDirty) " *" else "",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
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
                        .pointerInput(showFileName) {
                            if (showFileName) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                    showFileName = false
                                }
                            }
                        }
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

    aiDialogTitle?.let { title ->
        AiResultDialog(title = title, result = aiDialogText, onDismiss = { aiDialogTitle = null })
    }

    pendingTranslateText?.let { plain ->
        TranslateLanguagePickerDialog(
            onPick = { target ->
                pendingTranslateText = null
                viewModel.statusMessage = "Translating..."
                aiScope.launch {
                    try {
                        val translated = AiService.translate(plain, target.code)
                        aiDialogTitle = "Translated to ${target.label}"
                        aiDialogText = AiService.formatTranslation(translated)
                    } catch (e: Throwable) {
                        aiDialogTitle = "Translate Failed"
                        aiDialogText = e.message ?: "Could not translate. Check that Google Play Services is available and try again."
                    }
                    viewModel.statusMessage = ""
                }
            },
            onDismiss = { pendingTranslateText = null }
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
private fun PresenterFileDropdownMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    slideCount: Int,
    onNewDeck: () -> Unit,
    onOpen: () -> Unit,
    onSave: () -> Unit,
    onSaveAsPptx: () -> Unit,
    onSaveAsPpt: () -> Unit,
    onExportPdf: () -> Unit,
    onShowSlideSorter: () -> Unit,
    onShowSlideSetup: () -> Unit,
    onAiSummarize: () -> Unit,
    onTranslate: () -> Unit,
    onBookmark: () -> Unit,
    onClearRecent: () -> Unit,
    onSpeakerNotes: () -> Unit
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(text = { Text("New A4 Landscape Deck") }, onClick = { onDismiss(); onNewDeck() })
        DropdownMenuItem(text = { Text("Open (.pptx / .ppt / .pps / .odp)") }, onClick = { onDismiss(); onOpen() })
        DropdownMenuItem(text = { Text("Save") }, onClick = { onDismiss(); onSave() })
        DropdownMenuItem(text = { Text("Save As .pptx") }, onClick = { onDismiss(); onSaveAsPptx() })
        DropdownMenuItem(text = { Text("Save As .ppt (Legacy Binary)") }, onClick = { onDismiss(); onSaveAsPpt() })
        DropdownMenuItem(text = { Text("Export A4 Landscape PDF") }, onClick = { onDismiss(); onExportPdf() })
        DropdownMenuItem(text = { Text("Slide Sorter ($slideCount slides)") }, onClick = { onDismiss(); onShowSlideSorter() })
        DropdownMenuItem(text = { Text("Slide Setup (A4 Landscape / 16:9)") }, onClick = { onDismiss(); onShowSlideSetup() })
        DropdownMenuItem(text = { Text("AI Summarize") }, onClick = { onDismiss(); onAiSummarize() })
        DropdownMenuItem(text = { Text("Translate") }, onClick = { onDismiss(); onTranslate() })
        DropdownMenuItem(text = { Text("Bookmark") }, onClick = { onDismiss(); onBookmark() })
        DropdownMenuItem(text = { Text("Clear Recent") }, onClick = { onDismiss(); onClearRecent() })
        DropdownMenuItem(text = { Text("Speaker Notes") }, onClick = { onDismiss(); onSpeakerNotes() })
    }
}

@Composable
private fun PresenterLandscapeLeftRail(
    slidePill: String,
    showFileName: Boolean,
    isEditMode: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    fitMode: ViewportFitMode,
    doubleTapMode: DoubleTapZoomMode,
    zoomPercent: Int,
    showResetZoom: Boolean,
    autoRotateEnabled: Boolean,
    nightCanvas: Boolean,
    onBackToHub: () -> Unit,
    onToggleFileName: () -> Unit,
    onOpenSlideSorter: () -> Unit,
    onStartSlideshow: () -> Unit,
    onOpenFileMenu: () -> Unit,
    fileMenuContent: @Composable () -> Unit,
    onToggleEdit: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onToggleFit: () -> Unit,
    onToggleDoubleTapMode: () -> Unit,
    onResetZoom: () -> Unit,
    onOpenSlideSetup: () -> Unit,
    onToggleAutoRotate: () -> Unit,
    onFlipOrientation: () -> Unit,
    onToggleNight: () -> Unit,
    onFullscreen: () -> Unit,
    onDismissFileName: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxHeight()
            .background(LiberationColors.SlateSurface)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical))
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = onDismissFileName
            )
    ) {
        Column(
            modifier = Modifier
                .width(58.dp)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 6.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            RailIconButton(
                icon = Icons.Default.GridView,
                label = "Hub",
                tint = LiberationColors.PresenterAccent,
                selected = false,
                onClick = onBackToHub
            )
            RailIconButton(
                icon = Icons.Default.Description,
                label = "Name",
                tint = if (showFileName) LiberationColors.PresenterAccent else Color(0xFFCBD5E1),
                selected = showFileName,
                onClick = onToggleFileName
            )
            RailBadgeButton(
                text = slidePill,
                selected = false,
                accentColor = LiberationColors.PresenterAccent,
                onClick = onOpenSlideSorter
            )
            RailIconButton(
                icon = Icons.Default.PlayArrow,
                label = "Play",
                tint = LiberationColors.PresenterAccent,
                selected = false,
                onClick = onStartSlideshow
            )
            Box {
                RailIconButton(
                    icon = Icons.Default.MoreVert,
                    label = "File",
                    tint = Color(0xFFCBD5E1),
                    selected = false,
                    onClick = onOpenFileMenu
                )
                fileMenuContent()
            }
            RailIconButton(
                icon = Icons.Default.Edit,
                label = if (isEditMode) "Edit*" else "Edit",
                tint = if (isEditMode) LiberationColors.PresenterAccent else Color(0xFFCBD5E1),
                selected = isEditMode,
                onClick = onToggleEdit
            )
            if (isEditMode) {
                RailIconButton(
                    icon = Icons.AutoMirrored.Filled.Undo,
                    label = "Undo",
                    tint = if (canUndo) Color.White else Color(0xFF475569),
                    selected = false,
                    enabled = canUndo,
                    onClick = onUndo
                )
                RailIconButton(
                    icon = Icons.AutoMirrored.Filled.Redo,
                    label = "Redo",
                    tint = if (canRedo) Color.White else Color(0xFF475569),
                    selected = false,
                    enabled = canRedo,
                    onClick = onRedo
                )
            }
            RailIconButton(
                icon = Icons.Default.AspectRatio,
                label = if (fitMode == ViewportFitMode.FIT_WIDTH) "Fit W" else "Fit P",
                tint = if (fitMode == ViewportFitMode.FIT_WIDTH) LiberationColors.PresenterAccent else Color(0xFFCBD5E1),
                selected = fitMode == ViewportFitMode.FIT_WIDTH,
                onClick = onToggleFit
            )
            RailBadgeButton(
                text = if (doubleTapMode == DoubleTapZoomMode.PREVIOUS_ZOOM) "2T:Prv" else "2T:Def",
                selected = doubleTapMode == DoubleTapZoomMode.PREVIOUS_ZOOM,
                accentColor = LiberationColors.PresenterAccent,
                onClick = onToggleDoubleTapMode
            )
            if (showResetZoom) {
                RailBadgeButton(
                    text = "100%",
                    selected = false,
                    accentColor = LiberationColors.PresenterAccent,
                    onClick = onResetZoom
                )
            }
            RailBadgeButton(
                text = "${zoomPercent}%",
                selected = false,
                accentColor = LiberationColors.PresenterAccent,
                onClick = onOpenSlideSetup
            )
            RailIconButton(
                icon = if (autoRotateEnabled) Icons.Default.ScreenRotation else Icons.Default.ScreenLockRotation,
                label = if (autoRotateEnabled) "Auto" else "Lock",
                tint = if (autoRotateEnabled) Color(0xFF38BDF8) else Color(0xFFFBBF24),
                selected = false,
                onClick = onToggleAutoRotate
            )
            if (!autoRotateEnabled) {
                RailIconButton(
                    icon = Icons.Default.StayCurrentPortrait,
                    label = "Flip",
                    tint = Color(0xFF93C5FD),
                    selected = false,
                    onClick = onFlipOrientation
                )
            }
            RailIconButton(
                icon = Icons.Default.DarkMode,
                label = "Night",
                tint = if (nightCanvas) LiberationColors.PresenterAccent else Color(0xFFCBD5E1),
                selected = nightCanvas,
                onClick = onToggleNight
            )
            RailIconButton(
                icon = Icons.Default.Fullscreen,
                label = "Full",
                tint = Color(0xFF94A3B8),
                selected = false,
                onClick = onFullscreen
            )
        }
        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(Color(0xFF1E293B))
        )
    }
}

@Composable
private fun RailIconButton(
    icon: ImageVector,
    label: String,
    tint: Color,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) LiberationColors.PresenterAccent.copy(alpha = 0.22f) else Color(0xFF1E293B))
            .border(
                1.dp,
                if (selected) LiberationColors.PresenterAccent else Color(0xFF334155),
                RoundedCornerShape(8.dp)
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 5.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(17.dp))
        Spacer(Modifier.height(2.dp))
        Text(label, color = if (enabled) Color.White else Color(0xFF64748B), fontSize = 9.sp, maxLines = 1)
    }
}

@Composable
private fun RailBadgeButton(
    text: String,
    selected: Boolean,
    accentColor: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) accentColor.copy(alpha = 0.22f) else Color(0xFF1E293B))
            .border(1.dp, if (selected) accentColor else Color(0xFF334155), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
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
