# Project instructions

## Overview

jtabular is a cross-platform Java desktop application for reading, editing, joining, querying,
and exporting tabular data. The native project format is an H2 database file
(`<name>.jtab.mv.db`); settings and UI state live in a separate H2 `settings.db`.

## Build, test, run

Use the Maven wrapper (JDK 25 required):

```bash
./mvnw test          # headless JUnit 5 + AssertJ suite
./mvnw package       # shaded runnable jar at target/jtabular.jar
java -jar target/jtabular.jar
```

Run the full test suite after changes. Tests run with `-Djava.awt.headless=true`; avoid relying
on a display or real user config/workspace directories. Use `TestSupport.locator(...)` and
temporary directories for isolated config/workspace roots.

## Architecture

Source lives under `src/main/java/net/weichware/jtable`:

- `app` — `Main`, `MainWindow`, `AppContext` (manual composition root, serialized long-op
  executor with EDT callbacks, lifecycle guards), logging and error handling.
- `storage` — working-copy/workspace lifecycle, project file handling, atomic save, locks,
  metadata schema, SQL identifier and H2 URL helpers.
- `model` — schema introspection, edit coordination/services, table DDL/alter/admin, indexes,
  display style rules.
- `grid` — virtual SQL-backed table model, sorting/filtering, editing, paging helpers, and the
  table tab UI/controller.
- `views` — saved views, visual builder SQL, validation, materialization and metadata.
- `io` — CSV/TSV, JSON/NDJSON, XLSX and SQL import/export, including detection and conversion.
- `foreign` — JDBC foreign database import and metadata browsing.
- `security` — driver catalog/downloads, JDBC connection factory, encrypted secrets, hashing.
- `query` — SQL console, statement splitting, execution, history and result materialization.
- `config` — settings/config locator, display defaults/settings, connection profiles, recent files.
- `ui` — Swing dialogs, wizards, panels and shared UI helpers.

Feature how-to documentation is in `docs/`.

## Domain invariants

- Preserve the working-copy model: open/create in a private workspace cache directory, commit
  edits only to the working copy, and atomically replace the project file on explicit Save.
  Closing without saving discards changes; the original file must remain untouched on crash.
- Keep H2 identifiers case-insensitive (as configured) and centralize SQL identifier/quoting
  logic in the existing storage helpers rather than concatenating raw identifiers.
- Do not silently ignore settings-schema versions newer than the application; surface explicit
  errors as existing code does.
- Preserve rollback/atomic-save, lock, cancellation, and dirty-state behavior when changing
  project, import, export, table-modification, or SQL-console flows.
- Treat credentials/secrets carefully: use `SecretStore` and never log passwords or raw secrets.

## Conventions

- Prefer the TokenSave MCP tools when available for code discovery and reading (for example
  `tokensave_context`, `tokensave_search`, `tokensave_read`, `tokensave_callers` and
  `tokensave_callees`) instead of scanning or grepping the repository manually.
- Java 25, Maven, Swing/FlatLaf, H2, SLF4J/Logback, JUnit 5 and AssertJ. Keep dependencies
  managed through versions in `pom.xml`.
- Follow the existing package boundaries and constructor/manual wiring style. Keep UI actions
  on the EDT; marshal long-running work through `AppContext`'s serialized executor and report
  failures through the existing error handler/dialogs.
- Keep database operations transactional where they mutate project or settings data, and close
  connections/statements/result sets promptly (use existing helpers/try-with-resources).
- Match the surrounding code style: 4-space indentation, explicit imports, small focused
  services/records/enums, and Javadoc on non-obvious public service behavior.
- Add or extend focused tests next to the relevant package. Use temporary directories and
  headless-safe assertions; do not depend on developer home directories.
- Keep `README.md` and `docs/` in sync when user-visible behavior or workflows change.
