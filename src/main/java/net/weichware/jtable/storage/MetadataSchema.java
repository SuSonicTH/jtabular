package net.weichware.jtable.storage;

import net.weichware.jtable.model.StyleRule;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Internal {@code _jtabular_} metadata schema, format-version checks/migrations and
 * creation-time display-default/style snapshots for project working databases.
 */
public final class MetadataSchema {

    public static final int FORMAT_VERSION = 2;
    public static final String SCOPE_FILE = "FILE";
    public static final String FILE_OWNER = "DEFAULT";

    public static final String CREATE_META = "CREATE TABLE IF NOT EXISTS _jtabular_meta_ ("
            + "meta_key VARCHAR PRIMARY KEY, meta_value VARCHAR)";
    /** Retained for callers that ensure the settings table explicitly. */
    public static final String CREATE_SETTING = ProjectSettings.CREATE_TABLE;
    public static final String CREATE_VIEW = "CREATE TABLE IF NOT EXISTS _jtabular_view_ ("
            + "schema_name VARCHAR NOT NULL, table_name VARCHAR NOT NULL, view_name VARCHAR NOT NULL, "
            + "sql_text VARCHAR NOT NULL, source_mode VARCHAR NOT NULL, builder_json VARCHAR, "
            + "is_default BOOLEAN NOT NULL DEFAULT FALSE, "
            + "PRIMARY KEY (schema_name, table_name, view_name))";
    public static final String CREATE_CONNECTION = "CREATE TABLE IF NOT EXISTS _jtabular_connection_ ("
            + "id VARCHAR PRIMARY KEY, name VARCHAR NOT NULL, driver_id VARCHAR NOT NULL, host VARCHAR, "
            + "port VARCHAR, database_name VARCHAR, url VARCHAR, user_name VARCHAR, "
            + "remember_password BOOLEAN NOT NULL DEFAULT FALSE, secret_ref VARCHAR)";
    public static final String CREATE_SECRET = "CREATE TABLE IF NOT EXISTS _jtabular_secret_ ("
            + "profile_id VARCHAR NOT NULL, field_name VARCHAR NOT NULL, format_version INT NOT NULL, "
            + "iv VARCHAR NOT NULL, ciphertext VARCHAR NOT NULL, PRIMARY KEY (profile_id, field_name))";
    public static final String CREATE_DRIVER = "CREATE TABLE IF NOT EXISTS _jtabular_driver_ ("
            + "driver_id VARCHAR PRIMARY KEY, coordinates VARCHAR, version VARCHAR, file_name VARCHAR, "
            + "sha256 VARCHAR, license_name VARCHAR, license_url VARCHAR, installed_at VARCHAR)";
    public static final String CREATE_STYLE_RULE = "CREATE TABLE IF NOT EXISTS _jtabular_settings_ ("
            + "doc_key VARCHAR PRIMARY KEY, json_body CLOB NOT NULL)";
    public static final String CREATE_PIVOT = "CREATE TABLE IF NOT EXISTS _jtabular_pivot_ ("
            + "schema_name VARCHAR NOT NULL, table_name VARCHAR NOT NULL, pivot_name VARCHAR NOT NULL, "
            + "source_view VARCHAR, spec_json VARCHAR NOT NULL, "
            + "PRIMARY KEY (schema_name, table_name, pivot_name))";
    public static final String CREATE_DIFF = "CREATE TABLE IF NOT EXISTS _jtabular_diff_ ("
            + "schema_name VARCHAR NOT NULL, table_name VARCHAR NOT NULL, diff_name VARCHAR NOT NULL, "
            + "config_json VARCHAR NOT NULL, "
            + "PRIMARY KEY (schema_name, table_name, diff_name))";

    public record InitResult(boolean newlyInitialized, boolean migrated, int formatVersion) {
    }

    private MetadataSchema() {
    }

    /** Ensures all internal metadata tables exist. */
    public static void createTables(Connection connection) throws SQLException {
        try (Statement st = connection.createStatement()) {
            st.executeUpdate(CREATE_META);
            st.executeUpdate(CREATE_SETTING);
            st.executeUpdate(CREATE_VIEW);
            st.executeUpdate(CREATE_PIVOT);
            st.executeUpdate(CREATE_DIFF);
        }
    }

    /**
     * Creates the file metadata schema. Missing or unversioned metadata triggers one-time
     * schema creation and a snapshot of the supplied defaults/default style rules. Newer and
     * earlier pre-release project formats are rejected without modifying the file.
     */
    public static InitResult initialize(Connection connection,
                                        Map<String, String> displayDefaults,
                                        List<StyleRule> defaultStyleRules) throws SQLException {
        // Check the version before creating anything so a newer file is left completely untouched.
        Integer existingVersion = readFormatVersionIfTableExists(connection);
        if (existingVersion != null && existingVersion > FORMAT_VERSION) {
            throw new StorageException("Project file was created by a newer jtabular "
                    + "(format version " + existingVersion + ", supported " + FORMAT_VERSION + ")");
        }
        if (existingVersion != null && existingVersion < FORMAT_VERSION) {
            throw new StorageException("Project file uses an unsupported earlier jtabular format (version "
                    + existingVersion + "); this pre-release format is not migrated. Recreate the project.");
        }

        boolean autoCommit = connection.getAutoCommit();
        createTables(connection);
        if (existingVersion == null) {
            connection.setAutoCommit(false);
            try {
                putMeta(connection, "format_version", Integer.toString(FORMAT_VERSION));
                putMeta(connection, "app_version", appVersion());
                putMeta(connection, "h2_version", connection.getMetaData().getDatabaseProductVersion());
                putMeta(connection, "created", Instant.now().toString());
                snapshot(connection, displayDefaults, defaultStyleRules);
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
                throw e;
            } finally {
                connection.setAutoCommit(autoCommit);
            }
            return new InitResult(true, false, FORMAT_VERSION);
        }

        boolean migrated = false;
        return new InitResult(false, migrated, FORMAT_VERSION);
    }

    private static Integer readFormatVersionIfTableExists(Connection connection) throws SQLException {
        boolean exists;
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES "
                        + "WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_NAME = '_JTABULAR_META_'")) {
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                exists = rs.getInt(1) > 0;
            }
        }
        if (!exists) {
            return null;
        }
        String value = getMeta(connection, "format_version");
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw new StorageException("Invalid project format version in metadata: " + value, e);
        }
    }

    /** True when all internal metadata tables exist (used by SQL destructive-SQL recovery). */
    public static boolean hasAllTables(Connection connection) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = 'PUBLIC' AND "
                        + "TABLE_NAME IN ('_JTABULAR_META_', '_JTABULAR_SETTINGS_', '_JTABULAR_VIEW_', "
                        + "'_JTABULAR_PIVOT_', '_JTABULAR_DIFF_')")) {
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getInt(1) == 5;
            }
        }
    }

    /** Replaces the FILE-scope display snapshot with the supplied values. */
    public static void writeFileSettings(Connection connection, Map<String, String> defaults) throws SQLException {
        ProjectSettings.writeScope(connection, SCOPE_FILE, FILE_OWNER, defaults == null ? Map.of() : defaults);
    }

    /** Restores the remembered file snapshot and default style rules after metadata loss. */
    public static void restoreSnapshot(Connection connection, Map<String, String> defaults,
                                       List<StyleRule> rules) throws SQLException {
        writeFileSettings(connection, defaults);
        snapshot(connection, null, rules);
    }

    private static void snapshot(Connection connection,
                                 Map<String, String> defaults,
                                 List<StyleRule> rules) throws SQLException {
        if (defaults != null) {
            ProjectSettings.writeScope(connection, SCOPE_FILE, FILE_OWNER, defaults);
        }
        ProjectSettings.replaceRules(connection, "DEFAULT", "DEFAULT", rules == null ? List.of() : rules);
    }

    public static String getMeta(Connection connection, String key) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT meta_value FROM _jtabular_meta_ WHERE meta_key = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    public static void putMeta(Connection connection, String key, String value) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "MERGE INTO _jtabular_meta_ (meta_key, meta_value) KEY (meta_key) VALUES (?, ?)")) {
            ps.setString(1, key);
            ps.setString(2, value);
            ps.executeUpdate();
        }
    }

    /** Reads all FILE-scope snapshot settings. */
    public static Map<String, String> readFileSettings(Connection connection) throws SQLException {
        return ProjectSettings.readScope(connection, SCOPE_FILE, FILE_OWNER);
    }

    /** Reads default style rules in the file snapshot. */
    public static List<StyleRule> readDefaultRules(Connection connection) throws SQLException {
        return readRules(connection, "DEFAULT", "DEFAULT");
    }

    /** Reads one owner's ordered style rules (owner scope/id are exact metadata keys). */
    public static List<StyleRule> readRules(Connection connection, String ownerScope, String ownerId)
            throws SQLException {
        return ProjectSettings.readRules(connection, ownerScope, ownerId);
    }

    /**
     * Effective ordered rule list: an owner's non-empty own list, otherwise the snapshot
     * DEFAULT list as a whole (lists are never concatenated).
     */
    public static List<StyleRule> readEffectiveRules(Connection connection, String ownerScope, String ownerId)
            throws SQLException {
        return ProjectSettings.readEffectiveRules(connection, ownerScope, ownerId);
    }

    /** Replaces one owner's ordered rule list; ordinals are assigned sequentially from 0. */
    public static void replaceRules(Connection connection, String ownerScope, String ownerId,
                                    List<StyleRule> rules) throws SQLException {
        ProjectSettings.replaceRules(connection, ownerScope, ownerId, rules);
    }

    public static void deleteRules(Connection connection, String ownerScope, String ownerId) throws SQLException {
        ProjectSettings.deleteRules(connection, ownerScope, ownerId);
    }

    private static StyleRule readRuleRow(ResultSet rs) throws SQLException {
        return new StyleRule(
                rs.getString(1), rs.getString(2), rs.getInt(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7),
                nullableInt(rs, 8), nullableInt(rs, 9),
                nullableBoolean(rs, 10), nullableBoolean(rs, 11));
    }

    private static void setNullableInt(PreparedStatement ps, int index, Integer value) throws SQLException {
        if (value == null) {
            ps.setNull(index, java.sql.Types.INTEGER);
        } else {
            ps.setInt(index, value);
        }
    }

    private static void setNullableBoolean(PreparedStatement ps, int index, Boolean value) throws SQLException {
        if (value == null) {
            ps.setNull(index, java.sql.Types.BOOLEAN);
        } else {
            ps.setBoolean(index, value);
        }
    }

    private static Integer nullableInt(ResultSet rs, int index) throws SQLException {
        int value = rs.getInt(index);
        return rs.wasNull() ? null : value;
    }

    private static Boolean nullableBoolean(ResultSet rs, int index) throws SQLException {
        boolean value = rs.getBoolean(index);
        return rs.wasNull() ? null : value;
    }

    private static String appVersion() {
        String version = MetadataSchema.class.getPackage().getImplementationVersion();
        return version == null || version.isBlank() ? "0.1.0-SNAPSHOT" : version;
    }
}
