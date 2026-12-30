package net.weichware.jtable.storage;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.DisplayDefaults;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.config.GlobalSettings;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.SchemaIntrospector;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkspaceLifecycleTest {

    private static SettingsStore store(ConfigLocator locator) {
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        return store;
    }

    @Test
    void memoryProjectInitializesMetadataSnapshotPromotesAndSaves(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = store(locator)) {
            GlobalSettings.write(store, java.util.Map.of(DisplayDefaults.KEY_NULL_DISPLAY, "<NULL>"));
            try (Workspace ws = Workspace.createInMemory(locator, store)) {
                assertThat(ws.isMemory()).isTrue();
                assertThat(ws.isDirty()).isFalse();
                ws.withConnection(c -> {
                    createNoteTable(c);
                    insertNote(c, "one");
                    assertThat(MetadataSchema.getMeta(c, "format_version")).isEqualTo(Integer.toString(MetadataSchema.FORMAT_VERSION));
                    List<TableRef> tables = SchemaIntrospector.listTables(c);
                    assertThat(tables).containsExactly(new TableRef("PUBLIC", "NOTE"));
                    assertThat(MetadataSchema.readFileSettings(c).get(DisplayDefaults.KEY_NULL_DISPLAY))
                            .isEqualTo("<NULL>");
                    return null;
                });
                ws.markDirty();
                ws.promoteToFile();
                assertThat(ws.isMemory()).isFalse();
                assertThat(ws.isDirty()).isTrue();
                assertThat(ws.workspaceFile()).exists();
                assertThat(ws.workspaceDir().resolve("promotion.sql")).doesNotExist();
                assertThat(noteValues(ws)).containsExactly("one");

                Path target = root.resolve("out").resolve("sample"); // normalized to sample.jtab.mv.db
                Workspace.SaveResult result = ws.saveAs(target);
                assertThat(result.target()).isEqualTo(root.resolve("out/sample.jtab.mv.db").toAbsolutePath().normalize());
                assertThat(result.target()).exists();
                assertThat(ws.isDirty()).isFalse();
                assertThat(ws.targetFile()).contains(result.target());
                assertThat(ProjectFiles.lockFile(result.target())).exists();
                // Saved file contains data + snapshot settings.
                try (Connection c = DriverManager.getConnection(
                        H2Urls.fileUrl(result.target(), true), "sa", "")) {
                    assertThat(MetadataSchema.getMeta(c, "format_version")).isEqualTo(Integer.toString(MetadataSchema.FORMAT_VERSION));
                    assertThat(MetadataSchema.readFileSettings(c).get(DisplayDefaults.KEY_NULL_DISPLAY))
                            .isEqualTo("<NULL>");
                }
            }
        }
    }

    @Test
    void saveAsUpdatesTargetReleasesOldLockAndReopenCopiesData(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = store(locator)) {
            Path first = root.resolve("first.jtab.mv.db");
            Path second = root.resolve("second.jtab.mv.db");
            try (Workspace ws = Workspace.createInMemory(locator, store)) {
                ws.promoteToFile();
                ws.withConnection(c -> {
                    createNoteTable(c);
                    insertNote(c, "alpha");
                    return null;
                });
                ws.markDirty();
                ws.saveAs(first);
                // Second Save As to a new target releases the first lock.
                ws.withConnection(c -> {
                    insertNote(c, "beta");
                    return null;
                });
                ws.markDirty();
                ws.saveAs(second);
                assertThat(ws.targetFile()).contains(second.toAbsolutePath().normalize());
                try (SidecarLock ignored = SidecarLock.acquire(first)) {
                    assertThat(ignored).isNotNull(); // old lock released
                }
                assertThatThrownBy(() -> SidecarLock.acquire(second))
                        .isInstanceOf(IOException.class)
                        .hasMessageContaining("already open in another jtabular instance");
            }
            // Locks released after close; reopening copies into a fresh workspace and works.
            try (Workspace reopened = Workspace.open(locator, store, second)) {
                assertThat(reopened.isDirty()).isFalse();
                assertThat(reopened.displayName()).isEqualTo("second");
                assertThat(noteValues(reopened)).containsExactlyInAnyOrder("alpha", "beta");
                reopened.withConnection(c -> {
                    insertNote(c, "gamma");
                    return null;
                });
                reopened.markDirty();
                reopened.save();
                assertThat(reopened.isDirty()).isFalse();
            }
            try (Workspace reopened = Workspace.open(locator, store, second)) {
                assertThat(noteValues(reopened)).containsExactlyInAnyOrder("alpha", "beta", "gamma");
            }
        }
    }

    @Test
    void saveFailureLeavesOriginalIntactWorkspaceUsableAndDirty(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = store(locator)) {
            Path target = root.resolve("data.jtab.mv.db");
            try (Workspace ws = Workspace.createInMemory(locator, store)) {
                ws.withConnection(c -> {
                    createNoteTable(c);
                    insertNote(c, "original");
                    return null;
                });
                ws.markDirty();
                ws.saveAs(target);
            }
            String hash = net.weichware.jtable.security.Sha256.hashHex(target);
            StorageOperations failingMove = new StorageOperations() {
                @Override
                public long usableSpace(Path directory) throws IOException {
                    return StorageOperations.defaults().usableSpace(directory);
                }

                @Override
                public void move(Path source, Path targetFile, CopyOption... options) throws IOException {
                    if (targetFile.equals(target.toAbsolutePath().normalize())) {
                        throw new IOException("simulated move failure");
                    }
                    StorageOperations.defaults().move(source, targetFile, options);
                }
            };
            Workspace failing = Workspace.open(locator, store, target, failingMove);
            try {
                failing.withConnection(c -> {
                    insertNote(c, "failing-edit");
                    return null;
                });
                failing.markDirty();
                assertThatThrownBy(() -> failing.saveAs(target))
                        .isInstanceOf(StorageException.class)
                        .hasMessageContaining("Save failed");
                assertThat(net.weichware.jtable.security.Sha256.hashHex(target)).isEqualTo(hash);
                assertThat(failing.isDirty()).isTrue();
                assertThat(noteValues(failing)).containsExactlyInAnyOrder("original", "failing-edit");
                try (var files = Files.list(root)) {
                    assertThat(files.map(p -> p.getFileName().toString()).toList())
                            .noneMatch(n -> n.contains(".tmp-") || n.endsWith(".bak"));
                }
            } finally {
                failing.close();
            }
        }
    }

    @Test
    void openRecoversInterruptedSaveBackupWhenTargetIsMissing(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = store(locator)) {
            Path target = root.resolve("recover.jtab.mv.db");
            try (Workspace ws = Workspace.createInMemory(locator, store)) {
                ws.withConnection(c -> {
                    createNoteTable(c);
                    insertNote(c, "preserved");
                    return null;
                });
                ws.markDirty();
                ws.saveAs(target);
            }
            Path backup = StorageFiles.backupPath(target);
            Files.move(target, backup);
            try (Workspace reopened = Workspace.open(locator, store, target)) {
                assertThat(noteValues(reopened)).containsExactly("preserved");
            }
            assertThat(target).isRegularFile();
            assertThat(backup).doesNotExist();
        }
    }

    @Test
    void freeSpaceFailureAbortsSaveBeforeTouchingTarget(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = store(locator)) {
            Path seed = root.resolve("seed.jtab.mv.db");
            Path target = root.resolve("space.jtab.mv.db");
            try (Workspace ws = Workspace.createInMemory(locator, store)) {
                ws.withConnection(c -> {
                    createNoteTable(c);
                    insertNote(c, "keep");
                    return null;
                });
                ws.markDirty();
                ws.saveAs(seed);
            }
            StorageOperations lowSpace = new StorageOperations() {
                @Override
                public long usableSpace(Path directory) throws IOException {
                    if (directory.toAbsolutePath().normalize().equals(root.toAbsolutePath().normalize())) {
                        return 1024;
                    }
                    return StorageOperations.defaults().usableSpace(directory);
                }

                @Override
                public void move(Path source, Path targetFile, CopyOption... options) throws IOException {
                    StorageOperations.defaults().move(source, targetFile, options);
                }
            };
            try (Workspace low = Workspace.open(locator, store, seed, lowSpace)) {
                low.withConnection(c -> {
                    insertNote(c, "edited");
                    return null;
                });
                low.markDirty();
                assertThatThrownBy(() -> low.saveAs(target))
                        .isInstanceOf(StorageException.class)
                        .hasMessageContaining("Not enough free space");
                assertThat(target).doesNotExist();
                assertThat(low.isDirty()).isTrue();
                assertThat(noteValues(low)).containsExactlyInAnyOrder("keep", "edited");
            }
        }
    }

    @Test
    void staleWorkspaceCleanupRemovesUnlockedAndKeepsLive(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        Path cache = locator.workspaceCacheDir();
        assertThat(cache).isNotNull();
        // Create via a live workspace (its app.lock is held).
        try (Workspace live = Workspace.createInMemory(locator, store(locator))) {
            Path stale = Files.createDirectories(cache.resolve("ws-stale-test"));
            Files.writeString(stale.resolve("app.lock"), "");
            Path liveDir = live.workspaceDir();
            List<Path> deleted = Workspace.cleanupStaleWorkspaces(locator);
            assertThat(deleted).contains(stale);
            assertThat(stale).doesNotExist();
            assertThat(liveDir).exists();
        }
    }

    @Test
    void targetSidecarLockRefusesSecondOpen(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = store(locator)) {
            Path target = root.resolve("locked.jtab.mv.db");
            try (Workspace ws = Workspace.createInMemory(locator, store)) {
                ws.withConnection(c -> {
                    createNoteTable(c);
                    return null;
                });
                ws.markDirty();
                ws.saveAs(target);
                assertThatThrownBy(() -> Workspace.open(locator, store, target))
                        .isInstanceOf(StorageException.class)
                        .hasMessageContaining("already open in another jtabular instance");
            }
            // After close, open succeeds and foreign H2 file without metadata gets snapshot dirty=false.
            try (Workspace reopened = Workspace.open(locator, store, target)) {
                assertThat(reopened.isDirty()).isFalse();
            }
        }
    }

    @Test
    void newerFormatVersionIsRejectedWithoutModifyingWorkspace(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = store(locator)) {
            Path target = root.resolve("newer.jtab.mv.db");
            try (Workspace ws = Workspace.createInMemory(locator, store)) {
                ws.withConnection(c -> {
                    createNoteTable(c);
                    return null;
                });
                ws.markDirty();
                ws.saveAs(target);
            }
            try (Connection c = DriverManager.getConnection(H2Urls.fileUrl(target, true), "sa", "");
                 PreparedStatement ps = c.prepareStatement(
                         "UPDATE _jtabular_meta_ SET meta_value = '99' WHERE meta_key = 'format_version'")) {
                ps.executeUpdate();
                try (Statement st = c.createStatement()) {
                    st.execute("SHUTDOWN");
                }
            }
            String hash = net.weichware.jtable.security.Sha256.hashHex(target);
            assertThatThrownBy(() -> Workspace.open(locator, store, target))
                    .isInstanceOf(StorageException.class)
                    .hasMessageContaining("newer jtabular");
            assertThat(net.weichware.jtable.security.Sha256.hashHex(target)).isEqualTo(hash);
        }
    }

    @Test
    void foreignH2FileWithoutMetadataGetsSnapshotAndStaysClean(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = store(locator)) {
            GlobalSettings.write(store, java.util.Map.of(DisplayDefaults.KEY_NULL_DISPLAY, "NULL!"));
            Path target = root.resolve("foreign.jtab.mv.db");
            try (Connection c = DriverManager.getConnection(H2Urls.fileUrl(target, false), "sa", "");
                 Statement st = c.createStatement()) {
                st.execute("CREATE TABLE t(id INT PRIMARY KEY, v VARCHAR(20))");
                st.execute("INSERT INTO t VALUES (1, 'x')");
                st.execute("SHUTDOWN");
            }
            try (Workspace ws = Workspace.open(locator, store, target)) {
                assertThat(ws.isDirty()).isFalse();
                ws.withConnection(c -> {
                    assertThat(MetadataSchema.getMeta(c, "format_version")).isEqualTo(Integer.toString(MetadataSchema.FORMAT_VERSION));
                    assertThat(MetadataSchema.readFileSettings(c).get(DisplayDefaults.KEY_NULL_DISPLAY))
                            .isEqualTo("NULL!");
                    assertThat(SchemaIntrospector.listTables(c)).hasSize(1);
                    return null;
                });
                assertThat(ws.displayFormats().nullDisplay()).isEqualTo("NULL!");
            }
        }
    }

    @Test
    void legacyCaseCollidingIdentifiersAreRejectedWithoutModifyingSource(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = store(locator)) {
            Path legacy = root.resolve("legacy.jtab.mv.db");
            try (Connection c = DriverManager.getConnection(
                    H2Urls.caseSensitiveFileUrl(legacy, false), "sa", "");
                 Statement st = c.createStatement()) {
                st.execute("CREATE TABLE \"A\" (\"x\" INT)");
                st.execute("CREATE TABLE \"a\" (\"y\" INT)");
                st.execute("SHUTDOWN");
            }
            String hash = net.weichware.jtable.security.Sha256.hashHex(legacy);
            assertThatThrownBy(() -> Workspace.open(locator, store, legacy))
                    .isInstanceOf(StorageException.class)
                    .hasMessageContaining("differ only by letter case");
            assertThat(net.weichware.jtable.security.Sha256.hashHex(legacy)).isEqualTo(hash);
            try (var dirs = Files.list(locator.workspaceCacheDir())) {
                assertThat(dirs.toList()).isEmpty();
            }
        }
    }

    @Test
    void uppercaseProjectSuffixCanBeOpened(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = store(locator)) {
            Path lower = root.resolve("manual.jtab.mv.db");
            try (Workspace ws = Workspace.createInMemory(locator, store)) {
                ws.withConnection(c -> {
                    createNoteTable(c);
                    insertNote(c, "upper");
                    return null;
                });
                ws.markDirty();
                ws.saveAs(lower);
            }
            Path upper = root.resolve("MANUAL.JTAB.MV.DB");
            Files.move(lower, upper);
            assertThat(ProjectFiles.physicalPath(upper)).isEqualTo(upper.toAbsolutePath().normalize());
            assertThat(ProjectFiles.displayName(upper)).isEqualTo("MANUAL");
            try (Workspace ws = Workspace.open(locator, store, upper)) {
                assertThat(noteValues(ws)).containsExactly("upper");
            }
        }
    }

    @Test
    void corruptFileFailsCleanlyAndReleasesLockAndWorkspace(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = store(locator)) {
            Path bad = root.resolve("bad.jtab.mv.db");
            Files.writeString(bad, "this is not an H2 database");
            assertThatThrownBy(() -> Workspace.open(locator, store, bad))
                    .isInstanceOf(StorageException.class)
                    .hasMessageContaining("bad.jtab.mv.db");
            // Lock was released; workspace dirs were cleaned.
            try (SidecarLock ignored = SidecarLock.acquire(bad)) {
                assertThat(ignored).isNotNull();
            }
            if (Files.exists(locator.workspaceCacheDir())) {
                try (var dirs = Files.list(locator.workspaceCacheDir())) {
                    assertThat(dirs.toList()).isEmpty();
                }
            }
        }
    }

    @Test
    void closeDiscardsWorkspaceAndLeavesTargetUntouched(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = store(locator)) {
            Path target = root.resolve("orig.jtab.mv.db");
            String hash;
            Path workspaceDir;
            try (Workspace ws = Workspace.createInMemory(locator, store)) {
                ws.withConnection(c -> {
                    createNoteTable(c);
                    insertNote(c, "saved");
                    return null;
                });
                ws.markDirty();
                ws.saveAs(target);
                hash = net.weichware.jtable.security.Sha256.hashHex(target);
                ws.withConnection(c -> {
                    insertNote(c, "unsaved");
                    return null;
                });
                ws.markDirty();
                workspaceDir = ws.workspaceDir();
            }
            assertThat(net.weichware.jtable.security.Sha256.hashHex(target)).isEqualTo(hash);
            assertThat(workspaceDir).doesNotExist();
            // Target reopen still only has saved row.
            try (Workspace read = Workspace.open(locator, store, target)) {
                assertThat(noteValues(read)).containsExactly("saved");
            }
        }
    }

    @Test
    void cancellingRunningFetchDoesNotInterruptSharedFileDatabase(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = store(locator)) {
            Path target = root.resolve("live.jtab.mv.db");
            try (Workspace ws = Workspace.createInMemory(locator, store)) {
                ws.withConnection(c -> {
                    createNoteTable(c);
                    insertNote(c, "saved");
                    return null;
                });
                ws.markDirty();
                ws.saveAs(target);
            }
            try (Workspace ws = Workspace.open(locator, store, target)) {
                CountDownLatch started = new CountDownLatch(1);
                CountDownLatch release = new CountDownLatch(1);
                AtomicBoolean interrupted = new AtomicBoolean();
                AtomicReference<List<String>> values = new AtomicReference<>();
                CountDownLatch finished = new CountDownLatch(1);
                Future<List<String>> future = ws.submitFetch(() -> {
                    started.countDown();
                    try {
                        try {
                            release.await();
                        } catch (InterruptedException e) {
                            interrupted.set(true);
                            Thread.currentThread().interrupt();
                        }
                        // H2 file I/O on an interrupted thread closes the shared MVStore channel.
                        values.set(noteValues(ws));
                        return values.get();
                    } finally {
                        finished.countDown();
                    }
                });
                assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                // Requesting interrupt-style cancellation must not interrupt the running
                // fetch, otherwise the workspace database becomes unreadable.
                future.cancel(true);
                release.countDown();
                assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(interrupted).isFalse();
                assertThat(values.get()).containsExactly("saved");
                assertThat(noteValues(ws)).containsExactly("saved");
            }
        }
    }

    private static void createNoteTable(Connection c) throws java.sql.SQLException {
        try (Statement st = c.createStatement()) {
            st.execute("CREATE TABLE note(v VARCHAR(100))");
        }
    }

    private static void insertNote(Connection c, String value) throws java.sql.SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO note(v) VALUES (?)")) {
            ps.setString(1, value);
            ps.executeUpdate();
        }
    }

    private static List<String> noteValues(Workspace ws) {
        return ws.withConnection(c -> {
            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT v FROM note ORDER BY v")) {
                List<String> values = new java.util.ArrayList<>();
                while (rs.next()) {
                    values.add(rs.getString(1));
                }
                return values;
            }
        });
    }
}
