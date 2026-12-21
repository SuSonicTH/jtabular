package net.weichware.jtable.m0;

import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.SettingsStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SettingsStoreProbeTest {

    private static ConfigLocator locator(Path configDir) {
        return ConfigLocator.create(
                new ConfigLocator.Environment("Linux", Map.of(), Path.of("/home/tester")),
                configDir,
                false,
                configDir.toString(),
                null);
    }

    private static void awaitFile(Path file) throws Exception {
        long deadline = System.nanoTime() + 15_000_000_000L;
        while (!Files.exists(file)) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting for " + file);
            }
            Thread.sleep(10);
        }
    }

    @Test
    void initializeCreatesSettingsDbAndMetadata(@TempDir Path tempDir) {
        Path configDir = tempDir.resolve("config-dir");
        try (SettingsStore store = new SettingsStore(locator(configDir))) {
            store.initialize();
            assertThat(configDir.resolve("settings.db.mv.db")).exists();
            assertThat(store.getMeta("schema_version")).contains(Integer.toString(SettingsStore.SCHEMA_VERSION));
            assertThat(store.getMeta("app_version")).isPresent();

            store.put(SettingsStore.SCOPE_GLOBAL, "default", "null.display", "");
            assertThat(store.get(SettingsStore.SCOPE_GLOBAL, "default", "null.display")).contains("");
            assertThat(store.get(SettingsStore.SCOPE_GLOBAL, "default", "missing")).isEmpty();
        }
    }

    @Test
    void dataPersistsAcrossStoreInstances(@TempDir Path tempDir) {
        Path configDir = tempDir.resolve("cfg");
        try (SettingsStore store = new SettingsStore(locator(configDir))) {
            store.initialize();
            store.put("UI", "main", "theme", "dark");
        }
        try (SettingsStore store = new SettingsStore(locator(configDir))) {
            store.initialize();
            assertThat(store.get("UI", "main", "theme")).contains("dark");
        }
    }

    @Test
    void newerSchemaVersionIsRejected(@TempDir Path tempDir) throws Exception {
        Path configDir = tempDir.resolve("cfg");
        try (SettingsStore store = new SettingsStore(locator(configDir))) {
            store.initialize();
            store.putMeta("schema_version", "99");
        }
        try (SettingsStore store = new SettingsStore(locator(configDir))) {
            assertThatThrownBy(store::initialize)
                    .isInstanceOf(SettingsStore.SettingsException.class)
                    .hasMessageContaining("newer jtabular");
        }
    }

    @Test
    void retriesWhileAnotherProcessHoldsDatabaseThenSucceeds(@TempDir Path tempDir) throws Exception {
        Path configDir = tempDir.resolve("cfg");
        try (SettingsStore store = new SettingsStore(locator(configDir))) {
            store.initialize();
            Path ready = tempDir.resolve("ready");
            String base = configDir.resolve("settings.db").toAbsolutePath().toString();
            var child = CompletableFuture.supplyAsync(() -> {
                try {
                    return ProcessRunner.javaChild(SettingsChildMain.class.getName(),
                            List.of("hold", base, "180", ready.toString()), 10);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            awaitFile(ready);

            long start = System.nanoTime();
            store.put(SettingsStore.SCOPE_UI, "main", "key", "value");
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;
            assertThat(store.get(SettingsStore.SCOPE_UI, "main", "key")).contains("value");
            assertThat(elapsedMs).isGreaterThanOrEqualTo(90);
            ProcessRunner.Result result = child.get();
            assertThat(result.exitCode()).as(result.output()).isZero();
        }
    }

    @Test
    void failsWithClearMessageAfterRetriesWhenLockPersistsThenRecovers(@TempDir Path tempDir) throws Exception {
        Path configDir = tempDir.resolve("cfg");
        try (SettingsStore store = new SettingsStore(locator(configDir))) {
            store.initialize();
            Path ready = tempDir.resolve("ready-long");
            String base = configDir.resolve("settings.db").toAbsolutePath().toString();
            var child = CompletableFuture.supplyAsync(() -> {
                try {
                    return ProcessRunner.javaChild(SettingsChildMain.class.getName(),
                            List.of("hold", base, "1400", ready.toString()), 10);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            awaitFile(ready);

            long start = System.nanoTime();
            assertThatThrownBy(() -> store.put(SettingsStore.SCOPE_UI, "main", "locked-key", "value"))
                    .isInstanceOf(SettingsStore.SettingsException.class)
                    .hasMessageContaining("locked");
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;
            assertThat(elapsedMs).isLessThan(1300);

            ProcessRunner.Result result = child.get();
            assertThat(result.exitCode()).as(result.output()).isZero();

            // The workspace recovers once the other process releases the file.
            store.put(SettingsStore.SCOPE_UI, "main", "locked-key", "value");
            assertThat(store.get(SettingsStore.SCOPE_UI, "main", "locked-key")).contains("value");
        }
    }

    @Test
    void secondJvmReadsAndWritesSameSettingsDatabase(@TempDir Path tempDir) throws Exception {
        Path configDir = tempDir.resolve("cfg");
        try (SettingsStore store = new SettingsStore(locator(configDir))) {
            store.initialize();
            store.put(SettingsStore.SCOPE_GLOBAL, "test", "before", "v0");
            Path ready = tempDir.resolve("ready-child");
            String base = configDir.resolve("settings.db").toAbsolutePath().toString();
            ProcessRunner.Result result = ProcessRunner.javaChild(SettingsChildMain.class.getName(),
                    List.of("stress", base, "12", "child", ready.toString()), 20);
            assertThat(result.exitCode()).as(result.output()).isZero();
            for (int i = 0; i < 12; i++) {
                assertThat(store.get(SettingsStore.SCOPE_GLOBAL, "test", "child" + i)).contains("v" + i);
            }
            store.put(SettingsStore.SCOPE_GLOBAL, "test", "after", "v99");
            assertThat(store.get(SettingsStore.SCOPE_GLOBAL, "test", "before")).contains("v0");
            assertThat(store.get(SettingsStore.SCOPE_GLOBAL, "test", "after")).contains("v99");
        }
    }

    @Test
    void schemaTablesUseExpectedNames(@TempDir Path tempDir) throws Exception {
        Path configDir = tempDir.resolve("cfg");
        try (SettingsStore store = new SettingsStore(locator(configDir))) {
            store.initialize();
            String base = configDir.resolve("settings.db").toAbsolutePath().toString();
            try (Connection c = DriverManager.getConnection(
                    "jdbc:h2:file:" + base + ";DB_CLOSE_ON_EXIT=FALSE", "sa", "");
                 PreparedStatement ps = c.prepareStatement(
                         "SELECT table_name FROM information_schema.tables "
                                 + "WHERE table_schema = 'PUBLIC' ORDER BY table_name")) {
                var rs = ps.executeQuery();
                var names = new java.util.ArrayList<String>();
                while (rs.next()) {
                    names.add(rs.getString(1));
                }
                assertThat(names).containsExactly("_JTABULAR_CONNECTION_", "_JTABULAR_DRIVER_",
                        "_JTABULAR_META_", "_JTABULAR_SECRET_", "_JTABULAR_SETTING_",
                        "_JTABULAR_STYLE_RULE_");
            }
        }
    }
}
