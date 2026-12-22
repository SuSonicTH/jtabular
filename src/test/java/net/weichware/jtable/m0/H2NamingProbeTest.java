package net.weichware.jtable.m0;

import net.weichware.jtable.storage.H2Urls;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** M0 checklist item 2: H2 naming and URL behavior. */
class H2NamingProbeTest {

    @Test
    void baseUrlCreatesExpectedJtabPhysicalFile(@TempDir Path tempDir) throws Exception {
        Path physical = tempDir.resolve("foo.jtab.mv.db");
        String url = H2Urls.fileUrl(physical, false);
        assertThat(url).endsWith("/foo.jtab;DB_CLOSE_ON_EXIT=FALSE;CASE_INSENSITIVE_IDENTIFIERS=TRUE");
        assertThat(url).doesNotContain(".mv.db");

        try (Connection c = DriverManager.getConnection(url, "sa", "");
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE t(a INT)");
            st.execute("INSERT INTO t VALUES (1)");
        }
        assertThat(physical).exists();
        assertThat(tempDir.resolve("foo.jtab")).doesNotExist();
        assertThat(tempDir.resolve("foo.jtab.mv.db.mv.db")).doesNotExist();
    }

    @Test
    void passingFullMvDbPathToH2AppendsAnotherMvDbSuffix(@TempDir Path tempDir) throws Exception {
        // Probe result: H2 does not strip .mv.db from the URL base; it appends it again.
        Path fullPath = tempDir.resolve("bar.jtab.mv.db");
        String url = "jdbc:h2:file:" + fullPath + ";DB_CLOSE_ON_EXIT=FALSE";
        try (Connection c = DriverManager.getConnection(url, "sa", "");
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE t(a INT)");
        }
        assertThat(tempDir.resolve("bar.jtab.mv.db.mv.db")).exists();
        assertThat(fullPath).doesNotExist();
    }

    @Test
    void ifExistsFailsCleanlyOnMissingFile(@TempDir Path tempDir) {
        Path physical = tempDir.resolve("missing.jtab.mv.db");
        String url = H2Urls.fileUrl(physical, true);
        assertThat(url).endsWith(";DB_CLOSE_ON_EXIT=FALSE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;IFEXISTS=TRUE");
        assertThatThrownBy(() -> DriverManager.getConnection(url, "sa", ""))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("not found");
        assertThat(physical).doesNotExist();
    }

    @Test
    void workspaceDirectoryContainsOnlyExpectedDatabaseFile(@TempDir Path tempDir) throws Exception {
        Path workspaceDir = tempDir.resolve("ws-test");
        Files.createDirectories(workspaceDir);
        Path physical = workspaceDir.resolve("workspace.mv.db");
        String url = H2Urls.fileUrl(physical, false);
        try (Connection c = DriverManager.getConnection(url, "sa", "");
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE t(a INT)");
            st.execute("INSERT INTO t VALUES (42)");
        }
        List<String> files;
        try (Stream<Path> stream = Files.list(workspaceDir)) {
            files = stream.map(p -> p.getFileName().toString()).sorted().toList();
        }
        assertThat(files).containsExactly("workspace.mv.db");
    }

    @Test
    void shutdownClosesFileAndDatabaseCanBeReopened(@TempDir Path tempDir) throws Exception {
        Path physical = tempDir.resolve("shut.jtab.mv.db");
        String url = H2Urls.fileUrl(physical, false);
        try (Connection c = DriverManager.getConnection(url, "sa", "");
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE t(a INT)");
            st.execute("INSERT INTO t VALUES (7)");
            st.execute("SHUTDOWN");
            // Connection is closed by SHUTDOWN; statement use would now fail.
            assertThat(c.isClosed()).isTrue();
        }
        List<String> files;
        try (Stream<Path> stream = Files.list(tempDir)) {
            files = stream.map(p -> p.getFileName().toString()).sorted().toList();
        }
        assertThat(files).containsExactly("shut.jtab.mv.db");

        try (Connection c = DriverManager.getConnection(H2Urls.fileUrl(physical, true), "sa", "");
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT a FROM t")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getInt(1)).isEqualTo(7);
        }
    }
}
