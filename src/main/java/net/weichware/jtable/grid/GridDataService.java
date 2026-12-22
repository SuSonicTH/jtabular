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
import java.util.concurrent.CancellationException;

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
        boolean defaultOrder = (filters == null || filters.isEmpty())
                && (sorts == null || sorts.isEmpty());
        return workspace.withConnection(connection -> {
            if (defaultOrder && offset >= 0 && limit > 0) {
                Object[][] fast = tryFetchOrderedRangePage(connection, meta, offset, limit);
                if (fast != null) {
                    return fast;
                }
            }
            QuerySql query = SqlQueryBuilder.selectPageSql(meta, filters, sorts, offset, limit);
            return fetchPage(connection, meta, query, limit);
        });
    }

    private static Object[][] tryFetchOrderedRangePage(Connection connection, TableMeta meta, long offset,
                                                       int limit) throws SQLException {
        String keyColumn;
        String keyRef;
        if (meta.usesRowId()) {
            keyColumn = RowIdentity.ROWID_COLUMN;
            keyRef = keyColumn;
        } else if (meta.primaryKeyColumns().size() == 1
                && meta.primaryKeyColumns().get(0).category() == net.weichware.jtable.model.DataCategory.INTEGER) {
            keyColumn = meta.primaryKeyColumns().get(0).name();
            keyRef = SqlIdentifiers.quote(keyColumn);
        } else {
            return null;
        }
        boolean originalAutoCommit = connection.getAutoCommit();
        int originalIsolation = connection.getTransactionIsolation();
        boolean transactional = false;
        try {
            // Run the MIN/MAX/COUNT check and the page query against one snapshot so
            // concurrent edits cannot make the dense-key bounds disagree with the page.
            if (originalAutoCommit && connection.getMetaData()
                    .supportsTransactionIsolationLevel(Connection.TRANSACTION_REPEATABLE_READ)) {
                connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
                connection.setAutoCommit(false);
                transactional = true;
            }
            long minKey;
            long maxKey;
            long count;
            String table = SqlIdentifiers.qualified(meta.ref().schema(), meta.ref().name());
            try (Statement st = connection.createStatement();
                 ResultSet rs = st.executeQuery("SELECT MIN(" + keyRef + "), MAX(" + keyRef + "), COUNT(*) FROM "
                         + table)) {
                if (!rs.next()) {
                    return new Object[0][];
                }
                minKey = rs.getLong(1);
                maxKey = rs.getLong(2);
                count = rs.getLong(3);
            }
            if (count == 0) {
                return new Object[0][];
            }
            // Only use key arithmetic when the ordered keys are dense; otherwise fall back to OFFSET.
            if (maxKey < minKey
                    || java.math.BigInteger.valueOf(maxKey).subtract(java.math.BigInteger.valueOf(minKey))
                            .compareTo(java.math.BigInteger.valueOf(count - 1)) != 0) {
                return null;
            }
            if (offset >= count) {
                return new Object[0][];
            }
            long firstKey = minKey + offset;
            long lastKey = (maxKey - firstKey) < ((long) limit - 1L)
                    ? maxKey : firstKey + ((long) limit - 1L);
            QuerySql query = SqlQueryBuilder.selectOrderedRangePageSql(meta, keyColumn, firstKey, lastKey, limit);
            return fetchPage(connection, meta, query, limit);
        } finally {
            if (transactional) {
                try {
                    connection.rollback();
                } catch (SQLException ignored) {
                    // Connection is closing or already failed.
                }
                try {
                    connection.setAutoCommit(originalAutoCommit);
                } catch (SQLException ignored) {
                    // Connection is closing or already failed.
                }
                try {
                    connection.setTransactionIsolation(originalIsolation);
                } catch (SQLException ignored) {
                    // Connection is closing or already failed.
                }
            }
        }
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
        materializeKeys(session, meta, filters, sorts, tempName, new QueryCancel());
    }

    /** Creates and fills the session-local ordered identity key table with cooperative cancel. */
    public static void materializeKeys(Workspace.Session session, TableMeta meta, FilterSet filters,
                                       List<SortKey> sorts, String tempName, QueryCancel cancel) {
        QueryCancel effectiveCancel = cancel == null ? new QueryCancel() : cancel;
        String createSql = SqlQueryBuilder.createEmptyKeysTableSql(meta, sorts, tempName);
        QuerySql insert = SqlQueryBuilder.insertKeysSql(meta, filters, sorts, tempName);
        String indexSql = SqlQueryBuilder.createKeysIndexSql(tempName);
        session.execute(connection -> {
            if (effectiveCancel.isCancelled()) {
                throw new CancellationException("Materialization cancelled");
            }
            try (Statement statement = connection.createStatement()) {
                try {
                    effectiveCancel.run(statement, () -> {
                        statement.execute(createSql);
                        return null;
                    });
                } catch (SQLException e) {
                    if (effectiveCancel.isCancelled()) {
                        throw new CancellationException("Materialization cancelled");
                    }
                    throw new StorageException("Could not create materialized key table: " + e.getMessage(), e);
                }
            }
            if (effectiveCancel.isCancelled()) {
                throw new CancellationException("Materialization cancelled");
            }
            try (PreparedStatement ps = connection.prepareStatement(insert.sql())) {
                bind(ps, insert.params());
                try {
                    effectiveCancel.run(ps, () -> {
                        ps.executeUpdate();
                        return null;
                    });
                } catch (SQLException e) {
                    if (effectiveCancel.isCancelled()) {
                        throw new CancellationException("Materialization cancelled");
                    }
                    throw new StorageException("Could not materialize ordered row keys: " + e.getMessage(), e);
                }
            }
            if (effectiveCancel.isCancelled()) {
                throw new CancellationException("Materialization cancelled");
            }
            try (Statement statement = connection.createStatement()) {
                try {
                    effectiveCancel.run(statement, () -> {
                        statement.execute(indexSql);
                        return null;
                    });
                } catch (SQLException e) {
                    if (effectiveCancel.isCancelled()) {
                        throw new CancellationException("Materialization cancelled");
                    }
                    throw new StorageException("Could not index materialized row keys: " + e.getMessage(), e);
                }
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
