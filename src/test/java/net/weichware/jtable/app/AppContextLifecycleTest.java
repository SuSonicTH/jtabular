package net.weichware.jtable.app;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.io.CsvColumnConfig;
import net.weichware.jtable.io.CsvImportConfig;
import net.weichware.jtable.io.CsvTypeSpec;
import net.weichware.jtable.model.TableDdl;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.SwingUtilities;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class AppContextLifecycleTest {

    @Test
    void corruptSettingsDbFallsBackToBuiltinsWithStartupWarning(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        Files.createDirectories(locator.configDir());
        Files.writeString(locator.settingsDbFile(), "not an H2 settings database");
        AppContext context = AppContext.start(locator);
        try {
            assertThat(context.settingsStore().isDegraded()).isTrue();
            assertThat(context.startupWarning()).isNotNull().contains("Settings database unavailable");
            assertThat(context.globalSettings().get(net.weichware.jtable.config.DisplayDefaults.KEY_NULL_DISPLAY))
                    .isEmpty();
            assertThat(context.displayFormats().nullDisplay()).isEmpty();
            // Workspace still usable with built-in snapshot; UI state writes are best-effort no-ops.
            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<String> error = new AtomicReference<>();
            context.createTable(new TableDdl.NewTableSpec("t", List.of(
                    new TableDdl.NewColumn("id", TableDdl.NewColumnType.INTEGER, 0, 0, 0, false, true, true))),
                    err -> {
                        error.set(err);
                        latch.countDown();
                    }, latch::countDown);
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(error.get()).isNull();
            await(() -> !context.isLifecycleBusy());
            assertThat(context.workspace().listTables()).contains(new TableRef("PUBLIC", "t"));
            context.saveUiState("ui.theme", "dark"); // must not throw
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void appContextWiresCreateTableSaveNewOpenAndCsvImportAsync(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        AppContext context = AppContext.start(locator);
        try {
            // async createTable callback + dirty/title state
            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<String> error = new AtomicReference<>();
            TableDdl.NewTableSpec spec = new TableDdl.NewTableSpec("people", List.of(
                    new TableDdl.NewColumn("id", TableDdl.NewColumnType.INTEGER, 0, 0, 0, false, true, true),
                    new TableDdl.NewColumn("name", TableDdl.NewColumnType.VARCHAR, 50, 0, 0, true, false, false)));
            context.createTable(spec, error::set, latch::countDown);
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(error.get()).isNull();
            await(() -> !context.isLifecycleBusy());
            assertThat(context.workspace().isDirty()).isTrue();
            assertThat(context.workspace().listTables()).contains(new TableRef("PUBLIC", "people"));

            // Duplicate createTable reports H2 error and keeps project dirty/usable.
            CountDownLatch dupLatch = new CountDownLatch(1);
            context.createTable(spec, err -> {
                error.set(err);
                dupLatch.countDown();
            }, () -> { });
            assertThat(dupLatch.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(error.get()).contains("already exists");
            await(() -> !context.isLifecycleBusy());

            // Save As via async path writes target, marks clean and records recent files.
            Path target = root.resolve("people.jtab.mv.db");
            CountDownLatch saveLatch = new CountDownLatch(1);
            AtomicReference<String> saveError = new AtomicReference<>();
            context.saveAsync(target, saveLatch::countDown, saveError::set);
            assertThat(saveLatch.await(15, TimeUnit.SECONDS)).isTrue();
            assertThat(saveError.get()).isNull();
            await(() -> !context.isLifecycleBusy());
            assertThat(target).exists();
            assertThat(context.workspace().isDirty()).isFalse();
            assertThat(context.workspace().targetFile()).contains(target.toAbsolutePath().normalize());
            assertThat(context.recentFiles()).contains(target.toAbsolutePath().normalize());

            // New Project creates a fresh memory workspace and discards old unsaved state.
            CountDownLatch newLatch = new CountDownLatch(1);
            AtomicReference<String> newError = new AtomicReference<>();
            context.newProjectAsync(newLatch::countDown, err -> {
                newError.set(err);
                newLatch.countDown();
            });
            assertThat(newLatch.await(15, TimeUnit.SECONDS)).isTrue();
            assertThat(newError.get()).isNull();
            await(() -> !context.isLifecycleBusy());
            assertThat(context.workspace().isDirty()).isFalse();
            assertThat(context.workspace().isMemory()).isTrue();
            assertThat(context.workspace().listTables()).isEmpty();

            // Open saved file via async path copies data and marks clean.
            CountDownLatch openLatch = new CountDownLatch(1);
            AtomicReference<String> openError = new AtomicReference<>();
            context.openProjectAsync(target, openLatch::countDown, err -> {
                openError.set(err);
                openLatch.countDown();
            });
            assertThat(openLatch.await(15, TimeUnit.SECONDS)).isTrue();
            assertThat(openError.get()).isNull();
            await(() -> !context.isLifecycleBusy());
            assertThat(context.workspace().targetFile()).contains(target.toAbsolutePath().normalize());
            assertThat(context.workspace().isDirty()).isFalse();
            assertThat(context.workspace().listTables()).contains(new TableRef("PUBLIC", "people"));

            // Re-opening the file already open in this project replaces it instead of colliding
            // with our own sidecar lock.
            CountDownLatch reopenLatch = new CountDownLatch(1);
            AtomicReference<String> reopenError = new AtomicReference<>();
            context.openProjectAsync(target, reopenLatch::countDown, err -> {
                reopenError.set(err);
                reopenLatch.countDown();
            });
            assertThat(reopenLatch.await(15, TimeUnit.SECONDS)).isTrue();
            assertThat(reopenError.get()).isNull();
            await(() -> !context.isLifecycleBusy());
            assertThat(context.workspace().targetFile()).contains(target.toAbsolutePath().normalize());
            assertThat(context.workspace().isDirty()).isFalse();

            // CSV import async: table appears, dirty becomes true, project promoted to file workspace.
            Path csv = root.resolve("imported.csv");
            Files.writeString(csv, "num,label\n1,alpha\n2,beta\n");
            CsvImportConfig importConfig = new CsvImportConfig(csv, StandardCharsets.UTF_8, ',', '"', false,
                    true, List.of(new CsvColumnConfig("num", CsvTypeSpec.parse("BIGINT"), ""),
                    new CsvColumnConfig("label", CsvTypeSpec.parse("VARCHAR"), "")), "imported");
            CountDownLatch importLatch = new CountDownLatch(1);
            AtomicReference<String> importError = new AtomicReference<>();
            context.importCsvAsync(importConfig, () -> false, rows -> { }, importLatch::countDown,
                    importError::set);
            assertThat(importLatch.await(15, TimeUnit.SECONDS)).isTrue();
            assertThat(importError.get()).isNull();
            await(() -> !context.isLifecycleBusy());
            assertThat(context.workspace().listTables()).contains(new TableRef("PUBLIC", "imported"));
            assertThat(context.workspace().isDirty()).isTrue();
            assertThat(context.workspace().isMemory()).isFalse();

            // Bad open target reports error and keeps the current workspace usable.
            Workspace before = context.workspace();
            CountDownLatch badOpenLatch = new CountDownLatch(1);
            AtomicReference<String> badOpenError = new AtomicReference<>();
            context.openProjectAsync(root.resolve("missing.jtab.mv.db"), badOpenLatch::countDown,
                    err -> {
                        badOpenError.set(err);
                        badOpenLatch.countDown();
                    });
            assertThat(badOpenLatch.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(badOpenError.get()).contains("not found");
            await(() -> !context.isLifecycleBusy());
            assertThat(context.workspace()).isSameAs(before);

            // Failed import reports error and leaves no table; cancellation path too.
            CsvImportConfig badImport = new CsvImportConfig(csv, StandardCharsets.UTF_8, ',', '"', false,
                    true, List.of(new CsvColumnConfig("num", CsvTypeSpec.parse("INTEGER"), "")), "bad");
            CountDownLatch badImportLatch = new CountDownLatch(1);
            AtomicReference<String> badImportError = new AtomicReference<>();
            context.importCsvAsync(badImport, () -> false, rows -> { }, () -> { },
                    err -> {
                        badImportError.set(err);
                        badImportLatch.countDown();
                    });
            assertThat(badImportLatch.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(badImportError.get()).contains("expected 1 field");
            await(() -> !context.isLifecycleBusy());
            assertThat(context.workspace().listTables()).noneMatch(r -> r.name().equals("bad"));
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    private static void await(Check check) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            AtomicReference<Boolean> ok = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> {
                try {
                    ok.set(check.ok());
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            if (Boolean.TRUE.equals(ok.get())) {
                return;
            }
            Thread.sleep(5);
        }
        throw new AssertionError("Timed out waiting for condition");
    }

    @FunctionalInterface
    private interface Check {
        boolean ok() throws Exception;
    }
}
