package net.weichware.jtable.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StorageFilesTest {

    @Test
    void atomicReplaceFallbackInstallsNewTargetOnAtomicUnsupportedOrAccessDenied(@TempDir Path dir) throws Exception {
        Path target = dir.resolve("data.jtab.mv.db");
        Path temp = dir.resolve(".data.jtab.mv.db.tmp-1");
        Files.writeString(target, "OLD");
        Files.writeString(temp, "NEW");
        StorageFiles.replaceWithFallback(opsFailingAtomic(AtomicMoveNotSupportedException.class),
                temp, target);
        assertThat(Files.readString(target)).isEqualTo("NEW");
        assertThat(dir.resolve("data.jtab.mv.db.bak")).doesNotExist();
        assertThat(temp).doesNotExist();

        Files.writeString(target, "OLD2");
        Files.writeString(temp, "NEW2");
        StorageFiles.replaceWithFallback(opsFailingAtomic(AccessDeniedException.class), temp, target);
        assertThat(Files.readString(target)).isEqualTo("NEW2");
        assertThat(dir.resolve("data.jtab.mv.db.bak")).doesNotExist();
    }

    @Test
    void fallbackRestoresOriginalWhenMoveIntoTargetFails(@TempDir Path dir) throws Exception {
        Path target = dir.resolve("data.jtab.mv.db");
        Path temp = dir.resolve(".data.jtab.mv.db.tmp-2");
        Files.writeString(target, "ORIGINAL");
        Files.writeString(temp, "NEW");
        StorageOperations ops = new StorageOperations() {
            @Override
            public long usableSpace(Path directory) throws IOException {
                return StorageOperations.defaults().usableSpace(directory);
            }

            @Override
            public void move(Path source, Path targetFile, CopyOption... options) throws IOException {
                for (CopyOption option : options) {
                    if (option == StandardCopyOption.ATOMIC_MOVE) {
                        throw new AtomicMoveNotSupportedException(source.toString(), targetFile.toString(), "sim");
                    }
                }
                if (source.equals(temp)) {
                    throw new IOException("simulated move failure");
                }
                StorageOperations.defaults().move(source, targetFile, options);
            }
        };
        assertThatThrownBy(() -> StorageFiles.replaceWithFallback(ops, temp, target))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("simulated move failure");
        assertThat(Files.readString(target)).isEqualTo("ORIGINAL");
        assertThat(dir.resolve("data.jtab.mv.db.bak")).doesNotExist();
        assertThat(Files.readString(temp)).isEqualTo("NEW"); // caller deletes temp
    }

    @Test
    void uniqueBackupPreservesPreExistingSiblingBak(@TempDir Path dir) throws Exception {
        Path target = dir.resolve("report.csv");
        Path temp = dir.resolve(".report.csv.tmp-3");
        Files.writeString(target, "OLD");
        Files.writeString(temp, "NEW");
        Files.writeString(dir.resolve("report.csv.bak"), "USER-BACKUP");
        StorageFiles.replaceWithUniqueBackup(opsFailingAtomic(AtomicMoveNotSupportedException.class), temp, target);
        assertThat(Files.readString(target)).isEqualTo("NEW");
        assertThat(Files.readString(dir.resolve("report.csv.bak"))).isEqualTo("USER-BACKUP");
        try (var files = Files.list(dir)) {
            assertThat(files.map(p -> p.getFileName().toString()).toList())
                    .noneMatch(n -> n.startsWith(".report.csv.bak-"));
        }
    }

    @Test
    void freeSpaceFormulaAndErrorMessage() throws Exception {
        long mb = 1024L * 1024;
        assertThat(StorageFiles.requiredFreeSpace(100 * mb)).isEqualTo(164 * mb);
        assertThat(StorageFiles.requiredFreeSpace(1024 * mb)).isEqualTo(1024 * mb + 107_374_183L);
        StorageOperations low = new StorageOperations() {
            @Override
            public long usableSpace(Path directory) {
                return 10;
            }

            @Override
            public void move(Path source, Path target, CopyOption... options) {
            }
        };
        assertThatThrownBy(() -> StorageFiles.ensureFreeSpace(low, Path.of("/tmp"), 100 * mb))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("Not enough free space")
                .hasMessageContaining("required " + (164 * mb) + " bytes")
                .hasMessageContaining("available 10 bytes");
    }

    private static StorageOperations opsFailingAtomic(Class<? extends IOException> failureType) {
        return new StorageOperations() {
            @Override
            public long usableSpace(Path directory) throws IOException {
                return StorageOperations.defaults().usableSpace(directory);
            }

            @Override
            public void move(Path source, Path target, CopyOption... options) throws IOException {
                for (CopyOption option : options) {
                    if (option == StandardCopyOption.ATOMIC_MOVE) {
                        try {
                            throw failureType.getConstructor(String.class).newInstance("simulated");
                        } catch (java.lang.reflect.InvocationTargetException e) {
                            if (e.getCause() instanceof IOException io) {
                                throw io;
                            }
                            throw new IOException(e);
                        } catch (ReflectiveOperationException e) {
                            throw new IOException(e);
                        }
                    }
                }
                StorageOperations.defaults().move(source, target, options);
            }
        };
    }
}
