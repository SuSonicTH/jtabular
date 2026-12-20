# Manual Smoke Checklist

Per-milestone manual UI/platform checks (headless unit tests cover model/storage logic; these cover dialogs/rendering/platform behavior). Check on Linux where available; items unavailable in the dev environment are release checks, not blockers.

## M0 — Foundation and shell (Linux checks done 2026-12-20)

- [x] `./mvnw package` builds `target/jtabular.jar`; `./mvnw test` is green headless.
- [x] `java -jar target/jtabular.jar` opens the FlatLaf window shell (log shows "Main window shown"; config/log dir created under resolved config dir; no INFO output on console).
- [x] Running a copy from a directory path containing spaces works.
- [x] Menu bar present: File → Exit; View → Left Panel, Right Panel, Toggle Light/Dark Theme; Help → About.
- [x] Left explorer placeholder and right properties placeholder are visible; View menu checkboxes hide/show them.
- [x] Status bar shows status and config path; theme toggle switches light/dark without errors.
- [x] `-Djtabular.config=<dir>` routes config/logs to that directory; `--portable` uses the jar directory; auto-portable triggers when `<jarDir>/settings.db.mv.db` exists. (Path logic and portable detection unit-tested; manual check on Linux for override. Real Windows/macOS paths are release checks.)
- [x] Log file `<config>/logs/jtabular.log` is written; unwritable log dir fails with a clear message (unit tested; manual check optional).
- [x] Header prototype screenshots (`target/m0-reports/header-*.png`) inspected for light/dark at 100%/200% — no clipping/misalignment.
- [ ] Real HiDPI/XWayland display check at 100%/200% (only offscreen 100%/200% paint verified in headless tests).

### M0 cross-platform release checks (not available on Linux dev host)

- [ ] Windows: `%APPDATA%\jtabular` config and `%LOCALAPPDATA%\jtabular\cache` workspace paths, portable mode from read-only install dir, file chooser filter, atomic-replace fallback with target open in another instance, sidecar lock behavior.
- [ ] macOS: `~/Library/Application Support/jtabular` config / `~/Library/Caches/jtabular` cache, Command-key menu mask.
- [ ] Windows/macOS: native `FileLock`/sidecar lock cleanup after kill, directory fsync best-effort behavior.

## M1 — First usable release

(To be expanded during M1; planned minimum from PLAN.md)

- [ ] Launch → New Table dialog (all M1 types, PK/identity validation, add/remove/reorder columns) → table opens editable.
- [ ] CSV import wizard: file choice, encoding/delimiter/header options, preview first 100 rows, editable headers/types, table name validation, import success opens table; cancel and conversion/constraint error roll back and leave no table.
- [ ] Large table scrolling continuously (no paging UI), loading/count state in status bar.
- [ ] Multi-column sort: click cycles asc/desc/none; Shift-click priority numbers; Clear Sort; header filter preserved when sorting.
- [ ] Header filter: searchable multi-value checkbox list, NULL entry, 1,000 display truncation hint, Select All behavior, 5,000 selection cap, apply/cancel, Clear Filters; filter honors other columns' filters and excludes own column.
- [ ] Inline editing: Enter/F2 edits, Esc cancels, invalid input error keeps old value, Set NULL action, checkbox for BOOLEAN, read-only columns reject edits; pending state and async errors; add row (required-values dialog when needed), delete rows with no confirmation; edited row hidden by filter/sort refreshes with status notice.
- [ ] Save As `<name>.jtab.mv.db`, reopen verifies data/settings snapshot; Discard restores clean; dirty `*` in title; close/exit prompt Save/Discard/Cancel.
- [ ] Save failure (read-only target dir, locked target) leaves original intact and workspace usable.
- [ ] Crash (`kill -9`) before Save leaves original untouched; stale workspace cleaned next launch.
- [ ] Portable mode and single-instance sidecar lock behavior; theme toggle light/dark.
- [ ] Cross-platform release checks as above plus file chooser/platform dialog appearance.

## M2 — SQL console and settings UX

- [ ] SQL console dock toggle/resize, Run / Run Selection (Ctrl+Enter / Ctrl+Shift+Enter), history dropdown/list with Clear history, stop-on-first-error with statement number/offset, update counts/errors/time status.
- [ ] Result tabs materialize large SELECTs with progress/cancel, are read-only, support filter/sort over materialized result; close releases resources.
- [ ] Transaction control statements rejected clearly; destructive SQL recovery (SHUTDOWN, DROP ALL OBJECTS/delete files, dropped `_jtabular_*` metadata) leaves app usable with notices/error panel.
- [ ] Settings dialog: Global defaults vs This file, copy-global-to-file action, format pattern validation with sample, null display, theme.
- [ ] Column display settings dialog: label/visibility/order/width/alignment/format override; interactive column resize/reorder persists and marks dirty (debounced).
- [ ] Copy selected cells as TSV; keyboard shortcuts; properties panel links.

## M3 — Views, joins, conditional styles

- [ ] View manager/picker: create/edit/duplicate/delete, default view selection and fallback for broken default, switch resets temp filters/sorts.
- [ ] Builder: joins/aliases/self-joins, column picker/aliases/order, filter conditions with typed literals, SQL preview, one-way SQL escape warning/discard builder, validation errors/preview.
- [ ] Broken view error panel with Edit view…/Close tab after table drop via SQL.
- [ ] View display settings + column metadata updates after SQL column changes; conditional style rule editor (ordered rules, operators, colors, tri-state bold/italic, preview) and grid rendering; inheritance default rules vs owner rules.

## M4 — File formats

- [ ] Export CSV/TSV/JSON array/NDJSON/XLSX/SQL: source selection (raw/current view/filter/sort), all/result scope, options, raw vs formatted, progress/cancel, large output.
- [ ] Import TSV/JSON/NDJSON/XLSX/SQL via shared wizard: preview/inference, JSON union keys/nesting text, XLSX sheet picker, SQL script partial-state handling and Save disabled until continue/discard.
- [ ] CSV append/column mapping options.

## M5 — Foreign databases, drivers, credentials

- [ ] Connection profile manager (add/edit/delete/test), driver list with bundled/downloaded/available, download with license confirmation/proxy/offline errors and SHA-256 verification, remove downloaded.
- [ ] Master password create/unlock/lock/forget/change flows; remember password; wrong password retries; never displays/logs password; clear-secret reset.
- [ ] Foreign import wizard: browse schemas/tables, select tables/columns, review target names/type mapping, progress/cancel/error rollback.

## M6 — Table/index management and polish

- [ ] Modify table dialog add/rename/drop columns, nullable/type/length changes, PK changes; copy/swap business-copy flow and mid-failure guidance.
- [ ] Index manager list/create/drop (unique/column order); rename/delete table updates/removes view metadata with warnings.
- [ ] Final UX/perf polish, README/docs, full cross-platform release checklist.
