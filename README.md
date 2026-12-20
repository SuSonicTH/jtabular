# jtabular

Cross-platform desktop tool for reading, manipulating, joining and writing tabular data.

The native project format is an H2 database file named `<name>.jtab.mv.db`. jtabular uses a
**working-copy model**: opening or creating a project works in a private workspace under the OS
cache directory, every applied change is committed only to that working copy, and **Save**
atomically replaces the `.jtab` file. Closing without saving discards the changes; a crash loses
everything since the last successful Save while the original file remains untouched.

## Status

**M1 — First usable release** is implemented:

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

The automated headless suite is green. Visual/interactive desktop smoke items and real
cross-platform checks are tracked separately in [`docs/manual-smoke.md`](docs/manual-smoke.md).

Planned later milestones: M2 SQL console/settings dialogs, M3 views/joins/conditional styles,
M4 additional formats/export, M5 foreign databases/drivers/credentials, M6 table/index management.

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
| Start editing selected cell | Enter or F2 (or double-click) |
| Commit / cancel cell edit | Enter / Esc |
| Set selected cell to NULL | Ctrl/Cmd+0 or context menu |
| Add row / delete selected rows | Insert / Delete or toolbar buttons |
| Sort header | Click header (Shift-click for multi-sort priority) |
| Column filter | Click funnel icon in the rightmost 22 px of a header |

## Documentation

- [`PLAN.md`](PLAN.md) — implementation contract and milestone plan.
- [`docs/decisions.md`](docs/decisions.md) — implementation decisions taken where the plan left
  choices open (M0 and M1).
- [`docs/m0-findings.md`](docs/m0-findings.md) — M0 foundation findings, pinned versions and
  thresholds.
- [`docs/manual-smoke.md`](docs/manual-smoke.md) — per-milestone manual and cross-platform
  checklist.

## License

MIT — see [`LICENSE`](LICENSE). Bundled third-party licenses are recorded in [`NOTICE`](NOTICE).
