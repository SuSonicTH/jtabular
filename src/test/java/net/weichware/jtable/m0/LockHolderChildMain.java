package net.weichware.jtable.m0;

import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Child process that holds the project sidecar lock until killed (cross-JVM lock probe). */
public final class LockHolderChildMain {

    private LockHolderChildMain() {
    }

    public static void main(String[] args) throws Exception {
        Path target = Path.of(args[0]);
        Path readyFile = Path.of(args[1]);
        String base = target.toAbsolutePath().normalize().toString();
        if (base.endsWith(".mv.db")) {
            base = base.substring(0, base.length() - ".mv.db".length());
        }
        Path lockFile = Path.of(base + ".lock");
        try (FileChannel channel = FileChannel.open(lockFile,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock lock = channel.lock()) {
            Files.writeString(readyFile, "locked");
            Thread.sleep(Long.MAX_VALUE);
        }
    }
}
