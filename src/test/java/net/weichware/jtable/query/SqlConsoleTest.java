package net.weichware.jtable.query;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.DisplayDefaults;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.grid.ColumnFilter;
import net.weichware.jtable.grid.FilterSet;
import net.weichware.jtable.grid.GridDataController;
import net.weichware.jtable.grid.GridTuning;
import net.weichware.jtable.grid.ResultSource;
import net.weichware.jtable.grid.SortDirection;
import net.weichware.jtable.grid.SortKey;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.MetadataSchema;
import net.weichware.jtable.storage.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SqlConsoleTest {

    private record Env(ConfigLocator locator, SettingsStore store, Workspace workspace) implements AutoCloseable {
        @Override
        public void close() {
            workspace.close();
            store.close();
        }
    }

    private static Env env(Path root) {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        Workspace workspace = Workspace.createInMemory(locator, store);
        return new Env(locator, store, workspace);
    }

    @Test
    void splitterHandlesQuotesCommentsDollarQuotesAndOffsets() {
        String script = "-- lead\r\n SELECT 'a;b' AS x, \"c;d\" FROM t;\n"
                + "/* block ; */ INSERT INTO t VALUES ($$hello;world$$); ; ;\n"
                + "SELECT 'it''s;ok', \"weird\"\"id;x\" FROM t -- trailing ; comment\n;";
        List<SqlStatementSplitter.Statement> statements = SqlStatementSplitter.split(script);
        assertThat(statements).hasSize(3);
        assertThat(statements.get(0).number()).isEqualTo(1);
        assertThat(statements.get(0).offset()).isEqualTo(script.indexOf("SELECT 'a;b'"));
        assertThat(statements.get(0).sql()).isEqualTo("SELECT 'a;b' AS x, \"c;d\" FROM t");
        assertThat(statements.get(1).number()).isEqualTo(2);
        assertThat(statements.get(1).offset()).isEqualTo(script.indexOf("INSERT"));
        assertThat(statements.get(1).sql()).isEqualTo("INSERT INTO t VALUES ($$hello;world$$)");
        assertThat(statements.get(2).number()).isEqualTo(3);
        assertThat(statements.get(2).offset()).isEqualTo(script.indexOf("SELECT 'it''s;ok'"));
        assertThat(statements.get(2).sql()).contains("-- trailing ; comment");

        assertThat(SqlStatementSplitter.split(";; -- only comment\n /* nested /* ; */ ; */  ")).isEmpty();
        assertThat(SqlStatementSplitter.split("SELECT 1")).singleElement()
                .satisfies(s -> assertThat(s.sql()).isEqualTo("SELECT 1"));
    }

    @Test
    void splitterReportsUnterminatedConstructsWithOffsets() {
        assertThatThrownBy(() -> SqlStatementSplitter.split("SELECT 'abc"))
                .isInstanceOf(SqlStatementSplitter.SqlSplitException.class)
                .hasMessageContaining("offset 7")
                .satisfies(e -> assertThat(((SqlStatementSplitter.SqlSplitException) e).offset()).isEqualTo(7));
        assertThatThrownBy(() -> SqlStatementSplitter.split("SELECT \"abc"))
                .isInstanceOf(SqlStatementSplitter.SqlSplitException.class)
                .hasMessageContaining("offset 7");
        assertThatThrownBy(() -> SqlStatementSplitter.split("SELECT 1 /* open"))
                .isInstanceOf(SqlStatementSplitter.SqlSplitException.class)
                .hasMessageContaining("offset 9");
        assertThatThrownBy(() -> SqlStatementSplitter.split("SELECT $$abc"))
                .isInstanceOf(SqlStatementSplitter.SqlSplitException.class)
                .hasMessageContaining("offset 7");
    }

    @Test
    void transactionControlStatementsAreDetected() {
        assertThat(TransactionControl.isRejected("BEGIN")).isTrue();
        assertThat(TransactionControl.isRejected("start transaction")).isTrue();
        assertThat(TransactionControl.isRejected("COMMIT")).isTrue();
        assertThat(TransactionControl.isRejected("rollback")).isTrue();
        assertThat(TransactionControl.isRejected("SET AUTOCOMMIT TRUE")).isTrue();
        assertThat(TransactionControl.isRejected("SET /* c */ AUTOCOMMIT ON")).isTrue();
        assertThat(TransactionControl.isRejected("PREPARE COMMIT tx1")).isTrue();
        assertThat(TransactionControl.isRejected("SELECT 'COMMIT'")).isFalse();
        assertThat(TransactionControl.isRejected("INSERT INTO t VALUES (1)")).isFalse();
        assertThat(TransactionControl.rejectionMessage(2, 14, "BEGIN"))
                .contains("Statement 2").contains("offset 14").contains("transaction control");
    }

    @Test
    void resultMaterializationTypesLabelsAndFilterSortOverMaterialization(@TempDir Path root) throws Exception {
        Env env = env(root);
        try {
            SqlExecutionService.ExecutionResult result = SqlExecutionService.execute(env.workspace(),
                    "CREATE TABLE src(id INT PRIMARY KEY, name VARCHAR(40), amount DECIMAL(10,2), ratio DOUBLE PRECISION, "
                            + "born DATE, at_time TIME, created TIMESTAMP, tz TIMESTAMP WITH TIME ZONE, "
                            + "active BOOLEAN, note CLOB, data BLOB); "
                            + "INSERT INTO src VALUES (1, 'alpha', 10.50, 1.5, DATE '2024-01-02', TIME '10:11:12', "
                            + "TIMESTAMP '2024-01-02 10:11:12', TIMESTAMP WITH TIME ZONE '2024-01-02 10:11:12+02:00', "
                            + "TRUE, 'hello', X'0102'); "
                            + "INSERT INTO src VALUES (2, 'beta', 20.00, 2.5, DATE '2024-02-03', TIME '11:12:13', "
                            + "TIMESTAMP '2024-02-03 11:12:13', TIMESTAMP WITH TIME ZONE '2024-02-03 11:12:13+02:00', "
                            + "FALSE, NULL, NULL); "
                            + "INSERT INTO src VALUES (3, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL); "
                            + "SELECT * FROM src ORDER BY id",
                    null, null);
            assertThat(result.success()).isTrue();
            assertThat(result.outcomes()).hasSize(5);
            assertThat(result.outcomes().get(0).kind()).isEqualTo(SqlExecutionService.OutcomeKind.OK);
            assertThat(result.outcomes().get(1).kind()).isEqualTo(SqlExecutionService.OutcomeKind.UPDATE);
            assertThat(result.outcomes().get(1).updateCount()).isEqualTo(1);
            assertThat(env.workspace().isDirty()).isTrue();

            SqlExecutionService.StatementOutcome select = result.outcomes().get(4);
            assertThat(select.kind()).isEqualTo(SqlExecutionService.OutcomeKind.RESULT);
            ResultSource source = select.result();
            assertThat(source.rowCount()).isEqualTo(3);
            assertThat(source.meta().columns()).extracting(ColumnMeta::name).containsExactly(
                    "ID", "NAME", "AMOUNT", "RATIO", "BORN", "AT_TIME", "CREATED", "TZ", "ACTIVE", "NOTE", "DATA");
            assertThat(source.meta().column("ID").category()).isEqualTo(DataCategory.INTEGER);
            assertThat(source.meta().column("AMOUNT").category()).isEqualTo(DataCategory.DECIMAL);
            assertThat(source.meta().column("BORN").category()).isEqualTo(DataCategory.DATE);
            assertThat(source.meta().column("AT_TIME").category()).isEqualTo(DataCategory.TIME);
            assertThat(source.meta().column("CREATED").category()).isEqualTo(DataCategory.TIMESTAMP);
            assertThat(source.meta().column("TZ").category()).isEqualTo(DataCategory.TIMESTAMP_TZ);
            assertThat(source.meta().column("ACTIVE").category()).isEqualTo(DataCategory.BOOLEAN);
            assertThat(source.meta().column("NOTE").category()).isEqualTo(DataCategory.LOB);
            assertThat(source.meta().column("DATA").category()).isEqualTo(DataCategory.LOB);

            Object[][] page = source.fetchPage(FilterSet.empty(), List.of(), 0, 10);
            assertThat(page.length).isEqualTo(3);
            assertThat(page[0][0]).isEqualTo(1);
            assertThat(page[0][1]).isEqualTo("alpha");
            assertThat((BigDecimal) page[0][2]).isEqualByComparingTo("10.50");
            assertThat(page[0][4]).isEqualTo(LocalDate.of(2024, 1, 2));
            assertThat(page[0][5]).isEqualTo(LocalTime.of(10, 11, 12));
            assertThat(page[0][6]).isEqualTo(LocalDateTime.of(2024, 1, 2, 10, 11, 12));
            assertThat(page[0][7]).isEqualTo(OffsetDateTime.parse("2024-01-02T10:11:12+02:00"));
            assertThat(page[0][8]).isEqualTo(Boolean.TRUE);
            assertThat(page[0][9]).isEqualTo("hello");
            assertThat(page[0][10]).isEqualTo(new byte[]{1, 2});
            assertThat(page[2][1]).isNull();

            // Filter and multi-column sort run over the materialized result table.
            Map<String, Object> names = Map.of("beta", 1);
            FilterSet filters = FilterSet.empty()
                    .with("NAME", ColumnFilter.active(Map.of("beta", "beta", "alpha", "alpha"), false));
            assertThat(source.count(filters)).isEqualTo(2);
            Object[][] sorted = source.fetchPage(filters,
                    List.of(new SortKey("AMOUNT", SortDirection.DESC)), 0, 10);
            assertThat(sorted).hasDimensions(2, 11);
            assertThat(sorted[0][1]).isEqualTo("beta");
            assertThat(sorted[1][1]).isEqualTo("alpha");

            FilterSet nullFilter = FilterSet.empty()
                    .with("NAME", ColumnFilter.active(Map.of(), true));
            assertThat(source.count(nullFilter)).isEqualTo(1);
            assertThat(source.fetchPage(nullFilter, List.of(), 0, 10)[0][0]).isEqualTo(3);
            FilterSet emptyFilter = FilterSet.empty()
                    .with("NAME", ColumnFilter.active(Map.of(), false));
            assertThat(source.count(emptyFilter)).isZero();

            // Distinct values/search/NULL availability over the materialization.
            var distinct = source.fetchDistinctValues("NAME", FilterSet.empty(), "a", DisplayFormats.defaults());
            assertThat(distinct.values()).extracting(v -> v.value()).containsExactly("alpha", "beta");
            assertThat(distinct.hasNull()).isTrue();
            var blobDistinct = source.fetchDistinctValues("DATA", FilterSet.empty(), null, DisplayFormats.defaults());
            assertThat(blobDistinct.listable()).isFalse();
            assertThat(blobDistinct.hasNull()).isTrue();
            source.close();
            assertThat(env.workspace().activeSessionCount()).isZero();
        } finally {
            env.close();
        }
    }


    @Test
    void resultColumnLabelsThatCollideWithInternalNamesStillFilterSort(@TempDir Path root) {
        Env env = env(root);
        try {
            SqlExecutionService.ExecutionResult result = SqlExecutionService.execute(env.workspace(),
                    "SELECT 2 AS \"pos\", 1 AS \"c0\", 3 AS \"__jtab_pos\"", null, null);
            assertThat(result.success()).isTrue();
            ResultSource source = result.results().get(0);
            Object[][] page = source.fetchPage(FilterSet.empty(),
                    List.of(new SortKey("c0", SortDirection.ASC)), 0, 5);
            assertThat(page[0][0]).isEqualTo(2);
            assertThat(page[0][1]).isEqualTo(1);
            assertThat(page[0][2]).isEqualTo(3);
            FilterSet filter = FilterSet.empty().with("pos", ColumnFilter.active(Map.of("2", 2L), false));
            assertThat(source.count(filter)).isEqualTo(1);
            source.close();
        } finally {
            env.close();
        }
    }

    @Test
    void duplicateAndBlankLabelsGetUniqueDisplayLabelsWhileOriginalLabelsRemain(@TempDir Path root) {
        Env env = env(root);
        try {
            SqlExecutionService.ExecutionResult result = SqlExecutionService.execute(env.workspace(),
                    "SELECT 1 AS x, 2 AS x, 'v' AS \"\", 4 AS \"label with space\"", null, null);
            assertThat(result.success()).isTrue();
            ResultSource source = result.results().get(0);
            List<String> labels = source.meta().columns().stream().map(ColumnMeta::name).toList();
            assertThat(labels).hasSize(4).doesNotHaveDuplicates();
            assertThat(labels.get(0)).isEqualTo("X");
            assertThat(labels.get(1)).isEqualTo("X_2");
            assertThat(labels.get(2)).isNotBlank();
            assertThat(source.originalLabel(labels.get(0))).isEqualTo("X");
            assertThat(source.originalLabel(labels.get(1))).isEqualTo("X");
            source.close();
        } finally {
            env.close();
        }
    }

    @Test
    void selectDoesNotMarkDirtyAndResultCanBeCancelledWithSessionCleanup(@TempDir Path root) {
        Env env = env(root);
        try {
            assertThat(env.workspace().isDirty()).isFalse();
            SqlExecutionService.ExecutionResult read = SqlExecutionService.execute(env.workspace(),
                    "SELECT 1 AS a, 2 AS b", null, null);
            assertThat(read.success()).isTrue();
            assertThat(env.workspace().isDirty()).isFalse();
            assertThat(read.results().get(0).fetchPage(FilterSet.empty(), List.of(), 0, 5)[0])
                    .containsExactly(1, 2);
            read.results().forEach(ResultSource::close);

            AtomicBoolean cancelled = new AtomicBoolean();
            List<Long> progress = new ArrayList<>();
            SqlExecutionService.ExecutionResult large = SqlExecutionService.execute(env.workspace(),
                    "SELECT X FROM SYSTEM_RANGE(1, 200000)", () -> cancelled.get(), rows -> {
                        progress.add(rows);
                        if (rows >= 1000) {
                            cancelled.set(true);
                        }
                    });
            assertThat(large.success()).isFalse();
            assertThat(large.outcomes()).singleElement()
                    .satisfies(o -> assertThat(o.kind()).isEqualTo(SqlExecutionService.OutcomeKind.CANCELLED));
            assertThat(progress).isNotEmpty();
            assertThat(env.workspace().activeSessionCount()).isZero();
            // Workspace remains usable after cancellation.
            SqlExecutionService.ExecutionResult after = SqlExecutionService.execute(env.workspace(),
                    "SELECT 42 AS answer", null, null);
            assertThat(after.success()).isTrue();
            assertThat(after.results().get(0).fetchPage(FilterSet.empty(), List.of(), 0, 1)[0][0])
                    .isEqualTo(42);
            after.results().forEach(ResultSource::close);
        } finally {
            env.close();
        }
    }

    @Test
    void stopOnFirstErrorReportsStatementAndOffsetAndKeepsPriorCommits(@TempDir Path root) {
        Env env = env(root);
        try {
            String script = "CREATE TABLE t(id INT PRIMARY KEY, v VARCHAR(20)); "
                    + "INSERT INTO t VALUES (1, 'ok'); "
                    + "SELECT * FROM missing_table; "
                    + "INSERT INTO t VALUES (2, 'not-run')";
            SqlExecutionService.ExecutionResult result = SqlExecutionService.execute(env.workspace(), script, null, null);
            assertThat(result.success()).isFalse();
            assertThat(result.outcomes()).hasSize(3);
            assertThat(result.outcomes().get(2).kind()).isEqualTo(SqlExecutionService.OutcomeKind.ERROR);
            assertThat(result.outcomes().get(2).statementNumber()).isEqualTo(3);
            assertThat(result.outcomes().get(2).offset()).isEqualTo(script.indexOf("SELECT * FROM missing_table"));
            assertThat(result.errorMessage()).containsIgnoringCase("missing_table");
            assertThat(result.failedStatementNumber()).isEqualTo(3);
            assertThat(env.workspace().isDirty()).isTrue();
            long count = env.workspace().withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM \"PUBLIC\".\"T\"")) {
                    rs.next();
                    return rs.getLong(1);
                }
            });
            assertThat(count).isEqualTo(1);

            SqlExecutionService.ExecutionResult rejected = SqlExecutionService.execute(env.workspace(),
                    "BEGIN; INSERT INTO t VALUES (3, 'never')", null, null);
            assertThat(rejected.success()).isFalse();
            assertThat(rejected.outcomes()).hasSize(1);
            assertThat(rejected.outcomes().get(0).kind()).isEqualTo(SqlExecutionService.OutcomeKind.ERROR);
            assertThat(rejected.errorMessage()).contains("transaction control");
            assertThat(rejected.outcomes().get(0).offset()).isZero();
        } finally {
            env.close();
        }
    }

    @Test
    void sqlHistoryPersistsInSettingsDbCappedAndClearable(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            assertThat(SqlHistory.load(store)).isEmpty();
            for (int i = 0; i < 60; i++) {
                assertThat(SqlHistory.record(store, "SELECT " + i)).isTrue();
            }
            List<String> history = SqlHistory.load(store);
            assertThat(history).hasSize(SqlHistory.MAX_ENTRIES);
            assertThat(history.get(0)).isEqualTo("SELECT 59");
            assertThat(SqlHistory.record(store, "SELECT 'multi\nline'")).isTrue();
            assertThat(SqlHistory.load(store).get(0)).isEqualTo("SELECT 'multi\nline'");
            assertThat(SqlHistory.record(store, "SELECT 59")).isTrue();
            List<String> deduplicated = SqlHistory.load(store);
            assertThat(deduplicated).hasSize(SqlHistory.MAX_ENTRIES);
            assertThat(deduplicated.get(0)).isEqualTo("SELECT 59");
            assertThat(deduplicated).doesNotHaveDuplicates();
            String raw = store.get(SqlHistory.SCOPE, SqlHistory.OWNER, SqlHistory.KEY).orElse("");
            assertThat(raw).doesNotContain("PREPARE").startsWith("[");
            assertThat(SqlHistory.clear(store)).isTrue();
            assertThat(SqlHistory.load(store)).isEmpty();
        }
    }

    @Test
    void shutdownRecoveryReopensFileWorkspaceAndRetainsData(@TempDir Path root) throws Exception {
        Env env = env(root);
        try {
            SqlExecutionService.ExecutionResult setup = SqlExecutionService.execute(env.workspace(),
                    "CREATE TABLE keepme(id INT PRIMARY KEY, v VARCHAR(20)); INSERT INTO keepme VALUES (1, 'alive')",
                    null, null);
            assertThat(setup.success()).isTrue();
            env.workspace().promoteToFile();
            SqlExecutionService.ExecutionResult shutdown = SqlExecutionService.execute(env.workspace(), "SHUTDOWN", null, null);
            assertThat(shutdown.success()).as(shutdown.toString()).isTrue();
            assertThat(shutdown.recovery().reopenedAfterShutdown()).isTrue();
            assertThat(env.workspace().listTables()).contains(new TableRef("PUBLIC", "KEEPME"));
            long count = env.workspace().withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM \"PUBLIC\".\"KEEPME\"")) {
                    rs.next();
                    return rs.getLong(1);
                }
            });
            assertThat(count).isEqualTo(1);
            SqlExecutionService.ExecutionResult after = SqlExecutionService.execute(env.workspace(),
                    "SELECT v FROM keepme", null, null);
            assertThat(after.success()).isTrue();
            assertThat(after.results().get(0).fetchPage(FilterSet.empty(), List.of(), 0, 1)[0][0])
                    .isEqualTo("alive");
            after.results().forEach(ResultSource::close);
            assertThat(env.workspace().withConnection(MetadataSchema::hasAllTables)).isTrue();
        } finally {
            env.close();
        }
    }

    @Test
    void droppedMetadataIsRecreatedWithRememberedFileSnapshot(@TempDir Path root) throws Exception {
        Env env = env(root);
        try {
            env.workspace().applyFileSnapshot(Map.of(DisplayDefaults.KEY_NULL_DISPLAY, "(nil)"));
            SqlExecutionService.ExecutionResult create = SqlExecutionService.execute(env.workspace(),
                    "CREATE TABLE t(id INT PRIMARY KEY, v VARCHAR(10)); INSERT INTO t VALUES (1, 'x')", null, null);
            assertThat(create.success()).isTrue();
            long beforeGeneration = env.workspace().generation();
            SqlExecutionService.ExecutionResult dropped = SqlExecutionService.execute(env.workspace(),
                    "DROP ALL OBJECTS", null, null);
            assertThat(dropped.success()).isTrue();
            assertThat(dropped.recovery().metadataRecreated()).isTrue();
            assertThat(dropped.recovery().viewsLost()).isTrue();
            assertThat(env.workspace().generation()).isGreaterThan(beforeGeneration);
            assertThat(env.workspace().withConnection(MetadataSchema::hasAllTables)).isTrue();
            Map<String, String> snapshot = env.workspace().withConnection(MetadataSchema::readFileSettings);
            assertThat(snapshot.get(DisplayDefaults.KEY_NULL_DISPLAY)).isEqualTo("(nil)");
            SqlExecutionService.ExecutionResult after = SqlExecutionService.execute(env.workspace(),
                    "CREATE TABLE after_recovery(id INT); INSERT INTO after_recovery VALUES (5); "
                            + "SELECT id FROM after_recovery", null, null);
            assertThat(after.success()).isTrue();
            assertThat(after.results().get(0).fetchPage(FilterSet.empty(), List.of(), 0, 1)[0][0])
                    .isEqualTo(5);
            after.results().forEach(ResultSource::close);

            // Dropping one specific internal table (setting table) also triggers restore.
            SqlExecutionService.ExecutionResult droppedSetting = SqlExecutionService.execute(env.workspace(),
                    "DROP TABLE _jtabular_setting_", null, null);
            assertThat(droppedSetting.success()).isTrue();
            assertThat(droppedSetting.recovery().metadataRecreated()).isTrue();
            assertThat(env.workspace().withConnection(MetadataSchema::readFileSettings)
                    .get(DisplayDefaults.KEY_NULL_DISPLAY)).isEqualTo("(nil)");
        } finally {
            env.close();
        }
    }

    @Test
    void dropAllObjectsDeleteFilesRecreatesFileWorkspace(@TempDir Path root) throws Exception {
        Env env = env(root);
        try {
            SqlExecutionService.execute(env.workspace(),
                    "CREATE TABLE doomed(id INT PRIMARY KEY, v VARCHAR(10)); INSERT INTO doomed VALUES (1, 'x')",
                    null, null);
            env.workspace().promoteToFile();
            Path workspaceFile = env.workspace().workspaceFile();
            assertThat(workspaceFile).exists();
            SqlExecutionService.ExecutionResult result = SqlExecutionService.execute(env.workspace(),
                    "DROP ALL OBJECTS DELETE FILES", null, null);
            assertThat(result.success()).as(result.toString()).isTrue();
            assertThat(result.recovery().recreatedWorkspace()).as(result.recovery().toString()).isTrue();
            assertThat(result.recovery().metadataRecreated()).isTrue();
            assertThat(workspaceFile).exists();
            assertThat(env.workspace().withConnection(MetadataSchema::hasAllTables)).isTrue();
            SqlExecutionService.ExecutionResult after = SqlExecutionService.execute(env.workspace(),
                    "CREATE TABLE fresh(id INT); SELECT 1 AS ok", null, null);
            assertThat(after.success()).isTrue();
            assertThat(after.results().get(0).fetchPage(FilterSet.empty(), List.of(), 0, 1)[0][0]).isEqualTo(1);
            after.results().forEach(ResultSource::close);
        } finally {
            env.close();
        }
    }

    @Test
    void healthyStatementProbeClosesItsConnectionAndLeavesNoExtraSessions(@TempDir Path root) {
        Env env = env(root);
        try {
            SqlExecutionService.ExecutionResult result = SqlExecutionService.execute(env.workspace(),
                    "SELECT 1 AS x", null, null);
            assertThat(result.success()).isTrue();
            result.results().forEach(ResultSource::close);
            long sessions = env.workspace().withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS")) {
                    rs.next();
                    return rs.getLong(1);
                }
            });
            assertThat(sessions).isEqualTo(1);
        } finally {
            env.close();
        }
    }

    @Test
    void closedFileWorkspaceRecoveryDoesNotRecreateDeletedWorkspaceFiles(@TempDir Path root) throws Exception {
        Env env = env(root);
        try {
            env.workspace().promoteToFile();
            Path workspaceDir = env.workspace().workspaceDir();
            env.workspace().close();
            assertThat(workspaceDir).doesNotExist();
            SqlExecutionService.ExecutionResult result = SqlExecutionService.execute(env.workspace(),
                    "SELECT 1", null, null);
            assertThat(result.success()).isFalse();
            assertThat(result.recoveryFailed()).isTrue();
            assertThat(workspaceDir).doesNotExist();
        } finally {
            env.close();
        }
    }

    @Test
    void cancelledShutdownAfterMemoryPromotionFlagsPromotionAndRefreshesWorkspace(@TempDir Path root) {
        Env env = env(root);
        try {
            SqlExecutionService.ExecutionResult setup = SqlExecutionService.execute(env.workspace(),
                    "CREATE TABLE retainme(id INT PRIMARY KEY, v VARCHAR(20)); "
                            + "INSERT INTO retainme VALUES (1, 'kept')", null, null);
            assertThat(setup.success()).isTrue();
            SqlExecutionService.ExecutionResult cancelled = SqlExecutionService.execute(env.workspace(),
                    "SHUTDOWN", () -> !env.workspace().isMemory(), null);
            assertThat(cancelled.success()).isFalse();
            assertThat(cancelled.outcomes()).anyMatch(
                    o -> o.kind() == SqlExecutionService.OutcomeKind.CANCELLED);
            assertThat(cancelled.recovery().promotedToFile()).isTrue();
            assertThat(cancelled.recovery().changed()).isTrue();
            assertThat(env.workspace().isMemory()).isFalse();
            SqlExecutionService.ExecutionResult after = SqlExecutionService.execute(env.workspace(),
                    "SELECT v FROM retainme", null, null);
            assertThat(after.success()).isTrue();
            assertThat(after.results().get(0).fetchPage(FilterSet.empty(), List.of(), 0, 1)[0][0])
                    .isEqualTo("kept");
            after.results().forEach(ResultSource::close);
        } finally {
            env.close();
        }
    }

    @Test
    void quotedOrMalformedDropAllObjectsStatementsDoNotTriggerDestructiveRecovery(@TempDir Path root) {
        Env env = env(root);
        try {
            SqlExecutionService.ExecutionResult setup = SqlExecutionService.execute(env.workspace(),
                    "CREATE TABLE keepme(id INT PRIMARY KEY); INSERT INTO keepme VALUES (7); "
                            + "CREATE TABLE \"DROP ALL OBJECTS DELETE FILES\"(id INT)", null, null);
            assertThat(setup.success()).isTrue();
            SqlExecutionService.ExecutionResult dropQuoted = SqlExecutionService.execute(env.workspace(),
                    "DROP TABLE \"DROP ALL OBJECTS DELETE FILES\"", null, null);
            assertThat(dropQuoted.success()).isTrue();
            assertThat(dropQuoted.recovery().changed()).isFalse();
            SqlExecutionService.ExecutionResult malformed = SqlExecutionService.execute(env.workspace(),
                    "DROP ALL OBJECTS DELETE FILES NOW", null, null);
            assertThat(malformed.success()).isFalse();
            assertThat(malformed.recovery().changed()).isFalse();
            SqlExecutionService.ExecutionResult stillThere = SqlExecutionService.execute(env.workspace(),
                    "SELECT id FROM keepme", null, null);
            assertThat(stillThere.success()).isTrue();
            assertThat(stillThere.results().get(0).fetchPage(FilterSet.empty(), List.of(), 0, 1)[0][0])
                    .isEqualTo(7);
            stillThere.results().forEach(ResultSource::close);
        } finally {
            env.close();
        }
    }

    @Test
    void shutdownOnUnsavedMemoryProjectPromotesPreservesDataAndRetainsIt(@TempDir Path root) {
        Env env = env(root);
        try {
            assertThat(env.workspace().isMemory()).isTrue();
            SqlExecutionService.ExecutionResult setup = SqlExecutionService.execute(env.workspace(),
                    "CREATE TABLE memkeep(id INT PRIMARY KEY, v VARCHAR(20)); "
                            + "INSERT INTO memkeep VALUES (1, 'still-here')", null, null);
            assertThat(setup.success()).isTrue();
            SqlExecutionService.ExecutionResult shutdown = SqlExecutionService.execute(env.workspace(),
                    "SHUTDOWN", null, null);
            assertThat(shutdown.success()).isTrue();
            assertThat(shutdown.recovery().reopenedAfterShutdown()).isTrue();
            assertThat(shutdown.recovery().recreatedWorkspace()).isFalse();
            assertThat(env.workspace().isMemory()).isFalse();
            SqlExecutionService.ExecutionResult after = SqlExecutionService.execute(env.workspace(),
                    "SELECT v FROM memkeep", null, null);
            assertThat(after.success()).isTrue();
            assertThat(after.results().get(0).fetchPage(FilterSet.empty(), List.of(), 0, 1)[0][0])
                    .isEqualTo("still-here");
            after.results().forEach(ResultSource::close);
        } finally {
            env.close();
        }
    }

    @Test
    void explainAnalyzeOfDmlIsDataChangingButExplainSelectIsReadOnly(@TempDir Path root) {
        Env env = env(root);
        try {
            SqlExecutionService.ExecutionResult setup = SqlExecutionService.execute(env.workspace(),
                    "CREATE TABLE t(id INT PRIMARY KEY, v VARCHAR(20)); INSERT INTO t VALUES (1, 'before')",
                    null, null);
            assertThat(setup.success()).isTrue();
            long generationBefore = env.workspace().generation();
            SqlExecutionService.ExecutionResult explainUpdate = SqlExecutionService.execute(env.workspace(),
                    "EXPLAIN ANALYZE UPDATE t SET v = 'after' WHERE id = 1", null, null);
            assertThat(explainUpdate.success()).isTrue();
            assertThat(explainUpdate.outcomes().get(0).kind()).isEqualTo(SqlExecutionService.OutcomeKind.RESULT);
            assertThat(env.workspace().generation()).isGreaterThan(generationBefore);
            assertThat(env.workspace().isDirty()).isTrue();
            SqlExecutionService.ExecutionResult read = SqlExecutionService.execute(env.workspace(),
                    "SELECT v FROM t", null, null);
            assertThat(read.results().get(0).fetchPage(FilterSet.empty(), List.of(), 0, 1)[0][0])
                    .isEqualTo("after");
            read.results().forEach(ResultSource::close);

            assertThat(SqlExecutionService.isDataChanging("EXPLAIN ANALYZE UPDATE t SET v = 1",
                    SqlExecutionService.OutcomeKind.RESULT)).isTrue();
            assertThat(SqlExecutionService.isDataChanging("EXPLAIN ANALYZE SELECT 1",
                    SqlExecutionService.OutcomeKind.RESULT)).isFalse();
            assertThat(SqlExecutionService.isDataChanging("EXPLAIN SELECT 1",
                    SqlExecutionService.OutcomeKind.RESULT)).isFalse();
        } finally {
            env.close();
        }
        Env clean = env(root.resolve("clean"));
        try {
            assertThat(clean.workspace().isDirty()).isFalse();
            SqlExecutionService.ExecutionResult explainSelect = SqlExecutionService.execute(clean.workspace(),
                    "EXPLAIN ANALYZE SELECT 1", null, null);
            assertThat(explainSelect.success()).isTrue();
            assertThat(clean.workspace().isDirty()).isFalse();
            explainSelect.results().forEach(ResultSource::close);
        } finally {
            clean.close();
        }
    }

    @Test
    void cancelCanInterruptLongRunningStatementBeforeStreamingAndWorkspaceStaysUsable(@TempDir Path root) {
        Env env = env(root);
        try {
            long started = System.nanoTime();
            SqlExecutionService.ExecutionResult cancelled = SqlExecutionService.execute(env.workspace(),
                    "SELECT SUM(a.X * b.X) FROM SYSTEM_RANGE(1, 1000000) a CROSS JOIN SYSTEM_RANGE(1, 1000) b",
                    () -> System.nanoTime() - started > 150_000_000L, null);
            assertThat(System.nanoTime() - started).isLessThan(15_000_000_000L);
            assertThat(cancelled.success()).isFalse();
            assertThat(cancelled.outcomes()).anyMatch(o -> o.kind() == SqlExecutionService.OutcomeKind.CANCELLED);
            SqlExecutionService.ExecutionResult after = SqlExecutionService.execute(env.workspace(),
                    "SELECT 3 AS ok", null, null);
            assertThat(after.success()).isTrue();
            assertThat(after.results().get(0).fetchPage(FilterSet.empty(), List.of(), 0, 1)[0][0])
                    .isEqualTo(3);
            after.results().forEach(ResultSource::close);
        } finally {
            env.close();
        }
    }

    @Test
    void recoveryFailureIsFlaggedInResult(@TempDir Path root) {
        Env env = env(root);
        try {
            env.workspace().close();
            SqlExecutionService.ExecutionResult result = SqlExecutionService.execute(env.workspace(),
                    "SELECT 1", null, null);
            assertThat(result.success()).isFalse();
            assertThat(result.recoveryFailed()).isTrue();
            assertThat(result.errorMessage()).contains("recovery failed");
        } finally {
            env.close();
        }
    }

    @Test
    void resultControllerChunksIgnoreWorkspaceGenerationBumps(@TempDir Path root) throws Exception {
        Env env = env(root);
        try {
            SqlExecutionService.ExecutionResult result = SqlExecutionService.execute(env.workspace(),
                    "SELECT X AS num FROM SYSTEM_RANGE(1, 600)", null, null);
            ResultSource source = result.results().get(0);
            java.util.concurrent.atomic.AtomicInteger loaded = new java.util.concurrent.atomic.AtomicInteger();
            GridDataController controller = new GridDataController(env.workspace(), source.backend(),
                    new GridDataController.Listener() {
                        @Override
                        public void onRefreshStarted() {
                        }

                        @Override
                        public void onRefreshComplete() {
                        }

                        @Override
                        public void onChunkLoaded(int firstRow, int lastRow) {
                            loaded.incrementAndGet();
                        }

                        @Override
                        public void onError(String message) {
                        }
                    }, Runnable::run);
            controller.refreshAndAwait(FilterSet.empty(), List.of());
            assertThat(controller.isReady()).isTrue();
            env.workspace().withConnection(c -> {
                try (var st = c.createStatement()) {
                    st.execute("CREATE TABLE unrelated(id INT)");
                }
                return null;
            });
            env.workspace().markDirty();
            env.workspace().bumpGeneration();
            controller.ensureChunk(0);
            long deadline = System.currentTimeMillis() + 5000;
            while (loaded.get() == 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(5);
            }
            assertThat(loaded.get()).isGreaterThan(0);
            controller.close();
            source.close();
        } finally {
            env.close();
        }
    }

    @Test
    void runSelectionUsesOnlySelectedTextEvenWhenWhitespaceOnly() {
        assertThat(SqlConsolePanel.textForRunSelection("   \n\t ", "DROP TABLE t"))
                .isEqualTo("   \n\t ");
        assertThat(SqlConsolePanel.textForRunSelection(null, "SELECT 1")).isEqualTo("SELECT 1");
        assertThat(SqlConsolePanel.textForRunSelection("", "SELECT 2")).isEmpty();
    }

    @Test
    void statusFormattingIncludesCountsErrorsAndTiming() {
        SqlExecutionService.StatementOutcome ok = new SqlExecutionService.StatementOutcome(1, 0, "UPDATE t",
                SqlExecutionService.OutcomeKind.UPDATE, 3, null, 0, 5, null);
        SqlExecutionService.StatementOutcome err = new SqlExecutionService.StatementOutcome(2, 12, "BAD",
                SqlExecutionService.OutcomeKind.ERROR, -1, null, 0, 2, "syntax error");
        SqlExecutionService.ExecutionResult failed = new SqlExecutionService.ExecutionResult(
                List.of(ok, err), 7, Workspace.SqlRecovery.NONE, false, "syntax error", 2, 12);
        assertThat(SqlConsolePanel.formatStatus(failed)).contains("syntax error").contains("7 ms")
                .contains("statement 2").contains("offset 12");
        assertThat(SqlConsolePanel.formatDetailedStatus(failed)).contains("Statement 1").contains("3 row(s)")
                .contains("Statement 2").contains("syntax error");
        SqlExecutionService.ExecutionResult empty = new SqlExecutionService.ExecutionResult(
                List.of(), 1, Workspace.SqlRecovery.NONE, true, null, 0, 0);
        assertThat(SqlConsolePanel.formatStatus(empty)).contains("No SQL statements");
    }
}
