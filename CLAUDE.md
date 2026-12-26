# CLAUDE.md

Before investigating or editing any source files in this repository, read `AGENTS.md` and `PROJECT_HANDOFF.md` at the project root.

- `PROJECT_HANDOFF.md` contains the full module/symbol map, coordinate math, viewport gesture contract, OOXML/binary codec internals, test matrix, known pitfalls, and cumulative change ledger so you do not need to read and decode the Kotlin codebase from scratch.
- **Mandatory Post-Command Rule**: After every command in this project that modifies code, tests, resources, configuration, or build outputs, update `PROJECT_HANDOFF.md` (updating Sections 1–5 if structure/contracts changed and appending a dated entry to Section 6) and `CHANGELOG.md` (for user-visible changes) before ending your response.
