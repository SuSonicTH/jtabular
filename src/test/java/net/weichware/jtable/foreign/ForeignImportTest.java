package net.weichware.jtable.foreign;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.ConnectionProfile;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.security.DriverCatalog;
import net.weichware.jtable.security.DriverDownloadManager;
import net.weichware.jtable.security.JdbcConnectionFactory;
import net.weichware.jtable.storage.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Types;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ForeignImportTest {

    private record Fixture(ConfigLocator locator, SettingsStore store, Workspace workspace,
                           JdbcConnectionFactory factory, String foreignUrl, ConnectionProfile profile) {
    }

    private static Fixture fixture(java.nio.file.Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        Workspace workspace = Workspace.createInMemory(locator, store);
        DriverDownloadManager downloads = new DriverDownloadManager(store, locator);
        JdbcConnectionFactory factory = new JdbcConnectionFactory(store, downloads);
        String foreignUrl = "jdbc:h2:mem:foreign_" + java.util.UUID.randomUUID().toString().replace('-', '_')
                + ";DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE";
        ConnectionProfile profile = new ConnectionProfile("p1", "Foreign H2", "h2", "", "", "", foreignUrl,
                "sa", false, null);
        try (Connection c = DriverManager.getConnection(foreignUrl, "sa", "");
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE people(id INTEGER PRIMARY KEY, name VARCHAR(50), active BOOLEAN, "
                    + "born DATE, salary DECIMAL(10,2), note CLOB, photo BLOB, created TIMESTAMP)");
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO people VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
                ps.setInt(1, 1);
                ps.setString(2, "Ada");
                ps.setBoolean(3, true);
                ps.setObject(4, java.time.LocalDate.of(1990, 1, 2));
                ps.setBigDecimal(5, new java.math.BigDecimal("1234.50"));
                ps.setString(6, "long note");
                ps.setBytes(7, new byte[]{1, 2, 3});
                ps.setObject(8, java.time.LocalDateTime.of(2024, 1, 2, 3, 4, 5));
                ps.executeUpdate();
                ps.setInt(1, 2);
                ps.setString(2, null);
                ps.setNull(3, Types.BOOLEAN);
                ps.setNull(4, Types.DATE);
                ps.setNull(5, Types.DECIMAL);
                ps.setNull(6, Types.CLOB);
                ps.setNull(7, Types.BLOB);
                ps.setNull(8, Types.TIMESTAMP);
                ps.executeUpdate();
            }
            st.execute("CREATE TABLE numbers(id BIGINT, code CHAR(5), ratio DOUBLE, mixed VARCHAR(20))");
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO numbers VALUES (?, ?, ?, ?)")) {
                for (int i = 1; i <= 6000; i++) {
                    ps.setLong(1, i);
                    ps.setString(2, "C" + (i % 100));
                    ps.setDouble(3, i / 10.0);
                    ps.setString(4, "v" + i);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            st.execute("CREATE TABLE long_t(v VARCHAR(10000))");
            st.execute("INSERT INTO long_t VALUES ('" + "x".repeat(900) + "')");
            st.execute("CREATE TABLE fail_t(id INT, v VARCHAR(20))");
            st.execute("INSERT INTO fail_t VALUES (1, 'ok')");
            st.execute("INSERT INTO fail_t VALUES (2, 'too-long-value')");
        }
        return new Fixture(locator, store, workspace, factory, foreignUrl, profile);
    }

    @Test
    void typeMapperCoversJdbcTypesLossWarningsAndOverrides() {
        assertThat(JdbcTypeMapper.map(Types.TINYINT, "TINYINT", 3, 0).h2Type()).isEqualTo("SMALLINT");
        assertThat(JdbcTypeMapper.map(Types.TINYINT, "TINYINT", 3, 0).lossy()).isTrue();
        assertThat(JdbcTypeMapper.map(Types.INTEGER, "INTEGER", 10, 0).h2Type()).isEqualTo("INTEGER");
        assertThat(JdbcTypeMapper.map(Types.BIGINT, "BIGINT", 19, 0).h2Type()).isEqualTo("BIGINT");
        assertThat(JdbcTypeMapper.map(Types.DECIMAL, "DECIMAL", 12, 3).h2Type()).isEqualTo("DECIMAL(12,3)");
        assertThat(JdbcTypeMapper.map(Types.DECIMAL, "DECIMAL", 200000, 3).h2Type())
                .isEqualTo("DECIMAL(100000,3)");
        assertThat(JdbcTypeMapper.map(Types.DECIMAL, "DECIMAL", 200000, 3).lossy()).isTrue();
        assertThat(JdbcTypeMapper.map(Types.DOUBLE, "DOUBLE PRECISION", 0, 0).h2Type())
                .isEqualTo("DOUBLE PRECISION");
        assertThat(JdbcTypeMapper.map(Types.BOOLEAN, "BOOLEAN", 1, 0).category()).isEqualTo(DataCategory.BOOLEAN);
        assertThat(JdbcTypeMapper.map(Types.VARCHAR, "VARCHAR", 50, 0).h2Type()).isEqualTo("VARCHAR(50)");
        assertThat(JdbcTypeMapper.map(Types.VARCHAR, "VARCHAR", 1_000_000, 0).h2Type()).isEqualTo("CLOB");
        assertThat(JdbcTypeMapper.map(Types.CLOB, "CLOB", 0, 0).h2Type()).isEqualTo("CLOB");
        assertThat(JdbcTypeMapper.map(Types.DATE, "DATE", 0, 0).h2Type()).isEqualTo("DATE");
        assertThat(JdbcTypeMapper.map(Types.TIME, "TIME", 0, 0).h2Type()).isEqualTo("TIME");
        assertThat(JdbcTypeMapper.map(Types.TIMESTAMP, "TIMESTAMP", 0, 0).h2Type()).isEqualTo("TIMESTAMP");
        assertThat(JdbcTypeMapper.map(Types.TIMESTAMP_WITH_TIMEZONE, "TIMESTAMP WITH TIME ZONE", 0, 0).h2Type())
                .isEqualTo("TIMESTAMP WITH TIME ZONE");
        assertThat(JdbcTypeMapper.map(Types.BLOB, "BLOB", 0, 0).h2Type()).isEqualTo("BLOB");
        assertThat(JdbcTypeMapper.map(Types.VARBINARY, "VARBINARY", 16, 0).h2Type()).isEqualTo("VARBINARY(16)");
        assertThat(JdbcTypeMapper.map(Types.BIT, "BIT", 1, 0).h2Type()).isEqualTo("BOOLEAN");
        JdbcTypeMapper.Mapping bit8 = JdbcTypeMapper.map(Types.BIT, "BIT", 8, 0);
        assertThat(bit8.h2Type()).isEqualTo("VARBINARY");
        assertThat(bit8.lossy()).isTrue();
        JdbcTypeMapper.Mapping fallback = JdbcTypeMapper.map(Types.OTHER, "GEOMETRY", 0, 0);
        assertThat(fallback.h2Type()).isEqualTo("VARCHAR");
        assertThat(fallback.lossy()).isTrue();
        assertThat(fallback.warning()).contains("GEOMETRY");

        assertThat(JdbcTypeMapper.parseH2Type("DECIMAL(8,2)").sql()).isEqualTo("DECIMAL(8,2)");
        assertThat(JdbcTypeMapper.parseH2Type("timestamp with time zone").sql())
                .isEqualTo("TIMESTAMP WITH TIME ZONE");
        assertThatThrownBy(() -> JdbcTypeMapper.parseH2Type("DECIMAL(5,6)"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> JdbcTypeMapper.parseH2Type("DROP TABLE x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> JdbcTypeMapper.parseH2Type("VARCHAR(0)"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("length");
    }

    @Test
    void metadataBrowserListsSchemasTablesColumnsAndPreview(@TempDir java.nio.file.Path root) throws Exception {
        Fixture fx = fixture(root);
        try {
            try (Connection foreign = fx.factory().connect(fx.profile(), null)) {
                List<String> schemas = ForeignMetadataBrowser.listSchemas(foreign);
                assertThat(schemas).contains("PUBLIC").doesNotContain("INFORMATION_SCHEMA");
                List<ForeignMetadataBrowser.ForeignTableInfo> tables =
                        ForeignMetadataBrowser.listTables(foreign, "PUBLIC");
                assertThat(tables).extracting(ForeignMetadataBrowser.ForeignTableInfo::table)
                        .contains("PEOPLE", "NUMBERS", "FAIL_T");
                List<ForeignMetadataBrowser.ForeignColumnInfo> columns =
                        ForeignMetadataBrowser.listColumns(foreign, "PUBLIC", "PEOPLE");
                assertThat(columns).extracting(ForeignMetadataBrowser.ForeignColumnInfo::name)
                        .containsExactly("ID", "NAME", "ACTIVE", "BORN", "SALARY", "NOTE", "PHOTO", "CREATED");
                assertThat(columns).extracting(ForeignMetadataBrowser.ForeignColumnInfo::targetType)
                        .containsExactly("INTEGER", "VARCHAR(50)", "BOOLEAN", "DATE", "DECIMAL(10,2)", "CLOB",
                                "BLOB", "TIMESTAMP");
                assertThat(columns.get(0).nullable()).isFalse();
                assertThat(columns.get(1).nullable()).isTrue();
                ForeignMetadataBrowser.PreviewData preview =
                        ForeignMetadataBrowser.preview(foreign, "PUBLIC", "PEOPLE", 10);
                assertThat(preview.columns()).hasSize(8);
                assertThat(preview.rows()).hasSize(2);
                assertThat(preview.rows().get(0)[1]).isEqualTo("Ada");
                assertThat(preview.rows().get(0)[6]).isEqualTo("[BLOB 3 bytes]");
                assertThat(preview.rows().get(1)[1]).isNull();
                ForeignMetadataBrowser.PreviewData longPreview =
                        ForeignMetadataBrowser.preview(foreign, "PUBLIC", "LONG_T", 10);
                assertThat(String.valueOf(longPreview.rows().get(0)[0])).hasSizeLessThanOrEqualTo(501)
                        .endsWith("…");
            }
        } finally {
            fx.workspace().close();
            fx.store().close();
        }
    }

    @Test
    void importsTablesWithTypesLobsProgressBatchesAndRollbackOnFailureOrCancel(@TempDir java.nio.file.Path root)
            throws Exception {
        Fixture fx = fixture(root);
        try {
            // Invalid configurations reject before touching the workspace.
            assertThatThrownBy(() -> ForeignImportService.validateConfig(new ForeignImportConfig(List.of()),
                    fx.workspace())).isInstanceOf(ForeignImportService.ForeignImportException.class);
            ForeignImportConfig.ForeignColumnSpec col = new ForeignImportConfig.ForeignColumnSpec("ID", "ID",
                    "INTEGER");
            assertThatThrownBy(() -> ForeignImportService.validateConfig(new ForeignImportConfig(List.of(
                    new ForeignImportConfig.ForeignTableSpec("PUBLIC", "PEOPLE", "_jtabular_x", List.of(col)))),
                    fx.workspace())).hasMessageContaining("reserved");

            ForeignImportConfig peopleConfig = new ForeignImportConfig(List.of(
                    new ForeignImportConfig.ForeignTableSpec("PUBLIC", "PEOPLE", "PEOPLE_COPY", List.of(
                            new ForeignImportConfig.ForeignColumnSpec("ID", "ID", "INTEGER"),
                            new ForeignImportConfig.ForeignColumnSpec("NAME", "NAME", "VARCHAR(50)"),
                            new ForeignImportConfig.ForeignColumnSpec("ACTIVE", "ACTIVE", "BOOLEAN"),
                            new ForeignImportConfig.ForeignColumnSpec("BORN", "BORN", "DATE"),
                            new ForeignImportConfig.ForeignColumnSpec("SALARY", "SALARY", "DECIMAL(10,2)"),
                            new ForeignImportConfig.ForeignColumnSpec("NOTE", "NOTE", "CLOB"),
                            new ForeignImportConfig.ForeignColumnSpec("PHOTO", "PHOTO", "BLOB"),
                            new ForeignImportConfig.ForeignColumnSpec("CREATED", "CREATED", "TIMESTAMP"))),
                    new ForeignImportConfig.ForeignTableSpec("PUBLIC", "NUMBERS", "NUMBERS_COPY", List.of(
                            new ForeignImportConfig.ForeignColumnSpec("ID", "ID", "BIGINT"),
                            new ForeignImportConfig.ForeignColumnSpec("CODE", "CODE", "VARCHAR(10)"),
                            new ForeignImportConfig.ForeignColumnSpec("RATIO", "RATIO", "DOUBLE PRECISION"),
                            new ForeignImportConfig.ForeignColumnSpec("MIXED", "MIXED", "VARCHAR(20)")))));
            AtomicInteger progressCalls = new AtomicInteger();
            long[] lastProgress = {0};
            ForeignImportService.ImportResult result = ForeignImportService.importTables(fx.workspace(),
                    fx.factory(), fx.profile(), null, peopleConfig, (total, table) -> {
                        progressCalls.incrementAndGet();
                        lastProgress[0] = total;
                    }, () -> false);
            assertThat(result.success()).isTrue();
            assertThat(result.totalRows()).isEqualTo(6002);
            assertThat(result.tables()).hasSize(2).allMatch(ForeignImportService.TableResult::success);
            assertThat(progressCalls.get()).isGreaterThan(1);
            assertThat(lastProgress[0]).isEqualTo(6002);
            assertThat(fx.workspace().isDirty()).isTrue();
            assertThat(fx.workspace().isMemory()).isFalse();
            fx.workspace().withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT id, name, active, born, salary, note, photo, created "
                             + "FROM people_copy ORDER BY id")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isEqualTo(1);
                    assertThat(rs.getString(2)).isEqualTo("Ada");
                    assertThat(rs.getBoolean(3)).isTrue();
                    assertThat(rs.getObject(4, java.time.LocalDate.class))
                            .isEqualTo(java.time.LocalDate.of(1990, 1, 2));
                    assertThat(rs.getBigDecimal(5)).isEqualByComparingTo("1234.50");
                    assertThat(rs.getString(6)).isEqualTo("long note");
                    assertThat(rs.getBytes(7)).containsExactly(1, 2, 3);
                    assertThat(rs.getObject(8, java.time.LocalDateTime.class))
                            .isEqualTo(java.time.LocalDateTime.of(2024, 1, 2, 3, 4, 5));
                    rs.next();
                    assertThat(rs.getObject(2)).isNull();
                    assertThat(rs.getObject(3)).isNull();
                    assertThat(rs.getObject(7)).isNull();
                }
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM numbers_copy")) {
                    rs.next();
                    assertThat(rs.getLong(1)).isEqualTo(6000);
                }
                return null;
            });

            // Conversion failure rolls back/drops the failed table and leaves existing data intact.
            ForeignImportConfig failing = new ForeignImportConfig(List.of(
                    new ForeignImportConfig.ForeignTableSpec("PUBLIC", "FAIL_T", "FAIL_COPY", List.of(
                            new ForeignImportConfig.ForeignColumnSpec("ID", "ID", "INTEGER"),
                            new ForeignImportConfig.ForeignColumnSpec("V", "V", "VARCHAR(5)")))));
            ForeignImportService.ImportResult failed = ForeignImportService.importTables(fx.workspace(),
                    fx.factory(), fx.profile(), null, failing, null, () -> false);
            assertThat(failed.success()).isFalse();
            assertThat(failed.errorMessage()).contains("Row 2").contains("too-long-value");
            assertThat(fx.workspace().listTables()).extracting(TableRef::name)
                    .contains("PEOPLE_COPY", "NUMBERS_COPY").doesNotContain("FAIL_COPY");

            // Cancellation rolls back/drops the current table.
            ForeignImportConfig cancelConfig = new ForeignImportConfig(List.of(
                    new ForeignImportConfig.ForeignTableSpec("PUBLIC", "NUMBERS", "NUMBERS_CANCEL", List.of(
                            new ForeignImportConfig.ForeignColumnSpec("ID", "ID", "BIGINT"),
                            new ForeignImportConfig.ForeignColumnSpec("CODE", "CODE", "VARCHAR(10)")))));
            AtomicInteger checks = new AtomicInteger();
            ForeignImportService.ImportResult cancelled = ForeignImportService.importTables(fx.workspace(),
                    fx.factory(), fx.profile(), null, cancelConfig, null, () -> checks.incrementAndGet() > 2);
            assertThat(cancelled.success()).isFalse();
            assertThat(cancelled.cancelled()).isTrue();
            assertThat(fx.workspace().listTables()).extracting(TableRef::name).doesNotContain("NUMBERS_CANCEL");

            // Existing target validation rejects duplicate names before connecting/importing.
            assertThatThrownBy(() -> ForeignImportService.validateConfig(peopleConfig, fx.workspace()))
                    .isInstanceOf(ForeignImportService.ForeignImportException.class)
                    .hasMessageContaining("already exists");
            ForeignImportConfig caseDuplicateTables = new ForeignImportConfig(List.of(
                    new ForeignImportConfig.ForeignTableSpec("PUBLIC", "PEOPLE", "CopyTarget", List.of(
                            new ForeignImportConfig.ForeignColumnSpec("ID", "ID", "INTEGER"))),
                    new ForeignImportConfig.ForeignTableSpec("PUBLIC", "NUMBERS", "copytarget", List.of(
                            new ForeignImportConfig.ForeignColumnSpec("ID", "ID", "BIGINT")))));
            assertThatThrownBy(() -> ForeignImportService.validateConfig(caseDuplicateTables, fx.workspace()))
                    .isInstanceOf(ForeignImportService.ForeignImportException.class)
                    .hasMessageContaining("Duplicate target table name");
            ForeignImportConfig caseDuplicateColumns = new ForeignImportConfig(List.of(
                    new ForeignImportConfig.ForeignTableSpec("PUBLIC", "PEOPLE", "CopyColumns", List.of(
                            new ForeignImportConfig.ForeignColumnSpec("ID", "Id", "INTEGER"),
                            new ForeignImportConfig.ForeignColumnSpec("NAME", "ID", "VARCHAR(50)")))));
            assertThatThrownBy(() -> ForeignImportService.validateConfig(caseDuplicateColumns, fx.workspace()))
                    .isInstanceOf(ForeignImportService.ForeignImportException.class)
                    .hasMessageContaining("Duplicate target column name");
        } finally {
            fx.workspace().close();
            fx.store().close();
        }
    }

    @Test
    void cancellationBeforeAnyTableKeepsCleanStateAndBlockedQueryCancels(@TempDir java.nio.file.Path root)
            throws Exception {
        Fixture fx = fixture(root);
        try {
            ForeignImportConfig config = new ForeignImportConfig(List.of(
                    new ForeignImportConfig.ForeignTableSpec("PUBLIC", "PEOPLE", "CANCEL_NONE", List.of(
                            new ForeignImportConfig.ForeignColumnSpec("ID", "ID", "INTEGER")))));
            ForeignImportService.ImportResult early = ForeignImportService.importTables(fx.workspace(),
                    fx.factory(), fx.profile(), null, config, null, () -> true);
            assertThat(early.success()).isFalse();
            assertThat(early.cancelled()).isTrue();
            assertThat(early.partialState()).isFalse();
            assertThat(fx.workspace().isDirty()).isFalse();
            assertThat(fx.workspace().listTables()).extracting(TableRef::name).doesNotContain("CANCEL_NONE");

            // Blocked initial executeQuery is cancelled by the statement watcher.
            try (Connection c = DriverManager.getConnection(fx.foreignUrl(), "sa", "");
                 Statement st = c.createStatement()) {
                st.execute("CREATE VIEW slow_view AS SELECT COUNT(*) AS c FROM "
                        + "SYSTEM_RANGE(1, 1000000) a, SYSTEM_RANGE(1, 1000000) b");
            }
            ForeignImportConfig slowConfig = new ForeignImportConfig(List.of(
                    new ForeignImportConfig.ForeignTableSpec("PUBLIC", "SLOW_VIEW", "SLOW_COPY", List.of(
                            new ForeignImportConfig.ForeignColumnSpec("C", "C", "BIGINT")))));
            AtomicBoolean cancel = new AtomicBoolean(false);
            ForeignImportService.ImportResult[] holder = new ForeignImportService.ImportResult[1];
            Thread worker = new Thread(() -> holder[0] = ForeignImportService.importTables(fx.workspace(),
                    fx.factory(), fx.profile(), null, slowConfig, null, cancel::get), "jt-foreign-cancel-test");
            long started = System.nanoTime();
            worker.start();
            Thread.sleep(200);
            cancel.set(true);
            worker.join(10_000);
            long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
            assertThat(worker.isAlive()).isFalse();
            assertThat(holder[0]).isNotNull();
            assertThat(holder[0].cancelled()).isTrue();
            assertThat(holder[0].partialState()).isFalse();
            assertThat(elapsedMs).isLessThan(8_000L);
            assertThat(fx.workspace().listTables()).extracting(TableRef::name).doesNotContain("SLOW_COPY");
        } finally {
            fx.workspace().close();
            fx.store().close();
        }
    }

    @Test
    void multipleTableImportReportsPartialStateOnSecondTableFailure(@TempDir java.nio.file.Path root) throws Exception {
        Fixture fx = fixture(root);
        try {
            ForeignImportConfig config = new ForeignImportConfig(List.of(
                    new ForeignImportConfig.ForeignTableSpec("PUBLIC", "PEOPLE", "GOOD_FIRST", List.of(
                            new ForeignImportConfig.ForeignColumnSpec("ID", "ID", "INTEGER"),
                            new ForeignImportConfig.ForeignColumnSpec("NAME", "NAME", "VARCHAR(50)"))),
                    new ForeignImportConfig.ForeignTableSpec("PUBLIC", "FAIL_T", "BAD_SECOND", List.of(
                            new ForeignImportConfig.ForeignColumnSpec("ID", "ID", "INTEGER"),
                            new ForeignImportConfig.ForeignColumnSpec("V", "V", "VARCHAR(5)")))));
            ForeignImportService.ImportResult result = ForeignImportService.importTables(fx.workspace(),
                    fx.factory(), fx.profile(), null, config, null, () -> false);
            assertThat(result.success()).isFalse();
            assertThat(result.partialState()).as(result.toString()).isTrue();
            assertThat(result.tables()).hasSize(2);
            assertThat(result.tables().get(0).success()).isTrue();
            assertThat(result.tables().get(1).success()).isFalse();
            assertThat(fx.workspace().listTables()).extracting(TableRef::name)
                    .contains("GOOD_FIRST").doesNotContain("BAD_SECOND");
            assertThat(fx.workspace().isDirty()).isTrue();
        } finally {
            fx.workspace().close();
            fx.store().close();
        }
    }

    @Test
    void appContextForeignImportRestoresLifecycleStateAndMarksDirty(@TempDir java.nio.file.Path root) throws Exception {
        Fixture fx = fixture(root);
        net.weichware.jtable.app.AppContext context = net.weichware.jtable.app.AppContext.start(fx.locator());
        try {
            ConnectionProfile saved = context.connectionProfiles().save(fx.profile());
            ForeignImportConfig config = new ForeignImportConfig(List.of(
                    new ForeignImportConfig.ForeignTableSpec("PUBLIC", "PEOPLE", "CTX_PEOPLE", List.of(
                            new ForeignImportConfig.ForeignColumnSpec("ID", "ID", "INTEGER"),
                            new ForeignImportConfig.ForeignColumnSpec("NAME", "NAME", "VARCHAR(50)")))));
            java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.atomic.AtomicReference<ForeignImportService.ImportResult> result =
                    new java.util.concurrent.atomic.AtomicReference<>();
            java.util.concurrent.atomic.AtomicReference<String> error =
                    new java.util.concurrent.atomic.AtomicReference<>();
            java.util.concurrent.atomic.AtomicBoolean progressOffEdt = new java.util.concurrent.atomic.AtomicBoolean();
            java.util.concurrent.atomic.AtomicInteger progressCalls = new java.util.concurrent.atomic.AtomicInteger();
            context.importForeignAsync(saved, null, config, () -> false, total -> {
                progressCalls.incrementAndGet();
                if (!javax.swing.SwingUtilities.isEventDispatchThread()) {
                    progressOffEdt.set(true);
                }
            }, r -> {
                result.set(r);
                done.countDown();
            }, e -> {
                error.set(e);
                done.countDown();
            });
            assertThat(done.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            org.junit.jupiter.api.Assertions.assertNull(error.get());
            assertThat(result.get()).isNotNull();
            assertThat(result.get().success()).isTrue();
            assertThat(result.get().totalRows()).isEqualTo(2);
            org.junit.jupiter.api.Assertions.assertFalse(context.isLifecycleBusy());
            assertThat(context.workspace().isDirty()).isTrue();
            assertThat(context.workspace().listTables()).extracting(TableRef::name).contains("CTX_PEOPLE");
            assertThat(progressCalls.get()).isGreaterThan(0);
            org.junit.jupiter.api.Assertions.assertFalse(progressOffEdt.get());
        } finally {
            context.jdbcConnections().close();
            context.workspace().close();
            context.settingsStore().close();
            fx.store().close();
        }
    }

    @Test
    void configValidationRejectsDuplicateColumnsAndInvalidTypes(@TempDir java.nio.file.Path root) throws Exception {
        Fixture fx = fixture(root);
        try {
            ForeignImportConfig dupCols = new ForeignImportConfig(List.of(
                    new ForeignImportConfig.ForeignTableSpec("PUBLIC", "PEOPLE", "T1", List.of(
                            new ForeignImportConfig.ForeignColumnSpec("ID", "X", "INTEGER"),
                            new ForeignImportConfig.ForeignColumnSpec("NAME", "X", "VARCHAR")))));
            assertThatThrownBy(() -> ForeignImportService.validateConfig(dupCols, fx.workspace()))
                    .hasMessageContaining("Duplicate target column");
            ForeignImportConfig badType = new ForeignImportConfig(List.of(
                    new ForeignImportConfig.ForeignTableSpec("PUBLIC", "PEOPLE", "T1", List.of(
                            new ForeignImportConfig.ForeignColumnSpec("ID", "X", "NOT A TYPE")))));
            assertThatThrownBy(() -> ForeignImportService.validateConfig(badType, fx.workspace()))
                    .hasMessageContaining("Unsupported target H2 type");
            ForeignImportConfig dupTables = new ForeignImportConfig(List.of(
                    new ForeignImportConfig.ForeignTableSpec("PUBLIC", "PEOPLE", "T1", List.of(
                            new ForeignImportConfig.ForeignColumnSpec("ID", "X", "INTEGER"))),
                    new ForeignImportConfig.ForeignTableSpec("PUBLIC", "NUMBERS", "T1", List.of(
                            new ForeignImportConfig.ForeignColumnSpec("ID", "X", "BIGINT")))));
            assertThatThrownBy(() -> ForeignImportService.validateConfig(dupTables, fx.workspace()))
                    .hasMessageContaining("Duplicate target table");
            // Early validation failure still clears the password array.
            char[] earlyPassword = "early-secret".toCharArray();
            assertThatThrownBy(() -> ForeignImportService.importTables(fx.workspace(), fx.factory(),
                    fx.profile(), earlyPassword, dupTables, null, () -> false))
                    .isInstanceOf(ForeignImportService.ForeignImportException.class);
            assertThat(earlyPassword).containsOnly('\0');
            // Type override parsing rejects extra parameters and preserves JSON.
            assertThatThrownBy(() -> JdbcTypeMapper.parseH2Type("INTEGER(5)")).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> JdbcTypeMapper.parseH2Type("VARCHAR(10,2)")).isInstanceOf(IllegalArgumentException.class);
            assertThat(JdbcTypeMapper.parseH2Type("JSON").sql()).isEqualTo("JSON");
            // Timezone and overflow conversion cases.
            Object tz = ForeignImportService.ForeignValueConverter.convert(
                    java.time.LocalDateTime.of(2024, 1, 2, 3, 4, 5), "TIMESTAMP WITH TIME ZONE");
            assertThat(tz).isInstanceOf(java.time.OffsetDateTime.class);
            Object ttz = ForeignImportService.ForeignValueConverter.convert(
                    java.sql.Time.valueOf("12:34:56"), "TIME WITH TIME ZONE");
            assertThat(ttz).isInstanceOf(java.time.LocalTime.class);
            assertThatThrownBy(() -> ForeignImportService.ForeignValueConverter.convert(40000, "SMALLINT"))
                    .hasMessageContaining("out of range");
            assertThatThrownBy(() -> ForeignImportService.ForeignValueConverter.convert(
                    new java.math.BigDecimal("1.234"), "DECIMAL(5,2)")).hasMessageContaining("fractional");
            assertThat(DriverCatalog.find("h2")).isPresent();
        } finally {
            fx.workspace().close();
            fx.store().close();
        }
    }
}
