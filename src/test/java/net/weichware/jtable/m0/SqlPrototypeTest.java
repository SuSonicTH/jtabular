package net.weichware.jtable.m0;

import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** M0 checklist items 8 and 14: view wrapper validation and SQL splitter prototype. */
class SqlPrototypeTest {

    private static Connection freshDb() throws Exception {
        String url = "jdbc:h2:mem:" + UUID.randomUUID().toString().replace("-", "")
                + ";DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE";
        Connection c = DriverManager.getConnection(url, "sa", "");
        try (Statement st = c.createStatement()) {
            st.execute("CREATE TABLE t(id INT, v VARCHAR(50))");
            st.execute("INSERT INTO t VALUES (1, 'a'), (2, 'b')");
        }
        return c;
    }

    @Test
    void wrapperAcceptsValidQueriesAndReportsDuplicateLabels() throws Exception {
        StringBuilder report = new StringBuilder();
        try (Connection c = freshDb()) {
            assertThat(SqlPrototype.validate(c, "SELECT 1 AS a, 2 AS b").valid()).isTrue();
            assertThat(SqlPrototype.validate(c, "SELECT id, v FROM t WHERE id > 0").valid()).isTrue();
            assertThat(SqlPrototype.validate(c, "WITH x AS (SELECT id, v FROM t) SELECT id, v FROM x").valid()).isTrue();
            assertThat(SqlPrototype.validate(c, "SELECT DISTINCT v FROM t ORDER BY v DESC").valid()).isTrue();
            assertThat(SqlPrototype.validate(c, "SELECT v FROM t ORDER BY v DESC").valid()).isTrue();
            assertThat(SqlPrototype.validate(c, "-- leading comment\n/* block ; comment */\nSELECT 1 AS a").valid()).isTrue();
            assertThat(SqlPrototype.validate(c, "SELECT 1 AS a;").valid()).isTrue();
            assertThat(SqlPrototype.validate(c, "SELECT $$a;b$$ AS a").valid()).isTrue();

            var withAndOrder = SqlPrototype.validate(c,
                    "WITH x AS (SELECT id, v FROM t WHERE id < 2) SELECT id, v FROM x ORDER BY v");
            assertThat(withAndOrder.valid()).isTrue();
            report.append("wrapper SELECT/WITH/DISTINCT/ORDER BY/inner ORDER BY: accepted\n");
            report.append("labels for WITH query: ").append(withAndOrder.labels()).append('\n');

            assertThat(SqlPrototype.validate(c, "SELECT 1 AS a, 2 AS a").valid()).isFalse();
            var dup = SqlPrototype.validate(c, "SELECT v, v FROM t");
            assertThat(dup.valid()).isFalse();
            report.append("duplicate label error: ").append(dup.error().lines().findFirst().orElse("")).append('\n');

            assertThat(SqlPrototype.validate(c, "INSERT INTO t VALUES (3, 'c')").valid()).isFalse();
            assertThat(SqlPrototype.validate(c, "UPDATE t SET v='x'").valid()).isFalse();
            assertThat(SqlPrototype.validate(c, "CREATE TABLE x(a INT)").valid()).isFalse();
            assertThat(SqlPrototype.validate(c, "SELECT 1 AS a; SELECT 2 AS b").valid()).isFalse();
            assertThat(SqlPrototype.validate(c, "SELECT ? AS a").valid()).isFalse();
            assertThat(SqlPrototype.validate(c, "SELECT 1 AS a WHERE ? = 1").valid()).isFalse();
            assertThat(SqlPrototype.validate(c, "SELECT 1 AS a WHERE '?' = '?'").valid()).isTrue();
            assertThat(SqlPrototype.validate(c, "   -- only comment\n/* x */ ; ; ").valid()).isFalse();
            var syntax = SqlPrototype.validate(c, "SELECT FROM");
            assertThat(syntax.valid()).isFalse();
            report.append("syntax error example: ").append(syntax.error().lines().findFirst().orElse("")).append('\n');
            report.append("rejections: non-SELECT, multiple statement, ? marker, duplicate labels, empty, syntax\n");
        }
        M0Reports.write("view-validation-probe.txt", report.toString());
    }

    @Test
    void splitterHonorsQuotesCommentsDollarQuotesAndOffsets() {
        String sql = "  -- c;\n SELECT 1 AS a; SELECT 'x;y' AS \"a;b\" FROM t WHERE v = 'it''s;ok'; "
                + "SELECT $$d;e$$ AS d; /* tail ; */ ; SELECT 5 -- end ;\n;";
        List<SqlPrototype.SqlStatement> statements = SqlPrototype.split(sql);
        assertThat(statements).hasSize(4);
        assertThat(statements.get(0).sql()).isEqualTo("SELECT 1 AS a");
        assertThat(sql.substring(statements.get(0).offset())).startsWith("SELECT 1 AS a");
        assertThat(statements.get(1).sql()).isEqualTo("SELECT 'x;y' AS \"a;b\" FROM t WHERE v = 'it''s;ok'");
        assertThat(sql.substring(statements.get(1).offset())).startsWith("SELECT 'x;y'");
        assertThat(statements.get(2).sql()).isEqualTo("SELECT $$d;e$$ AS d");
        assertThat(statements.get(3).sql()).isEqualTo("SELECT 5");

        assertThat(SqlPrototype.split(" ; ; -- x\n ")).isEmpty();
        assertThat(SqlPrototype.split("SELECT 'unterminated")).hasSize(1);
    }

    @Test
    void h2ScriptReaderExistsButOwnSplitterIsChosen() throws Exception {
        // Probe internal API behavior for the decision record; production code will not use it.
        Class<?> cls = Class.forName("org.h2.util.ScriptReader");
        Object reader = cls.getConstructor(java.io.Reader.class).newInstance(new StringReader("SELECT 'a;b'; -- c\n SELECT 2;"));
        var read = cls.getMethod("readStatement");
        String first = (String) read.invoke(reader);
        String second = (String) read.invoke(reader);
        assertThat(first).isEqualTo("SELECT 'a;b'");
        assertThat(second).contains("-- c").contains("SELECT 2");
        // ScriptReader keeps leading comments in the statement and is an internal H2 API;
        // decision: use a small tested splitter (SqlPrototype now, production version in M2).
    }
}
