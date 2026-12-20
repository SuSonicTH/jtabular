package net.weichware.jtable.config;

import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;

/**
 * Resolves OS-specific configuration, settings database, log and workspace locations.
 *
 * <p>Returned paths are normalized; on real platforms they resolve to absolute paths
 * (injected Windows-style drive paths on a non-Windows test host keep their drive form).
 * Platform detection and environment variables are injectable so Windows/macOS rules
 * can be unit-tested on any OS.</p>
 */
public final class ConfigLocator {

    public static final String CONFIG_PROPERTY = "jtabular.config";
    public static final String WORKSPACE_PROPERTY = "jtabular.workspaceDir";
    public static final String PORTABLE_FLAG = "--portable";
    public static final String SETTINGS_DB_PHYSICAL_NAME = "settings.db.mv.db";

    private final Environment environment;
    private final Path jarDir;
    private final boolean portableFlag;
    private final Path configOverride;
    private final Path workspaceOverride;

    public enum Platform {
        WINDOWS, MAC, POSIX
    }

    /**
     * Injectable environment for tests.
     *
     * @param osName   value of {@code os.name}
     * @param env      environment variables
     * @param userHome user home directory (normally {@code user.home})
     */
    public record Environment(String osName, Map<String, String> env, Path userHome) {
        public Environment {
            Objects.requireNonNull(osName, "osName");
            env = env == null ? Map.of() : Map.copyOf(env);
            Objects.requireNonNull(userHome, "userHome");
        }

        public Platform platform() {
            return platformOf(osName);
        }
    }

    private ConfigLocator(Environment environment,
                          Path jarDir,
                          boolean portableFlag,
                          Path configOverride,
                          Path workspaceOverride) {
        this.environment = Objects.requireNonNull(environment, "environment");
        this.jarDir = Objects.requireNonNull(jarDir, "jarDir").toAbsolutePath().normalize();
        this.portableFlag = portableFlag;
        this.configOverride = configOverride == null ? null : configOverride.toAbsolutePath().normalize();
        this.workspaceOverride = workspaceOverride == null ? null : workspaceOverride.toAbsolutePath().normalize();
    }

    /** Builds a locator from the current JVM/system properties/arguments. */
    public static ConfigLocator fromSystem(String[] args) {
        String userHome = System.getProperty("user.home", ".");
        Environment environment = new Environment(
                System.getProperty("os.name", ""),
                System.getenv(),
                Path.of(userHome));
        boolean portable = false;
        if (args != null) {
            for (String arg : args) {
                if (PORTABLE_FLAG.equals(arg)) {
                    portable = true;
                    break;
                }
            }
        }
        return new ConfigLocator(
                environment,
                detectJarDir(),
                portable,
                pathProperty(CONFIG_PROPERTY),
                pathProperty(WORKSPACE_PROPERTY));
    }

    /** Creates a locator with fully injected inputs (tests). */
    public static ConfigLocator create(Environment environment,
                                       Path jarDir,
                                       boolean portableFlag,
                                       String configProperty,
                                       String workspaceProperty) {
        return new ConfigLocator(
                environment,
                jarDir,
                portableFlag,
                isNonBlank(configProperty) ? Path.of(configProperty) : null,
                isNonBlank(workspaceProperty) ? Path.of(workspaceProperty) : null);
    }

    public Platform platform() {
        return environment.platform();
    }

    public Path jarDir() {
        return jarDir;
    }

    public Path configDir() {
        if (configOverride != null) {
            return configOverride;
        }
        if (portableFlag || isPortableInstall(jarDir)) {
            return jarDir;
        }
        return nativeConfigDir();
    }

    public boolean isPortable() {
        return configOverride == null && (portableFlag || isPortableInstall(jarDir));
    }

    public Path settingsDbFile() {
        return configDir().resolve(SETTINGS_DB_PHYSICAL_NAME);
    }

    /** H2 base path for the settings DB (no {@code .mv.db} suffix). */
    public Path settingsDbBasePath() {
        return configDir().resolve("settings.db");
    }

    public Path driversDir() {
        return configDir().resolve("drivers");
    }

    public Path logsDir() {
        return configDir().resolve("logs");
    }

    public Path logFile() {
        return logsDir().resolve("jtabular.log");
    }

    /** Root directory for working-copy workspaces (independent of portable config). */
    public Path workspaceCacheDir() {
        if (workspaceOverride != null) {
            return workspaceOverride;
        }
        return finishPath(switch (platform()) {
            case MAC -> home().resolve("Library").resolve("Caches").resolve("jtabular");
            case WINDOWS -> windowsLocalAppData().resolve("jtabular").resolve("cache");
            case POSIX -> xdgDir("XDG_CACHE_HOME", home().resolve(".cache")).resolve("jtabular");
        });
    }

    private Path nativeConfigDir() {
        return finishPath(switch (platform()) {
            case MAC -> home().resolve("Library").resolve("Application Support").resolve("jtabular");
            case WINDOWS -> windowsAppData().resolve("jtabular");
            case POSIX -> xdgDir("XDG_CONFIG_HOME", home().resolve(".config")).resolve("jtabular");
        });
    }

    private Path home() {
        return environment.userHome().toAbsolutePath().normalize();
    }

    private Path finishPath(Path path) {
        return platform() == Platform.WINDOWS
                ? path.normalize()
                : path.toAbsolutePath().normalize();
    }

    private String env(String name) {
        Map<String, String> env = environment.env();
        String value = env.get(name);
        if (value == null && platform() == Platform.WINDOWS) {
            for (Map.Entry<String, String> entry : env.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(name)) {
                    return entry.getValue();
                }
            }
        }
        return value;
    }

    private Path xdgDir(String variable, Path fallback) {
        String value = env(variable);
        if (isNonBlank(value)) {
            return Path.of(value);
        }
        return fallback;
    }

    private Path windowsAppData() {
        String appData = env("APPDATA");
        if (isNonBlank(appData)) {
            return Path.of(appData);
        }
        return home().resolve("AppData").resolve("Roaming");
    }

    private Path windowsLocalAppData() {
        String localAppData = env("LOCALAPPDATA");
        if (isNonBlank(localAppData)) {
            return Path.of(localAppData);
        }
        return home().resolve("AppData").resolve("Local");
    }

    private static Path pathProperty(String name) {
        String value = System.getProperty(name);
        return isNonBlank(value) ? Path.of(value) : null;
    }

    private static boolean isPortableInstall(Path jarDir) {
        return Files.isRegularFile(jarDir.resolve(SETTINGS_DB_PHYSICAL_NAME));
    }

    private static boolean isNonBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static Platform platformOf(String osName) {
        if (osName.startsWith("Windows")) {
            return Platform.WINDOWS;
        }
        if (osName.startsWith("Mac")) {
            return Platform.MAC;
        }
        return Platform.POSIX;
    }

    private static Path detectJarDir() {
        try {
            var location = ConfigLocator.class.getProtectionDomain().getCodeSource().getLocation();
            if (location != null) {
                Path path = Path.of(location.toURI()).toAbsolutePath().normalize();
                if (Files.isRegularFile(path)) {
                    return path.getParent();
                }
                return path;
            }
        } catch (URISyntaxException | RuntimeException ignored) {
            // fall through to working directory
        }
        return Path.of(System.getProperty("user.dir", ".")).toAbsolutePath().normalize();
    }
}
