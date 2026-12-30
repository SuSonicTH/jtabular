# jtabular

Cross-platform desktop tool for reading, manipulating, joining and writing tabular data.

The native project format is an H2 database file named `<name>.jtab.mv.db`. jtabular uses a
**working-copy model**: opening or creating a project works in a private workspace under the OS
cache directory, every applied change is committed only to that working copy, and **Save**
atomically replaces the `.jtab` file. Closing without saving discards the changes; a crash loses
everything since the last successful Save while the original file remains untouched.

## Features

- **Safe native projects**: projects are H2 database files (`<name>.jtab.mv.db`) edited in a
  private working copy. **Save** atomically replaces the file, closing without saving discards
  changes, and file locks, recent files and dirty-state prompts protect your data.
- **Large-table grid**: a virtual SQL-backed grid with background loading, multi-column sorting
  and Excel-style header filters. Select whole rows with Ctrl/Cmd-click and Shift-click, edit
  cells by double-click (or Enter/F2), and move between editable cells with Tab/Shift+Tab/Enter.
  Add or delete rows, set NULL values, and copy selected rows as TSV.
- **Saved views and visual builder**: create reusable SQL or builder-based views per table,
  including INNER/LEFT/RIGHT/FULL/CROSS joins, filters, output aliases, ordering, default views
  and read-only view results; save a SQL console result as a named view.
- **Display settings and conditional styles**: customize column labels, visibility, order,
  width, alignment and number/date formats per table or view. Add ordered conditional style
  rules with colors, bold/italic and live previews.
- **Import and export**: CSV/TSV, JSON/NDJSON, XLSX, fixed-width and SQL scripts, with preview,
  type inference or explicit manual schema, column mapping and atomic or rollback-safe writes.
  Fixed-width files use a named specification (charset, NUL markers, padding, terminator,
  overlong policy, ordered columns with byte widths/types/patterns/alignment) stored per project
  or globally with optional import filename patterns, a byte-aware sample preview, transactional
  import into new or existing tables, and spec-driven raw/formatted export with truncation
  warnings. Multi-sheet XLSX import configures each selected sheet independently (target table,
  header, columns, presets and per-sheet history) and is all-or-nothing across the batch. XLSX
  export supports both the active table/view/result and a multi-sheet workbook combining project
  tables, saved views, open result tabs and pivots with editable sheet names. Export to CSV, TSV,
  JSON, NDJSON, XLSX, fixed width or SQL, or copy text formats to the clipboard.
- **Foreign databases**: manage JDBC connection profiles, bundled or downloadable drivers
  (including Oracle, Db2, Snowflake, Firebird, HSQLDB, MariaDB and others) and
  encrypted saved passwords, then browse and import remote tables into a project.
- **SQL console**: run scripts and selections in a dockable editor with de-duplicated history
  (re-running an older statement moves it to the top), timing, cancellation, materialized
  result tabs and recovery from destructive SQL.
- **Table diff**: compare any two project tables or saved views side by side with ignored,
  unimportant and unmatched column rules, trim/case/numeric-tolerance modes, key fallback and
  duplicate pairing, saved definitions, global mapping presets, paging/filtering, semantic
  colored results, summary popup and deterministic interleaved ordering. Diff snapshots are
  read-only and session-local; see `docs/table-diff.md`.
- **Table and index management**: modify tables through a safe copy/swap flow that preserves
  constraints and metadata, or rename/delete tables and manage user indexes.
- **Desktop integration**: resizable explorer tree, closable tabs with Ctrl/Cmd+W, light/dark
  themes, immediate-effect Connections/Drivers managers under Tools, configurable global and
  per-file defaults, and persisted split panes, with JSON-based configuration and UI state.
- **Bundled documentation**: offline docs browser (Help → Documentation or F1) with table of
  contents, full-text search with snippets and in-page highlighting, cross-page links and
  saved window state.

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

- `-Djtabular.config=<dir>` — use an explicit configuration directory (`settings.json`, `formats/`, `state/`, logs,
  downloaded drivers).
- `-Djtabular.workspaceDir=<dir>` — use an explicit workspace cache root.
- `--portable` — keep configuration in the jar directory (automatic portable mode also activates
  when `<jarDir>/settings.json` exists).

The config directory holds:
- `settings.json` — preferences, UI state and default display/style settings;
- `formats/<format>/<name>.json` — named import specifications (`csv`, `xlsx`, `fixedwidth`) and global table-diff presets (`diff`);
- `state/` — recent files, SQL history and import history;
- `connections.json`, `secrets.json` — connection metadata and the separately encrypted credential vault;
- `drivers/` and `logs/jtabular.log` (rolling 10 MB files, 14 days, 200 MB cap).

Workspaces live separately under the OS cache directory. Project display/style settings are
stored as versioned JSON documents inside the project database so they follow the working-copy
and atomic-save lifecycle.

## Keyboard shortcuts

| Action | Shortcut |
|---|---|
| New Project | Ctrl/Cmd+N |
| Open | Ctrl/Cmd+O |
| Save / Save As | Ctrl/Cmd+S / Ctrl/Cmd+Shift+S |
| Exit | Ctrl/Cmd+Q |
| New Table / Import CSV | Table → New Table… / File → Import → CSV/TSV… |
| Settings… | Ctrl/Cmd+, |
| Connections / Drivers managers | Tools → Connections… / Tools → Drivers… |
| Close active tab | Ctrl/Cmd+W |
| Toggle Explorer / SQL console dock | Alt+E / Alt+S |
| Zoom UI in / out | Ctrl+mouse wheel up/down, Ctrl+numpad +/−, or View → Zoom |
| Select an exact zoom level (50%–200%) | View → Zoom |
| Run SQL (all statements) | Ctrl/Cmd+Enter in the SQL editor |
| Run SQL selection (or all when empty) | Ctrl/Cmd+Shift+Enter in the SQL editor |
| Copy selected cells as TSV | Ctrl/Cmd+C or Table → Copy Cells |
| Start editing selected cell | Double-click or Enter or F2 |
| Commit / cancel cell edit | Enter / Esc |
| Next / previous column while editing | Tab / Shift+Tab |
| Next row while editing | Enter |
| Extend / toggle row selection | Shift-click / Ctrl-click |
| Set selected cell to NULL | Ctrl/Cmd+0 or context menu |
| Add row / delete selected rows | Insert / Delete or toolbar buttons |
| Sort header | Click header (Shift-click for multi-sort priority) |
| Column filter | Click funnel icon in the rightmost 22 px of a header, or Alt+Down / Ctrl/Cmd+Shift+F on the active column |
| Open Explorer item / context menu | Enter / Shift+F10 (or context-menu key) |
| Open selected view or pivot in managers | Enter (or double-click) |
| Manage views | Table → Manage Views… (or toolbar Views… on a table tab) |
| New / manage pivots | Pivot menu or toolbar Pivot… on a table/view tab |
| Compare tables | Table → Compare Tables… or Compare with… on a table/view tab or explorer node |
| View picker | Toolbar View combo: Table or any saved view for that table |
| Export / copy to clipboard | File → Export… / Export to clipboard button (text formats) |
| Export multi-sheet workbook | File → Export Workbook (XLSX)… |
| Open documentation | Help → Documentation or F1 |

## How-to guides

The same guides are bundled in the application under **Help → Documentation** (F1), with a
searchable index and clickable cross-references. Start at [`docs/index.md`](docs/index.md).

- [`docs/projects-and-grid.md`](docs/projects-and-grid.md) — create and open projects, edit rows, sort/filter, save, and configure display settings.
- [`docs/import-and-export.md`](docs/import-and-export.md) — import CSV/TSV, JSON/NDJSON, XLSX, fixed-width and SQL scripts, and export grid data.
- [`docs/views-and-styles.md`](docs/views-and-styles.md) — create SQL or visual-builder views, set default views, and add conditional styles.
- [`docs/pivot-tables.md`](docs/pivot-tables.md) — create saved pivots, configure fields, filters, aggregations, totals, drill-down, display settings and export.
- [`docs/sql-console.md`](docs/sql-console.md) — run SQL statements, work with result tabs, and recover from destructive SQL.
- [`docs/foreign-databases.md`](docs/foreign-databases.md) — manage drivers and connections, store credentials, and import remote tables.
- [`docs/table-management.md`](docs/table-management.md) — modify, rename, and delete tables, and create or drop indexes.
- [`docs/table-diff.md`](docs/table-diff.md) — compare tables/views with column rules, modes, keys, saved definitions, presets and styled results.

## License

MIT — see [`LICENSE`](LICENSE). Bundled third-party licenses are recorded in [`NOTICE`](NOTICE).
