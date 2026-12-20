# jtabular — Implementation Plan

Revision 2 — incorporates the independent architecture review (working-copy protocol, settings concurrency, materialized grid chunking, filter semantics, async edit protocol, view rules, driver/crypto details, M0 verification). No source files have been created; this document is the implementation contract.

## 1. Summary and locked decisions

| Area | Decision |
|---|---|
| Name / coordinates | Tool name **jtabular**; Maven single module; groupId and package root `net.weichware.jtable`; artifactId `jtabular`; shaded jar `target/jtabular.jar` |
| Toolchain | Java 25, Maven wrapper, Lombok, H2 2.x (latest stable at M0, exact version pinned and recorded), FlatLaf, SLF4J/Logback, Commons CSV, Jackson, Apache POI (later), JDBC drivers; JUnit 5 + AssertJ for tests. No CI. |
| UI | Swing + FlatLaf. Main window: menu bar, status bar, hideable left/right panels, central `JTabbedPane` (one tab per table; query result tabs alongside). |
| Config | OS-native config dirs; portable mode uses `settings.db.mv.db` beside the jar. Global defaults, UI state, SQL history, connection profiles and encrypted secrets live in `settings.db`. |
| Native format | Raw H2 database file, physical name `<name>.jtab.mv.db`. All data and file settings are in H2 tables; metadata tables use prefix `_jtabular_`. |
| Project model | One project per window. **Working-copy model**: opening copies the file to a temp workspace; all edits commit to the working H2 DB; Save atomically replaces the `.jtab` file; closing without Save discards everything; a crash loses everything since the last Save. New projects are in-memory H2 until promoted to a file workspace before the first import or first Save. |
| Settings snapshot | New projects (and foreign H2 files opened) snapshot all global display defaults into `_jtabular_` tables. A `.jtab` is self-contained and never follows later changes to global defaults. |
| Grid | SQL-backed virtual model for millions of rows, continuously scrollable, no paging UI. Base tables editable (inline edit, add/delete rows). Views and SQL results read-only. |
| M1 | Walking skeleton plus: multi-column sort (Shift-click priority), Excel-style header filter (multi-value checkbox list with search and NULL), inline editing, add/delete rows, New Table dialog, CSV import wizard with preview. |
| Views | App-only virtual views (saved SQL + builder metadata + display metadata; NOT H2 objects). Visual builder with one-way SQL escape; picker inside the table tab (`Table` + views); optional default view; must have unique output labels. |
| Display rules | Column label, visibility, order, width, alignment, number/date/time formats; ordered simple conditional style rules (first match wins; see §9). |
| Edit safety | No undo/redo, no delete confirmations, SQL runs as typed. Working-copy discard is the recovery mechanism. |
| Credentials | Connection profiles in `settings.db`; passwords optional, encrypted with AES-256-GCM under a master password. Never in `.jtab` or logs. |
| Drivers | Bundle H2, PostgreSQL, SQLite and MariaDB Connector/J (MySQL-compatible). Other drivers downloaded on demand from Maven Central (pinned SHA-256) into `<config>/drivers/`. |
| SQL console | Toggleable bottom dock with Run/Run Selection, history, stop-on-first-error; row-returning statements materialize into temporary read-only result tabs using the same virtual grid/filter/sort. Scheduled M2 (not M1). |
| Testing | Headless JUnit 5 + AssertJ tests against temporary H2 DBs, run locally; per-milestone manual smoke checklist for dialogs/platform behavior. |

### Documentation artifacts (created during implementation)

- `docs/m0-findings.md` — M0 prototype/benchmark results and chosen thresholds/versions.
- `docs/decisions.md` — every implementation decision not fixed by this plan ("least surprising option, recorded here").
- `docs/manual-smoke.md` — per-milestone manual UI/platform checklist.
- `LICENSE`, `NOTICE` — project and bundled dependency/driver licenses.

## 2. Build, packaging, dependencies

- `pom.xml` with Maven wrapper committed (`mvnw`, `mvnw.cmd`, `.mvn/wrapper`). Single module.
- Java `release=25`. Because JDK 23+ disables implicit annotation processing, configure `maven-compiler-plugin` (3.14+) with Lombok in `<annotationProcessorPaths>`, using the newest Lombok. If Lombok cannot run on JDK 25, drop Lombok (implementation detail; do not block M0).
- Shade plugin builds one runnable jar with `Main-Class` and `ServicesResourceTransformer` so `META-INF/services/java.sql.Driver` lists every bundled driver. Exclude signature files (`META-INF/*.SF`, `*.DSA`, `*.RSA`) and preserve Multi-Release manifest attributes. Verify jar paths with spaces.
- Dependencies: H2 (pinned), FlatLaf, Lombok, SLF4J API + Logback, Apache Commons CSV, Jackson Databind (JSON import/export and optional stored structured metadata), Apache POI (M4), PostgreSQL JDBC, SQLite JDBC (Xerial), MariaDB Connector/J (LGPL; used as the MySQL-compatible driver — do **not** bundle MySQL Connector/J because of its GPL license; it can be offered as a download-only driver), JUnit 5 + AssertJ (test). Use the latest stable patch release of each at M0 and record versions in `docs/m0-findings.md`.
- No Spring, no external DI. Manual composition root `AppContext`; constructor injection.
- Logging: `SLF4J`/Logback; rolling file `<config>/logs/jtabular.log` (create dirs; fail with a clear message if unwritable), console at WARN only. Never log row data, SQL bind values, passwords or master-password material. Uncaught exceptions are logged and shown in a dialog; background failures surface to the initiating UI.

### Repository layout

```
pom.xml, mvnw, mvnw.cmd, .mvn/
src/main/java/net/weichware/jtable/
  app/       main, AppContext, MainWindow, actions, executors, error handling
  config/    ConfigLocator, SettingsStore, global defaults, UI state, history, profiles
  storage/   Workspace, file open/save, metadata schema + migrations, JDBC helpers
  model/     schema introspection, table identity, type conversion, table create
  grid/      RowSource, query specs/SQL builder, materialization, virtual model, header/grid UI
  query/     SQL console dock, statement splitter, result materialization (M2)
  views/     view definitions, builder dialog, validation, view picker integration (M3)
  io/        CSV import/export wizard framework and formats (M1 CSV, M4 rest)
  security/  master password KDF, AES-GCM secret store, driver loader (M5)
  ui/        shared Swing components, dialogs, settings panels, FlatLaf setup
src/test/java/...
docs/
```

### Threading and executors

- **EDT**: all Swing access only.
- **FetcherPool** (`ExecutorService`, bounded ~2–4 threads): cancelable grid row counts, chunk fetches, distinct-value lists, materializations. Tasks check generation/cancellation before completing.
- **LongOpPool** (single thread): imports, exports, Save/open/promote, DDL from dialogs, SQL console executions, materialization planning when triggered as long work. A single writer/serialized long-operation policy avoids concurrent write surprises; grid fetches may run concurrently with reads under H2 MVCC but are cancelled/ignored by generation when data changes.
- Components never share a `Connection` across threads. All connections come from a `Workspace` provider (and a separate short-lived `SettingsStore` connection per operation).

## 3. Configuration and settings store

### Directory resolution (`ConfigLocator`)

1. If system property `-Djtabular.config=<dir>` is set, use it (tests and explicit override).
2. If CLI flag `--portable` is present, use the directory containing the jar (creating it is an error if not writable). If `<jarDir>/settings.db.mv.db` exists on any launch, use the jar directory automatically (portable mode).
3. Otherwise OS-native:
   - Linux/other POSIX: `$XDG_CONFIG_HOME/jtabular` if set and non-empty, else `~/.config/jtabular`.
   - macOS (`os.name` starts with Mac): `~/Library/Application Support/jtabular`.
   - Windows: `%APPDATA%\jtabular` (fall back to `~/AppData/Roaming/jtabular`).
- Logical settings database name is `settings.db`; H2 URL base is `<config>/settings.db`; physical file is **`settings.db.mv.db`**. Portable detection checks the physical file. Documents/UI may call it `settings.db`.
- Downloaded drivers: `<config>/drivers/`.
- Logs: `<config>/logs/jtabular.log`.
- Workspace cache dir is independent of config: system property `-Djtabular.workspaceDir=<dir>` if set; else POSIX `$XDG_CACHE_HOME/jtabular` or `~/.cache/jtabular`, macOS `~/Library/Caches/jtabular`, Windows `%LOCALAPPDATA%\jtabular\cache`. Keep these exact directories in `ConfigLocator` tests. Portable mode does not move the cache (jar dir may be read-only).

### settings.db concurrency and schema

- Open a short-lived H2 connection per settings operation, serialized through one `SettingsExecutor` thread with retry (3 attempts, 100–300 ms backoff) on H2 file-lock errors. Do not hold a connection open, do not use `AUTO_SERVER=TRUE`. If a write still fails (another instance actively writing), surface an error; UI-state writes are best-effort. Reads that cannot open the file fall back to built-in defaults with a status warning.
- Open with `DB_CLOSE_ON_EXIT=FALSE`; each operation closes its connection. `SHUTDOWN` is not needed for short operations, but close connections promptly.
- Tables (all prefixed `_jtabular_`):
  - `_jtabular_meta_` — store schema version, app version.
  - `_jtabular_setting_` — global defaults and UI state. UI state includes window bounds, side-panel visibility, SQL dock visibility, theme, recent files (paths, prune missing/duplicates on load), SQL history (may contain sensitive SQL; "Clear history" action; never logs).
  - `_jtabular_connection_` — connection profiles: id/name, driver id, JDBC URL template fields (host/port/database or URL), user, optional encrypted-password reference. No secrets in this table.
  - `_jtabular_secret_` — version, KDF salt/iterations/algorithm (store-level metadata in `_jtabular_meta_` or a dedicated row), per-secret IV, ciphertext, AAD/profile id, verifier record (see §13).
- Schema version migrations run in a transaction where H2 permits; record versions. Never silently ignore a newer schema version; report a clear error.

### File metadata schema (in each `.jtab` working DB)

Exact DDL is finalized in `storage` with migrations/tests; logical model:

- `_jtabular_meta_` — `format_version`, `app_version`, `h2_version`, `created`.
- `_jtabular_setting_` — columns `(scope VARCHAR, owner VARCHAR, name VARCHAR, value VARCHAR)` with PK `(scope, owner, name)`. Scopes: `FILE` (file defaults snapshot), `TABLE` (owner = qualified table id), `VIEW` (owner = qualified table id + view name), `COLUMN` (owner = object + column/label). Values are strings or JSON for structured values (column display settings may be stored as normalized keys or JSON; pick one and keep it stable).
- `_jtabular_view_` — table identity (schema, table), view name, SQL text, `source_mode` (`BUILDER`/`SQL`), optional builder-spec JSON, `is_default` boolean. PK `(schema, table, view_name)`.
- `_jtabular_style_rule_` — owner scope (`TABLE`, `VIEW`, `DEFAULT`), owner identity, ordinal, column label/name, operator, literal1, literal2 (nullable), fg ARGB (nullable), bg ARGB (nullable), bold (nullable boolean), italic (nullable boolean). PK `(owner_scope, owner_id, ordinal)`.
- All names are created unquoted at DDL time (H2 stores uppercase; matches case-insensitive prefix checks). Table/object identity is `(schema, table)`; always quote identifiers using a tested `SqlIdentifiers.quote()` helper (double quotes escaped by doubling).
- Internal tables are hidden from explorer, import/export lists and table pickers by case-insensitive prefix `_jtabular_`; the prefix is reserved in all UI-created names. SQL console users can still reference them directly (accepted, no guardrails); see recovery behavior in §11.
- User tables in non-PUBLIC schemas are supported in explorer (shown qualified as `SCHEMA.TABLE`; PUBLIC shown unqualified). New Table dialog creates in PUBLIC. `INFORMATION_SCHEMA` and other H2 system schemas are hidden.

### Settings snapshot and inheritance

- Snapshot timing: when a new project is created, and when opening a foreign H2 database lacking `_jtabular_` metadata, copy the current global display defaults from `settings.db` into the working DB's `_jtabular_setting_` (`FILE` scope + default style rules in `_jtabular_style_rule_` with `DEFAULT` owner). Do not refresh the snapshot on later Saves; later changes to global defaults affect only new projects/foreign-file initialization.
- Settings dialog has two explicit scopes: "Global defaults (new files)" editing settings.db, and "This file" editing the file's snapshot; plus an explicit "Copy global defaults into this file" action.
- Opening an older file missing newly introduced keys: fill missing keys with built-in defaults in memory (migration may write them to the working copy without marking dirty).
- Resolution inside a file: column-specific setting > view/table-specific setting > file snapshot. Style rules are list-inherited as a whole: an owner's own ordered rule list is used if non-empty, otherwise the snapshot default list; never concatenate lists.
- Format syntax: Java `DateTimeFormatter` patterns for `DATE`, `TIME`, `TIMESTAMP`, `TIMESTAMP WITH TIME ZONE`; Java `DecimalFormat` patterns for numeric types. Locale is the system default (`Locale.getDefault()`); `TIMESTAMP WITH TIME ZONE` keeps its offset/zone (no cross-zone conversion); plain timestamps are displayed as-is. Validate patterns in settings UI (parse test with a sample value) and fall back to built-in defaults with a warning if invalid. Built-in defaults are defined as constants (ISO-like date/time/timestamp, `#,##0.###`-style decimal pattern, null display blank) and tested for format/parse round-trips.

## 4. Workspace, project lifecycle, `.jtab` files

### Workspace contract

- `Workspace` owns:
  - a working directory under the cache dir (`ws-<uuid>/`), holding `workspace.mv.db`, an H2 workspace lock/marker, and an app liveness lock file. Open a `FileChannel` lock on the app lock file for the workspace lifetime; startup cleanup deletes stale workspace dirs only after acquiring that lock (live ones are skipped). Record pid/start time in the marker for diagnostics.
  - a connection provider: `withConnection`/`open()` returns a fresh H2 connection per operation, constructed from the workspace URL. Never expose a connection for long-term use except dedicated session connections created explicitly by a `RowSource` materialization (closed on invalidation/Save/close). All work uses `jdbc:h2:file:<base>` where `<base>` is the workspace file path **without** `.mv.db`, with `;DB_CLOSE_ON_EXIT=FALSE` (and `;IFEXISTS=TRUE` when re-opening an existing DB).
  - a state machine/read-write lock: shared access for normal operations, exclusive lifecycle operations for promote/Save/open/close. Lifecycle operations cancel and await fetcher tasks, wait for LongOpPool to be idle, wait for pending grid edits, and disable mutating UI actions.
- In-memory new project: URL `jdbc:h2:mem:ws_<uuid>;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE` (unique name so parallel tests do not collide). `promoteToFile()` is the single promotion path: quiesce → `SCRIPT TO '<workspaceDir>/dump.sql'` from the memory DB → open a new file-backed workspace DB → `RUNSCRIPT FROM '<workspaceDir>/dump.sql'` → validate success and row counts → `SHUTDOWN` the memory DB → swap workspaces → delete dump. Always call `promoteToFile()` before any import (CSV/foreign/script) and before the first Save; failure leaves the memory workspace intact and usable.
- Free-space check: before copying an opened file into the workspace and before Save, require usable space on the destination FileStore for at least the source DB size plus a safety margin (e.g., 64 MB or 10%, whichever is larger). Fail with a clear message if insufficient.
- Executors: fetcher operations run on FetcherPool with `Future.cancel`; lifecycle waits and cancels. Long operations (import/export, Save, SQL execution, materialization planning) run on LongOpPool; Save/open/promote are rejected or wait while a LongOp is active (show busy state), rather than running concurrently.

### File naming and URLs

- Project file physical name is `<name>.jtab.mv.db`. Normalize user input: strip a trailing `.mv.db` then a trailing `.jtab` when deriving `<name>`; Save appends `.jtab.mv.db`. File chooser filter `*.jtab.mv.db`; display name omits both suffixes.
- H2 access always uses the base path without `.mv.db`; for a physical file `<dir>/foo.jtab.mv.db`, the URL base is `<dir>/foo.jtab`. Verify in M0 whether H2 accepts the full `foo.jtab.mv.db` path; regardless, the URL builder strips only `.mv.db` and appends the required URL text. For workspace copies the file is named `workspace.mv.db`, so base is `<ws>/workspace`.
- H2 file DBs are never opened with relative paths; resolve to absolute normalized paths.

### Target file lock and second-instance policy

- Acquire an OS `FileLock` on a sibling **sidecar** file `<dir>/<name>.jtab.lock` (not on the data file) for the lifetime of an open project, and before writing a Save As target. If the lock is held, refuse to open that project / refuse Save As with a clear message ("already open in another jtabular instance"). Release the old lock after a successful Save As. Lock files may remain on disk; they are empty and reusable. Never lock the `.mv.db` data file (on Windows an open handle would block atomic replacement).
- Opening validates the file exists and is readable; missing required parent dirs on Save are created (error if not possible).

### Lifecycle operations

- **New project**: create memory workspace; initialize internal schema and snapshot current global defaults; mark clean. No original file yet (path null). Save prompts for a target path (Save As flow).
- **Open**: normalize path → acquire sidecar lock → check free space → copy original bytes to `<workspace>/workspace.mv.db` → open with `IFEXISTS=TRUE` → validate H2 and read `format_version`:
  - H2 open/validation failure: delete workspace, release lock, show clear error (foreign/non-H2/corrupt/newer-H2-format errors get specific messages).
  - Missing `_jtabular_` metadata: create internal schema and snapshot defaults in the working copy; **dirty stays false** (original untouched unless the user makes a change and saves).
  - Older `format_version`: run migrations in working copy; **dirty stays false** (saving later persists the upgrade). Newer `format_version`: refuse with "created by a newer jtabular"; never modify.
  - Success: clean state, open explorer/first tab, add to recent files in settings.db.
- **Dirty tracking**: application-level boolean set true when a user-visible change commits (grid edit/add/delete success, import success, SQL DML/DDL success, table create/alter/drop, view/settings/display/style edits). Failed or cancelled operations do not set it; open-time initialization/migration do not set it. Prompt Save / Discard / Cancel on New/Open/Close/Exit when dirty. Title shows name/path + `*` when dirty.
- **Save / Save As** (exclusive lifecycle op):
  1. Quiesce: cancel/await FetcherPool, wait for LongOpPool idle and pending grid edits, disable mutating UI, reject if workspace/DB is in an unrecoverable SQL-console state (see §11; offer reload/discard).
  2. For Save As, acquire target sidecar lock first (refuse if held); ensure free space.
  3. Ensure file-backed via `promoteToFile()` if memory.
  4. Execute `SHUTDOWN` over an admin connection. The provider enters closed state and refuses new connections until reopened. (No `CHECKPOINT` needed.)
  5. Copy `<workspace>/workspace.mv.db` to a sibling temp file in the target directory (e.g., `.<name>.jtab.mv.db.tmp-<uuid>`), force the file (and directory where supported), then atomically replace the target using `Files.move(temp, target, ATOMIC_MOVE, REPLACE_EXISTING)`. Windows fallback if atomic replace fails: if target exists move it to `<target>.bak`, move temp into place, delete `.bak`; on any failure restore/leave the original target intact. Never truncate the target directly.
  6. On success: reopen the workspace DB, invalidate ALL data caches and cached row identities/positions (rowids may change), reload open grids preserving view picker/filter/sort state where possible, mark clean, update current path/title/working-file lock, add to recent files in settings.db, release old lock for Save As, mark clean.
  7. On failure at any step: original target intact; reopen workspace if it was shut down; remain dirty; show the error including the temp/target path; workspace stays usable.
- **Discard / close**: if dirty, prompt; wait for writes; `SHUTDOWN` (memory: `SHUTDOWN` via connection) and close workspace connections; release target and workspace locks; delete workspace directory. Original files are never touched. Crash loses the workspace (OS releases locks); startup cleans stale workspace dirs.
- **SQL console survival** is part of Workspace reconnection rules (§11).

## 5. Schema model, types, and New Table dialog

- Introspection via JDBC `DatabaseMetaData` plus H2 `INFORMATION_SCHEMA` for H2-specific flags (identity/generated, column type name, precision/scale, nullable, default, primary-key membership/order). Map to internal `DataType` categories: INTEGER, DECIMAL, FLOAT, BOOLEAN, TEXT, DATE, TIME, TIMESTAMP, TIMESTAMP_TZ, BINARY, LOB, OTHER/unknown. Always-quoted identifier helper; case/space/unicode identifiers must round-trip.
- Physical column ordering from metadata; display order/visibility/label are metadata overlays. Column identity is the JDBC label/name as stored in metadata; comparisons for metadata keys are case-sensitive after resolving via metadata lookup.
- **M1 type set for the New Table dialog**: `VARCHAR(n)` (required positive length; default 255), `CHAR(n)`, `INTEGER`, `BIGINT`, `SMALLINT`, `BOOLEAN`, `DECIMAL(p,s)` (valid p/s), `DOUBLE PRECISION`, `DATE`, `TIME`, `TIMESTAMP`, `CLOB` (read-only in grid), `BLOB` (read-only in grid). Optional `GENERATED BY DEFAULT AS IDENTITY` on integer types. Out-of-scope types can still arrive through SQL `CREATE TABLE`/CSV/external imports; they are shown read-only.
- **New Table dialog (M1)**: table name (validated nonblank, not reserved prefix, not existing in PUBLIC), columns table with name, type selector, length/precision/scale, nullable (default true), primary key checkbox (multiple allowed, ordered by row order), identity checkbox on integer types (requires PK or unique? keep simple: allow identity on single integer column; validate at most one identity, identity column implied NOT NULL). Add/Remove/Reorder (Up/Down) columns; at least one column; validate names unique nonblank and PK columns NOT NULL. Generates H2 `CREATE TABLE` with quoted identifiers, PK constraint; executes on LongOpPool; on success mark dirty, refresh explorer, open table tab. On error show H2 message in dialog and keep dialog open. No ALTER/index UI in M1 (see M6).
- Explorer/table objects: base tables only (views are app metadata, not H2 objects; system schemas and internal tables hidden). Empty projects show an empty explorer with a hint; no tables auto-open.

## 6. Virtual grid: sources, materialization, chunking

- **RowSource** kinds:
  - `TableSource` (base table, editable): identity from primary-key columns if present, else H2 `_ROWID_` for rowid tables without PK (H2 2.x only exposes `_ROWID_` on tables without a PK; verify in M0). If neither is available, use an all-columns fallback match with affected-row-count check and error on ambiguity (rare).
  - `ViewSource` (read-only): saved view SQL wrapped as a derived table.
  - `ResultSource` (read-only, M2): materialized SQL console result.
- **QuerySpec**: source, visible columns (label + source expression/column), hidden identity/key columns, filter predicates, multi-column sort list, chunk offset/limit. SQL builder always quotes identifiers and binds values with `PreparedStatement`; never interpolates values.
- Default order: base tables without user sort use primary-key columns ascending, else `_ROWID_` ascending (deterministic chunks). User sort: each sort key has column + ASC/DESC; append identity columns as hidden tiebreakers to the ORDER BY for base tables if not already present. NULL ordering follows H2 defaults. Views/results rely on their materialized order; their SQL may define an order but no tiebreaker guarantee is promised (read-only, single materialized snapshot).
- **Chunking strategy** (fetch-strategy-independent API; thresholds recorded from M0 in `docs/m0-findings.md`):
  - Direct path: for base tables where the query is already cheap (no sort/filter, or row count ≤ ~100k within M0-chosen threshold, index-backed order), use `COUNT(*)` plus `SELECT ... ORDER BY ... LIMIT ? OFFSET ?` with `long` offsets (JTable row counts are `int`; cap/error beyond `Integer.MAX_VALUE`).
  - Materialized path for expensive base-table queries (large tables with unindexed sort/filter beyond the M0 threshold): on a dedicated session connection create a **local temporary table** of ordered row identities `(pos BIGINT PRIMARY KEY, key columns...)` by inserting the ordered keys once (`INSERT INTO temp SELECT ...` / `CREATE LOCAL TEMPORARY TABLE AS SELECT` with generated position) using the source's filters/sort/tiebreakers. Chunk fetch selects keys for a `pos` range and joins/selects the corresponding rows (order by `pos`). Position list gives exact row count.
  - Views and SQL results: always materialize the full result once per generation into a local temporary table with positional internal column names `c1..cN`, a hidden `pos`, and types derived from `ResultSetMetaData`; run the view/query SQL once, streaming rows into the temp table. Fetch chunks by `pos` range. This avoids re-executing arbitrary/non-deterministic queries per chunk and gives consistent filter/sort. Materialization is cancelable with progress/status; cancellation closes the session connection.
  - Local temporary tables are session-scoped on dedicated connections; they disappear when those connections close. Before `SHUTDOWN`/Save all materialization connections are closed, so temp tables never enter saved files. Invalidate materializations (bump generation, close connections) on filter/sort/view change, data-changing operations, DDL, Save reopen, and tab close.
- **Virtual JTable model**: `AbstractTableModel` with `getRowCount()` from the cached count (or `Integer.MAX_VALUE` capping policy with error above `Integer.MAX_VALUE`); fixed row height; `RowSorter` disabled (custom header handles sorting). Chunk cache: LRU of pages keyed by chunk index, default chunk size 256 rows (tunable constant), plus a bounded row cache (~a few thousand rows); fetching current viewport pages + next page. While a page is pending `getValueAt` returns null/placeholder painted as empty; when a page arrives, `fireTableRowsUpdated` for that range on the EDT. Read-only loading state for row count shown in status bar. Generation counters ignore stale results; FetcherPool futures cancelled when superseded. Pending edits are tracked separately so cache eviction never loses uncommitted cell state.
- **Status bar** shows project path/name, provider loading/count state ("12,345 rows" or "Loading…"), background activity/busy indicator, and messages.
- **Distinct values / count cancellation**: every fetch/distinct/count task is cancelable and generation-guarded; closing a tab cancels its tasks and closes its session materialization connection.

## 7. Editing protocol and data types

- **Editable objects**: only `TableSource`. Views and results have no add/delete/edit actions; editing shortcuts are disabled and grid cells reject edits.
- **Editable column types (inline)**: INTEGER/SMALLINT/BIGINT, DECIMAL/NUMERIC, DOUBLE/FLOAT/REAL, BOOLEAN, VARCHAR/CHAR (bounded sizes), DATE, TIME, TIMESTAMP, TIMESTAMP WITH TIME ZONE. Always read-only: BLOB/CLOB/BINARY/VARBINARY, ARRAY, JSON, GEOMETRY, INTERVAL, identity/generated columns, computed/unknown/unsupported types. LOB/binary cells render a summary (e.g., `[CLOB]`, `[BLOB n bytes]`) not full content in the virtual grid.
- **Editors**:
  - text field for text/numeric/date/time types, checkbox for BOOLEAN; validate/parse on stop; invalid input shows an error and keeps the cell in edit/restores the old value. No silent coercion.
  - Parsing rules are independent of display formatting: numbers accept the configured number pattern and plain decimal form (system locale decimal separator; also tolerate `.`); dates/times accept the configured pattern and ISO-8601 forms; booleans accept true/false/yes/no/1/0 case-insensitively. Convert to typed Java objects (`Long`, `BigDecimal`, `Double`, `Boolean`, `LocalDate`, `LocalTime`, `LocalDateTime`, `OffsetDateTime`).
  - **NULL entry**: text columns store empty string for an empty editor; non-text empty input stores NULL. Every type has an explicit context-menu/action "Set NULL" (and a keyboard shortcut) that sets the cell to SQL NULL. NULL displays blank by default (configurable snapshot `null.display`).
- **Async commit protocol**:
  1. On edit stop/accept (or Set NULL / add / delete), parse/validate on EDT quickly; if invalid show error and cancel.
  2. Record a pending edit for the cell/row (display a pending marker via renderer; the cell is not concurrently editable again), then submit the write to LongOpPool (serialized).
  3. Background executes `UPDATE table SET col = ? WHERE key = ?` (typed binding). On success: update the cached chunk value with the committed value, clear pending, `fireTableCellUpdated`. On failure: clear pending, show a non-modal error, re-fetch/revert the affected row from the DB.
  4. 0 affected rows for UPDATE/DELETE means the row disappeared → show "row no longer exists; refreshing", invalidate cache/count, refresh.
  5. After any successful data change (edit/add/delete): mark dirty, invalidate materializations/caches/count, re-fetch viewport. A row may move under sort or vanish under a filter — simply re-fetch from H2; do not try to patch position math. Keep scroll position as close as possible; status message tells if the edited row is hidden by the filter.
  6. Save/tab close/new/open waits for pending edits/writes (or is disabled while pending); pending edits are never dropped by cache eviction. Tab close waits for writes then refreshes nothing.
- **Add row**: executes `INSERT INTO t DEFAULT VALUES` if all columns have defaults/identity; if H2 rejects due to NOT NULL columns without defaults, open a small "Required values" dialog collecting typed values for those columns (with NULL-entry rules; cancel aborts), then insert with bound parameters. On success mark dirty, invalidate/refresh counts and viewport; if the new row does not match active filters, inflate status message ("Row added; hidden by current filter"). Editable columns not in the required dialog get their defaults/NULL.
- **Delete rows**: selected rows' identities collected; delete by keys, one statement per key or batched `IN` with chunking; any 0-row deletes ignored with refresh notice. No confirmation dialog (per decision). Mark dirty; refresh.
- **Row identity scope**: identities (especially `_ROWID_`) are valid only for the current workspace generation; after Save reopen, DDL, or any data-changing operation, caches/positions/selection by position are invalidated and refetched. Selection is cleared or restored by PK where practical; no assumption that `_ROWID_` survives compaction/Save.

## 8. Filtering, sorting, and formatting

### Header filter

- Custom table header renderer: label, sort indicator with priority number for multi-sort, and a filter button/icon. Mouse handling via `JTableHeader` listener: clicking header text cycles sort; Shift-click adds/toggles a sort key; clicking the filter icon (hit-tested rectangle) opens the popup for that column. Header supports FlatLaf light/dark and HiDPI. Keep standard resizing/reordering behavior working; handle column reorder indices via `convertColumnIndexToModel`.
- Filter state per column: inactive, or active with:
  - a set of typed selected values (max **5,000** selected values per column; further selection disallowed with a message), and/or
  - a `NULL` selection flag (separate from values).
  - Zero selected values and NULL unchecked with the filter active ⇒ `FALSE` / matches no rows (not "no filter"). "Clear filter" is a distinct action restoring inactive.
- Distinct value list: query in FetcherPool with `SELECT DISTINCT col FROM source WHERE <all other columns' active filters> ORDER BY col` (own column's filter excluded). NULL availability query separately (`WHERE col IS NULL LIMIT 1` style) or include NUL marker. Limit fetch to **1,000** values displayed; if more exist (detect by fetching 1,001), mark list truncated and show a hint to refine the search. Popup is a searchable checkbox list:
  - Search field queries H2 for matching distinct values (with other-column filters and own filter excluded) using `LOWER(CAST(col AS VARCHAR)) LIKE ? ESCAPE '\'` with `%`/`_`/`\` escaped; limit 1,000; async/cancelable. Search is case-insensitive; it does not change typed value matching.
  - Previously selected values that are not in the current list remain selected and applied; show a note like "3 selected values not in current list" (with ability to clear filter or clear selection). The popup's checkbox state always reflects the full stored selection; toggling visible items adds/removes only those items.
  - "Select All" selects all values in the currently loaded list only when the list is not truncated and no search hides values; with no search on a complete list, applying equals no filter (inactive) when all values and NULL are selected (or can remain active with all listed values + NULL selected? Normalize: all values selected and NULL selected and list was complete and selection covers all values ever seen ⇒ inactive). With search or truncation, Select All applies to the displayed complete list only; disabled when truncated (message: refine search). "Select None" clears checkboxes including NULL. NULL entry is a separate "(NULL)" row. Apply/Cancel; changes apply on Apply; Esc cancels.
  - Values are typed/round-tripped via the column's type converter (BigDecimal exact, LocalDate, LocalTime, LocalDateTime, OffsetDateTime, Boolean, strings). Non-listable types (BLOB, CLOB, BINARY/VARBINARY, ARRAY, JSON, GEOMETRY, INTERVAL, unknown/unsupported): popup offers only "(All)" and "(NULL)" (IS NULL) with a note; no value list/search.
- SQL generation: typed value equality `col IN (?, ?, ...)` chunked at **500** parameters, OR-ed within the column; if NULL selected add `col IS NULL`; combine with `OR`: `(col IN (...) OR col IS NULL)`. Empty value set + NULL selected ⇒ `col IS NULL`; empty value set + NULL not selected ⇒ `FALSE` (e.g., `1=0`); multiple columns AND-ed. Apply the filter predicates outside views/results (derived-table wrapper) and base tables (`WHERE`).
- Filters are temporary per tab, not saved to the file. A view's base filter is part of its saved SQL (builder puts conditions into `WHERE`; raw SQL may include it) — header filters are always an outer wrapper. Switching view resets temporary header filters/sorts (or clears to defaults; document in UI; chosen default: clear temporary filters and sorts on view switch).
- Header shows a filter-active indicator/tooltip summary; table toolbar has "Clear filters", "Clear sort" actions. Filtering always resets cached materialization/count and refetches; status shows filtered count.

### Sorting

- Click header cycles ascending → descending → none for that column (single-column change replaces the sort list unless Shift held). Shift-click toggles the column's presence in the multi-key sort with ascending/descending cycling; priority numbers 1..n shown in headers; toolbar "Clear sort" resets. Sorting is SQL-backed only (never in-memory over loaded chunks). Changing sort clears temporary materialization/count, refetches from the top; preserves current header filter.
- Base table sorting appends hidden identity tiebreakers; views/results are materialized so ORDER BY in the materialization query defines order (with all output columns optionally appended as tiebreaker for determinism).

### Display formatting and conditional styles

- Column settings (label, visible, order index, width px, alignment left/center/right/default, format override pattern) resolve column > view/table > file snapshot. Effective label is displayed in the header; tooltips can show original name/type.
- Value formatting in the renderer: integer/decimal/float via `DecimalFormat`; date/time/timestamp via `DateTimeFormatter`; booleans as configured/default `true`/`false`; others `toString` or type summary. Formatting errors fall back to `toString` and never break rendering. Alignment defaults by type (numbers right, text left, boolean center).
- **Conditional style rules** stored per owner (TABLE or VIEW; snapshot default rules owner DEFAULT):
  - Fields: ordinal (ordered), column (by label/name), operator, literal1, literal2 (BETWEEN upper bound), foreground ARGB (nullable), background ARGB (nullable), bold (nullable), italic (nullable).
  - Operators: `EQ`, `NE`, `GT`, `GE`, `LT`, `LE`, `BETWEEN` (inclusive), `CONTAINS`, `STARTS_WITH`, `IS_NULL`. Literal(s) parsed with the column's type converter (for CONTAINS/STARTS_WITH, convert value to display/raw string form case-sensitively; strings compared as-is). Comparisons are typed; NULL only matches `IS_NULL` (and `NE`? define: NULL never matches EQ/NE/ordering/CONTAINS/STARTS_WITH; only IS_NULL matches NULL) — implement and test.
  - Effective list = owner's non-empty rule list, else snapshot DEFAULT list. Evaluate in order per rendered cell on the raw value; first matching rule wins and applies all its non-null style fields; later rules ignored. If no rule matches, base column/renderer style. Style evaluator has no DB access and is unit-tested; renderer caches nothing stale (cheap ordered checks).
  - Rule editor UI in view/table display settings dialog: ordered list with Add/Remove/Up/Down, column selector, operator/value fields, color pickers (fg/bg optional, default null), bold/italic tri-state, and a sample preview. Invalid rules block save with a message.

## 9. Views and joins (M3; metadata defined from M1 schema)

- **Definition**: a view belongs to a base table and is stored in `_jtabular_view_` with name, complete SQL `SELECT`/`WITH ... SELECT`, source mode, optional builder spec JSON, default flag, plus column display metadata and style rules. Views are not created as H2 views/objects; the explorer shows them nested under their table; SQL console cannot see them as objects. Names nonblank, unique per table, not reserved prefix.
- **View picker**: table tab toolbar combo with "Table" (editable base grid) followed by the table's views. The table's default view (`is_default`, at most one) is selected initially when the tab opens; if none, "Table". If the default view is broken, fall back to "Table" and show an error notice. Setting/clearing default is in the view manager/builder. Switching views clears temporary header filters/sorts, resets materialization, updates read-only/editable state and column settings.
- **SQL validation**: reject empty text, multiple statements (use the SQL statement splitter), non-SELECT (must start with `SELECT` or `WITH` after leading comments/whitespace), and `?` parameters. Validate by preparing/executing `SELECT * FROM (<sql>) LIMIT 0` on a fresh connection (M0 verifies H2 accepts `WITH`, `ORDER BY` and `DISTINCT` inside the derived table as needed; if H2 rejects inner `ORDER BY`, report a clear validation error and use materialized query execution directly for display without wrapping). Require unique output column labels (exact comparison; H2 uppercases unquoted labels — use labels from `ResultSetMetaData`; builder always generates aliases; duplicates are an error with message telling the user to alias). Extract column labels/types from metadata.
- **View data source**: for display, run the saved query directly once and materialize rows into the session temp result table (so inner `ORDER BY` and non-deterministic functions execute once); the read-only virtual grid reads/filters/sorts from that materialization. Header filter/sort manipulate the materialized result by position (no need to wrap arbitrary SQL in a derived table for header operations); count = materialized row count.
- **Base filter**: in builder mode, filter conditions are generated into the SQL `WHERE` clause before joins? — conditions are AND-ed into the query's WHERE (using qualified column references) and included in the saved SQL; raw SQL mode users write them in SQL. Header filters always apply to the materialized result (all columns/positions), never injected into the view SQL.
- **Builder**:
  - Base table fixed (the tab's table) plus joined tables selected from project base tables (multi-table joins). Each join has type (`INNER`, `LEFT`, `RIGHT`, `FULL`, `CROSS`) and zero or more equality conditions `leftAlias.col = rightAlias.col` AND-ed; CROSS requires none; non-CROSS requires at least one condition. Tables can be aliased (generated unique aliases `t1`, `t2`, ...); self-joins supported via aliases. Join order follows the list; conditions can reference previously added tables.
  - Column picker: check columns from any joined alias, reorder selected output columns, editable output alias (default column name; ensure unique nonblank), optional expressions are not built visually (use SQL mode). Optional filter condition builder: column, operator (same operator set as display rules, with literal values typed/parsed as text in SQL? simplest: generate bound-free SQL literals? Saved SQL is plain text, so render typed literals safely using H2 literal syntax: numbers unquoted validated, strings single-quoted with doubled quotes, dates `DATE '...'`, etc.); multiple conditions AND-ed. Order by not built (header sort handles display; raw SQL can include).
  - Generated SQL is shown in a preview/editable "SQL" tab. Editing SQL switches the view to SQL mode permanently after confirmation; builder JSON is discarded (one-way escape; no round-trip back). In SQL mode, the builder controls are hidden/disabled and the view is edited as text with validation + preview.
  - On save, run validation + preview (first N rows or count) in background; show errors in the dialog without closing. Storing builder mode keeps both builder JSON and generated SQL for editing via builder later (regenerate SQL on each builder save).
  - View manager: list views for table, create, edit, duplicate (name suffix), delete, set/clear as default; deleting a default reverts to Table. Missing base table/renamed table: views orphaned; detect when loading (owner table absent → do not show); table rename/delete (M6) updates/removes metadata with warning per view.
  - Broken view: if SQL execution fails on open/refresh (e.g., referenced table dropped via SQL console), show an error panel inside the tab with the H2 message and buttons "Edit view…" / "Close tab"; do not crash or block other tabs; retry after edit.
- **View display settings**: column label/visibility/order/width/alignment/format overrides keyed by view output labels; conditional style rule list. Changing output columns in SQL: after edit, metadata entries for labels no longer present are dropped (warn), new labels appear with defaults at the end of the current order.

## 10. Display of tables and Excel-style UX details

- Grid appearance: fixed row height (derived from font), cell padding, grid lines; FlatLaf system theme light/dark toggle in View menu; selected row/cell colors from LAF. Use simple text icons/SVG built-in FlatLaf icons for filter/sort indicators (avoid custom image assets; draw filter/sort glyphs in header renderer or use Unicode symbols that render reliably across OS fonts; M0 visual check). 
- Table tab toolbar: view picker (M3, hidden in M1 or Table only), "Add Row" (Insert shortcut), "Delete Rows" (Delete shortcut), "Clear Filters", "Clear Sort", and a read-only indicator for views/results. Grid keyboard: Enter starts edit, F2 edits, Esc cancels, Delete deletes selected rows (when editable), Insert adds row, arrow navigation, standard cell selection; copy selected cells as TSV to system clipboard (M2; simple in M1 if cheap). Double-click edits editable cell. Column widths/order changed in grid update in-session display settings and are saved on Save? — Decide: interactive column resize/reorder updates working metadata (mark dirty) after a short debounce; dialogs for label/visibility/format/styles.
- Side panels: left project explorer (tree: base tables; views nested when M3) with context actions New Table (M1), Open; double-click opens/focuses table tab (reuse existing tab for same table). Right properties panel shows active tab's table/view and selected column info (source type, nullable, PK, effective display settings) with "Display settings…" button; selection follows grid column/table selection where practical. Menus/actions disabled when no project/tab. View menu toggles left/right panels and SQL dock (M2); panel visibility persisted in settings.db UI state; window bounds restored clamped to visible screen bounds.

## 11. SQL console (M2)

- Bottom dock (`JSplitPane`, vertical) toggled from View/Tools menus and shortcut; editor (monospace JTextArea with line wrapping off, find not required; no syntax highlighting dependency in v2 plan), toolbar Run / Run Selection / Clear, history dropdown/list; status line shows execution time/error. Run Selection executes only selected text; otherwise execute all. Shortcuts Ctrl+Enter run, Ctrl+Shift+Enter selection (documented).
- **Statement splitter**: implement and unit-test a splitter that splits on `;` while respecting single-quoted strings (including doubled `''`), double-quoted identifiers (`""`), `--` line comments, `/* ... */` block comments, and `$$...$$` dollar-quoted blocks if accepted by H2 (test); ignore empty/comment-only statements; keep each statement's original offset for error reporting. (H2 `ScriptReader` may be used if verified in M0, but the behavior must match these rules; prefer a small tested implementation to avoid internal APIs.)
- Execution on LongOpPool, serialized: each statement runs with auto-commit enabled via a fresh workspace connection. **Transaction control statements are rejected in v1** with a clear message (`BEGIN`, `START TRANSACTION`, `COMMIT`, `ROLLBACK`, `SET AUTOCOMMIT ...`, `PREPARE COMMIT`); users cannot hold cross-statement transactions in the console. Stop at first error, display H2 message + statement number/offset; history stored in settings.db on execution (not on error only? store each run text).
- Row-returning statement detection via `execute(sql)`/`getResultSet()`: materialize result once into a session-local temporary table on a dedicated connection: read `ResultSetMetaData` labels/types, create temp table with positional internal columns and a `pos`, stream all rows inserting batches, then open a read-only result tab backed by that materialized source (generated unique display labels for duplicate labels, tooltip showing original label; grid filter/sort operate on the materialization). Close temp connection/tab resources when the result tab closes or workspace lifecycle operation runs. Report row count/fetch time; very large results materialize with progress and cancel.
- Non-result statements report update counts (for DDL no count: "OK"). After any SQL success: mark dirty (unless statement was only metadata-neutral read? SELECT doesn't mark dirty; other statements do), refresh explorer, and refresh/reload open table/grid tabs: invalidate caches and re-introspect affected tables; if columns changed, reload tab with preserved filters if still valid; show notice if a tab/source is now broken.
- **Survival of destructive/administrative SQL** (no guardrails, but no crash): after each statement, check workspace health and metadata presence. If the connection fails or DB closed (e.g., `SHUTDOWN`, file deleted by `DROP ALL OBJECTS DELETE FILES`): attempt reopen of workspace DB file; if missing, create a fresh empty workspace file and initialize metadata. If internal metadata tables were dropped (`DROP ALL OBJECTS`, `DROP TABLE _JTABULAR_*`): recreate internal schema and restore the in-memory copy of the file settings snapshot/views? Views/styles stored in metadata cannot be restored after drop — recreate schema and restore the snapshot settings + default rules from the app's remembered current snapshot; views are gone (notify). Invalidate/close all open tabs, refresh explorer, keep workspace usable unless filesystem operation impossible (then show error and offer Discard/Reopen original). If `SHUTDOWN` occurs, reopen existing DB and retain data. These paths are unit-tested where feasible (simulate dropped metadata/reconnect) and manual-smoke checked.
- User may explicitly save after destructive SQL (working copy protects original until Save). SQL history stored plainly in settings.db; include a "Clear history" action; never log SQL at INFO.

## 12. CSV import (M1) and other formats (M4)

### CSV wizard (M1)

- Flow on LongOpPool after workspace promotion (if memory): choose file (JFileChooser, text filter csv/tsv/all) → options/preview dialog:
  - Auto-detect encoding: BOM (UTF-8, UTF-16LE/BE, UTF-32LE/BE) else validate UTF-8 over sample then fall back to system/default charset; charset combo with common charsets (UTF-8, UTF-16, ISO-8859-1, Windows-1252, system default) re-parses preview. Delimiter options comma/semicolon/tab/pipe/custom char; detect from sample by consistency of field counts; quote char `"` default (custom allowed? keep `"` fixed or selectable `"`/`'`; default `"`), escape style doubled-quote default (option for backslash), header yes/no (heuristic: first row contains no numeric/date-typed values and is unique; user can toggle). Preview first 100 data rows in a read-only sample grid (parsed values per proposed column), not editable cells; column header fields (name) and type combo are editable in the wizard; per-column format pattern field appears when date/time/timestamp chosen (default ISO).
  - Header handling: trim header whitespace; blank/duplicate names auto-renamed `col_1`, `col_2`… unique; user can edit; values are not trimmed by default.
  - Type inference per column over first 1,000 data rows (or all rows if fewer), ignoring empty fields: all non-empty values match `true`/`false` case-insensitively → BOOLEAN; all integers in BIGINT range → BIGINT; all decimals without exponent/scientific → DECIMAL(p,s) computed from max integer/fraction digits (fallback VARCHAR if precision exceeds H2 limits); numbers with exponent/overflow → DOUBLE; all strictly ISO `yyyy-MM-dd` → DATE; ISO `HH:mm[:ss[.fraction]]` → TIME; ISO date-time `yyyy-MM-dd['T'|' ']HH:mm[:ss[.fraction]]` → TIMESTAMP; otherwise TEXT → `VARCHAR`. Ambiguous/non-ISO dates are never auto-typed as DATE; user may choose DATE/TIME/TIMESTAMP plus a pattern field. Mixed types → VARCHAR. Empty sample values ignored. If user overrides type, conversion failures follow the import failure policy.
  - Empty values: unquoted empty field → NULL; quoted empty field (`""`) → empty string for text types, NULL for non-text types. Ensure parser library exposes quoted flag or implement handling as needed; document in wizard help text.
  - Target table name default: sanitized file stem (letters/digits/underscore, prefix if starts with digit, truncate), editable, editable; validate nonblank, not reserved prefix, not existing in target schema (PUBLIC) — error before starting. (Append/mapping to existing table is M4.)
  - Import: auto-commit false, create table with quoted columns/types, stream rows with Commons CSV, batch inserts (e.g., 5,000 rows per batch), progress dialog with Cancel; cancel or any conversion/constraint/parse error rolls back the transaction and drops the created table (no partial table), reporting data row number, column name, offending value and expected type. Success commits, marks dirty, refreshes explorer/opens table tab. Files larger than a threshold promote workspace to file before starting (always promote when memory). UI remains responsive; status/progress shows rows imported; no full-file load into memory.
- TSV is the same wizard with tab delimiter preset (offered in M1 as file filter or option).

### M4 formats

- Export (CSV/TSV, JSON array of objects, NDJSON, xlsx, SQL script): dialog chooses source = current table raw data or current view/filter/sort as displayed (read-only sources included), scope all/current result; options header, delimiter/encoding/quote (CSV/TSV), null representation, raw vs formatted values (default raw ISO/numeric text for fidelity; formatted uses effective display format), sheet name (xlsx), one row per line. Stream via LongOpPool with progress/cancel; xlsx uses POI streaming writer (`SXSSFWorkbook`) and streaming reader for import; JSON uses Jackson streaming; SQL export writes schema+data H2-compatible statements (or H2 SCRIPT for selected tables).
- Import TSV/JSON/NDJSON/xlsx/SQL script via shared wizard framework: preview/type inference same as CSV where tabular; JSON accepts array of objects and NDJSON, union of keys (stable order), missing keys → NULL, nested objects/arrays as JSON text in VARCHAR; xlsx sheet picker + header detection; SQL script executed through SQL runner (dialect H2; errors roll back if transactional, while DDL commits implicitly; because this happens in the working copy, on failure report the partial execution state explicitly, keep Save disabled until the user chooses to continue or discard/reopen the project, and track progress via the splitter/execution count). CSV wizard gains append-to-existing/column-mapping options. All formats tested headlessly for parsing/writing; UI wizard manual smoke.

## 13. Foreign databases, drivers, credentials (M5)

### Bundled and downloadable drivers

- Bundled shaded: H2, PostgreSQL JDBC (`org.postgresql.Driver`), SQLite JDBC (`org.sqlite.JDBC`), MariaDB Connector/J (`org.mariadb.jdbc.Driver`, MySQL-compatible; MySQL Connector/J is NOT bundled — add it to the downloadable catalog for users who need the MySQL driver specifically). Shade configuration merges `META-INF/services/java.sql.Driver` via `ServicesResourceTransformer`, excludes signatures, preserves Multi-Release entries; verify in M0 that every bundled driver appears in the merged service file and connects from the fat jar.
- Driver catalog (in code): entries with id, display name, Maven coordinates + pinned version, pinned SHA-256 of the jar, driver class name, JDBC URL template, database type, license name/URL. Catalog includes bundled entries plus downloadable ones (MySQL Connector/J, Microsoft SQL Server JDBC, Oracle JDBC if redistribution/use allowed by license, DuckDB optional). Update catalog only by app release.
- **Download manager** (M5): HTTPS GET from Maven Central by coordinates URL; write to `<config>/drivers/<filename>.jar` atomically; verify SHA-256 against the pinned hash (delete and error on mismatch — pinned hashes give tamper protection); save metadata sidecar/index (coordinates, version, sha256, license) in H2 settings store; show license and require explicit user confirmation before downloading; handle offline/proxy errors clearly (JDK HttpClient respects system properties; allow JVM proxy properties; no custom proxy UI required in v1). UI in Settings → Drivers: list bundled/downloaded/available, remove downloaded, show license. Loaded from disk at startup if present and hash matches.
- **Loading downloaded drivers**: `DriverManager` ignores drivers from child classloaders. Connection factory resolves a profile's driver by class name: for bundled classes use the app classloader/`DriverManager`; for downloaded drivers create/reuse a child `URLClassLoader` over the jar, load the driver class, instantiate it, and call `driver.connect(url, props)` directly (wrap errors). Profiles always connect via this factory. Test with a fixture driver jar in M0.

### Credentials and master password

- Connection profiles (name, driver id, host/port/db or URL, user, optional "remember password" flag, optional encrypted secret reference) stored in `_jtabular_connection_` in settings.db; never in `.jtab`. Password is obtained from an encrypted secret store if remembered/unlocked, else prompted per connection dialog (char[] fields cleared after use). Never log/display passwords.
- Master password:
  - When the user first checks "Remember password" and no master password/key exists: prompt to create master password (entered twice, non-empty, recommend min 8 chars), generate a random 16-byte salt, derive a 256-bit key with PBKDF2-HMAC-SHA256 using a stored iteration count (initial 600,000; record in store metadata; may be tuned only with format-version migration), store salt/iterations/algorithm/KDF version in settings.db metadata, create a verifier record (AES-GCM encryption of a fixed constant with AAD `"verifier"`), and cache the key in memory for the session. 
  - Each secret: AES-256-GCM with `SecureRandom` 12-byte IV per encryption, 128-bit tag (JCA `AES/GCM/NoPadding` default), AAD binding format version + profile id + field name (`"password"`), ciphertext+IV stored Base64 in `_jtabular_secret_` with a format-version column. On decrypt: wrong master password is detected by GCM auth failure (and verifier); report "wrong master password", allow retries, never reveal ciphertext. A forgotten master password cannot be recovered: offer "Delete all remembered passwords" (with confirmation) so users can re-enter them; no backdoor.
  - Session key is cached in memory (`char[]` password cleared after deriving; `SecretKeySpec` kept) until app exit or explicit "Lock credentials" action; unlocking prompts for master password when a stored secret is first needed; user can cancel unlock and be prompted for the DB password directly without saving. Changing master password (settings UI): verify old, generate new salt/key, re-encrypt all secrets and verifier atomically (build new rows, swap in a settings transaction), mark old key cleared; cancellation leaves old store intact. Lock action clears key reference. Do not claim strong zeroization from Java strings/heap; use char[] and clear references.
  - Crypto code uses only JCA primitives with explicit transformation strings; unit tests cover round-trip, wrong password failure, unique IV/ciphertext for same plaintext, AAD mismatch failure, verifier behavior, re-encryption change flow with temp settings DB (no UI framework needed).

### Foreign DB import wizard (M5)

- Profile manager (add/edit/delete/test) in Settings and accessible from Import → Database. Test connection on LongOpPool with timeout; report server/version or error. Driver catalog and downloaded selection integrated.
- Import wizard: choose profile → browse schemas/tables (metadata queries via JDBC; exclude system schemas as appropriate) → pick one or multiple tables and optional row preview/column list → review target H2 table names and type mapping (map source JDBC types to H2 types with safe defaults: integer→BIGINT/INTEGER, decimal→DECIMAL(max p,s), floating→DOUBLE, boolean, text→VARCHAR/CLOB for long, date/time/timestamp, binary/LOB, fallback VARCHAR; allow per-column H2 type selection in the review grid and warn on conversion loss) → import streaming in batches in one transaction per table (create table + insert, rollback on failure/cancel, report row/errors), progress/cancel. Tables are copied snapshots, not live links. Batch size and type mapping unit-tested with fake JDBC driver/H2; real server tests are manual/smoke where network/database available (not blocking implementation).

## 14. Milestones

Every milestone's done criteria include: `./mvnw test` green headless; `./mvnw package` produces runnable jar; manual smoke items for new UI added to `docs/manual-smoke.md` and checked on Linux where possible (unavailable platforms marked as release checks, not blockers). Milestones may not be skipped; M0 findings are recorded before M1 feature code proceeds (shell/prototypes in M0 are expected).

### M0 — Foundation and verification spikes

- Build chain: wrapper, pom, JDK 25 release/annotationProcessorPaths, Lombok check (drop Lombok if needed), shade config (services, signatures, Multi-Release), logging, JUnit/AssertJ setup, `./mvnw package` runnable `target/jtabular.jar` (path with spaces tested), empty FlatLaf window shell with menu/status/panel/tab skeleton, `ConfigLocator` with tests, `docs/` artifacts initialized.
- Run all M0 verification prototypes in §16, record results/versions/thresholds in `docs/m0-findings.md` and decisions in `docs/decisions.md`. Do not proceed to M1 feature code until B-items are confirmed/adjusted in findings (e.g., chosen chunk/materialization thresholds, H2 URL rules, view validation behavior, settings concurrency behavior).
- Done when: checklist §16 has recorded pass/fail + decisions; required thresholds/defaults updated in plan addendum/decisions; jar runs; tests run headless.

### M1 — First usable release (walking skeleton)

- Workspace/storage: full lifecycle per §4 (new memory workspace, promote, open copy, sidecar lock, Save/Save As atomic replace, discard, stale cleanup, free-space checks, dirty tracking, recent files); internal schema init/migrations/version, snapshot defaults from settings.db (default formats/alignment/widths/null display), settings.db store per §3; schema introspection/type mapping, New Table dialog per §5; `TableSource` + SQL builder + virtual grid (§6) with direct/materialized paths, multi-column sort, Excel header filter semantics per §8, inline async editing/add/delete per §7, basic display formatting (default date/time/timestamp/number patterns; column settings data model can be M2 UI), CSV import wizard per §12 (TSV preset included), explorer + properties panels, table tabs, status bar, theme toggle (light/dark).
- View metadata tables created in schema (behavior M3).
- Unit tests: config resolution/portable detection; storage lifecycle (including simulated kill-before-Save absence? unit tests cover open/save/discard/atomic failure paths via injected filesystem errors if practical); URL builder; metadata init/migration; query SQL builder (quoting, bind params, sort/tiebreakers, pagination/materialization SQL, long offsets); filter value queries/predicates (NULL, typed BigDecimal/date, empty selection FALSE, chunked IN, cap/truncation helpers); CRUD with PK and `_ROWID_` tables; async commit state machine with fake/real H2; type parse/format; distinct/count generation cancellation; CSV detection/inference/parser/import rollback/success; New Table DDL.
- Done when acceptance flow works: launch jar → New Table / CSV import preview → table opens → scroll large table continuously → multi-sort with Shift-click priority → header filter with multi-values/search/NULL honoring other filters → edit cell/add/delete row with async errors → Save As `<name>.jtab.mv.db` → close/discard behavior → reopen file with data/settings intact. Manual smoke checked on Linux.

### M2 — SQL console and settings UX

- SQL dock per §11 (splitter, execution, history, result materialization/result tabs, update counts, error display, refresh of explorer/tabs, survival of SHUTDOWN/dropped metadata); Settings dialog (global defaults vs this file snapshot, copy-global action, format pattern validation, theme, null display); column display settings dialog (label, visibility, order, width, alignment, format override) for base tables backed by metadata; grid interactive column resize/reorder persistence (debounced dirty); copy selected cells as TSV; keyboard shortcuts; properties panel edit links.
- Tests: splitter edge cases (quotes, comments, dollar quotes, semicolons), result materialization/type labels, survival/recovery paths, settings write/read precedence and snapshot behavior, pattern validation/formatting round-trips, result source filter/sort SQL over materialization.
- Done when SQL console flow + settings flows pass manual smoke and tests.

### M3 — Views, joins, conditional styles

- View model/repository/metadata per §9; view picker + default view + fallback for broken defaults; view manager; view builder (joins, columns/aliases, filter conditions, generated SQL, one-way SQL escape, builder-spec round-trip for builder-created views); validation/preview; broken-view error panel; read-only materialized `ViewSource`; base-filter placement in generated SQL; view display settings and column metadata updates after SQL column changes; conditional style rules for TABLE/VIEW/DEFAULT with editor and renderer integration; rule-list inheritance.
- Tests: validation acceptance/rejection cases, builder SQL generation/literal quoting, alias uniqueness, malformed view/broken table handling, metadata update on column changes, default-view resolution/fallback, style rule evaluator (typed comparisons, operators, NULL rules, first-match, inheritance), view materialization/chunking.
- Done when creating a joined view in builder, escaping to SQL, picking it in the tab, filtering/sorting it, applying conditional styles, saving/reopening works; tests/manual smoke pass.

### M4 — File formats

- Export CSV/TSV/JSON(array)/NDJSON/xlsx/SQL; import TSV/JSON/NDJSON/xlsx/SQL with shared wizard pieces; CSV append/mapping options; streaming/batching/progress/cancel; raw-vs-formatted export; SQL import error/partial-state policy per §12; tests for parser/writer round-trips (including types, nulls, multi-sheet, large streams), manual smoke for wizards/exports.

### M5 — Foreign databases, drivers, credentials

- Connection profile store/UI; master-password secret store (KDF/AES-GCM/verifier/re-encrypt/lock/forget flow) with tests; driver catalog/manager/download/verify-child-classloader connection factory, settings Drivers UI, license display; foreign import wizard with metadata/type mapping/batch import/cancel; unit tests for crypto, driver verification/URL building/type mapping with a fixture driver; mock/fake JDBC tests where possible; manual smoke for downloads/real servers if available (network/server absence does not block passing unit tests; mark release checks).

### M6 — Table/index management and polish

- Modify-table dialog: add/rename/drop columns, change nullable/type/length, primary key changes; H2 DDL auto-commits, so use create-new-table + copy/validate + rename/swap sequence within working copy (business copy; original file protected until Save); if the operation fails mid-way, report workspace state and guide discard/reopen; indexes manager (list/create/drop, unique, column order); rename/delete table with view metadata updates/removal warnings; final UX/perf polish, docs/README, manual platform checklist finalization.
- Tests: DDL generation, copy/swap success and failure cleanup paths where deterministic, index CRUD metadata, view metadata updates on rename/delete; manual smoke.

## 15. Testing and manual verification

- Headless only (`java.awt.headless`-safe code paths; avoid constructing JFrames in tests): JUnit 5 + AssertJ; real embedded H2 temp DBs/dirs per test (`@TempDir`; unique mem DB names); no DB mocks where H2 is feasible. Models/services/renderers (pure renderer methods) tested; Swing frames/dialogs not automated. Keep `./mvnw test` runnable with no network.
- Per-milestone manual smoke checklist in `docs/manual-smoke.md`, at minimum:
  - Core grid/tab flows, dialogs/wizards, filters/search/NULL/capped lists, sorts Shift-click priority, editing errors/pending state, CSV preview/import cancel/error rollback.
  - Save/open/discard/atomic failure (read-only target dir, target locked), crash (`kill -9`) before Save leaves original untouched and stale workspace cleaned next launch, large-file open/save timing/space error.
  - SQL console result tabs, multi-statement errors, destructive SQL recovery (SHUTDOWN, DROP ALL OBJECTS, DROP internal table), history clear.
  - Views builder/escape/broken view/default fallback/styles.
  - Driver download/settings/license, offline/proxy error, master password set/unlock/lock/forget/change.
  - Cross-platform release checks (not available to the Linux dev environment; document and verify when building/running on target OS): Windows atomic-replace fallback with target open in another instance, sidecar lock behavior, `%APPDATA%`/`%LOCALAPPDATA%` paths, read-only install dir portable mode; macOS Application Support dirs, Command-key menu mask; Linux HiDPI/XWayland header rendering, FlatLaf light/dark; file chooser behavior; HiDPI at 100%/200%.

## 16. M0 verification checklist

Record command/results in `docs/m0-findings.md`; all pass criteria required (adjust plan/defaults via `docs/decisions.md` if a result forces a design change).

1. **Build chain**: with only JDK 25 and no system Maven, wrapper downloads Maven, `./mvnw package` builds shaded jar (path with spaces), Lombok annotation processing works or Lombok is removed; `./mvnw test` runs headless; `java -jar target/jtabular.jar` opens the FlatLaf empty shell.
2. **H2 naming/URLs**: opening/creating via base-name URL yields `<name>.jtab.mv.db`; passing full `.mv.db` path behavior recorded; `IFEXISTS=TRUE` fails cleanly on missing file; workspace contains only expected files (`.mv.db`, lock/markers); H2 version pinned/recorded and `SHUTDOWN` closes file (no lingering handle on Linux).
3. **Working-copy Save**: prototype open-copy → edit → Save (`SHUTDOWN` → copy → fsync → atomic move → reopen); `kill -9` before Save leaves original untouched; read-only target dir and locked target fail with original intact and workspace reopening usable; record 1 GB copy/save timing and free-space check behavior.
4. **In-memory and promotion**: memory workspace survives many short-lived connections with `DB_CLOSE_DELAY=-1`; `SCRIPT TO`/`RUNSCRIPT FROM` promotion of a table with 100k rows + internal metadata + special types (dates/decimals/unicode/identifiers) to file workspace reopens identically; first Save of a memory project works and failure leaves memory workspace usable.
5. **Performance at 1–2M rows**: measure `COUNT(*)`, direct first-page fetch, deep OFFSET (500k), sorted chunk fetch on an unindexed column, direct vs materialized ordered-key temp table (including `CREATE LOCAL TEMPORARY TABLE` on a session connection, and chunk join back by key), view/result full materialization of a join, distinct list on a 500k-distinct column, and filter-value search query. Record timings and set the direct/materialization threshold constants and chunk size in `docs/m0-findings.md` (replace the provisional ~100k threshold).
6. **`_ROWID_` behavior**: availability with/without PK, stability across reopen/UPDATE/DELETE/INSERT/compaction, update-by-rowid after sort, and rowid behavior after Save reopen; document rules matching §6–§7.
7. **Metadata/type mapping**: JDBC `DatabaseMetaData`/`INFORMATION_SCHEMA` mapping for every New Table M1 type plus common others (label, type, precision, scale, nullable, identity/generated, PK order/default); mixed-case/space/unicode identifiers round-trip through quoted SQL; H2's behavior for `CLOB`/`BLOB`/`JSON`/`UUID` etc. display mapping recorded.
8. **View/SQL wrapper validation**: `SELECT * FROM (<sql>) LIMIT 0` succeeds for `SELECT`, `WITH ... SELECT`, `DISTINCT`, and `ORDER BY` (record whether H2 accepts inner ORDER BY; if not, document the validation fallback/materialization-only approach); rejects non-SELECT, multiple statements, duplicate labels, and `?` parameters in the intended implementation.
9. **Filter SQL and materialization**: prototype predicates with NULL separate from IN, BigDecimal scale equality (`1.0` vs `1`), date/time/timestamp binding, empty selection `FALSE`, chunked IN (500 params), LIKE escape search; verify expected row sets on fixtures; verify local temporary table SQL for materialized result (`CREATE LOCAL TEMPORARY TABLE ... AS ...` / explicit DDL + insert) and that closing the connection removes temp objects while saved `.mv.db` contains none.
10. **settings.db concurrency/portable**: two JVMs open same `settings.db.mv.db`; record error with serialized-per-operation model and implement retry behavior; verify portable detection checks `<jarDir>/settings.db.mv.db`; verify OS-dir logic for POSIX locally and injectable OS values in unit tests for Windows/macOS paths.
11. **Shaded jar services/drivers**: `META-INF/services/java.sql.Driver` lists all bundled drivers; bundled H2 connects via `DriverManager` from the shade jar; a small fixture driver jar loads via child `URLClassLoader` and connects using direct `Driver.connect`; SHA-256 pin verification helper tested.
12. **Header rendering/HiDPI**: prototype custom header renderer with sort arrow/priority/filter glyph under FlatLaf light/dark at 100% and 200% scale; screenshot/manual check no clipping/misalignment; mouse hit-testing for sort vs filter zones.
13. **CSV prototype**: Commons CSV parsing of BOM, CRLF/LF, quoted newlines, semicolons/pipe, escaped quotes, empty vs quoted-empty, mixed types, header duplicates; 1M-row batch insert timing and cancel/rollback (table absent); charset detection behavior.
14. **SQLite/MariaDB etc.**: record bundled driver presence/licensing/NOTICE entries; verify H2 `_ROWID_`/temp table/SQL command assumptions listed above; verify `ScriptReader`/own splitter approach decision for SQL console (`docs/decisions.md`).

## 17. Defaults for open questions

These are binding defaults unless M0 evidence or `docs/decisions.md` records a justified change. When still unspecified, choose the least surprising option consistent with this plan and record it in `docs/decisions.md`; do not stop to ask the user for these.

1. Config workspace cache: cache dir is separate from portable config; workspace lives under OS cache dir; portable jar may be read-only for config (error on write), cache still user cache.
2. Second instance: refusing to open a locked project file is acceptable (no read-only sharing); Save As to a locked target is refused.
3. New project is memory-backed; promote before every import and before first Save; failure keeps memory workspace.
4. Dirty flag: automatic metadata initialization/format migration on open does **not** mark dirty; only user/committed changes do.
5. Chunking: chunk size 256, direct-path threshold provisional 100k rows replaced after M0 measurements; materialized keys for expensive base-table queries; views/results always materialized once per generation.
6. Grid copy/shortcuts: Insert adds row, Delete deletes selected rows (no confirmation), Enter/F2 edit, Esc cancels; copy cells as TSV is included in M2. Column resize/reorder updates working metadata immediately (debounced) and marks dirty.
7. Add row: default-values insert; if NOT NULL columns lack defaults, collect their values in a required-values dialog; cancel aborts; hidden-by-filter inserts show a status message.
8. Edits: empty text = `''`; empty non-text input = NULL; explicit "Set NULL" action for all editable types; parsing accepts display pattern + ISO/plain forms; NULL never matches ordering/text/EQ/NE style operators (only IS NULL).
9. Filter cap 1,000 displayed values, 5,000 selected values per column; truncated lists require search before Select All; Select All affects only displayed values and is disabled when list is truncated; all-checked on a complete unfiltered list normalizes to inactive; active filter with nothing checked = matches no rows; "Clear filter" is explicit.
10. View SQL: builder-created views store builder JSON and reopen in builder; SQL escape is one-way (discard builder JSON after warning); raw SQL view edits open in SQL mode; view execution/display uses materialization; default view broken → fallback to Table with notice; view switch clears temporary filters/sorts.
11. Views default filter: builder conditions generated into SQL WHERE; header filters apply to materialized output.
12. SQL console: auto-commit per statement; transaction control statements rejected with a clear message; result materialized into a session temp table with generated labels; history stored in settings.db with a clear action; destructive SQL survival behavior per §11 (restore snapshot settings/default rules from memory, views lost on metadata drop, recreate workspace on deleted file).
13. CSV: preview read-only sample; header/type edits in wizard; inference over first 1,000 data rows; unquoted empty NULL, quoted empty `''` for text/NULL otherwise; header whitespace trimmed and duplicates/blank renamed; all-or-nothing import transaction; date inference only strict ISO without explicit format override; table name default sanitized file stem.
14. Crypto: PBKDF2-HMAC-SHA256 initial 600,000 iterations (stored), 16-byte salt, AES-256-GCM 12-byte IV per secret, AAD format-version + profile id + field, verifier constant record, min master password length 8, session-cached key, explicit lock, re-encrypt on change, delete-all-secrets reset for forgotten password.
15. Drivers: MariaDB Connector/J bundled for MySQL; MySQL Connector/J downloadable only; pinned version+SHA-256 catalog; licenses shown; system proxy properties respected; no proxy UI.
16. Schema/identifiers: M1 creates tables in PUBLIC; non-PUBLIC tables shown schema-qualified; internal tables unquoted/uppercase with case-insensitive prefix hiding; `_jtabular_` reserved in UI-created names; LOB/binary display summary/read-only.
17. Missing keys after app upgrade filled from built-in defaults; snapshot never auto-refreshes from global defaults.
18. Cross-platform code paths must be unit-tested via injectable OS/path/file operations where possible; Windows/macOS behaviors that cannot be run in the Linux dev environment are release-checklist items, not blockers for implementing M1–M6.
19. If Maven wrapper cannot download Maven in the environment, that is an environment prerequisite failure to report (only genuine external blocker); otherwise proceed autonomously.
20. Any remaining underspecified UI copy/layout detail: choose simple FlatLaf-standard layouts and English labels, record notable choices in `docs/decisions.md`.

## 18. Risks and follow-ups

- H2 file-format compatibility across versions: pin exact H2 version; store `h2_version`; document that files created by newer H2 versions need a newer app; test format migration policy. H2 2.x cannot open 1.4 PageStore files — show a clear error.
- Performance of materialization on huge tables/joins is the main scalability risk; M0 benchmarks choose thresholds and chunk sizes; avoid full-table selects for base-table grid columns that are not visible (select only visible columns + hidden keys; LOB/binary summaries via SQL functions/length or avoid fetching content).
- Large-file Save has a copy cost (working-copy model); show progress/busy state and free-space check; acceptable per decision.
- Manual UI and cross-platform behaviors cannot be fully automated (no UI automation framework); rely on headless model/storage tests + manual smoke checklist; do not block implementation on unavailable OS targets.
- Maven/Lombok/H2 latest versions on JDK 25 may shift during implementation; latest versions pinned/recorded at M0; if Lombok fails, remove it.

## 19. Out of scope for v1

Undo/redo, autosave/crash recovery of unsaved work, delete confirmations/SQL guardrails, live foreign-database linking, multi-project windows, CI, native installers (jpackage), i18n, transaction manager UI/SQL console cross-statement transactions, conditional expression style rules, visual aggregation/expression builder in view builder (SQL escape covers it), expression filters, table/index designer before M6, append/column mapping CSV before M4, automatic proxy configuration UI, auto-update, telemetry.
