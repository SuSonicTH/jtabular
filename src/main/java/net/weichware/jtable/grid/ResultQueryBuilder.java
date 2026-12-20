package net.weichware.jtable.grid;

import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.storage.SqlIdentifiers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * SQL generation over a read-only {@link ResultSource} materialization table.
 * Filters/sorts reference the materialized internal positional columns while projection
 * aliases expose the generated display labels.
 */
public final class ResultQueryBuilder {

    private ResultQueryBuilder() {
    }

    public static QuerySql countSql(ResultSource source, FilterSet filters) {
        List<Object> params = new ArrayList<>();
        String where = whereClause(source, filters, null, params);
        String sql = "SELECT COUNT(*) FROM " + tableSql(source)
                + (where == null ? "" : " WHERE " + where);
        return new QuerySql(sql, params);
    }

    public static QuerySql pageSql(ResultSource source, FilterSet filters, List<SortKey> sorts,
                                   long offset, int limit) {
        List<Object> params = new ArrayList<>();
        String where = whereClause(source, filters, null, params);
        StringBuilder sql = new StringBuilder("SELECT ");
        List<ColumnMeta> columns = source.meta().columns();
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(internalRef(source, columns.get(i).name(), null))
                    .append(" AS ").append(SqlIdentifiers.quote(columns.get(i).name()));
        }
        sql.append(" FROM ").append(tableSql(source));
        if (where != null) {
            sql.append(" WHERE ").append(where);
        }
        sql.append(" ORDER BY ").append(orderByClause(source, sorts));
        sql.append(" LIMIT ? OFFSET ?");
        params.add(limit);
        params.add(offset);
        return new QuerySql(sql.toString(), params);
    }

    public static QuerySql distinctValuesSql(ResultSource source, String columnName,
                                              FilterSet otherFilters, String search, int limit) {
        ColumnMeta column = source.requireColumn(columnName);
        String ref = internalRef(source, column.name(), null);
        List<Object> params = new ArrayList<>();
        String where = whereClause(source, otherFilters, null, params);
        if (search != null && !search.isEmpty()) {
            String pattern = "%" + SqlQueryBuilder.escapeLike(search.toLowerCase(java.util.Locale.ROOT)) + "%";
            String searchPredicate = "LOWER(CAST(" + ref + " AS VARCHAR)) LIKE ? ESCAPE '\\'";
            where = where == null ? searchPredicate : "(" + where + ") AND " + searchPredicate;
            params.add(pattern);
        }
        String sql = "SELECT DISTINCT " + ref + " FROM " + tableSql(source)
                + (where == null ? "" : " WHERE " + where)
                + " ORDER BY " + ref + " LIMIT ?";
        params.add(limit);
        return new QuerySql(sql, params);
    }

    public static QuerySql nullExistsSql(ResultSource source, String columnName, FilterSet otherFilters) {
        ColumnMeta column = source.requireColumn(columnName);
        String ref = internalRef(source, column.name(), null);
        List<Object> params = new ArrayList<>();
        String where = whereClause(source, otherFilters, null, params);
        String nullPredicate = ref + " IS NULL";
        where = where == null ? nullPredicate : "(" + where + ") AND " + nullPredicate;
        return new QuerySql("SELECT 1 FROM " + tableSql(source) + " WHERE " + where + " LIMIT 1", params);
    }

    private static String whereClause(ResultSource source, FilterSet filters, String alias,
                                      List<Object> params) {
        if (filters == null || filters.isEmpty()) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        for (ColumnMeta column : source.meta().columns()) {
            ColumnFilter filter = filters.filter(column.name());
            if (!filter.isActive()) {
                continue;
            }
            String ref = internalRef(source, column.name(), alias);
            String predicate = SqlQueryBuilder.filterPredicateForRef(column, filter, ref, params);
            if (predicate != null) {
                parts.add(predicate);
            }
        }
        return parts.isEmpty() ? null : String.join(" AND ", parts);
    }

    private static String orderByClause(ResultSource source, List<SortKey> sorts) {
        List<String> parts = new ArrayList<>();
        if (sorts != null) {
            for (SortKey sort : sorts) {
                ColumnMeta column = source.meta().column(sort.columnName());
                if (column == null) {
                    continue;
                }
                parts.add(internalRef(source, column.name(), null) + " " + sort.direction().name());
            }
        }
        // Position is the stable tiebreaker preserving the original SQL result order.
        parts.add(SqlIdentifiers.quote(source.posColumnName()) + " ASC");
        return String.join(", ", parts);
    }

    private static String internalRef(ResultSource source, String displayLabel, String alias) {
        String quoted = SqlIdentifiers.quote(source.internalColumn(displayLabel));
        return alias == null ? quoted : alias + "." + quoted;
    }

    private static String tableSql(ResultSource source) {
        return SqlIdentifiers.quote(source.tempTableName());
    }
}
