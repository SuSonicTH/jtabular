package net.weichware.jtable.storage;

import net.weichware.jtable.config.DisplayDefaults;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.TableRef;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Resolution of display settings inside a project file: column override &gt; table/view
 * override &gt; FILE snapshot (built-in defaults fill missing snapshot keys).
 */
public final class FileSettings {

    public static final String SCOPE_COLUMN = "COLUMN";
    public static final String SCOPE_TABLE = "TABLE";
    public static final String SCOPE_VIEW = "VIEW";

    private FileSettings() {
    }

    public static String tableOwner(TableRef ref) {
        return ref.schema() + "." + ref.name();
    }

    public static String columnOwner(TableRef ref, String columnName) {
        return tableOwner(ref) + ":" + columnName;
    }

    public static Map<String, String> snapshot(Connection connection) throws SQLException {
        return MetadataSchema.readFileSettings(connection);
    }

    public static DisplayFormats loadFormats(Connection connection) throws SQLException {
        return new DisplayFormats(MetadataSchema.readFileSettings(connection), Locale.getDefault());
    }

    public static String getSetting(Connection connection, String scope, String owner, String name)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT \"value\" FROM _jtabular_setting_ WHERE scope = ? AND owner = ? AND name = ?")) {
            ps.setString(1, scope);
            ps.setString(2, owner);
            ps.setString(3, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    public static void putSetting(Connection connection, String scope, String owner, String name, String value)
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

    /**
     * Resolves a setting with column &gt; table &gt; file snapshot precedence. View/table
     * overrides share the TABLE/VIEW owner convention defined in PLAN.md; M1 exposes file
     * snapshot plus table/column lookups for M2/M3.
     */
    public static String resolve(Connection connection, TableRef table, String columnName, String name)
            throws SQLException {
        String value = null;
        if (columnName != null) {
            value = getSetting(connection, SCOPE_COLUMN, columnOwner(table, columnName), name);
        }
        if (value == null) {
            value = getSetting(connection, SCOPE_TABLE, tableOwner(table), name);
        }
        if (value == null) {
            value = getSetting(connection, MetadataSchema.SCOPE_FILE, MetadataSchema.FILE_OWNER, name);
        }
        if (value == null) {
            value = DisplayDefaults.BUILT_IN.get(name);
        }
        return value;
    }

    /** Reads all settings relevant to a column in one call (for properties/formatting). */
    public static Map<String, String> effectiveDefaults(Connection connection) throws SQLException {
        Map<String, String> values = new LinkedHashMap<>(MetadataSchema.readFileSettings(connection));
        return values;
    }
}
