package net.weichware.jtable.views;

import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.FileSettings;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persistence for app-only view definitions in {@code _jtabular_view_}. Views are stored
 * per exact base table identity (schema, table); at most one view per table is default.
 */
public final class ViewRepository {

    private ViewRepository() {
    }

    public static List<ViewDefinition> listAll(Connection connection) throws SQLException {
        List<ViewDefinition> views = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT schema_name, table_name, view_name, sql_text, source_mode, builder_json, is_default "
                        + "FROM _jtabular_view_ ORDER BY schema_name, table_name, view_name");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                views.add(readRow(rs));
            }
        }
        return List.copyOf(views);
    }

    public static Map<TableRef, List<ViewDefinition>> listByTable(Connection connection) throws SQLException {
        Map<TableRef, List<ViewDefinition>> map = new LinkedHashMap<>();
        for (ViewDefinition view : listAll(connection)) {
            map.computeIfAbsent(view.table(), key -> new ArrayList<>()).add(view);
        }
        for (Map.Entry<TableRef, List<ViewDefinition>> entry : map.entrySet()) {
            entry.getValue().sort(Comparator.comparing(ViewDefinition::name));
        }
        return map;
    }

    public static List<ViewDefinition> list(Connection connection, TableRef table) throws SQLException {
        List<ViewDefinition> views = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT schema_name, table_name, view_name, sql_text, source_mode, builder_json, is_default "
                        + "FROM _jtabular_view_ WHERE schema_name = ? AND table_name = ? ORDER BY view_name")) {
            ps.setString(1, table.schema());
            ps.setString(2, table.name());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    views.add(readRow(rs));
                }
            }
        }
        return List.copyOf(views);
    }

    public static ViewDefinition find(Connection connection, TableRef table, String viewName)
            throws SQLException {
        if (table == null || viewName == null) {
            return null;
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT schema_name, table_name, view_name, sql_text, source_mode, builder_json, is_default "
                        + "FROM _jtabular_view_ WHERE schema_name = ? AND table_name = ? AND view_name = ?")) {
            ps.setString(1, table.schema());
            ps.setString(2, table.name());
            ps.setString(3, viewName);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? readRow(rs) : null;
            }
        }
    }

    public static boolean exists(Connection connection, TableRef table, String viewName) throws SQLException {
        return find(connection, table, viewName) != null;
    }

    /**
     * Upserts a view definition. A default view clears the default flag from sibling views;
     * a non-default row simply replaces that view's row (so editing a default view can clear
     * its default flag).
     */
    public static void save(Connection connection, ViewDefinition view) throws SQLException {
        if (view.table() == null) {
            throw new IllegalArgumentException("View table is required");
        }
        String nameError = ViewDefinition.validateName(view.name());
        if (nameError != null) {
            throw new IllegalArgumentException(nameError);
        }
        if (view.isDefault()) {
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE _jtabular_view_ SET is_default = FALSE "
                            + "WHERE schema_name = ? AND table_name = ? AND view_name <> ?")) {
                ps.setString(1, view.table().schema());
                ps.setString(2, view.table().name());
                ps.setString(3, view.name());
                ps.executeUpdate();
            }
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "MERGE INTO _jtabular_view_ (schema_name, table_name, view_name, sql_text, source_mode, "
                        + "builder_json, is_default) KEY (schema_name, table_name, view_name) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, view.table().schema());
            ps.setString(2, view.table().name());
            ps.setString(3, view.name());
            ps.setString(4, view.sqlText());
            ps.setString(5, view.sourceMode());
            ps.setString(6, view.isBuilderMode() ? view.builderJson() : null);
            ps.setBoolean(7, view.isDefault());
            ps.executeUpdate();
        }
    }

    public static void delete(Connection connection, TableRef table, String viewName) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "DELETE FROM _jtabular_view_ WHERE schema_name = ? AND table_name = ? AND view_name = ?")) {
            ps.setString(1, table.schema());
            ps.setString(2, table.name());
            ps.setString(3, viewName);
            ps.executeUpdate();
        }
    }

    public static void setDefault(Connection connection, TableRef table, String viewName) throws SQLException {
        ViewDefinition view = find(connection, table, viewName);
        if (view == null) {
            throw new IllegalArgumentException("View \"" + viewName + "\" does not exist");
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE _jtabular_view_ SET is_default = (view_name = ?) "
                        + "WHERE schema_name = ? AND table_name = ?")) {
            ps.setString(1, viewName);
            ps.setString(2, table.schema());
            ps.setString(3, table.name());
            ps.executeUpdate();
        }
    }

    public static void clearDefault(Connection connection, TableRef table) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE _jtabular_view_ SET is_default = FALSE WHERE schema_name = ? AND table_name = ?")) {
            ps.setString(1, table.schema());
            ps.setString(2, table.name());
            ps.executeUpdate();
        }
    }

    public static String uniqueCopyName(Connection connection, TableRef table, String baseName)
            throws SQLException {
        String base = (baseName == null ? "View" : baseName) + " copy";
        if (!exists(connection, table, base)) {
            return base;
        }
        int suffix = 2;
        while (true) {
            String candidate = base + " " + suffix;
            if (!exists(connection, table, candidate)) {
                return candidate;
            }
            suffix++;
        }
    }

    /** Copies view-scope display settings and style rules from one view to another (used by duplicate). */
    public static void copyViewMetadata(Connection connection, TableRef table, String sourceView,
                                        String targetView) throws SQLException {
        String sourceOwner = FileSettings.viewOwner(table, sourceView);
        String targetOwner = FileSettings.viewOwner(table, targetView);
        // Copy VIEW-scope settings.
        Map<String, String> viewSettings = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT name, \"value\" FROM _jtabular_setting_ WHERE scope = ? AND owner = ?")) {
            ps.setString(1, FileSettings.SCOPE_VIEW);
            ps.setString(2, sourceOwner);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    viewSettings.put(rs.getString(1), rs.getString(2));
                }
            }
        }
        for (Map.Entry<String, String> entry : viewSettings.entrySet()) {
            FileSettings.putSetting(connection, FileSettings.SCOPE_VIEW, targetOwner, entry.getKey(), entry.getValue());
        }
        // Copy COLUMN-scope view column settings.
        String prefix = sourceOwner + ":";
        String pattern = escapeLike(prefix) + "%";
        List<String[]> copied = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT owner, name, \"value\" FROM _jtabular_setting_ "
                        + "WHERE scope = ? AND owner LIKE ? ESCAPE '\\'")) {
            ps.setString(1, FileSettings.SCOPE_COLUMN);
            ps.setString(2, pattern);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String owner = rs.getString(1);
                    if (owner == null || !owner.startsWith(prefix)) {
                        continue;
                    }
                    String column = owner.substring(prefix.length());
                    copied.add(new String[]{owner, column, rs.getString(2), rs.getString(3)});
                }
            }
        }
        for (String[] row : copied) {
            FileSettings.putSetting(connection, FileSettings.SCOPE_COLUMN,
                    targetOwner + ":" + row[1], row[2], row[3]);
        }
        // Copy style rules for the VIEW owner.
        List<net.weichware.jtable.model.StyleRule> rules = net.weichware.jtable.storage.MetadataSchema
                .readRules(connection, net.weichware.jtable.model.StyleRuleValidator.SCOPE_VIEW, sourceOwner);
        if (!rules.isEmpty()) {
            net.weichware.jtable.storage.MetadataSchema.replaceRules(connection,
                    net.weichware.jtable.model.StyleRuleValidator.SCOPE_VIEW, targetOwner, rules);
        }
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static ViewDefinition readRow(ResultSet rs) throws SQLException {
        TableRef table = new TableRef(rs.getString(1), rs.getString(2));
        return new ViewDefinition(table, rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getBoolean(7));
    }
}
