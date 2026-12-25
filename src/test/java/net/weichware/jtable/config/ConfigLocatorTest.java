package net.weichware.jtable.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ConfigLocatorTest {

    private static final Path HOME = Path.of("/home/tester");
    private static final Path JAR_DIR = Path.of("/opt/tools/jtabular");

    private static ConfigLocator locator(String osName, Map<String, String> env,
                                         Path jarDir, boolean portableFlag,
                                         String configProp, String workspaceProp) {
        return ConfigLocator.create(new ConfigLocator.Environment(osName, env, HOME),
                jarDir, portableFlag, configProp, workspaceProp);
    }

    @Test
    void configPropertyWinsOverPortableAndNative() {
        ConfigLocator locator = locator("Linux", Map.of("XDG_CONFIG_HOME", "/xdg/config"),
                JAR_DIR, true, "/custom/config", null);
        assertThat(locator.configDir()).isEqualTo(Path.of("/custom/config"));
        assertThat(locator.settingsFile()).isEqualTo(Path.of("/custom/config/settings.json"));
        assertThat(locator.isPortable()).isFalse();
    }

    @Test
    void portableFlagUsesJarDirectory() {
        ConfigLocator locator = locator("Linux", Map.of("XDG_CONFIG_HOME", "/xdg/config"),
                JAR_DIR, true, null, null);
        assertThat(locator.configDir()).isEqualTo(JAR_DIR);
        assertThat(locator.settingsFile()).isEqualTo(JAR_DIR.resolve("settings.json"));
        assertThat(locator.isPortable()).isTrue();
    }

    @Test
    void existingPortableSettingsFileAutoDetectsPortableMode(@TempDir Path tempDir) throws Exception {
        Path jarDir = tempDir.resolve("portable dir");
        Files.createDirectories(jarDir);
        Files.createFile(jarDir.resolve("settings.json"));
        ConfigLocator locator = locator("Linux", Map.of(), jarDir, false, null, null);
        assertThat(locator.configDir()).isEqualTo(jarDir.toAbsolutePath().normalize());
        assertThat(locator.isPortable()).isTrue();
    }

    @Test
    void missingPortableSettingsFileDoesNotTriggerPortableMode() {
        ConfigLocator locator = locator("Linux", Map.of(), JAR_DIR, false, null, null);
        assertThat(locator.configDir()).isEqualTo(HOME.resolve(".config/jtabular"));
        assertThat(locator.isPortable()).isFalse();
    }

    @Test
    void posixUsesXdgConfigHomeWhenNonEmpty() {
        ConfigLocator locator = locator("Linux", Map.of("XDG_CONFIG_HOME", "/xdg/config"),
                JAR_DIR, false, null, null);
        assertThat(locator.configDir()).isEqualTo(Path.of("/xdg/config/jtabular"));
    }

    @Test
    void posixFallsBackToDotConfigWhenXdgEmptyOrMissing() {
        assertThat(locator("Linux", Map.of(), JAR_DIR, false, null, null).configDir())
                .isEqualTo(HOME.resolve(".config/jtabular"));
        assertThat(locator("FreeBSD", Map.of("XDG_CONFIG_HOME", ""), JAR_DIR, false, null, null).configDir())
                .isEqualTo(HOME.resolve(".config/jtabular"));
    }

    @Test
    void macUsesApplicationSupport() {
        ConfigLocator locator = locator("Mac OS X", Map.of("XDG_CONFIG_HOME", "/xdg/config"),
                JAR_DIR, false, null, null);
        assertThat(locator.configDir())
                .isEqualTo(HOME.resolve("Library/Application Support/jtabular"));
    }

    @Test
    void windowsUsesAppDataOrHomeFallback() {
        assertThat(locator("Windows 11", Map.of("APPDATA", "C:/Users/me/AppData/Roaming"),
                JAR_DIR, false, null, null).configDir())
                .isEqualTo(Path.of("C:/Users/me/AppData/Roaming/jtabular"));
        assertThat(locator("Windows 11", Map.of(), JAR_DIR, false, null, null).configDir())
                .isEqualTo(HOME.resolve("AppData/Roaming/jtabular"));
    }

    @Test
    void windowsEnvironmentVariableNamesAreCaseInsensitive() {
        assertThat(locator("Windows 11", Map.of("appdata", "C:/Users/me/AppData/Roaming"),
                JAR_DIR, false, null, null).configDir())
                .isEqualTo(Path.of("C:/Users/me/AppData/Roaming/jtabular"));
        assertThat(locator("Windows 11", Map.of("LocalAppData", "C:/Users/me/AppData/Local"),
                JAR_DIR, false, null, null).workspaceCacheDir())
                .isEqualTo(Path.of("C:/Users/me/AppData/Local/jtabular/cache"));
    }

    @Test
    void fromSystemHonorsConfigPropertyOverPortableFlag(@TempDir Path tempDir) {
        String oldConfig = System.getProperty(ConfigLocator.CONFIG_PROPERTY);
        String oldWorkspace = System.getProperty(ConfigLocator.WORKSPACE_PROPERTY);
        try {
            System.clearProperty(ConfigLocator.CONFIG_PROPERTY);
            ConfigLocator portable = ConfigLocator.fromSystem(new String[]{"--portable"});
            assertThat(portable.configDir()).isEqualTo(portable.jarDir());
            assertThat(portable.isPortable()).isTrue();

            System.setProperty(ConfigLocator.CONFIG_PROPERTY, tempDir.toString());
            ConfigLocator overridden = ConfigLocator.fromSystem(new String[]{"--portable"});
            assertThat(overridden.configDir()).isEqualTo(tempDir.toAbsolutePath().normalize());
            assertThat(overridden.isPortable()).isFalse();

            System.clearProperty(ConfigLocator.CONFIG_PROPERTY);
            System.setProperty(ConfigLocator.WORKSPACE_PROPERTY, tempDir.resolve("ws").toString());
            ConfigLocator workspaceOverridden = ConfigLocator.fromSystem(new String[0]);
            assertThat(workspaceOverridden.workspaceCacheDir())
                    .isEqualTo(tempDir.resolve("ws").toAbsolutePath().normalize());
        } finally {
            restoreProperty(ConfigLocator.CONFIG_PROPERTY, oldConfig);
            restoreProperty(ConfigLocator.WORKSPACE_PROPERTY, oldWorkspace);
        }
    }

    private static void restoreProperty(String name, String value) {
        if (value == null) {
            System.clearProperty(name);
        } else {
            System.setProperty(name, value);
        }
    }

    @Test
    void derivedPathsUseConfigDir() {
        ConfigLocator locator = locator("Linux", Map.of(), JAR_DIR, false, "/cfg", null);
        assertThat(locator.driversDir()).isEqualTo(Path.of("/cfg/drivers"));
        assertThat(locator.logsDir()).isEqualTo(Path.of("/cfg/logs"));
        assertThat(locator.logFile()).isEqualTo(Path.of("/cfg/logs/jtabular.log"));
        assertThat(locator.settingsFile()).isEqualTo(Path.of("/cfg/settings.json"));
        assertThat(locator.formatsDir()).isEqualTo(Path.of("/cfg/formats"));
        assertThat(locator.stateDir()).isEqualTo(Path.of("/cfg/state"));
    }

    @Test
    void workspacePropertyWinsOverPlatformCache() {
        ConfigLocator locator = locator("Linux", Map.of("XDG_CACHE_HOME", "/xdg/cache"),
                JAR_DIR, true, null, "/work/cache");
        assertThat(locator.workspaceCacheDir()).isEqualTo(Path.of("/work/cache"));
    }

    @Test
    void posixCacheUsesXdgCacheHomeOrHomeFallback() {
        assertThat(locator("Linux", Map.of("XDG_CACHE_HOME", "/xdg/cache"),
                JAR_DIR, false, null, null).workspaceCacheDir())
                .isEqualTo(Path.of("/xdg/cache/jtabular"));
        assertThat(locator("Linux", Map.of("XDG_CACHE_HOME", ""),
                JAR_DIR, false, null, null).workspaceCacheDir())
                .isEqualTo(HOME.resolve(".cache/jtabular"));
        assertThat(locator("Linux", Map.of(), JAR_DIR, false, null, null).workspaceCacheDir())
                .isEqualTo(HOME.resolve(".cache/jtabular"));
    }

    @Test
    void portableModeDoesNotMoveWorkspaceCache() {
        ConfigLocator locator = locator("Linux", Map.of("XDG_CACHE_HOME", "/xdg/cache"),
                JAR_DIR, true, null, null);
        assertThat(locator.configDir()).isEqualTo(JAR_DIR);
        assertThat(locator.workspaceCacheDir()).isEqualTo(Path.of("/xdg/cache/jtabular"));
    }

    @Test
    void macAndWindowsCachePaths() {
        assertThat(locator("Mac OS X", Map.of(), JAR_DIR, false, null, null).workspaceCacheDir())
                .isEqualTo(HOME.resolve("Library/Caches/jtabular"));
        assertThat(locator("Windows 11", Map.of("LOCALAPPDATA", "C:/Users/me/AppData/Local"),
                JAR_DIR, false, null, null).workspaceCacheDir())
                .isEqualTo(Path.of("C:/Users/me/AppData/Local/jtabular/cache"));
        assertThat(locator("Windows 11", Map.of(), JAR_DIR, false, null, null).workspaceCacheDir())
                .isEqualTo(HOME.resolve("AppData/Local/jtabular/cache"));
    }

    @Test
    void returnedPathsAreAbsoluteAndNormalized() {
        ConfigLocator locator = locator("Linux", Map.of(), Path.of("relative/jar"), false,
                "relative/cfg", "relative/cache");
        assertThat(locator.configDir().isAbsolute()).isTrue();
        assertThat(locator.configDir().normalize()).isEqualTo(locator.configDir());
        assertThat(locator.workspaceCacheDir().isAbsolute()).isTrue();
        assertThat(locator.settingsFile().isAbsolute()).isTrue();
    }
}
