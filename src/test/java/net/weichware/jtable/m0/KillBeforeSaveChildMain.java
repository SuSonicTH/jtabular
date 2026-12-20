package net.weichware.jtable.m0;

import net.weichware.jtable.storage.H2Urls;

import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

/**
 * Child process for the kill -9 test: opens a working copy, holds the workspace liveness
 * lock, edits the working DB and then sleeps until killed. Never saves.
 */
public final class KillBeforeSaveChildMain {

    private KillBeforeSaveChildMain() {
    }

    public static void main(String[] args) throws Exception {
        Path original = Path.of(args[0]);
        Path workspaceRoot = Path.of(args[1]);
        Path markerFile = Path.of(args[2]);
        Path readyFile = Path.of(args[3]);

        Path workspaceDir = Files.createTempDirectory(workspaceRoot, "ws-");
        FileChannel appLockChannel = FileChannel.open(workspaceDir.resolve("app.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock appLock = appLockChannel.tryLock();
        if (appLock == null) {
            throw new IllegalStateException("Could not lock app.lock");
        }
        Files.writeString(markerFile, workspaceDir.toString());
        Path workspaceFile = workspaceDir.resolve("workspace.mv.db");
        Files.copy(original, workspaceFile);
        String url = H2Urls.fileUrl(workspaceFile, true);
        try (Connection c = DriverManager.getConnection(url, "sa", "");
             Statement st = c.createStatement()) {
            st.execute("INSERT INTO note VALUES ('edited-before-crash')");
        }
        Files.writeString(readyFile, "edited");
        // Keep the lock and wait to be killed (no Save, no clean shutdown).
        Thread.sleep(Long.MAX_VALUE);
    }
}
