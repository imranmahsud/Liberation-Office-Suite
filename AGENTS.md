# Liberation Office Suite — Workspace AI Rules

This file is automatically loaded by AI coding agents operating in `AG-LiberationOffice`. Follow these rules strictly on every command.

## 1. Mandatory Workflow (Every Command)

### Universal Dummy File Rule
- **After every command that modifies project files**, delete any existing `.project_marker` dummy file in the project root and create a new one (touch/create with current timestamp). This updates the folder's `date modified` so the project folder appears at the top in its parent folder view. The dummy file content is: `Universal rule marker - created by AI agent per user request. Deleted and recreated after each project change so folder modification date updates and appears at top in parent folder view.`

1. **Read `PROJECT_HANDOFF.md` First**:
   - Before scanning or reading Kotlin source files, read `PROJECT_HANDOFF.md`.
   - It documents the complete module/file/symbol map, coordinate systems, viewport gesture state machine, OOXML/binary codecs, canvas renderers, test matrix, known pitfalls, and cumulative change ledger so you do not need to decode source code from scratch.
   - Only read the specific target file and line range you need to edit.
2. **Mandatory Post-Command Update (Exit Gate)**:
   - After **every** command in this project that modifies code, tests, resources, configuration, or build artifacts, you **must** update `PROJECT_HANDOFF.md` **before ending your turn**:
     - Update **Section 1 (Module, File & Symbol Map)** and **Sections 2–5** if any files, classes, functions, data models, or architectural contracts changed.
     - Append a new dated entry at the bottom of **Section 6 (Cumulative Change Ledger)** recording: date/time, user request summary, touched files & symbols, technical changes/decisions, and exact test/build verification results.
   - Update `CHANGELOG.md` whenever user-facing features or bug fixes are added.
   - Whenever runtime code or resources under `app/src/main/` change, rebuild and update the release binary (`release/LiberationOfficeSuite.apk`).

## 2. Non-Negotiable Engineering Invariants

1. **Zero `java.awt.*` / `javax.imageio.*` / `HSSFPalette` / `HSSFColor` in `app/src/main`**:
   - Enforced via compiled `.class` bytecode inspection in `VisualCorpusRenderAndAuditTest.auditCompiledMainClassesHaveZeroAwtReferences`.
   - Use pure Kotlin and `android.graphics.*` only.
2. **Strict Read-Only Corpus Invariance**:
   - `D:\WhatsappDataSynced\WhatsApp Documents` (used by unit test audits when present) must **never** be opened for writing or modified. Tests assert exact file length and `lastModified` invariance.
3. **Fixed Physical Paper Layout (`PageSetupSpec`)**:
   - Never reflow document, spreadsheet, or slide content to phone screen width.
   - Defaults: A4 Portrait (`210 x 297 mm` = `595.28 x 841.89 pt`) for Tabulator & Worder; A4 Landscape (`297 x 210 mm` = `841.89 x 595.28 pt`) for Presenter.
4. **Lossless OOXML Round-Trip (`OoxmlPackage`)**:
   - Modify only targeted XML/media parts inside `.docx`, `.xlsx`, `.pptx` archives; preserve untouched themes, masters, charts, drawings, macros, and custom XML byte-for-byte.
5. **Clean File Metadata & Source Hygiene (`OfficeMetadataSanitizer`)**:
   - Saved Office files must omit third-party library tags, stale 2013 template timestamps, and zeroed metrics, using standard Windows Office `AppVersion` `16.0000` / `16.0300`.
   - Never include comments or metadata indicating generation by AI, LLMs, or automated scripts.
6. **Touch Gesture Contract (`FixedPageViewport.kt`)**:
   - Never consume single-finger pointer events before `viewConfiguration.touchSlop` is exceeded (otherwise `detectTapGestures` double-tap and Edit Mode tap/drag break).
   - Horizontal flick turns pages/slides **only** when unzoomed (`userZoomMultiplier <= 1.02f`); when zoomed in (`> 1.02f` or `ACTUAL_100`), single-finger drag pans in 2D clamped to page bounds.

## 3. Standard Build & Verification Commands (Windows PowerShell 5.1)

Use `;` and `$LASTEXITCODE` (never `&&` or `||` in Windows PowerShell 5.1):

- **Fast targeted unit test**:
  ```powershell
  .\gradlew.bat testDebugUnitTest --tests "com.liberation.office.core.AutoRotateViewportTest" --console=plain
  ```
- **Full unit & corpus audit suite**:
  ```powershell
  .\gradlew.bat testDebugUnitTest --console=plain
  ```
- **Build Debug & Release APKs and update `release/LiberationOfficeSuite.apk`**:
  ```powershell
  .\gradlew.bat assembleDebug assembleRelease --console=plain; if ($LASTEXITCODE -eq 0) { Copy-Item "app\build\outputs\apk\release\app-release.apk" "release\LiberationOfficeSuite.apk" -Force }
  ```

## 4. Quick Reference Map (`PROJECT_HANDOFF.md`)

- **Section 1**: Complete Module, File & Symbol Map (`core`, `hub`, `presenter`, `tabulator`, `worder`, `test`)
- **Section 2**: Coordinate Systems, Viewport & Gesture Engine
- **Section 3**: App Subsystems & Codec Internals
- **Section 4**: Test Suite & Verification Matrix
- **Section 5**: Known Pitfalls & Guardrails
- **Section 6**: Cumulative Change Ledger & Entry Template
