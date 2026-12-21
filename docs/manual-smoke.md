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

Status 2026-12-20: implementation complete; `./mvnw test` is green headless and `./mvnw package` builds the runnable jar. Automated tests/launch verification completed; interactive desktop smoke items below remain for a human on a display.

### Automated tests and launch verification (completed)

- [x] Runnable jar launch on the Linux display (`DISPLAY=:0`) with explicit config/workspace dirs: FlatLaf shell starts, log records `Main window shown`, exit clean timeout with no startup exception.
- [x] Statement splitter (`SqlConsoleTest`): single/double quotes with doubled escapes, semicolons inside literals/comments/dollar blocks, nested block comments, leading-comment offsets, empty/comment-only segments, trailing statement without semicolon, unterminated string/identifier/comment/dollar errors with offsets; transaction-control detection/rejection text.
- [x] SQL execution/materialization (`SqlConsoleTest`): multi-statement execution, DDL `OK` vs DML update counts, SELECT not dirty vs DML dirty, typed result materialization for INTEGER/DECIMAL/DOUBLE/DATE/TIME/TIMESTAMP/TIMESTAMP WITH TIME ZONE/BOOLEAN/CLOB/BLOB, NULL rows, unique display labels for duplicate/blank labels with original labels retained, internal-name collision labels (`pos`/`c0`/`__jtab_pos`), filter/sort/count/distinct/search/NULL over the materialization, cooperative cancel with progress and session cleanup, stop-on-first-error with statement number/offset and prior commits kept, status formatting.
- [x] SQL history (`SqlConsoleTest`, `AppContextM2Test`): JSON persistence in `settings.db`, newest-first cap of 50, multiline scripts, clear, execution recording, callbacks on EDT, result session closure.
- [x] Destructive SQL recovery (`SqlConsoleTest`): `SHUTDOWN` retains data/schema on file workspaces and on unsaved memory projects (memory workspace is promoted first), `DROP ALL OBJECTS` and individual `_jtabular_setting_` drop restore remembered FILE snapshot and recreate internal tables, `DROP ALL OBJECTS DELETE FILES` recreates the workspace file fresh and leaves the workspace usable, quoted-identifier/malformed statements containing the words do not trigger destructive recovery; promoted file workspaces now close normally (`SET DB_CLOSE_DELAY 0`), healthy recovery probes leave no extra H2 session/connection and closed workspaces do not recreate deleted workspace files, cancelled `SHUTDOWN` after memory promotion sets the promotion flag for tab refresh, and recovery failure sets `recoveryFailed` for UI handling.
- [x] SQL cancellation/classification (`SqlConsoleTest`): cooperative cancellation including `Statement.cancel()` interruption of a long-running query before streaming with workspace remaining usable; `EXPLAIN ANALYZE` of DML marks dirty/bumps generation while `EXPLAIN (ANALYZE) SELECT` stays read-only; result controllers ignore unrelated generation bumps; Run Selection whitespace-only helper.
- [x] Settings/precedence/snapshots (`ColumnDisplaySettingsTest`, `AppContextM2Test`): built-in/global/file snapshots, column > table > file > built-in precedence for label/visibility/order/width/alignment/format, invalid stored width fallback to file snapshot default, result default layout from snapshot width/alignment, format override validation and formatting/parsing round-trips, persistent column updates and override deletion, global changes affect only new workspaces, explicit file snapshot update/copy, invalid global/file settings rejected without mutation, column dialog model validation/preservation of raw invalid text.
- [x] Grid UX (`TableTabM2Test`): display layout applied to live JTable (hidden columns, order, header labels, widths, renderer format override), properties effective settings, invalid save rejected without dirtying, debounced interactive width/reorder persistence to metadata (dirty immediately, flushed by `onWorkspaceSaved` and `reloadAfterSql`, widths clamped to 5000), selected-cell TSV copy with embedded tabs/newlines/quotes escaping and refusal on unloaded selected rows, read-only result tab (buttons/editor disabled, filterable model, snapshot width/alignment defaults, session closed on dispose), base tab reload after SQL schema change and broken state after drop with functional Close Tab button.

### Interactive desktop smoke (manual — not yet performed in this automated session)

- [ ] SQL console dock toggle/resize, Run / Run Selection (Ctrl+Enter / Ctrl+Shift+Enter, whitespace-only selection runs nothing), history dropdown selection and Clear History, stop-on-first-error with statement number/offset, update counts/`OK`/errors/time status, Cancel interrupting a slow query before rows stream.
- [ ] Result tabs materialize large SELECTs with progress/cancel, read-only indicator, filter/sort/distinct popup over materialized result; close releases resources; result width/alignment follows This-file snapshot defaults.
- [ ] Transaction control statements rejected clearly; destructive SQL recovery notices/dialogs (`SHUTDOWN` including unsaved memory projects, `DROP ALL OBJECTS`/`DELETE FILES`, dropped `_jtabular_*` metadata), broken-tab Close Tab button, reopen/recreate table reloads broken tab and re-enables header resize/reorder, recovery-failure Discard Project/Reopen Original File dialog.
- [ ] Settings dialog: Global defaults vs This file, Copy global defaults into this file (no-op when unchanged, no dirty), invalid pattern width/alignment validation messages, theme switch, null display/default width/alignment applied to open tabs.
- [ ] Column display settings dialog: edit label/visibility/order/width/alignment/format override, validation messages, save applies to live grid and properties; interactive column resize/reorder persists immediately dirty and before Save/Exit/tab close; width clamps at 5000 px; column resize/reorder is disabled while lifecycle operations are busy.
- [ ] Add Row Required-values dialog honors per-column date/number format overrides; copy selected cells as TSV via Ctrl/Cmd+C and menu/context menu, with unloaded selected rows refused with a status message; keyboard shortcuts documented in README.

## M3 — Views, joins, conditional styles

Status 2026-12-20: implementation complete; `./mvnw test` is green headless and `./mvnw package` builds the runnable jar. Automated tests/launch verification completed; interactive desktop smoke items below remain for a human on a display.

### Automated tests and launch verification (completed)

- [x] View validation (`ViewsTest`): empty/blank, multiple statements, non-SELECT/WITH, `?` outside literals/comments vs quoted/commented/dollar-quoted `?`, leading comments, WITH/DISTINCT/ORDER BY, trailing semicolon/line comment, duplicate-label alias guidance, typed output metadata extraction, preview rows/limits.
- [x] Builder (`ViewsTest`): INNER/LEFT/RIGHT/FULL/CROSS joins, self-joins, aliases, column output aliases/order, filter literals (numeric, decimal, boolean, text quoting, date/time/timestamp/timestamp-tz, LIKE escaping, BETWEEN), structural validation errors (duplicate aliases, CROSS/non-CROSS conditions, unknown aliases/operators, missing/invalid literals), builder JSON round-trip/malformed errors, FULL join preview semantics.
- [x] View repository/service/persistence (`ViewsTest`): create/edit/duplicate/delete, name validation/reserved (including `_jtabular_` and `Table`)/duplicate rejection, default exclusivity/set/clear, duplicate metadata copy, delete removal of view style rules and column display settings, Save/reopen persistence of definitions/default/builder JSON/display settings/default rules, view metadata reconciliation removal/new-label ordering/idempotence and automatic reconciliation on SQL edit.
- [x] View materialization/grid (`ViewsTest`): session-local materialization preserving inner ORDER BY, filtering/sorting/distinct search over materialization, mid-stream cancellation closing its session, GridDataController multi-chunk loading across 2,500 rows, session closure cleanup.
- [x] Conditional styles (`StyleRulesTest`): typed comparisons (integer/decimal/float/boolean/text/date/time/timestamp/tz), BETWEEN, CONTAINS/STARTS_WITH display text and case sensitivity, NULL only IS_NULL, first-match-wins/non-null fields, label rule matching, bound/unbound validation, normalization/equality, owner list inheritance without concatenation, global DEFAULT rule persistence, new-project snapshot, copy-global display+rules no-op, default-rule read failure status warning, destructive metadata recovery restoring DEFAULT rules.
- [x] Table tab integration (`TableTabM3Test`): default view open, picker contents/selection, read-only state/properties, view display settings persistence and interactive resize, view/default style rendering, view switch clearing sort/filter, switching back to editable Table, broken default fallback to Table, broken selected view error panel with Edit view…/Close Tab, fix-and-retry reload, direct `reloadAfterSql` after table drop marking active view broken and after base column changes reconciling display metadata, closed-tab view metadata reconciliation on next open, atomic display+style validation rejecting before any metadata commit and valid combined save, cancelled view-load recovery without a stuck loading panel. The SQL-console/MainWindow refresh wiring is exercised through these TableTab reload paths and remains covered by the interactive checklist below.
- [x] Runnable jar launch on Linux display (`DISPLAY=:0`) with explicit config/workspace dirs: FlatLaf shell starts, log records `Main window shown`, clean exit.

### Interactive desktop smoke (manual — not yet performed in this automated session)

- [ ] View manager/picker: create/edit/duplicate/delete, default view selection and fallback for broken default, switch resets temp filters/sorts.
- [ ] Builder: joins/aliases/self-joins, column picker/aliases/order, filter conditions with typed literals, SQL preview, one-way SQL escape warning/discard builder, validation errors/preview.
- [ ] Broken view error panel with Edit view…/Close tab after table drop via SQL console, and retry after fixing/recreating; SQL console ALTER/DROP with an open view tab reloading via MainWindow.
- [ ] View display settings + column metadata updates after SQL column changes; conditional style rule editor (ordered rules, operators, colors, tri-state bold/italic, preview) and grid rendering; inheritance default rules vs owner rules; Save/import during a slow view materialization recovers after the lifecycle operation.
- [ ] Explorer nested views double-click/context Open; Settings default style rules dialogs and Copy global defaults including rules; view toolbar picker/labels and broken-view panel layout on light/dark theme.

## M4 — File formats

Status 2026-12-20: implementation complete; `./mvnw test` is green headless and `./mvnw package` builds the runnable jar. Automated tests/launch verification completed; interactive desktop smoke items below remain for a human on a display.

### Automated tests and launch verification (completed)

- [x] Delimited export (`FileFormatsTest`): CSV/TSV raw canonical values (ISO temporals, plain decimals, booleans), null representation, quote/delimiter/newline/embedded-quote escaping, header toggle, formatted export with per-column format overrides and boolean display text, filtered/sorted base-table source ordering, progress callback and exact row counts.
- [x] JSON/NDJSON export and import (`FileFormatsTest`): Jackson streaming array/NDJSON output, null/boolean/number fidelity, round-trip type inference, JSON union keys stable order, missing keys NULL, quoted empty strings preserved, nested objects/arrays stored as compact JSON text, streaming import batching and table creation.
- [x] XLSX export/import (`FileFormatsTest`): SXSSF streaming export of 250 rows across the 100-row window, typed numeric/boolean/date cells, sheet-name sanitization, event-model/StAX streaming reader, sheet listing/picker, header detection/override, multi-sheet workbook selected-sheet import and date/number inference.
- [x] SQL script export/import (`FileFormatsTest`): schema DDL + typed literal INSERT export, import into another workspace with committed rows, failure after DDL+DML reports partial state, executed count/statement number/offset, rolls back pending DML while keeping implicit DDL changes, first-statement failure reports no partial state, cancellation stops before execution.
- [x] CSV append/mapping (`FileFormatsTest`): append to existing table with mapped source columns, skipped column, case-insensitive target matching, quoted-empty string vs unquoted NULL, target length/type validation, invalid row error reporting and full rollback leaving existing rows/table intact.
- [x] Export cancellation/materialized source (`FileFormatsTest`): cooperative cancellation deletes the partial output file; exporting a materialized result with outer header filter uses internal positional columns and preserves JSON escaping. `TabularImportService`/`CsvImportService` memory promotion, batching and rollback are covered by the same suite; `./mvnw package` builds the runnable jar.
- [x] Runnable jar launch on Linux display (`DISPLAY=:0`) with explicit config/workspace dirs: FlatLaf shell starts, log records `Main window shown`, clean exit.

### Interactive desktop smoke (manual — not yet performed in this automated session)

- [ ] Export dialog: format/source selection (raw table vs current view/filter/sort), header/delimiter/quote/encoding/NULL text, raw vs formatted values, XLSX sheet name, file extension/overwrite confirmation, progress/cancel on a large export, cancel deletes partial file.
- [ ] Import JSON/NDJSON and XLSX wizards: preview/type edits/pattern fields, XLSX sheet picker and header toggle updating preview, target validation, progress/cancel, error keeps wizard open, success opens imported table.
- [ ] Import SQL script dialog: bounded preview, progress/cancel, statement number/offset failure details, partial-state dialog Continue with Partial Import / Discard Project / Reopen Original File, Save disabled until resolved, File → Resolve SQL Import… flow.
- [ ] CSV wizard append: existing-table combo, per-column target mapping including `(skip)`, validation messages for missing/duplicate mappings, successful append and rollback on error.

## M5 — Foreign databases, drivers, credentials

Status 2026-12-20: implementation complete; `./mvnw test` is green headless and `./mvnw package` builds the runnable jar. Automated tests/launch verification completed; interactive desktop smoke items below remain for a human on a display (real remote servers/downloads require network availability).

### Automated tests and launch verification (completed)

- [x] Secret store (`SecretStoreTest`): master-password min length/metadata (PBKDF2-HMAC-SHA256, 16-byte salt, stored iterations including 600,000 default), verifier encryption/wrong-password failure/retry, char[] clearing, lock/unlock, unique IV/ciphertext for identical plaintexts, AAD mismatch failure, wrong-old-password change leaves store intact, change re-encrypts secrets/verifier with new salt/key, reset deletes secrets/metadata and clears profile remember flags.
- [x] Driver catalog/download (`DriverAndConnectionTest`): bundled/downloadable catalog pins, coordinates/license/URL building for all database types, license acceptance required, download + SHA-256 verification + metadata recording, tamper/missing jar mismatch errors, wrong-hash download discarded with no temp leftovers, offline/proxy error wording, bundled remove refusal, downloaded remove; fixture driver jar loaded through child `URLClassLoader`/direct `Driver.connect` with password clearing and cache invalidation/hash re-verification; bundled H2 connect and daemon-worker test path; schema v2→v3 in-place migration and newer-schema refusal without modifying a newer database.
- [x] Connection profiles (`DriverAndConnectionTest`): CRUD, case-insensitive unique names, driver/port/host/database validation, remember-password secret reference, secret deletion on profile delete, persistence.
- [x] Foreign metadata/type mapping (`ForeignImportTest`): JDBC type mapping matrix/loss warnings/override parsing, schema/table/column browsing excluding system schemas, preview including LOB summaries and nulls, config validation (duplicates/reserved/invalid/unknown tables, invalid types/lengths), H2 foreign import of typed rows/LOBs/nulls, 6,000-row batch streaming, progress totals, rollback/drop on conversion failure and cancellation, multiple-table partial failure state, early validation failure password clearing, memory-workspace promotion, existing-target validation, AppContext async lifecycle/dirty restoration and progress callback on EDT.
- [x] Runnable jar launch on Linux display (`DISPLAY=:0`) with explicit config/workspace dirs: FlatLaf shell starts, log records `Main window shown`, clean exit.

### Interactive desktop smoke (manual — not yet performed in this automated session)

- [ ] Settings → Connections: add/edit/delete/test profile, remember password, blank edit keeps existing secret, wrong master password retries, direct database password fallback when unlock cancelled, master password create/unlock/lock/change/delete-all-reset, passwords never shown/logged.
- [ ] Settings → Drivers: list bundled/downloaded/available, license view, download with license confirmation and progress/cancel, SHA mismatch/offline/proxy errors, remove downloaded, bundled non-removable.
- [ ] Real remote databases where available (PostgreSQL/SQLite/MariaDB; downloaded MySQL/SQL Server/DuckDB): connection test and foreign import wizard multi-table/schema browsing, column review/type override, preview dialog, progress/cancel, retry after failure. (Network/server absence does not block unit tests; mark as release check.)
- [ ] File → Import from Database…: profile/schema/table selection, checkboxes/target names, columns review edits/warnings, import success opens first table, failure/partial-state details remain visible.

## M6 — Table/index management and polish

Status 2026-12-20: implementation complete; `./mvnw test` is green headless and `./mvnw package` builds the runnable jar. Automated tests/launch verification completed; interactive desktop smoke items below remain for a human on a display.

### Automated tests and launch verification (completed)

- [x] Index manager (`TableManagementTest`): create unique/non-unique indexes with ordered columns and ASC/DESC, list indexes including primary-key/system flags, validation for duplicate name/unknown/duplicate/empty columns/reserved names, drop user indexes, protect primary-key/system indexes, dirty/generation updates.
- [x] Modify table business-copy (`TableManagementTest`): native pure rename and rename-path/in-place modifications add/rename/drop/type-change columns, preserve exact types (`VARCHAR_IGNORECASE`, `REAL`, fixed `BINARY`, etc.), identity generation mode (`ALWAYS`/`BY DEFAULT`) and restart, defaults on unchanged types (dropped with warning on type change), generated columns and composite primary-key order, UNIQUE/CHECK/outgoing and self-referencing foreign-key constraints, reject incoming foreign-key modifications with guidance, validate generated-expression column references, handle all-column replacement (nullable/identity/reject NOT NULL), validate row counts, recreate indexes with renamed-column mapping and drop indexes on dropped columns, update table/column/view display settings and TABLE/VIEW style-rule owners/columns, warn about affected views/dropped metadata, clean temp tables, restore original intact on copy/conversion failure, and reject invalid specs (duplicates, reserved/existing names, PK/identity constraints, unknown source, invalid type parameters, generated-column edits, empty columns).
- [x] Rename/delete table (`TableManagementTest`): rename updates view definitions/display/style metadata and preserves data/indexes with warnings; delete removes table, views and related metadata while keeping other tables' metadata and returning removed-view warnings.
- [x] AppContext schema task (`TableManagementTest`): runs off-EDT, lifecycle busy restored, workspace dirty/index persisted, failures propagate partial-state flags.
- [x] Final full suite/package: `./mvnw test` green headless (all M0–M6 tests; 1 skipped M0 benchmark) and `./mvnw package` produces `target/jtabular.jar`; Linux display launch (`DISPLAY=:0`, explicit config/workspace dirs) starts the FlatLaf shell and logs `Main window shown`. Docs/README/NOTICE/decisions/manual smoke updated through M6.

### Interactive desktop smoke (manual — not yet performed in this automated session)

- [ ] Modify Table dialog: add/remove/reorder columns, rename table/columns, type/length/nullability/PK/identity edits, generated-column protection, validation dialogs, successful apply reloads tab/explorer/properties, warnings shown for views/dropped metadata/indexes, conversion failure leaves original table intact and reports errors.
- [ ] Rename Table / Delete Table flows: input/confirmation dialogs, tab closing/reopening/focusing, explorer refresh, view metadata warnings, other tables/metadata untouched, discard/reopen guidance if partial failure.
- [ ] Index Manager: list indexes, create unique/non-unique with ordered columns and ASC/DESC checkboxes, validation errors, drop user index, primary/system index protection, refresh after changes.
- [ ] Full regression smoke of prior milestones on a real display (M1 CSV/New Table/grid editing/filter/sort/Save/Open, M2 SQL console/settings/result tabs, M3 view builder/manager/styles, M4 exports/imports/SQL partial state/CSV append, M5 connections/drivers/master password/foreign import).

### Final cross-platform release checklist (requires target OS/display/network; not available on Linux dev host)

- [ ] Linux real display HiDPI/XWayland at 100%/200%: header/dialog/font/icon alignment, FlatLaf light/dark across all new dialogs, keyboard focus/tab order, status/progress rendering.
- [ ] Windows: `%APPDATA%\jtabular` / `%LOCALAPPDATA%\jtabular\cache` paths, read-only install portable mode, native sidecar lock/cleanup after kill, atomic-replace fallback with target open/locked, downloaded driver jar removal after clearing classloader cache.
- [ ] macOS: Application Support/Caches paths, Command-key menu accelerators/masks, native chooser/dialog appearance, driver jar loading/removal.
- [ ] Real remote databases/downloads: Maven Central driver downloads with license confirmation/proxy/offline/SHA mismatch, bundled and downloaded drivers connecting to PostgreSQL/SQLite/MariaDB/MySQL/SQL Server/DuckDB as available, foreign import wizard multi-schema/table/LOB behavior.
- [ ] Large-file performance checks for export/import/foreign import/copy-swap alter on target filesystem; >2B-row count error behavior; cancellation responsiveness.
