package com.liberation.office.worder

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.liberation.office.core.*
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorderScreen(
    viewModel: WorderViewModel,
    onBackToHub: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as Activity
    val autoRotate by AutoRotateController.autoRotateEnabled.collectAsState()
    val nightCanvas by NightCanvasController.nightCanvasEnabled.collectAsState()
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val viewportState = rememberFixedPageViewportState(ViewportFitMode.FIT_PAGE)

    val doc = viewModel.document
    val pages = remember(doc) { PaginationEngine.paginate(doc) }
    val outlineItems = remember(doc, pages) { PaginationEngine.extractOutline(doc, pages) }
    val activePara = viewModel.currentParagraph()
    val activeRun = activePara?.runs?.firstOrNull() ?: viewModel.activeStyle

    var isEditMode by remember { mutableStateOf(false) }
    var isToolsExpanded by remember { mutableStateOf(false) }
    var isChromeHidden by remember { mutableStateOf(false) }
    var isRibbonExpanded by remember { mutableStateOf(true) }
    var currentPageIndex by remember { mutableIntStateOf(0) }
    var textSelection by remember { mutableStateOf<WordTextSelection?>(null) }
    LaunchedEffect(doc.title) { currentPageIndex = 0; textSelection = null }
    LaunchedEffect(currentPageIndex) { textSelection = null }

    var showPageJumpDialog by remember { mutableStateOf(false) }
    var twoPageSpread by remember { mutableStateOf(false) }
    var showPageSetup by remember { mutableStateOf(false) }
    var showFileMenu by remember { mutableStateOf(false) }
    var showFindDialog by remember { mutableStateOf(false) }
    var showTableDialog by remember { mutableStateOf(false) }
    var showHeaderFooterDialog by remember { mutableStateOf(false) }
    var showStatsDialog by remember { mutableStateOf(false) }
    var showOutlineSheet by remember { mutableStateOf(false) }
    var aiDialogTitle by remember { mutableStateOf<String?>(null) }
    var aiDialogText by remember { mutableStateOf("") }
    var pendingTranslateText by remember { mutableStateOf<String?>(null) }
    val aiScope = rememberCoroutineScope()
    var activeRibbonTab by remember { mutableIntStateOf(0) }

    val paraText = activePara?.fullText().orEmpty()
    var imeField by remember(viewModel.caret.blockIndex, paraText) {
        mutableStateOf(TextFieldValue(paraText, TextRange(viewModel.caret.charOffset.coerceIn(0, paraText.length))))
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            try {
                val bytes = DocumentIoManager.readBytes(context, uri)
                val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                val wPx = opts.outWidth.coerceAtLeast(100)
                val hPx = opts.outHeight.coerceAtLeast(100)
                val wPt = 240.0
                val hPt = wPt * (hPx.toDouble() / wPx.toDouble())
                val mime = context.contentResolver.getType(uri) ?: "image/png"
                viewModel.insertImage(bytes, mime, wPt, hPt)
            } catch (_: Throwable) {
            }
        }
    }

    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.loadFromUri(context, uri)
    }
    val saveAsDocxLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
    ) { uri -> if (uri != null) viewModel.saveInPlaceOrInternal(context, uri, "docx") }
    val saveAsDocLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/msword")
    ) { uri -> if (uri != null) viewModel.saveInPlaceOrInternal(context, uri, "doc") }

    val pagePillLabel = "P ${(currentPageIndex + 1).coerceAtMost(pages.size)}/${pages.size} ▾"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LiberationColors.SlateBg)
    ) {
        if (!isChromeHidden) {
            CollapsibleTopChrome(
                title = doc.title + if (viewModel.isDirty) " *" else "",
                accentColor = LiberationColors.WorderAccent,
                pillText = pagePillLabel,
                isToolsExpanded = isToolsExpanded,
                onBackToHub = onBackToHub,
                onPillClick = { showPageJumpDialog = true },
                onToggleTools = { isToolsExpanded = !isToolsExpanded },
                onCollapseToFullscreen = {
                    isChromeHidden = true
                    isToolsExpanded = false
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
                            accentColor = LiberationColors.WorderAccent
                        ) {
                            isEditMode = !isEditMode
                            if (isEditMode) isRibbonExpanded = true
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
                            accentColor = LiberationColors.WorderAccent
                        ) {
                            val next = if (viewportState.fitMode == ViewportFitMode.FIT_PAGE) {
                                ViewportFitMode.FIT_WIDTH
                            } else ViewportFitMode.FIT_PAGE
                            viewportState.resetToFit(next)
                        }
                        ChromeToolChip(
                            label = viewportState.doubleTapMode.chipLabel,
                            selected = viewportState.doubleTapMode == DoubleTapZoomMode.PREVIOUS_ZOOM,
                            accentColor = LiberationColors.WorderAccent
                        ) {
                            viewportState.toggleDoubleTapMode()
                        }
                        if (viewportState.userZoomMultiplier > 1.05f) {
                            ChromeToolChip(
                                label = "Reset 100%",
                                selected = false,
                                accentColor = LiberationColors.WorderAccent
                            ) {
                                viewportState.resetToFit(viewportState.fitMode)
                            }
                        }
                        ChromeToolChip(
                            label = "2-Page",
                            selected = twoPageSpread,
                            accentColor = LiberationColors.WorderAccent
                        ) {
                            twoPageSpread = !twoPageSpread
                            viewportState.resetToFit(if (twoPageSpread) ViewportFitMode.TWO_PAGE_SPREAD else ViewportFitMode.FIT_PAGE)
                        }
                        ChromeToolChip(
                            label = if (nightCanvas) "Night: ON" else "Night",
                            selected = nightCanvas,
                            accentColor = LiberationColors.WorderAccent
                        ) {
                            NightCanvasController.toggle()
                        }
                        ChromeToolChip(
                            label = if (outlineItems.isEmpty()) "Outline" else "Outline (${outlineItems.size})",
                            selected = showOutlineSheet,
                            accentColor = LiberationColors.WorderAccent
                        ) {
                            showOutlineSheet = true
                        }
                        PageFormatBadge(
                            pageSetup = doc.pageSetup,
                            zoomPercent = (viewportState.userZoomMultiplier * 100).roundToInt(),
                            onClick = { showPageSetup = true }
                        )
                        UndoRedoButtons(
                            canUndo = viewModel.canUndo,
                            canRedo = viewModel.canRedo,
                            onUndo = { viewModel.undo() },
                            onRedo = { viewModel.redo() }
                        )
                        Box {
                            ChromeToolChip(label = "File ▾", selected = showFileMenu, accentColor = LiberationColors.WorderAccent) {
                                showFileMenu = true
                            }
                            DropdownMenu(expanded = showFileMenu, onDismissRequest = { showFileMenu = false }) {
                                DropdownMenuItem(text = { Text("New A4 Portrait Document") }, onClick = {
                                    showFileMenu = false; viewModel.newBlankDocument()
                                })
                                DropdownMenuItem(text = { Text("Open (.docx / .doc / .rtf / .odt / .txt / .html / .md)") }, onClick = {
                                    showFileMenu = false; openLauncher.launch(SupportedFormats.worderPickerMimes)
                                })
                                DropdownMenuItem(text = { Text("Save") }, onClick = {
                                    showFileMenu = false; viewModel.saveInPlaceOrInternal(context)
                                })
                                DropdownMenuItem(text = { Text("Save As .docx") }, onClick = {
                                    showFileMenu = false; saveAsDocxLauncher.launch(doc.title.substringBeforeLast('.') + ".docx")
                                })
                                DropdownMenuItem(text = { Text("Save As .doc") }, onClick = {
                                    showFileMenu = false; saveAsDocLauncher.launch(doc.title.substringBeforeLast('.') + ".doc")
                                })
                                DropdownMenuItem(text = { Text("Export A4 Vector PDF") }, onClick = {
                                    showFileMenu = false
                                    val pdf = viewModel.exportPdfBytes()
                                    val name = doc.title.substringBeforeLast('.') + ".pdf"
                                    DocumentIoManager.shareFile(context, name, "application/pdf", pdf)
                                })
                                DropdownMenuItem(text = { Text("Page Setup (A4 / Margins)") }, onClick = {
                                    showFileMenu = false; showPageSetup = true
                                })
                                DropdownMenuItem(text = { Text("AI Summarize") }, onClick = {
                                    showFileMenu = false
                                    val plain = viewModel.extractPlainText()
                                    if (plain.isBlank()) {
                                        viewModel.statusMessage = "Nothing to summarize"
                                    } else {
                                        aiDialogTitle = "Document Summary"
                                        aiDialogText = AiService.formatSummary(AiService.summarize(plain))
                                    }
                                })
                                DropdownMenuItem(text = { Text("Translate") }, onClick = {
                                    showFileMenu = false
                                    val plain = viewModel.extractPlainText()
                                    if (plain.isBlank()) {
                                        viewModel.statusMessage = "Nothing to translate"
                                    } else {
                                        pendingTranslateText = plain
                                    }
                                })
                                DropdownMenuItem(text = { Text("Bookmark") }, onClick = {
                                    showFileMenu = false
                                    BookmarksRepository.add(context, BookmarkEntry(
                                        uriString = "",
                                        displayName = doc.title + " - Bookmark",
                                        type = SuiteDocumentType.WORDER,
                                        extension = ".docx"
                                    ))
                                    viewModel.statusMessage = "Bookmark added"
                                })
                                DropdownMenuItem(text = { Text("Clear Recent") }, onClick = {
                                    RecentFilesRepository.clear(context)
                                    showFileMenu = false
                                    viewModel.statusMessage = "Recent files cleared"
                                })
                                DropdownMenuItem(text = { Text("Headers & Footers") }, onClick = {
                                    showFileMenu = false; showHeaderFooterDialog = true
                                })
                                DropdownMenuItem(text = { Text("Find & Replace") }, onClick = {
                                    showFileMenu = false; showFindDialog = true
                                })
                                DropdownMenuItem(text = { Text("Word & Page Count") }, onClick = {
                                    showFileMenu = false; showStatsDialog = true
                                })
                                DropdownMenuItem(text = { Text("Outline / Headings") }, onClick = {
                                    showFileMenu = false; showOutlineSheet = true
                                })
                            }
                        }
                    }
                }
            )
        }

        if (isEditMode && !isChromeHidden) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF0F172A))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "¶${viewModel.caret.blockIndex + 1}",
                    color = LiberationColors.WorderAccent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.width(6.dp))
                BasicTextField(
                    value = imeField,
                    onValueChange = { next ->
                        imeField = next
                        viewModel.updateActiveParagraphText(next.text, next.selection.start)
                    },
                    textStyle = TextStyle(color = Color.White, fontSize = 12.sp),
                    cursorBrush = SolidColor(LiberationColors.WorderAccent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                    keyboardActions = KeyboardActions(onDone = { viewModel.insertNewParagraphAtCaret() }),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF1E293B))
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                )
                IconButton(
                    onClick = { viewModel.insertNewParagraphAtCaret() },
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(Icons.Default.KeyboardReturn, contentDescription = "New Paragraph", tint = LiberationColors.WorderAccent, modifier = Modifier.size(16.dp))
                }
                IconButton(
                    onClick = { isRibbonExpanded = !isRibbonExpanded },
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = if (isRibbonExpanded) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp,
                        contentDescription = "Toggle Ribbon",
                        tint = Color(0xFFCBD5E1),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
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
                pageSetup = doc.pageSetup,
                state = viewportState,
                showRuler = isEditMode && !isChromeHidden,
                twoPageSpread = twoPageSpread,
                disableFlick = textSelection != null,
                nightCanvasMode = nightCanvas,
                onFlickPrevious = {
                    val step = if (twoPageSpread) 2 else 1
                    if (currentPageIndex > 0) {
                        viewportState.resetToFit(viewportState.fitMode)
                        currentPageIndex = (currentPageIndex - step).coerceAtLeast(0)
                    }
                },
                onFlickNext = {
                    val step = if (twoPageSpread) 2 else 1
                    if (currentPageIndex + step < pages.size) {
                        viewportState.resetToFit(viewportState.fitMode)
                        currentPageIndex = (currentPageIndex + step).coerceAtMost(pages.lastIndex)
                    }
                }
            ) { pxPerPt, panOffset, _ ->
                WordPageCanvas(
                    doc = doc,
                    pages = pages,
                    currentPageIndex = currentPageIndex,
                    caret = viewModel.caret,
                    showFormattingMarks = viewModel.showFormattingMarks,
                    twoPageSpread = twoPageSpread,
                    isEditMode = isEditMode,
                    pxPerPt = pxPerPt,
                    panOffset = panOffset,
                    onCaretTap = { viewModel.caret = it },
                    selection = textSelection,
                    onStartSelection = { block, s, e ->
                        textSelection = WordTextSelection(block, s, block, e)
                    },
                    onDragSelection = { ab, ac, fb, fc ->
                        val next = WordTextSelection(ab, ac, fb, fc).ordered()
                        textSelection = next.takeIf { !it.isEmpty() }
                    }
                )
            }

            textSelection?.let { sel ->
                val selectedText = wordSelectionText(doc, sel)
                if (selectedText.isNotEmpty()) {
                    SelectionActionBar(
                        text = selectedText,
                        accentColor = LiberationColors.WorderAccent,
                        onCopied = {
                            textSelection = null
                            viewModel.statusMessage = "Copied"
                        },
                        onDismiss = { textSelection = null },
                        modifier = Modifier.align(Alignment.TopCenter)
                    )
                }
            }

            if (isChromeHidden) {
                FloatingRestoreChromePill(
                    pillText = pagePillLabel,
                    accentColor = LiberationColors.WorderAccent,
                    onRestore = { isChromeHidden = false },
                    modifier = Modifier.align(Alignment.TopEnd)
                )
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
                    listOf("Font & Style", "Paragraph & Lists", "Insert & View").forEachIndexed { idx, label ->
                        Text(
                            text = label,
                            color = if (activeRibbonTab == idx) LiberationColors.WorderAccent else Color(0xFF94A3B8),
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
                    0 -> Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                        val sStart = imeField.selection.start
                        val sEnd = imeField.selection.end
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            WordChip("B", activeRun.bold) { viewModel.applyRunStyle(sStart, sEnd) { it.copy(bold = !it.bold) } }
                            WordChip("I", activeRun.italic) { viewModel.applyRunStyle(sStart, sEnd) { it.copy(italic = !it.italic) } }
                            WordChip("U", activeRun.underline) { viewModel.applyRunStyle(sStart, sEnd) { it.copy(underline = !it.underline) } }
                            WordChip("S", activeRun.strikethrough) { viewModel.applyRunStyle(sStart, sEnd) { it.copy(strikethrough = !it.strikethrough) } }
                            WordChip("x²", activeRun.superscript) { viewModel.applyRunStyle(sStart, sEnd) { it.copy(superscript = !it.superscript, subscript = false) } }
                            WordChip("x₂", activeRun.subscript) { viewModel.applyRunStyle(sStart, sEnd) { it.copy(subscript = !it.subscript, superscript = false) } }
                            WordChip("A+", false) { viewModel.applyRunStyle(sStart, sEnd) { it.copy(fontSizePt = (it.fontSizePt + 1f).coerceAtMost(48f)) } }
                            WordChip("A-", false) { viewModel.applyRunStyle(sStart, sEnd) { it.copy(fontSizePt = (it.fontSizePt - 1f).coerceAtLeast(8f)) } }
                            WordChip(activeRun.fontFamily, false) {
                                val nextIdx = (STANDARD_OFFICE_FONTS.indexOf(activeRun.fontFamily) + 1) % STANDARD_OFFICE_FONTS.size
                                val nextFont = STANDARD_OFFICE_FONTS[nextIdx]
                                viewModel.applyRunStyle(sStart, sEnd) { it.copy(fontFamily = nextFont) }
                            }
                            WordChip("Highlight", activeRun.highlightColorArgb != null) {
                                viewModel.applyRunStyle(sStart, sEnd) {
                                    it.copy(highlightColorArgb = if (it.highlightColorArgb == null) 0xFFFEF08A.toInt() else null)
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        ColorPaletteRow(selectedColorArgb = activeRun.colorArgb) { argb ->
                            viewModel.applyRunStyle(sStart, sEnd) { it.copy(colorArgb = argb) }
                        }
                    }
                    1 -> Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val align = activePara?.alignment ?: TextAlignMode.LEFT
                            WordChip("Left", align == TextAlignMode.LEFT) { viewModel.applyParagraphStyle { it.copy(alignment = TextAlignMode.LEFT) } }
                            WordChip("Center", align == TextAlignMode.CENTER) { viewModel.applyParagraphStyle { it.copy(alignment = TextAlignMode.CENTER) } }
                            WordChip("Right", align == TextAlignMode.RIGHT) { viewModel.applyParagraphStyle { it.copy(alignment = TextAlignMode.RIGHT) } }
                            WordChip("Justify", align == TextAlignMode.JUSTIFY) { viewModel.applyParagraphStyle { it.copy(alignment = TextAlignMode.JUSTIFY) } }
                            WordChip("• Bullets", activePara?.listKind == ListKind.BULLET) {
                                viewModel.applyParagraphStyle { it.copy(listKind = if (it.listKind == ListKind.BULLET) ListKind.NONE else ListKind.BULLET) }
                            }
                            WordChip("1. Numbered", activePara?.listKind == ListKind.DECIMAL) {
                                viewModel.applyParagraphStyle { it.copy(listKind = if (it.listKind == ListKind.DECIMAL) ListKind.NONE else ListKind.DECIMAL) }
                            }
                            WordChip("Indent+", false) {
                                viewModel.applyParagraphStyle { it.copy(leftIndentPt = (it.leftIndentPt + 18f).coerceAtMost(144f)) }
                            }
                            WordChip("Indent-", false) {
                                viewModel.applyParagraphStyle { it.copy(leftIndentPt = (it.leftIndentPt - 18f).coerceAtLeast(0f)) }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            for (preset in ParagraphStyleId.entries) {
                                WordChip(preset.label, activePara?.styleId == preset) {
                                    viewModel.applyHeadingPreset(preset)
                                }
                            }
                        }
                    }
                    2 -> Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        WordChip("+ Image", false) { imagePickerLauncher.launch("image/*") }
                        WordChip("Insert Table", false) { showTableDialog = true }
                        WordChip("Page Break", false) { viewModel.insertPageBreak() }
                        WordChip("Header/Footer", false) { showHeaderFooterDialog = true }
                        WordChip("¶ Marks", viewModel.showFormattingMarks) { viewModel.showFormattingMarks = !viewModel.showFormattingMarks }
                    }
                }
            }
        }
    }

    if (showPageSetup) {
        PageSetupDialog(
            initialSetup = doc.pageSetup,
            allowSlidePresets = false,
            onDismiss = { showPageSetup = false },
            onApply = {
                viewModel.updatePageSetup(it)
                showPageSetup = false
            }
        )
    }

    if (showTableDialog) {
        var rows by remember { mutableStateOf("3") }
        var cols by remember { mutableStateOf("3") }
        AlertDialog(
            onDismissRequest = { showTableDialog = false },
            title = { Text("Insert Table") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = rows, onValueChange = { rows = it }, label = { Text("Rows") })
                    OutlinedTextField(value = cols, onValueChange = { cols = it }, label = { Text("Columns") })
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.insertTable(rows.toIntOrNull() ?: 3, cols.toIntOrNull() ?: 3)
                    showTableDialog = false
                }) { Text("Insert") }
            },
            dismissButton = { OutlinedButton(onClick = { showTableDialog = false }) { Text("Cancel") } }
        )
    }

    if (showHeaderFooterDialog) {
        var hdr by remember { mutableStateOf(doc.headerFooter.headerText) }
        var ftr by remember { mutableStateOf(doc.headerFooter.footerText) }
        var pageNums by remember { mutableStateOf(doc.headerFooter.showPageNumbers) }
        AlertDialog(
            onDismissRequest = { showHeaderFooterDialog = false },
            title = { Text("Headers & Footers") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = hdr, onValueChange = { hdr = it }, label = { Text("Header Text") })
                    OutlinedTextField(value = ftr, onValueChange = { ftr = it }, label = { Text("Footer Text") })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = pageNums, onCheckedChange = { pageNums = it })
                        Text("Show Page Numbers")
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.updateHeaderFooter(HeaderFooterSpec(hdr, ftr, pageNums))
                    showHeaderFooterDialog = false
                }) { Text("Apply") }
            },
            dismissButton = { OutlinedButton(onClick = { showHeaderFooterDialog = false }) { Text("Cancel") } }
        )
    }

    if (showFindDialog) {
        var findText by remember { mutableStateOf("") }
        var replaceText by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showFindDialog = false },
            title = { Text("Find & Replace") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = findText, onValueChange = { findText = it }, label = { Text("Find") })
                    OutlinedTextField(value = replaceText, onValueChange = { replaceText = it }, label = { Text("Replace with") })
                }
            },
            confirmButton = {
                Button(onClick = {
                    val c = viewModel.findAndReplace(findText, replaceText)
                    viewModel.statusMessage = "Replaced $c paragraph(s)"
                    showFindDialog = false
                }) { Text("Replace All") }
            },
            dismissButton = { OutlinedButton(onClick = { showFindDialog = false }) { Text("Cancel") } }
        )
    }

    if (showPageJumpDialog) {
        var jumpPage by remember { mutableFloatStateOf((currentPageIndex + 1).toFloat()) }
        AlertDialog(
            onDismissRequest = { showPageJumpDialog = false },
            title = { Text("Go to Page (1 – ${pages.size})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Page ${jumpPage.roundToInt()} of ${pages.size}", fontWeight = FontWeight.Bold)
                    if (pages.size > 1) {
                        Slider(
                            value = jumpPage,
                            onValueChange = { jumpPage = it },
                            valueRange = 1f..pages.size.toFloat(),
                            steps = (pages.size - 2).coerceAtLeast(0)
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    currentPageIndex = (jumpPage.roundToInt() - 1).coerceIn(0, (pages.size - 1).coerceAtLeast(0))
                    viewportState.resetToFit(viewportState.fitMode)
                    showPageJumpDialog = false
                }) { Text("Go") }
            },
            dismissButton = { OutlinedButton(onClick = { showPageJumpDialog = false }) { Text("Cancel") } }
        )
    }

    if (showStatsDialog) {
        AlertDialog(
            onDismissRequest = { showStatsDialog = false },
            title = { Text("Document Statistics") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Pages: ${pages.size}")
                    Text("Words: ${doc.wordCount()}")
                    Text("Characters: ${doc.charCount()}")
                    Text("Paragraphs: ${doc.paragraphCount()}")
                    Text("Page Setup: ${doc.pageSetup.preset.displayName} ${doc.pageSetup.orientation.name}")
                }
            },
            confirmButton = { Button(onClick = { showStatsDialog = false }) { Text("Close") } }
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

    if (showOutlineSheet) {
        ModalBottomSheet(
            onDismissRequest = { showOutlineSheet = false },
            containerColor = LiberationColors.SlateSurface
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Document Outline", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text("${outlineItems.size} headings", color = Color(0xFF94A3B8), fontSize = 12.sp)
                }
                Spacer(Modifier.height(10.dp))
                if (outlineItems.isEmpty()) {
                    Text(
                        text = "No headings yet. Apply Title or Heading 1–3 styles to paragraphs to build an outline.",
                        color = Color(0xFF94A3B8),
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.heightIn(max = 320.dp)
                    ) {
                        items(outlineItems) { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = (item.level * 12).dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFF1E293B))
                                    .border(1.dp, Color(0xFF334155), RoundedCornerShape(10.dp))
                                    .clickable {
                                        currentPageIndex = item.pageIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
                                        viewModel.caret = CaretPosition(item.blockIndex, 0)
                                        viewportState.resetToFit(viewportState.fitMode)
                                        showOutlineSheet = false
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.styleLabel,
                                        color = LiberationColors.WorderAccent,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = item.title,
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = if (item.level <= 1) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Surface(
                                    color = LiberationColors.WorderAccent.copy(alpha = 0.2f),
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(
                                        text = "P${item.pageIndex + 1}",
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun WordChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) Color(0xFF1E3A8A) else Color(0xFF1E293B))
            .border(1.dp, if (selected) LiberationColors.WorderAccent else Color(0xFF334155), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(label, color = Color.White, fontSize = 12.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
    }
}
