# Changelog

## Unreleased — PDF Reader Text Selection & Copy (2026-12-30)

- **PDF text selection**: The PDF reader now supports long-press word selection on pages that contain text. Drag the blue arrows to adjust the selection, and tap **Copy** on the floating bar to copy the text. Scanned image-only PDF pages show a short "No selectable text on this page" message. PDF files remain read-only.

## Unreleased — Long-Press Text Selection & Copy in Worder, Tabulator, Presenter (2026-12-30)

- **Select and copy text in all three apps**: Long-press text in a document to select it, drag the blue selection arrows to grow or shrink the selection, then tap **Copy** on the floating bar to copy the text to the clipboard.
  - **Worder**: Long-press selects the word under your finger in any paragraph. Drag the start or end arrow to adjust the selection across words, lines, or paragraphs. Copy copies the selected text with paragraph line breaks.
  - **Tabulator**: Long-press a cell to select it. Drag the corner arrows to select a cell range. Copy copies the cells as tab-separated text (one line per row) so it pastes cleanly into spreadsheets.
  - **Presenter**: Long-press text in a shape or table cell to select the word. Drag the arrows to adjust the selection. Copy copies the selected text.
- Selection works in View Mode and Edit Mode. Page/slide flicks are paused while a selection is active, and double-tap zoom still works.
- **PDF viewer**: PDF also supports long-press word selection, draggable selection arrows and **Copy**. The app reads the PDF text layer with a built-in extractor (no extra download). Pages that are scanned images with no text layer show "No selectable text on this page". PDF editing is still not supported.

## Unreleased — Tabulator Full-Viewport Initial Load & Continuous Grid Rendering Fix (2026-12-29)

- **Full-screen continuous loading from the start**: Fixed a coordinate-space mismatch in Tabulator Continuous View where workbooks with Excel `fitToOnePageWide` enabled (`fitToPage="1"` / `fitToWidth="1"`) shrank cell drawing by print `fitScale` while culling rows and columns against unscaled viewport coordinates—causing bottom rows and rightmost columns to stay blank until scrolled. Continuous View now renders at true `1.0x` sheet coordinates from the initial frame, resets cleanly to top-left (`A1`) on workbook/sheet open, trims trailing unused columns/rows in View Mode, and keeps wide/tall merged banners visible across all pan positions.
- **Spreadsheet style, fill & wrapped-text fidelity**: Fixed OOXML `00RRGGBB` opaque hex color parsing (restoring `#FFA500` orange section banners and `#D9D9D9` grey table headers), parsed `<sheetFormatPr>` `defaultRowHeight` / `defaultColWidth`, suppressed the inactive selection box when Edit Mode is off, added vertical centering and multi-line fit for tight wrapped cells, and applied API-28 bold synthesis for single-weight OEM system fonts.

## v1.1.1 — Native OOXML Chart Rendering, Slide Order & Presenter Fidelity Fixes (2026-12-29)

- **Native OOXML chart rendering (`PptxChartEngine`)**: Replaced `[Chart]` placeholder cards in Presenter with vector rendering of DrawingML `<c:chartSpace>` charts, including horizontal and vertical bar/column charts (`clustered`, `stacked`, `percentStacked`), pie, doughnut (`holeSize`), line, area, scatter, and combo plots. Supports `<c:orientation val="maxMin"/>` axis reversal, category/value axis visibility and tick marks, legends, theme and `colors*.xml` palettes, embedded `.xlsx` fallback when caches are absent, per-point `<c:dLbl>` / `<c:dPt>` overrides, and Excel/OOXML number format codes (including zero-suppressing `;;;` formats).
- **Exact `<p:sldIdLst>` slide ordering**: Fixed `r:id` relationship attribute resolution on `<p:sldId id="..." r:id="..."/>` so presentations with 10+ or reordered slides open in their true slide order rather than alphabetical XML filename order.
- **Bold weight synthesis on single-weight OEM fonts**: Added API-28 variable-weight `wght=700` selection and automatic fake-bold detection for single-weight system fonts (such as custom One UI fonts) so bold titles, KPI callouts, headers, and table totals render visibly bold.
- **Table, paragraph & shape fidelity**: Added multi-paragraph per-run rich text, cell vertical alignment (`anchor="ctr"`), per-edge border styling, and Calibri-to-Android width compensation in table cells and fixed-height text boxes so labels (e.g. `"Mines Rescue Centre (Orakzai)"` and organogram boxes) stay intact without clipping. Added hanging bullet indentation (`marL` + `indent`), paragraph spacing (`spcBef` / `spcAft`), `roundRect` `adj` corner radii, dashed strokes (`prstDash`), and lossless chart round-trip saving.

## Unreleased — Tabulator Unlimited Zoom & Smooth Inertia + Presenter Landscape Left Rail (2026-12-26)

- **Tabulator portrait & landscape zoom**: Fixed two-finger pinch zoom and unlocked zoom-out/zoom-in range (`2%` to `10,000%`) in both portrait and landscape modes. Landscape continuous view now keeps readable cell sizing and shows more columns instead of scaling cells up, with viewport culling for smooth rendering at any zoom.
- **Smooth inertial scroll**: Replaced the single-step pan jump with physics-based exponential decay inertia so flicking smoothly glides the sheet or page further in the flick direction and stops immediately on touch.
- **Presenter landscape left rail & file name toggle**: In landscape mode, removed the top bar for full-height slide viewing and moved all controls to a left-side rail. Added a **Name** button on the left rail that toggles a floating file name badge without resizing or moving the canvas, dismissing when clicked again or when any other control or area is tapped.

## Unreleased — Tabulator Continuous View (2026-12-26)

- **Tabulator continuous view**: Tabulator now opens workbooks in a continuous grid view instead of A4 pages. The sheet opens at the top-left and fits the A4 page width on screen. Drag with one finger to move freely left, right, up and down over the whole sheet at any zoom. Pinch zoom follows your fingers around the pinch point. Double tap zooms in on the tapped spot; double tap again returns to the exact earlier zoom and position. The toolbar chip switches between **Continuous** and **A4 Pages**. PDF export and print layout still use the A4 page setup.

## Unreleased — More File Formats & PDF Viewer (2026-12-26)

- **File picker filters**: The device file picker in the Hub and in Worder, Tabulator and Presenter now shows only the file formats that the app can open. Unsupported files are hidden.
- **More formats (Worder)**: Opening `.docm`, `.dotx`, `.dotm`, `.odt`, `.html`, `.htm`, `.md` and `.markdown` now works. Converted files open as editable documents and save as `.docx`.
- **More formats (Tabulator)**: Opening `.xltx`, `.xltm` and `.ods` now works.
- **More formats (Presenter)**: Opening `.pptm`, `.ppsm`, `.potx`, `.potm` and `.odp` now works.
- **PDF viewer**: `.pdf` files open in a new read-only viewer with pinch zoom, pan, page flick and Night mode. PDF editing is not supported.

## Unreleased — AI Translate & Summarize Fix (2026-12-26)

- **Formatted output & Copy**: AI Summarize now shows a neat bullet list (one point per sentence). Translation output is tidied (paragraph spacing kept). Both result dialogs have a **Copy** button and selectable text, in Worder, Tabulator and Presenter.

- **AI Translate (Worder, Tabulator, Presenter)**: The File menu **Translate** item now opens a language picker, translates the open document on-device with ML Kit, and shows the result in a scrollable dialog. The first use downloads the needed language model.

- **AI Summarize (Worder, Tabulator, Presenter)**: The File menu **AI Summarize** item now builds a real summary from the open document, workbook, or presentation and shows it in a scrollable dialog. Empty documents show a "Nothing to summarize" message.

## v1.1.0 — Zoom/Pan, Presenter Image Fidelity & Productivity Suite Update (2026-12-26)

- **Viewport & Zoom**: Added 2D single-finger panning when zoomed in (suppressing accidental page/slide flicks), **Double-Tap Default / Previous Zoom** mode toggle (`2-Tap: Prev` / `2-Tap: Default`) with `Reset 100%` chip across Tabulator, Worder, and Presenter, plus full zoom/pan support inside Presenter `SlideshowOverlay`.
- **Presenter Image Placement & Rendering**: Fixed picture placeholder (`<p:ph>`) bounds inheritance, suppressed layout media-prompt leaks, added arbitrary group (`<p:grpSp>`) rotation/flipping, `<p:oleObj>` fallback picture extraction, SmartArt per-diagram rels/coords, EMF DIB-to-BMP extraction, `.ppt` 16-byte Escher anchors & picture properties, signed `srcRect`/`fillRect` cropping, shape clipping, and strict slide-bounds clipping.
- **Reading & Productivity Enhancements**: Added Non-Destructive Night Canvas mode across all three apps, Document Outline navigation in Worder, and Freeze Panes, Alternating Row Banding, Quick Column Filter, and Formula Error Audit in Tabulator.
- **AI & Developer Handoff**: Added `PROJECT_HANDOFF.md`, `AGENTS.md`, and `CLAUDE.md` with complete architecture/symbol maps and mandatory post-command ledger updates.

## v1.0.0 — Initial Release (2026-12-25)

- **Suite Hub**: Unified launcher with quick file picker, recent files list, and extension-based routing to Tabulator, Worder, and Presenter.
- **Tabulator**: `.xlsx`, `.xls`, `.xlsm`, `.csv`, and `.tsv` viewer/editor with A4 Portrait default, 75+ Excel-compatible formula functions, number/currency/date formatting, merged cells, conditional formatting, charts, hidden row/column/sheet support, print-area pagination, and vector PDF export.
- **Worder**: `.docx`, `.doc`, `.rtf`, and `.txt` viewer/editor with A4 Portrait default, fixed-page pagination, paragraph/run styling, tables, lists, inline images, headers/footers, word/page stats, and vector PDF export.
- **Presenter**: `.pptx`, `.pptxx`, `.ppt`, `.ppsx`, and `.pps` viewer/editor with A4 Landscape default, master/layout placeholder inheritance, vector shapes, tables, embedded images, speaker notes, slideshow mode, and vector PDF export.
- **Viewport & Controls**: Stationary fixed-page viewport, horizontal flick page/slide navigation, double-tap and two-finger pinch focal zoom, Auto-Rotate ON/OFF with manual orientation flip, collapsible toolbars, and fullscreen collapse mode.
