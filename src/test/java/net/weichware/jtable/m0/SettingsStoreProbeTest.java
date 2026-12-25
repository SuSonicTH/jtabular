package net.weichware.jtable.m0;

import com.fasterxml.jackson.databind.node.ObjectNode;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.SettingsStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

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

    @Test
    void initializeCreatesVersionedJsonSettings(@TempDir Path tempDir) throws Exception {
        Path configDir = tempDir.resolve("config-dir");
        try (SettingsStore store = new SettingsStore(locator(configDir))) {
            store.initialize();
            assertThat(configDir.resolve("settings.json")).exists();
            assertThat(configDir.resolve("settings.db.mv.db")).doesNotExist();
            ObjectNode root = store.readSettings();
            assertThat(root.path("schemaVersion").asInt()).isEqualTo(SettingsStore.SCHEMA_VERSION);
            store.putUiBestEffort("theme", "dark");
            assertThat(store.getUi("theme")).contains("dark");
        }
        String text = Files.readString(configDir.resolve("settings.json"));
        assertThat(text).contains("\"schemaVersion\" : 1", "\"theme\" : \"dark\"");
    }

    @Test
    void dataPersistsAcrossStoreInstances(@TempDir Path tempDir) {
        Path configDir = tempDir.resolve("cfg");
        try (SettingsStore store = new SettingsStore(locator(configDir))) {
            store.initialize();
            store.putUiBestEffort("theme", "dark");
        }
        try (SettingsStore store = new SettingsStore(locator(configDir))) {
            store.initialize();
            assertThat(store.getUi("theme")).contains("dark");
        }
    }

    @Test
    void newerSchemaVersionIsRejectedAndNotOverwritten(@TempDir Path tempDir) throws Exception {
        Path configDir = tempDir.resolve("cfg");
        try (SettingsStore store = new SettingsStore(locator(configDir))) {
            store.initialize();
        }
        Path settings = configDir.resolve("settings.json");
        Files.writeString(settings, "{\"schemaVersion\":99,\"future\":true}");
        try (SettingsStore store = new SettingsStore(locator(configDir))) {
            assertThatThrownBy(store::initialize)
                    .isInstanceOf(SettingsStore.SettingsException.class)
                    .hasMessageContaining("newer jtabular");
            assertThat(store.putUiBestEffort("theme", "dark")).isFalse();
        }
        assertThat(Files.readString(settings)).contains("\"schemaVersion\":99");
    }

    @Test
    void concurrentUpdatesDoNotLoseKeys(@TempDir Path tempDir) throws Exception {
        Path configDir = tempDir.resolve("cfg");
        try (SettingsStore store = new SettingsStore(locator(configDir))) {
            store.initialize();
            ExecutorService pool = Executors.newFixedThreadPool(6);
            CountDownLatch start = new CountDownLatch(1);
            try {
                var tasks = new ArrayList<Future<?>>();
                for (int worker = 0; worker < 6; worker++) {
                    int id = worker;
                    tasks.add(pool.submit(() -> {
                        start.await();
                        store.updateSettings(root -> {
                            ObjectNode ui = root.withObject("/ui");
                            for (int i = 0; i < 10; i++) {
                                ui.put("w" + id + "-" + i, "v" + i);
                            }
                            return null;
                        });
                        return null;
                    }));
                }
                start.countDown();
                for (Future<?> task : tasks) {
                    task.get();
                }
            } finally {
                pool.shutdownNow();
            }
            ObjectNode ui = (ObjectNode) store.readSettings().path("ui");
            assertThat(ui.size()).isEqualTo(60);
        }
    }

    @Test
    void corruptDocumentIsReportedAndNeverSilentlyReplacedByAWrite(@TempDir Path tempDir) throws Exception {
        Path configDir = tempDir.resolve("cfg");
        try (SettingsStore store = new SettingsStore(locator(configDir))) {
            store.initialize();
            Path settings = configDir.resolve("settings.json");
            Files.writeString(settings, "{broken");
            assertThat(store.readSettingsWithFallback().path("schemaVersion").asInt())
                    .isEqualTo(SettingsStore.SCHEMA_VERSION);
            assertThat(store.drainReadWarning()).isPresent();
            assertThat(store.putUiBestEffort("theme", "dark")).isFalse();
            assertThat(Files.readString(settings)).isEqualTo("{broken");
        }
    }
}
