package net.weichware.jtable.m0;

import net.weichware.jtable.storage.H2Urls;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** M0 checklist item 6: H2 2.6.260 _ROWID_ behavior. */
class RowIdProbeTest {

    @Test
    void rowIdBehaviorWithAndWithoutPrimaryKey(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("rowid.jtab.mv.db");
        String url = H2Urls.fileUrl(file, false);
        StringBuilder report = new StringBuilder();
        try (Connection c = DriverManager.getConnection(url, "sa", "");
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE p(id INT PRIMARY KEY, v VARCHAR)");
            st.execute("CREATE TABLE n(id INT, v VARCHAR)");
            st.execute("INSERT INTO p VALUES (10,'a'),(20,'b')");
            st.execute("INSERT INTO n VALUES (1,'a'),(2,'b'),(3,'c')");

            // Probe: H2 2.6.260 exposes _ROWID_ even on a table with a PRIMARY KEY, returning the PK value.
            List<String> pRows = new ArrayList<>();
            try (ResultSet rs = st.executeQuery("SELECT _ROWID_, id FROM p ORDER BY id")) {
                while (rs.next()) {
                    pRows.add(rs.getLong(1) + "/" + rs.getInt(2) + " type=" + rs.getMetaData().getColumnTypeName(1));
                }
            }
            report.append("table with PK _ROWID_ values: ").append(pRows).append('\n');
            assertThat(pRows).containsExactly("10/10 type=BIGINT", "20/20 type=BIGINT");
            assertThat(st.executeUpdate("UPDATE p SET v='z' WHERE _ROWID_=10")).isEqualTo(1);
            try (ResultSet rs = st.executeQuery("SELECT v FROM p WHERE id=10")) {
                rs.next();
                assertThat(rs.getString(1)).isEqualTo("z");
            }

            // No PK: _ROWID_ is a stable row identity across UPDATE, reopen, and SHUTDOWN COMPACT.
            assertThat(readRowIds(st, "n")).containsExactly("1/1", "2/2", "3/3");
            assertThat(st.executeUpdate("UPDATE n SET v='bb' WHERE _ROWID_=2")).isEqualTo(1);
            assertThat(readRowIds(st, "n")).containsExactly("1/1", "2/2", "3/3");

            // Update-by-rowid after an ordered sort uses the captured rowid, not the displayed position.
            long capturedRowId;
            try (ResultSet rs = st.executeQuery("SELECT _ROWID_, id FROM n ORDER BY id DESC")) {
                rs.next();
                assertThat(rs.getInt(2)).isEqualTo(3);
                capturedRowId = rs.getLong(1);
            }
            assertThat(st.executeUpdate("UPDATE n SET v='ccc' WHERE _ROWID_=" + capturedRowId)).isEqualTo(1);
            try (ResultSet rs = st.executeQuery("SELECT v FROM n WHERE id=3")) {
                rs.next();
                assertThat(rs.getString(1)).isEqualTo("ccc");
            }

            // DELETE then INSERT: new row gets a fresh rowid (4), existing rowids unchanged.
            assertThat(st.executeUpdate("DELETE FROM n WHERE _ROWID_=2")).isEqualTo(1);
            st.execute("INSERT INTO n VALUES (4,'d')");
            assertThat(readRowIds(st, "n")).containsExactly("1/1", "3/3", "4/4");

            // DDL invalidates rowid identities: ALTER TABLE ADD COLUMN reassigns rowids.
            st.execute("ALTER TABLE n ADD COLUMN x INT");
            List<String> afterAlter = readRowIds(st, "n");
            report.append("no-PK rowids after ALTER TABLE ADD COLUMN: before [1/1, 3/3, 4/4], after ")
                    .append(afterAlter).append('\n');
            assertThat(afterAlter).containsExactly("1/1", "2/3", "3/4");
            assertThat(st.executeUpdate("UPDATE n SET v='wrong' WHERE _ROWID_=2")).isEqualTo(1);
            try (ResultSet rs = st.executeQuery("SELECT v FROM n WHERE id=3")) {
                rs.next();
                // Saved-rowid 2 now points at a different logical row after DDL.
                assertThat(rs.getString(1)).isEqualTo("wrong");
            }
            st.execute("SHUTDOWN COMPACT");
        }

        // Reopen after compact: rowids remain stable when no DDL intervenes.
        try (Connection c = DriverManager.getConnection(url, "sa", "");
             Statement st = c.createStatement()) {
            List<String> reopened = readRowIds(st, "n");
            report.append("no-PK rowids after SHUTDOWN COMPACT + reopen: ").append(reopened).append('\n');
            assertThat(reopened).containsExactly("1/1", "2/3", "3/4");
        }
        M0Reports.write("rowid-probe.txt", report.toString());
    }

    private static List<String> readRowIds(Statement st, String table) throws Exception {
        List<String> rows = new ArrayList<>();
        try (ResultSet rs = st.executeQuery("SELECT _ROWID_, id FROM " + table + " ORDER BY id")) {
            while (rs.next()) {
                rows.add(rs.getLong(1) + "/" + rs.getInt(2));
            }
        }
        return rows;
    }
}
