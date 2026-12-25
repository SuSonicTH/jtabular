package net.weichware.jtable.model;

import net.weichware.jtable.grid.ColumnFilter;
import net.weichware.jtable.grid.FilterSet;
import net.weichware.jtable.grid.QuerySql;
import net.weichware.jtable.grid.RowIdentity;
import net.weichware.jtable.grid.SqlQueryBuilder;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Row-level CRUD SQL execution for editable base tables. */
public final class EditService {

    public record UpdateOutcome(boolean updated, boolean rowVisibleAfterUpdate, Object storedValue) {
    }

    private EditService() {
    }

    public static void bind(PreparedStatement ps, List<Object> params) throws SQLException {
        for (int i = 0; i < params.size(); i++) {
            ps.setObject(i + 1, params.get(i));
        }
    }

    /**
     * Updates one cell by row identity and reports whether the row still matches the
     * active filters after the edit (PK edits update the identity used for that check).
     */
    public static UpdateOutcome update(Connection connection, TableMeta meta, ColumnMeta column,
                                       Object value, RowIdentity identity, FilterSet filters) throws SQLException {
        requireEditable(meta, column);
        QuerySql query = SqlQueryBuilder.updateSql(meta, column, value, identity);
        String returningSql = "SELECT " + net.weichware.jtable.storage.SqlIdentifiers.quote(column.name())
                + " FROM FINAL TABLE (" + query.sql() + ")";
        Object storedValue;
        try (PreparedStatement ps = connection.prepareStatement(returningSql)) {
            bind(ps, query.params());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return new UpdateOutcome(false, false, value);
                }
                storedValue = TypeConverter.normalize(rs.getObject(1));
            }
        }
        // The UPDATE already committed (auto-commit). The visibility check is only for the
        // status notice, so a failure there must never turn this into an apparent failed edit.
        RowIdentity newIdentity = identityAfterEdit(identity, column, storedValue);
        boolean visible = true;
        try {
            visible = rowMatchesFilters(connection, meta, newIdentity,
                    filters == null ? FilterSet.empty() : filters);
        } catch (SQLException | RuntimeException ignored) {
            // best effort status only; update remains committed and must be marked dirty
        }
        return new UpdateOutcome(true, visible, storedValue);
    }

    public static int delete(Connection connection, TableMeta meta, RowIdentity identity) throws SQLException {
        QuerySql query = SqlQueryBuilder.deleteSql(meta, identity);
        try (PreparedStatement ps = connection.prepareStatement(query.sql())) {
            bind(ps, query.params());
            return ps.executeUpdate();
        }
    }

    public static int insert(Connection connection, TableMeta meta, Map<String, Object> values) throws SQLException {
        List<String> columns = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        for (ColumnMeta column : meta.columns()) {
            if (values != null && values.containsKey(column.name())) {
                if (column.identity() || column.generated()) {
                    throw new IllegalArgumentException("Column \"" + column.name() + "\" is generated/identity");
                }
                columns.add(column.name());
                params.add(values.get(column.name()));
            }
        }
        QuerySql query = SqlQueryBuilder.insertSql(meta, columns, params);
        try (PreparedStatement ps = connection.prepareStatement(query.sql())) {
            bind(ps, query.params());
            return ps.executeUpdate();
        }
    }

    /** NOT NULL columns without defaults/generation that must be supplied when adding a row. */
    public static List<ColumnMeta> requiredColumns(TableMeta meta) {
        List<ColumnMeta> required = new ArrayList<>();
        for (ColumnMeta column : meta.columns()) {
            if (!column.identity() && !column.generated() && !column.nullable() && column.defaultValue() == null) {
                required.add(column);
            }
        }
        return required;
    }

    public static boolean rowMatchesFilters(Connection connection, TableMeta meta, RowIdentity identity,
                                            FilterSet filters) throws SQLException {
        if (filters == null || filters.isEmpty()) {
            return true;
        }
        QuerySql query = SqlQueryBuilder.rowVisibleSql(meta, identity, filters);
        try (PreparedStatement ps = connection.prepareStatement(query.sql())) {
            bind(ps, query.params());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getLong(1) > 0;
            }
        }
    }

    private static void requireEditable(TableMeta meta, ColumnMeta column) {
        ColumnMeta actual = meta.column(column.name());
        if (actual == null) {
            throw new IllegalArgumentException("Unknown column \"" + column.name() + "\"");
        }
        if (!actual.isEditable()) {
            throw new IllegalArgumentException("Column \"" + actual.name() + "\" is read-only");
        }
    }

    /** Replaces a key value in the identity when the edited column is part of the PK. */
    public static RowIdentity identityAfterEdit(RowIdentity identity, ColumnMeta column, Object newValue) {
        List<Object> values = new ArrayList<>(identity.keyValues());
        boolean changed = false;
        for (int i = 0; i < identity.keyColumns().size(); i++) {
            if (identity.keyColumns().get(i).equals(column.name())) {
                values.set(i, newValue);
                changed = true;
            }
        }
        return changed ? new RowIdentity(identity.keyColumns(), values) : identity;
    }

    /** Reads one cell for tests/validation; returns null if row no longer exists. */
    public static Object fetchCell(Connection connection, TableMeta meta, String columnName,
                                   RowIdentity identity) throws SQLException {
        ColumnMeta column = meta.column(columnName);
        if (column == null) {
            throw new IllegalArgumentException("Unknown column: " + columnName);
        }
        List<Object> params = new ArrayList<>();
        String id = SqlQueryBuilder.identityPredicate(meta, identity, null, params);
        String sql = "SELECT " + net.weichware.jtable.storage.SqlIdentifiers.quote(columnName)
                + " FROM " + net.weichware.jtable.storage.SqlIdentifiers.qualified(
                        meta.ref().schema(), meta.ref().name()) + " WHERE " + id;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? TypeConverter.normalize(rs.getObject(1)) : null;
            }
        }
    }
}
