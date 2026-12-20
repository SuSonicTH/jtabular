package net.weichware.jtable.m0;

import net.weichware.jtable.storage.H2Urls;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** M0 checklist item 9: filter SQL semantics and local temporary materialization. */
class FilterMaterializationProbeTest {

    private static final String URL_MEM_PREFIX = "jdbc:h2:mem:filter_";

    private static Connection freshFixture() throws Exception {
        String url = URL_MEM_PREFIX + System.nanoTime() + ";DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE";
        Connection c = DriverManager.getConnection(url, "sa", "");
        try (Statement st = c.createStatement()) {
            st.execute("""
                    CREATE TABLE f (
                      id INT PRIMARY KEY,
                      num DECIMAL(10,2),
                      d DATE,
                      tm TIME,
                      ts TIMESTAMP,
                      tsz TIMESTAMP WITH TIME ZONE,
                      b BOOLEAN,
                      txt VARCHAR(100)
                    )""");
            st.execute("""
                    INSERT INTO f VALUES
                      (1, 1.00, DATE '2024-01-01', TIME '10:00:00', TIMESTAMP '2024-01-01 10:00:00',
                       TIMESTAMP WITH TIME ZONE '2024-01-01 10:00:00+01:00', TRUE, 'Alpha'),
                      (2, 2.50, DATE '2024-01-02', TIME '11:30:00', TIMESTAMP '2024-01-02 11:30:00',
                       TIMESTAMP WITH TIME ZONE '2024-01-02 11:30:00+01:00', FALSE, 'beta'),
                      (3, 1.00, DATE '2024-01-01', TIME '10:00:00', TIMESTAMP '2024-01-01 10:00:00',
                       TIMESTAMP WITH TIME ZONE '2024-01-01 10:00:00+01:00', TRUE, '100%'),
                      (4, NULL, NULL, NULL, NULL, NULL, NULL, 'a_b'),
                      (5, NULL, NULL, NULL, NULL, NULL, NULL, 'a\\b'),
                      (6, NULL, NULL, NULL, NULL, NULL, NULL, 'FOO')
                    """);
        }
        return c;
    }

    @Test
    void typedFilterPredicatesAndNullSemantics() throws Exception {
        StringBuilder report = new StringBuilder();
        try (Connection c = freshFixture()) {
            // BigDecimal scale equality: 1.0 matches stored 1.00.
            assertThat(queryInts(c, "SELECT id FROM f WHERE num IN (?) ORDER BY id",
                    new Object[]{new BigDecimal("1.0")})).containsExactly(1, 3);
            assertThat(queryInts(c, "SELECT id FROM f WHERE num = 1.0 ORDER BY id")).containsExactly(1, 3);
            assertThat(queryInts(c, "SELECT id FROM f WHERE num = 1 ORDER BY id")).containsExactly(1, 3);

            // IN values + NULL separately OR-ed; empty values + NULL selected => IS NULL.
            assertThat(queryInts(c, "SELECT id FROM f WHERE (num IN (?, ?) OR num IS NULL) ORDER BY id",
                    new Object[]{new BigDecimal("2.50"), new BigDecimal("1.00")})).containsExactly(1, 2, 3, 4, 5, 6);
            assertThat(queryInts(c, "SELECT id FROM f WHERE num IN (?) OR num IS NULL ORDER BY id",
                    new Object[]{new BigDecimal("2.50")})).containsExactly(2, 4, 5, 6);

            // Empty selection + NULL unchecked => FALSE (matches no rows).
            assertThat(queryInts(c, "SELECT id FROM f WHERE FALSE")).isEmpty();
            // Empty selection + NULL checked => IS NULL.
            assertThat(queryInts(c, "SELECT id FROM f WHERE num IS NULL ORDER BY id"))
                    .containsExactly(4, 5, 6);

            // Multiple columns are AND-ed; within a column values are OR-ed.
            assertThat(queryInts(c,
                    "SELECT id FROM f WHERE (num IN (?, ?)) AND (txt IN (?) OR txt IS NULL) ORDER BY id",
                    new Object[]{new BigDecimal("1.00"), new BigDecimal("2.50"), "Alpha"}))
                    .containsExactly(1);

            // Typed date/time/timestamp/timestamp-with-time-zone/boolean binding.
            assertThat(queryInts(c, "SELECT id FROM f WHERE d = ? ORDER BY id",
                    new Object[]{LocalDate.of(2024, 1, 1)})).containsExactly(1, 3);
            assertThat(queryInts(c, "SELECT id FROM f WHERE tm = ? ORDER BY id",
                    new Object[]{LocalTime.of(11, 30)})).containsExactly(2);
            assertThat(queryInts(c, "SELECT id FROM f WHERE ts = ? ORDER BY id",
                    new Object[]{LocalDateTime.of(2024, 1, 1, 10, 0)})).containsExactly(1, 3);
            assertThat(queryInts(c, "SELECT id FROM f WHERE tsz = ? ORDER BY id",
                    new Object[]{OffsetDateTime.of(2024, 1, 1, 10, 0, 0, 0, ZoneOffset.ofHours(1))}))
                    .containsExactly(1, 3);
            assertThat(queryInts(c, "SELECT id FROM f WHERE b = ? ORDER BY id",
                    new Object[]{Boolean.TRUE})).containsExactly(1, 3);

            // Record JDBC type mapping for getObject on this H2 version.
            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT num, d, tm, ts, tsz, b FROM f WHERE id = 1")) {
                rs.next();
                report.append("getObject types: num=").append(rs.getObject(1).getClass().getName())
                        .append(" d=").append(rs.getObject(2).getClass().getName())
                        .append(" tm=").append(rs.getObject(3).getClass().getName())
                        .append(" ts=").append(rs.getObject(4).getClass().getName())
                        .append(" tsz=").append(rs.getObject(5).getClass().getName())
                        .append(" b=").append(rs.getObject(6).getClass().getName()).append('\n');
            }

            // Filter value search: LIKE with escaped %, _, \ and case-insensitive match.
            assertThat(likeSearch(c, "100%")).containsExactly("100%");
            assertThat(likeSearch(c, "a_b")).containsExactly("a_b");
            assertThat(likeSearch(c, "a\\b")).containsExactly("a\\b");
            assertThat(likeSearch(c, "foo")).containsExactly("FOO");
            assertThat(likeSearch(c, "beta")).containsExactly("beta");
        }
        M0Reports.write("filter-semantics-probe.txt", report.toString());
    }

    @Test
    void chunkedInWith500Parameters() throws Exception {
        try (Connection c = freshFixture(); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE chunks(id INT PRIMARY KEY)");
            try (PreparedStatement ins = c.prepareStatement("INSERT INTO chunks VALUES (?)")) {
                for (int i = 1; i <= 1200; i++) {
                    ins.setInt(1, i);
                    ins.addBatch();
                }
                ins.executeBatch();
            }
            List<Integer> selected = new ArrayList<>();
            for (int i = 1; i <= 1100; i++) {
                selected.add(i);
            }
            int count = countChunkedIn(c, "chunks", "id", selected);
            assertThat(count).isEqualTo(1100);
        }
    }

    @Test
    void localTemporaryMaterializationAndCleanup(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("materialize.jtab.mv.db");
        String url = H2Urls.fileUrl(file, false);
        StringBuilder report = new StringBuilder();
        try (Connection base = DriverManager.getConnection(url, "sa", "");
             Statement st = base.createStatement()) {
            st.execute("CREATE TABLE src(id INT PRIMARY KEY, name VARCHAR(50), amount DECIMAL(10,2), ts TIMESTAMP)");
            st.execute("""
                    INSERT INTO src VALUES
                      (1, 'one', 1.50, TIMESTAMP '2024-01-01 10:00:00'),
                      (2, NULL, NULL, TIMESTAMP '2024-01-02 11:00:00'),
                      (3, 'three ü', 3.25, TIMESTAMP '2024-01-03 12:00:00')
                    """);
        }

        String sessionUrl = H2Urls.fileUrl(file, true);
        try (Connection session = DriverManager.getConnection(sessionUrl, "sa", "")) {
            try (Statement st = session.createStatement()) {
                // Explicit DDL + streaming insert is the planned production shape.
                st.execute("""
                        CREATE LOCAL TEMPORARY TABLE mat(
                          pos BIGINT PRIMARY KEY,
                          c1 VARCHAR(50),
                          c2 DECIMAL(10,2),
                          c3 TIMESTAMP
                        )""");
                st.execute("""
                        INSERT INTO mat(pos, c1, c2, c3)
                        SELECT ROW_NUMBER() OVER (ORDER BY id DESC), name, amount, ts
                        FROM src ORDER BY id DESC
                        """);
                // CTAS form also works; record it as an alternative.
                st.execute("CREATE LOCAL TEMPORARY TABLE ctas AS SELECT name AS c1, amount AS c2 FROM src ORDER BY id");
            }
            try (PreparedStatement ps = session.prepareStatement(
                    "SELECT pos, c1, c2, c3 FROM mat WHERE pos BETWEEN ? AND ? ORDER BY pos")) {
                ps.setLong(1, 2);
                ps.setLong(2, 3);
                try (ResultSet rs = ps.executeQuery()) {
                    ResultSetMetaData md = rs.getMetaData();
                    report.append("materialized columns: ");
                    for (int i = 1; i <= md.getColumnCount(); i++) {
                        report.append(md.getColumnLabel(i)).append(':').append(md.getColumnTypeName(i)).append(' ');
                    }
                    report.append('\n');
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getLong(1)).isEqualTo(2);
                    assertThat(rs.getString(2)).isNull();
                    assertThat(rs.getBigDecimal(3)).isNull();
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getLong(1)).isEqualTo(3);
                    assertThat(rs.getString(2)).isEqualTo("one");
                    assertThat(rs.getBigDecimal(3)).isEqualByComparingTo("1.50");
                    assertThat(rs.next()).isFalse();
                }
            }
            // Position list gives an exact count.
            try (Statement st = session.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM mat")) {
                rs.next();
                assertThat(rs.getInt(1)).isEqualTo(3);
            }
            // A separate connection cannot see the session's local temporary table.
            try (Connection other = DriverManager.getConnection(sessionUrl, "sa", "")) {
                assertThatThrownBy(() -> {
                    try (Statement st = other.createStatement()) {
                        st.executeQuery("SELECT COUNT(*) FROM mat").close();
                    }
                }).isInstanceOf(SQLException.class).hasMessageContaining("MAT");
            }
        }

        // Closing the owning session connection drops the local temp tables.
        try (Connection after = DriverManager.getConnection(sessionUrl, "sa", "");
             Statement st = after.createStatement()) {
            assertThatThrownBy(() -> st.executeQuery("SELECT COUNT(*) FROM mat").close())
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> st.executeQuery("SELECT COUNT(*) FROM ctas").close())
                    .isInstanceOf(SQLException.class);
            st.execute("SHUTDOWN");
        }

        // Saved file contains no temporary tables; only the base table remains.
        try (Connection reopened = DriverManager.getConnection(H2Urls.fileUrl(file, true), "sa", "");
             Statement st = reopened.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT table_name FROM information_schema.tables WHERE table_schema = 'PUBLIC' ORDER BY table_name")) {
            List<String> tables = new ArrayList<>();
            while (rs.next()) {
                tables.add(rs.getString(1).toLowerCase(Locale.ROOT));
            }
            report.append("tables in saved file: ").append(tables).append('\n');
            assertThat(tables).containsExactly("src");
        }
        M0Reports.write("materialization-probe.txt", report.toString());
    }

    private static List<Integer> queryInts(Connection c, String sql) throws Exception {
        return queryInts(c, sql, new Object[0]);
    }

    private static List<Integer> queryInts(Connection c, String sql, Object[] params) throws Exception {
        List<Integer> result = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(rs.getInt(1));
                }
            }
        }
        return result;
    }

    private static List<String> likeSearch(Connection c, String term) throws Exception {
        String pattern = "%" + escapeLike(term.toLowerCase(Locale.ROOT)) + "%";
        List<String> result = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT DISTINCT txt FROM f WHERE LOWER(CAST(txt AS VARCHAR)) LIKE ? ESCAPE '\\' ORDER BY txt")) {
            ps.setString(1, pattern);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(rs.getString(1));
                }
            }
        }
        return result;
    }

    private static String escapeLike(String raw) {
        return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static int countChunkedIn(Connection c, String table, String column, List<Integer> values) throws Exception {
        int chunkSize = 500;
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM ").append(table).append(" WHERE ");
        for (int start = 0, chunk = 0; start < values.size(); start += chunkSize, chunk++) {
            if (chunk > 0) {
                sql.append(" OR ");
            }
            int end = Math.min(values.size(), start + chunkSize);
            sql.append(column).append(" IN (");
            for (int i = start; i < end; i++) {
                if (i > start) {
                    sql.append(',');
                }
                sql.append('?');
            }
            sql.append(')');
            assertThat(end - start).isLessThanOrEqualTo(500);
        }
        try (PreparedStatement ps = c.prepareStatement(sql.toString())) {
            for (int i = 0; i < values.size(); i++) {
                ps.setInt(i + 1, values.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }
}
