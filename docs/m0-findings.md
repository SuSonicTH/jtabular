# M0 Findings — Foundation and Verification Spikes

Date: 2026-12-20
Environment: Linux x86_64 (btrfs on `/home`, tmpfs `/tmp`), OpenJDK 25.0.4 (Temurin 25.0.4+5-LTS), no system Maven.
All M0 verification checklist items in PLAN.md §16 passed on Linux (offscreen HiDPI header rendering and cross-platform release checks remain in `docs/manual-smoke.md`). Decisions taken from these results are in `docs/decisions.md`.

## Pinned versions

| Component | Version |
|---|---|
| Java (`release`) | 25 |
| Maven (via wrapper 3.3.4) | 3.10.3 |
| H2 | 2.6.260 (built 2026-12-18) |
| Lombok | 1.18.48 (works on JDK 25 via `annotationProcessorPaths`; emits one `sun.misc.Unsafe::objectFieldOffset` terminal-deprecation warning from `lombok.permit.Permit`) |
| FlatLaf | 3.8 |
| SLF4J API | 2.0.20 |
| Logback | 1.6.10 (classic/core) |
| Apache Commons CSV | 1.14.1 (converged commons-codec 1.23.0, commons-io 2.22.0, commons-lang3 3.22.0) |
| Jackson Databind | 2.23.1 (core 2.23.1, annotations 2.23) |
| Apache POI | 6.0.1 (`poi-ooxml`, pinned now, used from M4) |
| PostgreSQL JDBC | 42.7.15 |
| SQLite JDBC (Xerial) | 3.55.0.0 |
| MariaDB Connector/J | 4.0.0 (bundled MySQL-compatible driver; LGPL-2.1-or-later) |
| JUnit Jupiter | 5.14.5 |
| AssertJ | 3.27.7 |
| maven-compiler-plugin / surefire / shade | 3.16.0 / 3.7.0 / 3.6.2 |

Shaded artifact: `target/jtabular.jar` (42,154,390 bytes in the final M0 build; exact size varies with build metadata), manifest `Main-Class: net.weichware.jtable.app.Main`, `Multi-Release: true`, `Implementation-Version: 0.1.0-SNAPSHOT`.

## 1. Build chain — PASS

- Wrapper scripts (`mvnw`, `mvnw.cmd`, `.mvn/wrapper/maven-wrapper.properties`, plus the `.mvn/wrapper/maven-wrapper.jar` downloaded/used by the script and committed as part of the wrapper) with wrapper 3.3.4 and Maven 3.10.3 distribution URL; no system Maven used. `maven-jar-plugin` has `forceCreation=true` so repeated `./mvnw package` rebuilds a fresh thin jar before shading (verified: second package does not re-shade the shaded jar; `target/original-jtabular.jar` stays ~38 KB). With only JDK 25, `./mvnw package` downloads Maven and builds the shaded jar.
- Lombok annotation processing works on JDK 25 with `annotationProcessorPaths` (tested by `LombokProbeTest`). Kept.
- `./mvnw test` runs headless (`-Djava.awt.headless=true` in surefire), JUnit 5 + AssertJ green (64 tests, 0 failures/errors; 1 skipped = gated benchmark). The shaded-jar test requires the jar to exist, so verify with `./mvnw clean package && ./mvnw test` (the shade step runs after surefire within `package`; second run executes the jar test).
- `java -jar target/jtabular.jar` starts the FlatLaf shell (`MainWindow`): log recorded `Starting jtabular` then `Main window shown`; config/log directory created under the resolved config dir, console stdout empty at INFO (console appender is WARN-only). Same result when copied to `/tmp/jt space/j tabular.jar` (path with spaces).
- Shade config: `ServicesResourceTransformer` merged `META-INF/services/java.sql.Driver` to exactly `org.h2.Driver`, `org.postgresql.Driver`, `org.sqlite.JDBC`, `org.mariadb.jdbc.Driver`; signature files (`.SF/.DSA/.RSA`) excluded; `module-info.class` and `META-INF/versions/*/module-info.class` excluded; `META-INF/versions/**` classes preserved with `Multi-Release: true`. Project `LICENSE`/`NOTICE` are copied to `META-INF/` and `AppendingTransformer`s concatenate dependency `META-INF/LICENSE`, `META-INF/NOTICE`, `META-INF/LICENSE.txt` and `META-INF/NOTICE.txt` texts (verified: jar contains project NOTICE first plus aggregated dependency notices, and concatenated license texts). Remaining shade overlap warning is only `META-INF/MANIFEST.MF` (handled by the manifest transformer); no overlapping classes. `Implementation-Version` is in the manifest.
- Shell contents: menu bar (File/Exit, View/Left Panel, View/Right Panel, View/Toggle Theme, Help/About), status bar (status + config dir), hideable left explorer placeholder, right properties placeholder, central empty `JTabbedPane`.
- Logging: programmatic Logback, rolling file `<config>/logs/jtabular.log` (10 MB per file, 14 days, 200 MB cap, gz), console threshold WARN, root INFO. Unwritable log dir/file fails with clear message (tested with a file blocking the path). `AppErrorHandler` logs uncaught exceptions and shows a dialog when not headless.

## 2. H2 naming/URLs — PASS

- `H2Urls.fileUrl(basePath)` strips `.mv.db` and emits `jdbc:h2:file:<abs-base>;DB_CLOSE_ON_EXIT=FALSE` (plus `;IFEXISTS=TRUE` when reopening).
- Base URL `<dir>/foo.jtab` creates exactly `<dir>/foo.jtab.mv.db`; no `foo.jtab` file.
- **Passing a full `.mv.db` path as the H2 URL base is wrong**: H2 does not strip it and creates `bar.jtab.mv.db.mv.db`. URL builder must strip trailing `.mv.db` first (verified in test).
- `IFEXISTS=TRUE` on missing file fails cleanly: `JdbcSQLNonTransientConnectionException` "Database ... not found, and IFEXISTS=true..." with no file created.
- A closed workspace directory contains only `workspace.mv.db` (no leftover lock/trace files).
- `SHUTDOWN` over a derived connection closes that connection and the DB file; reopening with `IFEXISTS=TRUE` succeeds and data is intact; no lingering handle on Linux.

## 3. Working-copy Save prototype — PASS

Prototype verified (helper methods in `WorkingCopySaveProbeTest`, production classes arrive in M1):

- Open copies original bytes to workspace; edits in workspace leave original SHA-256 unchanged.
- Save: `SHUTDOWN` → copy `workspace.mv.db` to sibling temp in target dir → `FileChannel.force(true)` on temp → `Files.move(temp, target, ATOMIC_MOVE, REPLACE_EXISTING)` → best-effort directory fsync → reopen workspace. Target contains both original and edited rows; no `.tmp-*` or `.bak` files remain.
- Read-only target directory (POSIX `r-xr-xr-x`) fails with `IOException`; original hash unchanged; workspace reopens and still contains the unsaved edit; no temp file left behind.
- Sidecar lock `<dir>/<name>.jtab.lock` (derived by stripping `.mv.db` then appending `.lock`): first `tryLock` succeeds; second acquire fails with "already open in another jtabular instance" both in the same JVM and from a second JVM holding the lock in a child process (tested); target hash untouched. Lock file is 0 bytes, remains on disk, and is reacquirable after the holder dies.
- `kill -9` before Save (child process edits workspace and sleeps holding `app.lock`; parent `destroyForcibly`): original hash unchanged; stale workspace remains. Startup cleanup (`tryLock` on `app.lock`, delete when acquired) removes the stale workspace and leaves a live workspace whose lock is held.
- Injected atomic-move failure: fallback (target → `.bak`, temp → target, delete `.bak`) installs new target when atomic replace fails with `AtomicMoveNotSupportedException` or a broader `IOException` such as `AccessDeniedException`; simulated failure moving temp restores original from `.bak` with `IOException`; backup removed. (Prototype separate from `saveWorkingCopy`; production M1 Save must use this path.)
- Free-space requirement: `required = sourceDbSize + max(64 MB, ceil(10% of source))`. Tested 100 MB source → 164 MB required; 1 GB → 1,181,116,007 bytes. Fails with clear "Not enough free space in ...: required ... bytes, available ... bytes" message.
- 1 GB Save prototype timing on btrfs/NVMe: source creation 294 ms; copy to temp <1 ms reported as 0 ms due to btrfs copy-on-write/reflink fast path (full copy throughput would apply on non-CoW filesystems); fsync temp 5 ms; atomic move + dir fsync 6 ms; total copy+fsync+move 11 ms. Real file store usable space 1,073,213,251,584 bytes ≥ 1 GB requirement (1,181,116,007 bytes) → OK. On non-reflink filesystems expect a real full-file copy (and progress/busy state per plan).

## 4. In-memory workspace and promotion — PASS

- `jdbc:h2:mem:<uuid>;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE`: data survives closing/reopening short-lived connections.
- Promotion prototype for 100,000 rows + `_jtabular_meta_`/`_jtabular_setting_` + quoted unicode table `weird ü table` with `IDENTITY`, `VARCHAR`, `DECIMAL(12,3)`, `DATE`, `TIME`, `TIMESTAMP`, `TIMESTAMP WITH TIME ZONE`, `BOOLEAN`, `JSON`, `BLOB`, unicode/quote strings:
  - `SCRIPT TO '<file>'` → 103 ms, dump 21,103,184 bytes; new file workspace `RUNSCRIPT FROM '<file>'` → validated row count, special values, metadata, unicode settings value; promoted `workspace.mv.db` 7,503,872 bytes. Reopened file validated again after `SHUTDOWN` of memory DB and dump deletion.
  - Memory DB `SHUTDOWN` empties/destroys the mem DB even with `DB_CLOSE_DELAY=-1` (asserted: subsequent connection sees the table missing); only shut down memory after file validation. Failure cleanup in the prototype removes partial dump/file workspace and leaves memory DB usable, including failure after the dump was written (workspace file blocked).
- Failure path: workspace directory blocked by a regular file → promotion fails; memory DB still queryable with all 2,000 seeded rows; subsequent promotion to a valid directory succeeds.

## 5. Performance at 1–2M rows — PASS (thresholds chosen)

Dataset: file workspace on `/home` btrfs; `big` 2,000,000 rows, PK `id`, unindexed `grp` (20,000 values), `name` (2M distinct), `amount`, `created`, `note`; db file 284,192,768 bytes; seed 4,476 ms. `dist` 1,000,000 rows, unindexed `c` with 500,000 distinct values. Connection open ~15 ms.

| Operation | Time |
|---|---|
| `COUNT(*)` on 2M | 1 ms |
| direct first page `ORDER BY id LIMIT 256 OFFSET 0` | 4 ms |
| deep OFFSET 500,000 (`ORDER BY id`) | 126 ms (143 ms first run) |
| unindexed sort first page (`ORDER BY grp LIMIT 256`) | 26,778 ms |
| unindexed sort deep (`ORDER BY grp ... OFFSET 500000`) | 26,744 ms |
| filtered+sort selective (`WHERE grp=1234 ORDER BY name LIMIT 256`, 100 rows) | 564 ms |
| materialize ordered keys `(grp,id)` for 2M into local temp table | 16,408 ms |
| materialized chunk first (pos 1..256, join back) | 4 ms |
| materialized chunk deep (pos 500001..500256, join back) | 2 ms |
| full join result materialization (2M rows × 6 cols) via local temp | 3,690 ms |
| materialized join chunk (pos 900001..900256) | 0 ms (<1 ms) |
| `DISTINCT c` 500k-distinct column, `ORDER BY c LIMIT 1001` | 425 ms |
| `DISTINCT name` 2M distinct, `LIMIT 1001` | 2,292 ms |
| filter-value search `LIKE '%12345%'` on 2M names, `LIMIT 1001` | 612 ms |
| filtered distinct list `DISTINCT name WHERE grp=1234 ORDER BY name LIMIT 1001` (100 rows) | 543 ms |

Scale sweep now reproduced inside `PerformanceBenchmarkTest` on the benchmark file DB (`sweep_N = big WHERE id <= N`, unindexed sort first page vs materialize ordered keys):

| rows | direct sort first page ms | materialize ordered keys ms |
|---|---|---|
| 10,000 | 1 | 17 |
| 50,000 | 14 | 71 |
| 100,000 | 26 | 170 |
| 200,000 | 96 | 352 |
| 500,000 | 232 | 838 |
| 1,000,000 | 12,500 | 6,702 |
| 2,000,000 | ~27,000–28,700 | ~16,300 |

There is a steep H2 sort cliff between 500k and 1M rows; materialize-keys jumps similarly. The earlier tmpfs probe (10k=6, 50k=14, 100k=20, 200k=43, 500k=192, 1M=12,469 ms) showed the same cliff.

**Chosen constants** (also in `net.weichware.jtable.grid.GridTuning`; these supersede the provisional values in PLAN.md §6/§17.5):

- Chunk size **256** (chunk fetch 0–4 ms materialized, 5 ms direct first page).
- Direct-vs-materialized threshold **250,000 (post-filter) rows** for base-table sort/filter queries with user sort or filters: direct SQL when `COUNT(*)` of the filtered source ≤ 250,000, otherwise materialize ordered identity keys in a session-local temp table and join chunks back by `pos`. This replaces the provisional ~100k threshold and stays well below the observed 500k–1M cliff. Note: at 500k direct first-page sort is faster than materializing (232 ms vs 838 ms) but materialized chunks are 0–4 ms and repeated deep scrolling avoids repeated sorts; 250k was chosen conservatively below the cliff.
- Always direct for unfiltered unsorted PK/rowid order; deep `OFFSET` 500k is ~126–143 ms at 2M (acceptable) and SQL builder uses `long` offsets.
- Important observation: a **selective** filter on a huge table (`WHERE grp=1234` → 100 rows) is fast directly (524 ms) and would be pathological if we materialized all 2M keys (16.4 s). Threshold must therefore use the filtered row count (or estimated matching count), not the base table size. Recorded in `docs/decisions.md`.
- Views/results are always materialized once per generation (join materialization 3.6 s for 2M rows, then chunk reads <1 ms).
- Footer defaults: distinct display limit 1,000 (+1 truncation probe), selected values cap 5,000 per column, `IN` chunk 500 params, CSV batch 5,000 rows (1M-row parse+insert+commit 1,002–1,083 ms).

## 6. `_ROWID_` behavior — PASS

H2 2.6.260 behavior verified and recorded (`target/m0-reports/rowid-probe.txt`):

- On a table **with a PRIMARY KEY**, `_ROWID_` is still selectable and returns the PK value (e.g., INT PK 10 → `_ROWID_` 10, type `BIGINT`); updating by `_ROWID_=10` works. Decision remains: use PK columns as identity when present; do not rely on `_ROWID_` for PK tables.
- No-PK table: `_ROWID_` values 1,2,3; stable across UPDATE and update-by-rowid after `ORDER BY id DESC` (captured rowid updates the intended row); DELETE of rowid 2 then INSERT gives new rowid 4 (no reuse observed); stable across `SHUTDOWN COMPACT` + reopen.
- `ALTER TABLE ADD COLUMN` **reassigns rowids** (before `1/1, 3/3, 4/4`; after `1/1, 2/3, 3/4`); a stale rowid then updates a different logical row. Therefore rowid identities are valid only for the current workspace generation and must be invalidated on any DDL/Save reopen (matches §7).
- `_ROWID_` is exposed by H2 on `INFORMATION_SCHEMA`? Not relied on; identity retrieval is `SELECT _ROWID_ ...` on base tables without PK.

## 7. Metadata/type mapping — PASS

Recorded in `target/m0-reports/metadata-probe.txt`:

| Column type | JDBC `TYPE_NAME` | `DATA_TYPE` | `COLUMN_SIZE` / digits | Notes |
|---|---|---|---|---|
| `INTEGER` | `INTEGER` | 4 | 32/0 | identity: `IS_AUTOINCREMENT=YES`, `IS_GENERATEDCOLUMN=NO` |
| `VARCHAR(42)` | `CHARACTER VARYING` | 12 | 42/0 | NOT NULL → nullable 0 |
| `CHAR(5)` | `CHARACTER` | 1 | 5/0 | |
| `SMALLINT` / `BIGINT` | `SMALLINT` / `BIGINT` | 5 / -5 | 16 / 64 | |
| `BOOLEAN DEFAULT TRUE` | `BOOLEAN` | 16 | 1 | `COLUMN_DEF=TRUE` |
| `DECIMAL(12,3)` | `DECIMAL` | 3 | 12 / digits 3 | |
| `DOUBLE PRECISION` / `REAL` | `DOUBLE PRECISION` / `REAL` | 8 / 7 | 53 / 24 | |
| `DATE` / `TIME` | `DATE` / `TIME` | 91 / 92 | 10 / 8 | |
| `TIMESTAMP` | `TIMESTAMP` | 93 | 26 / 6 | |
| `TIMESTAMP WITH TIME ZONE` | `TIMESTAMP WITH TIME ZONE` | 2014 | 32 / 6 | |
| `CLOB` / `BLOB` | `CHARACTER LARGE OBJECT` / `BINARY LARGE OBJECT` | 2005 / 2004 | 2147483647 | |
| `VARBINARY(16)` | `BINARY VARYING` | -3 | 16 | |
| `JSON` | `JSON` | 1111 (`OTHER`) | 1000000000 | |
| `UUID` | `UUID` | -2 (`BINARY`) | 16 | |
| `INTEGER ARRAY` | `INTEGER ARRAY` | 2003 (`ARRAY`) | 65536 | |
| `GEOMETRY` | `GEOMETRY` | 1111 (`OTHER`) | 1000000000 | |
| `INTERVAL DAY TO SECOND` | `INTERVAL DAY TO SECOND` | 1111 (`OTHER`) | 2 / 6 | |
| computed `GENERATED ALWAYS AS (sm+1)` | `INTEGER` | 4 | 32/0 | `IS_GENERATEDCOLUMN=YES` |

- `INFORMATION_SCHEMA.COLUMNS` has `IS_IDENTITY` (`YES`/`NO`), `IDENTITY_GENERATION` (`BY DEFAULT`), `IS_GENERATED` (`NEVER`/`ALWAYS`), `GENERATION_EXPRESSION` (`"SM" + 1`), `IS_NULLABLE` (`YES`/`NO`), precision/scale/datetime precision; it has no `COLUMN_TYPE` column in 2.6.260. Identity generated BY DEFAULT is `IS_IDENTITY=YES`, `IS_GENERATED=NEVER`; computed column is `IS_GENERATED=ALWAYS`.
- `DatabaseMetaData.getPrimaryKeys` rows are **not ordered by key position** (for PK `(b,a)` returned `A seq=2` then `B seq=1`); always sort by `KEY_SEQ`. Both columns of a composite PK report nullable 0.
- `DatabaseMetaData.getTables(..., null)` returns `TABLE_TYPE = "BASE TABLE"` (not `"TABLE"`); filter accordingly.
- Schemas returned: `INFORMATION_SCHEMA`, `PUBLIC` (system schemas hidden in explorer).
- Quoted identifiers round-trip exactly through metadata/SQL: table `Mixed Case "Quote" ü表`, columns `id col`, `äöü`, `a"b`; values `üñïçødé` round-trip with `SqlIdentifiers.quote()`. Unquoted DDL names store uppercase (`LOWER_NAME`, `SOME_COL`).
- `ResultSet.getObject` returns `BigDecimal`, `java.sql.Date`, `java.sql.Time`, `java.sql.Timestamp`, `java.time.OffsetDateTime` (for `TIMESTAMP WITH TIME ZONE`), `Boolean`. Type converters must handle JDBC date/time classes as well as Java time.
- `JSON` reading returns normalized compact JSON text (e.g., `{"a":1,"u":"ü"}`), `CLOB`/`BLOB` should be summarized in grid (not selected in full for virtual grid).

## 8. View/SQL wrapper validation — PASS

Prototype in `SqlPrototype`/`SqlPrototypeTest`; results in `target/m0-reports/view-validation-probe.txt`:

- `SELECT * FROM (<sql>) LIMIT 0` accepts plain `SELECT`, `WITH ... SELECT`, `SELECT DISTINCT ... ORDER BY ...`, and inner `ORDER BY` (H2 accepts ORDER BY in derived table). Labels from metadata for unquoted identifiers are uppercased (`[ID, V]`).
- Rejects (clear error): empty/comment-only SQL, non-SELECT (`INSERT`/`UPDATE`/`CREATE`), multiple statements, `?` markers (outside strings/comments), duplicate output labels (`SELECT 1 AS a, 2 AS a`, `SELECT v, v FROM t` → H2 error `Duplicate column name "V"`), syntax errors.
- Leading comments/whitespace before `SELECT` accepted; single trailing semicolon accepted; `?` inside string literal accepted; `SELECT $$a;b$$ AS a` accepted as one statement.
- H2 rejects duplicate labels already in the derived-table wrapper (`[42121-260]`), so validation can map that to the duplicate-label message; explicit label check remains as defense.
- Decision: display/execution of views uses materialized direct query execution (not repeated wrapper execution), so inner `ORDER BY` and non-deterministic functions execute once.

## 9. Filter SQL and materialization — PASS

- `BigDecimal("1.0")` / literal `1.0` / literal `1` all match stored `DECIMAL(10,2)` value `1.00`; `IN` with typed bind parameters works.
- NULL is separate from values: `(num IN (?, ?) OR num IS NULL)` returns value rows plus NULL rows; empty value selection + NULL selected → `col IS NULL`; empty value selection + NULL unchecked → `FALSE`/`1=0` returns no rows; multiple columns AND-ed; values within column OR-ed.
- Typed binding verified: `LocalDate`, `LocalTime`, `LocalDateTime`, `OffsetDateTime` (for `TIMESTAMP WITH TIME ZONE`), `Boolean`, `BigDecimal` via `PreparedStatement.setObject`.
- LIKE search: `LOWER(CAST(txt AS VARCHAR)) LIKE ? ESCAPE '\'` with escaped `%`, `_`, `\` matches values containing literal `%`, `_`, `\` and is case-insensitive (`foo` matches `FOO`).
- Chunked `IN` with 500 parameters per chunk and OR between chunks returns exactly 1,100 of 1,200 rows (verified).
- Materialization: explicit `CREATE LOCAL TEMPORARY TABLE mat(pos BIGINT PRIMARY KEY, c1 ..., c2 ..., c3 ...)` + `INSERT INTO mat(...) SELECT ROW_NUMBER() OVER (ORDER BY ...), ... FROM ...` works and preserves column types (`POS:BIGINT C1:CHARACTER VARYING C2:DECIMAL C3:TIMESTAMP`); chunk fetch by `pos BETWEEN ? AND ?` works. `CREATE LOCAL TEMPORARY TABLE ctas AS SELECT ...` also works as an alternative.
- Local temp table is invisible to a separate connection; closing the owning session drops both `mat` and `ctas`; after `SHUTDOWN` and reopen the saved `.mv.db` contains only the base table `src` (no temp entries).

## 10. settings.db concurrency/portable — PASS

- `SettingsStore` implemented (M0 foundation): short-lived connection per operation on a single daemon `settings-executor` thread; 3 attempts with random 100–300 ms backoff on lock errors. Schema: `_jtabular_meta_(meta_key, meta_value)`, `_jtabular_setting_(scope, owner, name, "value")`; `schema_version=1`, `app_version` recorded; newer schema version rejected with clear "newer jtabular" error.
- H2 2.6.260 reserves `VALUE` as a keyword: table column must be quoted `"value"` in DDL and SQL (stored uppercase; decision recorded).
- Cross-JVM lock behavior observed: second process gets `JdbcSQLNonTransientConnectionException` code **90020** ("Database may be already in use: ..."), and a nested MVStore exception code 50000 with message "The file is locked: ...". Both are recognized as lock errors for retry. **Correction:** H2 code **90028 is `ErrorCode.IO_EXCEPTION_1`**, not a lock error; it was removed from the lock-code check so real I/O failures are reported immediately (unit-tested). Under sustained hammering by another process (every ~15–120 ms), 3 retries can still fail; sparse/typical operations resolve on retry.
- Tests: child JVM holds DB 180 ms while parent writes → parent retries and succeeds (elapsed ≥ ~100 ms); child holds 1400 ms → parent fails after 3 attempts with clear "Settings database is locked by another jtabular process" message in <1.3 s, then succeeds after child releases; sequential cross-JVM writes/reads persist; missing schema dirs are created; newer schema rejected.
- Portable detection checks `<jarDir>/settings.db.mv.db` (auto portable) and `--portable` forces jar dir; `-Djtabular.config` wins; cache/workspace dir remains OS cache independent of portable; `/tmp` config works. OS path rules unit-tested with injected environments for POSIX (`XDG_CONFIG_HOME`/`~/.config`, `XDG_CACHE_HOME`/`~/.cache`), macOS (`~/Library/Application Support/jtabular`, `~/Library/Caches/jtabular`), Windows (`%APPDATA%\jtabular`, fallback `~/AppData/Roaming/jtabular`; cache `%LOCALAPPDATA%\jtabular\cache`, fallback `~/AppData/Local/jtabular/cache`), with fallbacks.

## 11. Shaded jar services/drivers — PASS

- Shaded jar service file lists exactly H2, PostgreSQL, SQLite, MariaDB drivers; no signature files; Multi-Release manifest and `META-INF/versions/**` classes present.
- Running from a copy at `/tmp/.../path with spaces/jtabular shaded.jar`: `DriverManager.getDriver` resolves all four drivers; H2 connects through `DriverManager` and returns 42; SQLite `:memory:` connects and returns `3.55.0`. (JDK 25 prints a restricted-method native-access warning for sqlite-jdbc's native loader; no functional failure.)
- Fixture driver jar (compiled at test time, `META-INF/services/java.sql.Driver` = `fixture.FixtureDriver`): `DriverManager` does not discover it from a child `URLClassLoader` (throws "No suitable driver" as expected); child loader + direct `Driver.connect` returns a connection (`getCatalog()` = `fixture-ok`).
- SHA-256 pin helper (`security.Sha256`): known vector `abc` → `ba7816bf...15ad`, file pin match (case-insensitive), wrong/malformed/null pin rejected, byte[] match verified. Fixture jar pin recorded.

## 12. Header rendering/HiDPI — PASS (prototype)

- Prototype `HeaderPrototypeTest` renders headers via `JTableHeader` default renderer into PNGs under `target/m0-reports/`: `header-light-100.png`, `header-light-200.png`, `header-dark-100.png`, `header-dark-200.png` (480×26 at 100%, 960×52 at 200%). Manually inspected: no clipping/misalignment; long label elides with `…`, vector sort triangle + priority number (`2`), vector funnel filter glyph in accent color when active; colors follow FlatLaf light/dark.
- Hit zones: rightmost 22 px of header = filter zone; remaining = sort zone. Column reorder verified via `JTableHeader.columnAtPoint` + `JTable.convertColumnIndexToModel`: after `moveColumn(0,2)`, leftmost visual column maps to model column 1.
- Decision: draw vector glyphs (no image assets, no reliance on Unicode font coverage); active filter uses FlatLaf accent color.

## 13. CSV prototype — PASS

- Commons CSV 1.14.1 observations: BOM is **not** stripped when parsing from a Reader — original header includes `\uFEFFid` and `record.get("id")` fails; must strip UTF-8 BOM before parsing. `CSVRecord` API has no quoted flag: unquoted empty `,,` and quoted empty `,"",` both return `""`. Decision: implement a small streaming quote-aware tokenizer (prototype `CsvPrototype.CsvReader`) that returns `Field(value, quoted)`; Commons CSV stays available but cannot satisfy §12's quoted-empty semantics alone.
- Tokenizer verified on CRLF/LF, quoted newlines, doubled quotes (`""`), comma/semicolon/pipe delimiters, backslash-escape option, quoted empty vs unquoted empty, whitespace preserved (not trimmed in data), blank lines skipped.
- Charset detection: BOM order UTF-32BE/UTF-32LE before UTF-16/UTF-8; UTF-8 BOM → UTF-8 (strip 3), UTF-16LE/BE BOM → UTF-16, UTF-32LE/BE → UTF-32; valid UTF-8 → UTF-8; invalid UTF-8 → `Charset.defaultCharset()` (on JDK 25 default is UTF-8, so it remains UTF-8 with replacement fallback; explicit charset combo covers legacy encodings). No BOM: UTF-8 sample accepted even with unicode.
- Header sanitization prototype: trim header whitespace; blank/duplicate names renamed to `col_<1-based-position>` with `_2` suffix on collision (case-sensitive uniqueness). Example: `[" a ", "", "b", "b", "B", "col_2"]` → `[a, col_2, b, col_4, B, col_6]`; `["  ", "col_1"]` → `[col_1, col_2]`.
- Type inference inspects the first 1,000 data rows (empty values ignored within those rows, matching PLAN §12): BOOLEAN (`true/false` case-insensitive), BIGINT (fits long), integer overflow / exponent → DOUBLE, DECIMAL(p,s) from max integer/fraction digits (p ≤ 100000; fallback VARCHAR), strict ISO DATE/TIME/TIMESTAMP parsed by `java.time` (invalid dates like 2024-02-30 stay VARCHAR), mixed types → VARCHAR, all empty → VARCHAR. Test cases pass (e.g., `1,2.5,123.456` → `DECIMAL(6,3)`; `1,9223372036854775808` → `DOUBLE PRECISION`; `2024-01-01,2024-01-02 11:30` → `VARCHAR`).
- Import prototype 1M rows (30,777,812-byte CSV, in-memory H2, batch 5000, autoCommit false): CSV generation 69 ms; parse + batch insert + commit 1,075 ms for 1,000,000 rows. Simulated conversion failure after 100,000 buffered rows: rollback + explicit `DROP TABLE` removed the table (elapsed 154 ms; `FAILED_IMPORT` absent). **Important:** H2 DDL auto-commits, so rollback alone leaves the created empty table; failure handling must explicitly drop the created table after rollback.

## 14. SQLite/MariaDB etc. and SQL splitter decision — PASS

- Bundled drivers/service names confirmed in shaded jar: H2 (`org.h2.Driver`), PostgreSQL (`org.postgresql.Driver`), SQLite (`org.sqlite.JDBC`), MariaDB Connector/J (`org.mariadb.jdbc.Driver`). `DriverManager` resolves all four from the shaded jar; H2 and SQLite actually connected. MySQL Connector/J is not bundled.
- Licenses recorded in `NOTICE`: H2 MPL-2.0/EPL-1.0; PostgreSQL BSD-2-Clause (bundles OnGres SCRAM 3.2/stringprep 2.2, BSD-2-Clause); SQLite JDBC Apache-2.0 (bundles SQLite public domain and Zentus-licensed code, BSD-style); MariaDB LGPL-2.1-or-later; FlatLaf/Commons/POI/XmlBeans/log4j-api/SparseBitSet Apache-2.0; Jackson Apache-2.0 (bundles FastDoubleParser MIT + Boost third-party code, Schubfach MIT); curvesapi BSD-3-Clause; checker-qual MIT; SLF4J MIT; Logback **EPL-2.0 or LGPL-2.1-only**; Lombok MIT; JUnit EPL-2.0; AssertJ Apache-2.0. Root `LICENSE`/`NOTICE` are also packaged and dependency `META-INF/LICENSE`/`NOTICE` files are concatenated into the shaded jar.
- H2 SQL assumptions verified: `$$...$$` dollar-quoted strings work and may contain `;`; `$tag$...$tag$` is a syntax error in H2 2.6.260 (splitter needs only `$$`); `--` line comments and `/* */` block comments; `CREATE LOCAL TEMPORARY TABLE`; `_ROWID_`; `SHUTDOWN`/`SHUTDOWN COMPACT`; `SCRIPT TO`/`RUNSCRIPT FROM`.
- H2 internal `org.h2.util.ScriptReader` exists and splits statements, but keeps leading comments attached to the following statement (e.g., second statement includes `-- c\n SELECT 2`) and is an internal API. **Decision:** implement own small tested splitter (prototype `SqlPrototype.split` handles `'...'` with `''`, `"..."` with `""`, `--`, `/* */`, `$$...$$`, offsets of first meaningful char, ignores empty/comment-only statements); production in M2 reuses this design; no `ScriptReader` dependency.

## Notes / follow-ups

- All M0 tests pass headless; heavy benchmark is gated by `-Djtabular.bench=true` (`./mvnw -Dtest=PerformanceBenchmarkTest -Djtabular.bench=true test`); normal `./mvnw test` is fast and offline after dependencies are cached.
- M0 reports under `target/m0-reports/` are ephemeral build output; key results are copied into this document. `PerformanceBenchmarkTest` now includes the scale sweep and fixes the filtered-distinct query.
- Follow-ups noted by M0 review for M1/M2: SettingsStore read-fallback/best-effort UI writes and uninitialized `get()` behavior per §3; production Save must wire the broader atomic-replace fallback; delete workspace on Windows after closing lock channel; SQL splitter should report unterminated block comments/quotes; cross-platform HiDPI and native disk behavior remain release checks.
- Cross-platform items (Windows/macOS paths, native file locks, atomic-move fallback on real Windows, Gradle? no—Maven, FlatLaf HiDPI on real display) remain release-checklist items; POSIX logic and injected path rules are tested on Linux.
