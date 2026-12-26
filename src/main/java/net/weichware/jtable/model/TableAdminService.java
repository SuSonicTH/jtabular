package net.weichware.jtable.model;

import net.weichware.jtable.storage.ProjectSettings;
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
        if (target.equalsIgnoreCase(table.name())) {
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

    private static DeleteResult deleteOnConnection(Connection connection, TableRef requested, boolean[] partial)
            throws SQLException {
        TableRef table = SchemaIntrospector.actualRef(connection, requested);
        if (table == null) {
            throw new TableAdminException("Table not found: " + requested.displayName());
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
            List<String> removedDiffs = new ArrayList<>();
            List<String> brokenDiffs = new ArrayList<>();
            try {
                brokenDiffs.addAll(net.weichware.jtable.diff.DiffDefinitionRepository
                        .definitionsReferencingTableB(connection, table));
                removedDiffs.addAll(net.weichware.jtable.diff.DiffDefinitionRepository
                        .deleteByTableA(connection, table));
            } catch (SQLException e) {
                if (!isMissingDiffTable(e)) {
                    throw e;
                }
            }
            for (String diff : removedDiffs) {
                warnings.add("Removed diff definition \"" + diff + "\" belonging to deleted table "
                        + table.displayName());
            }
            for (String diff : brokenDiffs) {
                warnings.add("Diff definition \"" + diff + "\" references deleted table "
                        + table.displayName() + " as Table B; it must be reconfigured before use");
            }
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
            List<ProjectSettings.SettingEntry> settings = ProjectSettings.readAllSettings(connection);
            List<ProjectSettings.SettingEntry> kept = new ArrayList<>();
            int removedSettings = 0;
            for (ProjectSettings.SettingEntry row : settings) {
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
                ProjectSettings.replaceAllSettings(connection, kept);
            }
            List<StyleRule> styles = ProjectSettings.readAllRules(connection);
            List<StyleRule> keptStyles = new ArrayList<>();
            int removedRules = 0;
            for (StyleRule row : styles) {
                boolean belongs = ("TABLE".equals(row.ownerScope()) && row.ownerId().equals(tableOwner))
                        || (("VIEW".equals(row.ownerScope()) || "PIVOT".equals(row.ownerScope()))
                        && row.ownerId().startsWith(tableOwner + "#"));
                if (belongs) {
                    removedRules++;
                } else {
                    keptStyles.add(row);
                }
            }
            if (removedRules > 0) {
                ProjectSettings.replaceAllRules(connection, keptStyles);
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

    private static boolean isMissingDiffTable(SQLException e) {
        String state = e.getSQLState();
        String message = e.getMessage();
        return "42S02".equals(state) || (message != null
                && message.toLowerCase(java.util.Locale.ROOT).contains("_jtabular_diff_")
                && message.toLowerCase(java.util.Locale.ROOT).contains("not found"));
    }

}
