package net.weichware.jtable.grid;

import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TypeConverter;
import net.weichware.jtable.storage.SqlIdentifiers;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/** Synchronous JDBC execution helpers for grid count/page/materialization queries. */
public final class GridDataService {

    private GridDataService() {
    }

    public static long count(Workspace workspace, TableMeta meta, FilterSet filters) {
        QuerySql query = SqlQueryBuilder.countSql(meta, filters);
        return workspace.withConnection(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(query.sql())) {
                bind(ps, query.params());
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    return rs.getLong(1);
                }
            } catch (SQLException e) {
                throw new StorageException("Could not count rows for " + meta.ref().displayName() + ": "
                        + e.getMessage(), e);
            }
        });
    }

    public static Object[][] fetchDirectPage(Workspace workspace, TableMeta meta, FilterSet filters,
                                             List<SortKey> sorts, long offset, int limit) {
        boolean rowIdOrdered = meta.usesRowId()
                && (filters == null || filters.isEmpty())
                && (sorts == null || sorts.isEmpty());
        return workspace.withConnection(connection -> {
            if (rowIdOrdered && offset >= 0 && limit > 0) {
                Object[][] fast = tryFetchRowIdRangePage(connection, meta, offset, limit);
                if (fast != null) {
                    return fast;
                }
            }
            QuerySql query = SqlQueryBuilder.selectPageSql(meta, filters, sorts, offset, limit);
            return fetchPage(connection, meta, query, limit);
        });
    }

    private static Object[][] tryFetchRowIdRangePage(Connection connection, TableMeta meta, long offset,
                                                     int limit) throws SQLException {
        long minRowId;
        long maxRowId;
        long count;
        String rowId = RowIdentity.ROWID_COLUMN;
        String table = SqlIdentifiers.qualified(meta.ref().schema(), meta.ref().name());
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery("SELECT MIN(" + rowId + "), MAX(" + rowId + "), COUNT(*) FROM "
                     + table)) {
            if (!rs.next()) {
                return new Object[0][];
            }
            minRowId = rs.getLong(1);
            maxRowId = rs.getLong(2);
            count = rs.getLong(3);
        }
        if (count == 0 || minRowId == 0 && maxRowId == 0) {
            return new Object[0][];
        }
        // Only use rowid arithmetic when rowids are dense; otherwise fall back to OFFSET.
        if (maxRowId < minRowId || maxRowId - minRowId != count - 1) {
            return null;
        }
        if (offset >= count) {
            return new Object[0][];
        }
        long firstRowId = minRowId + offset;
        long lastRowId = Math.min(maxRowId, firstRowId + limit - 1L);
        QuerySql query = SqlQueryBuilder.selectRowIdRangePageSql(meta, firstRowId, lastRowId, limit);
        return fetchPage(connection, meta, query, limit);
    }

    private static Object[][] fetchPage(Connection connection, TableMeta meta, QuerySql query, int limit)
            throws SQLException {
        int columnCount = meta.columns().size() + (meta.usesRowId() ? 1 : 0);
        try (PreparedStatement ps = connection.prepareStatement(query.sql())) {
            bind(ps, query.params());
            ps.setMaxRows(limit);
            try (ResultSet rs = ps.executeQuery()) {
                return readRows(rs, columnCount, limit);
            }
        } catch (SQLException e) {
            throw new StorageException("Could not load rows for " + meta.ref().displayName() + ": "
                    + e.getMessage(), e);
        }
    }

    /** Creates and fills the session-local ordered identity key table. */
    public static void materializeKeys(Workspace.Session session, TableMeta meta, FilterSet filters,
                                       List<SortKey> sorts, String tempName) {
        String createSql = SqlQueryBuilder.createEmptyKeysTableSql(meta, sorts, tempName);
        QuerySql insert = SqlQueryBuilder.insertKeysSql(meta, filters, sorts, tempName);
        session.execute(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.execute(createSql);
            } catch (SQLException e) {
                throw new StorageException("Could not create materialized key table: " + e.getMessage(), e);
            }
            try (PreparedStatement ps = connection.prepareStatement(insert.sql())) {
                bind(ps, insert.params());
                ps.executeUpdate();
            } catch (SQLException e) {
                throw new StorageException("Could not materialize ordered row keys: " + e.getMessage(), e);
            }
            return null;
        });
    }

    public static Object[][] fetchMaterializedPage(Workspace.Session session, TableMeta meta, String tempName,
                                                   long offset, int limit) {
        QuerySql query = SqlQueryBuilder.materializedPageSql(meta, tempName, offset, limit);
        int columnCount = meta.columns().size() + (meta.usesRowId() ? 1 : 0);
        return session.execute(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(query.sql())) {
                bind(ps, query.params());
                try (ResultSet rs = ps.executeQuery()) {
                    return readRows(rs, columnCount, limit);
                }
            } catch (SQLException e) {
                throw new StorageException("Could not load materialized rows: " + e.getMessage(), e);
            }
        });
    }

    public static Object[][] readRows(ResultSet rs, int columnCount, int maxRows) throws SQLException {
        List<Object[]> rows = new ArrayList<>(Math.min(maxRows, 256));
        while (rows.size() < maxRows && rs.next()) {
            Object[] row = new Object[columnCount];
            for (int c = 0; c < columnCount; c++) {
                row[c] = TypeConverter.normalize(rs.getObject(c + 1));
            }
            rows.add(row);
        }
        return rows.toArray(new Object[0][]);
    }

    static void bind(PreparedStatement ps, List<Object> params) throws SQLException {
        for (int i = 0; i < params.size(); i++) {
            ps.setObject(i + 1, params.get(i));
        }
    }
}
