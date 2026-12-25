package net.weichware.jtable.config;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.model.StyleRule;
import net.weichware.jtable.query.SqlHistory;
import net.weichware.jtable.storage.FileSettings;
import net.weichware.jtable.storage.MetadataSchema;
import net.weichware.jtable.storage.ProjectSettings;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JsonSettingsStorageTest {

    @Test
    void settingsPreferencesRecentAndHistoryUseSeparateVersionedJsonDocuments(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        Path recent = Files.writeString(root.resolve("recent.jtab.mv.db"), "x");
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            GlobalSettings.write(store, Map.of(DisplayDefaults.KEY_NULL_DISPLAY, "<NULL>"));
            GlobalSettings.writeDefaultRules(store, List.of(
                    new StyleRule("DEFAULT", "DEFAULT", 0, "amount", "GT", "10", null, null, 1, true, false)));
            assertThat(store.putUiBestEffort("ui.zoom", "125")).isTrue();
            RecentFiles.add(store, recent, List.of());
            assertThat(SqlHistory.record(store, "SELECT 1")).isTrue();

            SettingsStore reopened = new SettingsStore(locator);
            reopened.initialize();
            assertThat(GlobalSettings.load(reopened).get(DisplayDefaults.KEY_NULL_DISPLAY)).isEqualTo("<NULL>");
            assertThat(GlobalSettings.loadDefaultRules(reopened)).hasSize(1);
            assertThat(reopened.getUi("ui.zoom")).contains("125");
            assertThat(RecentFiles.load(reopened)).containsExactly(recent.toAbsolutePath().normalize());
            assertThat(SqlHistory.load(reopened)).containsExactly("SELECT 1");

            String settings = Files.readString(locator.configDir().resolve("settings.json"));
            assertThat(settings).contains("\"schemaVersion\" : 1", "\"displayDefaults\"", "\"ui\"")
                    .doesNotContain("SELECT 1", "recent.jtab");
            assertThat(Files.readString(locator.configDir().resolve("state/recent-files.json")))
                    .contains("\"schemaVersion\" : 1", "recent.jtab");
            assertThat(Files.readString(locator.configDir().resolve("state/sql-history.json")))
                    .contains("\"schemaVersion\" : 1", "SELECT 1");
        }
    }

    @Test
    void projectDisplayAndStyleSettingsAreJsonDocumentsAndLegacyTablesAreAbsent(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator);
             Workspace workspace = Workspace.createInMemory(locator, store)) {
            store.initialize();
            workspace.withConnection(connection -> {
                FileSettings.putSetting(connection, FileSettings.SCOPE_TABLE, "PUBLIC.T",
                        FileSettings.KEY_WIDTH, "240");
                MetadataSchema.replaceRules(connection, "TABLE", "PUBLIC.T", List.of(
                        new StyleRule("TABLE", "PUBLIC.T", 0, "name", "EQ", "x", null, null, 5, true, false)));
                try (var rs = connection.createStatement().executeQuery(
                        "SELECT json_body FROM _jtabular_settings_ WHERE doc_key = 'settings.json'")) {
                    assertThat(rs.next()).isTrue();
                    String json = rs.getString(1);
                    assertThat(json).contains("\"schemaVersion\":1")
                            .contains("\"display\"")
                            .contains("\"PUBLIC.T\"")
                            .contains("\"display.width\":\"240\"")
                            .contains("\"styleRules\"")
                            .contains("\"columnName\":\"name\"");
                }
                try (var rs = connection.createStatement().executeQuery(
                        "SELECT table_name FROM information_schema.tables WHERE table_schema = 'PUBLIC' "
                                + "AND table_name IN ('_JTABULAR_SETTING_', '_JTABULAR_STYLE_RULE_')")) {
                    assertThat(rs.next()).isFalse();
                }
                return null;
            });
        }
    }

    @Test
    void unsupportedProjectSettingsVersionIsRejectedInWorkingCopyOnly(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            try (var c = DriverManager.getConnection(
                    net.weichware.jtable.storage.H2Urls.memoryUrl("settings_version_" + System.nanoTime()),
                    "sa", "")) {
                MetadataSchema.initialize(c, Map.of(), List.of());
                try (var ps = c.prepareStatement(
                        "UPDATE _jtabular_settings_ SET json_body = ? WHERE doc_key = 'settings.json'")) {
                    ps.setString(1, "{\"schemaVersion\":99,\"display\":{},\"styleRules\":[]}");
                    ps.executeUpdate();
                }
                assertThatThrownBy(() -> ProjectSettings.readAllSettings(c))
                        .isInstanceOf(StorageException.class)
                        .hasMessageContaining("newer jtabular");
                assertThat(MetadataSchema.hasAllTables(c)).isTrue();
            }
        }
    }

    @Test
    void perOwnerStyleOrdinalsRoundTripAndUnchangedMultiOwnerRulesAreStable(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator);
             Workspace workspace = Workspace.createInMemory(locator, store)) {
            store.initialize();
            workspace.withConnection(connection -> {
                MetadataSchema.replaceRules(connection, "DEFAULT", "DEFAULT", List.of(
                        new StyleRule("DEFAULT", "DEFAULT", 0, "a", "EQ", "1", null, null, 1, true, false),
                        new StyleRule("DEFAULT", "DEFAULT", 1, "b", "EQ", "2", null, null, 2, false, true)));
                MetadataSchema.replaceRules(connection, "TABLE", "PUBLIC.T", List.of(
                        new StyleRule("TABLE", "PUBLIC.T", 0, "c", "EQ", "3", null, null, 3, true, true)));
                assertThat(MetadataSchema.readRules(connection, "DEFAULT", "DEFAULT"))
                        .extracting(StyleRule::ordinal).containsExactly(0, 1);
                assertThat(MetadataSchema.readRules(connection, "TABLE", "PUBLIC.T"))
                        .extracting(StyleRule::ordinal).containsExactly(0);
                var before = ProjectSettings.readAllRules(connection);
                ProjectSettings.replaceAllRules(connection, before);
                assertThat(ProjectSettings.readAllRules(connection)).isEqualTo(before);
                return null;
            });
        }
    }

    @Test
    void backupLeftByInterruptedAtomicReplaceIsRecoveredOnNextUpdate(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            store.putUiBestEffort("theme", "dark");
            Path settings = locator.configDir().resolve("settings.json");
            Files.move(settings, settings.resolveSibling("settings.json.bak"));
            SettingsStore reopened = new SettingsStore(locator);
            assertThat(reopened.readSettings().path("ui").path("theme").asText()).isEqualTo("dark");
            reopened.initialize();
            assertThat(reopened.getUi("theme")).contains("dark");
            assertThat(settings).exists();
            assertThat(settings.resolveSibling("settings.json.bak")).doesNotExist();
        }
    }

    @Test
    void concurrentRecentFileAdditionsAreMerged(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            List<Path> files = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                files.add(Files.writeString(root.resolve("r" + i + ".jtab.mv.db"), "x"));
            }
            java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(6);
            try {
                var futures = new ArrayList<java.util.concurrent.Future<?>>();
                for (Path file : files) {
                    futures.add(pool.submit(() -> RecentFiles.add(store, file, List.of())));
                }
                for (var future : futures) {
                    future.get();
                }
            } finally {
                pool.shutdownNow();
            }
            assertThat(RecentFiles.load(store)).containsExactlyInAnyOrderElementsOf(files);
        }
    }

    @Test
    void concurrentConnectionSavesCannotCreateDuplicateNames(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            ConnectionProfileRepository repository = new ConnectionProfileRepository(store);
            java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
            java.util.List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    try {
                        start.await();
                        repository.save(new ConnectionProfile("", "Same", "h2", "", "", "",
                                "jdbc:h2:mem:" + java.util.UUID.randomUUID(), "sa", false, null));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return null;
                }));
            }
            start.countDown();
            int failures = 0;
            for (var future : futures) {
                try {
                    future.get();
                } catch (java.util.concurrent.ExecutionException e) {
                    assertThat(e.getCause())
                            .isInstanceOf(ConnectionProfileRepository.ProfileValidationException.class);
                    failures++;
                }
            }
            pool.shutdownNow();
            assertThat(failures).isEqualTo(1);
            assertThat(repository.list()).hasSize(1);
        }
    }

    @Test
    void staleWipProjectFormatVersionIsExplicitlyRejected() throws Exception {
        try (var c = DriverManager.getConnection(
                net.weichware.jtable.storage.H2Urls.memoryUrl("settings_old_" + System.nanoTime()), "sa", "")) {
            MetadataSchema.initialize(c, Map.of(), List.of());
            MetadataSchema.putMeta(c, "format_version", "1");
            assertThatThrownBy(() -> MetadataSchema.initialize(c, Map.of(), List.of()))
                    .isInstanceOf(StorageException.class)
                    .hasMessageContaining("unsupported earlier");
        }
    }
}
