package net.weichware.jtable.grid;

import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.storage.SqlIdentifiers;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * SQL generation for virtual-grid count/page queries, filtered/materialized key tables,
 * distinct-value lookups and row edits. Identifiers are always quoted; values are always
 * bound parameters (never interpolated).
 */
public final class SqlQueryBuilder {

    public static final String HIDDEN_ROWID_ALIAS = "__jtab_rowid";
    public static final String POS_COLUMN = "pos";

    public record OrderTerm(String columnName, boolean rowid, SortDirection direction) {
    }

    private SqlQueryBuilder() {
    }

    public static QuerySql countSql(TableMeta meta, FilterSet filters) {
        List<Object> params = new ArrayList<>();
        String where = whereClause(meta, filters, null, params);
        String sql = "SELECT COUNT(*) FROM " + tableSql(meta) + (where == null ? "" : " WHERE " + where);
        return new QuerySql(sql, params);
    }

    /** Direct-path page query: SELECT visible columns (+ rowid) ORDER BY ... LIMIT ? OFFSET ?. */
    public static QuerySql selectPageSql(TableMeta meta, FilterSet filters, List<SortKey> sorts,
                                         long offset, int limit) {
        List<Object> params = new ArrayList<>();
        String where = whereClause(meta, filters, null, params);
        StringBuilder sql = new StringBuilder("SELECT ")
                .append(projectionList(meta, null))
                .append(" FROM ").append(tableSql(meta));
        if (where != null) {
            sql.append(" WHERE ").append(where);
        }
        sql.append(" ORDER BY ").append(orderByClause(meta, sorts, null));
        sql.append(" LIMIT ? OFFSET ?");
        params.add(limit);
        params.add(offset);
        return new QuerySql(sql.toString(), params);
    }

    /**
     * Key column usable by the dense default-order range fast path: hidden rowid for
     * tables without a primary key, or a single integer primary-key column. Returns
     * {@code null} for composite or non-integer primary keys, whose default order needs
     * key materialization or OFFSET paging.
     */
    public static String orderedRangeKeyColumn(TableMeta meta) {
        if (meta.usesRowId()) {
            return RowIdentity.ROWID_COLUMN;
        }
        if (meta.primaryKeyColumns().size() == 1
                && meta.primaryKeyColumns().get(0).category() == DataCategory.INTEGER) {
            return meta.primaryKeyColumns().get(0).name();
        }
        return null;
    }

    /**
     * Fast page query for default ordering by a dense key column (rowid or single numeric
     * primary key): fetches an inclusive key range instead of using {@code OFFSET}, which
     * otherwise scans all skipped rows.
     */
    public static QuerySql selectOrderedRangePageSql(TableMeta meta, String keyColumn, long firstKey,
                                                     long lastKey, int limit) {
        String keyRef = columnSql(null, keyColumn);
        String sql = "SELECT " + projectionList(meta, null)
                + " FROM " + tableSql(meta)
                + " WHERE " + keyRef + " BETWEEN ? AND ?"
                + " ORDER BY " + keyRef + " ASC"
                + " LIMIT ?";
        return new QuerySql(sql, List.of(firstKey, lastKey, limit));
    }

    /** CTAS creating the empty local temporary key table with inferred key/pos types. */
    public static String createEmptyKeysTableSql(TableMeta meta, List<SortKey> sorts, String tempName) {
        List<String> keyColumns = keyColumnNames(meta);
        StringBuilder keys = new StringBuilder();
        for (int i = 0; i < keyColumns.size(); i++) {
            if (i > 0) {
                keys.append(", ");
            }
            keys.append(columnSql(null, keyColumns.get(i))).append(" AS ").append(SqlIdentifiers.quote("k" + i));
        }
        return "CREATE LOCAL TEMPORARY TABLE " + SqlIdentifiers.quote(tempName) + " AS SELECT "
                + "ROW_NUMBER() OVER (ORDER BY " + orderByClause(meta, sorts, null) + ") AS "
                + SqlIdentifiers.quote(POS_COLUMN) + ", " + keys
                + " FROM " + tableSql(meta) + " WHERE 1=0";
    }

    /** Inserts ordered identity keys into the empty local temporary table (bound filters). */
    public static QuerySql insertKeysSql(TableMeta meta, FilterSet filters, List<SortKey> sorts, String tempName) {
        List<String> keyColumns = keyColumnNames(meta);
        List<String> targetColumns = new ArrayList<>();
        targetColumns.add(SqlIdentifiers.quote(POS_COLUMN));
        List<String> selectExpressions = new ArrayList<>();
        selectExpressions.add("ROW_NUMBER() OVER (ORDER BY " + orderByClause(meta, sorts, null) + ")");
        for (int i = 0; i < keyColumns.size(); i++) {
            targetColumns.add(SqlIdentifiers.quote("k" + i));
            selectExpressions.add(columnSql(null, keyColumns.get(i)));
        }
        List<Object> params = new ArrayList<>();
        String where = whereClause(meta, filters, null, params);
        StringBuilder sql = new StringBuilder("INSERT INTO ").append(SqlIdentifiers.quote(tempName))
                .append(" (").append(String.join(", ", targetColumns)).append(") SELECT ")
                .append(String.join(", ", selectExpressions))
                .append(" FROM ").append(tableSql(meta));
        if (where != null) {
            sql.append(" WHERE ").append(where);
        }
        return new QuerySql(sql.toString(), params);
    }

    /**
     * Makes the materialized position column a non-null primary key on the empty temporary
     * table before inserting keys, avoiding a costly post-insert index build.
     */
    public static List<String> createKeysPrimaryKeySql(String tempName) {
        String table = SqlIdentifiers.quote(tempName);
        String pos = SqlIdentifiers.quote(POS_COLUMN);
        return List.of(
                "ALTER TABLE " + table + " ALTER COLUMN " + pos + " SET NOT NULL",
                "ALTER TABLE " + table + " ADD PRIMARY KEY (" + pos + ")");
    }

    /** Materialized-path page fetch joined back to the base table by identity keys. */
    public static QuerySql materializedPageSql(TableMeta meta, String tempName, long offset, int limit) {
        List<String> keyColumns = keyColumnNames(meta);
        StringBuilder join = new StringBuilder();
        for (int i = 0; i < keyColumns.size(); i++) {
            if (i > 0) {
                join.append(" AND ");
            }
            join.append(columnSql("t", keyColumns.get(i))).append(" = m.")
                    .append(SqlIdentifiers.quote("k" + i));
        }
        String sql = "SELECT " + projectionList(meta, "t")
                + " FROM " + tableSql(meta) + " t JOIN " + SqlIdentifiers.quote(tempName) + " m ON " + join
                + " WHERE m." + SqlIdentifiers.quote(POS_COLUMN) + " BETWEEN ? AND ?"
                + " ORDER BY m." + SqlIdentifiers.quote(POS_COLUMN);
        long start = offset + 1;
        long end = offset + limit;
        return new QuerySql(sql, List.of(start, end));
    }

    /** Count query returning position count from a materialized key table. */
    public static QuerySql materializedCountSql(String tempName) {
        return new QuerySql("SELECT COUNT(*) FROM " + SqlIdentifiers.quote(tempName), List.of());
    }

    public static QuerySql distinctValuesSql(TableMeta meta, String columnName, FilterSet otherFilters,
                                             FilterCondition condition, int limit) {
        ColumnMeta column = requireColumn(meta, columnName);
        List<Object> params = new ArrayList<>();
        String where = whereClause(meta, otherFilters, null, params);
        if (condition != null) {
            String searchPredicate = conditionPredicate(condition, columnSql(null, column.name()), params);
            where = where == null ? searchPredicate : "(" + where + ") AND " + searchPredicate;
        }
        String ref = columnSql(null, column.name());
        String sql = "SELECT DISTINCT " + ref + " FROM " + tableSql(meta)
                + (where == null ? "" : " WHERE " + where)
                + " ORDER BY " + ref + " LIMIT ?";
        params.add(limit);
        return new QuerySql(sql, params);
    }

    public static QuerySql nullExistsSql(TableMeta meta, String columnName, FilterSet otherFilters) {
        ColumnMeta column = requireColumn(meta, columnName);
        List<Object> params = new ArrayList<>();
        String where = whereClause(meta, otherFilters, null, params);
        String nullPredicate = columnSql(null, column.name()) + " IS NULL";
        where = where == null ? nullPredicate : "(" + where + ") AND " + nullPredicate;
        String sql = "SELECT 1 FROM " + tableSql(meta) + " WHERE " + where + " LIMIT 1";
        return new QuerySql(sql, params);
    }

    public static QuerySql updateSql(TableMeta meta, ColumnMeta column, Object value, RowIdentity identity) {
        List<Object> params = new ArrayList<>();
        params.add(value);
        String predicate = identityPredicate(meta, identity, null, params);
        String sql = "UPDATE " + tableSql(meta) + " SET " + SqlIdentifiers.quote(column.name()) + " = ? WHERE "
                + predicate;
        return new QuerySql(sql, params);
    }

    public static QuerySql deleteSql(TableMeta meta, RowIdentity identity) {
        List<Object> params = new ArrayList<>();
        String predicate = identityPredicate(meta, identity, null, params);
        return new QuerySql("DELETE FROM " + tableSql(meta) + " WHERE " + predicate, params);
    }

    public static QuerySql insertSql(TableMeta meta, List<String> columnNames, List<Object> values) {
        if (columnNames == null || columnNames.isEmpty()) {
            return new QuerySql("INSERT INTO " + tableSql(meta) + " DEFAULT VALUES", List.of());
        }
        List<String> quoted = new ArrayList<>();
        List<String> placeholders = new ArrayList<>();
        for (String column : columnNames) {
            requireColumn(meta, column);
            quoted.add(SqlIdentifiers.quote(column));
            placeholders.add("?");
        }
        return new QuerySql("INSERT INTO " + tableSql(meta) + " (" + String.join(", ", quoted) + ") VALUES ("
                + String.join(", ", placeholders) + ")", values);
    }

    /** Counts rows matching an identity and all active filters (used for hidden-row notices). */
    public static QuerySql rowVisibleSql(TableMeta meta, RowIdentity identity, FilterSet filters) {
        List<Object> params = new ArrayList<>();
        String idPredicate = identityPredicate(meta, identity, null, params);
        String where = whereClause(meta, filters, null, params);
        String combined = where == null ? idPredicate : "(" + idPredicate + ") AND (" + where + ")";
        return new QuerySql("SELECT COUNT(*) FROM " + tableSql(meta) + " WHERE " + combined, params);
    }

    /** True when the direct-vs-materialized threshold requires key materialization. */
    public static boolean shouldMaterialize(long postFilterCount, FilterSet filters, List<SortKey> sorts) {
        boolean hasUserSort = sorts != null && !sorts.isEmpty();
        boolean hasFilters = filters != null && !filters.isEmpty();
        return postFilterCount > net.weichware.jtable.grid.GridTuning.DIRECT_SORT_FILTER_ROW_THRESHOLD
                && (hasUserSort || hasFilters);
    }

    public static String identityPredicate(TableMeta meta, RowIdentity identity, String alias, List<Object> params) {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < identity.keyColumns().size(); i++) {
            String key = identity.keyColumns().get(i);
            if (RowIdentity.ROWID_COLUMN.equals(key)) {
                parts.add(columnSql(alias, RowIdentity.ROWID_COLUMN) + " = ?");
            } else {
                ColumnMeta column = requireColumn(meta, key);
                parts.add(columnSql(alias, column.name()) + " = ?");
            }
            params.add(identity.keyValues().get(i));
        }
        if (parts.isEmpty()) {
            throw new IllegalArgumentException("Row identity has no keys");
        }
        return parts.size() == 1 ? parts.get(0) : "(" + String.join(" AND ", parts) + ")";
    }

    public static String whereClause(TableMeta meta, FilterSet filters, String alias, List<Object> params) {
        if (filters == null || filters.isEmpty()) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        for (ColumnMeta column : meta.columns()) {
            ColumnFilter filter = filters.filter(column.name());
            if (!filter.isActive()) {
                continue;
            }
            parts.add(filterPredicate(column, filter, alias, params));
        }
        return parts.isEmpty() ? null : String.join(" AND ", parts);
    }

    public static String filterPredicate(ColumnMeta column, ColumnFilter filter, String alias, List<Object> params) {
        if (filter == null || !filter.isActive()) {
            return null;
        }
        return filterPredicateForRef(column, filter, columnSql(alias, column.name()), params);
    }

    /** Builds a filter predicate against an already-resolved SQL column reference. */
    public static String filterPredicateForRef(ColumnMeta column, ColumnFilter filter, String ref,
                                               List<Object> params) {
        if (filter == null || !filter.isActive()) {
            return null;
        }
        List<String> terms = new ArrayList<>();
        Map<String, Object> values = filter.selectedValues();
        if (!values.isEmpty()) {
            List<Object> allValues = new ArrayList<>(values.values());
            int chunkSize = GridTuning.IN_CLAUSE_CHUNK_SIZE;
            for (int start = 0; start < allValues.size(); start += chunkSize) {
                int end = Math.min(allValues.size(), start + chunkSize);
                List<String> placeholders = new ArrayList<>();
                for (int i = start; i < end; i++) {
                    placeholders.add("?");
                    params.add(allValues.get(i));
                }
                terms.add(ref + " IN (" + String.join(", ", placeholders) + ")");
            }
        } else if (filter.hasCondition()) {
            terms.add(conditionPredicate(filter.condition(), ref, params));
        }
        if (filter.includeNull()) {
            terms.add(ref + " IS NULL");
        }
        if (terms.isEmpty()) {
            // Active with nothing selected and NULL unchecked matches no rows.
            return "FALSE";
        }
        return terms.size() == 1 ? terms.get(0) : "(" + String.join(" OR ", terms) + ")";
    }

    static String conditionPredicate(FilterCondition condition, String ref, List<Object> params) {
        if (condition instanceof FilterCondition.Comparison comparison) {
            params.add(comparison.operand());
            return ref + " " + comparison.operator().sql() + " ?";
        }
        FilterCondition.Pattern pattern = (FilterCondition.Pattern) condition;
        String like = "LOWER(CAST(" + ref + " AS VARCHAR)) LIKE ? ESCAPE '\\'";
        params.add(pattern.likePattern());
        if (pattern.inverted()) {
            // NULL never matches a pattern, including an inverted one; NULL has its own checkbox.
            return "(" + ref + " IS NOT NULL AND NOT (" + like + "))";
        }
        return like;
    }

    public static List<OrderTerm> effectiveOrder(TableMeta meta, List<SortKey> sorts) {
        List<OrderTerm> order = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (sorts != null) {
            for (SortKey sort : sorts) {
                ColumnMeta column = requireColumn(meta, sort.columnName());
                if (seen.add(column.name())) {
                    order.add(new OrderTerm(column.name(), false, sort.direction()));
                }
            }
        }
        if (meta.hasPrimaryKey()) {
            for (ColumnMeta pk : meta.primaryKeyColumns()) {
                if (seen.add(pk.name())) {
                    order.add(new OrderTerm(pk.name(), false, SortDirection.ASC));
                }
            }
        } else if (seen.add(RowIdentity.ROWID_COLUMN)) {
            order.add(new OrderTerm(RowIdentity.ROWID_COLUMN, true, SortDirection.ASC));
        }
        return order;
    }

    private static String orderByClause(TableMeta meta, List<SortKey> sorts, String alias) {
        List<String> parts = new ArrayList<>();
        for (OrderTerm term : effectiveOrder(meta, sorts)) {
            parts.add(columnSql(alias, term.columnName()) + " " + term.direction().name());
        }
        return String.join(", ", parts);
    }

    private static List<String> keyColumnNames(TableMeta meta) {
        List<String> keys = new ArrayList<>();
        if (meta.hasPrimaryKey()) {
            for (ColumnMeta pk : meta.primaryKeyColumns()) {
                keys.add(pk.name());
            }
        } else {
            keys.add(RowIdentity.ROWID_COLUMN);
        }
        return keys;
    }

    private static String projectionList(TableMeta meta, String alias) {
        List<String> parts = new ArrayList<>();
        for (ColumnMeta column : meta.columns()) {
            String ref = columnSql(alias, column.name());
            String projection;
            if (column.isClob()) {
                projection = "CASE WHEN " + ref + " IS NULL THEN NULL ELSE CHARACTER_LENGTH(" + ref + ") END";
            } else if (column.isBlob() || column.isBinary()) {
                projection = "CASE WHEN " + ref + " IS NULL THEN NULL ELSE OCTET_LENGTH(" + ref + ") END";
            } else {
                projection = ref;
            }
            parts.add(projection + " AS " + SqlIdentifiers.quote(column.name()));
        }
        if (meta.usesRowId()) {
            parts.add(columnSql(alias, RowIdentity.ROWID_COLUMN) + " AS "
                    + SqlIdentifiers.quote(HIDDEN_ROWID_ALIAS));
        }
        return String.join(", ", parts);
    }

    private static String columnSql(String alias, String columnName) {
        String base = RowIdentity.ROWID_COLUMN.equals(columnName)
                ? RowIdentity.ROWID_COLUMN
                : SqlIdentifiers.quote(columnName);
        return alias == null ? base : alias + "." + base;
    }

    private static String tableSql(TableMeta meta) {
        return SqlIdentifiers.qualified(meta.ref().schema(), meta.ref().name());
    }

    private static ColumnMeta requireColumn(TableMeta meta, String name) {
        ColumnMeta column = meta.column(name);
        if (column == null) {
            throw new IllegalArgumentException("Unknown column \"" + name + "\" on " + meta.ref().displayName());
        }
        return column;
    }

    public static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    /** Escapes a string as an H2 SQL literal (only for internal metadata/diagnostic SQL, not user values). */
    public static String quoteLiteral(String value) {
        return "'" + value.replace("'", "''") + "'";
    }
}
