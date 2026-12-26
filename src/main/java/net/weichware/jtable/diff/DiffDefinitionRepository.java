package net.weichware.jtable.diff;

import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.MetadataSchema;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Persistence for saved diff definitions in {@code _jtabular_diff_} anchored to Table A.
 * Reads tolerate older workspaces without the table; newer config versions are rejected.
 */
public final class DiffDefinitionRepository {

    private DiffDefinitionRepository() {
    }

    public static List<DiffDefinition> listAll(Connection connection) throws SQLException {
        try {
            List<DiffDefinition> result = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT schema_name, table_name, diff_name, config_json "
                            + "FROM _jtabular_diff_ ORDER BY schema_name, table_name, diff_name");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(readRow(rs));
                }
            }
            return List.copyOf(result);
        } catch (SQLException e) {
            if (isMissingTable(e)) {
                return List.of();
            }
            throw e;
        }
    }


    /** Tolerant explorer listing: malformed/newer rows are skipped and reported, siblings stay. */
    public static List<DiffDefinition> listAllLenient(Connection connection,
                                                      java.util.function.Consumer<String> warning) throws SQLException {
        try {
            List<DiffDefinition> result = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT schema_name, table_name, diff_name, config_json "
                            + "FROM _jtabular_diff_ ORDER BY schema_name, table_name, diff_name");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    try {
                        result.add(readRow(rs));
                    } catch (RuntimeException e) {
                        if (warning != null) {
                            warning.accept("Ignored unreadable diff definition \"" + rs.getString(3)
                                    + "\": " + e.getMessage());
                        }
                    }
                }
            }
            return List.copyOf(result);
        } catch (SQLException e) {
            if (isMissingTable(e)) {
                return List.of();
            }
            throw e;
        }
    }

    public static List<DiffDefinition> listByTableALenient(Connection connection, TableRef tableA,
                                                           java.util.function.Consumer<String> warning)
            throws SQLException {
        if (tableA == null) {
            return List.of();
        }
        try {
            List<DiffDefinition> result = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT schema_name, table_name, diff_name, config_json "
                            + "FROM _jtabular_diff_ WHERE schema_name = ? AND table_name = ? "
                            + "ORDER BY diff_name")) {
                ps.setString(1, tableA.schema());
                ps.setString(2, tableA.name());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        try {
                            result.add(readRow(rs));
                        } catch (RuntimeException e) {
                            if (warning != null) {
                                warning.accept("Ignored unreadable diff definition \"" + rs.getString(3)
                                        + "\": " + e.getMessage());
                            }
                        }
                    }
                }
            }
            return List.copyOf(result);
        } catch (SQLException e) {
            if (isMissingTable(e)) {
                return List.of();
            }
            throw e;
        }
    }

    public static List<DiffDefinition> listByTableA(Connection connection, TableRef tableA) throws SQLException {
        if (tableA == null) {
            return List.of();
        }
        try {
            List<DiffDefinition> result = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT schema_name, table_name, diff_name, config_json "
                            + "FROM _jtabular_diff_ WHERE schema_name = ? AND table_name = ? "
                            + "ORDER BY diff_name")) {
                ps.setString(1, tableA.schema());
                ps.setString(2, tableA.name());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        result.add(readRow(rs));
                    }
                }
            }
            return List.copyOf(result);
        } catch (SQLException e) {
            if (isMissingTable(e)) {
                return List.of();
            }
            throw e;
        }
    }

    public static DiffDefinition find(Connection connection, TableRef tableA, String name) throws SQLException {
        if (tableA == null || name == null || name.isBlank()) {
            return null;
        }
        String trimmed = name.trim();
        try {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT schema_name, table_name, diff_name, config_json FROM _jtabular_diff_ "
                            + "WHERE schema_name = ? AND table_name = ? AND diff_name = ?")) {
                ps.setString(1, tableA.schema());
                ps.setString(2, tableA.name());
                ps.setString(3, trimmed);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return readRow(rs);
                    }
                }
            }
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT schema_name, table_name, diff_name, config_json FROM _jtabular_diff_ "
                            + "WHERE schema_name = ? AND table_name = ? AND LOWER(diff_name) = LOWER(?)")) {
                ps.setString(1, tableA.schema());
                ps.setString(2, tableA.name());
                ps.setString(3, trimmed);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? readRow(rs) : null;
                }
            }
        } catch (SQLException e) {
            if (isMissingTable(e)) {
                return null;
            }
            throw e;
        }
    }

    public static boolean exists(Connection connection, TableRef tableA, String name) throws SQLException {
        return find(connection, tableA, name) != null;
    }

    /** Saves or replaces a validated definition (caller enforces case-insensitive uniqueness when creating). */
    public static void save(Connection connection, DiffDefinition definition) throws SQLException {
        if (definition == null || definition.tableA() == null) {
            throw new IllegalArgumentException("Diff definition Table A is required");
        }
        String nameError = DiffDefinition.validateName(definition.name());
        if (nameError != null) {
            throw new IllegalArgumentException(nameError);
        }
        String normalizedName = definition.name().trim();
        DiffConfig normalizedConfig = DiffConfigValidator.normalize(definition.config());
        DiffDefinition collision = find(connection, definition.tableA(), normalizedName);
        if (collision != null && !collision.name().equals(normalizedName)) {
            throw new IllegalArgumentException("A diff definition named \"" + collision.name()
                    + "\" already exists for " + definition.tableA().displayName());
        }
        String json = DiffConfig.Json.toJson(normalizedConfig);
        try {
            merge(connection, definition.tableA(), normalizedName, json);
        } catch (SQLException e) {
            if (isMissingTable(e)) {
                MetadataSchema.createTables(connection);
                merge(connection, definition.tableA(), normalizedName, json);
                return;
            }
            throw e;
        }
    }

    private static void merge(Connection connection, TableRef tableA, String name, String json)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "MERGE INTO _jtabular_diff_ (schema_name, table_name, diff_name, config_json) "
                        + "KEY (schema_name, table_name, diff_name) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, tableA.schema());
            ps.setString(2, tableA.name());
            ps.setString(3, name);
            ps.setString(4, json);
            ps.executeUpdate();
        }
    }

    public static void delete(Connection connection, TableRef tableA, String name) throws SQLException {
        if (tableA == null || name == null) {
            return;
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "DELETE FROM _jtabular_diff_ WHERE schema_name = ? AND table_name = ? AND diff_name = ?")) {
            ps.setString(1, tableA.schema());
            ps.setString(2, tableA.name());
            ps.setString(3, name.trim());
            ps.executeUpdate();
        } catch (SQLException e) {
            if (!isMissingTable(e)) {
                throw e;
            }
        }
    }

    /**
     * Renames a definition. A collision with another definition (case-insensitive) is rejected;
     * changing only case of the same definition is allowed.
     */
    public static void rename(Connection connection, TableRef tableA, String oldName, String newName)
            throws SQLException {
        String nameError = DiffDefinition.validateName(newName);
        if (nameError != null) {
            throw new IllegalArgumentException(nameError);
        }
        String normalizedNew = newName.trim();
        if (oldName == null || oldName.isBlank()) {
            throw new IllegalArgumentException("Diff definition name is required");
        }
        String oldTrimmed = oldName.trim();
        DiffDefinition collision = find(connection, tableA, normalizedNew);
        if (collision != null && !collision.name().equalsIgnoreCase(oldTrimmed)) {
            throw new IllegalArgumentException("A diff definition named \"" + normalizedNew
                    + "\" already exists for " + tableA.displayName());
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE _jtabular_diff_ SET diff_name = ? "
                        + "WHERE schema_name = ? AND table_name = ? AND diff_name = ?")) {
            ps.setString(1, normalizedNew);
            ps.setString(2, tableA.schema());
            ps.setString(3, tableA.name());
            ps.setString(4, oldTrimmed);
            ps.executeUpdate();
        } catch (SQLException e) {
            if (isMissingTable(e)) {
                throw new IllegalArgumentException("Diff definition \"" + oldTrimmed + "\" does not exist");
            }
            throw e;
        }
    }

    public static List<DiffDefinition> listAll(Workspace workspace) {
        return workspace.withConnection(DiffDefinitionRepository::listAll);
    }

    public static List<DiffDefinition> listByTableA(Workspace workspace, TableRef tableA) {
        return workspace.withConnection(c -> listByTableA(c, tableA));
    }

    public static List<DiffDefinition> list(Workspace workspace, TableRef tableA) {
        return listByTableA(workspace, tableA);
    }

    public static DiffDefinition find(Workspace workspace, TableRef tableA, String name) {
        return workspace.withConnection(c -> find(c, tableA, name));
    }

    public static void save(Workspace workspace, DiffDefinition definition) {
        workspace.withConnection(connection -> {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                save(connection, definition);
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
        workspace.markDirty();
        workspace.bumpGeneration();
    }

    public static void delete(Workspace workspace, TableRef tableA, String name) {
        workspace.withConnection(connection -> {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                delete(connection, tableA, name);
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
        workspace.markDirty();
        workspace.bumpGeneration();
    }

    public static void rename(Workspace workspace, TableRef tableA, String oldName, String newName) {
        try {
            workspace.withConnection(connection -> {
                boolean autoCommit = connection.getAutoCommit();
                connection.setAutoCommit(false);
                try {
                    rename(connection, tableA, oldName, newName);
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
        } catch (StorageException e) {
            throw e;
        }
        workspace.markDirty();
        workspace.bumpGeneration();
    }

    public static String uniqueName(Connection connection, TableRef tableA, String baseName) throws SQLException {
        String base = baseName == null || baseName.isBlank() ? "Diff" : baseName.trim();
        if (find(connection, tableA, base) == null) {
            return base;
        }
        int suffix = 2;
        while (true) {
            String candidate = base + " " + suffix;
            if (find(connection, tableA, candidate) == null) {
                return candidate;
            }
            suffix++;
        }
    }

    private static DiffDefinition readRow(ResultSet rs) throws SQLException {
        TableRef tableA = new TableRef(rs.getString(1), rs.getString(2));
        String name = rs.getString(3);
        String json = rs.getString(4);
        DiffConfig config = DiffConfig.Json.fromJson(json);
        return new DiffDefinition(tableA, name, DiffConfigValidator.normalize(config));
    }


    private static boolean sameTable(TableRef a, TableRef b) {
        return a != null && b != null
                && a.schema().equalsIgnoreCase(b.schema())
                && a.name().equalsIgnoreCase(b.name());
    }

    /**
     * Updates anchored rows and config source A/B references after a table rename; tolerates
     * older workspaces without the diff table.
     */
    public static void renameTableReferences(Connection connection, TableRef oldRef, TableRef newRef)
            throws SQLException {
        List<RawRow> rows = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT schema_name, table_name, diff_name, config_json FROM _jtabular_diff_");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rows.add(new RawRow(new TableRef(rs.getString(1), rs.getString(2)),
                        rs.getString(3), rs.getString(4)));
            }
        } catch (SQLException e) {
            if (isMissingTable(e)) {
                return;
            }
            throw e;
        }
        for (RawRow row : rows) {
            boolean anchorChanged = sameTable(row.tableA, oldRef);
            String json = row.configJson;
            boolean configChanged = false;
            try {
                DiffConfig config = DiffConfig.Json.fromJson(json);
                DiffSource a = rewriteSource(config.sourceA(), oldRef, newRef);
                DiffSource b = rewriteSource(config.sourceB(), oldRef, newRef);
                if (!a.equals(config.sourceA()) || !b.equals(config.sourceB())) {
                    config = new DiffConfig(a, b, config.rules(), config.keyResolution(), config.version());
                    json = DiffConfig.Json.toJson(config);
                    configChanged = true;
                }
            } catch (RuntimeException ignored) {
                // Preserve unparseable older/corrupt config text; only the anchor can move.
            }
            if (anchorChanged) {
                try (PreparedStatement ps = connection.prepareStatement(
                        "UPDATE _jtabular_diff_ SET schema_name = ?, table_name = ? "
                                + "WHERE schema_name = ? AND table_name = ? AND diff_name = ?")) {
                    ps.setString(1, newRef.schema());
                    ps.setString(2, newRef.name());
                    ps.setString(3, row.tableA.schema());
                    ps.setString(4, row.tableA.name());
                    ps.setString(5, row.name);
                    ps.executeUpdate();
                }
            }
            if (configChanged) {
                try (PreparedStatement ps = connection.prepareStatement(
                        "UPDATE _jtabular_diff_ SET config_json = ? "
                                + "WHERE schema_name = ? AND table_name = ? AND diff_name = ?")) {
                    ps.setString(1, json);
                    ps.setString(2, anchorChanged ? newRef.schema() : row.tableA.schema());
                    ps.setString(3, anchorChanged ? newRef.name() : row.tableA.name());
                    ps.setString(4, row.name);
                    ps.executeUpdate();
                }
            }
        }
    }

    private record RawRow(TableRef tableA, String name, String configJson) {
    }

    private static DiffSource rewriteSource(DiffSource source, TableRef oldRef, TableRef newRef) {
        if (sameTable(source.table(), oldRef)) {
            return new DiffSource(new TableRef(newRef.schema(), newRef.name()), source.viewName());
        }
        return source;
    }

    /** Deletes all definitions anchored to Table A and returns their names (does not parse configs). */
    public static List<String> deleteByTableA(Connection connection, TableRef tableA) throws SQLException {
        List<String> names = new ArrayList<>();
        try {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT diff_name FROM _jtabular_diff_ WHERE schema_name = ? AND table_name = ? "
                            + "ORDER BY diff_name")) {
                ps.setString(1, tableA.schema());
                ps.setString(2, tableA.name());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        names.add(rs.getString(1));
                    }
                }
            }
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM _jtabular_diff_ WHERE schema_name = ? AND table_name = ?")) {
                ps.setString(1, tableA.schema());
                ps.setString(2, tableA.name());
                ps.executeUpdate();
            }
            return names;
        } catch (SQLException e) {
            if (isMissingTable(e)) {
                return List.of();
            }
            throw e;
        }
    }

    /** Names of definitions that reference the given table as their Table B source. */
    public static List<String> definitionsReferencingTableB(Connection connection, TableRef tableB)
            throws SQLException {
        List<String> names = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT diff_name, config_json FROM _jtabular_diff_ ORDER BY schema_name, table_name, diff_name");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                try {
                    DiffConfig config = DiffConfig.Json.fromJson(rs.getString(2));
                    if (sameTable(config.sourceB().table(), tableB)) {
                        names.add(rs.getString(1));
                    }
                } catch (RuntimeException ignored) {
                    // Malformed/newer unrelated definition must not block deleting a table.
                }
            }
        } catch (SQLException e) {
            if (isMissingTable(e)) {
                return List.of();
            }
            throw e;
        }
        return names;
    }

    private static boolean isMissingTable(SQLException e) {
        String state = e.getSQLState();
        String message = e.getMessage();
        return "42S02".equals(state) || (message != null
                && message.toLowerCase(Locale.ROOT).contains("_jtabular_diff_")
                && message.toLowerCase(Locale.ROOT).contains("not found"));
    }
}
