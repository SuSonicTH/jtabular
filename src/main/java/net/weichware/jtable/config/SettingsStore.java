package net.weichware.jtable.config;

import net.weichware.jtable.storage.H2Urls;
import net.weichware.jtable.storage.MetadataSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Settings store backed by {@code settings.db} (H2 file DB).
 *
 * <p>Every operation opens a short-lived connection and is serialized through a single
 * daemon thread. Lock errors caused by another jtabular process are retried three times
 * with 100-300 ms backoff; if the lock still cannot be obtained a clear error is raised.
 * UI-state writes can be issued best-effort, and reads can fall back to defaults with a
 * recorded warning.</p>
 */
public final class SettingsStore implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(SettingsStore.class);

    public static final int SCHEMA_VERSION = 3;
    public static final String SCOPE_GLOBAL = "GLOBAL";
    public static final String SCOPE_UI = "UI";
    public static final String OWNER_DEFAULT = "DEFAULT";
    public static final String OWNER_MAIN = "main";

    private static final int MAX_ATTEMPTS = 3;
    private static final int MIN_BACKOFF_MS = 100;
    private static final int MAX_BACKOFF_MS = 300;
    private static final AtomicInteger THREAD_SEQ = new AtomicInteger();

    private final ConfigLocator config;
    private final ExecutorService executor;
    private final Path dbBasePath;
    private final Path dbFile;
    private final AtomicReference<String> lastReadWarning = new AtomicReference<>();
    private volatile String degradedReason;

    public SettingsStore(ConfigLocator config) {
        this.config = config;
        this.dbBasePath = config.settingsDbBasePath();
        this.dbFile = config.settingsDbFile();
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "settings-executor-" + THREAD_SEQ.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    /** Creates the config directory (if needed) and the internal schema. */
    public void initialize() {
        try {
            Files.createDirectories(config.configDir());
        } catch (Exception e) {
            throw new SettingsException("Cannot create configuration directory " + config.configDir()
                    + ": " + e.getMessage(), e);
        }
        runWithRetry(connection -> {
            // Check the existing schema version before any DDL so a settings database from a
            // newer app version is never modified before being rejected.
            String existing = null;
            boolean metaTableExists;
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES "
                            + "WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_NAME = '_JTABULAR_META_'")) {
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    metaTableExists = rs.getInt(1) > 0;
                }
            }
            if (metaTableExists) {
                existing = getMeta(connection, "schema_version");
            }
            if (existing != null) {
                int version;
                try {
                    version = Integer.parseInt(existing.trim());
                } catch (NumberFormatException e) {
                    throw new SettingsException("Invalid settings schema version: " + existing, e);
                }
                if (version > SCHEMA_VERSION) {
                    throw new SettingsException("Settings database was created by a newer jtabular "
                            + "(schema version " + version + ", supported " + SCHEMA_VERSION + ")");
                }
            }
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("CREATE TABLE IF NOT EXISTS _jtabular_meta_ ("
                        + "meta_key VARCHAR PRIMARY KEY, meta_value VARCHAR)");
                st.executeUpdate("CREATE TABLE IF NOT EXISTS _jtabular_setting_ ("
                        + "scope VARCHAR NOT NULL, owner VARCHAR NOT NULL, name VARCHAR NOT NULL, "
                        + "\"value\" VARCHAR, PRIMARY KEY (scope, owner, name))");
                // Schema version 2 (M3): global DEFAULT conditional style rules source table.
                st.executeUpdate(MetadataSchema.CREATE_STYLE_RULE);
                // Schema version 3 (M5): connection profiles, encrypted secrets and driver metadata.
                st.executeUpdate(MetadataSchema.CREATE_CONNECTION);
                st.executeUpdate(MetadataSchema.CREATE_SECRET);
                st.executeUpdate(MetadataSchema.CREATE_DRIVER);
            }
            if (existing == null) {
                putMeta(connection, "schema_version", Integer.toString(SCHEMA_VERSION));
                putMeta(connection, "app_version", appVersion());
            } else {
                int version;
                try {
                    version = Integer.parseInt(existing.trim());
                } catch (NumberFormatException e) {
                    throw new SettingsException("Invalid settings schema version: " + existing, e);
                }
                if (version < SCHEMA_VERSION) {
                    putMeta(connection, "schema_version", Integer.toString(SCHEMA_VERSION));
                    putMeta(connection, "app_version", appVersion());
                }
            }
            return null;
        });
    }

    public Path dbFile() {
        return dbFile;
    }

    /** Marks the store as permanently degraded for this session (built-in defaults only). */
    public void markDegraded(String reason) {
        this.degradedReason = reason == null ? "settings database unavailable" : reason;
    }

    public boolean isDegraded() {
        return degradedReason != null;
    }

    public String degradedReason() {
        return degradedReason;
    }

    public Optional<String> get(String scope, String owner, String name) {
        return runWithRetry(connection -> readSetting(connection, scope, owner, name));
    }

    /**
     * Reads every setting for a scope/owner in a single short-lived connection.
     * Absent keys and stored NULL values are omitted.
     */
    public Map<String, String> getScope(String scope, String owner) {
        return runWithRetry(connection -> readScope(connection, scope, owner));
    }

    /**
     * Batch variant of {@link #getWithFallback}: reads all settings for a scope/owner in one
     * connection; on failure records a warning and returns an empty map.
     */
    public Map<String, String> getScopeWithFallback(String scope, String owner) {
        try {
            return getScope(scope, owner);
        } catch (SettingsException e) {
            recordReadFallbackWarning(e);
            return Map.of();
        }
    }

    /**
     * Reads a setting; if the settings database cannot be read (for example because another
     * process is writing it), returns the supplied fallback and records a user-visible warning.
     */
    public Optional<String> getWithFallback(String scope, String owner, String name, String fallback) {
        try {
            Optional<String> value = get(scope, owner, name);
            if (value.isPresent()) {
                return value;
            }
            return Optional.ofNullable(fallback);
        } catch (SettingsException e) {
            recordReadFallbackWarning(e);
            return Optional.ofNullable(fallback);
        }
    }

    private void recordReadFallbackWarning(SettingsException e) {
        recordReadWarning("Settings database could not be read; using built-in defaults ("
                + e.getMessage() + ")");
    }

    public void put(String scope, String owner, String name, String value) {
        runWithRetry(connection -> {
            writeSetting(connection, scope, owner, name, value);
            return null;
        });
    }

    /** Best-effort UI-state write; failures are logged and never abort the UI action. */
    public boolean putUiBestEffort(String name, String value) {
        try {
            put(SCOPE_UI, OWNER_MAIN, name, value);
            return true;
        } catch (SettingsException e) {
            LOG.warn("Could not persist UI state '{}': {}", name, e.getMessage());
            return false;
        }
    }

    public Optional<String> getUiWithFallback(String name, String fallback) {
        return getWithFallback(SCOPE_UI, OWNER_MAIN, name, fallback);
    }

    /** Records a user-visible read-fallback warning (deduplicated against the last warning). */
    public void recordReadWarning(String warning) {
        String text = warning == null ? "Settings database could not be read; using built-in defaults" : warning;
        String previous = lastReadWarning.getAndSet(text);
        if (previous == null || !previous.equals(text)) {
            LOG.warn(text);
        }
    }

    /** Returns and clears the most recent read-fallback warning, if any. */
    public Optional<String> drainReadWarning() {
        return Optional.ofNullable(lastReadWarning.getAndSet(null));
    }

    public Optional<String> getMeta(String key) {
        return runWithRetry(connection -> Optional.ofNullable(getMeta(connection, key)));
    }

    public void putMeta(String key, String value) {
        runWithRetry(connection -> {
            putMeta(connection, key, value);
            return null;
        });
    }

    /** Executes a custom operation against a short-lived connection. */
    public <T> T query(SqlOperation<T> operation) {
        return runWithRetry(operation);
    }

    /** Deletes a setting row (used by tests/future settings UI). */
    public void delete(String scope, String owner, String name) {
        runWithRetry(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM _jtabular_setting_ WHERE scope = ? AND owner = ? AND name = ?")) {
                ps.setString(1, scope);
                ps.setString(2, owner);
                ps.setString(3, name);
                ps.executeUpdate();
            }
            return null;
        });
    }

    @FunctionalInterface
    public interface SqlOperation<T> {
        T apply(Connection connection) throws SQLException;
    }

    static Optional<String> readSetting(Connection connection, String scope, String owner, String name)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT \"value\" FROM _jtabular_setting_ WHERE scope = ? AND owner = ? AND name = ?")) {
            ps.setString(1, scope);
            ps.setString(2, owner);
            ps.setString(3, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getString(1)) : Optional.empty();
            }
        }
    }

    static Map<String, String> readScope(Connection connection, String scope, String owner)
            throws SQLException {
        Map<String, String> values = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT name, \"value\" FROM _jtabular_setting_ WHERE scope = ? AND owner = ?")) {
            ps.setString(1, scope);
            ps.setString(2, owner);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String value = rs.getString(2);
                    if (value != null) {
                        values.put(rs.getString(1), value);
                    }
                }
            }
        }
        return values;
    }

    static void writeSetting(Connection connection, String scope, String owner, String name, String value)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "MERGE INTO _jtabular_setting_ (scope, owner, name, \"value\") KEY (scope, owner, name) "
                        + "VALUES (?, ?, ?, ?)")) {
            ps.setString(1, scope);
            ps.setString(2, owner);
            ps.setString(3, name);
            ps.setString(4, value);
            ps.executeUpdate();
        }
    }

    private static String getMeta(Connection connection, String key) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT meta_value FROM _jtabular_meta_ WHERE meta_key = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static void putMeta(Connection connection, String key, String value) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "MERGE INTO _jtabular_meta_ (meta_key, meta_value) KEY (meta_key) VALUES (?, ?)")) {
            ps.setString(1, key);
            ps.setString(2, value);
            ps.executeUpdate();
        }
    }

    private <T> T runWithRetry(SqlOperation<T> operation) {
        String degraded = degradedReason;
        if (degraded != null) {
            throw new SettingsException("Settings database is unavailable: " + degraded);
        }
        try {
            return executor.submit(() -> {
                SQLException last = null;
                for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
                    try (Connection connection = DriverManager.getConnection(
                            H2Urls.fileUrl(dbBasePath, false), "sa", "")) {
                        return operation.apply(connection);
                    } catch (SQLException e) {
                        if (!isLockError(e)) {
                            throw new SettingsException("Settings database operation failed: " + e.getMessage(), e);
                        }
                        last = e;
                        if (attempt < MAX_ATTEMPTS) {
                            sleepBackoff();
                        }
                    }
                }
                throw new SettingsException("Settings database is locked by another jtabular process: "
                        + (last == null ? "" : last.getMessage()), last);
            }).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SettingsException("Interrupted while accessing settings database", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof SettingsException se) {
                throw se;
            }
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw new SettingsException("Settings database operation failed: " + cause, cause);
        }
    }

    static boolean isLockError(SQLException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql) {
                int code = sql.getErrorCode();
                // 90020 = DATABASE_ALREADY_OPEN_1 (file lock by another process).
                // Note: 90028 is IO_EXCEPTION_1 and is not a lock indicator; other
                // lock wrappers (e.g. code 50000 with "The file is locked") are matched
                // by message below.
                if (code == 90020) {
                    return true;
                }
                String msg = sql.getMessage();
                if (msg != null) {
                    String lower = msg.toLowerCase();
                    if (lower.contains("already in use") || lower.contains("is locked by another process")
                            || lower.contains("file locked") || lower.contains("the file is locked")) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static void sleepBackoff() {
        long millis = ThreadLocalRandom.current().nextLong(MIN_BACKOFF_MS, MAX_BACKOFF_MS + 1L);
        try {
            TimeUnit.MILLISECONDS.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String appVersion() {
        String version = SettingsStore.class.getPackage().getImplementationVersion();
        return version == null || version.isBlank() ? "0.1.0-SNAPSHOT" : version;
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }

    /** Unchecked settings failure with a user-presentable message. */
    public static final class SettingsException extends RuntimeException {
        public SettingsException(String message) {
            super(message);
        }

        public SettingsException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
