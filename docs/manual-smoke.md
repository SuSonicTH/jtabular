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

Status 2026-12-20: implementation complete; `./mvnw test` is green headless (119 tests, 0 failures/errors, 1 skipped benchmark) and `./mvnw package` builds the runnable jar.

### Automated tests and launch verification (completed)

- [x] Runnable jar launch on the Linux display (`DISPLAY=:0`) with explicit config/workspace dirs:
  FlatLaf shell rendered (File/Table/View/Help menus, Explorer empty hint, Properties panel, status
  bar with Ready/config path, title); log recorded `Main window shown`. Config/workspace overrides and
  portable/path rules unit-tested.
- [x] Workspace lifecycle (`WorkspaceLifecycleTest`, `StorageFilesTest`, `AppContextLifecycleTest`):
  memory project metadata/snapshot, promotion (`SCRIPT TO`/`RUNSCRIPT FROM`, row-count validation,
  failure leaves memory workspace), Save/Save As atomic replace + portable fallback + `.bak` restore,
  read-only/low-space/injected move failures keep original intact and workspace usable/dirty, sidecar
  target lock refusal, Save As releases old lock, reopen copies data, discard deletes workspace, stale
  workspace cleanup keeps live workspace, corrupt/foreign/newer-format files handled, re-open same
  file works, recent files and app async lifecycle wiring.
- [x] Settings/metadata (`ConfigAndMetadataTest` and M0 tests): built-in/global defaults + snapshot,
  column > table > file precedence, invalid pattern fallbacks, UI-state/recent-files persistence,
  all internal metadata tables including view/style schema, format-version migration/rejection,
  corrupt settings DB startup degrades to built-ins with a status warning.
- [x] Schema/model (`SchemaModelTest`): New Table DDL for all M1 types/identity/composite PK,
  validation rules (invalid length/scale/reserved/duplicate/PK null/identity/non-null BLOB), quoted
  unicode/space/quote identifiers, internal/system table hiding, exact metadata filtering for `_`/`%`
  table names, generated columns read-only, type parse/format/reject cases (strict invalid dates,
  decimal/boolean/temporal/timezone, LOB/binary summaries, display patterns, locale decimal).
- [x] Grid/filter/sort/editing (`GridSqlTest`, `GridUiHeadlessTest`, `TableTabTest`): direct and
  materialized key-table pages on composite-PK and `_ROWID_` tables, LOB projection summaries, sort
  state cycling/priority/tiebreakers, chunked typed `IN`/NULL/FALSE/empty semantics, escaped LIKE
  search and truncation probe, distinct honoring other filters/excluding own filter, hidden selection
  count, 5,000 cap and Apply normalization, cancellable queued count/distinct fetch tasks, pending
  cell surviving chunk eviction, materialization error closes session, async edit/add/delete/pending/
  failure/zero-row paths, PK and `_ROWID_` CRUD with dirty/generation updates, unloaded selected rows
  abort delete instead of partial deletion, headless header light/dark paint and 22 px filter hit
  zones, TableTab toolbar/model wiring.
- [x] CSV/TSV (`CsvImportTest`): tokenizer (BOM, CRLF/LF, quoted newlines/doubled quotes/backslash,
  semicolon/pipe/tab, quoted vs unquoted empty, blank lines, unterminated errors), charset detection
  including UTF-32/UTF-16 BOM order and generic UTF-16 LE/BE decoding, delimiter/header heuristics,
  header sanitization, full inference matrix/strict ISO validation, analyzer preview/reanalysis,
  import success for all types/unicode/quoted-empty/trailing missing fields/custom date pattern/TSV,
  target-name sanitization/validation, and rollback+explicit drop on cancellation, conversion,
  range/length/precision and extra-field errors while existing tables remain intact.

### Interactive desktop smoke (manual — not yet performed in this automated session)

These checklist items exercise real modal dialogs/file choosers/visual interaction; underlying logic
is covered by the automated tests above, but a human should walk through them on a desktop before
calling M1 release-verified:

- [ ] New Table dialog: add/remove/reorder columns, type combo, invalid length/precision/scale error
  dialog, PK/identity auto-nullable behavior, H2 error keeps dialog open, success opens table tab.
- [ ] CSV wizard interactive flow: file chooser filter, encoding/delimiter/quote/header/custom-char
  option changes updating preview, clicking/editing column name/type/pattern cells (including
  invalid type blocking Import), progress bar/Cancel Import, error dialog keeps wizard open, success
  opens table.
- [ ] Header sort clicks/Shift-click priorities and Clear Sort; filter popup search/checkbox/NULL/
  Select All/None/Clear/Apply/Cancel, hidden-selected note and truncation hint layout.
- [ ] Inline editing via Enter/F2/double-click, invalid editor dialog staying in edit, Set NULL and
  BOOLEAN checkbox, context menu, Add Row Required values dialog (including CLOB text / rejected
  NOT NULL BLOB message), Delete Rows selection behavior, pending marker rendering.
- [ ] Save/Discard/Cancel prompts (including while an edit is pending), Save As overwrite chooser,
  Open Recent menu, error non-modal dialogs, tab close button, properties panel selection updates,
  explorer double-click/context menu, empty explorer hint, light/dark theme switch, window bounds and
  panel visibility restoration, status bar Loading/row count/filtered/busy messages.

### Cross-platform / real-display release checks (not available on Linux dev host)

- [ ] Real HiDPI/XWayland display at 100%/200%: header/table/dialog fonts and icon alignment.
- [ ] Windows: `%APPDATA%`/`%LOCALAPPDATA%` paths, read-only install portable mode, native sidecar
  lock/cleanup after kill, atomic-replace fallback with target open/locked.
- [ ] macOS: Application Support/Caches paths, Command-key menu accelerators, native chooser/dialog
  appearance.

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
