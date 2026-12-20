package net.weichware.jtable.storage;

import java.io.IOException;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Free-space checks and atomic-replace-with-fallback used by Save. */
public final class StorageFiles {

    private StorageFiles() {
    }

    /** Requires source size + max(64 MB, 10% of source). */
    public static long requiredFreeSpace(long sourceDbSize) {
        long tenPercent = (long) Math.ceil(sourceDbSize * 0.10);
        return sourceDbSize + Math.max(64L * 1024 * 1024, tenPercent);
    }

    public static void ensureFreeSpace(StorageOperations ops, Path destinationDir, long sourceDbSize)
            throws IOException {
        long required = requiredFreeSpace(sourceDbSize);
        long usable = ops.usableSpace(destinationDir);
        if (usable < required) {
            throw new IOException("Not enough free space in " + destinationDir + ": required " + required
                    + " bytes, available " + usable + " bytes");
        }
    }

    /**
     * Atomically moves {@code temp} onto {@code target}; if atomic replace is unsupported or
     * rejected (as on Windows when the target exists), falls back to target -> .bak,
     * temp -> target, delete .bak and restores the original on failure.
     */
    public static void replaceWithFallback(StorageOperations ops, Path temp, Path target) throws IOException {
        Path parent = target.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try {
            ops.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            ops.forceDirectory(parent);
            return;
        } catch (IOException atomicFailure) {
            // Fall through to the portable backup/swap path.
        }

        Path backup = target.resolveSibling(target.getFileName() + ".bak");
        boolean hadTarget = Files.exists(target);
        if (hadTarget) {
            try {
                Files.move(target, backup, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException backupFailure) {
                // Target was not moved; it remains intact.
                throw backupFailure;
            }
        }
        try {
            ops.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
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
        ops.forceDirectory(parent);
    }
}
