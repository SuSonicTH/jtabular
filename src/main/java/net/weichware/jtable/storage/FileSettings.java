package net.weichware.jtable.storage;

import net.weichware.jtable.config.ColumnDisplay;
import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.DisplayDefaults;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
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
    public static final String SCOPE_PIVOT = "PIVOT";

    public static final String KEY_LABEL = "display.label";
    public static final String KEY_VISIBLE = "display.visible";
    public static final String KEY_ORDER = "display.order";
    public static final String KEY_WIDTH = "display.width";
    public static final String KEY_ALIGNMENT = "display.alignment";
    public static final String KEY_FORMAT = "display.format";

    private FileSettings() {
    }

    public static String tableOwner(TableRef ref) {
        return ref.schema() + "." + ref.name();
    }

    public static String columnOwner(TableRef ref, String columnName) {
        return tableOwner(ref) + ":" + columnName;
    }

    /** View-level metadata owner: table identity plus view name separated by '#'. */
    public static String viewOwner(TableRef ref, String viewName) {
        return tableOwner(ref) + "#" + viewName;
    }

    /** Column-level metadata owner for a view output label/name. */
    public static String viewColumnOwner(TableRef ref, String viewName, String columnName) {
        return viewOwner(ref, viewName) + ":" + columnName;
    }

    /**
     * Pivot-level metadata owner: table identity plus an unambiguous encoded pivot name.
     * Encoding is terminated by '|' so no pivot owner can be a prefix of another pivot's
     * column owner (names containing ':' or being prefixes of sibling names stay isolated).
     */
    public static String pivotOwner(TableRef ref, String pivotName) {
        String encoded = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString((pivotName == null ? "" : pivotName)
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return tableOwner(ref) + "#" + pivotOwnerPrefix(encoded) + "|";
    }

    /** Column-level metadata owner for a generated pivot column key. */
    public static String pivotColumnOwner(TableRef ref, String pivotName, String columnKey) {
        return pivotOwner(ref, pivotName) + ":" + columnKey;
    }

    /** Prefix that separates pivot names from column keys while avoiding collisions. */
    public static String pivotOwnerPrefix(String encodedPivotName) {
        return "!pivot:" + encodedPivotName;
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

    public static void deleteSetting(Connection connection, String scope, String owner, String name)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "DELETE FROM _jtabular_setting_ WHERE scope = ? AND owner = ? AND name = ?")) {
            ps.setString(1, scope);
            ps.setString(2, owner);
            ps.setString(3, name);
            ps.executeUpdate();
        }
    }

    /**
     * Resolves a setting with column &gt; table &gt; file snapshot precedence. View/table
     * overrides share the TABLE/VIEW owner convention; M1 exposes file snapshot plus
     * table/column lookups for M2/M3.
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

    /**
     * Resolves effective column display settings with column &gt; table &gt; FILE snapshot
     * &gt; built-in/type-default precedence. Returned displays are in effective order.
     */
    public static ColumnDisplayLayout loadColumnLayout(Connection connection, TableRef ref, TableMeta meta)
            throws SQLException {
        return loadLayout(connection, SCOPE_TABLE, tableOwner(ref), tableOwner(ref) + ":", meta);
    }

    /**
     * Resolves effective column display settings for a view: view column override &gt;
     * view-level override &gt; FILE snapshot &gt; built-in/type default.
     */
    public static ColumnDisplayLayout loadViewColumnLayout(Connection connection, TableRef ref,
                                                           String viewName, TableMeta meta) throws SQLException {
        String owner = viewOwner(ref, viewName);
        return loadLayout(connection, SCOPE_VIEW, owner, owner + ":", meta);
    }

    /** Resolves effective column display settings for a saved pivot's generated columns. */
    public static ColumnDisplayLayout loadPivotColumnLayout(Connection connection, TableRef ref,
                                                            String pivotName, TableMeta meta)
            throws SQLException {
        String owner = pivotOwner(ref, pivotName);
        // Pivot columns intentionally inherit only explicit pivot overrides, not file-level
        // format/label defaults (measure formats come from the pivot value definitions).
        Map<String, String> fileSettings = Map.of();
        Map<String, String> scopeSettings = loadScopeSettings(connection, SCOPE_PIVOT, owner);
        Map<String, Map<String, String>> columnSettings = loadColumnSettings(connection, owner + ":");
        int defaultWidth = parseWidth(MetadataSchema.readFileSettings(connection)
                .get(DisplayDefaults.KEY_DEFAULT_WIDTH));
        if (defaultWidth < ColumnDisplay.MIN_WIDTH || defaultWidth > ColumnDisplay.MAX_WIDTH) {
            defaultWidth = ColumnDisplay.DEFAULT_WIDTH;
        }
        List<ColumnDisplay> displays = new ArrayList<>();
        for (int i = 0; i < meta.columns().size(); i++) {
            ColumnMeta column = meta.columns().get(i);
            Map<String, String> perColumn = columnSettings.getOrDefault(column.name(), Map.of());
            String label = firstNonBlank(resolve(perColumn, scopeSettings, fileSettings, KEY_LABEL), column.name());
            boolean visible = parseBoolean(resolve(perColumn, scopeSettings, fileSettings, KEY_VISIBLE), true);
            int order = parseInt(resolve(perColumn, scopeSettings, fileSettings, KEY_ORDER), i);
            if (order < 0) {
                order = i;
            }
            int width = parseInt(resolve(perColumn, scopeSettings, fileSettings, KEY_WIDTH), defaultWidth);
            if (width < ColumnDisplay.MIN_WIDTH || width > ColumnDisplay.MAX_WIDTH) {
                width = defaultWidth;
            }
            ColumnDisplay.Alignment alignment = ColumnDisplay.Alignment.parse(
                    resolve(perColumn, scopeSettings, fileSettings, KEY_ALIGNMENT));
            String format = resolve(perColumn, scopeSettings, fileSettings, KEY_FORMAT);
            displays.add(new ColumnDisplay(column.name(), label, visible, order, width, alignment,
                    format == null ? "" : format));
        }
        return new ColumnDisplayLayout(meta, displays);
    }

    private static ColumnDisplayLayout loadLayout(Connection connection, String scope, String scopeOwner,
                                                   String columnPrefix, TableMeta meta) throws SQLException {
        Map<String, String> fileSettings = MetadataSchema.readFileSettings(connection);
        Map<String, String> scopeSettings = loadScopeSettings(connection, scope, scopeOwner);
        Map<String, Map<String, String>> columnSettings = loadColumnSettings(connection, columnPrefix);
        int defaultWidth = parseWidth(fileSettings.get(DisplayDefaults.KEY_DEFAULT_WIDTH));
        if (defaultWidth < ColumnDisplay.MIN_WIDTH || defaultWidth > ColumnDisplay.MAX_WIDTH) {
            defaultWidth = ColumnDisplay.DEFAULT_WIDTH;
        }
        List<ColumnDisplay> displays = new ArrayList<>();
        for (int i = 0; i < meta.columns().size(); i++) {
            ColumnMeta column = meta.columns().get(i);
            Map<String, String> perColumn = columnSettings.getOrDefault(column.name(), Map.of());
            String label = firstNonBlank(resolve(perColumn, scopeSettings, fileSettings, KEY_LABEL), column.name());
            boolean visible = parseBoolean(resolve(perColumn, scopeSettings, fileSettings, KEY_VISIBLE), true);
            int order = parseInt(resolve(perColumn, scopeSettings, fileSettings, KEY_ORDER), i);
            if (order < 0) {
                order = i;
            }
            int width = parseInt(resolve(perColumn, scopeSettings, fileSettings, KEY_WIDTH), defaultWidth);
            if (width < ColumnDisplay.MIN_WIDTH || width > ColumnDisplay.MAX_WIDTH) {
                width = defaultWidth;
            }
            ColumnDisplay.Alignment alignment = ColumnDisplay.Alignment.parse(
                    resolve(perColumn, scopeSettings, fileSettings, KEY_ALIGNMENT));
            String format = resolve(perColumn, scopeSettings, fileSettings, KEY_FORMAT);
            displays.add(new ColumnDisplay(column.name(), label, visible, order, width, alignment,
                    format == null ? "" : format));
        }
        return new ColumnDisplayLayout(meta, displays);
    }

    private static int parseWidth(String value) {
        int parsed = parseInt(value, ColumnDisplay.DEFAULT_WIDTH);
        return parsed <= 0 ? ColumnDisplay.DEFAULT_WIDTH : parsed;
    }

    private static Map<String, String> loadScopeSettings(Connection connection, String scope, String owner)
            throws SQLException {
        Map<String, String> values = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT name, \"value\" FROM _jtabular_setting_ WHERE scope = ? AND owner = ?")) {
            ps.setString(1, scope);
            ps.setString(2, owner);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    values.put(rs.getString(1), rs.getString(2));
                }
            }
        }
        return values;
    }

    private static Map<String, Map<String, String>> loadColumnSettings(Connection connection, String prefix)
            throws SQLException {
        Map<String, Map<String, String>> values = new LinkedHashMap<>();
        String pattern = escapeLike(prefix) + "%";
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT owner, name, \"value\" FROM _jtabular_setting_ "
                        + "WHERE scope = ? AND owner LIKE ? ESCAPE '\\'")) {
            ps.setString(1, SCOPE_COLUMN);
            ps.setString(2, pattern);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String owner = rs.getString(1);
                    if (owner == null || !owner.startsWith(prefix)) {
                        continue;
                    }
                    String columnName = owner.substring(prefix.length());
                    values.computeIfAbsent(columnName, key -> new LinkedHashMap<>())
                            .put(rs.getString(2), rs.getString(3));
                }
            }
        }
        return values;
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static String resolve(Map<String, String> column, Map<String, String> table,
                                  Map<String, String> file, String name) {
        if (column.containsKey(name)) {
            return column.get(name);
        }
        if (table.containsKey(name)) {
            return table.get(name);
        }
        return file.get(name);
    }

    private static String firstNonBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static boolean parseBoolean(String value, boolean fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return Boolean.parseBoolean(value.trim());
    }

    private static int parseInt(String value, int fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
