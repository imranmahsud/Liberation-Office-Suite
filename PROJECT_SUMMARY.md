# Liberation Office Suite — Project Summary for Carbon

## Overview
Liberation Office Suite is a native Android office suite supporting `.docx`, `.xlsx`, `.pptx`, `.pdf`, and other formats. Built with Kotlin + Jetpack Compose, it includes four main apps: Hub, Tabulator (spreadsheets), Worder (word processor), and Presenter (presentations).

## Package & Build
- **Namespace/Application ID**: `com.liberation.office`
- **Version**: `1.1.0` (`versionCode: 2`, `versionName: "1.1.0"`)
- **Min SDK**: 26, **Target SDK**: 35
- **Compile SDK**: 36
- **Release signing**: `keystore.properties` env vars (`LIBERATION_STORE_*`), fallback to debug signing
- **Build command**: `.\gradlew.bat assembleDebug assembleRelease`

## Architecture Modules

### `core/` — Shared Engine
- **FixedPageViewport.kt**: Viewport/gesture engine (pinch zoom, 1-finger pan, double-tap zoom, inertia, fit modes)
- **AutoRotateController.kt**: Sensor auto-rotate + orientation lock without state loss
- **OfficeMetadataSanitizer.kt**: Strips library artifacts, injects `AppVersion 16.0000/16.0300`
- **OoxmlPackage.kt**: Lossless OOXML ZIP container (in-memory or disk streaming)
- **PageSetupSpec.kt**: Physical paper layout (`A4_PORTRAIT`, `A4_LANDSCAPE_SLIDE`, margins, unit conversions)
- **NightCanvasMode.kt**: Non-destructive `ColorMatrix` inversion
- **AiService.kt**: Extractive summarizer + ML Kit translate/detect language
- **DocumentIoManager.kt**: SAF URI streaming, container sniffing, FileProvider sharing
- **SupportedFormats.kt**: Extension/MIME picker lists per app

### `tabulator/` — Spreadsheets (`.xlsx`, `.xlsm`, `.xls`, `.csv`, `.tsv`)
- **TabulatorScreen.kt**: UI with zoom/fit chips, 3-tab ribbon, sheet switcher, continuous view
- **TabulatorViewModel.kt**: `CONTINUOUS_GRID` default view mode, pagination, freeze panes, filtering, banding
- **SheetPageCanvas.kt**: A4 page layout + continuous grid rendering, charts, freeze guides
- **XlsxCodec.kt / XlsBinaryCodec.kt**: Lossless OOXML + BIFF8 readers/writers

### `worder/` — Word Processor (`.docx`, `.doc`, `.rtf`, `.txt`)
- **WorderScreen.kt**: IME bar, zoom/fit chips, 2-page spread, outline sheet, Find & Replace
- **WorderViewModel.kt**: Caret editing, run/paragraph styling, table/image insertion, undo/redo
- **DocxCodec.kt / DocBinaryCodec.kt**: OOXML + OLE2 readers/writers

### `presenter/` — Presentations (`.pptx`, `.pptxx`, `.ppsx`, `.pps`, `.ppt`)
- **PresenterScreen.kt**: Top chrome, zoom/fit/double-tap chips, Edit Mode ribbon, Slide Sorter, Notes
- **PresenterViewModel.kt**: Deck state, 50-step undo/redo, slide/element CRUD, PDF export
- **SlideCanvas.kt**: Renderer with backgrounds, shapes, custom paths, cropped/flipped images, merged tables, text autofit
- **SlideshowOverlay.kt**: Fullscreen overlay with zoom/pan + ink annotation layer
- **PptxCodec.kt**: ECMA-376 `.pptx`/`.pptxx`/`.ppsx` reader/writer (masters, layouts, themes, SmartArt, EMF)
- **PptBinaryCodec.kt**: OLE2/HSLF `.ppt`/`.pps` reader/writer

### `hub/` — Unified Launcher
- **LiberationOfficeActivity.kt**: App cards, device file picker, recent files, extension-based routing

## Key Invariants (AGENTS.md Rules)
1. **Zero `java.awt.*` / `javax.imageio.*` / `HSSFPalette` / `HSSFColor`** in `app/src/main` — enforced via bytecode audit
2. **Corpus invariance**: `D:\WhatsappDataSynced\WhatsApp Documents` must never be opened for writing
3. **Fixed physical paper layout**: A4 Portrait (595.28×841.89 pt) for Tabulator/Worder; A4 Landscape (841.89×595.28 pt) for Presenter
4. **Lossless OOXML round-trip**: Modify only targeted XML parts; preserve themes, masters, charts, drawings, macros, custom XML byte-for-byte
5. **Clean file metadata**: No third-party library tags, stale 2013 timestamps, zeroed metrics; no AI/automated generation comments
6. **Touch gesture contract**: Never consume single-finger events before `touchSlop` exceeded; horizontal flick turns pages only when unzoomed (`userZoomMultiplier <= 1.02f`)

## Recent Changes (v1.1.0)
- Removed 5.0x zoom cap (`coerceIn→coerceAtLeast` in `FixedPageViewport.kt` + `TabulatorScreen.kt`)
- Inertia: velocity-based continuation offset (>200px/s threshold) clamped to page bounds in `FixedPageViewport.kt`
- Presenter landscape: floating left control sidebar (back, fit, night, file menu, edit toggle)
- File name toggle: overlay shows/hides document title without resizing/moving canvas
- AutoRotateViewportTest passes
- Release APK: 69,271,888 bytes at `release/LiberationOfficeSuite.apk`

## Test Suite
| Test Class | Scope |
|---|---|
| `core/AutoRotateViewportTest.kt` | Fit scale, zoom-to-point, double-tap modes, 2D pan bounds |
| `presenter/PresenterImagePlacementTest.kt` | PPTX image placement, SmartArt, EMF extraction |
| `presenter/PresenterRoundTripTest.kt` | A4 Landscape round-trip, metadata sanitization |
| `tabulator/TabulatorRoundTripTest.kt` | A4 Portrait round-trip, formulas, sanitization |
| `worder/WorderRoundTripTest.kt` | A4 Portrait round-trip, pagination, sanitization |
| `VisualCorpusRenderAndAuditTest.kt` | Zero-AWT bytecode check on compiled classes |
| `EnhancementFeaturesTest.kt` | NightCanvas, PaginationOutline, freeze panes, banding, column filter |

## Build & Verification Commands (PowerShell 5.1)
- **Targeted test**: `.\\gradlew.bat testDebugUnitTest --tests "com.liberation.office.core.AutoRotateViewportTest" --console=plain`
- **Full test suite**: `.\\gradlew.bat testDebugUnitTest --console=plain`
- **Build APKs**: `.\\gradlew.bat assembleDebug assembleRelease --console=plain; if ($LASTEXITCODE -eq 0) { Copy-Item "app\\build\\outputs\\apk\\release\\app-release.apk" "release\\LiberationOfficeSuite.apk" -Force }`

## Files Modified (Latest Session)
- `presenter/PresenterScreen.kt`: Landscape sidebar, file name overlay toggle, pointerInput tap-to-dismiss
- `core/FixedPageViewport.kt`: Removed zoom caps, velocity-based inertia, clamped pan/zoom
- `app/src/main/...`: All code changes verified via `assembleDebug` + `assembleRelease` passing
- `PROJECT_HANDOFF.md`: Updated with new ledger entries