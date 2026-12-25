package net.weichware.jtable.m0;

import net.weichware.jtable.storage.H2Urls;
import net.weichware.jtable.storage.SqlIdentifiers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** M0 checklist item 4: in-memory workspace survival and SCRIPT/RUNSCRIPT promotion. */
class MemoryPromotionProbeTest {

    private static final String TABLE = "weird ü table";

    @Test
    void memoryWorkspaceSurvivesShortLivedConnectionsAndPromotesToFile(@TempDir Path tempDir) throws Exception {
        String memName = "promo_" + UUID.randomUUID().toString().replace("-", "");
        String memUrl = H2Urls.memoryUrl(memName);
        seedMemoryWorkspace(memUrl, 100_000);

        Path workspaceDir = tempDir.resolve("ws-promoted");
        Path dump = tempDir.resolve("dump.sql");
        long scriptStart = System.nanoTime();
        try (Connection mem = DriverManager.getConnection(memUrl, "sa", "");
             Statement st = mem.createStatement()) {
            st.execute("SCRIPT TO " + M0Reports.sqlString(dump.toString()));
        }
        long scriptMs = (System.nanoTime() - scriptStart) / 1_000_000;
        long dumpSize = Files.size(dump);
        assertThat(dumpSize).isGreaterThan(0);

        Files.createDirectories(workspaceDir);
        Path workspaceFile = workspaceDir.resolve("workspace.mv.db");
        try (Connection file = DriverManager.getConnection(H2Urls.fileUrl(workspaceFile, false), "sa", "");
             Statement st = file.createStatement()) {
            st.execute("RUNSCRIPT FROM " + M0Reports.sqlString(dump.toString()));
        }

        validatePromotedFile(workspaceFile, 100_000);
        // Only after validation succeeds is the in-memory DB shut down.
        try (Connection mem = DriverManager.getConnection(memUrl, "sa", "");
             Statement st = mem.createStatement()) {
            st.execute("SHUTDOWN");
        }
        // SHUTDOWN destroys the mem DB even with DB_CLOSE_DELAY=-1: the next connection sees an empty DB.
        assertThatThrownBy(() -> {
            try (Connection mem = DriverManager.getConnection(memUrl, "sa", "");
                 Statement st = mem.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + SqlIdentifiers.quote(TABLE))) {
                rs.next();
            }
        }).isInstanceOf(SQLException.class).hasMessageContaining("not found");
        Files.deleteIfExists(dump);

        validatePromotedFile(workspaceFile, 100_000);

        M0Reports.write("memory-promotion.txt", """
                memory promotion: rows=100000, script+file+validate OK
                script duration ms=%d
                dump size bytes=%d (deleted after success)
                promoted file size bytes=%d
                """.formatted(scriptMs, dumpSize, Files.size(workspaceFile)));
    }

    @Test
    void memoryWorkspaceSurvivesConnectionsWithExpectedSpecialValues(@TempDir Path tempDir) throws Exception {
        String memUrl = H2Urls.memoryUrl("promo_persist_" + UUID.randomUUID().toString().replace("-", ""));
        try (Connection c = DriverManager.getConnection(memUrl, "sa", "");
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE t(a INT, b VARCHAR)");
            st.execute("INSERT INTO t VALUES (1, 'ü表')");
        }
        // Fresh connection: DB_CLOSE_DELAY=-1 keeps the in-memory database alive.
        try (Connection c = DriverManager.getConnection(memUrl, "sa", "");
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT a, b FROM t")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getInt(1)).isEqualTo(1);
            assertThat(rs.getString(2)).isEqualTo("ü表");
        }
    }

    @Test
    void promotionFailureLeavesMemoryWorkspaceUsable(@TempDir Path tempDir) throws Exception {
        String memName = "promo_fail_" + UUID.randomUUID().toString().replace("-", "");
        String memUrl = H2Urls.memoryUrl(memName);
        seedMemoryWorkspace(memUrl, 2_000);

        // A regular file blocks creating the workspace directory, forcing promotion to fail.
        Path blocker = tempDir.resolve("blocker");
        Files.writeString(blocker, "not a directory");
        Path badWorkspaceDir = blocker.resolve("ws");
        Path dump = tempDir.resolve("dump-fail.sql");
        assertThatThrownBy(() -> promote(memUrl, badWorkspaceDir, dump))
                .isInstanceOf(Exception.class);

        // The in-memory DB is still alive and still holds the seeded data.
        try (Connection c = DriverManager.getConnection(memUrl, "sa", "");
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + SqlIdentifiers.quote(TABLE))) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getInt(1)).isEqualTo(2_000);
        }

        // A later promotion to a valid location succeeds.
        Path goodDir = tempDir.resolve("ws-good");
        Path goodDump = tempDir.resolve("dump-good.sql");
        promote(memUrl, goodDir, goodDump);
        validatePromotedFile(goodDir.resolve("workspace.mv.db"), 2_000);
    }

    @Test
    void promotionFailureAfterDumpCleansDumpAndKeepsMemoryUsable(@TempDir Path tempDir) throws Exception {
        String memUrl = H2Urls.memoryUrl("promo_late_fail_" + UUID.randomUUID().toString().replace("-", ""));
        seedMemoryWorkspace(memUrl, 500);
        Path blockedWorkspaceDir = tempDir.resolve("blocked");
        Files.createDirectories(blockedWorkspaceDir);
        // A directory at workspace.mv.db makes the file-workspace open fail after the dump exists.
        Files.createDirectory(blockedWorkspaceDir.resolve("workspace.mv.db"));
        Path dump = tempDir.resolve("late-dump.sql");
        assertThatThrownBy(() -> promote(memUrl, blockedWorkspaceDir, dump))
                .isInstanceOf(Exception.class);
        assertThat(dump).doesNotExist();
        try (Connection c = DriverManager.getConnection(memUrl, "sa", "");
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + SqlIdentifiers.quote(TABLE))) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getInt(1)).isEqualTo(500);
        }
        Files.deleteIfExists(blockedWorkspaceDir.resolve("workspace.mv.db"));
        Path goodDir = tempDir.resolve("ws-good-late");
        Path goodDump = tempDir.resolve("good-late.sql");
        promote(memUrl, goodDir, goodDump);
        validatePromotedFile(goodDir.resolve("workspace.mv.db"), 500);
    }

    private static void promote(String memUrl, Path workspaceDir, Path dump) throws Exception {
        Files.createDirectories(workspaceDir);
        Path workspaceFile = workspaceDir.resolve("workspace.mv.db");
        try {
            try (Connection mem = DriverManager.getConnection(memUrl, "sa", "");
                 Statement st = mem.createStatement()) {
                st.execute("SCRIPT TO " + M0Reports.sqlString(dump.toString()));
            }
            try (Connection file = DriverManager.getConnection(H2Urls.fileUrl(workspaceFile, false), "sa", "");
                 Statement st = file.createStatement()) {
                st.execute("RUNSCRIPT FROM " + M0Reports.sqlString(dump.toString()));
            }
            validatePromotedFile(workspaceFile, countMemory(memUrl));
        } catch (Exception e) {
            // Failure cleanup: remove partial dump/file; memory workspace stays usable.
            Files.deleteIfExists(dump);
            if (Files.isRegularFile(workspaceFile)) {
                Files.deleteIfExists(workspaceFile);
            }
            throw e;
        }
        try (Connection mem = DriverManager.getConnection(memUrl, "sa", "");
             Statement st = mem.createStatement()) {
            st.execute("SHUTDOWN");
        }
        Files.deleteIfExists(dump);
    }

    private static int countMemory(String memUrl) throws SQLException {
        try (Connection mem = DriverManager.getConnection(memUrl, "sa", "");
             Statement st = mem.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + SqlIdentifiers.quote(TABLE))) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private static void seedMemoryWorkspace(String memUrl, int rows) throws SQLException {
        try (Connection c = DriverManager.getConnection(memUrl, "sa", "");
             Statement st = c.createStatement()) {
            st.execute("""
                    CREATE TABLE %s (
                      "id" INTEGER GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                      "name" VARCHAR(100),
                      "amount" DECIMAL(12,3),
                      "dt" DATE,
                      "tm" TIME,
                      "ts" TIMESTAMP,
                      "tsz" TIMESTAMP WITH TIME ZONE,
                      "flag" BOOLEAN,
                      "j" JSON,
                      "b" BLOB
                    )""".formatted(SqlIdentifiers.quote(TABLE)));
            st.execute("""
                    INSERT INTO %s ("id","name","amount","dt","tm","ts","tsz","flag","j","b")
                    SELECT X,
                           'name-' || X || CASE WHEN X = 1 THEN ' ü表 ''quoted''' ELSE '' END,
                           12.345,
                           DATE '2024-02-29',
                           TIME '23:59:59',
                           TIMESTAMP '2024-02-29 12:34:56.789',
                           TIMESTAMP WITH TIME ZONE '2024-02-29 12:34:56.789+05:30',
                           MOD(X, 2) = 0,
                           JSON '{"a": 1, "u": "ü"}',
                           X'010203'
                    FROM SYSTEM_RANGE(1, %d)
                    """.formatted(SqlIdentifiers.quote(TABLE), rows));
            st.execute("CREATE TABLE _jtabular_meta_ (format_version INT, app_version VARCHAR, h2_version VARCHAR, created VARCHAR)");
            st.execute("INSERT INTO _jtabular_meta_ VALUES (2, '0.1.0-SNAPSHOT', '2.6.260', '2026-12-20')");
            st.execute("""
                    CREATE TABLE _jtabular_settings_ (doc_key VARCHAR PRIMARY KEY, json_body CLOB NOT NULL)""");
            st.execute("INSERT INTO _jtabular_settings_ VALUES ('settings.json', '{\"schemaVersion\":1,"
                    + "\"display\":{\"FILE\":{\"DEFAULT\":{\"null.display\":\"∅\"}}},"
                    + "\"styleRules\":[]}')");
        }
        // Verify the in-memory data survives a connection close/reopen before promoting.
        try (Connection c = DriverManager.getConnection(memUrl, "sa", "");
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + SqlIdentifiers.quote(TABLE))) {
            rs.next();
            assertThat(rs.getInt(1)).isEqualTo(rows);
        }
    }

    private static void validatePromotedFile(Path workspaceFile, int expectedRows) throws Exception {
        assertThat(workspaceFile).exists();
        try (Connection c = DriverManager.getConnection(H2Urls.fileUrl(workspaceFile, true), "sa", "");
             Statement st = c.createStatement()) {
            try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + SqlIdentifiers.quote(TABLE))) {
                rs.next();
                assertThat(rs.getInt(1)).isEqualTo(expectedRows);
            }
            try (ResultSet rs = st.executeQuery(
                    "SELECT \"id\", \"name\", \"amount\", \"dt\", \"tm\", \"ts\", \"tsz\", \"flag\", "
                            + "\"j\", \"b\" FROM " + SqlIdentifiers.quote(TABLE) + " WHERE \"id\" = 1")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt("id")).isEqualTo(1);
                assertThat(rs.getString("name")).isEqualTo("name-1 ü表 'quoted'");
                assertThat(rs.getBigDecimal("amount").toPlainString()).isEqualTo("12.345");
                assertThat(rs.getObject("dt").toString()).isEqualTo("2024-02-29");
                assertThat(rs.getObject("tm").toString()).isEqualTo("23:59:59");
                assertThat(rs.getObject("ts").toString()).isEqualTo("2024-02-29 12:34:56.789");
                assertThat(rs.getObject("tsz").toString()).contains("2024-02-29T12:34:56.789+05:30");
                assertThat(rs.getBoolean("flag")).isFalse();
                assertThat(rs.getString("j")).contains("\"a\":1");
                assertThat(rs.getBytes("b")).containsExactly(1, 2, 3);
            }
            try (ResultSet rs = st.executeQuery("SELECT format_version, app_version FROM _jtabular_meta_")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt(1)).isEqualTo(2);
                assertThat(rs.getString(2)).isEqualTo("0.1.0-SNAPSHOT");
            }
            try (ResultSet rs = st.executeQuery(
                    "SELECT json_body FROM _jtabular_settings_ WHERE doc_key = 'settings.json'")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString(1)).contains("null.display").contains("∅");
            }
        }
    }
}
