package net.weichware.jtable.model;

import net.weichware.jtable.storage.SqlIdentifiers;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Table rename/delete operations with view and display/style metadata maintenance. Rename
 * uses the business-copy alter path; delete drops the table and removes its view definitions
 * and metadata in one settings transaction, returning warnings for removed views.
 */
public final class TableAdminService {

    public record DeleteResult(TableRef table, List<String> removedViews, List<String> warnings) {
        public DeleteResult {
            removedViews = removedViews == null ? List.of() : List.copyOf(removedViews);
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
        }
    }

    public static class TableAdminException extends RuntimeException {
        private final boolean partialState;

        public TableAdminException(String message) {
            this(message, false, null);
        }

        public TableAdminException(String message, boolean partialState, Throwable cause) {
            super(message, cause);
            this.partialState = partialState;
        }

        public boolean partialState() {
            return partialState;
        }
    }

    private TableAdminService() {
    }

    /** Renames a table (business copy) and updates view/display/style metadata with warnings. */
    public static TableAlterService.AlterResult renameTable(Workspace workspace, TableRef table, String newName) {
        String target = newName == null ? "" : newName.trim();
        if (target.isBlank()) {
            throw new TableAdminException("New table name is required");
        }
        if (target.equals(table.name())) {
            throw new TableAdminException("New table name must differ from \"" + table.name() + "\"");
        }
        if (SchemaIntrospector.isInternalName(target)) {
            throw new TableAdminException("Table names starting with _jtabular_ are reserved");
        }
        TableMeta meta;
        try {
            meta = workspace.withConnection(connection -> {
                if (!SchemaIntrospector.tableExists(connection, table.schema(), table.name())) {
                    throw new TableAdminException("Table not found: " + table.displayName());
                }
                if (SchemaIntrospector.tableExists(connection, table.schema(), target)) {
                    throw new TableAdminException("A table named \"" + target + "\" already exists in "
                            + table.schema());
                }
                return SchemaIntrospector.loadTable(connection, table);
            });
        } catch (StorageException e) {
            if (e.getCause() instanceof TableAdminException tae) {
                throw tae;
            }
            throw new TableAdminException("Could not read table metadata: " + e.getMessage(), false, e);
        }
        try {
            return TableAlterService.alter(workspace, TableAlterService.identityModification(meta, target));
        } catch (TableAlterService.AlterException e) {
            throw new TableAdminException(e.getMessage(), e.partialState(), e);
        }
    }

    /** Deletes a table and its view definitions/display settings/style rules with warnings. */
    public static DeleteResult deleteTable(Workspace workspace, TableRef table) {
        boolean[] partial = {false};
        DeleteResult result;
        try {
            result = workspace.withConnection(connection -> deleteOnConnection(connection, table, partial));
        } catch (StorageException e) {
            if (e.getCause() instanceof TableAdminException tae) {
                if (tae.partialState() || partial[0]) {
                    workspace.markDirty();
                    workspace.bumpGeneration();
                }
                throw tae;
            }
            if (partial[0]) {
                workspace.markDirty();
                workspace.bumpGeneration();
                throw new TableAdminException("Table deletion failed: " + e.getMessage()
                        + "; metadata cleanup may be incomplete. Discard the project or reopen the original file.",
                        true, e);
            }
            throw new TableAdminException("Table deletion failed: " + e.getMessage(), false, e);
        } catch (TableAdminException e) {
            if (e.partialState() || partial[0]) {
                workspace.markDirty();
                workspace.bumpGeneration();
            }
            throw e;
        }
        workspace.markDirty();
        workspace.bumpGeneration();
        return result;
    }

    private record ViewRow(String name, String sql) {
    }

    private record SettingRow(String scope, String owner, String name, String value) {
    }

    private record StyleRow(String scope, String owner, int ordinal, String column, String operator,
                            String lit1, String lit2, Integer fg, Integer bg, Boolean bold, Boolean italic) {
    }

    private static DeleteResult deleteOnConnection(Connection connection, TableRef table, boolean[] partial)
            throws SQLException {
        if (!SchemaIntrospector.tableExists(connection, table.schema(), table.name())) {
            throw new TableAdminException("Table not found: " + table.displayName());
        }
        List<ViewRow> views = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT view_name, sql_text FROM _jtabular_view_ WHERE schema_name = ? AND table_name = ? "
                        + "ORDER BY view_name")) {
            ps.setString(1, table.schema());
            ps.setString(2, table.name());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    views.add(new ViewRow(rs.getString(1), rs.getString(2)));
                }
            }
        }
        try (Statement st = connection.createStatement()) {
            st.executeUpdate("DROP TABLE " + SqlIdentifiers.qualified(table.schema(), table.name()));
        } catch (SQLException e) {
            throw new TableAdminException("Could not delete table \"" + table.name() + "\": " + e.getMessage(),
                    false, e);
        }
        List<String> removedViews = views.stream().map(ViewRow::name).toList();
        List<String> removedPivots = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT pivot_name FROM _jtabular_pivot_ WHERE schema_name = ? AND table_name = ? "
                        + "ORDER BY pivot_name")) {
            ps.setString(1, table.schema());
            ps.setString(2, table.name());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    removedPivots.add(rs.getString(1));
                }
            }
        } catch (SQLException ignored) {
            // Older workspaces may not have the pivot table yet.
        }
        List<String> warnings = new ArrayList<>();
        for (String view : removedViews) {
            warnings.add("Removed view \"" + view + "\" belonging to deleted table " + table.displayName());
        }
        for (String pivot : removedPivots) {
            warnings.add("Removed pivot \"" + pivot + "\" belonging to deleted table " + table.displayName());
        }
        String tableOwner = table.schema() + "." + table.name();
        boolean autoCommit = connection.getAutoCommit();
        try {
            connection.setAutoCommit(false);
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM _jtabular_view_ WHERE schema_name = ? AND table_name = ?")) {
                ps.setString(1, table.schema());
                ps.setString(2, table.name());
                ps.executeUpdate();
            }
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM _jtabular_pivot_ WHERE schema_name = ? AND table_name = ?")) {
                ps.setString(1, table.schema());
                ps.setString(2, table.name());
                ps.executeUpdate();
            } catch (SQLException ignored) {
                // Older workspaces may not have the pivot table yet.
            }
            List<SettingRow> settings = new ArrayList<>();
            try (Statement st = connection.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT scope, owner, name, \"value\" FROM _jtabular_setting_")) {
                while (rs.next()) {
                    settings.add(new SettingRow(rs.getString(1), rs.getString(2), rs.getString(3),
                            rs.getString(4)));
                }
            }
            List<SettingRow> kept = new ArrayList<>();
            int removedSettings = 0;
            for (SettingRow row : settings) {
                boolean remove = false;
                if ("TABLE".equals(row.scope()) || "VIEW".equals(row.scope())
                        || "PIVOT".equals(row.scope())) {
                    remove = row.owner().equals(tableOwner) || row.owner().startsWith(tableOwner + "#");
                } else if ("COLUMN".equals(row.scope())) {
                    remove = row.owner().startsWith(tableOwner + ":")
                            || row.owner().startsWith(tableOwner + "#");
                }
                if (remove) {
                    removedSettings++;
                } else {
                    kept.add(row);
                }
            }
            if (removedSettings > 0) {
                try (Statement st = connection.createStatement()) {
                    st.executeUpdate("DELETE FROM _jtabular_setting_");
                }
                try (PreparedStatement ps = connection.prepareStatement(
                        "INSERT INTO _jtabular_setting_ (scope, owner, name, \"value\") VALUES (?, ?, ?, ?)")) {
                    for (SettingRow row : kept) {
                        ps.setString(1, row.scope());
                        ps.setString(2, row.owner());
                        ps.setString(3, row.name());
                        ps.setString(4, row.value());
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
            }
            List<StyleRow> styles = new ArrayList<>();
            try (Statement st = connection.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT owner_scope, owner_id, ordinal, column_name, operator, literal1, literal2, "
                                 + "fg_argb, bg_argb, bold, italic FROM _jtabular_style_rule_ "
                                 + "ORDER BY owner_scope, owner_id, ordinal")) {
                while (rs.next()) {
                    styles.add(new StyleRow(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getString(4),
                            rs.getString(5), rs.getString(6), rs.getString(7),
                            (Integer) rs.getObject(8), (Integer) rs.getObject(9),
                            (Boolean) rs.getObject(10), (Boolean) rs.getObject(11)));
                }
            }
            List<StyleRow> keptStyles = new ArrayList<>();
            int removedRules = 0;
            for (StyleRow row : styles) {
                boolean belongs = ("TABLE".equals(row.scope()) && row.owner().equals(tableOwner))
                        || (("VIEW".equals(row.scope()) || "PIVOT".equals(row.scope()))
                        && row.owner().startsWith(tableOwner + "#"));
                if (belongs) {
                    removedRules++;
                } else {
                    keptStyles.add(row);
                }
            }
            if (removedRules > 0) {
                try (Statement st = connection.createStatement()) {
                    st.executeUpdate("DELETE FROM _jtabular_style_rule_");
                }
                try (PreparedStatement ps = connection.prepareStatement(
                        "INSERT INTO _jtabular_style_rule_ (owner_scope, owner_id, ordinal, column_name, operator, "
                                + "literal1, literal2, fg_argb, bg_argb, bold, italic) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                    for (StyleRow row : keptStyles) {
                        ps.setString(1, row.scope());
                        ps.setString(2, row.owner());
                        ps.setInt(3, row.ordinal());
                        ps.setString(4, row.column());
                        ps.setString(5, row.operator());
                        ps.setString(6, row.lit1());
                        ps.setString(7, row.lit2());
                        if (row.fg() == null) {
                            ps.setNull(8, java.sql.Types.INTEGER);
                        } else {
                            ps.setInt(8, row.fg());
                        }
                        if (row.bg() == null) {
                            ps.setNull(9, java.sql.Types.INTEGER);
                        } else {
                            ps.setInt(9, row.bg());
                        }
                        if (row.bold() == null) {
                            ps.setNull(10, java.sql.Types.BOOLEAN);
                        } else {
                            ps.setBoolean(10, row.bold());
                        }
                        if (row.italic() == null) {
                            ps.setNull(11, java.sql.Types.BOOLEAN);
                        } else {
                            ps.setBoolean(11, row.italic());
                        }
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
            }
            if (removedSettings > 0 || removedRules > 0) {
                warnings.add("Removed display/style metadata for deleted table " + table.displayName());
            }
            connection.commit();
            return new DeleteResult(table, removedViews, warnings);
        } catch (SQLException | RuntimeException e) {
            partial[0] = true;
            try {
                connection.rollback();
            } catch (SQLException rollbackFailure) {
                e.addSuppressed(rollbackFailure);
            }
            throw new TableAdminException("Table \"" + table.name()
                    + "\" was deleted, but metadata cleanup failed: " + e.getMessage()
                    + ". The workspace may be partially modified; discard the project or reopen the original file.",
                    true, e);
        } finally {
            try {
                connection.setAutoCommit(autoCommit);
            } catch (SQLException ignored) {
                // best effort
            }
        }
    }
}
