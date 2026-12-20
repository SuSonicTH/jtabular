package net.weichware.jtable.storage;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * File-system operations used by workspace lifecycle/Save. Injectable so tests can simulate
 * low disk space or non-atomic/broken moves without relying on OS-specific failures.
 */
public interface StorageOperations {

    long usableSpace(Path directory) throws IOException;

    void move(Path source, Path target, CopyOption... options) throws IOException;

    default void forceFile(Path file) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
    }

    default void forceDirectory(Path directory) {
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        } catch (IOException | UnsupportedOperationException | SecurityException ignored) {
            // Directory fsync is best-effort and unsupported on some platforms.
        }
    }

    default void copy(Path source, Path target) throws IOException {
        Files.copy(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    static StorageOperations defaults() {
        return new StorageOperations() {
            @Override
            public long usableSpace(Path directory) throws IOException {
                return Files.getFileStore(directory).getUsableSpace();
            }

            @Override
            public void move(Path source, Path target, CopyOption... options) throws IOException {
                Files.move(source, target, options);
            }
        };
    }
}
