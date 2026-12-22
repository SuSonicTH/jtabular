package net.weichware.jtable.pivot;

import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.MetadataSchema;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Persistence for app-only pivot definitions in {@code _jtabular_pivot_}. */
public final class PivotRepository {

    private PivotRepository() {
    }

    public static List<PivotDefinition> listAll(Connection connection) throws SQLException {
        try {
            List<PivotDefinition> pivots = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT schema_name, table_name, pivot_name, source_view, spec_json "
                            + "FROM _jtabular_pivot_ ORDER BY schema_name, table_name, pivot_name");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    pivots.add(readRow(rs));
                }
            }
            return List.copyOf(pivots);
        } catch (SQLException e) {
            if (isMissingTable(e)) {
                return List.of();
            }
            throw e;
        }
    }

    public static Map<TableRef, List<PivotDefinition>> listByTable(Connection connection) throws SQLException {
        Map<TableRef, List<PivotDefinition>> map = new LinkedHashMap<>();
        for (PivotDefinition pivot : listAll(connection)) {
            map.computeIfAbsent(pivot.table(), key -> new ArrayList<>()).add(pivot);
        }
        for (Map.Entry<TableRef, List<PivotDefinition>> entry : map.entrySet()) {
            entry.getValue().sort(Comparator.comparing(PivotDefinition::name));
        }
        return map;
    }

    public static List<PivotDefinition> list(Connection connection, TableRef table) throws SQLException {
        try {
            List<PivotDefinition> pivots = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT schema_name, table_name, pivot_name, source_view, spec_json "
                            + "FROM _jtabular_pivot_ WHERE schema_name = ? AND table_name = ? "
                            + "ORDER BY pivot_name")) {
                ps.setString(1, table.schema());
                ps.setString(2, table.name());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        pivots.add(readRow(rs));
                    }
                }
            }
            return List.copyOf(pivots);
        } catch (SQLException e) {
            if (isMissingTable(e)) {
                return List.of();
            }
            throw e;
        }
    }

    public static PivotDefinition find(Connection connection, TableRef table, String pivotName)
            throws SQLException {
        if (table == null || pivotName == null) {
            return null;
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT schema_name, table_name, pivot_name, source_view, spec_json "
                        + "FROM _jtabular_pivot_ WHERE schema_name = ? AND table_name = ? AND pivot_name = ?")) {
            ps.setString(1, table.schema());
            ps.setString(2, table.name());
            ps.setString(3, pivotName);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? readRow(rs) : null;
            }
        } catch (SQLException e) {
            if (isMissingTable(e)) {
                return null;
            }
            throw e;
        }
    }

    public static boolean exists(Connection connection, TableRef table, String pivotName) throws SQLException {
        return find(connection, table, pivotName) != null;
    }

    public static void save(Connection connection, PivotDefinition pivot) throws SQLException {
        if (pivot == null || pivot.table() == null) {
            throw new IllegalArgumentException("Pivot table is required");
        }
        String nameError = PivotDefinition.validateName(pivot.name());
        if (nameError != null) {
            throw new IllegalArgumentException(nameError);
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "MERGE INTO _jtabular_pivot_ (schema_name, table_name, pivot_name, source_view, spec_json) "
                        + "KEY (schema_name, table_name, pivot_name) VALUES (?, ?, ?, ?, ?)")) {
            ps.setString(1, pivot.table().schema());
            ps.setString(2, pivot.table().name());
            ps.setString(3, pivot.name());
            ps.setString(4, pivot.sourceView());
            ps.setString(5, PivotDefinition.Json.toJson(pivot.spec()));
            ps.executeUpdate();
        } catch (SQLException e) {
            if (isMissingTable(e)) {
                MetadataSchema.createTables(connection);
                save(connection, pivot);
                return;
            }
            throw e;
        }
    }

    public static void delete(Connection connection, TableRef table, String pivotName) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "DELETE FROM _jtabular_pivot_ WHERE schema_name = ? AND table_name = ? AND pivot_name = ?")) {
            ps.setString(1, table.schema());
            ps.setString(2, table.name());
            ps.setString(3, pivotName);
            ps.executeUpdate();
        } catch (SQLException e) {
            if (!isMissingTable(e)) {
                throw e;
            }
        }
    }

    public static void rename(Connection connection, TableRef table, String oldName, String newName)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE _jtabular_pivot_ SET pivot_name = ? "
                        + "WHERE schema_name = ? AND table_name = ? AND pivot_name = ?")) {
            ps.setString(1, newName);
            ps.setString(2, table.schema());
            ps.setString(3, table.name());
            ps.setString(4, oldName);
            ps.executeUpdate();
        }
    }

    public static String uniqueCopyName(Connection connection, TableRef table, String baseName)
            throws SQLException {
        String base = (baseName == null || baseName.isBlank() ? "Pivot" : baseName) + " copy";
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

    private static PivotDefinition readRow(ResultSet rs) throws SQLException {
        TableRef table = new TableRef(rs.getString(1), rs.getString(2));
        String name = rs.getString(3);
        String sourceView = rs.getString(4);
        String json = rs.getString(5);
        return new PivotDefinition(table, name, sourceView, PivotDefinition.Json.fromJson(json));
    }

    private static boolean isMissingTable(SQLException e) {
        String state = e.getSQLState();
        String message = e.getMessage();
        return "42S02".equals(state) || (message != null && message.toLowerCase(java.util.Locale.ROOT)
                .contains("_jtabular_pivot_") && message.toLowerCase(java.util.Locale.ROOT).contains("not found"));
    }
}
