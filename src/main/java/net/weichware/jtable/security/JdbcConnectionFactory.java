package net.weichware.jtable.security;

import net.weichware.jtable.config.ConnectionProfile;
import net.weichware.jtable.config.SettingsStore;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Resolves JDBC connections for connection profiles. Bundled drivers use the application
 * classpath/DriverManager. Downloaded drivers are verified against their pinned SHA-256,
 * loaded through a cached child {@link URLClassLoader} and connected via direct
 * {@link Driver#connect(String, Properties)} because DriverManager ignores child loaders.
 */
public final class JdbcConnectionFactory implements AutoCloseable {

    public record ConnectionInfo(String productName, String productVersion, String driverName,
                                 String driverVersion) {
    }

    public static class ConnectionFactoryException extends RuntimeException {
        public ConnectionFactoryException(String message) {
            super(message);
        }

        public ConnectionFactoryException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final SettingsStore store;
    private final DriverDownloadManager downloads;
    private final Map<String, URLClassLoader> loaders = new ConcurrentHashMap<>();
    private final Map<String, Driver> drivers = new ConcurrentHashMap<>();

    public JdbcConnectionFactory(SettingsStore store, DriverDownloadManager downloads) {
        this.store = store;
        this.downloads = downloads;
    }

    public String buildUrl(ConnectionProfile profile) {
        DriverCatalog.DriverEntry entry = DriverCatalog.find(profile.driverId())
                .orElseThrow(() -> new ConnectionFactoryException("Unknown driver id: " + profile.driverId()));
        return DriverCatalog.buildUrl(entry, profile.url(), profile.host(), profile.port(), profile.database());
    }

    /**
     * Opens a connection for the profile using the supplied password (may be null/empty).
     * The password char array is cleared before returning. The caller owns/closes the
     * returned connection.
     */
    public Connection connect(ConnectionProfile profile, char[] password) {
        try {
            if (profile == null) {
                throw new ConnectionFactoryException("No connection profile supplied");
            }
            DriverCatalog.DriverEntry entry = DriverCatalog.find(profile.driverId())
                    .orElseThrow(() -> new ConnectionFactoryException(
                            "Unknown driver id: " + profile.driverId()));
            String url = DriverCatalog.buildUrl(entry, profile.url(), profile.host(), profile.port(),
                    profile.database());
            if (url == null || url.isBlank()) {
                throw new ConnectionFactoryException("Connection URL is empty for profile " + profile.name());
            }
            try {
                return connect(entry, url, profile.user(), password);
            } catch (SQLException e) {
                throw new ConnectionFactoryException("Connection failed for profile \"" + profile.name()
                        + "\": " + e.getMessage(), e);
            }
        } finally {
            SecretStore.clear(password);
        }
    }

    /**
     * Connects using an explicit catalog entry and URL (shared by profile resolution and
     * tests for downloaded-driver child-classloader connections). The password array is
     * cleared before returning.
     */
    public Connection connect(DriverCatalog.DriverEntry entry, String url, String user, char[] password)
            throws SQLException {
        Properties props = new Properties();
        if (user != null && !user.isBlank()) {
            props.setProperty("user", user);
        }
        // JDBC requires a String password property; the char[] copy is cleared in finally.
        // Remove the property as soon as the driver call returns so this map does not retain it.
        if (password != null && password.length > 0) {
            props.setProperty("password", new String(password));
        }
        try {
            if (entry.bundled()) {
                return DriverManager.getConnection(url, props);
            }
            Driver driver = resolveDownloadedDriver(entry);
            Connection connection;
            try {
                connection = driver.connect(url, props);
            } catch (SQLException e) {
                throw new ConnectionFactoryException("Connection failed using " + entry.displayName()
                        + ": " + e.getMessage(), e);
            }
            if (connection == null) {
                throw new ConnectionFactoryException("Downloaded driver " + entry.displayName()
                        + " does not accept URL: " + url);
            }
            return connection;
        } finally {
            props.remove("password");
            SecretStore.clear(password);
        }
    }

    /**
     * Tests a connection with a timeout on a daemon worker thread and returns server/driver
     * metadata. Password char array is cleared. Never logs the URL/password.
     */
    public ConnectionInfo testConnection(ConnectionProfile profile, char[] password, int timeoutSeconds) {
        ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "jt-jdbc-test-" + profile.name());
            t.setDaemon(true);
            return t;
        });
        char[] copy = password == null ? null : password.clone();
        SecretStore.clear(password);
        java.util.concurrent.atomic.AtomicBoolean started = new java.util.concurrent.atomic.AtomicBoolean();
        Future<ConnectionInfo> future = null;
        try {
            future = executor.submit(() -> {
                started.set(true);
                try (Connection connection = connect(profile, copy)) {
                    DatabaseMetaData meta = connection.getMetaData();
                    return new ConnectionInfo(meta.getDatabaseProductName(), meta.getDatabaseProductVersion(),
                            meta.getDriverName(), meta.getDriverVersion());
                } finally {
                    SecretStore.clear(copy);
                }
            });
            return future.get(Math.max(1, timeoutSeconds), TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            if (future != null) {
                future.cancel(true);
                if (!started.get()) {
                    SecretStore.clear(copy);
                }
            }
            throw new ConnectionFactoryException("Connection test timed out after " + timeoutSeconds
                    + " second(s) for profile \"" + profile.name() + "\"");
        } catch (InterruptedException e) {
            if (future != null) {
                future.cancel(true);
                if (!started.get()) {
                    SecretStore.clear(copy);
                }
            }
            Thread.currentThread().interrupt();
            throw new ConnectionFactoryException("Connection test was interrupted");
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof ConnectionFactoryException cfe) {
                throw cfe;
            }
            throw new ConnectionFactoryException("Connection test failed: "
                    + (cause == null ? "unknown error" : cause.getMessage()), cause);
        } finally {
            if (future == null) {
                SecretStore.clear(copy);
            }
            executor.shutdownNow();
        }
    }

    private Driver resolveDownloadedDriver(DriverCatalog.DriverEntry entry) {
        String key = entry.id() + "|" + entry.jarFileName();
        Driver cached = drivers.get(key);
        if (cached != null) {
            try {
                downloads.installedJar(entry);
            } catch (RuntimeException e) {
                closeLoader(key);
                throw e;
            }
            return cached;
        }
        synchronized (this) {
            cached = drivers.get(key);
            if (cached != null) {
                try {
                    downloads.installedJar(entry);
                } catch (RuntimeException e) {
                    closeLoader(key);
                    throw e;
                }
                return cached;
            }
            Path jar = downloads.installedJar(entry);
            URLClassLoader loader = loaders.get(key);
            try {
                if (loader == null) {
                    loader = new URLClassLoader(new URL[]{jar.toUri().toURL()},
                            ClassLoader.getPlatformClassLoader());
                    loaders.put(key, loader);
                }
                Class<?> driverClass = Class.forName(entry.driverClass(), true, loader);
                Object instance = driverClass.getDeclaredConstructor().newInstance();
                if (!(instance instanceof Driver driver)) {
                    closeLoader(key);
                    throw new ConnectionFactoryException("Class " + entry.driverClass()
                            + " does not implement java.sql.Driver");
                }
                drivers.put(key, driver);
                return driver;
            } catch (ClassNotFoundException | NoSuchMethodException | InstantiationException
                     | IllegalAccessException | java.lang.reflect.InvocationTargetException | IOException e) {
                closeLoader(key);
                throw new ConnectionFactoryException("Could not load downloaded driver " + entry.displayName()
                        + " (" + entry.driverClass() + "): " + e.getMessage(), e);
            } catch (RuntimeException e) {
                closeLoader(key);
                if (e instanceof ConnectionFactoryException) {
                    throw e;
                }
                throw new ConnectionFactoryException("Could not load downloaded driver " + entry.displayName()
                        + ": " + e.getMessage(), e);
            }
        }
    }

    private void closeLoader(String key) {
        drivers.remove(key);
        URLClassLoader loader = loaders.remove(key);
        if (loader != null) {
            try {
                loader.close();
            } catch (IOException ignored) {
                // best effort
            }
        }
    }

    /** Clears cached downloaded driver classes/loaders (for example after driver removal). */
    public void clearDriverCache() {
        for (String key : new java.util.ArrayList<>(drivers.keySet())) {
            closeLoader(key);
        }
        for (String key : new java.util.ArrayList<>(loaders.keySet())) {
            closeLoader(key);
        }
    }

    @Override
    public void close() {
        clearDriverCache();
    }
}
