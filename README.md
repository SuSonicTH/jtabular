# jtabular

Cross-platform desktop tool for reading, manipulating, joining and writing tabular data.

The native project format is an H2 database file named `<name>.jtab.mv.db`. jtabular uses a
**working-copy model**: opening or creating a project works in a private workspace under the OS
cache directory, every applied change is committed only to that working copy, and **Save**
atomically replaces the `.jtab` file. Closing without saving discards the changes; a crash loses
everything since the last successful Save while the original file remains untouched.

## Status

**M2 — SQL console and settings UX** is implemented (on top of M1):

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

The automated headless suite is green (M0–M2). Visual/interactive desktop smoke items and real
cross-platform checks are tracked separately in [`docs/manual-smoke.md`](docs/manual-smoke.md).

Planned later milestones: M3 views/joins/conditional styles, M4 additional formats/export,
M5 foreign databases/drivers/credentials, M6 table/index management.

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

## Documentation

- [`PLAN.md`](PLAN.md) — implementation contract and milestone plan.
- [`docs/decisions.md`](docs/decisions.md) — implementation decisions taken where the plan left
  choices open (M0–M2).
- [`docs/m0-findings.md`](docs/m0-findings.md) — M0 foundation findings, pinned versions and
  thresholds.
- [`docs/manual-smoke.md`](docs/manual-smoke.md) — per-milestone manual and cross-platform
  checklist.

## License

MIT — see [`LICENSE`](LICENSE). Bundled third-party licenses are recorded in [`NOTICE`](NOTICE).
