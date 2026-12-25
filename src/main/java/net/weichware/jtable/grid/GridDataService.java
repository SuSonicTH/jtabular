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
        return count(workspace, meta, filters, null);
    }

    public static long count(Workspace workspace, TableMeta meta, FilterSet filters, QueryCancel cancel) {
        QueryCancel effectiveCancel = cancel == null ? new QueryCancel() : cancel;
        QuerySql query = SqlQueryBuilder.countSql(meta, filters);
        return workspace.withConnection(connection -> {
            if (effectiveCancel.isCancelled()) {
                throw new CancellationException("Grid count cancelled");
            }
            try (PreparedStatement ps = connection.prepareStatement(query.sql())) {
                bind(ps, query.params());
                try {
                    return effectiveCancel.run(ps, () -> {
                        try (ResultSet rs = ps.executeQuery()) {
                            rs.next();
                            return rs.getLong(1);
                        }
                    });
                } catch (SQLException e) {
                    if (effectiveCancel.isCancelled()) {
                        throw new CancellationException("Grid count cancelled");
                    }
                    throw new StorageException("Could not count rows for " + meta.ref().displayName() + ": "
                            + e.getMessage(), e);
                }
            } catch (SQLException e) {
                if (effectiveCancel.isCancelled()) {
                    throw new CancellationException("Grid count cancelled");
                }
                throw new StorageException("Could not count rows for " + meta.ref().displayName() + ": "
                        + e.getMessage(), e);
            }
        });
    }

    /** Direct OFFSET page query without the dense-key probe (used after a negative cache hit). */
    public static Object[][] fetchDirectOffsetPage(Workspace workspace, TableMeta meta, FilterSet filters,
                                                   List<SortKey> sorts, long offset, int limit,
                                                   QueryCancel cancel) {
        QueryCancel effectiveCancel = cancel == null ? new QueryCancel() : cancel;
        return workspace.withConnection(connection -> {
            if (effectiveCancel.isCancelled()) {
                throw new CancellationException("Grid query cancelled");
            }
            QuerySql query = SqlQueryBuilder.selectPageSql(meta, filters, sorts, offset, limit);
            return fetchPage(connection, meta, query, limit, effectiveCancel);
        });
    }

    public static Object[][] fetchDirectPage(Workspace workspace, TableMeta meta, FilterSet filters,
                                             List<SortKey> sorts, long offset, int limit) {
        return fetchDirectPage(workspace, meta, filters, sorts, offset, limit, -1, null);
    }

    public static Object[][] fetchDirectPage(Workspace workspace, TableMeta meta, FilterSet filters,
                                             List<SortKey> sorts, long offset, int limit,
                                             long expectedRowCount, QueryCancel cancel) {
        QueryCancel effectiveCancel = cancel == null ? new QueryCancel() : cancel;
        boolean defaultOrder = (filters == null || filters.isEmpty())
                && (sorts == null || sorts.isEmpty());
        return workspace.withConnection(connection -> {
            if (effectiveCancel.isCancelled()) {
                throw new CancellationException("Grid query cancelled");
            }
            if (defaultOrder && offset >= 0 && limit > 0) {
                Object[][] fast = tryFetchOrderedRangePage(connection, meta, offset, limit,
                        effectiveCancel);
                if (fast != null) {
                    return fast;
                }
            }
            QuerySql query = SqlQueryBuilder.selectPageSql(meta, filters, sorts, offset, limit);
            return fetchPage(connection, meta, query, limit, effectiveCancel);
        });
    }

    /** Verified dense default-order key snapshot tied to a workspace generation. */
    public record DenseKeySnapshot(long generation, String keyColumn, long minKey, long maxKey, long count) {
    }

    /**
     * Loads and verifies a dense default-order key snapshot once for a workspace generation.
     * The single aggregate statement runs in auto-commit mode so H2 can use its direct
     * row-count lookup; callers cache the result and reuse it across chunk fetches.
     */
    public static DenseKeySnapshot loadDenseKeySnapshot(Workspace workspace, TableMeta meta,
                                                        long expectedRowCount, QueryCancel cancel) {
        String keyColumn = SqlQueryBuilder.orderedRangeKeyColumn(meta);
        if (keyColumn == null || expectedRowCount <= 0) {
            return null;
        }
        QueryCancel effectiveCancel = cancel == null ? new QueryCancel() : cancel;
        String keyRef = orderedKeyRef(keyColumn);
        String table = SqlIdentifiers.qualified(meta.ref().schema(), meta.ref().name());
        return workspace.withConnection(connection -> {
            if (effectiveCancel.isCancelled()) {
                throw new CancellationException("Grid query cancelled");
            }
            long generationBefore = workspace.generation();
            KeySnapshot snapshot;
            try (Statement st = connection.createStatement()) {
                snapshot = queryKeySnapshot(st, table, keyRef, effectiveCancel);
            }
            if (generationBefore != workspace.generation()) {
                return null;
            }
            if (snapshot == null || snapshot.count() != expectedRowCount
                    || !isDenseKeyRange(snapshot.minKey(), snapshot.maxKey(), snapshot.count())) {
                return null;
            }
            return new DenseKeySnapshot(generationBefore, keyColumn,
                    snapshot.minKey(), snapshot.maxKey(), snapshot.count());
        });
    }

    /**
     * True when the default-order range fast path can fetch pages without OFFSET: the
     * ordered key must be a supported key column whose values are dense over the row count.
     */
    public static boolean isOrderedRangeKeyDense(Workspace workspace, TableMeta meta,
                                                 long expectedRowCount, QueryCancel cancel) {
        return loadDenseKeySnapshot(workspace, meta, expectedRowCount, cancel) != null;
    }

    /**
     * Fetches a default-order page using a previously verified dense key snapshot. The live
     * key bounds/count are revalidated before and after the page query (fast auto-commit
     * lookups) so a commit that has not yet bumped the workspace generation cannot shift
     * row offsets. Returns {@code null} when validation fails, so the caller can reload or
     * fall back to a snapshot-consistent range check.
     */
    public static Object[][] fetchOrderedRangePage(Workspace workspace, TableMeta meta,
                                                   DenseKeySnapshot snapshot, long offset, int limit,
                                                   QueryCancel cancel) {
        if (snapshot == null || offset < 0 || limit <= 0) {
            return null;
        }
        if (!snapshot.keyColumn().equals(SqlQueryBuilder.orderedRangeKeyColumn(meta))) {
            return null;
        }
        QueryCancel effectiveCancel = cancel == null ? new QueryCancel() : cancel;
        String keyRef = orderedKeyRef(snapshot.keyColumn());
        String table = SqlIdentifiers.qualified(meta.ref().schema(), meta.ref().name());
        return workspace.withConnection(connection -> {
            if (workspace.generation() != snapshot.generation()) {
                return null;
            }
            if (effectiveCancel.isCancelled()) {
                throw new CancellationException("Grid query cancelled");
            }
            if (!matchesDenseSnapshot(connection, table, keyRef, snapshot, effectiveCancel)) {
                return null;
            }
            Object[][] page;
            if (offset >= snapshot.count()) {
                page = new Object[0][];
            } else {
                long firstKey = snapshot.minKey() + offset;
                long lastKey = (snapshot.maxKey() - firstKey) < ((long) limit - 1L)
                        ? snapshot.maxKey() : firstKey + ((long) limit - 1L);
                QuerySql query = SqlQueryBuilder.selectOrderedRangePageSql(meta, snapshot.keyColumn(),
                        firstKey, lastKey, limit);
                page = fetchPage(connection, meta, query, limit, effectiveCancel);
            }
            if (!matchesDenseSnapshot(connection, table, keyRef, snapshot, effectiveCancel)) {
                return null;
            }
            return workspace.generation() == snapshot.generation() ? page : null;
        });
    }

    private static boolean matchesDenseSnapshot(Connection connection, String table, String keyRef,
                                                DenseKeySnapshot snapshot, QueryCancel cancel)
            throws SQLException {
        KeySnapshot live;
        try (Statement st = connection.createStatement()) {
            live = queryKeySnapshot(st, table, keyRef, cancel);
        }
        return live != null && live.count() == snapshot.count()
                && live.minKey() == snapshot.minKey()
                && live.maxKey() == snapshot.maxKey();
    }

    private record KeySnapshot(long minKey, long maxKey, long count) {
    }

    private static KeySnapshot queryKeySnapshot(Statement statement, String table, String keyRef,
                                                QueryCancel cancel) throws SQLException {
        return runQuery(cancel, statement,
                "SELECT MIN(" + keyRef + "), MAX(" + keyRef + "), COUNT(*) FROM " + table,
                rs -> {
                    if (!rs.next()) {
                        return new KeySnapshot(0, 0, 0);
                    }
                    long count = rs.getLong(3);
                    if (count <= 0) {
                        return new KeySnapshot(0, 0, 0);
                    }
                    return new KeySnapshot(rs.getLong(1), rs.getLong(2), count);
                });
    }

    private static boolean isDenseKeyRange(long minKey, long maxKey, long count) {
        return count > 0 && maxKey >= minKey
                && java.math.BigInteger.valueOf(maxKey).subtract(java.math.BigInteger.valueOf(minKey))
                        .compareTo(java.math.BigInteger.valueOf(count - 1)) == 0;
    }

    private static String orderedKeyRef(String keyColumn) {
        return RowIdentity.ROWID_COLUMN.equals(keyColumn) ? keyColumn : SqlIdentifiers.quote(keyColumn);
    }

    private static Object[][] tryFetchOrderedRangePage(Connection connection, TableMeta meta, long offset,
                                                       int limit, QueryCancel cancel)
            throws SQLException {
        String keyColumn = SqlQueryBuilder.orderedRangeKeyColumn(meta);
        if (keyColumn == null) {
            return null;
        }
        String keyRef = orderedKeyRef(keyColumn);
        boolean originalAutoCommit = connection.getAutoCommit();
        int originalIsolation = connection.getTransactionIsolation();
        boolean transactional = false;
        try {
            // Run the key bounds check and the page query against one snapshot so concurrent
            // edits cannot make the dense-key bounds disagree with the page.
            if (originalAutoCommit && connection.getMetaData()
                    .supportsTransactionIsolationLevel(Connection.TRANSACTION_REPEATABLE_READ)) {
                connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
                connection.setAutoCommit(false);
                transactional = true;
            }
            String table = SqlIdentifiers.qualified(meta.ref().schema(), meta.ref().name());
            KeySnapshot snapshot;
            try (Statement st = connection.createStatement()) {
                snapshot = queryKeySnapshot(st, table, keyRef, cancel);
            }
            if (snapshot == null || snapshot.count() == 0) {
                return new Object[0][];
            }
            long minKey = snapshot.minKey();
            long maxKey = snapshot.maxKey();
            long count = snapshot.count();
            // Only use key arithmetic when the ordered keys are dense; otherwise fall back to OFFSET.
            // The count must come from the same snapshot as the bounds, not the refresh-time count,
            // because a concurrent delete can keep the min/max span while shifting row offsets.
            if (!isDenseKeyRange(minKey, maxKey, count)) {
                return null;
            }
            if (offset >= count) {
                return new Object[0][];
            }
            long firstKey = minKey + offset;
            long lastKey = (maxKey - firstKey) < ((long) limit - 1L)
                    ? maxKey : firstKey + ((long) limit - 1L);
            QuerySql query = SqlQueryBuilder.selectOrderedRangePageSql(meta, keyColumn, firstKey, lastKey, limit);
            return fetchPage(connection, meta, query, limit, cancel);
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

    @FunctionalInterface
    private interface ResultExtractor<T> {
        T extract(ResultSet rs) throws SQLException;
    }

    private static <T> T runQuery(QueryCancel cancel, Statement statement, String sql,
                                  ResultExtractor<T> extractor) throws SQLException {
        try {
            return cancel.run(statement, () -> {
                try (ResultSet rs = statement.executeQuery(sql)) {
                    return extractor.extract(rs);
                }
            });
        } catch (SQLException e) {
            if (cancel.isCancelled()) {
                throw new CancellationException("Grid query cancelled");
            }
            throw e;
        }
    }

    private static Object[][] fetchPage(Connection connection, TableMeta meta, QuerySql query, int limit,
                                        QueryCancel cancel) throws SQLException {
        int columnCount = meta.columns().size() + (meta.usesRowId() ? 1 : 0);
        try (PreparedStatement ps = connection.prepareStatement(query.sql())) {
            bind(ps, query.params());
            ps.setMaxRows(limit);
            try {
                return cancel.run(ps, () -> {
                    try (ResultSet rs = ps.executeQuery()) {
                        return readRows(rs, columnCount, limit);
                    }
                });
            } catch (SQLException e) {
                if (cancel.isCancelled()) {
                    throw new CancellationException("Grid query cancelled");
                }
                throw new StorageException("Could not load rows for " + meta.ref().displayName() + ": "
                        + e.getMessage(), e);
            }
        } catch (SQLException e) {
            if (cancel.isCancelled()) {
                throw new CancellationException("Grid query cancelled");
            }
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
        List<String> primaryKeySql = SqlQueryBuilder.createKeysPrimaryKeySql(tempName);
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
            try (Statement statement = connection.createStatement()) {
                try {
                    for (String sql : primaryKeySql) {
                        effectiveCancel.run(statement, () -> {
                            statement.execute(sql);
                            return null;
                        });
                    }
                } catch (SQLException e) {
                    if (effectiveCancel.isCancelled()) {
                        throw new CancellationException("Materialization cancelled");
                    }
                    throw new StorageException("Could not key materialized row positions: "
                            + e.getMessage(), e);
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
            return null;
        });
    }

    public static Object[][] fetchMaterializedPage(Workspace.Session session, TableMeta meta, String tempName,
                                                   long offset, int limit) {
        return fetchMaterializedPage(session, meta, tempName, offset, limit, null);
    }

    public static Object[][] fetchMaterializedPage(Workspace.Session session, TableMeta meta, String tempName,
                                                   long offset, int limit, QueryCancel cancel) {
        QueryCancel effectiveCancel = cancel == null ? new QueryCancel() : cancel;
        QuerySql query = SqlQueryBuilder.materializedPageSql(meta, tempName, offset, limit);
        int columnCount = meta.columns().size() + (meta.usesRowId() ? 1 : 0);
        return session.execute(connection -> {
            if (effectiveCancel.isCancelled()) {
                throw new CancellationException("Materialized page query cancelled");
            }
            try (PreparedStatement ps = connection.prepareStatement(query.sql())) {
                bind(ps, query.params());
                try {
                    return effectiveCancel.run(ps, () -> {
                        try (ResultSet rs = ps.executeQuery()) {
                            return readRows(rs, columnCount, limit);
                        }
                    });
                } catch (SQLException e) {
                    if (effectiveCancel.isCancelled()) {
                        throw new CancellationException("Materialized page query cancelled");
                    }
                    throw new StorageException("Could not load materialized rows: " + e.getMessage(), e);
                }
            } catch (SQLException e) {
                if (effectiveCancel.isCancelled()) {
                    throw new CancellationException("Materialized page query cancelled");
                }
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
