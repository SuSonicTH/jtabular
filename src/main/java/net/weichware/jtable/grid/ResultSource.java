package net.weichware.jtable.grid;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.model.TypeConverter;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

/**
 * Read-only SQL console result source backed by a session-local materialized temporary
 * table. It owns the dedicated {@link Workspace.Session}; closing the source (result tab
 * close or workspace lifecycle) drops the temporary table and connection.
 */
public final class ResultSource implements AutoCloseable {

    public static final String POS_COLUMN = "pos";

    private final Workspace.Session session;
    private final String tempTableName;
    private final TableMeta meta;
    private final List<String> originalLabels;
    private final long rowCount;
    private final long fetchMillis;
    private final String title;
    private final String sourceSql;
    private final long workspaceGeneration;

    public ResultSource(Workspace.Session session, String tempTableName, TableMeta meta,
                        List<String> originalLabels, long rowCount, long fetchMillis, String title,
                        String sourceSql, long workspaceGeneration) {
        this.session = session;
        this.tempTableName = tempTableName;
        this.meta = meta;
        this.originalLabels = List.copyOf(originalLabels);
        this.rowCount = rowCount;
        this.fetchMillis = fetchMillis;
        this.title = title;
        this.sourceSql = sourceSql;
        this.workspaceGeneration = workspaceGeneration;
    }

    public TableMeta meta() {
        return meta;
    }

    public String tempTableName() {
        return tempTableName;
    }

    public String title() {
        return title;
    }

    /** SQL statement that produced this result, when materialized from a query. */
    public String sqlText() {
        return sourceSql;
    }

    public long rowCount() {
        return rowCount;
    }

    public long fetchMillis() {
        return fetchMillis;
    }

    public long workspaceGeneration() {
        return workspaceGeneration;
    }

    public String posColumnName() {
        return POS_COLUMN;
    }

    public String originalLabel(String displayLabel) {
        int index = meta.columnIndex(displayLabel);
        return index >= 0 && index < originalLabels.size() ? originalLabels.get(index) : displayLabel;
    }

    public String internalColumn(String displayLabel) {
        int index = meta.columnIndex(displayLabel);
        if (index < 0) {
            throw new IllegalArgumentException("Unknown result column \"" + displayLabel + "\"");
        }
        return "c" + index;
    }

    public ColumnMeta requireColumn(String displayLabel) {
        ColumnMeta column = meta.column(displayLabel);
        if (column == null) {
            throw new IllegalArgumentException("Unknown result column \"" + displayLabel + "\"");
        }
        return column;
    }

    /** Fresh backend view for a grid controller of a result tab. */
    public GridBackend backend() {
        return new ResultGridBackend(this);
    }

    public long count(FilterSet filters) {
        return count(filters, null);
    }

    public long count(FilterSet filters, QueryCancel cancel) {
        QueryCancel effectiveCancel = cancel == null ? new QueryCancel() : cancel;
        return session.execute(connection -> {
            if (effectiveCancel.isCancelled()) {
                throw new CancellationException("Result count cancelled");
            }
            QuerySql query = ResultQueryBuilder.countSql(this, filters);
            try (PreparedStatement ps = connection.prepareStatement(query.sql())) {
                GridDataService.bind(ps, query.params());
                try {
                    return effectiveCancel.run(ps, () -> {
                        try (ResultSet rs = ps.executeQuery()) {
                            rs.next();
                            return rs.getLong(1);
                        }
                    });
                } catch (SQLException e) {
                    if (effectiveCancel.isCancelled()) {
                        throw new CancellationException("Result count cancelled");
                    }
                    throw new StorageException("Could not count result rows: " + e.getMessage(), e);
                }
            } catch (SQLException e) {
                if (effectiveCancel.isCancelled()) {
                    throw new CancellationException("Result count cancelled");
                }
                throw new StorageException("Could not count result rows: " + e.getMessage(), e);
            }
        });
    }

    public Object[][] fetchPage(FilterSet filters, List<SortKey> sorts, long offset, int limit) {
        return fetchPage(filters, sorts, offset, limit, null);
    }

    public Object[][] fetchPage(FilterSet filters, List<SortKey> sorts, long offset, int limit,
                                QueryCancel cancel) {
        QueryCancel effectiveCancel = cancel == null ? new QueryCancel() : cancel;
        return session.execute(connection -> {
            if (effectiveCancel.isCancelled()) {
                throw new CancellationException("Result page query cancelled");
            }
            QuerySql query = ResultQueryBuilder.pageSql(this, filters, sorts, offset, limit);
            int columnCount = meta.columns().size();
            try (PreparedStatement ps = connection.prepareStatement(query.sql())) {
                GridDataService.bind(ps, query.params());
                try {
                    return effectiveCancel.run(ps, () -> {
                        try (ResultSet rs = ps.executeQuery()) {
                            List<Object[]> rows = new ArrayList<>(Math.min(limit, 256));
                            List<ColumnMeta> columns = meta.columns();
                            while (rows.size() < limit && rs.next()) {
                                Object[] row = new Object[columnCount];
                                for (int i = 0; i < columnCount; i++) {
                                    row[i] = readResultValue(rs, i + 1, columns.get(i));
                                }
                                rows.add(row);
                            }
                            return rows.toArray(new Object[0][]);
                        }
                    });
                } catch (SQLException e) {
                    if (effectiveCancel.isCancelled()) {
                        throw new CancellationException("Result page query cancelled");
                    }
                    throw new StorageException("Could not load result rows: " + e.getMessage(), e);
                }
            } catch (SQLException e) {
                if (effectiveCancel.isCancelled()) {
                    throw new CancellationException("Result page query cancelled");
                }
                throw new StorageException("Could not load result rows: " + e.getMessage(), e);
            }
        });
    }

    public DistinctValuesService.DistinctValuesResult fetchDistinctValues(
            String columnName, FilterSet filters, String search, DisplayFormats formats) {
        ColumnMeta column = requireColumn(columnName);
        FilterSet otherFilters = filters == null ? FilterSet.empty() : filters.excluding(columnName);
        DisplayFormats effectiveFormats = formats == null ? DisplayFormats.defaults() : formats;
        return session.execute(connection -> {
            try {
                boolean hasNull = queryHasNull(connection, columnName, otherFilters);
                if (!column.isListable()) {
                    return new DistinctValuesService.DistinctValuesResult(List.of(), false, hasNull, false);
                }
                int limit = GridTuning.FILTER_VALUE_DISPLAY_LIMIT;
                FilterCondition condition = FilterCondition.parse(search, column, effectiveFormats);
                QuerySql query = ResultQueryBuilder.distinctValuesSql(this, columnName, otherFilters,
                        condition, limit + 1);
                Map<String, DistinctValuesService.FilterValue> values = new LinkedHashMap<>();
                try (PreparedStatement ps = connection.prepareStatement(query.sql())) {
                    GridDataService.bind(ps, query.params());
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            Object raw = TypeConverter.normalize(rs.getObject(1));
                            if (raw == null) {
                                continue;
                            }
                            String key = TypeConverter.canonicalKey(raw);
                            if (!values.containsKey(key)) {
                                values.put(key, new DistinctValuesService.FilterValue(key, raw,
                                        TypeConverter.formatForDisplay(raw, column, effectiveFormats)));
                            }
                        }
                    }
                }
                boolean truncated = values.size() > limit;
                List<DistinctValuesService.FilterValue> limited = new ArrayList<>(values.values());
                if (truncated) {
                    limited = limited.subList(0, limit);
                }
                return new DistinctValuesService.DistinctValuesResult(limited, truncated, hasNull, true);
            } catch (SQLException e) {
                throw new StorageException("Could not load distinct values for " + columnName + ": "
                        + e.getMessage(), e);
            }
        });
    }

    private static Object readResultValue(ResultSet rs, int index, ColumnMeta column) throws SQLException {
        if (column.isBlob()) {
            return rs.getBytes(index);
        }
        if (column.isClob()) {
            return rs.getString(index);
        }
        return TypeConverter.normalize(rs.getObject(index));
    }

    private boolean queryHasNull(Connection connection, String columnName, FilterSet otherFilters)
            throws SQLException {
        QuerySql sql = ResultQueryBuilder.nullExistsSql(this, columnName, otherFilters);
        try (PreparedStatement ps = connection.prepareStatement(sql.sql())) {
            GridDataService.bind(ps, sql.params());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Dedicated materialization session (used by export streaming under its lock). */
    public Workspace.Session session() {
        return session;
    }

    public boolean isClosed() {
        return session.isClosed();
    }

    @Override
    public void close() {
        session.close();
    }
}
