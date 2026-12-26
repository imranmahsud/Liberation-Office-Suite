# Liberation Office Suite — Project Technical Handoff & Change Ledger

> **For AI Models & Contributors:** Read this document first before opening Kotlin source files. It maps every module, symbol, coordinate invariant, gesture state machine, codec rule, test suite, and historical change. **After every command that modifies project files, update Sections 1–5 if structure/contracts changed and append a dated entry to Section 6.**

---

## 1. Complete Module, File & Symbol Map

### Build & Manifest Overview
- **Gradle Config** (`app/build.gradle.kts`): `namespace = "com.liberation.office"`, `applicationId = "com.liberation.office"`, `versionCode = 2`, `versionName = "1.1.0"`, `minSdk = 26`, `targetSdk = 35`, `compileSdk = 36`, Java/Kotlin `17`, Compose BOM `2024.10.01`, Apache POI `5.2.5` (`poi` + `poi-scratchpad`). Release signing reads `keystore.properties` (gitignored) or `LIBERATION_STORE_*` environment variables, falling back to debug signing if absent.
- **Manifest** (`app/src/main/AndroidManifest.xml`): `LiberationApplication` (`largeHeap="true"`), `FileProvider` (`${applicationId}.fileprovider`), and 4 launcher activities with isolated `taskAffinity` values:
  1. `hub.LiberationOfficeActivity` (Suite Hub)
  2. `tabulator.TabulatorActivity` (`.xlsx`, `.xls`, `.xlsm`, `.csv`, `.tsv`)
  3. `worder.WorderActivity` (`.docx`, `.doc`, `.rtf`, `.txt`)
  4. `presenter.PresenterActivity` (`.pptx`, `.pptxx`, `.ppt`, `.ppsx`, `.pps`)

### `app/src/main/kotlin/com/liberation/office/`

#### `LiberationApplication.kt` (11 lines)
- `LiberationApplication : Application()` — Application class; delegates sample seeding to `SampleSuiteSeeder.ensureSeeded(this)` on startup.

#### `core/` — Shared Engine, Viewport, OOXML, PDF & Toolbars
| File | Lines | Key Symbols & Role |
| --- | --- | --- |
| `AutoRotateController.kt` | 86 | `object AutoRotateController` — Sensor auto-rotate `StateFlow` + manual Portrait/Landscape orientation lock flip without recreating document state. |
| `CommonToolbars.kt` | 480 | `AutoRotatePill`, `UndoRedoButtons`, `PageFormatBadge`, `ColorPaletteRow`, `PageSetupDialog`, `CollapsibleTopChrome`, `FloatingRestoreChromePill`, `ChromeToolChip` — Safe-inset-aware 42dp top bar, expandable tools drawer, fullscreen restore pill. |
| `DocumentBitmapCache.kt` | 70 | `object DocumentBitmapCache` — 48 MB `LruCache<String, Bitmap>` (`MAX_EDGE_PX = 1600`) downsampling images once off the draw loop. |
| `DocumentIoManager.kt` | 169 | `enum ContainerKind`, `object DocumentIoManager` — SAF URI streaming to cache files, container sniffing (`OOXML_ZIP`, `OLE2_BINARY`, `RTF`, `TEXT`), internal docs/exports dirs, `FileProvider` sharing. |
| `FixedPageViewport.kt` | 551 | `enum ViewportFitMode`, `object ViewportScaleMath`, `enum DoubleTapZoomMode`, `class FixedPageViewportState`, `rememberFixedPageViewportState`, `FixedPageViewportContainer`, `PhysicalPageRuler` — Stationary page viewport, 2-finger pinch zoom, 1-finger 2D zoomed pan, double-tap Default/Previous zoom, unzoomed flick pager. |
| `ImageSource.kt` | 38 | `sealed class ImageSource` (`Bytes`, `ZipRef`) — Lazy image byte source with collision-free `cacheKey`. |
| `LiberationTheme.kt` | 45 | `object LiberationColors`, `LiberationTheme` — Dark slate UI palette and per-app accent colors (`SuiteCyan`, `TabulatorAccent`, `WorderAccent`, `PresenterAccent`). |
| `NightCanvasMode.kt` | 61 | `object NightCanvasController`, `object NightCanvasFilter`, `Modifier.nightCanvasFilter` — Non-destructive draw-time `ColorMatrix` inversion (`#FFFFFF -> #171C23`, `#000000 -> #E6EBF2`). |
| `OfficeMetadataSanitizer.kt` | 225 | `enum OfficeAppKind`, `data class DocumentMetrics`, `object OfficeMetadataSanitizer` — Strips library/template artifacts, injects realistic `TotalTime` & counts, sets Windows Office `AppVersion` `16.0000` / `16.0300`. |
| `OoxmlPackage.kt` | 174 | `class OoxmlPackage` — Dual-mode OOXML ZIP container (in-memory `LinkedHashMap` or read-only disk `ZipFile` streaming) preserving untouched parts byte-for-byte. |
| `PageSetupSpec.kt` | 184 | `enum PaperSizePreset`, `enum PageOrientation`, `data class MarginsPt`, `data class PageSetupSpec`, `object UnitConv` — Physical paper dimensions (`A4_PORTRAIT_WORD`, `A4_PORTRAIT_EXCEL`, `A4_LANDSCAPE_SLIDE`) and unit conversions. |
| `PdfExportEngine.kt` | 34 | `object PdfExportEngine` — Multi-page vector `PdfDocument` export matching `PageSetupSpec` points exactly. |
| `RecentFilesRepository.kt` | 73 | `enum SuiteDocumentType`, `data class RecentDocumentEntry`, `object RecentFilesRepository` — SharedPreferences-backed recent files list. |
| `SampleSuiteSeeder.kt` | 236 | `object SampleSuiteSeeder` — First-run seeder for sample `.xlsx`, `.xls`, `.docx`, `.doc`, `.pptx` A4 documents. |
| `XmlDomUtils.kt` | 111 | `object XmlDomUtils` — Namespace-aware DOM parser/serializer and local-name element helpers. |

#### `hub/` — Unified Launcher
| File | Lines | Key Symbols & Role |
| --- | --- | --- |
| `LiberationOfficeActivity.kt` | 245 | `class LiberationOfficeActivity`, `HubScreen`, `SuiteAppCard` — App cards, device file picker, recent files list, extension-based activity routing. |

#### `presenter/` — Presentations (`.pptx`, `.pptxx`, `.ppsx`, `.ppt`, `.pps`)
| File | Lines | Key Symbols & Role |
| --- | --- | --- |
| `PresentationModel.kt` | 326 | `enum TextVerticalAnchor`, `enum ShapeKind`, `sealed class CustomPathCmd`, `data class CustomGeometrySpec`, `enum SlideTransitionKind`, `data class SlideTransitionSpec`, `sealed class SlideBackgroundSpec`, `data class SlideTextParagraph`, `sealed class SlideElement` (`ShapeElement`, `ImageElement`, `TableElement`), `data class ThemePalette`, `data class SlideModel`, `data class PresentationDeck`. |
| `PptxCodec.kt` | 2346 | `object PptxCodec` — ECMA-376 `.pptx`/`.pptxx`/`.ppsx` reader and lossless writer (masters, layouts, themes, `clrMap`, `grpSp` transforms, `custGeom`, `blipFill`, `oleObj`, SmartArt, EMF raster extraction). |
| `PptBinaryCodec.kt` | 856 | `object PptBinaryCodec` — Pure-integer OLE2/HSLF `.ppt`/`.pps` reader & updater (no `java.awt.*`). |
| `PresenterActivity.kt` | 52 | `class PresenterActivity` — Entry activity handling `VIEW`/`EDIT` intents. |
| `PresenterScreen.kt` | 599 | `PresenterScreen`, `SlideChip` — Top chrome, zoom/fit/double-tap chips, Edit Mode ribbon, Slide Sorter sheet, Notes/Shapes/Setup dialogs. |
| `PresenterViewModel.kt` | 427 | `class PresenterViewModel` — Deck state, 50-step undo/redo, slide/element CRUD, PDF export, save/open. |
| `SlideCanvas.kt` | 902 | `object SlidePdfRenderer`, `SlideCanvas` — Clipped slide renderer (backgrounds, shapes, custom paths, cropped/flipped/clipped images, merged tables, text autofit) + Edit Mode hit-testing & drag. |
| `SlideshowOverlay.kt` | 202 | `SlideshowOverlay` — Fullscreen presentation overlay with `FixedPageViewportContainer` zoom/pan + S-Pen/finger ink annotation layer + speaker notes. |

#### `tabulator/` — Spreadsheets (`.xlsx`, `.xlsm`, `.xls`, `.csv`, `.tsv`)
| File | Lines | Key Symbols & Role |
| --- | --- | --- |
| `WorkbookModel.kt` | 248 | `CellCoord`, `CellHAlign`, `CellVAlign`, `BorderWeight`, `CellBordersSpec`, `CellStyleSpec`, `CellValue`, `CellData`, `MergedRange`, `CondRuleOperator`, `ConditionalFormatRule`, `ChartKind`, `SheetChart`, `PrintPageSetup`, `SheetModel`, `WorkbookModel`. |
| `FormulaEngine.kt` | 944 | `FormulaAuditIssue`, `object FormulaEngine` — 75+ Excel functions, range/dependency evaluation, `auditWorkbookErrors`. |
| `NumberFormatEngine.kt` | 132 | `object NumberFormatEngine` — Currency, percentage, comma, and date formatting. |
| `XlsxCodec.kt` | 834 | `object XlsxCodec` — OOXML `.xlsx`/`.xlsm` reader & lossless writer (sharedStrings, styles, theme colors, merges, freeze panes, print setup). |
| `XlsBinaryCodec.kt` | 411 | `object XlsBinaryCodec` — Pure-integer BIFF8 `.xls` reader & writer via POI HSSF without `HSSFPalette`/`java.awt`. |
| `CsvCodec.kt` | 108 | `object CsvCodec` — RFC-4180 `.csv`/`.tsv` reader & writer. |
| `SheetPageCanvas.kt` | 814 | `object SheetPdfRenderer`, `SheetPageCanvas` — `A4_PAGE_LAYOUT` & `CONTINUOUS_GRID` rendering, text spill, borders, freeze pane guides, charts, cell hit-testing. |
| `TabulatorActivity.kt` | 52 | `class TabulatorActivity` — Entry activity handling `VIEW`/`EDIT` intents. |
| `TabulatorScreen.kt` | 912 | `TabulatorScreen`, `RibbonChip` — Formula bar, zoom/fit/double-tap chips, 3-tab edit ribbon, freeze/banding/filter/audit/chart dialogs, sheet switcher. |
| `TabulatorViewModel.kt` | 682 | `enum TabulatorViewMode`, `class TabulatorViewModel`, `SheetPageSlice`, `object SheetPaginator` — Workbook state, pagination, sorting, autofill, filtering, banding, freeze panes, undo/redo. |

#### `worder/` — Word Processor (`.docx`, `.doc`, `.rtf`, `.txt`)
| File | Lines | Key Symbols & Role |
| --- | --- | --- |
| `DocumentModel.kt` | 166 | `TextAlignMode`, `ListKind`, `ParagraphStyleId`, `TextRunSpec`, `sealed class BlockElement`, `HeaderFooterSpec`, `WordDocumentModel`. |
| `PaginationEngine.kt` | 550 | `CaretPosition`, `PositionedRunSegment`, `sealed class PageElementLayout`, `PaginatedPage`, `DocumentOutlineItem`, `TextMetricsMeasurer`, `TypographicTextMeasurer`, `AndroidPaintTextMeasurer`, `object PaginationEngine` — Fixed-page pagination & `extractOutline`. |
| `DocxCodec.kt` | 735 | `object DocxCodec` — OOXML `.docx` reader & lossless writer (paragraphs, runs, tables, images, page setup, headers/footers). |
| `DocBinaryCodec.kt` | 342 | `object DocBinaryCodec` — OLE2 HWPF `.doc`, `.rtf`, and `.txt` reader & RTF writer. |
| `WordPageCanvas.kt` | 356 | `object WordPdfRenderer`, `WordPageCanvas` — 1-page & 2-page spread (`22f` pt gap) rendering, caret, formatting marks (`¶`), caret hit-testing. |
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

- **Presenter Image & Layout Pipeline (`PptxCodec.kt`, `PptBinaryCodec.kt`, `SlideCanvas.kt`, `PresentationModel.kt`, `OoxmlPackage.kt`)**:
  - `SlidePdfRenderer.drawSlide` clips background + slide elements strictly to `(0f, 0f, w, h)` and draws Edit Mode 8-handle selection boxes after `canvas.restore()`.
  - `SlideElement.ImageElement` stores `flipH`, `flipV`, signed `cropLeftPct..cropBottomPct`, `fillLeftPct..fillBottomPct`, `clipShapeKind`, `clipCustomGeometry`, and full-field `equals`/`hashCode`.
  - `drawCroppedBitmap` maps signed `srcRect` crops (`-2.0f..0.98f`) and `fillRect` insets proportionally inside `(x, y, w, h)` with `Paint.FILTER_BITMAP_FLAG`, respecting `flipH`/`flipV` and preset/custom `clipPath`.
  - `PptxCodec` resolves `<p:pic>` `<p:ph>` placeholder bounds via `resolvePlaceholderDefaults`, collects `<p:ph>` across all `spTree` elements (`sp`, `pic`, `graphicFrame`) into `overriddenPhKeys`, suppresses layout media-placeholder prompts, composes nested/rotated/flipped `<p:grpSp>` via `applyGroupPostTransform`, extracts `<p:oleObj>` fallback `<p:pic>`, handles `AlternateContent` (`a14` Choice vs `p14`/`v` Fallback + `<a14:m>` math text), resolves SmartArt per-diagram `.rels` & slide-space coordinates, and extracts EMF embedded DIBs (`EMR_STRETCHDIBITS` 81, `EMR_SETDIBITSTODEVICE` 80, `EMR_BITBLT` 76) + segment-walked JPEGs.
  - `PptBinaryCodec` decodes both 8-byte (`recordSize <= 16`) and 16-byte (`recordSize > 16`) `EscherClientAnchorRecord`s, rotation (`prop 4`), signed crops (`props 256..259`), `FLAG_FLIPHORIZ`/`FLAG_FLIPVERT`, and `FILL__BLIP` (`prop 390`).
  - `OoxmlPackage.getImageSource` and `PptBinaryCodec` include `contentHashCode()` in `ImageSource.Bytes` keys to prevent cache collisions across decks.
- **Tabulator & Worder**:
  - Tabulator: `SheetPaginator` computes `SheetPageSlice`s against `PrintPageSetup`; `SheetPdfRenderer` handles single-line text spill, conditional formatting, freeze pane guides, and column/pie charts; `TabulatorViewModel` supports `freezeTopRow`, `freezeFirstColumn`, `toggleFreezeAtSelection`, `applyAlternatingRowBanding`, `applyColumnFilter`, and `FormulaEngine.auditWorkbookErrors`.
  - Worder: `PaginationEngine.paginate` produces word-token `PositionedRunSegment`s for exact justification and `extractOutline` builds heading navigation items; `WordPageCanvas` renders 1-page or 2-page spreads (`22f` pt gap).

---

## 4. Test Suite & Verification Matrix

| Test Class | Scope |
| --- | --- |
| `core/AutoRotateViewportTest.kt` | Portrait/landscape fit scale, `computeZoomToPointPan`, `DoubleTapZoomMode` (`PREVIOUS_ZOOM` vs `DEFAULT_ZOOM`), `resetToFit` preservation, 2D pan bounds clamping. |
| `presenter/PresenterImagePlacementTest.kt` | `<p:pic>` `<p:ph>` inheritance & prompt suppression, rotated/flipped `<p:grpSp>`, `<p:oleObj>` fallback `<p:pic>`, EMF `EMR_STRETCHDIBITS` DIB->BMP extraction, DFC Schemes Slides 22 & 26 bounds. |
| `presenter/PresenterRoundTripTest.kt` | A4 Landscape default, `.pptxx`/`.pptx` write + reload round-trip, `OfficeMetadataSanitizer` check. |
| `presenter/PresenterFullCorpusReadOnlyAuditTest.kt` | Read-only parse audit of all 177 `.ppt`/`.pptx`/`.pptxx`/`.pps`/`.ppsx` files in `D:\WhatsappDataSynced\WhatsApp Documents` (skipped if folder absent). |
| `presenter/PresenterTitlePageVisualAuditTest.kt` | Headless JVM `Graphics2D` render + occlusion + contrast + prompt-leak audit across all 177 corpus presentations (skipped if folder absent). |
| `tabulator/TabulatorRoundTripTest.kt` | A4 Portrait `.xlsx` & `.xls` round-trip, formula evaluation, metadata sanitization. |
| `worder/WorderRoundTripTest.kt` | A4 Portrait `.docx` & `.doc` round-trip, pagination, metadata sanitization. |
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
