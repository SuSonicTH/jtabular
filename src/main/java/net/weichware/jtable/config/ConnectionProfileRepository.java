package net.weichware.jtable.config;

import net.weichware.jtable.security.DriverCatalog;
import net.weichware.jtable.security.SecretStore;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * CRUD and validation for foreign-database connection profiles in {@code settings.db}
 * ({@code _jtabular_connection_}). No password material is stored in this table.
 */
public final class ConnectionProfileRepository {

    private final SettingsStore store;

    public ConnectionProfileRepository(SettingsStore store) {
        if (store == null) {
            throw new IllegalArgumentException("Settings store is required");
        }
        this.store = store;
    }

    public List<ConnectionProfile> list() {
        return store.query(ConnectionProfileRepository::readAll);
    }

    public Optional<ConnectionProfile> find(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return store.query(connection -> readOne(connection, id.trim()));
    }

    /**
     * Validates and inserts/updates a profile. A blank id generates a new UUID and is
     * returned in the saved value. Names are unique (case-insensitive). When
     * {@code rememberPassword} is true the profile references the encrypted secret field
     * {@code password}.
     */
    public ConnectionProfile save(ConnectionProfile profile) {
        return save(profile, null);
    }

    /**
     * Saves a profile and optionally replaces its remembered password ({@code secret}) in
     * one settings transaction. A null secret keeps an existing secret when remembering is
     * enabled; disabling remembering always deletes the stored secret atomically.
     */
    public ConnectionProfile save(ConnectionProfile profile, SecretStore.EncryptedSecret secret) {
        if (profile == null) {
            throw new ProfileValidationException("No connection profile supplied");
        }
        List<String> errors = validate(profile, list());
        if (!errors.isEmpty()) {
            throw new ProfileValidationException(String.join("\n", errors));
        }
        ConnectionProfile normalized = profile;
        if (normalized.id().isBlank()) {
            normalized = normalized.withId(UUID.randomUUID().toString());
        }
        String reference = normalized.rememberPassword() ? "password" : null;
        normalized = normalized.withRememberPassword(normalized.rememberPassword(), reference);
        ConnectionProfile toSave = normalized;
        store.query(connection -> {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement ps = connection.prepareStatement(
                        "MERGE INTO _jtabular_connection_ (id, name, driver_id, host, port, database_name, url, "
                                + "user_name, remember_password, secret_ref) KEY (id) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                    ps.setString(1, toSave.id());
                    ps.setString(2, toSave.name());
                    ps.setString(3, toSave.driverId());
                    ps.setString(4, toSave.host());
                    ps.setString(5, toSave.port());
                    ps.setString(6, toSave.database());
                    ps.setString(7, toSave.url());
                    ps.setString(8, toSave.user());
                    ps.setBoolean(9, toSave.rememberPassword());
                    if (toSave.secretRef() == null) {
                        ps.setNull(10, java.sql.Types.VARCHAR);
                    } else {
                        ps.setString(10, toSave.secretRef());
                    }
                    ps.executeUpdate();
                }
                if (!toSave.rememberPassword()) {
                    try (PreparedStatement ps = connection.prepareStatement(
                            "DELETE FROM _jtabular_secret_ WHERE profile_id = ?")) {
                        ps.setString(1, toSave.id());
                        ps.executeUpdate();
                    }
                } else if (secret != null) {
                    try (PreparedStatement ps = connection.prepareStatement(
                            "MERGE INTO _jtabular_secret_ (profile_id, field_name, format_version, iv, ciphertext) "
                                    + "KEY (profile_id, field_name) VALUES (?, ?, ?, ?, ?)")) {
                        ps.setString(1, toSave.id());
                        ps.setString(2, toSave.secretRef());
                        ps.setInt(3, secret.formatVersion());
                        ps.setString(4, secret.iv());
                        ps.setString(5, secret.ciphertext());
                        ps.executeUpdate();
                    }
                }
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
                throw e;
            } finally {
                try {
                    connection.setAutoCommit(autoCommit);
                } catch (SQLException ignored) {
                    // best effort
                }
            }
            return null;
        });
        return normalized;
    }

    /**
     * Deletes a profile and any encrypted secrets belonging to it in one transaction.
     * Returns true when a profile row was deleted.
     */
    public boolean delete(String id) {
        if (id == null || id.isBlank()) {
            return false;
        }
        String target = id.trim();
        return store.query(connection -> {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement ps = connection.prepareStatement(
                        "DELETE FROM _jtabular_secret_ WHERE profile_id = ?")) {
                    ps.setString(1, target);
                    ps.executeUpdate();
                }
                int deleted;
                try (PreparedStatement ps = connection.prepareStatement(
                        "DELETE FROM _jtabular_connection_ WHERE id = ?")) {
                    ps.setString(1, target);
                    deleted = ps.executeUpdate();
                }
                connection.commit();
                return deleted > 0;
            } catch (SQLException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
                throw e;
            } finally {
                try {
                    connection.setAutoCommit(autoCommit);
                } catch (SQLException ignored) {
                    // best effort
                }
            }
        });
    }

    public static List<String> validate(ConnectionProfile profile, List<ConnectionProfile> existing) {
        List<String> errors = new ArrayList<>();
        if (profile.name().isBlank()) {
            errors.add("Connection name is required");
        } else if (profile.name().length() > 200) {
            errors.add("Connection name must be at most 200 characters");
        }
        for (ConnectionProfile other : existing == null ? List.<ConnectionProfile>of() : existing) {
            if (other.name().equalsIgnoreCase(profile.name())
                    && (profile.id().isBlank() || !other.id().equals(profile.id()))) {
                errors.add("A connection profile named \"" + profile.name() + "\" already exists");
                break;
            }
        }
        Optional<DriverCatalog.DriverEntry> entry = DriverCatalog.find(profile.driverId());
        if (entry.isEmpty()) {
            errors.add("Unknown driver: " + (profile.driverId().isBlank() ? "(none)" : profile.driverId()));
        }
        if (!profile.port().isBlank()) {
            try {
                int port = Integer.parseInt(profile.port());
                if (port < 1 || port > 65535) {
                    errors.add("Port must be between 1 and 65535");
                }
            } catch (NumberFormatException e) {
                errors.add("Port must be a number between 1 and 65535");
            }
        }
        if (profile.url().isBlank()) {
            if (profile.database().isBlank()) {
                errors.add("Enter a JDBC URL or a database/path");
            }
            if (entry.isPresent()) {
                DriverCatalog.DatabaseType type = entry.get().databaseType();
                if ((type == DriverCatalog.DatabaseType.POSTGRESQL || type == DriverCatalog.DatabaseType.MARIADB
                        || type == DriverCatalog.DatabaseType.MYSQL
                        || type == DriverCatalog.DatabaseType.SQLSERVER
                        || type == DriverCatalog.DatabaseType.ORACLE
                        || type == DriverCatalog.DatabaseType.DB2
                        || type == DriverCatalog.DatabaseType.SNOWFLAKE
                        || type == DriverCatalog.DatabaseType.FIREBIRD
                        || type == DriverCatalog.DatabaseType.HSQLDB
                        || type == DriverCatalog.DatabaseType.H2)
                        && profile.host().isBlank()
                        && type != DriverCatalog.DatabaseType.H2) {
                    errors.add("Host is required for " + entry.get().displayName());
                }
            }
        }
        return errors;
    }

    private static List<ConnectionProfile> readAll(Connection connection) throws SQLException {
        List<ConnectionProfile> profiles = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT id, name, driver_id, host, port, database_name, url, user_name, remember_password, "
                        + "secret_ref FROM _jtabular_connection_ ORDER BY name, id");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                profiles.add(readRow(rs));
            }
        }
        return profiles;
    }

    private static Optional<ConnectionProfile> readOne(Connection connection, String id) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT id, name, driver_id, host, port, database_name, url, user_name, remember_password, "
                        + "secret_ref FROM _jtabular_connection_ WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readRow(rs)) : Optional.empty();
            }
        }
    }

    private static ConnectionProfile readRow(ResultSet rs) throws SQLException {
        return new ConnectionProfile(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getBoolean(9),
                rs.getString(10));
    }

    /** Unchecked profile validation failure with a user-presentable message. */
    public static final class ProfileValidationException extends RuntimeException {
        public ProfileValidationException(String message) {
            super(message);
        }
    }
}
