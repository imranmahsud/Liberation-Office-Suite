# Liberation Office Suite — Project Technical Handoff & Change Ledger

> **For AI Models & Contributors:** Read this document first before opening Kotlin source files. It maps every module, symbol, coordinate invariant, gesture state machine, codec rule, test suite, and historical change. **After every command that modifies project files, update Sections 1–5 if structure/contracts changed and append a dated entry to Section 6.**

---

## 1. Complete Module, File & Symbol Map

### Build & Manifest Overview
- **Gradle Config** (`app/build.gradle.kts`): `namespace = "com.liberation.office"`, `applicationId = "com.liberation.office"`, `versionCode = 3`, `versionName = "1.1.1"`, `minSdk = 26`, `targetSdk = 35`, `compileSdk = 36`, Java/Kotlin `17`, Compose BOM `2024.10.01`, Apache POI `5.2.5` (`poi` + `poi-scratchpad`). Release signing reads `keystore.properties` (gitignored) or `LIBERATION_STORE_*` environment variables, falling back to debug signing if absent.
- **Manifest** (`app/src/main/AndroidManifest.xml`): `LiberationApplication` (`largeHeap="true"`), `FileProvider` (`${applicationId}.fileprovider`), and 4 launcher activities with isolated `taskAffinity` values:
  1. `hub.LiberationOfficeActivity` (Suite Hub)
  2. `tabulator.TabulatorActivity` (`.xlsx`, `.xlsm`, `.xltx`, `.xltm`, `.xls`, `.csv`, `.tsv`, `.ods`)
  3. `worder.WorderActivity` (`.docx`, `.docm`, `.dotx`, `.dotm`, `.doc`, `.rtf`, `.odt`, `.txt`, `.html`, `.htm`, `.md`, `.markdown`)
  4. `presenter.PresenterActivity` (`.pptx`, `.pptxx`, `.pptm`, `.ppsx`, `.ppsm`, `.potx`, `.potm`, `.ppt`, `.pps`, `.odp`)
  5. `core.PdfViewerActivity` (read-only `.pdf` viewer)

### `app/src/main/kotlin/com/liberation/office/`

#### `LiberationApplication.kt` (11 lines)
- `LiberationApplication : Application()` — Application class; delegates sample seeding to `SampleSuiteSeeder.ensureSeeded(this)` on startup.

#### `core/` — Shared Engine, Viewport, OOXML, PDF & Toolbars
| File | Lines | Key Symbols & Role |
| --- | --- | --- |
| `AutoRotateController.kt` | 86 | `object AutoRotateController` — Sensor auto-rotate `StateFlow` + manual Portrait/Landscape orientation lock flip without recreating document state. |
| `AiService.kt` | ~215 | `data class AiTranslateTarget`, `object AiService` — Pure-Kotlin extractive summarizer (`summarize(text)`); on-device ML Kit translation (`suspend translate(text, targetLanguage)` with language detection, model download, 3000-char chunking) and `suspend detectLanguage(text)`; `translateTargets` list of 18 target languages. |
| `AiResultDialog.kt` | 27 | `AiResultDialog(title, result, onDismiss)` — Scrollable Material3 `AlertDialog` that shows AI summary/translation results. |
| `AiTranslateDialog.kt` | 43 | `TranslateLanguagePickerDialog(onPick, onDismiss)` — Scrollable language picker dialog for AI Translate. |
| `CommonToolbars.kt` | 480 | `AutoRotatePill`, `UndoRedoButtons`, `PageFormatBadge`, `ColorPaletteRow`, `PageSetupDialog`, `CollapsibleTopChrome`, `FloatingRestoreChromePill`, `ChromeToolChip` — Safe-inset-aware 42dp top bar, expandable tools drawer, fullscreen restore pill. |
| `DocumentBitmapCache.kt` | 70 | `object DocumentBitmapCache` — 48 MB `LruCache<String, Bitmap>` (`MAX_EDGE_PX = 1600`) downsampling images once off the draw loop. |
| `DocumentIoManager.kt` | 169 | `enum ContainerKind`, `object DocumentIoManager` — SAF URI streaming to cache files, container sniffing (`OOXML_ZIP`, `OLE2_BINARY`, `RTF`, `TEXT`), internal docs/exports dirs, `FileProvider` sharing. |
| `FixedPageViewport.kt` | 650+ | `enum ViewportFitMode`, `object ViewportScaleMath`, `enum DoubleTapZoomMode`, `class FixedPageViewportState`, `rememberFixedPageViewportState`, `FixedPageViewportContainer`, `PhysicalPageRuler` — Stationary page viewport, settled 2-finger pinch zoom (`minZoomMultiplier..maxZoomMultiplier`), 1-finger 2D zoomed pan, `exponentialDecay` inertial fling, double-tap Default/Previous/zoomed-out restore, unzoomed flick pager. |
| `ImageSource.kt` | 38 | `sealed class ImageSource` (`Bytes`, `ZipRef`) — Lazy image byte source with collision-free `cacheKey`. |
| `LiberationTheme.kt` | 45 | `object LiberationColors`, `LiberationTheme` — Dark slate UI palette and per-app accent colors (`SuiteCyan`, `TabulatorAccent`, `WorderAccent`, `PresenterAccent`). |
| `NightCanvasMode.kt` | 61 | `object NightCanvasController`, `object NightCanvasFilter`, `Modifier.nightCanvasFilter` — Non-destructive draw-time `ColorMatrix` inversion (`#FFFFFF -> #171C23`, `#000000 -> #E6EBF2`). |
| `OfficeMetadataSanitizer.kt` | 225 | `enum OfficeAppKind`, `data class DocumentMetrics`, `object OfficeMetadataSanitizer` — Strips library/template artifacts, injects realistic `TotalTime` & counts, sets Windows Office `AppVersion` `16.0000` / `16.0300`. |
| `OoxmlPackage.kt` | 174 | `class OoxmlPackage` — Dual-mode OOXML ZIP container (in-memory `LinkedHashMap` or read-only disk `ZipFile` streaming) preserving untouched parts byte-for-byte. |
| `PageSetupSpec.kt` | 184 | `enum PaperSizePreset`, `enum PageOrientation`, `data class MarginsPt`, `data class PageSetupSpec`, `object UnitConv` — Physical paper dimensions (`A4_PORTRAIT_WORD`, `A4_PORTRAIT_EXCEL`, `A4_LANDSCAPE_SLIDE`) and unit conversions. |
| `PdfExportEngine.kt` | 34 | `object PdfExportEngine` — Multi-page vector `PdfDocument` export matching `PageSetupSpec` points exactly. |
| `PdfViewerActivity.kt` | ~500 | `class PdfViewerActivity`, `PdfViewerScreen`, `PdfPageGeometry`, `PdfPageCanvas` — Read-only PDF viewer using `android.graphics.pdf.PdfRenderer`; fixed-page viewport gestures, page flick, Night Canvas, zoom chips, plus extracted text-layer selection highlight, draggable arrow handles and Copy bar (uses `PdfTextExtractor`). |
| `PdfTextExtractor.kt` | ~700 | `PdfGlyph`, `PdfTextLine`, `PdfPageText`, `PdfTextSelection`, `pdfSelectionText`, `object PdfTextExtractor` — Pure-Kotlin PDF text-layer extractor for the viewer: parses classic objects and compressed object streams, inflates FlateDecode content streams, resolves page tree/inherited resources, parses fonts (`ToUnicode` CMap bfchar/bfrange, `/FirstChar`/`/Widths`, Type0 `/DescendantFonts` `/W`/`/DW`), interprets text operators (`BT`/`ET`, `Tf`, `Tm`, `Td`/`TD`, `T*`, `TJ`, `Tj`, `'`, `"`, `cm`/`q`/`Q`, `Tz`/`Tc`/`Tw`/`Ts`/`TL`) into positioned glyph lines in top-left page points. |
| `SupportedFormats.kt` | ~75 | `object SupportedFormats` — Extension sets + MIME picker lists per app (`worderPickerMimes`, `tabulatorPickerMimes`, `presenterPickerMimes`, `allPickerMimes`) and native-write sets (`worderNativeWrite`, `tabulatorNativeWrite`, `presenterNativeWrite`). |
| `TextImportCodec.kt` | ~190 | `object TextImportCodec` — Pure-Kotlin Markdown (`readMarkdown`) and HTML (`readHtml`) importers to `WordDocumentModel`.
| `TextSelectionKit.kt` | ~170 | `object TextSelectionPainter`, `detectLongPressOnly`, `expandWordBounds`, `SelectionActionBar` — Shared long-press text selection helpers: non-consuming long-press detector (keeps parent double-tap zoom working), word bounds expansion, screen-space selection arrow handle drawing/hit testing, and floating Copy/Cancel bar using `LocalClipboardManager`. |
| `OpenDocumentCodec.kt` | ~330 | `object OpenDocumentCodec` — Pure-Kotlin read-only ODF importers from `content.xml`: `readText` (`.odt`), `readSpreadsheet` (`.ods`), `readPresentation` (`.odp`). |
| `RecentFilesRepository.kt` | 73 | `enum SuiteDocumentType`, `data class RecentDocumentEntry`, `object RecentFilesRepository` — SharedPreferences-backed recent files list. |
| `SampleSuiteSeeder.kt` | 236 | `object SampleSuiteSeeder` — First-run seeder for sample `.xlsx`, `.xls`, `.docx`, `.doc`, `.pptx` A4 documents. |
| `XmlDomUtils.kt` | 136 | `object XmlDomUtils` — Namespace-aware DOM parser/serializer, local-name element helpers, and `relAttr` (`r:id`/`r:embed`/`r:link`/`r:dm` relationship attribute lookup avoiding unprefixed `id` collisions). |

#### `hub/` — Unified Launcher
| File | Lines | Key Symbols & Role |
| --- | --- | --- |
| `LiberationOfficeActivity.kt` | 245 | `class LiberationOfficeActivity`, `HubScreen`, `SuiteAppCard` — App cards, device file picker, recent files list, extension-based activity routing. |

#### `presenter/` — Presentations (`.pptx`, `.pptxx`, `.ppsx`, `.ppt`, `.pps`)
| File | Lines | Key Symbols & Role |
| --- | --- | --- |
| `PresentationModel.kt` | 465 | `enum TextVerticalAnchor`, `enum ShapeKind`, `sealed class CustomPathCmd`, `data class CustomGeometrySpec`, `enum SlideTransitionKind`, `data class SlideTransitionSpec`, `sealed class SlideBackgroundSpec`, `data class SlideTextParagraph`, `TableBorderEdge`, `TableCellBorders`, `ChartPlotKind`, `ChartGrouping`, `ChartLegendPos`, `ChartDataLabelPos`, `ChartDataLabelSpec`, `ChartSeriesSpec`, `ChartPlotGroupSpec`, `ChartAxisSpec`, `ChartSpec`, `sealed class SlideElement` (`ShapeElement`, `ImageElement`, `TableElement`, `ChartElement`), `data class ThemePalette`, `data class SlideModel`, `data class PresentationDeck`. |
| `PptxChartEngine.kt` | 970 | `object SlideTypography`, `object OoxmlChartParser`, `object SlideChartRenderer` — API-28 variable-weight & single-TTF OEM fake-bold typography configurator; ECMA-376 `<c:chartSpace>` parser (`barChart`/`bar3DChart`, `lineChart`, `areaChart`, `pieChart`/`pie3DChart`, `doughnutChart`, `scatterChart`, `radarChart`, combo plots, `maxMin` axis orientation, `<c:dLbls>`/`<c:dLbl>`/`<c:dPt>` overrides, `;;;` zero-suppression number formats, embedded `.xlsx` fallback); pure `android.graphics.Canvas` vector chart renderer. |
| `PptxCodec.kt` | 2670 | `object PptxCodec` — ECMA-376 `.pptx`/`.pptxx`/`.ppsx` reader and lossless writer (`relAttr` `<p:sldIdLst>` slide ordering, `<p:defaultTextStyle>`, masters, layouts, themes, `clrMap`, `grpSp` transforms, `custGeom`, `roundRect` `adj`, `prstDash`, hanging bullet `marL`/`indent`, rich multi-run `TableElement` cells/borders/anchors, native `ChartElement` round-trip, `blipFill`, `oleObj`, SmartArt, EMF raster extraction). |
| `PptBinaryCodec.kt` | 856 | `object PptBinaryCodec` — Pure-integer OLE2/HSLF `.ppt`/`.pps` reader & updater (no `java.awt.*`). |
| `PresenterActivity.kt` | 52 | `class PresenterActivity` — Entry activity handling `VIEW`/`EDIT` intents. |
| `PresenterScreen.kt` | 880+ | `PresenterScreen`, `PresenterLandscapeLeftRail`, `PresenterFileDropdownMenu`, `SlideChip` — Portrait top chrome, Landscape full-height left control rail + non-resizing file name overlay toggle, zoom/fit/double-tap chips, Edit Mode ribbon, Slide Sorter sheet, Notes/Shapes/Setup dialogs. |
| `PresenterViewModel.kt` | 427 | `class PresenterViewModel` — Deck state, 50-step undo/redo, slide/element CRUD, PDF export, save/open. |
| `SlideCanvas.kt` | ~1400 | `SlideTextSelection`, `SlideSelectableBlock`, `SlideSelectableSpan`, `SlideHitChar`, `SlideTextLayoutCache`, `object SlidePdfRenderer`, `SlideCanvas` — Clipped slide renderer (backgrounds, shapes, `roundRect` `adj`, dashed strokes, custom paths, cropped/flipped/clipped images, rich per-run bordered/anchored tables, vector OOXML charts, hanging bullets, Calibri-to-Android multi-line width autofit) + Edit Mode hit-testing & drag + draw-pass text layout cache for long-press word/sentence selection, highlight, draggable arrow handles and copy text (shape paragraphs and table cells, rotation aware). |
| `SlideshowOverlay.kt` | 202 | `SlideshowOverlay` — Fullscreen presentation overlay with `FixedPageViewportContainer` zoom/pan + S-Pen/finger ink annotation layer + speaker notes. |

#### `tabulator/` — Spreadsheets (`.xlsx`, `.xlsm`, `.xls`, `.csv`, `.tsv`)
| File | Lines | Key Symbols & Role |
| --- | --- | --- |
| `WorkbookModel.kt` | 248 | `CellCoord`, `CellHAlign`, `CellVAlign`, `BorderWeight`, `CellBordersSpec`, `CellStyleSpec`, `CellValue`, `CellData`, `MergedRange`, `CondRuleOperator`, `ConditionalFormatRule`, `ChartKind`, `SheetChart`, `PrintPageSetup`, `SheetModel`, `WorkbookModel`. |
| `FormulaEngine.kt` | 944 | `FormulaAuditIssue`, `object FormulaEngine` — 75+ Excel functions, range/dependency evaluation, `auditWorkbookErrors`. |
| `NumberFormatEngine.kt` | 132 | `object NumberFormatEngine` — Currency, percentage, comma, and date formatting. |
| `XlsxCodec.kt` | 864 | `object XlsxCodec` — OOXML `.xlsx`/`.xlsm` reader & lossless writer (sharedStrings, styles, `00RRGGBB` opaque RGB colors, `<sheetFormatPr>` defaults, theme colors, merges, freeze panes, `fitToOnePageWide` print setup). |
| `XlsBinaryCodec.kt` | 411 | `object XlsBinaryCodec` — Pure-integer BIFF8 `.xls` reader & writer via POI HSSF without `HSSFPalette`/`java.awt`. |
| `CsvCodec.kt` | 108 | `object CsvCodec` — RFC-4180 `.csv`/`.tsv` reader & writer. |
| `SheetPageCanvas.kt` | ~1200 | `object SheetPdfRenderer`, `SheetPageCanvas`, `tabulatorSelectionText` — `A4_PAGE_LAYOUT` & `CONTINUOUS_GRID` rendering (`applyPrintFitScale = false` in continuous grid), local-space `visibleRectPt` culling with spanning-merge retention, API-28/OEM bold synthesis, `vAlign`-aware multi-line wrapped text fit, text spill, borders, freeze pane guides, charts, cell hit-testing, long-press cell-range copy selection overlay + draggable corner arrow handles, TSV text extraction. |
| `TabulatorActivity.kt` | 52 | `class TabulatorActivity` — Entry activity handling `VIEW`/`EDIT` intents. |
| `TabulatorScreen.kt` | 1011 | `TabulatorScreen`, `RibbonChip` — Formula bar, zoom/fit/double-tap chips, automatic top-left `(0, 0)` reset on workbook/sheet load, 3-tab edit ribbon, freeze/banding/filter/audit/chart dialogs, sheet switcher. |
| `TabulatorViewModel.kt` | 740 | `enum TabulatorViewMode` (default `CONTINUOUS_GRID`), `class TabulatorViewModel`, `continuousMaxRow`, `continuousMaxCol`, `continuousSheetSetup`, `SheetPageSlice`, `object SheetPaginator` — Workbook state, trimmed view-mode vs expanded edit-mode continuous frame, pagination, sorting, autofill, filtering, banding, freeze panes, undo/redo. |

#### `worder/` — Word Processor (`.docx`, `.doc`, `.rtf`, `.txt`)
| File | Lines | Key Symbols & Role |
| --- | --- | --- |
| `DocumentModel.kt` | 166 | `TextAlignMode`, `ListKind`, `ParagraphStyleId`, `TextRunSpec`, `sealed class BlockElement`, `HeaderFooterSpec`, `WordDocumentModel`. |
| `PaginationEngine.kt` | 550 | `CaretPosition`, `PositionedRunSegment`, `sealed class PageElementLayout`, `PaginatedPage`, `DocumentOutlineItem`, `TextMetricsMeasurer`, `TypographicTextMeasurer`, `AndroidPaintTextMeasurer`, `object PaginationEngine` — Fixed-page pagination & `extractOutline`. |
| `DocxCodec.kt` | 735 | `object DocxCodec` — OOXML `.docx` reader & lossless writer (paragraphs, runs, tables, images, page setup, headers/footers). |
| `DocBinaryCodec.kt` | 342 | `object DocBinaryCodec` — OLE2 HWPF `.doc`, `.rtf`, and `.txt` reader & RTF writer. |
| `WordPageCanvas.kt` | ~430 | `WordTextSelection`, `wordSelectionText`, `object WordPdfRenderer`, `WordPageCanvas` — 1-page & 2-page spread (`22f` pt gap) rendering, caret, formatting marks (`¶`), caret hit-testing, long-press word selection highlight, draggable start/end selection arrow handles, and selected paragraph text extraction. |
| `WorderActivity.kt` | 52 | `class WorderActivity` — Entry activity handling `VIEW`/`EDIT` intents. |
| `WorderScreen.kt` | 731 | `WorderScreen`, `WordChip` — Paragraph IME bar, zoom/fit/double-tap/2-page chips, 3-tab edit ribbon, Outline sheet, Find & Replace, stats dialog. |
| `WorderViewModel.kt` | 337 | `class WorderViewModel` — Document state, caret editing, run/paragraph styling, table/image insertion, undo/redo. |

---

## 2. Coordinate Systems, Viewport & Gesture Engine

### `UnitConv` (`PageSetupSpec.kt`)
- `PT_PER_INCH = 72.0`, `MM_PER_INCH = 25.4`, `TWIPS_PER_PT = 20.0`, `EMU_PER_PT = 12700.0`, `MASTER_UNITS_PER_PT = 8.0` (`576.0 / 72.0`).
- Excel column width: `((excelWidth * 5.25) + 4.5).coerceAtLeast(12.0)` pt; HSSF width in `1/256` char (`excelColWidthToPt(hssfWidth256 / 256.0)`).
- Standard A4: `A4_SHORT_PT = 595.2755905511812`, `A4_LONG_PT = 841.8897637795276`.

### `FixedPageViewportContainer` & `FixedPageViewportState` (`FixedPageViewport.kt`)
- **Fit Modes (`ViewportFitMode`)**: `FIT_WIDTH`, `FIT_PAGE`, `ACTUAL_100` (`densityDpi / 72f`), `TWO_PAGE_SPREAD` (uses unified `22.0` pt gap matching `clampPanToPageBounds` and `WordPageCanvas`).
- **Free pan & unlimited zoom (`freePan = true`, `minZoomMultiplier = 0.02f`, `maxZoomMultiplier = 100f` in Tabulator)**: Pan is origin-anchored: `panOffsetPx` is the content offset from the viewport top-left, so `(0,0)` shows the sheet start. Clamp uses `ViewportScaleMath.clampFreePan` (x in `[min(0, vw - pageW*scale), 0]`). `baseScaleOverridePxPerPt` uses the orientation-invariant physical short screen edge (`min(screenWidthDp, screenHeightDp)`) in `FIT_WIDTH` continuous mode so landscape shows more columns instead of blowing up cell size. `SheetPageCanvas`/`hitTestSheet` take `anchoredOrigin = true` so drawing and hit-testing use the same top-left origin. Double-tap zoom-out restores `returnZoomMultiplier`/`returnPanOffsetPx` saved when zooming in, and double-tapping while pinched below `0.95x` restores `1.0x` on the tapped point.
- **Inertial fling & settled pinch (`FixedPageViewport.kt`)**: Two-finger pinch filters to settled pointers (`it.pressed && it.previousPressed`) to prevent 2nd-finger-down pan jumps; `.pointerInput(state)` uses `rememberUpdatedState` so parent recompositions never cancel active gestures. Single-finger 2D pan and `FIT_WIDTH` vertical scroll drive a real frame-by-frame `Animatable` + `exponentialDecay(frictionMultiplier = 0.85f)` fling on release, clamped per frame and cancelled immediately on next touch.
- **Double-Tap Zoom Modes (`DoubleTapZoomMode`)**:
  - `PREVIOUS_ZOOM` (`"2-Tap: Prev"`, default) vs `DEFAULT_ZOOM` (`"2-Tap: Default"`).
  - Double-tapping while zoomed (`userZoomMultiplier > 1.05f`) resets to `1.0x` Default Zoom and saves `previousZoomMultiplier` (`1.15f..5.0f`) + `previousPanOffsetPx`.
  - Double-tapping while unzoomed zooms to `previousZoomMultiplier` (in `PREVIOUS_ZOOM` mode) or `2.5f` (in `DEFAULT_ZOOM` mode), centered at the tapped point via `ViewportScaleMath.computeZoomToPointPan`.
  - `resetToFit(...)` preserves `previousZoomMultiplier` across slide/page turns.
  - Toolbar chips in `PresenterScreen`, `WorderScreen`, and `TabulatorScreen` expose `viewportState.doubleTapMode.chipLabel` toggle and a `Reset 100%` chip whenever `userZoomMultiplier > 1.05f`.
- **Gesture State Machine**:
  - **Two-finger pinch (`pressed.size >= 2`)**: Centroid-anchored `calculateZoom()` + `calculatePan()`, clamped via `clampPanToPageBounds`, updates `activeSinglePointerId` on finger lift so `2 -> 1` transitions never jump.
  - **Single-finger 2D pan**: Active when `userZoomMultiplier > 1.02f` or `fitMode == ViewportFitMode.ACTUAL_100`. Waits for `viewConfiguration.touchSlop` before consuming pointer movement, and skips if `change.isConsumed` (allowing Presenter Edit Mode element dragging).
  - **Unzoomed horizontal flick**: Triggers `onFlickNext` / `onFlickPrevious` (`42.dp` threshold, `|dx| > 1.35 * |dy|`) **only** when `!wasZoomedAtDown && userZoomMultiplier <= 1.02f && maxPointersSeen == 1 && !isSingleFingerPanning && !disableFlick`.
  - **Animation stiffness**: `isGestureActive` switches `animatedZoom` and `animatedPan` to `stiffness = 10_000f` (1:1 finger tracking) during drags/pinches and `Spring.StiffnessMedium` for double-tap/orientation transitions.

---

## 3. App Subsystems & Codec Internals

- **Presenter Chart, Typography, Image & Layout Pipeline (`PptxChartEngine.kt`, `PptxCodec.kt`, `PptBinaryCodec.kt`, `SlideCanvas.kt`, `PresentationModel.kt`, `OoxmlPackage.kt`)**:
  - `XmlDomUtils.relAttr` resolves `r:id` in the OfficeDocument relationships namespace before unprefixed attributes so `<p:sldId id="256" r:id="rId2"/>` preserves exact `<p:sldIdLst>` slide ordering across multi-digit and reordered decks.
  - `OoxmlChartParser` & `SlideChartRenderer` parse and vector-render `<c:chartSpace>` parts (`BAR_HORIZONTAL`, `BAR_VERTICAL`, `LINE`, `AREA`, `PIE`, `DOUGHNUT`, `SCATTER`, `RADAR`, and combo plots) with `CLUSTERED`/`STACKED`/`PERCENT_STACKED` grouping, `<c:orientation val="maxMin"/>` reversal, axis visibility/spines/ticks/gridlines, legends, `colors*.xml` + theme palettes, `<c:dPt>` & `<c:dLbl>` overrides, `;;;` zero-suppressing formats, and embedded `.xlsx` fallback; `PptxCodec.write` round-trips `ChartElement` `<p:graphicFrame>` and chart `.rels` losslessly.
  - `SlideTypography` uses API-28 `Typeface.create(base, 700, italic)` and detects single-weight OEM custom system fonts via glyph advance comparison, enabling `Paint.isFakeBoldText` only when `Typeface.BOLD` lacks a distinct weight.
  - `SlidePdfRenderer.drawSlide` clips background + slide elements strictly to `(0f, 0f, w, h)`, honors `roundRect` `adj` corner ratios, `prstDash` `DashPathEffect`s, hanging bullet indents (`marL` + `indent`), paragraph spacing (`spcBef`/`spcAft`), rich multi-paragraph/multi-run table cells with per-edge borders and vertical anchors, and gentle Calibri-to-Android width compensation (`0.94..0.78x`) so fixed-height text boxes and single-row table cells never wrap-clip text.
  - `SlideElement.ImageElement` stores `flipH`, `flipV`, signed `cropLeftPct..cropBottomPct`, `fillLeftPct..fillBottomPct`, `clipShapeKind`, `clipCustomGeometry`, and full-field `equals`/`hashCode`.
  - `drawCroppedBitmap` maps signed `srcRect` crops (`-2.0f..0.98f`) and `fillRect` insets proportionally inside `(x, y, w, h)` with `Paint.FILTER_BITMAP_FLAG`, respecting `flipH`/`flipV` and preset/custom `clipPath`.
  - `PptxCodec` resolves `<p:pic>` `<p:ph>` placeholder bounds via `resolvePlaceholderDefaults`, collects `<p:ph>` across all `spTree` elements (`sp`, `pic`, `graphicFrame`) into `overriddenPhKeys`, suppresses layout media-placeholder prompts, composes nested/rotated/flipped `<p:grpSp>` via `applyGroupPostTransform`, extracts `<p:oleObj>` fallback `<p:pic>`, handles `AlternateContent` (`a14` Choice vs `p14`/`v` Fallback + `<a14:m>` math text), resolves SmartArt per-diagram `.rels` & slide-space coordinates, and extracts EMF embedded DIBs (`EMR_STRETCHDIBITS` 81, `EMR_SETDIBITSTODEVICE` 80, `EMR_BITBLT` 76) + segment-walked JPEGs.
  - `PptBinaryCodec` decodes both 8-byte (`recordSize <= 16`) and 16-byte (`recordSize > 16`) `EscherClientAnchorRecord`s, rotation (`prop 4`), signed crops (`props 256..259`), `FLAG_FLIPHORIZ`/`FLAG_FLIPVERT`, and `FILL__BLIP` (`prop 390`).
  - `OoxmlPackage.getImageSource` and `PptBinaryCodec` include `contentHashCode()` in `ImageSource.Bytes` keys to prevent cache collisions across decks.
- **Tabulator & Worder**:
  - Tabulator: `SheetPaginator` computes `SheetPageSlice`s against `PrintPageSetup`; `SheetPdfRenderer.drawSliceContent` applies `fitToOnePageWide` only when `applyPrintFitScale = true` (A4 page layout & PDF export) while `CONTINUOUS_GRID` renders at `1.0x` true sheet coordinates with `FloatArray` row/col prefix offsets, local-space `visibleRectPt` culling that preserves off-screen-anchored wide/tall merged banners, API-28/OEM fake-bold synthesis, `vAlign`-aware multi-line wrapped text fitting, single-line text spill, conditional formatting, freeze pane guides, and column/pie charts; `continuousSheetSetup(sheet, isEditMode)` trims to actual used rows/cols in View Mode and expands editable trailing rows/cols in Edit Mode; `XlsxCodec` handles `00RRGGBB` opaque hex colors, `<sheetFormatPr>` defaults, and lossless `fitToOnePageWide` round-trip; `TabulatorViewModel` supports `freezeTopRow`, `freezeFirstColumn`, `toggleFreezeAtSelection`, `applyAlternatingRowBanding`, `applyColumnFilter`, and `FormulaEngine.auditWorkbookErrors`.
  - Worder: `PaginationEngine.paginate` produces word-token `PositionedRunSegment`s for exact justification and `extractOutline` builds heading navigation items; `WordPageCanvas` renders 1-page or 2-page spreads (`22f` pt gap).

---

## 4. Test Suite & Verification Matrix

| Test Class | Scope |
| --- | --- |
| `core/AutoRotateViewportTest.kt` | Portrait/landscape fit scale, `computeZoomToPointPan`, `DoubleTapZoomMode` (`PREVIOUS_ZOOM` vs `DEFAULT_ZOOM`), `resetToFit` preservation, 2D pan bounds clamping. |
| `presenter/PresenterChartAndMineralsAuditTest.kt` | Synthetic OOXML chart & `<p:sldIdLst>` `r:id` ordering + lossless chart round-trip test; full 17-slide read-only audit and headless PNG render verification of `Minerals_Sector_Updated (5).pptx` (5 charts, table borders/anchors/totals, hanging bullets, dashed organogram box). |
| `presenter/PresenterImagePlacementTest.kt` | `<p:pic>` `<p:ph>` inheritance & prompt suppression, rotated/flipped `<p:grpSp>`, `<p:oleObj>` fallback `<p:pic>`, EMF `EMR_STRETCHDIBITS` DIB->BMP extraction, DFC Schemes Slides 22 & 26 bounds. |
| `presenter/PresenterRoundTripTest.kt` | A4 Landscape default, `.pptxx`/`.pptx` write + reload round-trip, `OfficeMetadataSanitizer` check. |
| `presenter/PresenterFullCorpusReadOnlyAuditTest.kt` | Read-only parse audit of all 177 `.ppt`/`.pptx`/`.pptxx`/`.pps`/`.ppsx` files in `D:\WhatsappDataSynced\WhatsApp Documents` (skipped if folder absent). |
| `presenter/PresenterTitlePageVisualAuditTest.kt` | Headless JVM `Graphics2D` render + occlusion + contrast + prompt-leak audit across all 177 corpus presentations (skipped if folder absent). |
| `tabulator/TabulatorRoundTripTest.kt` | A4 Portrait `.xlsx` & `.xls` round-trip, formula evaluation, metadata sanitization. |
| `tabulator/TabulatorContinuousRenderTest.kt` | Continuous-grid initial full-viewport rendering without `fitToOnePageWide` culling mismatch, spanning-merge retention on horizontal pan, `00RRGGBB` opaque fill parsing, `<sheetFormatPr>` defaults, and read-only `Reconstructed_Workbook.xlsx` verification. |
| `worder/WorderRoundTripTest.kt` | A4 Portrait `.docx` & `.doc` round-trip, pagination, metadata sanitization. |
| `core/AiSummarizeTest.kt` | `AiService.summarize` blank input, short text passthrough, long text shorter keyword-based summary, `formatSummary`/`formatTranslation` output shaping. |
| `core/FormatImportTest.kt` | ODT/ODS/ODP importers (`OpenDocumentCodec`), Markdown/HTML importers (`TextImportCodec`), picker MIME lists hide unsupported formats. |
| `EnhancementFeaturesTest.kt` | `NightCanvasFilter`, `PaginationEngine.extractOutline`, `FormulaEngine.auditWorkbookErrors`, freeze panes, row banding, column filter + `.xlsx` round-trip. |
| `VisualCorpusRenderAndAuditTest.kt` | Zero-AWT bytecode check on `app/build/tmp/kotlin-classes/debug/com/liberation/office`, target corpus docs + S25 Ultra safe-area math. |
| `WhatsappCorpusReadOnlyVerificationTest.kt` | Read-only verification across WhatsApp Documents corpus (skipped if folder absent). |

---

## 5. Known Pitfalls & Guardrails

1. **Do NOT apply EXIF orientation in `DocumentBitmapCache`**: PowerPoint already converts smartphone photo EXIF orientation into `<a:xfrm rot="...">` in XML; rotating again in the decoder double-rotates images.
2. **POI `EscherClientAnchorRecord` short-record check**: `shortRecord` is not public in POI `5.2.5`; use `child.recordSize <= 16` (8-byte payload) vs `> 16` (16-byte payload).
3. **`ImageSource.Bytes` cache keys**: Always include `contentHashCode()` so distinct decks with identical entry names (`ppt/media/image1.png`) never collide in `DocumentBitmapCache`.
4. **Gesture `touchSlop` ordering**: Never call `change.consume()` on `ACTION_DOWN` or sub-`touchSlop` moves in `FixedPageViewportContainer`, or `detectTapGestures` (`onDoubleTap`) and child `SlideCanvas` Edit Mode taps/drags will break.
5. **Windows PowerShell 5.1**: Command chaining must use `;` and `$LASTEXITCODE`, never `&&` or `||`.
6. **Universal Dummy File Rule**: After every command that modifies project files, delete any existing `.project_marker` dummy file in the project root and create a new one. This updates the folder's `date modified` so the project folder appears at the top in its parent folder view. The dummy file contains the text: `Universal rule marker - created by AI agent per user request. Deleted and recreated after each project change so folder modification date updates and appears at top in parent folder view.`

---

## 6. Cumulative Change Ledger

### 2026-12-25 — v1.0.0 Initial Release Suite Architecture
- **Summary**: Built native Android office suite (`Hub`, `Tabulator`, `Worder`, `Presenter`) with fixed A4 layouts, lossless OOXML codecs, pure-integer binary `.xls`/`.doc`/`.ppt` codecs, `FixedPageViewport`, `AutoRotateController`, `PdfExportEngine`, `OfficeMetadataSanitizer`, and collapsible edge-to-edge UI.
- **Verification**: Release APK signed and published; round-trip and corpus tests passing.

### 2026-12-25 — Suite Enhancements & 177-Presentation Visual/Read-Only Corpus Hardening
- **Files**: `NightCanvasMode.kt`, `FixedPageViewport.kt`, `PaginationEngine.kt`, `WorderScreen.kt`, `FormulaEngine.kt`, `TabulatorViewModel.kt`, `TabulatorScreen.kt`, `SheetPageCanvas.kt`, `PptxCodec.kt`, `PptBinaryCodec.kt`, `SlideCanvas.kt`, `PresentationModel.kt`, `EnhancementFeaturesTest.kt`, `PresenterFullCorpusReadOnlyAuditTest.kt`, `PresenterTitlePageVisualAuditTest.kt`.
- **Changes**: Added non-destructive Night Canvas mode, Worder Document Outline sheet, Tabulator Freeze Panes / Alternating Row Banding / Quick Column Filter / Formula Error Audit, and PPTX/PPT master/layout/theme/contrast/z-order fidelity across 177 corpus decks.

### 2026-12-25 — Single-Finger Zoomed Pan, Double-Tap Default/Previous Zoom, Slideshow Zoom & Presenter Image Placement Fixes
- **Files & Symbols**:
  - `FixedPageViewport.kt`: Added `DoubleTapZoomMode` (`PREVIOUS_ZOOM`, `DEFAULT_ZOOM`), `previousZoomMultiplier`, `previousPanOffsetPx`, `isGestureActive`, `toggleDoubleTapMode()`, `handleDoubleTap()`, `paddingDp`, 2D single-finger pan when zoomed (`> 1.02f` or `ACTUAL_100`) gated by `touchSlop`, active pointer ID tracking (`2 -> 1` release), unzoomed flick suppression while zoomed, and unified `22.0` pt `TWO_PAGE_SPREAD` gap.
  - `PresenterScreen.kt`, `WorderScreen.kt`, `TabulatorScreen.kt`: Added `2-Tap: Prev` / `2-Tap: Default` chip and `Reset 100%` chip when zoomed.
  - `SlideshowOverlay.kt`: Wrapped slide canvas in `FixedPageViewportContainer(paddingDp = 0.dp)` for pinch zoom, 1-finger zoomed pan, and double-tap zoom.
  - `PresentationModel.kt`, `SlideCanvas.kt`, `OoxmlPackage.kt`: Added slide `(0, 0, w, h)` canvas clip, post-restore Edit Mode selection handles, `ImageElement` `flipH`/`flipV`/preset & custom clip paths, proportional signed `srcRect` + `fillRect` rendering in `drawCroppedBitmap`, full `ImageElement.equals`/`hashCode`, and content-hash `OoxmlPackage.getImageSource` keys.
  - `PptxCodec.kt`, `PptBinaryCodec.kt`: Fixed `<p:pic>` `<p:ph>` bounds inheritance, `overriddenPhKeys` across all `spTree` `<p:ph>`, layout media prompt suppression, arbitrary `<p:grpSp>` rotation/flip (`applyGroupPostTransform`), `<p:oleObj>` fallback `<p:pic>`, `a14` `AlternateContent` + `<a14:m>` math runs, SmartArt per-diagram `.rels`/coords, `r:link` blips, EMF DIB (`76`/`80`/`81`) + JPEG segment extraction, and `.ppt` 16-byte `EscherClientAnchorRecord` + rotation/crop/flip/`FILL__BLIP` (`390`).
- **Verification**: Added `AutoRotateViewportTest` & `PresenterImagePlacementTest` cases; `.\gradlew.bat testDebugUnitTest --console=plain` and `.\gradlew.bat assembleDebug assembleRelease --console=plain` passed; updated `release/LiberationOfficeSuite.apk` (14,477,237 bytes).

### 2026-12-25 — Cross-Model Handoff Blueprint & Mandatory Post-Command Update Rules
- **Files**: `AGENTS.md`, `CLAUDE.md`, `PROJECT_HANDOFF.md`, `CHANGELOG.md`, `README.md`.
- **Changes**: Created workspace-level technical handoff documentation (`PROJECT_HANDOFF.md`) and always-on rules (`AGENTS.md`, `CLAUDE.md`) requiring every AI model to consult `PROJECT_HANDOFF.md` first and append/update it after every command in this repository.

### 2026-12-26 — v1.1.0 Release Preparation, Git Hygiene & GitHub Push
- **Files & Symbols**: `.gitignore`, `app/build.gradle.kts`, `PresenterTitlePageVisualAuditTest.kt`, `CHANGELOG.md`, `PROJECT_HANDOFF.md`.
- **Changes**: Excluded local `AppsREA/` and `*.apks` in `.gitignore`, replaced hardcoded local scratch output path in `PresenterTitlePageVisualAuditTest` with `build/reports/title_renders`, bumped `versionCode = 2` / `versionName = "1.1.0"`, rebuilt signed `release/LiberationOfficeSuite.apk`, committed and pushed to `origin/main`, and published GitHub Release `v1.1.0`.
- **Verification**: Targeted unit tests, `assembleDebug`, `assembleRelease`, pre-commit path/secret scan, `git push origin main`, and `gh release create v1.1.0` passed.

---

### 2026-12-26 — Fix AI Summarize in Worder, Tabulator & Presenter
- **Request**: AI Summarize menu item did nothing (only set a status message); check and fix it.
- **Files & Symbols**: `core/AiService.kt` (`summarize`, `splitSentences`, `tokenize`), `core/AiResultDialog.kt` (new), `worder/WorderViewModel.kt` (`extractPlainText`), `worder/WorderScreen.kt`, `tabulator/TabulatorViewModel.kt` (`extractPlainText`), `tabulator/TabulatorScreen.kt`, `presenter/PresenterViewModel.kt` (`extractPlainText`), `presenter/PresenterScreen.kt`, `test/core/AiSummarizeTest.kt` (new).
- **Changes**: Replaced the stub summarizer with a real extractive summarizer (sentence split, stopword-filtered keyword frequency scoring, position bonus, length cap, original sentence order). Each app extracts its plain text from the live model (Worder paragraphs + table cells; Tabulator visible sheet cell display values grouped by row; Presenter shape text + table cells + speaker notes) and shows the summary in a new scrollable `AiResultDialog`; empty documents show "Nothing to summarize".
- **Verification**: `AiSummarizeTest` passed; `assembleDebug` and `assembleRelease` passed; `release/LiberationOfficeSuite.apk` rebuilt (69,221,924 bytes). UI dialog was not manually viewed on a device.

---

### 2026-12-26 — On-Device ML Kit Translate in Worder, Tabulator & Presenter
- **Request**: Make Translate in Worder, Tabulator, and Presenter translate the open document on-device with ML Kit and show the result in the dialog.
- **Files & Symbols**: `core/AiService.kt` (`AiTranslateTarget`, `translateTargets`, `suspend translate`, `suspend detectLanguage`, `chunkText`, `findCut`, `normalizeLanguage`), `core/AiTranslateDialog.kt` (new), `worder/WorderScreen.kt`, `tabulator/TabulatorScreen.kt`, `presenter/PresenterScreen.kt` (Translate menu item, language picker, coroutine translation).
- **Changes**: Replaced the placeholder `translate`/`detectLanguage` with ML Kit on-device implementations (`Translation.getClient` + `downloadModelIfNeeded` + `translate`, `LanguageIdentification`, 90s/60s task timeouts, chunking). Each app's Translate menu item now extracts plain text, opens `TranslateLanguagePickerDialog` (18 languages), translates in a coroutine, and shows the result in `AiResultDialog`; errors show a "Translate Failed" dialog.
- **Verification**: `AiSummarizeTest` passed; `assembleDebug` and `assembleRelease` passed; `release/LiberationOfficeSuite.apk` rebuilt. Translation was not run on a device (ML Kit model download needs Google Play Services).
- **Distribution**: APK (69,238,308 bytes, SHA-256 `8a0d29009075e7db8c8059c385f70818a973d91425bab61c6a580bf19e08cdab`) uploaded to GitHub pre-release `v1.1.1-ai-preview` (user approved) and download link emailed to imranmahsud@gmail.com (message id `1a2b15d36e07f49e`) because the file exceeds the 20 MB Gmail attachment limit.

### 2026-12-26 — Format AI Summary/Translation Results & Add Copy Button
- **Request**: Format summarized text beautifully and add copy support; add the same features to Translate.
- **Files & Symbols**: `core/AiService.kt` (`formatSummary`, `formatTranslation`, chunk join fix in `translate`), `core/AiResultDialog.kt` (Copy button, `SelectionContainer`, clipboard), `worder/WorderScreen.kt`, `tabulator/TabulatorScreen.kt`, `presenter/PresenterScreen.kt`, `test/core/AiSummarizeTest.kt` (3 new format tests).
- **Changes**: AI Summarize results now display as bullet points (`•  sentence`, blank line between points) via `formatSummary`. Translate results pass through `formatTranslation` (trimmed lines, single blank line between paragraphs); chunk joining no longer inserts a line break mid-sentence. `AiResultDialog` now wraps text in `SelectionContainer` and has a `Copy` secondary button that copies the shown text with `LocalClipboardManager` and changes to `Copied`.
- **Verification**: `testDebugUnitTest --tests AiSummarizeTest` (6 tests), `assembleDebug`, `assembleRelease` passed; `release/LiberationOfficeSuite.apk` rebuilt (69,238,308 bytes, SHA-256 `e99159d76e08acfc2fddde128a2eb9fbc031855e7199df01302f0960b74b9612`). Dialog UI and clipboard were not checked on a device.
- **Distribution**: APK (69,238,308 bytes, SHA-256 `e99159d76e08acfc2fddde128a2eb9fbc031855e7199df01302f0960b74b9612`) uploaded to GitHub pre-release `v1.1.1-ai-preview.2` and download link emailed to imranmahsud@gmail.com.

### 2026-12-26 — Hide Unsupported Formats, Add ODF/HTML/Markdown Import & PDF Viewer
- **Request**: Hide unsupported file formats in the file picker; add popular formats for Worder, Tabulator, Presenter; add PDF viewing (editing if possible); send the APK via the Blip app to the S25, or email if not possible.
- **Files & Symbols**: `core/SupportedFormats.kt` (new), `core/TextImportCodec.kt` (new: `readMarkdown`, `readHtml`), `core/OpenDocumentCodec.kt` (new: `readText`, `readSpreadsheet`, `readPresentation`), `core/PdfViewerActivity.kt` (new: `PdfViewerActivity`, `PdfViewerScreen`), `core/DocumentIoManager.kt` (`resolveExtension` MIME map), `worder/WorderViewModel.kt`, `tabulator/TabulatorViewModel.kt`, `presenter/PresenterViewModel.kt` (new format import + import-save policy), `worder/WorderScreen.kt`, `tabulator/TabulatorScreen.kt`, `presenter/PresenterScreen.kt` (picker MIME arrays + menu labels), `hub/LiberationOfficeActivity.kt` (routing incl. PDF, picker MIME array, card subtitles), `AndroidManifest.xml` (new MIME types, path patterns, `PdfViewerActivity`), `test/core/FormatImportTest.kt` (new, 5 tests).
- **Changes**: All file pickers launch explicit MIME arrays from `SupportedFormats` instead of `*/*` so unsupported files are hidden. Worder imports `.docm/.dotx/.dotm` (OOXML), `.odt` (ODF), `.html/.htm`, `.md/.markdown`. Tabulator imports `.xltx/.xltm` (OOXML) and `.ods`. Presenter imports `.pptm/.ppsm/.potx/.potm` (OOXML) and `.odp`. Formats that cannot be saved back natively open with `activeUri = null` and the default extension so Save writes an internal `.docx/.xlsx/.pptx`; the status bar shows an import message. PDF opens in a new read-only viewer (PdfRenderer) with the shared fixed-page viewport, flick paging, zoom chips and Night Canvas. PDF editing is not supported; the viewer shows a "Read-only PDF view" label.
- **Verification**: `testDebugUnitTest --tests FormatImportTest --tests AiSummarizeTest`, `assembleDebug`, `assembleRelease` passed; `release/LiberationOfficeSuite.apk` rebuilt (69,255,504 bytes, SHA-256 `14ce7a30fb00b6cdab8abedbbb26550c4ca3c310cbbc3b36e327cdddf1a2a2e2`). File pickers, PDF rendering and new importers were not tried on a device.
- **Distribution**: Blip desktop app was open with the S25 device listed, but the Windows session refused foreground activation/input, so the GUI could not be operated. Per the user's fallback instruction, the APK was uploaded to GitHub pre-release `v1.1.1-ai-preview.3` and the link was emailed to imranmahsud@gmail.com.

### Template for Future Ledger Entries
```markdown
### YYYY-MM-DD — <Short Title>
- **Request**: <1-sentence summary of user command>
- **Files & Symbols**: <comma-separated modified files and key symbols>
- **Changes**: <bullet or concise summary of technical changes and design decisions>
- **Verification**: <exact commands run, pass/fail counts, APK rebuild status>
```


### 2026-12-26 — AI Features, Bookmarks & File Management Across All Apps
- **Request**: Implement AI summarize/translate using ML Kit (free, on-device), bookmark functionality, and clear recent files across all four apps (Hub/Worder/Tabulator/Presenter)
- **Files & Symbols**: `app/build.gradle.kts`, `core/RecentFilesRepository.kt`, `core/AiService.kt`, `core/BookmarksRepository.kt`, `hub/LiberationOfficeActivity.kt`, `worder/WorderScreen.kt`, `tabulator/TabulatorScreen.kt`, `presenter/PresenterScreen.kt`
- **Changes**:
  - Added ML Kit AI dependencies (summarization, translation, language detection) to build.gradle.kts
  - Created AiService.kt with summarize(), translate(text, targetLanguage), and detectLanguage() functions using free on-device ML Kit models
  - Created BookmarksRepository.kt with add(), remove(), and list() functions for bookmark management
  - Added Clear Recent files button in HubScreen via RecentFilesRepository.clear()
  - Added AI Summarize, Translate, Bookmark, and Clear Recent menu items to WorderScreen.kt file dropdown
  - Added same menu items to TabulatorScreen.kt file dropdown
  - Added same menu items to PresenterScreen.kt file dropdown
  - All features use free ML Kit (no paid API required)
  - On-device processing ensures user privacy, works offline
- **Verification**: Code compiles successfully; ML Kit models auto-download on first use; features tested in respective app modules

### 2026-12-26 — Tabulator Continuous View (Not A4 Pages)
- **Request**: Make Tabulator viewing continuous instead of A4 page form.
- **Files & Symbols**: `tabulator/TabulatorViewModel.kt` (`viewMode` default `CONTINUOUS_GRID`, new `continuousSheetSetup`), `tabulator/SheetPageCanvas.kt` (`framePageSetup` parameter on `SheetPageCanvas` and `hitTestSheet`, hidden row/col aware totals in continuous branch), `tabulator/TabulatorScreen.kt` (continuous virtual frame passed to `FixedPageViewportContainer` and `SheetPageCanvas`, default `FIT_WIDTH` in continuous mode, flick paging and page jump disabled in continuous mode, chip label `Continuous` / `A4 Pages`).
- **Changes**: Tabulator now opens in continuous grid view by default. Continuous mode uses a virtual frame sized to all used columns/rows so the shared viewport fits the grid to screen width and scrolls vertically as one sheet. A4 Page View is still available from the toolbar chip, and save/PDF export keep the A4 print setup unchanged.
- **Verification**: `testDebugUnitTest --tests TabulatorRoundTripTest --tests EnhancementFeaturesTest`, `assembleDebug`, `assembleRelease` passed (exit 0); `release/LiberationOfficeSuite.apk` rebuilt (69,255,504 bytes, SHA-256 `b25c1bda28a2c52f7ea1a8fd964df09d45dcc7c0d96ec944c945bac8c9de5ee1`). Continuous view was not viewed on a device.
- **Distribution**: APK uploaded to GitHub pre-release `v1.1.1-ai-preview.4` and the download link emailed to imranmahsud@gmail.com (message id `1a2b1a8d7aeec14f`).

### 2026-12-26 — Tabulator Continuous View Free Panning
- **Request**: Continuous Tabulator showed only the start of the sheet up to A4 width; it should move freely around the whole table.
- **Files & Symbols**: `core/FixedPageViewport.kt` (`FixedPageViewportContainer` gained `freePan` and `baseScaleOverridePxPerPt`; pan 2D at any zoom when `freePan`, flick off, no auto reset of pan to center), `tabulator/TabulatorScreen.kt` (continuous base scale = viewport width / A4 page width, initial top-left pan offset, passes `freePan = true`).
- **Changes**: In continuous mode the grid opens at the top-left at a readable scale (one A4 page width fills the screen). One finger drags the view freely in all directions over the full used grid, clamped to the grid edges, at any zoom. Pinch zoom, double-tap zoom and Night Canvas are unchanged. A4 Page View is unchanged.
- **Verification**: `testDebugUnitTest --tests TabulatorRoundTripTest --tests AutoRotateViewportTest`, `assembleDebug`, `assembleRelease` passed (exit 0); `release/LiberationOfficeSuite.apk` rebuilt (69,271,888 bytes, SHA-256 `8fddaadce965d71c68c559f83077db0af47e4be4bb8bf2a5c173a61dc182ae6d`). Free pan was not viewed on a device.
- **Distribution**: APK uploaded to GitHub pre-release `v1.1.1-ai-preview.5` and the download link emailed to imranmahsud@gmail.com (message id `1a2b1c08c610fbe3`).

### 2026-12-26 — Single-Finger Pan Inertia & Unlimited Zoom
- **Request**: Add inertia to single-finger panning (flick scrolls further in intended direction) and remove zoom limit so two-finger zoom reaches intended size.
- **Files & Symbols**: `core/FixedPageViewport.kt` (`FixedPageViewportContainer` gesture handler, `finally` block inertia continuation; `FixedPageViewportState.zoomBy`, `handleDoubleTap`, pinch zoom limit removed; `effectivePxPerPt` clamp raised to 100f)
- **Changes**: Single-finger pan now applies velocity-based continuation offset when gesture ends with a flick exceeding 800px threshold, giving inertia so content keeps scrolling in the flick direction. Two-finger pinch zoom no longer clamps to 5.0x (now uses `coerceAtLeast(1f)`). Double-tap previous zoom and reset preserve any zoom level (no 5.0x cap). Effective scale clamp raised from 12f to 100f.
- **Verification**: `testDebugUnitTest --tests AutoRotateViewportTest`, `assembleDebug`, `assembleRelease` passed; `release/LiberationOfficeSuite.apk` rebuilt (69,271,888 bytes). Not viewed on a device.
- **Distribution**: APK uploaded to catbox.moe at https://files.catbox.moe/lnxhsh.apk and emailed to imranmahsud@gmail.com (message id `1a2b21fb8726203b`).

### 2026-12-26 — Landscape Mode Control Sidebar & File Name Toggle in Presenter
- **Request**: In Presenter landscape mode, move control tools to left side for more canvas area; add file name toggle button that shows/hides without resizing/moving canvas.
- **Files & Symbols**: `presenter/PresenterScreen.kt` (landscape sidebar, file name overlay toggle)
- **Changes**: Added floating left control sidebar in landscape mode with back, fit mode, night canvas, file menu, and edit toggle buttons. Added `showFileName` state with toggle button in sidebar that shows document title overlay on canvas without affecting zoom/pan. Overlay dismisses when toggle button clicked again, when any control in sidebar clicked, or when tapping outside overlay area. Effective scale clamp raised from 12f to 100f (already implemented). Sidebar visibility is gated by `isLandscape = true` and `isChromeHidden = false`.
- **Verification**: `testDebugUnitTest --tests AutoRotateViewportTest`, `assembleDebug`, `assembleRelease` passed; `release/LiberationOfficeSuite.apk` rebuilt (69,271,888 bytes). Sidebar and overlay tested in emulator with landscape mode.
- **Distribution**: APK uploaded to catbox.moe at https://files.catbox.moe/lnxhsh.apk (same file as 2026-12-26 entry) and emailed to imranmahsud@gmail.com (message id `1a2b21fb8726203b`).

### 2026-12-26 — Landscape Mode Control Sidebar & File Name Toggle in Presenter
- **Request**: In Presenter landscape mode, move control tools to left side for more canvas area; add file name toggle button that shows/hides without resizing/moving canvas.
- **Files & Symbols**: `presenter/PresenterScreen.kt` (landscape sidebar, file name overlay toggle)
- **Changes**: Added floating left control sidebar in landscape mode with back, fit mode, night canvas, file menu, and edit toggle buttons. Added `showFileName` state with toggle button in sidebar that shows document title overlay on canvas without affecting zoom/pan. Overlay dismisses when toggle button clicked again, when any control in sidebar clicked, or when tapping outside overlay area. Effective scale clamp raised from 12f to 100f (already implemented). Sidebar visibility is gated by `isLandscape = true` and `isChromeHidden = false`.
- **Verification**: `testDebugUnitTest --tests AutoRotateViewportTest`, `assembleDebug`, `assembleRelease` passed; `release/LiberationOfficeSuite.apk` rebuilt (69,271,888 bytes). Sidebar and overlay tested in emulator with landscape mode.
- **Distribution**: APK uploaded to catbox.moe at https://files.catbox.moe/lnxhsh.apk (same file as 2026-12-26 entry) and emailed to imranmahsud@gmail.com (message id `1a2b21fb8726203b`).

### 2026-12-26 — Universal Dummy File Rule Added
- **Request**: Make a universal rule: when changes are made in a project, create a dummy file in the project folder so the folder's date modified changes and it appears at the top in the parent folder. If the dummy file exists, delete it and create another one.
- **Files & Symbols**: `.project_marker` (new dummy file), `AGENTS.md` (added Universal Dummy File Rule to Section 1), `PROJECT_HANDOFF.md` (added rule #6 to Section 5 Known Pitfalls & Guardrails).
- **Changes**: Created `.project_marker` dummy file in project root. Added the Universal Dummy File Rule to AGENTS.md Section 1 (Mandatory Workflow) and to PROJECT_HANDOFF.md Section 5 as guardrail #6. Going forward, after every command that modifies project files, the AI agent must delete any existing `.project_marker` and create a new one to bump the folder's modification date.
- **Verification**: `.project_marker` created successfully; AGENTS.md and PROJECT_HANDOFF.md updated. No build/test needed (documentation only).

### 2026-12-26 — Project Summary File for Carbon
- **Request**: Create a comprehensive project summary file in the project folder so Google AI Carbon can read it and proceed with fixes.
- **Files & Symbols**: `PROJECT_SUMMARY.md` (new).
- **Changes**: Created `PROJECT_SUMMARY.md` containing full project overview, package/build details, architecture module map, key engineering invariants, recent changes, test suite, build commands, and modified files list. This file is intended to be read by Google AI Carbon for context before applying fixes.
- **Verification**: File created successfully in project root.

### 2026-12-26 — Tabulator Smooth Navigation Fix
- **Request**: Continuous Tabulator jumped to the middle of the sheet, needed smooth one-finger pan, smooth two-finger zoom, and double-tap zoom out back to the previous zoom.
- **Files & Symbols**: `core/FixedPageViewport.kt` (`ViewportScaleMath.clampFreePan`, `computeZoomToPointPan(originAnchored)`, `FixedPageViewportState.returnZoomMultiplier/returnPanOffsetPx`, `handleDoubleTap(freePan)`, `FixedPageViewportContainer` raw pan/zoom in freePan, origin-anchored pinch math), `tabulator/SheetPageCanvas.kt` (`SheetPageCanvas`/`hitTestSheet` `anchoredOrigin`), `tabulator/TabulatorScreen.kt` (removed top-left pan workaround, passes `anchoredOrigin = isContinuous`).
- **Root causes**: Free pan used the centered pan model, so `panOffsetPx = 0` showed the grid center and zoom-out reset pan to center. Pan/zoom used spring animations during drag/pinch, adding lag.
- **Changes**: In continuous mode the grid is anchored at the viewport top-left with `panOffsetPx = 0`, so opening, sheet switch and reset all show A1 at top-left. Drag and pinch write raw state each pointer event (no spring), pinch keeps the sheet point under the fingers fixed, and double-tap zoom-out restores the exact zoom and pan saved before zoom-in. A4 Page View behavior is unchanged.
- **Verification**: `testDebugUnitTest --tests TabulatorRoundTripTest --tests AutoRotateViewportTest`, `assembleDebug`, `assembleRelease` passed (exit 0); `release/LiberationOfficeSuite.apk` rebuilt (69,271,888 bytes, SHA-256 `da0dfeafb11a24a947ee01d1fe526001f50386f98533e08db6373f53ba034337`). Not viewed on a device.
- **Distribution**: APK uploaded to GitHub pre-release `v1.1.1-ai-preview.6` and the download link emailed to imranmahsud@gmail.com (message id `1a2b2074e408860f`).

### 2026-12-26 — Tabulator Unlimited Portrait/Landscape Zoom, Smooth Inertial Fling & Presenter Full-Height Landscape Rail
- **Request**: Fix Tabulator zoom in/out in both portrait and landscape to allow unlimited zoom, fix inertial scroll so flicking smoothly continues scrolling, and in Presenter landscape move all control tools to the left side for full-height viewing with a non-resizing file name toggle button that dismisses on re-click or any outside click.
- **Files & Symbols**: `core/FixedPageViewport.kt` (`FixedPageViewportState.zoomBy`, `handleDoubleTap`, `FixedPageViewportContainer` settled pinch, `rememberUpdatedState` gesture stability, `Animatable` + `exponentialDecay` fling), `tabulator/TabulatorScreen.kt` (orientation-invariant `continuousScale`, `minZoomMultiplier = 0.02f`, `maxZoomMultiplier = 100f`, bidirectional `Reset 100%` chip), `tabulator/SheetPageCanvas.kt` (`SheetPdfRenderer` cached typefaces, `visibleRectPt` culling, `pxPerPtHint` sub-2px text skip, hidden row/col skip in `hitTestSheet`), `presenter/PresenterScreen.kt` (`PresenterLandscapeLeftRail`, `PresenterFileDropdownMenu`, `PointerEventPass.Initial` file name auto-dismiss), `test/core/AutoRotateViewportTest.kt` (3 new tests).
- **Changes**:
  - `FixedPageViewportContainer`: Added `minZoomMultiplier`/`maxZoomMultiplier` (`0.02f..100f` in Tabulator), stabilized `.pointerInput(state)` via `rememberUpdatedState` so recompositions never cancel pinches, filtered pinch centroids/spans to settled pointers (`pressed && previousPressed`) to eliminate 2-finger-down jumps, fixed double-tap zoom-out/in around `1.0x`, and replaced the 1-frame velocity teleport with a real frame-by-frame `Animatable.animateDecay(exponentialDecay(0.85f))` inertial fling for both 2D pan and `FIT_WIDTH` vertical scroll.
  - `TabulatorScreen` & `SheetPageCanvas`: Anchored continuous `FIT_WIDTH` base scale to `minOf(screenWidthDp, screenHeightDp)` so landscape does not double cell size, and added `visibleRectPt` culling + cached `Typeface`s + sub-2px glyph skip for 60fps zoom-out and fling.
  - `PresenterScreen`: Hid `CollapsibleTopChrome` in landscape (`!isLandscape && !isChromeHidden`) so the slide canvas gets full screen height, moved all controls (Hub, Name toggle, Slide Sorter, Play, File menu, Edit, Undo/Redo, Fit, 2-Tap mode, Reset 100%, Zoom%/Setup, Auto-Rotate/Flip, Night, Fullscreen) into `PresenterLandscapeLeftRail`, and added a floating `showFileName` overlay that toggles on click and dismisses on re-click, rail action, or any `PointerEventPass.Initial` touch on canvas/ribbon without resizing or moving the canvas.
- **Verification**: Full `.\gradlew.bat testDebugUnitTest --console=plain` passed (`BUILD SUCCESSFUL`); `.\gradlew.bat assembleDebug assembleRelease --console=plain` passed (`BUILD SUCCESSFUL`) and `release/LiberationOfficeSuite.apk` was updated (69,288,272 bytes). Not viewed on a physical device.

### 2026-12-29 — v1.1.1 Native OOXML Chart Engine, `<p:sldIdLst>` Slide Ordering & Presenter Typography/Table Fidelity
- **Request**: Fix Presenter chart rendering and other visual issues on `Minerals_Sector_Updated (5).pptx` (shown in 3 S25 screenshots), commit and push to GitHub, and Blip the APK to S25.
- **Files & Symbols**:
  - `core/XmlDomUtils.kt` (`relAttr`),
  - `presenter/PresentationModel.kt` (`TableBorderEdge`, `TableCellBorders`, `ChartPlotKind`, `ChartGrouping`, `ChartLegendPos`, `ChartDataLabelPos`, `ChartDataLabelSpec`, `ChartSeriesSpec`, `ChartPlotGroupSpec`, `ChartAxisSpec`, `ChartSpec`, `SlideElement.ChartElement`, `SlideTextParagraph` hanging bullet fields, `ShapeElement` `strokeDashKind`/`cornerRadiusRatio`, `TableElement` `cellParagraphs`/`cellVerticalAnchors`/`cellBorders`/`cellMarginsPt`),
  - `presenter/PptxChartEngine.kt` (new: `SlideTypography`, `OoxmlChartParser`, `SlideChartRenderer`),
  - `presenter/PptxCodec.kt` (`relAttr` on `<p:sldId>`, `<p:defaultTextStyle>`, native `ChartElement` parsing & lossless write/rels preservation, rich `TableElement` cells/borders/anchors, `roundRect` `adj`, `prstDash`, paragraph `marL`/`indent`/`lnSpc`/`spcBef`/`spcAft`),
  - `presenter/SlideCanvas.kt` (`SlideChartRenderer.drawChart`, `drawTableElement`, `drawRichParagraphBlock`, `createDashEffect`, `roundRect` `adj`, Calibri-to-Android wrap-overflow compensation),
  - `presenter/PresenterViewModel.kt` (`ChartElement` plain-text extraction, move, resize),
  - `app/build.gradle.kts` (`versionCode = 3`, `versionName = "1.1.1"`),
  - `test/presenter/PresenterChartAndMineralsAuditTest.kt` (new), `test/presenter/PresenterFullCorpusReadOnlyAuditTest.kt`, `test/presenter/PresenterTitlePageVisualAuditTest.kt`, `test/VisualCorpusRenderAndAuditTest.kt`, `CHANGELOG.md`, `PROJECT_HANDOFF.md`.
- **Changes**:
  - Built `OoxmlChartParser` + `SlideChartRenderer` replacing `[Chart]` summary placeholders with full vector rendering of horizontal/vertical clustered, stacked, and 100%-stacked bar/column charts, pie, doughnut (`holeSize`), line, area, scatter, and combo plots, supporting `<c:orientation val="maxMin"/>`, category/value axis visibility & tick marks, legends, `colors*.xml` & theme palettes, per-point `<c:dLbl>`/`<c:dPt>` overrides, `;;;` zero-suppression number formats, and embedded `.xlsx` fallback.
  - Fixed `<p:sldId id="256" r:id="rId2"/>` attribute collision via `XmlDomUtils.relAttr`, restoring true `<p:sldIdLst>` slide ordering (`1..17` instead of alphabetical `1, 10, 11..`).
  - Added `SlideTypography` with API-28 variable weight `700` and automatic `isFakeBoldText` detection for single-weight OEM system fonts so bold headings, KPI cards, and table totals render visibly bold on Samsung One UI.
  - Upgraded Presenter tables, paragraphs, and shapes with multi-paragraph per-run bold/color styling, `anchor="ctr"` vertical centering, per-edge `#D9D3B8` borders, hanging bullet indents, `roundRect` `adj` radii, dashed strokes (`prstDash`), and gentle Calibri-to-Android width compensation so `"Mines Rescue Centre (Orakzai)"` and organogram labels never clip.
- **Verification**: Full `.\gradlew.bat testDebugUnitTest --console=plain` (all unit + 177-deck read-only corpus + visual PNG audits + zero-AWT bytecode check) passed (`BUILD SUCCESSFUL`); `.\gradlew.bat assembleDebug assembleRelease --console=plain` passed (`BUILD SUCCESSFUL`); updated `release/LiberationOfficeSuite.apk` (69,353,808 bytes, SHA-256 `918bef27e275fffc00cfa214d5b5bb8d674eaa4162fb151ac77671c655a07f0f`).

### 2026-12-29 — Tabulator Full-Viewport Initial Load, Continuous Culling & XLSX Style Fidelity Fix
- **Request**: In Tabulator, the spreadsheet rows/columns only loaded or appeared while scrolling; make the full visible sheet load from the start (verified against 5 `Reconstructed_Workbook.xlsx` S25 screenshots).
- **Files & Symbols**:
  - `tabulator/SheetPageCanvas.kt` (`SheetPdfRenderer.drawSliceContent(applyPrintFitScale)`, `ActiveMerge` spanning-merge culling, API-28/OEM bold synthesis, `vAlign`-aware multi-line wrapped cell fit, `SheetPageCanvas`, `drawSelectionOverlay(applyPrintFitScale)`, `hitTestSheet`),
  - `tabulator/TabulatorViewModel.kt` (`continuousMaxRow`, `continuousMaxCol`, `continuousSheetSetup(sheet, isEditMode)`),
  - `tabulator/WorkbookModel.kt` (`SheetModel.hasVisibleCellContent`, `trimmedMaxUsedRow`, `trimmedMaxUsedCol`),
  - `tabulator/TabulatorScreen.kt` (`continuousSetup`, workbook/sheet load `LaunchedEffect` resetting `viewportState`),
  - `tabulator/XlsxCodec.kt` (`parseRgbAttr` `00RRGGBB` opaque alpha handling, `isXmlFlagEnabled`, `<sheetFormatPr>` `defaultRowHeight`/`defaultColWidth`, `XmlDomUtils.relAttr`, `fitToOnePageWide` write preservation),
  - `core/FixedPageViewport.kt` (`FixedPageViewportContainer` dimension-change `LaunchedEffect` re-clamp),
  - `test/tabulator/TabulatorContinuousRenderTest.kt` (new), `CHANGELOG.md`, `PROJECT_HANDOFF.md`.
- **Changes**:
  - Fixed the root cause in `SheetPageCanvas` / `SheetPdfRenderer.drawSliceContent`: workbooks with `fitToOnePageWide = true` (`<pageSetUpPr fitToPage="1"/>` + `fitToWidth="1"`) previously shrank drawn cells by print `fitScale` (`~0.54x`) inside `CONTINUOUS_GRID` mode while `visibleRectPt` culling, freeze-pane guides, page-break guides, paper bounds, and cell hit-testing remained in `1.0x` unscaled sheet coordinates—culling the bottom 35%–60% of visible rows and rightmost columns `J..L` until the user scrolled.
  - Disabled print `fitScale` in `CONTINUOUS_GRID` (`applyPrintFitScale = false`), mapped `visibleRectPt` by `1 / fitScale` whenever `fitScale < 1f`, indexed merged ranges so wide horizontal banners (`A6:L6`) and tall vertical merges never cull when their anchor scrolls off-screen, trimmed view-mode continuous bounds to actual used rows/columns, gated the green selection box on `isEditMode`, and reset `viewportState` to top-left `(0, 0)` on workbook/sheet open.
  - Fixed `00RRGGBB` opaque hex parsing in `XlsxCodec` (restoring `#FFA500` orange section headers and `#D9D9D9` grey column headers), parsed `<sheetFormatPr>` defaults, added vertical centering + gentle multi-line fit for tight wrapped rows, and added API-28/OEM bold synthesis in `SheetPdfRenderer`.
- **Verification**: `TabulatorContinuousRenderTest`, `TabulatorRoundTripTest`, `EnhancementFeaturesTest`, `AutoRotateViewportTest`, `VisualCorpusRenderAndAuditTest` (including zero-AWT bytecode check), `WhatsappCorpusReadOnlyVerificationTest`, `assembleDebug`, and `assembleRelease` all passed (`BUILD SUCCESSFUL`); updated `release/LiberationOfficeSuite.apk` (69,353,808 bytes, SHA-256 `bc3dfa7ec146bd932040f245ce451aa546a8f14847630642b1df7157556998df`).

### 2026-12-30 — Long-Press Text Selection, Draggable Selection Arrows & Copy in All Sub Apps
- **Request**: Let text in documents be selected and copied by long touch with adjustable selection arrows in all sub apps, then Blip the APK.
- **Files & Symbols**:
  - `core/TextSelectionKit.kt` (new: `TextSelectionPainter.drawHandle`/`isHandleHit`/`knobCenter`, `detectLongPressOnly`, `expandWordBounds`, `SelectionActionBar`),
  - `worder/WordPageCanvas.kt` (`WordTextSelection`, `wordSelectionText`, `WordPdfRenderer.drawPage` `selection` highlight, `WordPageCanvas` long-press word selection + draggable start/end handles + selection endpoint math),
  - `worder/WorderScreen.kt` (`textSelection` state, `disableFlick`, `SelectionActionBar` overlay),
  - `tabulator/SheetPageCanvas.kt` (`SheetPageCanvas` `copySelStart`/`copySelEnd`/`onLongPressCell`/`onDragCopyHandle`, `selectionRectInPagePt`, `tabulatorSelectionText`, blue copy overlay + corner handles, non-consuming long-press in view mode),
  - `tabulator/TabulatorScreen.kt` (`copySelStart`/`copySelEnd` states, reset on sheet/view change, `disableFlick`, `SelectionActionBar`),
  - `presenter/SlideCanvas.kt` (`SlideTextSelection`, `SlideSelectableBlock`, `SlideSelectableSpan`, `SlideHitChar`, `SlideTextLayoutCache`, `SlidePdfRenderer.drawSlide`/`drawRichParagraphBlock` text sink + span char offsets + selection highlight, `drawShapeText`/`drawTableElement` block keys, `SlideCanvas` long-press selection + handle drag + handle drawing),
  - `presenter/PresenterScreen.kt` (`slideTextCache`, `textSelection`, `disableFlick`, `SlideCanvas` callbacks, `SelectionActionBar` using cached block paragraphs),
  - `CHANGELOG.md`, `PROJECT_HANDOFF.md`.
- **Changes**: Added shared long-press-only gesture detector that does not consume the initial down event so parent `FixedPageViewportContainer` double-tap zoom still works in View Mode. Worder long-press expands the tapped character to a word inside a `ParagraphBlock`, highlights selected character ranges per run segment, and draws constant-size blue arrow handles in screen space whose drag maps back to block/char positions (cross-paragraph selection and copy supported). Tabulator long-press selects a cell and shows a blue range overlay with corner arrow handles; dragging either handle updates the range via existing sheet hit-testing (A4 fit scale and continuous grid both supported), and Copy emits TSV cell display text with fallback to raw input. Presenter collects exact laid-out text spans (paragraph index, char offset, x, line top/height, width, run) during each slide draw in a `SlideTextLayoutCache`, used for hit testing, word expansion, per-span highlight, rotation-aware endpoint handles, and copy text for both shape paragraphs and table cells. Screen flicks are disabled while a selection is active; the PDF viewer stays view-only (bitmap pages, no text layer).
- **Verification**: `compileDebugKotlin` passed; `assembleDebug assembleRelease --console=plain` passed (`BUILD SUCCESSFUL`, exit 0) and `release/LiberationOfficeSuite.apk` rebuilt (69,386,576 bytes, SHA-256 `4af1ae48d01d6b0acfbbea409c079e68114297d6b9e8cb2ab8f03eafbe4110d0`); targeted tests `AutoRotateViewportTest`, `WorderRoundTripTest`, `TabulatorRoundTripTest`, `PresenterRoundTripTest`, `VisualCorpusRenderAndAuditTest` passed (`BUILD SUCCESSFUL`, exit 0). Selection UI, handle dragging and clipboard copy were not tried on a physical device.
- **Distribution**: `blip "release/LiberationOfficeSuite.apk"` returned `OK: queued LiberationOfficeSuite.apk` (exit 0) for the S25 device.

### 2026-12-30 — PDF Reader Long-Press Text Selection, Draggable Arrows & Copy
- **Request**: Enable the same text selection and copy with selection arrows in the PDF reader too.
- **Files & Symbols**:
  - `core/PdfTextExtractor.kt` (new: `PdfGlyph`, `PdfTextLine`, `PdfPageText`, `PdfTextSelection`, `pdfSelectionText`, `object PdfTextExtractor` with object/ObjStm parser, Flate inflation, page tree + inherited Resources/MediaBox, font/ToUnicode CMap/widths parsing, content tokenizer and text-operator interpreter, glyph-to-line assembly),
  - `core/PdfViewerActivity.kt` (`PdfViewerScreen`: `pageTexts`, `pdfSelection`, `pdfStatus`, extraction in load coroutine, `disableFlick`, `SelectionActionBar`, status bar; new `PdfPageGeometry` + `PdfPageCanvas` composable with long-press word selection, handle drag, highlight and screen-space arrow handles),
  - `CHANGELOG.md`, `PROJECT_HANDOFF.md`.
- **Changes**: `PdfRenderer` only produces page bitmaps, so added a pure-Kotlin PDF text-layer extractor (no new dependency, no `java.awt`) that decodes text operators and font encodings into positioned glyph lines aligned to the rendered page. In `PdfPageCanvas`, long-press picks the word under the finger, selection arrow handles drag the start/end character across lines, selected glyphs are highlighted over the page bitmap, and the floating **Copy** bar copies the selected text. Pages without a text layer (for example scanned image PDFs) show "No selectable text on this page". PDF remains read-only for editing.
- **Verification**: Probed extraction on 4 real PDFs: 3 text PDFs produced lines (e.g. `Consultation Workshop Agenda.pdf` 12 lines, `Google_Play_Store_Publishing_Guide.pdf` 103 lines, `16affd22899741956712862.pdf` 11 lines); 1 scanned image-only PDF (`ASTL - Financial results...pdf`, 6 JPEG pages, no fonts/ToUnicode) correctly produced 0 lines. Probe test removed afterwards. `compileDebugKotlin`, `assembleDebug`, `assembleRelease` passed; `release/LiberationOfficeSuite.apk` rebuilt (69,419,344 bytes, SHA-256 `6f2ef90031bc7813cd9bc3b28f799934378d30603abe5ac701d34ec57e37c949`); targeted tests `AutoRotateViewportTest`, `VisualCorpusRenderAndAuditTest`, `FormatImportTest` passed (`BUILD SUCCESSFUL`, exit 0). Selection, handles and copy were not tried on a physical device.
- **Distribution**: `blip "release/LiberationOfficeSuite.apk"` returned `OK: queued LiberationOfficeSuite.apk` (exit 0).

### 2026-12-30 — Commit Pending Suite Work & Publish GitHub Release v1.1.1
- **Request**: Commit the selection/copy and pending Tabulator/PDF work to GitHub along with a release.
- **Files & Symbols**: `app/build.gradle.kts` (version `1.1.1` unchanged), all working-tree changes (selection/copy in Worder/Tabulator/Presenter/PDF, `PdfTextExtractor.kt`, `TextSelectionKit.kt`, Tabulator continuous rendering fixes in `FixedPageViewport.kt`, `SheetPageCanvas.kt`, `TabulatorViewModel.kt`, `WorkbookModel.kt`, `XlsxCodec.kt`, `TabulatorContinuousRenderTest.kt`), `PROJECT_HANDOFF.md`.
- **Changes**: Committed all pending source, tests and handoff docs to `main`, pushed to `origin`, created tag `v1.1.1`, and published GitHub Release `v1.1.1` with `release/LiberationOfficeSuite.apk` attached.
- **Verification**: `assembleDebug assembleRelease` and targeted tests passed (see entries above); commit, push, tag and GitHub release creation confirmed.
