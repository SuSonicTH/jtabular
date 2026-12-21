# jtabular

Cross-platform desktop tool for reading, manipulating, joining and writing tabular data.

The native project format is an H2 database file named `<name>.jtab.mv.db`. jtabular uses a
**working-copy model**: opening or creating a project works in a private workspace under the OS
cache directory, every applied change is committed only to that working copy, and **Save**
atomically replaces the `.jtab` file. Closing without saving discards the changes; a crash loses
everything since the last successful Save while the original file remains untouched.

## Status

**M6 — Table/index management and polish** is implemented (on top of M5):

- Working-copy project lifecycle: new in-memory project, promotion to a file workspace, Open
  (copy-on-open), Save / Save As with free-space checks, fsync and atomic replace (with portable
  backup/swap fallback), sidecar file locks, crash-stale workspace cleanup, recent files, dirty
  tracking and Save/Discard/Cancel prompts.
- Settings database (`settings.db`) with global display defaults, file snapshots, UI state
  (theme, panel visibility, window bounds) and recent files; reads fall back to built-in defaults
  with a status warning when the settings database cannot be read.
- Project metadata schema (`_jtabular_meta_`, `_jtabular_setting_`, `_jtabular_view_`,
  `_jtabular_style_rule_`) with format-version checks/migrations and creation-time snapshots.
- **New Table** dialog for the M1 type set (VARCHAR/CHAR, INTEGER/BIGINT/SMALLINT, BOOLEAN,
  DECIMAL, DOUBLE PRECISION, DATE/TIME/TIMESTAMP, CLOB/BLOB; nullable, primary key, identity).
- Virtual SQL-backed grid for large tables: background counts/chunk loading, LRU chunk cache,
  direct SQL pages or session-local materialized ordered key tables beyond the post-filter
  250,000-row threshold.
- Multi-column sorting (click cycles asc → desc → none; Shift-click adds/cycles priority keys),
  vector header renderer with sort arrows/priority numbers and filter glyph.
- Excel-style header filters: searchable multi-value checkbox list, separate NULL entry,
  1,000-value truncation with search hint, 5,000 selected-value cap, Select All/None, Clear
  Filter, typed binding and 500-parameter `IN` chunks.
- Inline async editing for editable types, typed parsing/validation (display pattern + ISO/plain
  forms), Set NULL action/shortcut, boolean checkbox editor, pending markers, failure recovery,
  Add Row (default values or Required values dialog), and Delete Rows without confirmation.
- **CSV/TSV import wizard**: charset/BOM detection, delimiter detection, quote/escape/header
  options, read-only preview of the first 100 rows, editable column names/types/date-time
  patterns, type inference over 1,000 rows, target-name validation, progress/cancel and
  all-or-nothing rollback that drops the created table on any error.
- Explorer tree, tabbed table area with closable tabs, properties panel, status bar
  (messages/loading/row count/busy) and FlatLaf light/dark theme.
- **SQL console dock** (View → SQL Console, toggle `Ctrl+Backquote` / `Cmd+Backquote`): monospace editor,
  Run / Run Selection (`Ctrl+Enter` / `Ctrl+Shift+Enter`), Cancel, Clear, history dropdown with
  Clear History, stop-on-first-error with statement number/offset, update counts/`OK`/timing
  status, transaction-control rejection, and read-only materialized result tabs with
  progress/cancel plus the same sorting/filtering as table grids.
- **SQL recovery**: destructive SQL (`SHUTDOWN`, `DROP ALL OBJECTS`, `DROP ALL OBJECTS DELETE
  FILES`, dropped `_jtabular_*` metadata) is detected after each statement; unsaved in-memory
  projects are promoted to a file workspace before `SHUTDOWN` so data is retained, missing files
  are recreated, internal metadata is rebuilt with the remembered file display snapshot/default
  rules, tabs are refreshed/reloaded or marked unavailable (with a Close Tab action), and the
  user is notified that views are lost. If workspace recovery itself fails, a dialog offers to
  discard the project or reopen the original file. Cancel interrupts long-running statements as
  well as result streaming.
- **Settings dialog** (File → Settings…): separate "Global defaults (new files)" and
  "This file" scopes, explicit Copy global defaults into this file, pattern validation with
  sample formatting/parsing, null display, default column width/alignment, and Light/Dark theme.
- **Column display settings** (Table → Column Display Settings… or the Properties panel button):
  label, visibility, order, width, alignment and format override for base tables, persisted in
  project metadata; interactive column resize/reorder is persisted after a short debounce and
  marks the project dirty.
- **Grid copy & shortcuts**: Ctrl/Cmd+C copies selected cells as TSV (embedded tabs/newlines/
  quotes are quoted), standard cell selection, properties panel edits.
- **Views (M3)**: app-only saved views per base table (`_jtabular_view_`, not H2 objects) with
  SQL or builder mode, unique non-reserved names and at most one default view; explorer shows views
  nested under their table; table tab view picker ("Table" + views) selects the default view on open,
  falls back to Table with a notice if the default view is broken, clears temporary filters/sorts on
  view switches, and shows a broken-view error panel with Edit view…/Close Tab when a view fails.
  The view manager creates, edits, duplicates (with view display/style metadata), deletes, and sets or
  clears the default view. SQL views validate as a single SELECT/WITH query without `?` parameters
  and with unique output labels, with background preview. Read-only views materialize once into a
  session-local result table and reuse the virtual grid's sorting, filtering, distinct-value search
  and TSV copy.
- **Visual view builder**: base table plus INNER/LEFT/RIGHT/FULL/CROSS joins with editable aliases,
  self-joins and equality conditions; available-column picker with output aliases and ordering;
  AND-ed filter conditions with typed H2 literals; generated SQL preview/editable SQL tab with
  validation and first-50-row preview; builder JSON round-trip and one-way SQL escape warning that
  permanently discards builder metadata. H2 has no FULL OUTER JOIN syntax, so FULL joins are
  emulated with a LEFT JOIN + unmatched RIGHT JOIN UNION ALL query.
- **View display settings and metadata**: per-view column label/visibility/order/width/alignment/
  format overrides keyed by output labels with view > FILE > built-in precedence; changing a view's
  SQL output columns removes stale display/style metadata (with warning) and appends new labels at
  the end of the current order; SQL column changes reload open views and reconcile metadata.
- **Conditional styles**: ordered per-owner rule lists for TABLE/VIEW plus snapshot DEFAULT rules
  (stored in settings.db and snapshotted into projects), with list inheritance (owner's non-empty
  list replaces DEFAULT, never concatenates). Operators EQ/NE/GT/GE/LT/LE/BETWEEN/CONTAINS/
  STARTS_WITH/IS_NULL with typed literal parsing, NULL matching only IS_NULL, first-match-wins
  foreground/background ARGB and tri-state bold/italic; grid renderer applies rules per raw cell
  value. Column Display Settings has a Conditional Styles tab with Add/Remove/Up/Down, column
  selector, operator/value fields, optional color pickers, tri-state bold/italic and sample preview;
  Settings edits default style rules per scope and Copy global defaults copies display defaults and
  default rules together.

- **File export (M4)**: streaming export to CSV, TSV, JSON array, NDJSON, XLSX (`SXSSFWorkbook`)
  and H2 SQL scripts from the active base table, view or result tab. The dialog selects the
  current view/filter/sort state or raw data, header/delimiter/quote/encoding/null text, raw
  canonical values vs effective formatted values, and XLSX sheet name; export writes a temp
  file and atomically replaces the target on success (cancel/errors preserve any existing
  target and delete only the temp file).
- **File import (M4)**: shared tabular wizard pieces for JSON arrays/NDJSON (union keys in stable
  order, missing keys NULL, nested values as JSON text) and XLSX (streaming event-model reader,
  sheet picker, header detection, shared preview/type inference/editing), plus SQL script import
  through the statement splitter with statement-log/DDL aware partial-state reporting, progress,
  cancel, rollback of pending DML, and explicit Continue/Discard/Reopen handling that keeps Save
  disabled after partial-state failures until resolved.
- **CSV append/mapping (M4)**: append to an existing PUBLIC table with per-column target mapping
  (including skip), target-type/length/precision validation, quoted/unquoted empty semantics and
  all-or-nothing rollback without dropping the existing table.

- **Foreign databases (M5)**: Settings → Connections manages connection profiles (name, driver,
  host/port/database or JDBC URL override, user, optional remembered password) with add/edit/delete/test;
  Settings → Drivers lists bundled/downloaded/available drivers with licenses, pinned-version downloads
  from Maven Central (license confirmation, proxy/offline handling, progress/cancel, SHA-256 verification,
  atomic install, remove downloaded) and child-classloader loading. Bundled drivers: H2, PostgreSQL,
  SQLite, MariaDB (MySQL-compatible); downloadable: MySQL Connector/J, SQL Server JDBC, DuckDB.
- **Credentials (M5)**: master-password secret store (`settings.db` schema v3) using PBKDF2-HMAC-SHA256
  (600,000 initial iterations, stored KDF metadata, 16-byte salt), AES-256-GCM verifier with AAD
  `verifier` and per-secret AAD binding profile/field, fresh 12-byte IVs, session-cached key, explicit
  lock/unlock, wrong-password retries, atomic change-master-password re-encryption, and
  delete-all-remembered-passwords reset; passwords use clearable `char[]` prompts and are never logged
  or stored in `.jtab`.
- **Foreign import wizard (M5)**: browse non-system schemas/tables and columns via JDBC metadata,
  select one or multiple tables, review/edit target names and H2 type mappings with loss warnings,
  import streaming snapshots in 5,000-row batches per table transaction with progress/cancel, typed
  conversion errors, rollback/drop of failed/current tables, and memory-workspace promotion.

- **Table management (M6)**: Table → Modify Table… edits table name, columns (add/remove/reorder,
  rename, SQL type/length, nullable, primary key, identity; generated columns protected) and applies
  changes through a business-copy create/copy/validate/swap or native rename flow that preserves
  exact types, defaults (or drops incompatible ones with a warning), identity mode/restart, generated
  columns, PK order, UNIQUE/CHECK/foreign-key constraints, indexes (with renamed-column mapping) and
  display/style/view metadata warnings; incoming foreign-key references block non-pure modify with
  guidance; failures restore the original table and clean temp tables with partial-state guidance if
  unrecoverable. Table → Rename Table… / Delete Table… update view definitions and metadata, removing
  view/display/style metadata with warnings while preserving other tables.
- **Index manager (M6)**: Table → Index Manager… lists indexes (primary-key/system flags, unique,
  ordered ASC/DESC columns), creates unique or non-unique indexes with ordered column selection,
  per-column ASC/DESC and validation, protects primary/system indexes, and drops user indexes.

The automated headless suite is green (M0–M6). Visual/interactive desktop smoke items and real
cross-platform checks are tracked separately in [`docs/manual-smoke.md`](docs/manual-smoke.md).

## Requirements

- JDK 25 (the Maven wrapper downloads Maven when no system Maven is installed).
- Linux, macOS or Windows desktop. The project uses the Maven wrapper (`./mvnw`, `mvnw.cmd`).

## Build, test, run

```bash
./mvnw test          # headless JUnit 5 + AssertJ tests
./mvnw package       # builds the shaded runnable jar target/jtabular.jar
java -jar target/jtabular.jar
```

Optional JVM properties/flags:

- `-Djtabular.config=<dir>` — use an explicit configuration directory (`settings.db`, logs,
  downloaded drivers).
- `-Djtabular.workspaceDir=<dir>` — use an explicit workspace cache root.
- `--portable` — keep configuration in the jar directory (automatic portable mode also activates
  when `<jarDir>/settings.db.mv.db` exists).

The config directory holds `settings.db` and `logs/jtabular.log` (rolling 10 MB files, 14 days,
200 MB cap). Workspaces live separately under the OS cache directory.

## Keyboard shortcuts

| Action | Shortcut |
|---|---|
| New Project | Ctrl/Cmd+N |
| Open | Ctrl/Cmd+O |
| Save / Save As | Ctrl/Cmd+S / Ctrl/Cmd+Shift+S |
| Exit | Ctrl/Cmd+Q |
| New Table / Import CSV | Table → New Table… / File → Import CSV/TSV… |
| Settings… | Ctrl/Cmd+, |
| Toggle SQL console dock | Ctrl/Cmd+Backquote |
| Run SQL (all statements) | Ctrl/Cmd+Enter in the SQL editor |
| Run SQL selection (or all when empty) | Ctrl/Cmd+Shift+Enter in the SQL editor |
| Copy selected cells as TSV | Ctrl/Cmd+C or Table → Copy Cells |
| Start editing selected cell | Enter or F2 (or double-click) |
| Commit / cancel cell edit | Enter / Esc |
| Set selected cell to NULL | Ctrl/Cmd+0 or context menu |
| Add row / delete selected rows | Insert / Delete or toolbar buttons |
| Sort header | Click header (Shift-click for multi-sort priority) |
| Column filter | Click funnel icon in the rightmost 22 px of a header |
| Manage views | Table → Manage Views… (or toolbar Views… on a table tab) |
| View picker | Toolbar View combo: Table or any saved view for that table |

## Documentation

- [`PLAN.md`](PLAN.md) — implementation contract and milestone plan.
- [`docs/decisions.md`](docs/decisions.md) — implementation decisions taken where the plan left
  choices open (M0–M3).
- [`docs/m0-findings.md`](docs/m0-findings.md) — M0 foundation findings, pinned versions and
  thresholds.
- [`docs/manual-smoke.md`](docs/manual-smoke.md) — per-milestone manual and cross-platform
  checklist.

## License

MIT — see [`LICENSE`](LICENSE). Bundled third-party licenses are recorded in [`NOTICE`](NOTICE).
