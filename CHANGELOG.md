# Changelog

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
