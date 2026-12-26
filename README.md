# Liberation Office Suite

Native Android office suite (`com.liberation.office`) built with Kotlin and Jetpack Compose, optimized for Samsung Galaxy S25 Ultra and designed to preserve exact physical page layouts across Windows and Android.

## Applications

| App | Supported Formats | Default Page Setup |
| --- | --- | --- |
| **Tabulator** | `.xlsx`, `.xls`, `.xlsm`, `.csv`, `.tsv` | A4 Portrait (`210 x 297 mm`) |
| **Worder** | `.docx`, `.doc`, `.rtf`, `.txt` | A4 Portrait (`210 x 297 mm`) |
| **Presenter** | `.pptx`, `.pptxx`, `.ppt`, `.ppsx`, `.pps` | A4 Landscape (`297 x 210 mm`) |
| **Suite Hub** | Unified launcher, recent files, and format router | — |

## Core Engineering Guarantees

- **Strict Page-Setup Fidelity**: Documents, spreadsheets, and slides are always paginated and rendered against their embedded physical paper dimensions (or A4 defaults), never reflowed for smaller phone screens.
- **Lossless OOXML Round-Trip**: Edits in `.xlsx`, `.docx`, and `.pptx` update target XML parts in-place inside the archive (`OoxmlPackage`) while keeping untouched themes, charts, drawings, macros, and custom XML parts intact.
- **Android-Native Binary Codecs**: Legacy `.xls`, `.doc`, and `.ppt` files are parsed using pure-integer Apache POI / HSSF / HWPF / HSLF record streams with zero `java.awt.*` or `javax.imageio.*` runtime dependencies.
- **Stationary Fixed-Page Viewport**: Unzoomed horizontal flicks turn pages/slides; when zoomed in (via two-finger pinch or double-tap), single-finger drag pans smoothly in 2D clamped to page bounds, with toggleable **Double-Tap Default / Previous Zoom** modes (`2-Tap: Prev` / `2-Tap: Default`).
- **Auto-Rotate ON/OFF**: Toggleable sensor auto-rotate with manual Portrait/Landscape flip when locked, re-framing the viewport without altering document formatting.
- **Collapsible Edge-to-Edge UI**: Safe-inset-aware 42dp top bar, collapsible options/tools drawer, collapsible edit ribbons, and 1-tap fullscreen collapse pill.
- **Clean Metadata**: Saved Office files omit third-party library tags and stale template timestamps (`OfficeMetadataSanitizer`).

## Repository Layout

```text
app/src/main/kotlin/com/liberation/office/
├── core/        # PageSetupSpec, OoxmlPackage, FixedPageViewport, AutoRotateController, PdfExportEngine, CommonToolbars
├── hub/         # LiberationOfficeActivity unified launcher
├── tabulator/   # WorkbookModel, FormulaEngine, NumberFormatEngine, XlsxCodec, XlsBinaryCodec, CsvCodec, SheetPageCanvas
├── worder/      # DocumentModel, PaginationEngine, DocxCodec, DocBinaryCodec, WordPageCanvas
└── presenter/   # PresentationModel, PptxCodec, PptBinaryCodec, SlideCanvas, SlideshowOverlay

app/src/test/kotlin/com/liberation/office/
├── core/        # AutoRotateViewportTest
├── tabulator/   # TabulatorRoundTripTest
├── worder/      # WorderRoundTripTest
├── presenter/   # PresenterRoundTripTest
└── ...          # VisualCorpusRenderAndAuditTest, WhatsappCorpusReadOnlyVerificationTest
```

## Download

Prebuilt signed APKs are published under [GitHub Releases](https://github.com/imranmahsud/Liberation-Office-Suite/releases).

## Building from Source

Requirements: JDK 17 and Android SDK (`compileSdk 36`, `targetSdk 35`, `minSdk 26`).

```bash
./gradlew testDebugUnitTest assembleDebug assembleRelease
```

To sign release builds with your own keystore, create `keystore.properties` in the project root (gitignored):

```properties
storeFile=../keystore/liberation-release.jks
storePassword=your-store-password
keyAlias=your-key-alias
keyPassword=your-key-password
```

Alternatively, supply `LIBERATION_STORE_FILE`, `LIBERATION_STORE_PASSWORD`, `LIBERATION_KEY_ALIAS`, and `LIBERATION_KEY_PASSWORD` as environment variables. If neither is configured, `assembleRelease` falls back to debug signing.

## Developer & AI Handoff

- See [PROJECT_HANDOFF.md](PROJECT_HANDOFF.md) for the complete module/symbol map, coordinate and gesture internals, codec contracts, test matrix, and cumulative change ledger.
- Workspace rules for AI coding agents are defined in [AGENTS.md](AGENTS.md) and [CLAUDE.md](CLAUDE.md), which require updating `PROJECT_HANDOFF.md` after every command that modifies the project.

## License

[MIT](LICENSE)
