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

    public static final int FORMAT_VERSION = 1;
    public static final String SCOPE_FILE = "FILE";
    public static final String FILE_OWNER = "DEFAULT";

    public static final String CREATE_META = "CREATE TABLE IF NOT EXISTS _jtabular_meta_ ("
            + "meta_key VARCHAR PRIMARY KEY, meta_value VARCHAR)";
    public static final String CREATE_SETTING = "CREATE TABLE IF NOT EXISTS _jtabular_setting_ ("
            + "scope VARCHAR NOT NULL, owner VARCHAR NOT NULL, name VARCHAR NOT NULL, "
            + "\"value\" VARCHAR, PRIMARY KEY (scope, owner, name))";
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
    public static final String CREATE_STYLE_RULE = "CREATE TABLE IF NOT EXISTS _jtabular_style_rule_ ("
            + "owner_scope VARCHAR NOT NULL, owner_id VARCHAR NOT NULL, ordinal INT NOT NULL, "
            + "column_name VARCHAR NOT NULL, operator VARCHAR NOT NULL, literal1 VARCHAR, literal2 VARCHAR, "
            + "fg_argb INTEGER, bg_argb INTEGER, bold BOOLEAN, italic BOOLEAN, "
            + "PRIMARY KEY (owner_scope, owner_id, ordinal))";
    public static final String CREATE_PIVOT = "CREATE TABLE IF NOT EXISTS _jtabular_pivot_ ("
            + "schema_name VARCHAR NOT NULL, table_name VARCHAR NOT NULL, pivot_name VARCHAR NOT NULL, "
            + "source_view VARCHAR, spec_json VARCHAR NOT NULL, "
            + "PRIMARY KEY (schema_name, table_name, pivot_name))";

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
            st.executeUpdate(CREATE_STYLE_RULE);
            st.executeUpdate(CREATE_PIVOT);
        }
    }

    /**
     * Creates/migrates the file metadata schema. Missing or unversioned metadata triggers a
     * one-time schema creation and snapshot of the supplied defaults/default style rules.
     * A newer format version is rejected without modifying the file.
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
        if (existingVersion < FORMAT_VERSION) {
            connection.setAutoCommit(false);
            try {
                putMeta(connection, "format_version", Integer.toString(FORMAT_VERSION));
                putMeta(connection, "app_version", appVersion());
                connection.commit();
                migrated = true;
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
        }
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
                        + "TABLE_NAME IN ('_JTABULAR_META_', '_JTABULAR_SETTING_', '_JTABULAR_VIEW_', "
                        + "'_JTABULAR_STYLE_RULE_', '_JTABULAR_PIVOT_')")) {
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getInt(1) == 5;
            }
        }
    }

    /** Replaces the FILE-scope display snapshot with the supplied values. */
    public static void writeFileSettings(Connection connection, Map<String, String> defaults) throws SQLException {
        try (Statement st = connection.createStatement()) {
            st.executeUpdate("DELETE FROM _jtabular_setting_ WHERE scope = '" + SCOPE_FILE + "' AND owner = '"
                    + FILE_OWNER + "'");
        }
        if (defaults == null || defaults.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "MERGE INTO _jtabular_setting_ (scope, owner, name, \"value\") "
                        + "KEY (scope, owner, name) VALUES (?, ?, ?, ?)")) {
            for (Map.Entry<String, String> entry : defaults.entrySet()) {
                ps.setString(1, SCOPE_FILE);
                ps.setString(2, FILE_OWNER);
                ps.setString(3, entry.getKey());
                ps.setString(4, entry.getValue());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    /** Restores the remembered file snapshot and default style rules after metadata loss. */
    public static void restoreSnapshot(Connection connection, Map<String, String> defaults,
                                       List<StyleRule> rules) throws SQLException {
        writeFileSettings(connection, defaults);
        snapshot(connection, null, rules);
        if (rules == null || rules.isEmpty()) {
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("DELETE FROM _jtabular_style_rule_ WHERE owner_scope = 'DEFAULT'");
            }
        }
    }

    private static void snapshot(Connection connection,
                                 Map<String, String> defaults,
                                 List<StyleRule> rules) throws SQLException {
        if (defaults != null) {
            try (PreparedStatement ps = connection.prepareStatement(
                    "MERGE INTO _jtabular_setting_ (scope, owner, name, \"value\") "
                            + "KEY (scope, owner, name) VALUES (?, ?, ?, ?)")) {
                for (Map.Entry<String, String> entry : defaults.entrySet()) {
                    ps.setString(1, SCOPE_FILE);
                    ps.setString(2, FILE_OWNER);
                    ps.setString(3, entry.getKey());
                    ps.setString(4, entry.getValue());
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        }
        try (Statement st = connection.createStatement()) {
            st.executeUpdate("DELETE FROM _jtabular_style_rule_ WHERE owner_scope = 'DEFAULT'");
        }
        if (rules != null && !rules.isEmpty()) {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO _jtabular_style_rule_ (owner_scope, owner_id, ordinal, column_name, operator, "
                            + "literal1, literal2, fg_argb, bg_argb, bold, italic) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                for (StyleRule rule : rules) {
                    ps.setString(1, "DEFAULT");
                    ps.setString(2, rule.ownerId() == null || rule.ownerId().isBlank() ? "DEFAULT" : rule.ownerId());
                    ps.setInt(3, rule.ordinal());
                    ps.setString(4, rule.columnName());
                    ps.setString(5, rule.operator());
                    ps.setString(6, rule.literal1());
                    ps.setString(7, rule.literal2());
                    if (rule.fgArgb() == null) {
                        ps.setNull(8, java.sql.Types.INTEGER);
                    } else {
                        ps.setInt(8, rule.fgArgb());
                    }
                    if (rule.bgArgb() == null) {
                        ps.setNull(9, java.sql.Types.INTEGER);
                    } else {
                        ps.setInt(9, rule.bgArgb());
                    }
                    if (rule.bold() == null) {
                        ps.setNull(10, java.sql.Types.BOOLEAN);
                    } else {
                        ps.setBoolean(10, rule.bold());
                    }
                    if (rule.italic() == null) {
                        ps.setNull(11, java.sql.Types.BOOLEAN);
                    } else {
                        ps.setBoolean(11, rule.italic());
                    }
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        }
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
        Map<String, String> values = new java.util.LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT name, \"value\" FROM _jtabular_setting_ WHERE scope = ? AND owner = ?")) {
            ps.setString(1, SCOPE_FILE);
            ps.setString(2, FILE_OWNER);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    values.put(rs.getString(1), rs.getString(2));
                }
            }
        }
        return values;
    }

    /** Reads default style rules in the file snapshot. */
    public static List<StyleRule> readDefaultRules(Connection connection) throws SQLException {
        return readRules(connection, "DEFAULT", "DEFAULT");
    }

    /** Reads one owner's ordered style rules (owner scope/id are exact metadata keys). */
    public static List<StyleRule> readRules(Connection connection, String ownerScope, String ownerId)
            throws SQLException {
        List<StyleRule> rules = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT owner_scope, owner_id, ordinal, column_name, operator, literal1, literal2, "
                        + "fg_argb, bg_argb, bold, italic FROM _jtabular_style_rule_ "
                        + "WHERE owner_scope = ? AND owner_id = ? ORDER BY ordinal")) {
            ps.setString(1, ownerScope);
            ps.setString(2, ownerId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rules.add(readRuleRow(rs));
                }
            }
        }
        return rules;
    }

    /**
     * Effective ordered rule list: an owner's non-empty own list, otherwise the snapshot
     * DEFAULT list as a whole (lists are never concatenated).
     */
    public static List<StyleRule> readEffectiveRules(Connection connection, String ownerScope, String ownerId)
            throws SQLException {
        List<StyleRule> own = readRules(connection, ownerScope, ownerId);
        if (!own.isEmpty()) {
            return own;
        }
        if ("DEFAULT".equals(ownerScope) && "DEFAULT".equals(ownerId)) {
            return own;
        }
        return readRules(connection, "DEFAULT", "DEFAULT");
    }

    /** Replaces one owner's ordered rule list; ordinals are assigned sequentially from 0. */
    public static void replaceRules(Connection connection, String ownerScope, String ownerId,
                                    List<StyleRule> rules) throws SQLException {
        deleteRules(connection, ownerScope, ownerId);
        if (rules == null || rules.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO _jtabular_style_rule_ (owner_scope, owner_id, ordinal, column_name, operator, "
                        + "literal1, literal2, fg_argb, bg_argb, bold, italic) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            int ordinal = 0;
            for (StyleRule rule : rules) {
                if (rule == null) {
                    continue;
                }
                ps.setString(1, ownerScope);
                ps.setString(2, ownerId);
                ps.setInt(3, ordinal++);
                ps.setString(4, rule.columnName());
                ps.setString(5, rule.operator());
                ps.setString(6, rule.literal1());
                ps.setString(7, rule.literal2());
                setNullableInt(ps, 8, rule.fgArgb());
                setNullableInt(ps, 9, rule.bgArgb());
                setNullableBoolean(ps, 10, rule.bold());
                setNullableBoolean(ps, 11, rule.italic());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    public static void deleteRules(Connection connection, String ownerScope, String ownerId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "DELETE FROM _jtabular_style_rule_ WHERE owner_scope = ? AND owner_id = ?")) {
            ps.setString(1, ownerScope);
            ps.setString(2, ownerId);
            ps.executeUpdate();
        }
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
