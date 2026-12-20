package net.weichware.jtable.storage;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Sidecar file lock ({@code <name>.jtab.lock}) held while a project file is open or while
 * a Save As target is being written. Never locks the H2 data file itself.
 */
public final class SidecarLock implements AutoCloseable {

    private final FileChannel channel;
    private final FileLock lock;
    private final Path lockFile;
    private boolean closed;

    private SidecarLock(FileChannel channel, FileLock lock, Path lockFile) {
        this.channel = channel;
        this.lock = lock;
        this.lockFile = lockFile;
    }

    public static SidecarLock acquire(Path dataFile) throws IOException {
        Path lockFile = ProjectFiles.lockFile(dataFile);
        Path parent = lockFile.toAbsolutePath().getParent();
        if (parent != null) {
            try {
                java.nio.file.Files.createDirectories(parent);
            } catch (IOException e) {
                throw new IOException("Cannot create project directory " + parent + ": " + e.getMessage(), e);
            }
        }
        FileChannel channel = FileChannel.open(lockFile,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock lock;
        try {
            lock = channel.tryLock();
        } catch (OverlappingFileLockException e) {
            channel.close();
            throw new IOException("Project file is already open in another jtabular instance: " + dataFile, e);
        } catch (IOException e) {
            channel.close();
            throw e;
        }
        if (lock == null) {
            channel.close();
            throw new IOException("Project file is already open in another jtabular instance: " + dataFile);
        }
        return new SidecarLock(channel, lock, lockFile);
    }

    public Path lockFile() {
        return lockFile;
    }

    @Override
    public void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        try {
            if (lock.isValid()) {
                lock.release();
            }
        } finally {
            channel.close();
        }
    }
}
