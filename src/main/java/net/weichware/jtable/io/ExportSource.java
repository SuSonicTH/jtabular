package net.weichware.jtable.io;

import net.weichware.jtable.grid.FilterSet;
import net.weichware.jtable.grid.QuerySql;
import net.weichware.jtable.grid.ResultSource;
import net.weichware.jtable.grid.RowIdentity;
import net.weichware.jtable.grid.SortKey;
import net.weichware.jtable.grid.SqlQueryBuilder;
import net.weichware.jtable.grid.SqlQueryBuilder.OrderTerm;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TypeConverter;
import net.weichware.jtable.storage.SqlIdentifiers;
import net.weichware.jtable.storage.Workspace;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Row stream backing an export: a base table (raw or filtered/sorted) or a read-only
 * materialized view/result source (with outer header filters/sorts). Values are read from
 * the JDBC result set; LOB/binary values are returned as full values (not grid summaries).
 */
public interface ExportSource {

    @FunctionalInterface
    interface RowConsumer {
        void accept(Object[] values) throws Exception;
    }

    List<ColumnMeta> columns();

    String suggestedTableName();

    void stream(Workspace workspace, BooleanSupplier cancelled, RowConsumer consumer) throws Exception;

    /** Releases source-owned resources (materialized result sessions are owned by tabs, not exports). */
    default void close() {
    }

    static ExportSource baseTable(Workspace workspace, TableMeta meta, FilterSet filters,
                                  List<SortKey> sorts) {
        return new BaseTableSource(workspace, meta, filters == null ? FilterSet.empty() : filters,
                sorts == null ? List.of() : List.copyOf(sorts));
    }

    static ExportSource materialized(ResultSource resultSource, FilterSet filters, List<SortKey> sorts) {
        return new MaterializedSource(resultSource, filters == null ? FilterSet.empty() : filters,
                sorts == null ? List.of() : List.copyOf(sorts));
    }

    /**
     * Restricts any source in its current stream order to the selected zero-based row
     * indices. Selected indices are sorted and de-duplicated; streaming stops after the last
     * selected row.
     */
    static ExportSource selected(ExportSource delegate, int[] displayRows) {
        int[] sorted = java.util.Arrays.stream(displayRows == null ? new int[0] : displayRows)
                .filter(index -> index >= 0)
                .distinct()
                .sorted()
                .toArray();
        return new SelectedSource(delegate, sorted);
    }

    final class SelectedSource implements ExportSource {
        private final ExportSource delegate;
        private final int[] displayRows;

        SelectedSource(ExportSource delegate, int[] displayRows) {
            this.delegate = delegate;
            this.displayRows = displayRows;
        }

        @Override
        public List<ColumnMeta> columns() {
            return delegate.columns();
        }

        @Override
        public String suggestedTableName() {
            return delegate.suggestedTableName();
        }

        @Override
        public void stream(Workspace workspace, BooleanSupplier cancelled, RowConsumer consumer)
                throws Exception {
            if (displayRows.length == 0) {
                return;
            }
            class Exhausted extends RuntimeException {
            }
            int[] next = {0};
            long[] ordinal = {0};
            try {
                delegate.stream(workspace, cancelled, values -> {
                    long index = ordinal[0]++;
                    while (next[0] < displayRows.length && displayRows[next[0]] < index) {
                        next[0]++;
                    }
                    if (next[0] < displayRows.length && displayRows[next[0]] == index) {
                        next[0]++;
                        consumer.accept(values);
                        if (next[0] >= displayRows.length) {
                            throw new Exhausted();
                        }
                    }
                });
            } catch (Exhausted ignored) {
                // All selected rows have been consumed.
            }
        }

        @Override
        public void close() {
            delegate.close();
        }
    }

    final class BaseTableSource implements ExportSource {
        private final Workspace workspace;
        private final TableMeta meta;
        private final FilterSet filters;
        private final List<SortKey> sorts;

        BaseTableSource(Workspace workspace, TableMeta meta, FilterSet filters, List<SortKey> sorts) {
            this.workspace = workspace;
            this.meta = meta;
            this.filters = filters;
            this.sorts = sorts;
        }

        @Override
        public List<ColumnMeta> columns() {
            return meta.columns();
        }

        @Override
        public String suggestedTableName() {
            return meta.ref().name();
        }

        public QuerySql selectSql() {
            List<Object> params = new ArrayList<>();
            String where = SqlQueryBuilder.whereClause(meta, filters, null, params);
            StringBuilder sql = new StringBuilder("SELECT ");
            List<ColumnMeta> cols = meta.columns();
            for (int i = 0; i < cols.size(); i++) {
                if (i > 0) {
                    sql.append(", ");
                }
                sql.append(SqlIdentifiers.quote(cols.get(i).name()))
                        .append(" AS ").append(SqlIdentifiers.quote(cols.get(i).name()));
            }
            sql.append(" FROM ").append(SqlIdentifiers.qualified(meta.ref().schema(), meta.ref().name()));
            if (where != null) {
                sql.append(" WHERE ").append(where);
            }
            List<String> order = new ArrayList<>();
            for (OrderTerm term : SqlQueryBuilder.effectiveOrder(meta, sorts)) {
                order.add(term.columnName().equals(RowIdentity.ROWID_COLUMN)
                        ? RowIdentity.ROWID_COLUMN
                        : SqlIdentifiers.quote(term.columnName()) + " " + term.direction().name());
            }
            if (!order.isEmpty()) {
                sql.append(" ORDER BY ").append(String.join(", ", order));
            }
            return new QuerySql(sql.toString(), params);
        }

        @Override
        public void stream(Workspace ws, BooleanSupplier cancelled, RowConsumer consumer) {
            ws.withConnection(connection -> {
                QuerySql query = selectSql();
                try (PreparedStatement ps = connection.prepareStatement(query.sql())) {
                    bind(ps, query.params());
                    try (ResultSet rs = ps.executeQuery()) {
                        readRows(rs, columns(), cancelled, consumer);
                    }
                } catch (SQLException e) {
                    throw e;
                } catch (Exception e) {
                    if (e instanceof RuntimeException re) {
                        throw re;
                    }
                    throw new SQLException(e.getMessage(), e);
                }
                return null;
            });
        }
    }

    final class MaterializedSource implements ExportSource {
        private final ResultSource resultSource;
        private final FilterSet filters;
        private final List<SortKey> sorts;

        MaterializedSource(ResultSource resultSource, FilterSet filters, List<SortKey> sorts) {
            this.resultSource = resultSource;
            this.filters = filters;
            this.sorts = sorts;
        }

        @Override
        public List<ColumnMeta> columns() {
            return resultSource.meta().columns();
        }

        @Override
        public String suggestedTableName() {
            return resultSource.title();
        }

        public QuerySql selectSql() {
            List<Object> params = new ArrayList<>();
            List<ColumnMeta> cols = resultSource.meta().columns();
            String where = whereClause(cols, filters, params);
            StringBuilder sql = new StringBuilder("SELECT ");
            for (int i = 0; i < cols.size(); i++) {
                if (i > 0) {
                    sql.append(", ");
                }
                String internal = SqlIdentifiers.quote(resultSource.internalColumn(cols.get(i).name()));
                sql.append(internal).append(" AS ").append(SqlIdentifiers.quote(cols.get(i).name()));
            }
            sql.append(" FROM ").append(SqlIdentifiers.quote(resultSource.tempTableName()));
            if (where != null) {
                sql.append(" WHERE ").append(where);
            }
            List<String> order = new ArrayList<>();
            for (SortKey sort : sorts) {
                ColumnMeta column = resultSource.meta().column(sort.columnName());
                if (column != null) {
                    order.add(SqlIdentifiers.quote(resultSource.internalColumn(column.name()))
                            + " " + sort.direction().name());
                }
            }
            order.add(SqlIdentifiers.quote(resultSource.posColumnName()) + " ASC");
            sql.append(" ORDER BY ").append(String.join(", ", order));
            return new QuerySql(sql.toString(), params);
        }

        private String whereClause(List<ColumnMeta> cols, FilterSet filters, List<Object> params) {
            if (filters == null || filters.isEmpty()) {
                return null;
            }
            List<String> parts = new ArrayList<>();
            for (ColumnMeta column : cols) {
                net.weichware.jtable.grid.ColumnFilter filter = filters.filter(column.name());
                if (!filter.isActive()) {
                    continue;
                }
                String ref = SqlIdentifiers.quote(resultSource.internalColumn(column.name()));
                String predicate = SqlQueryBuilder.filterPredicateForRef(column, filter, ref, params);
                if (predicate != null) {
                    parts.add(predicate);
                }
            }
            return parts.isEmpty() ? null : String.join(" AND ", parts);
        }

        @Override
        public void stream(Workspace ws, BooleanSupplier cancelled, RowConsumer consumer) {
            QuerySql query = selectSql();
            resultSource.session().execute(connection -> {
                try (PreparedStatement ps = connection.prepareStatement(query.sql())) {
                    bind(ps, query.params());
                    try (ResultSet rs = ps.executeQuery()) {
                        readRows(rs, columns(), cancelled, consumer);
                    }
                } catch (SQLException e) {
                    throw e;
                } catch (Exception e) {
                    if (e instanceof RuntimeException re) {
                        throw re;
                    }
                    throw new SQLException(e.getMessage(), e);
                }
                return null;
            });
        }
    }

    static void bind(PreparedStatement ps, List<Object> params) throws SQLException {
        for (int i = 0; i < params.size(); i++) {
            Object value = params.get(i);
            if (value == null) {
                ps.setNull(i + 1, java.sql.Types.NULL);
            } else if (value instanceof byte[] bytes) {
                ps.setBytes(i + 1, bytes);
            } else {
                ps.setObject(i + 1, value);
            }
        }
    }

    static void readRows(ResultSet rs, List<ColumnMeta> columns, BooleanSupplier cancelled,
                         RowConsumer consumer) throws Exception {
        while (rs.next()) {
            if ((cancelled != null && cancelled.getAsBoolean()) || Thread.currentThread().isInterrupted()) {
                throw new ExportCancelledException();
            }
            Object[] values = new Object[columns.size()];
            for (int i = 0; i < columns.size(); i++) {
                ColumnMeta column = columns.get(i);
                if (column.category() == net.weichware.jtable.model.DataCategory.JSON
                        || column.typeName() != null && column.typeName().toUpperCase(java.util.Locale.ROOT)
                        .contains("JSON")) {
                    values[i] = rs.getString(i + 1);
                } else if (column.isBlob() || column.isBinary()) {
                    values[i] = rs.getBytes(i + 1);
                } else if (column.isClob()) {
                    values[i] = rs.getString(i + 1);
                } else {
                    values[i] = TypeConverter.normalize(rs.getObject(i + 1));
                }
            }
            consumer.accept(values);
        }
    }
}
