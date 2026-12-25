package net.weichware.jtable.storage;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.SchemaIntrospector;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

class H2CaseInsensitivityTest {

    @Test
    void memoryUrlEnablesCaseInsensitiveIdentifiers() throws Exception {
        String url = H2Urls.memoryUrl("ci_mem_" + System.nanoTime());
        assertThat(url).contains(";CASE_INSENSITIVE_IDENTIFIERS=TRUE")
                .doesNotContain("MODE=Oracle");
        assertCaseInsensitiveIdentifiers(url);
    }

    @Test
    void caseSensitiveProbeUrlOmitsCaseInsensitiveSetting(@TempDir Path dir) {
        String url = H2Urls.caseSensitiveFileUrl(dir.resolve("probe.mv.db"), true);
        assertThat(url).doesNotContain("CASE_INSENSITIVE_IDENTIFIERS")
                .contains(";IFEXISTS=TRUE");
    }

    @Test
    void fileUrlEnablesCaseInsensitiveIdentifiers(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("ci.jtab.mv.db");
        String url = H2Urls.fileUrl(file, false);
        assertThat(url).contains(";CASE_INSENSITIVE_IDENTIFIERS=TRUE")
                .doesNotContain("MODE=Oracle");
        assertCaseInsensitiveIdentifiers(url);
        assertThat(H2Urls.fileUrl(file, true))
                .contains(";CASE_INSENSITIVE_IDENTIFIERS=TRUE")
                .doesNotContain("MODE=Oracle");
    }

    @Test
    void metadataLookupResolvesTableNamesCaseInsensitively(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (Workspace ws = Workspace.createInMemory(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE \"CiMixed\"(\"Code\" INT PRIMARY KEY, \"Label\" VARCHAR(20))");
                }
                assertThat(SchemaIntrospector.tableExists(c, "PUBLIC", "cimixed")).isTrue();
                assertThat(SchemaIntrospector.tableExists(c, "public", "CIMIXED")).isTrue();
                return null;
            });
            var meta = ws.loadTable(new TableRef("PUBLIC", "CIMIXED"));
            assertThat(meta.ref()).isEqualTo(new TableRef("PUBLIC", "CiMixed"));
            assertThat(meta.columns()).extracting(ColumnMeta::name).containsExactly("Code", "Label");
            assertThat(meta.primaryKeyColumns()).extracting(ColumnMeta::name).containsExactly("Code");
        } finally {
            store.close();
        }
    }

    private static void assertCaseInsensitiveIdentifiers(String url) throws Exception {
        try (Connection c = DriverManager.getConnection(url, "sa", "");
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE \"Customers\" (\"Name\" VARCHAR(20), \"Amount\" INT)");
            st.execute("INSERT INTO \"CUSTOMERS\" (\"NAME\", \"AMOUNT\") VALUES ('Ada', 7)");
            st.execute("INSERT INTO customers (name, amount) VALUES ('Grace', 8)");
            try (ResultSet rs = st.executeQuery(
                    "SELECT nAmE, AMOUNT FROM cUsToMeRs ORDER BY \"name\"")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString(1)).isEqualTo("Ada");
                assertThat(rs.getInt(2)).isEqualTo(7);
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString(1)).isEqualTo("Grace");
                assertThat(rs.getInt(2)).isEqualTo(8);
                assertThat(rs.next()).isFalse();
            }
        }
    }
}
