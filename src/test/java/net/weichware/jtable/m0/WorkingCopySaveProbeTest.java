package net.weichware.jtable.m0;

import net.weichware.jtable.security.Sha256;
import net.weichware.jtable.storage.H2Urls;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** M0 checklist item 3: working-copy Save prototype, failure handling, locks, kill -9. */
class WorkingCopySaveProbeTest {

    @Test
    void openCopyEditSaveReplacesTargetAtomically(@TempDir Path tempDir) throws Exception {
        Path original = tempDir.resolve("data.jtab.mv.db");
        createDatabase(original, "original-row");
        String originalHash = Sha256.hashHex(original);

        Path workspaceRoot = tempDir.resolve("workspaces");
        Files.createDirectories(workspaceRoot);
        Path workspaceDir = workspaceRoot.resolve("ws-save");
        Files.createDirectories(workspaceDir);
        Path workspaceFile = workspaceDir.resolve("workspace.mv.db");
        Files.copy(original, workspaceFile);
        String url = H2Urls.fileUrl(workspaceFile, true);
        try (Connection c = DriverManager.getConnection(url, "sa", "");
             Statement st = c.createStatement()) {
            st.execute("INSERT INTO note VALUES ('edited-in-workspace')");
        }
        assertThat(Sha256.hashHex(original)).isEqualTo(originalHash);

        saveWorkingCopy(url, workspaceFile, original);

        assertThat(Sha256.hashHex(original)).isNotEqualTo(originalHash);
        try (Connection c = DriverManager.getConnection(H2Urls.fileUrl(original, true), "sa", "");
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT v FROM note ORDER BY v")) {
            List<String> values = new ArrayList<>();
            while (rs.next()) {
                values.add(rs.getString(1));
            }
            assertThat(values).containsExactly("edited-in-workspace", "original-row");
        }
        // No temporary files left in the target directory.
        try (Stream<Path> files = Files.list(tempDir)) {
            assertThat(files.map(p -> p.getFileName().toString()).toList())
                    .noneMatch(name -> name.contains(".tmp-") || name.endsWith(".bak"));
        }
    }

    @Test
    void readOnlyTargetDirectoryFailsAndWorkspaceRemainsUsable(@TempDir Path tempDir) throws Exception {
        Path targetDir = tempDir.resolve("readonly");
        Files.createDirectories(targetDir);
        Path original = targetDir.resolve("data.jtab.mv.db");
        createDatabase(original, "original-row");
        String originalHash = Sha256.hashHex(original);

        Path workspaceDir = tempDir.resolve("ws");
        Files.createDirectories(workspaceDir);
        Path workspaceFile = workspaceDir.resolve("workspace.mv.db");
        Files.copy(original, workspaceFile);
        String url = H2Urls.fileUrl(workspaceFile, true);
        try (Connection c = DriverManager.getConnection(url, "sa", "");
             Statement st = c.createStatement()) {
            st.execute("INSERT INTO note VALUES ('unsaved-edit')");
        }

        try {
            Files.setPosixFilePermissions(targetDir, PosixFilePermissions.fromString("r-xr-xr-x"));
            assertThatThrownBy(() -> saveWorkingCopy(url, workspaceFile, original))
                    .isInstanceOf(IOException.class);
        } finally {
            Files.setPosixFilePermissions(targetDir, PosixFilePermissions.fromString("rwxr-xr-x"));
        }

        assertThat(Sha256.hashHex(original)).isEqualTo(originalHash);
        // Workspace was reopened after the failed Save and still contains the unsaved edit.
        try (Connection c = DriverManager.getConnection(H2Urls.fileUrl(workspaceFile, true), "sa", "");
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM note WHERE v = 'unsaved-edit'")) {
            rs.next();
            assertThat(rs.getInt(1)).isEqualTo(1);
        }
        try (Stream<Path> files = Files.list(targetDir)) {
            assertThat(files.map(p -> p.getFileName().toString()).toList())
                    .noneMatch(name -> name.contains(".tmp-"));
        }
    }

    @Test
    void sidecarLockRefusesSecondJvmOpen(@TempDir Path tempDir) throws Exception {
        Path target = tempDir.resolve("cross-jvm.jtab.mv.db");
        createDatabase(target, "original-row");
        Path ready = tempDir.resolve("lock-ready");
        Process process = new ProcessBuilder(
                ProcessRunner.javaExecutable(), "-Djava.awt.headless=true",
                "-cp", ProcessRunner.classpath(),
                LockHolderChildMain.class.getName(), target.toString(), ready.toString())
                .redirectErrorStream(true)
                .start();
        try {
            awaitFile(ready);
            assertThatThrownBy(() -> SidecarLock.acquire(target))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("already open in another jtabular instance");
        } finally {
            process.destroyForcibly();
            process.waitFor();
        }
        // Once the other JVM dies, the OS releases the lock and this instance can acquire it.
        try (SidecarLock acquired = SidecarLock.acquire(target)) {
            assertThat(acquired).isNotNull();
        }
    }

    @Test
    void sidecarLockRefusesSecondOpenAndSaveAsTarget(@TempDir Path tempDir) throws Exception {
        Path target = tempDir.resolve("locked.jtab.mv.db");
        createDatabase(target, "original-row");
        String hash = Sha256.hashHex(target);

        SidecarLock first = SidecarLock.acquire(target);
        try {
            assertThatThrownBy(() -> SidecarLock.acquire(target))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("already open in another jtabular instance");
            // Save As to a locked target is refused before touching the target.
            assertThatThrownBy(() -> {
                try (SidecarLock ignored = SidecarLock.acquire(target)) {
                    // unreachable
                }
            }).isInstanceOf(IOException.class);
            assertThat(Sha256.hashHex(target)).isEqualTo(hash);
        } finally {
            first.close();
        }
        // Lock file is empty, stays on disk, and is reusable.
        Path lockFile = Path.of(H2Urls.basePathString(target) + ".lock");
        assertThat(lockFile).exists();
        assertThat(Files.size(lockFile)).isZero();
        try (SidecarLock second = SidecarLock.acquire(target)) {
            assertThat(second).isNotNull();
            assertThat(Files.size(lockFile)).isZero();
        }
    }

    @Test
    void kill9BeforeSaveLeavesOriginalUntouchedAndCleanupRemovesStaleWorkspace(@TempDir Path tempDir)
            throws Exception {
        Path original = tempDir.resolve("crash.jtab.mv.db");
        createDatabase(original, "original-row");
        String originalHash = Sha256.hashHex(original);
        Path workspaceRoot = tempDir.resolve("workspaces");
        Files.createDirectories(workspaceRoot);
        Path marker = tempDir.resolve("marker");
        Path ready = tempDir.resolve("ready");

        Process process = new ProcessBuilder(
                ProcessRunner.javaExecutable(), "-Djava.awt.headless=true",
                "-cp", ProcessRunner.classpath(),
                KillBeforeSaveChildMain.class.getName(),
                original.toString(), workspaceRoot.toString(), marker.toString(), ready.toString())
                .redirectErrorStream(true)
                .start();
        try {
            awaitFile(ready);
            Path staleWorkspace = Path.of(Files.readString(marker));
            assertThat(staleWorkspace).exists();
            // Also create a live workspace whose app lock is held by this process.
            Path liveWorkspace = Files.createDirectory(workspaceRoot.resolve("ws-live"));
            try (FileChannel liveChannel = FileChannel.open(liveWorkspace.resolve("app.lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock liveLock = liveChannel.lock()) {
                process.destroyForcibly();
                assertThat(process.waitFor()).isNotZero();
                assertThat(Sha256.hashHex(original)).isEqualTo(originalHash);

                List<Path> deleted = cleanupStaleWorkspaces(workspaceRoot);
                assertThat(deleted).containsExactly(staleWorkspace);
                assertThat(staleWorkspace).doesNotExist();
                assertThat(liveWorkspace).exists();
                assertThat(liveLock.isValid()).isTrue();
            }
        } finally {
            process.destroyForcibly();
            process.waitFor();
        }
    }

    @Test
    void atomicReplaceFallbackRestoresOriginalOnFailure() throws Exception {
        Path dir = Files.createTempDirectory("atomic-test");
        try {
            Path target = dir.resolve("data.jtab.mv.db");
            Path temp = dir.resolve(".data.jtab.mv.db.tmp-1");
            Files.writeString(target, "OLD");
            Files.writeString(temp, "NEW");

            // Fallback path when the filesystem does not support ATOMIC_MOVE.
            replaceWithFallback(temp, target, (src, dst, options) -> {
                for (CopyOption option : options) {
                    if (option == StandardCopyOption.ATOMIC_MOVE) {
                        throw new AtomicMoveNotSupportedException(src.toString(), dst.toString(), "simulated");
                    }
                }
                Files.move(src, dst, options);
            });
            assertThat(Files.readString(target)).isEqualTo("NEW");
            assertThat(dir.resolve("data.jtab.mv.db.bak")).doesNotExist();

            // Failure while moving temp into place restores the original from .bak.
            Files.writeString(target, "OLD2");
            Files.writeString(temp, "NEW2");
            assertThatThrownBy(() -> replaceWithFallback(temp, target, (src, dst, options) -> {
                for (CopyOption option : options) {
                    if (option == StandardCopyOption.ATOMIC_MOVE) {
                        throw new AtomicMoveNotSupportedException(src.toString(), dst.toString(), "simulated");
                    }
                }
                throw new IOException("simulated move failure");
            })).isInstanceOf(IOException.class).hasMessageContaining("simulated move failure");
            assertThat(Files.readString(target)).isEqualTo("OLD2");
            assertThat(dir.resolve("data.jtab.mv.db.bak")).doesNotExist();

            // Windows may report a broader IOException (e.g. AccessDeniedException/FileAlreadyExists)
            // instead of AtomicMoveNotSupportedException when replacing an existing target.
            Files.writeString(target, "OLD3");
            Files.writeString(temp, "NEW3");
            replaceWithFallback(temp, target, (src, dst, options) -> {
                for (CopyOption option : options) {
                    if (option == StandardCopyOption.ATOMIC_MOVE) {
                        throw new AccessDeniedException(dst.toString());
                    }
                }
                Files.move(src, dst, options);
            });
            assertThat(Files.readString(target)).isEqualTo("NEW3");
            assertThat(dir.resolve("data.jtab.mv.db.bak")).doesNotExist();
        } finally {
            deleteRecursively(dir);
        }
    }

    @Test
    void freeSpaceRequirementUsesSourceSizePlusMargin() throws Exception {
        long mb = 1024L * 1024;
        // 100 MB source: 10% = 10 MB, margin = max(64 MB, 10 MB) = 64 MB -> requires 164 MB.
        assertThat(requiredFreeSpace(100 * mb)).isEqualTo(164 * mb);
        // 1 GB source: 10% = 102.4 MB > 64 MB -> requires 1.1 GB.
        assertThat(requiredFreeSpace(1024 * mb)).isEqualTo(1024 * mb + (long) Math.ceil(1024 * mb * 0.10));
        assertThat(requiredFreeSpace(1024 * mb)).isEqualTo(1024 * mb + 107_374_183L);
    }

    @Test
    void freeSpaceCheckRejectsInsufficientSpaceWithClearMessage(@TempDir Path tempDir) throws Exception {
        long mb = 1024L * 1024;
        long requiredBytes = requiredFreeSpace(100 * mb);
        assertThatThrownBy(() -> ensureFreeSpace(tempDir, 100 * mb, () -> 163 * mb))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("Not enough free space")
                .hasMessageContaining("required " + requiredBytes + " bytes");
        ensureFreeSpace(tempDir, 100 * mb, () -> 200 * mb);
    }

    // ---- Prototype helpers (production versions arrive in M1 storage) ----

    private static void createDatabase(Path file, String originalValue) throws Exception {
        String url = H2Urls.fileUrl(file, false);
        try (Connection c = DriverManager.getConnection(url, "sa", "");
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE note(v VARCHAR(100))");
            st.execute("INSERT INTO note VALUES ('" + originalValue + "')");
            st.execute("SHUTDOWN");
        }
    }

    private static void saveWorkingCopy(String workspaceUrl, Path workspaceFile, Path target) throws Exception {
        ensureFreeSpace(target.toAbsolutePath().getParent(), Files.size(workspaceFile),
                () -> {
                    try {
                        return Files.getFileStore(target.toAbsolutePath().getParent()).getUsableSpace();
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                });
        // 1. SHUTDOWN working DB to flush and close the file.
        try (Connection admin = DriverManager.getConnection(workspaceUrl, "sa", "")) {
            try (Statement st = admin.createStatement()) {
                st.execute("SHUTDOWN");
            }
        } catch (Exception e) {
            if (Files.exists(workspaceFile)) {
                reopenCheck(workspaceFile);
            }
            throw new IOException("Save failed during SHUTDOWN: " + e.getMessage(), e);
        }
        // 2. Copy to sibling temp in target dir, fsync, atomic replace, fsync dir.
        Path temp = target.resolveSibling("." + target.getFileName() + ".tmp-" + UUID.randomUUID());
        try {
            Files.copy(workspaceFile, temp, StandardCopyOption.REPLACE_EXISTING);
            forceFile(temp);
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            forceDirectory(target.toAbsolutePath().getParent());
        } catch (Exception e) {
            Files.deleteIfExists(temp);
            // Reopen workspace and verify data is usable.
            reopenCheck(workspaceFile);
            throw new IOException("Save failed: " + e.getMessage(), e);
        }
    }

    private static void reopenCheck(Path workspaceFile) throws Exception {
        try (Connection c = DriverManager.getConnection(H2Urls.fileUrl(workspaceFile, true), "sa", "");
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM note")) {
            assertThat(rs.next()).isTrue();
        }
    }

    private static void forceFile(Path file) throws IOException {
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.WRITE)) {
            ch.force(true);
        }
    }

    private static void forceDirectory(Path dir) {
        try (FileChannel ch = FileChannel.open(dir, StandardOpenOption.READ)) {
            ch.force(true);
        } catch (IOException | UnsupportedOperationException ignored) {
            // Directory fsync is best-effort/unsupported on some platforms.
        }
    }

    @FunctionalInterface
    interface MoveOp {
        void move(Path src, Path dst, CopyOption... options) throws IOException;
    }

    static void replaceWithFallback(Path temp, Path target, MoveOp moveOp) throws IOException {
        try {
            moveOp.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return;
        } catch (IOException e) {
            // Windows/some filesystems may reject atomic replace with AtomicMoveNotSupportedException
            // or another IOException (e.g. AccessDeniedException/FileAlreadyExistsException when the
            // target exists). Fall back to: target -> .bak, temp -> target, delete .bak.
        }
        Path backup = target.resolveSibling(target.getFileName() + ".bak");
        boolean hadTarget = Files.exists(target);
        if (hadTarget) {
            Files.move(target, backup, StandardCopyOption.REPLACE_EXISTING);
        }
        try {
            moveOp.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException moveFailure) {
            if (hadTarget) {
                try {
                    Files.move(backup, target, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException restoreFailure) {
                    moveFailure.addSuppressed(restoreFailure);
                }
            }
            throw moveFailure;
        }
        if (hadTarget) {
            Files.deleteIfExists(backup);
        }
    }

    static long requiredFreeSpace(long sourceDbSize) {
        long tenPercent = (long) Math.ceil(sourceDbSize * 0.10);
        return sourceDbSize + Math.max(64L * 1024 * 1024, tenPercent);
    }

    static void ensureFreeSpace(Path destinationDir, long sourceDbSize, LongSupplier usableSpace) throws IOException {
        long required = requiredFreeSpace(sourceDbSize);
        long usable = usableSpace.getAsLong();
        if (usable < required) {
            throw new IOException("Not enough free space in " + destinationDir + ": required " + required
                    + " bytes, available " + usable + " bytes");
        }
    }

    static final class SidecarLock implements AutoCloseable {
        private final FileChannel channel;
        private final FileLock lock;

        private SidecarLock(FileChannel channel, FileLock lock) {
            this.channel = channel;
            this.lock = lock;
        }

        static SidecarLock acquire(Path dataFile) throws IOException {
            Path lockFile = Path.of(H2Urls.basePathString(dataFile) + ".lock");
            FileChannel channel = FileChannel.open(lockFile,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            FileLock lock;
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException e) {
                channel.close();
                throw new IOException("Project file is already open in another jtabular instance: "
                        + dataFile, e);
            }
            if (lock == null) {
                channel.close();
                throw new IOException("Project file is already open in another jtabular instance: "
                        + dataFile);
            }
            return new SidecarLock(channel, lock);
        }

        @Override
        public void close() throws IOException {
            try {
                lock.release();
            } finally {
                channel.close();
            }
        }
    }

    private static List<Path> cleanupStaleWorkspaces(Path workspaceRoot) throws IOException {
        List<Path> deleted = new ArrayList<>();
        try (Stream<Path> dirs = Files.list(workspaceRoot)) {
            for (Path dir : dirs.filter(Files::isDirectory).toList()) {
                Path lockFile = dir.resolve("app.lock");
                if (!Files.exists(lockFile)) {
                    continue; // not a workspace
                }
                boolean stale = false;
                try (FileChannel ch = FileChannel.open(lockFile,
                        StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
                    FileLock lock;
                    try {
                        lock = ch.tryLock();
                    } catch (OverlappingFileLockException e) {
                        continue; // live in this JVM
                    }
                    if (lock == null) {
                        continue; // live in another JVM
                    }
                    try (lock) {
                        stale = true;
                    }
                }
                // Channel/lock closed before deleting so Windows can remove directory contents.
                if (stale) {
                    try {
                        deleteRecursively(dir);
                        deleted.add(dir);
                    } catch (IOException ignored) {
                        // best-effort cleanup; retried next launch
                    }
                }
            }
        }
        return deleted;
    }

    private static void deleteRecursively(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted((a, b) -> b.getNameCount() - a.getNameCount()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static void awaitFile(Path file) throws Exception {
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (!Files.exists(file)) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting for " + file);
            }
            Thread.sleep(20);
        }
    }
}
