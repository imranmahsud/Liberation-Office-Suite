package com.liberation.office.tabulator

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
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.liberation.office.core.*
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TabulatorScreen(
    viewModel: TabulatorViewModel,
    onBackToHub: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as Activity
    val autoRotate by AutoRotateController.autoRotateEnabled.collectAsState()
    val nightCanvas by NightCanvasController.nightCanvasEnabled.collectAsState()
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val viewportState = rememberFixedPageViewportState(
        if (viewModel.viewMode == TabulatorViewMode.CONTINUOUS_GRID) ViewportFitMode.FIT_WIDTH else ViewportFitMode.FIT_PAGE
    )
    val isContinuous = viewModel.viewMode == TabulatorViewMode.CONTINUOUS_GRID

    var isEditMode by remember { mutableStateOf(false) }
    var copySelStart by remember { mutableStateOf<CellCoord?>(null) }
    var copySelEnd by remember { mutableStateOf<CellCoord?>(null) }
    val sheet = viewModel.workbook.activeSheet
    val pageSetup = sheet.printSetup.pageSetup
    val activeStyle = sheet.cells[viewModel.selStart]?.style ?: CellStyleSpec()
    val pages = remember(sheet) { SheetPaginator.paginateSheet(sheet) }
    val continuousSetup = remember(sheet, isEditMode) { continuousSheetSetup(sheet, isEditMode) }
    LaunchedEffect(sheet, viewModel.viewMode, viewModel.workbook.activeSheetIndex) {
        copySelStart = null
        copySelEnd = null
    }
    val density = LocalDensity.current
    val shortScreenWidthDp = minOf(configuration.screenWidthDp, configuration.screenHeightDp).coerceAtLeast(320)
    val continuousScale = remember(isContinuous, viewportState.fitMode, shortScreenWidthDp, density) {
        if (isContinuous && viewportState.fitMode == ViewportFitMode.FIT_WIDTH) {
            val shortPx = with(density) { shortScreenWidthDp.dp.toPx() }
            val padPx = with(density) { 16.dp.toPx() }
            ((shortPx - padPx) / PageSetupSpec.A4_SHORT_PT.toFloat()).coerceAtLeast(0.25f)
        } else null
    }
    val formulaErrors = remember(viewModel.workbook) { FormulaEngine.auditWorkbookErrors(viewModel.workbook) }

    var isToolsExpanded by remember { mutableStateOf(false) }
    var isChromeHidden by remember { mutableStateOf(false) }
    var isRibbonExpanded by remember { mutableStateOf(true) }
    var currentPageIndex by remember { mutableIntStateOf(0) }
    LaunchedEffect(viewModel.activeUri, viewModel.workbook.title, viewModel.workbook.activeSheetIndex) {
        currentPageIndex = 0
        viewportState.resetToFit(
            if (viewModel.viewMode == TabulatorViewMode.CONTINUOUS_GRID) ViewportFitMode.FIT_WIDTH else viewportState.fitMode
        )
    }

    var showSheetSwitcher by remember { mutableStateOf(false) }
    var showHiddenSheets by remember { mutableStateOf(false) }
    var showPageSetup by remember { mutableStateOf(false) }
    var showFileMenu by remember { mutableStateOf(false) }
    var showFindDialog by remember { mutableStateOf(false) }
    var showChartDialog by remember { mutableStateOf(false) }
    var showSizeDialog by remember { mutableStateOf(false) }
    var showCondDialog by remember { mutableStateOf(false) }
    var showBandingDialog by remember { mutableStateOf(false) }
    var showFilterDialog by remember { mutableStateOf(false) }
    var showAuditDialog by remember { mutableStateOf(false) }
    var showFreezeDialog by remember { mutableStateOf(false) }
    var aiDialogTitle by remember { mutableStateOf<String?>(null) }
    var aiDialogText by remember { mutableStateOf("") }
    var pendingTranslateText by remember { mutableStateOf<String?>(null) }
    val aiScope = rememberCoroutineScope()
    var rangeSelectMode by remember { mutableStateOf(false) }
    var activeRibbonTab by remember { mutableIntStateOf(0) }

    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.loadFromUri(context, uri)
    }
    val saveAsXlsxLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    ) { uri -> if (uri != null) viewModel.saveInPlaceOrInternal(context, uri, "xlsx") }
    val saveAsXlsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.ms-excel")
    ) { uri -> if (uri != null) viewModel.saveInPlaceOrInternal(context, uri, "xls") }

    val pagePillLabel = if (isContinuous) {
        "${sheet.name.trim().take(10)} · Continuous ▾"
    } else {
        "${sheet.name.trim().take(10)} · ${(currentPageIndex + 1).coerceAtMost(pages.size)}/${pages.size} ▾"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LiberationColors.SlateBg)
    ) {
        if (!isChromeHidden) {
            CollapsibleTopChrome(
                title = viewModel.workbook.title + if (viewModel.isDirty) " *" else "",
                accentColor = LiberationColors.TabulatorAccent,
                pillText = pagePillLabel,
                isToolsExpanded = isToolsExpanded,
                onBackToHub = onBackToHub,
                onPillClick = { showSheetSwitcher = true },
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
                            accentColor = LiberationColors.TabulatorAccent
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
                            accentColor = LiberationColors.TabulatorAccent
                        ) {
                            val next = if (viewportState.fitMode == ViewportFitMode.FIT_PAGE) {
                                ViewportFitMode.FIT_WIDTH
                            } else ViewportFitMode.FIT_PAGE
                            viewportState.resetToFit(next)
                        }
                        ChromeToolChip(
                            label = viewportState.doubleTapMode.chipLabel,
                            selected = viewportState.doubleTapMode == DoubleTapZoomMode.PREVIOUS_ZOOM,
                            accentColor = LiberationColors.TabulatorAccent
                        ) {
                            viewportState.toggleDoubleTapMode()
                        }
                        if (kotlin.math.abs(viewportState.userZoomMultiplier - 1f) > 0.05f) {
                            ChromeToolChip(
                                label = "Reset 100%",
                                selected = false,
                                accentColor = LiberationColors.TabulatorAccent
                            ) {
                                viewportState.resetToFit(viewportState.fitMode)
                            }
                        }
                        ChromeToolChip(
                            label = if (viewModel.viewMode == TabulatorViewMode.A4_PAGE_LAYOUT) "A4 Pages" else "Continuous",
                            selected = viewModel.viewMode == TabulatorViewMode.CONTINUOUS_GRID,
                            accentColor = LiberationColors.TabulatorAccent
                        ) {
                            if (viewModel.viewMode == TabulatorViewMode.A4_PAGE_LAYOUT) {
                                viewModel.viewMode = TabulatorViewMode.CONTINUOUS_GRID
                                viewportState.resetToFit(ViewportFitMode.FIT_WIDTH)
                            } else {
                                viewModel.viewMode = TabulatorViewMode.A4_PAGE_LAYOUT
                                viewportState.resetToFit(ViewportFitMode.FIT_PAGE)
                            }
                        }
                        ChromeToolChip(
                            label = if (nightCanvas) "Night: ON" else "Night",
                            selected = nightCanvas,
                            accentColor = LiberationColors.TabulatorAccent
                        ) {
                            NightCanvasController.toggle()
                        }
                        PageFormatBadge(
                            pageSetup = pageSetup,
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
                            ChromeToolChip(label = "File ▾", selected = showFileMenu, accentColor = LiberationColors.TabulatorAccent) {
                                showFileMenu = true
                            }
                            DropdownMenu(expanded = showFileMenu, onDismissRequest = { showFileMenu = false }) {
                                DropdownMenuItem(text = { Text("New A4 Portrait Workbook") }, onClick = {
                                    showFileMenu = false; viewModel.newBlankWorkbook()
                                })
                                DropdownMenuItem(text = { Text("Open (.xlsx / .xls / .ods / .csv / .tsv)") }, onClick = {
                                    showFileMenu = false; openLauncher.launch(SupportedFormats.tabulatorPickerMimes)
                                })
                                DropdownMenuItem(text = { Text("Save") }, onClick = {
                                    showFileMenu = false; viewModel.saveInPlaceOrInternal(context)
                                })
                                DropdownMenuItem(text = { Text("Save As .xlsx") }, onClick = {
                                    showFileMenu = false; saveAsXlsxLauncher.launch(viewModel.workbook.title.substringBeforeLast('.') + ".xlsx")
                                })
                                DropdownMenuItem(text = { Text("Save As .xls (Legacy Binary)") }, onClick = {
                                    showFileMenu = false; saveAsXlsLauncher.launch(viewModel.workbook.title.substringBeforeLast('.') + ".xls")
                                })
                                DropdownMenuItem(text = { Text("Export A4 Vector PDF") }, onClick = {
                                    showFileMenu = false
                                    val pdf = viewModel.exportPdfBytes()
                                    val name = viewModel.workbook.title.substringBeforeLast('.') + ".pdf"
                                    DocumentIoManager.shareFile(context, name, "application/pdf", pdf)
                                })
                                DropdownMenuItem(text = { Text("Page Setup (A4 / Margins)") }, onClick = {
                                    showFileMenu = false; showPageSetup = true
                                })
                                DropdownMenuItem(text = { Text("Find & Replace") }, onClick = {
                                    showFileMenu = false; showFindDialog = true
                                })
                                DropdownMenuItem(text = { Text("AI Summarize") }, onClick = {
                                    showFileMenu = false
                                    val plain = viewModel.extractPlainText()
                                    if (plain.isBlank()) {
                                        viewModel.statusMessage = "Nothing to summarize"
                                    } else {
                                        aiDialogTitle = "Workbook Summary"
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
                                        displayName = "Sheet - Bookmark",
                                        type = SuiteDocumentType.TABULATOR,
                                        extension = ".xlsx"
                                    ))
                                    viewModel.statusMessage = "Bookmark added"
                                })
                                DropdownMenuItem(text = { Text("Clear Recent") }, onClick = {
                                    RecentFilesRepository.clear(context)
                                    showFileMenu = false
                                    viewModel.statusMessage = "Recent files cleared"
                                })
                                DropdownMenuItem(
                                    text = { Text(if (formulaErrors.isEmpty()) "Formula Error Audit (0)" else "Formula Error Audit (${formulaErrors.size})") },
                                    onClick = { showFileMenu = false; showAuditDialog = true }
                                )
                            }
                        }
                    }
                }
            )
        }

        // Formula bar only when Edit Mode is ON
        if (isEditMode && !isChromeHidden) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF0F172A))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF1E293B))
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = if (viewModel.selStart == viewModel.selEnd) viewModel.selStart.toA1()
                        else "${viewModel.selStart.toA1()}:${viewModel.selEnd.toA1()}",
                        color = LiberationColors.TabulatorAccent,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text("fx", color = Color(0xFF94A3B8), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                Spacer(Modifier.width(6.dp))
                BasicTextField(
                    value = viewModel.formulaBarText,
                    onValueChange = { viewModel.formulaBarText = it },
                    singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = 12.sp),
                    cursorBrush = SolidColor(LiberationColors.TabulatorAccent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        viewModel.commitCellInput(viewModel.formulaBarText)
                    }),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF1E293B))
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                )
                IconButton(
                    onClick = { viewModel.commitCellInput(viewModel.formulaBarText) },
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(Icons.Default.Check, contentDescription = "Apply", tint = LiberationColors.TabulatorAccent, modifier = Modifier.size(18.dp))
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
            if (viewModel.formulaBarText.startsWith("=")) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF0F172A))
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    for (fn in listOf("SUM(", "AVERAGE(", "IF(", "COUNT(", "VLOOKUP(", "MAX(", "MIN(")) {
                        RibbonChip(fn, false) {
                            viewModel.formulaBarText += fn
                        }
                    }
                }
            }
        }

        // Main document viewport: takes 100% of remaining screen space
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
                pageSetup = if (isContinuous) continuousSetup else pageSetup,
                state = viewportState,
                showRuler = isEditMode && !isContinuous && !isChromeHidden,
                disableFlick = isContinuous || copySelStart != null,
                freePan = isContinuous,
                baseScaleOverridePxPerPt = continuousScale,
                minZoomMultiplier = 0.02f,
                maxZoomMultiplier = 100f,
                nightCanvasMode = nightCanvas,
                onFlickPrevious = {
                    if (!isContinuous && currentPageIndex > 0) {
                        viewportState.resetToFit(viewportState.fitMode)
                        currentPageIndex--
                    }
                },
                onFlickNext = {
                    if (!isContinuous && currentPageIndex < pages.lastIndex) {
                        viewportState.resetToFit(viewportState.fitMode)
                        currentPageIndex++
                    }
                }
            ) { pxPerPt, panOffset, _ ->
                SheetPageCanvas(
                    sheet = sheet,
                    viewMode = viewModel.viewMode,
                    currentPageIndex = currentPageIndex,
                    isEditMode = isEditMode,
                    selStart = viewModel.selStart,
                    selEnd = viewModel.selEnd,
                    pxPerPt = pxPerPt,
                    panOffset = panOffset,
                    framePageSetup = if (isContinuous) continuousSetup else null,
                    anchoredOrigin = isContinuous,
                    copySelStart = copySelStart,
                    copySelEnd = copySelEnd,
                    onLongPressCell = { coord ->
                        copySelStart = coord
                        copySelEnd = coord
                    },
                    onDragCopyHandle = { isStart, coord ->
                        if (isStart) copySelStart = coord else copySelEnd = coord
                    },
                    onCellTap = { coord, extend -> viewModel.selectCell(coord, extend || rangeSelectMode) }
                )
            }

            val cs = copySelStart
            val ce = copySelEnd
            if (cs != null && ce != null) {
                SelectionActionBar(
                    text = tabulatorSelectionText(sheet, cs, ce),
                    accentColor = LiberationColors.TabulatorAccent,
                    onCopied = {
                        copySelStart = null
                        copySelEnd = null
                        viewModel.statusMessage = "Copied"
                    },
                    onDismiss = {
                        copySelStart = null
                        copySelEnd = null
                    },
                    modifier = Modifier.align(Alignment.TopCenter)
                )
            }

            if (isChromeHidden) {
                FloatingRestoreChromePill(
                    pillText = pagePillLabel,
                    accentColor = LiberationColors.TabulatorAccent,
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

        // Collapsible Edit Ribbon at bottom (ONLY when Edit Mode + Ribbon Expanded)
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
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    listOf("Format", "Number & Borders", "Data & Charts").forEachIndexed { i, title ->
                        Text(
                            text = title,
                            color = if (activeRibbonTab == i) LiberationColors.TabulatorAccent else Color(0xFF94A3B8),
                            fontSize = 12.sp,
                            fontWeight = if (activeRibbonTab == i) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier
                                .clickable { activeRibbonTab = i }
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
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RibbonChip("B", activeStyle.bold) { viewModel.applyStyleToSelection { it.copy(bold = !it.bold) } }
                            RibbonChip("I", activeStyle.italic) { viewModel.applyStyleToSelection { it.copy(italic = !it.italic) } }
                            RibbonChip("U", activeStyle.underline) { viewModel.applyStyleToSelection { it.copy(underline = !it.underline) } }
                            RibbonChip("Wrap", activeStyle.wrapText) { viewModel.applyStyleToSelection { it.copy(wrapText = !it.wrapText) } }
                            RibbonChip("Left", activeStyle.hAlign == CellHAlign.LEFT) { viewModel.applyStyleToSelection { it.copy(hAlign = CellHAlign.LEFT) } }
                            RibbonChip("Center", activeStyle.hAlign == CellHAlign.CENTER) { viewModel.applyStyleToSelection { it.copy(hAlign = CellHAlign.CENTER) } }
                            RibbonChip("Right", activeStyle.hAlign == CellHAlign.RIGHT) { viewModel.applyStyleToSelection { it.copy(hAlign = CellHAlign.RIGHT) } }
                            RibbonChip("A+", false) { viewModel.applyStyleToSelection { it.copy(fontSizePt = (it.fontSizePt + 1f).coerceAtMost(36f)) } }
                            RibbonChip("A-", false) { viewModel.applyStyleToSelection { it.copy(fontSizePt = (it.fontSizePt - 1f).coerceAtLeast(8f)) } }
                            RibbonChip(activeStyle.fontFamily, false) {
                                val nextIdx = (STANDARD_OFFICE_FONTS.indexOf(activeStyle.fontFamily) + 1) % STANDARD_OFFICE_FONTS.size
                                val nextFont = STANDARD_OFFICE_FONTS[nextIdx]
                                viewModel.applyStyleToSelection { it.copy(fontFamily = nextFont) }
                            }
                            RibbonChip("Range", rangeSelectMode) { rangeSelectMode = !rangeSelectMode }
                            RibbonChip("Merge", false) { viewModel.toggleMergeSelection() }
                            RibbonChip("Size", false) { showSizeDialog = true }
                        }
                        Spacer(Modifier.height(6.dp))
                        ColorPaletteRow(selectedColorArgb = activeStyle.fillColorArgb) { argb ->
                            viewModel.applyStyleToSelection { it.copy(fillColorArgb = argb) }
                        }
                    }
                    1 -> Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        RibbonChip("General", activeStyle.numberFormat == "General") { viewModel.applyStyleToSelection { it.copy(numberFormat = "General") } }
                        RibbonChip("#,##0.00", activeStyle.numberFormat == "#,##0.00") { viewModel.applyStyleToSelection { it.copy(numberFormat = "#,##0.00") } }
                        RibbonChip("$ Currency", activeStyle.numberFormat == "$#,##0.00") { viewModel.applyStyleToSelection { it.copy(numberFormat = "$#,##0.00") } }
                        RibbonChip("0.0%", activeStyle.numberFormat == "0.0%") { viewModel.applyStyleToSelection { it.copy(numberFormat = "0.0%") } }
                        RibbonChip("Date", activeStyle.numberFormat == "yyyy-mm-dd") { viewModel.applyStyleToSelection { it.copy(numberFormat = "yyyy-mm-dd") } }
                        RibbonChip("All Borders", activeStyle.borders.top != BorderWeight.NONE) {
                            viewModel.applyStyleToSelection {
                                val next = if (it.borders.top == BorderWeight.NONE) BorderWeight.THIN else BorderWeight.NONE
                                it.copy(borders = CellBordersSpec(next, next, next, next))
                            }
                        }
                        RibbonChip("Text White", false) { viewModel.applyStyleToSelection { it.copy(textColorArgb = 0xFFFFFFFF.toInt()) } }
                        RibbonChip("Text Black", false) { viewModel.applyStyleToSelection { it.copy(textColorArgb = 0xFF000000.toInt()) } }
                    }
                    2 -> Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        RibbonChip("+Row", false) { viewModel.insertRow() }
                        RibbonChip("-Row", false) { viewModel.deleteRow() }
                        RibbonChip("+Col", false) { viewModel.insertCol() }
                        RibbonChip("-Col", false) { viewModel.deleteCol() }
                        RibbonChip("AutoFill ↓", false) { viewModel.autoFillDown() }
                        RibbonChip("Sort A-Z", false) { viewModel.sortSelection(true) }
                        RibbonChip("Sort Z-A", false) { viewModel.sortSelection(false) }
                        RibbonChip("Freeze", sheet.frozenRows > 0 || sheet.frozenCols > 0) { showFreezeDialog = true }
                        RibbonChip("Banding", false) { showBandingDialog = true }
                        RibbonChip(
                            label = if (viewModel.activeFilterSummary != null) "Filter: ON" else "Filter",
                            selected = viewModel.activeFilterSummary != null
                        ) { showFilterDialog = true }
                        RibbonChip(
                            label = if (formulaErrors.isEmpty()) "Audit ✓" else "Audit (${formulaErrors.size})",
                            selected = formulaErrors.isNotEmpty()
                        ) { showAuditDialog = true }
                        RibbonChip("Cond Format", false) { showCondDialog = true }
                        RibbonChip("Insert Chart", false) { showChartDialog = true }
                    }
                }
            }
        }
    }

    if (showSheetSwitcher) {
        ModalBottomSheet(
            onDismissRequest = { showSheetSwitcher = false },
            containerColor = LiberationColors.SlateSurface
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Sheets & Pages", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (viewModel.workbook.sheets.any { it.isHidden }) {
                            TextButton(onClick = { showHiddenSheets = !showHiddenSheets }) {
                                Text(if (showHiddenSheets) "Hide Hidden" else "Show Hidden", color = Color(0xFF94A3B8))
                            }
                        }
                        TextButton(onClick = {
                            viewModel.addSheet()
                            showSheetSwitcher = false
                        }) {
                            Text("+ Add Sheet", color = LiberationColors.TabulatorAccent)
                        }
                    }
                }
                if (pages.size > 1 && !isContinuous) {
                    Text("Jump to Page (1 – ${pages.size})", color = Color(0xFF94A3B8), fontSize = 12.sp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        for (p in pages.indices) {
                            RibbonChip("P${p + 1}", p == currentPageIndex) {
                                currentPageIndex = p
                                viewportState.resetToFit(viewportState.fitMode)
                                showSheetSwitcher = false
                            }
                        }
                    }
                }
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.heightIn(max = 260.dp)
                ) {
                    itemsIndexed(viewModel.workbook.sheets) { idx, s ->
                        if (!s.isHidden || showHiddenSheets) {
                            val active = idx == viewModel.workbook.activeSheetIndex
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (active) Color(0xFF14532D) else Color(0xFF1E293B))
                                    .border(1.dp, if (active) LiberationColors.TabulatorAccent else Color(0xFF334155), RoundedCornerShape(10.dp))
                                    .clickable {
                                        viewModel.selectSheet(idx)
                                        viewportState.resetToFit(viewportState.fitMode)
                                        showSheetSwitcher = false
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = s.name + if (s.isHidden) " (Hidden)" else "",
                                    color = Color.White,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    modifier = Modifier.weight(1f)
                                )
                                Text("${s.cells.size} cells", color = Color(0xFF94A3B8), fontSize = 11.sp)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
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

    viewModel.errorDialogMessage?.let { err ->
        AlertDialog(
            onDismissRequest = { viewModel.errorDialogMessage = null },
            title = { Text("Workbook Open Error") },
            text = { Text(err) },
            confirmButton = { Button(onClick = { viewModel.errorDialogMessage = null }) { Text("OK") } }
        )
    }

    if (showPageSetup) {
        PageSetupDialog(
            initialSetup = pageSetup,
            allowSlidePresets = false,
            onDismiss = { showPageSetup = false },
            onApply = {
                viewModel.updatePageSetup(it)
                showPageSetup = false
            }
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
                    val count = viewModel.findAndReplace(findText, replaceText)
                    viewModel.statusMessage = "Replaced $count cell(s)"
                    showFindDialog = false
                }) { Text("Replace All") }
            },
            dismissButton = { OutlinedButton(onClick = { showFindDialog = false }) { Text("Cancel") } }
        )
    }

    if (showChartDialog) {
        var title by remember { mutableStateOf("Summary Chart") }
        var kind by remember { mutableStateOf(ChartKind.COLUMN) }
        AlertDialog(
            onDismissRequest = { showChartDialog = false },
            title = { Text("Insert Chart from Selection") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Chart Title") })
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (k in listOf(ChartKind.COLUMN, ChartKind.PIE)) {
                            FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(k.name) })
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.addChartForSelection(kind, title)
                    showChartDialog = false
                }) { Text("Insert") }
            },
            dismissButton = { OutlinedButton(onClick = { showChartDialog = false }) { Text("Cancel") } }
        )
    }

    if (showSizeDialog) {
        var colW by remember { mutableStateOf(sheet.colWidthPt(viewModel.selStart.col).roundToInt().toString()) }
        var rowH by remember { mutableStateOf(sheet.rowHeightPt(viewModel.selStart.row).roundToInt().toString()) }
        AlertDialog(
            onDismissRequest = { showSizeDialog = false },
            title = { Text("Column & Row Exact Size (pt)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = colW, onValueChange = { colW = it }, label = { Text("Column ${CellCoord.colIndexToLetters(viewModel.selStart.col)} Width (pt)") })
                    OutlinedTextField(value = rowH, onValueChange = { rowH = it }, label = { Text("Row ${viewModel.selStart.row + 1} Height (pt)") })
                }
            },
            confirmButton = {
                Button(onClick = {
                    colW.toDoubleOrNull()?.let { viewModel.setColumnWidthPt(viewModel.selStart.col, it) }
                    rowH.toDoubleOrNull()?.let { viewModel.setRowHeightPt(viewModel.selStart.row, it) }
                    showSizeDialog = false
                }) { Text("Apply") }
            },
            dismissButton = { OutlinedButton(onClick = { showSizeDialog = false }) { Text("Cancel") } }
        )
    }

    if (showCondDialog) {
        var thresh by remember { mutableStateOf("100") }
        AlertDialog(
            onDismissRequest = { showCondDialog = false },
            title = { Text("Conditional Formatting (> Threshold)") },
            text = {
                OutlinedTextField(value = thresh, onValueChange = { thresh = it }, label = { Text("Highlight if value >") })
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.addConditionalRule(CondRuleOperator.GREATER_THAN, thresh, 0xFFDCFCE7.toInt())
                    showCondDialog = false
                }) { Text("Add Rule") }
            },
            dismissButton = { OutlinedButton(onClick = { showCondDialog = false }) { Text("Cancel") } }
        )
    }

    if (showFreezeDialog) {
        AlertDialog(
            onDismissRequest = { showFreezeDialog = false },
            title = { Text("Freeze Panes") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (sheet.frozenRows > 0 || sheet.frozenCols > 0)
                            "Active: ${sheet.frozenRows} frozen row(s), ${sheet.frozenCols} frozen col(s)"
                        else "No frozen panes on this sheet.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Button(
                        onClick = { viewModel.freezeTopRow(); showFreezeDialog = false },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Freeze Top Row (Row 1)") }
                    Button(
                        onClick = { viewModel.freezeFirstColumn(); showFreezeDialog = false },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Freeze First Column (Col A)") }
                    Button(
                        onClick = { viewModel.toggleFreezeAtSelection(); showFreezeDialog = false },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Freeze at Selection (${viewModel.selStart.toA1()})") }
                    if (sheet.frozenRows > 0 || sheet.frozenCols > 0) {
                        OutlinedButton(
                            onClick = { viewModel.unfreezePanes(); showFreezeDialog = false },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Unfreeze All") }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showFreezeDialog = false }) { Text("Close") } }
        )
    }

    if (showBandingDialog) {
        AlertDialog(
            onDismissRequest = { showBandingDialog = false },
            title = { Text("Alternating Row Colors") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Applies header styling + alternating row fills to selection (or used table).", style = MaterialTheme.typography.bodySmall)
                    Button(
                        onClick = {
                            viewModel.applyAlternatingRowBanding(
                                headerFillArgb = 0xFF1E3A8A.toInt(),
                                headerTextArgb = 0xFFFFFFFF.toInt(),
                                evenFillArgb = 0xFFEFF6FF.toInt(),
                                oddFillArgb = 0xFFFFFFFF.toInt()
                            )
                            showBandingDialog = false
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Slate Blue") }
                    Button(
                        onClick = {
                            viewModel.applyAlternatingRowBanding(
                                headerFillArgb = 0xFF14532D.toInt(),
                                headerTextArgb = 0xFFFFFFFF.toInt(),
                                evenFillArgb = 0xFFF0FDF4.toInt(),
                                oddFillArgb = 0xFFFFFFFF.toInt()
                            )
                            showBandingDialog = false
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Emerald Green") }
                    Button(
                        onClick = {
                            viewModel.applyAlternatingRowBanding(
                                headerFillArgb = 0xFF78350F.toInt(),
                                headerTextArgb = 0xFFFFFFFF.toInt(),
                                evenFillArgb = 0xFFFFFBEB.toInt(),
                                oddFillArgb = 0xFFFFFFFF.toInt()
                            )
                            showBandingDialog = false
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Warm Amber") }
                    OutlinedButton(
                        onClick = {
                            viewModel.applyAlternatingRowBanding(0, 0, 0, 0, clearOnly = true)
                            showBandingDialog = false
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Clear Banding") }
                }
            },
            confirmButton = { TextButton(onClick = { showBandingDialog = false }) { Text("Close") } }
        )
    }

    if (showFilterDialog) {
        val targetCol = viewModel.selStart.col
        val colLetter = CellCoord.colIndexToLetters(targetCol)
        var query by remember { mutableStateOf("") }
        var nonEmptyOnly by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showFilterDialog = false },
            title = { Text("Quick Column Filter (Col $colLetter)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    viewModel.activeFilterSummary?.let {
                        Text("Active filter: $it", color = LiberationColors.TabulatorAccent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("Show rows where Col $colLetter contains") },
                        singleLine = true
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = nonEmptyOnly, onCheckedChange = { nonEmptyOnly = it })
                        Text("Hide blank rows in Col $colLetter")
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.applyColumnFilter(
                        col = targetCol,
                        headerRow = viewModel.selStart.row,
                        query = query,
                        nonEmptyOnly = nonEmptyOnly
                    )
                    currentPageIndex = 0
                    showFilterDialog = false
                }) { Text("Apply Filter") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (viewModel.activeFilterSummary != null || sheet.hiddenRows.isNotEmpty()) {
                        OutlinedButton(onClick = {
                            viewModel.clearRowFilters()
                            currentPageIndex = 0
                            showFilterDialog = false
                        }) { Text("Clear") }
                    }
                    TextButton(onClick = { showFilterDialog = false }) { Text("Cancel") }
                }
            }
        )
    }

    if (showAuditDialog) {
        AlertDialog(
            onDismissRequest = { showAuditDialog = false },
            title = { Text("Formula Error Audit (${formulaErrors.size})") },
            text = {
                if (formulaErrors.isEmpty()) {
                    Text("No formula errors detected across ${viewModel.workbook.sheets.size} sheet(s).")
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.heightIn(max = 280.dp)
                    ) {
                        itemsIndexed(formulaErrors) { _, issue ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFF1E293B))
                                    .clickable {
                                        viewModel.selectSheet(issue.sheetIndex)
                                        viewModel.selectCell(issue.coord)
                                        val targetPages = SheetPaginator.paginateSheet(viewModel.workbook.activeSheet)
                                        val pIdx = targetPages.indexOfFirst {
                                            issue.coord.row in it.rowStart..it.rowEnd &&
                                                issue.coord.col in it.colStart..it.colEnd
                                        }
                                        if (pIdx >= 0) currentPageIndex = pIdx
                                        isEditMode = true
                                        isRibbonExpanded = true
                                        showAuditDialog = false
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${issue.sheetName} • ${issue.coord.toA1()}",
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    if (!issue.formula.isNullOrBlank()) {
                                        Text(
                                            text = "=${issue.formula}",
                                            color = Color(0xFF94A3B8),
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                                Text(
                                    text = issue.errorCode,
                                    color = Color(0xFFF87171),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = { Button(onClick = { showAuditDialog = false }) { Text("Close") } }
        )
    }
}

@Composable
private fun RibbonChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) Color(0xFF14532D) else Color(0xFF1E293B))
            .border(1.dp, if (selected) LiberationColors.TabulatorAccent else Color(0xFF334155), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(label, color = Color.White, fontSize = 12.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
    }
}
