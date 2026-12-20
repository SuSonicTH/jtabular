package net.weichware.jtable;

import net.weichware.jtable.config.ConfigLocator;

import java.nio.file.Path;
import java.util.Map;

public final class TestSupport {

    private TestSupport() {
    }

    public static ConfigLocator locator(Path root) {
        Path configDir = root.resolve("config");
        Path workspaceDir = root.resolve("workspaces");
        return ConfigLocator.create(
                new ConfigLocator.Environment("Linux", Map.of(), Path.of("/home/tester")),
                root.resolve("jar-dir"),
                false,
                configDir.toString(),
                workspaceDir.toString());
    }
}
