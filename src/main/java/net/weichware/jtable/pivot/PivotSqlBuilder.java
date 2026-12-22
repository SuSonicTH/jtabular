package net.weichware.jtable.pivot;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.grid.GridTuning;
import net.weichware.jtable.grid.SqlQueryBuilder;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TypeConverter;
import net.weichware.jtable.storage.SqlIdentifiers;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Builds pivot aggregation SQL and drill-down detail SQL against a resolved source.
 * H2 supports neither GROUPING SETS/ROLLUP nor GROUPING(), so one depth-tagged grouped
 * branch is generated per row-prefix/column-prefix pair and combined with UNION ALL in a
 * single statement over one filtered CTE.
 */
public final class PivotSqlBuilder {

    public static final String DRILL_ALIAS = "__jtab_pivot_src";
    public static final int MAX_FIELDS_PER_AXIS = 5;
    public static final int MAX_AXIS_FIELDS_TOTAL = 8;
    /** Guard against huge pivot matrices freezing the UI; bounds output cells. */
    public static final int MAX_OUTPUT_CELLS = 250_000;
    public static final int MAX_COLUMNS = 2_000;

    public record BuiltSql(String sql, List<Object> params) {
        public BuiltSql {
            params = params == null ? List.of() : List.copyOf(params);
        }
    }

    private PivotSqlBuilder() {
    }

    public static String sourceTableExpression(ResolvedSource source) {
        if (source.usesView()) {
            return "(" + source.viewSql() + "\n)";
        }
        return SqlIdentifiers.qualified(source.table().schema(), source.table().name());
    }

    public static String sourceSelect(ResolvedSource source) {
        return "SELECT * FROM " + sourceTableExpression(source) + " s";
    }

    public static BuiltSql build(ResolvedSource source, PivotSpec spec, DisplayFormats formats) {
        if (spec == null) {
            throw new IllegalArgumentException("Pivot layout is required");
        }
        TableMeta meta = source.meta();
        int rowCount = spec.rows().size();
        int colCount = spec.columns().size();
        int valueCount = spec.values().size();
        if (valueCount == 0) {
            throw new IllegalArgumentException("Add at least one value field");
        }
        if (rowCount == 0 && colCount == 0) {
            throw new IllegalArgumentException("Add at least one row or column field");
        }
        if (rowCount > MAX_FIELDS_PER_AXIS || colCount > MAX_FIELDS_PER_AXIS
                || rowCount + colCount > MAX_AXIS_FIELDS_TOTAL) {
            throw new IllegalArgumentException("Too many row/column fields (maximum "
                    + MAX_FIELDS_PER_AXIS + " per axis and " + MAX_AXIS_FIELDS_TOTAL + " total)");
        }

        List<Object> filterParams = new ArrayList<>();
        String where = whereClause(spec, meta, formats, filterParams);

        StringBuilder sql = new StringBuilder();
        sql.append("WITH ").append(SqlIdentifiers.quote(DRILL_ALIAS)).append(" AS (")
                .append(sourceSelect(source));
        if (where != null) {
            sql.append(" WHERE ").append(where);
        }
        sql.append(") ");

        // Validate value expressions/aggregations before emitting branches.
        List<String> measureSql = new ArrayList<>();
        for (PivotSpec.Value value : spec.values()) {
            if (value == null) {
                throw new IllegalArgumentException("Value field is missing");
            }
            measureSql.add(aggregateSql(value, meta));
        }
        List<ColumnMeta> rowColumns = new ArrayList<>();
        for (PivotSpec.AxisField field : spec.rows()) {
            rowColumns.add(requireField(meta, field.field(), "row"));
        }
        List<ColumnMeta> colColumns = new ArrayList<>();
        for (PivotSpec.AxisField field : spec.columns()) {
            colColumns.add(requireField(meta, field.field(), "column"));
        }

        boolean firstBranch = true;
        for (int rd = 0; rd <= rowCount; rd++) {
            for (int cd = 0; cd <= colCount; cd++) {
                if (!firstBranch) {
                    sql.append(" UNION ALL ");
                }
                firstBranch = false;
                sql.append("SELECT ");
                List<String> select = new ArrayList<>();
                List<String> group = new ArrayList<>();
                for (int i = 0; i < rowCount; i++) {
                    ColumnMeta column = rowColumns.get(i);
                    if (i < rd) {
                        select.add("s." + col(column.name()) + " AS " + col("r" + i));
                        group.add("s." + col(column.name()));
                    } else {
                        select.add(nullCast(column) + " AS " + col("r" + i));
                    }
                }
                for (int i = 0; i < colCount; i++) {
                    ColumnMeta column = colColumns.get(i);
                    if (i < cd) {
                        select.add("s." + col(column.name()) + " AS " + col("c" + i));
                        group.add("s." + col(column.name()));
                    } else {
                        select.add(nullCast(column) + " AS " + col("c" + i));
                    }
                }
                select.add(rd + " AS " + col("__rd"));
                select.add(cd + " AS " + col("__cd"));
                for (int v = 0; v < valueCount; v++) {
                    select.add(measureSql.get(v) + " AS " + col("m" + v));
                }
                sql.append(String.join(", ", select));
                sql.append(" FROM ").append(SqlIdentifiers.quote(DRILL_ALIAS)).append(" s");
                if (!group.isEmpty()) {
                    sql.append(" GROUP BY ").append(String.join(", ", group));
                }
            }
        }
        return new BuiltSql(sql.toString(), filterParams);
    }

    /** Validates that the generated pivot SQL compiles on H2 (does not execute it). */
    public static void validateOnConnection(Connection connection, ResolvedSource source, PivotSpec spec,
                                            DisplayFormats formats) throws SQLException {
        BuiltSql built = build(source, spec, formats);
        try (PreparedStatement ps = connection.prepareStatement(built.sql())) {
            // Preparing compiles and type-checks the full UNION statement without running it.
        }
    }

    public static BuiltSql drillSql(ResolvedSource source, PivotSpec spec, DisplayFormats formats,
                                    PivotScope rowScope, PivotScope colScope) {
        TableMeta meta = source.meta();
        List<Object> params = new ArrayList<>();
        String where = whereClause(spec, meta, formats, params);
        List<String> terms = new ArrayList<>();
        if (where != null) {
            terms.add(where);
        }
        appendScope(terms, params, meta, spec.rows(), rowScope);
        appendScope(terms, params, meta, spec.columns(), colScope);
        StringBuilder sql = new StringBuilder("SELECT s.* FROM (")
                .append(source.usesView()
                        ? source.viewSql() + "\n"
                        : SqlIdentifiers.qualified(source.table().schema(), source.table().name()))
                .append(") s");
        if (!terms.isEmpty()) {
            sql.append(" WHERE ").append(String.join(" AND ", terms));
        }
        return new BuiltSql(sql.toString(), params);
    }

    private static void appendScope(List<String> terms, List<Object> params, TableMeta meta,
                                    List<PivotSpec.AxisField> axis, PivotScope scope) {
        int depth = Math.min(scope.depth(), Math.min(axis.size(), scope.values().size()));
        for (int i = 0; i < depth; i++) {
            ColumnMeta column = requireField(meta, axis.get(i).field(), "pivot");
            Object value = scope.values().get(i);
            String ref = "s." + col(column.name());
            if (value == null) {
                terms.add(ref + " IS NULL");
            } else {
                terms.add(ref + " = ?");
                params.add(value);
            }
        }
    }

    private static String aggregateSql(PivotSpec.Value value, TableMeta meta) {
        PivotSpec.Aggregation agg = value.aggregation();
        if (agg == null) {
            throw new IllegalArgumentException("Value \"" + value.effectiveCaption() + "\" has no aggregation");
        }
        if (agg == PivotSpec.Aggregation.COUNT_ROWS) {
            return "COUNT(*)";
        }
        String expr = valueExpression(value, meta, "s");
        String function = switch (agg) {
            case COUNT -> "COUNT";
            case COUNT_DISTINCT -> "COUNT(DISTINCT ";
            case SUM -> "SUM";
            case AVG -> "AVG";
            case MIN -> "MIN";
            case MAX -> "MAX";
            case STDDEV_POP -> "STDDEV_POP";
            case STDDEV_SAMP -> "STDDEV_SAMP";
            case VAR_POP -> "VAR_POP";
            case VAR_SAMP -> "VAR_SAMP";
            case MEDIAN -> "MEDIAN";
            case PERCENTILE_CONT, PERCENTILE_DISC -> null;
            case COUNT_ROWS -> throw new IllegalStateException();
        };
        if (agg == PivotSpec.Aggregation.PERCENTILE_CONT || agg == PivotSpec.Aggregation.PERCENTILE_DISC) {
            Double percentile = value.percentile();
            if (percentile == null || percentile.isNaN() || percentile < 0 || percentile > 100) {
                throw new IllegalArgumentException("Percentile must be between 0 and 100 for \""
                        + value.effectiveCaption() + "\"");
            }
            String fraction = BigDecimal.valueOf(percentile).movePointLeft(2).stripTrailingZeros()
                    .toPlainString();
            if (fraction.isEmpty()) {
                fraction = "0";
            }
            String name = agg == PivotSpec.Aggregation.PERCENTILE_CONT ? "PERCENTILE_CONT" : "PERCENTILE_DISC";
            return name + "(" + fraction + ") WITHIN GROUP (ORDER BY " + expr + ")";
        }
        if (agg == PivotSpec.Aggregation.COUNT_DISTINCT) {
            return "COUNT(DISTINCT " + expr + ")";
        }
        return function + "(" + expr + ")";
    }

    private static String valueExpression(PivotSpec.Value value, TableMeta meta, String alias) {
        if (!value.expression().isBlank()) {
            return PivotExpression.parse(value.expression()).toSql(alias);
        }
        if (value.column().isBlank()) {
            throw new IllegalArgumentException("Value \"" + value.effectiveCaption()
                    + "\" needs a source column or expression");
        }
        ColumnMeta column = findColumn(meta, value.column());
        if (column == null) {
            throw new IllegalArgumentException("Value \"" + value.effectiveCaption()
                    + "\" references unknown column \"" + value.column() + "\"");
        }
        return alias == null ? col(column.name()) : alias + "." + col(column.name());
    }

    static String whereClause(PivotSpec spec, TableMeta meta, DisplayFormats formats,
                              List<Object> params) {
        List<String> parts = new ArrayList<>();
        for (ColumnMeta column : meta.columns()) {
            PivotSpec.FieldFilter filter = spec.fieldFilters().get(column.name());
            if (filter == null || !filter.isActive()) {
                continue;
            }
            String ref = "s." + col(column.name());
            String predicate = fieldPredicate(column, filter, ref, formats, params);
            if (predicate != null) {
                parts.add(predicate);
            }
        }
        return parts.isEmpty() ? null : String.join(" AND ", parts);
    }

    private static String fieldPredicate(ColumnMeta column, PivotSpec.FieldFilter filter, String ref,
                                         DisplayFormats formats, List<Object> params) {
        List<String> terms = new ArrayList<>();
        if (filter.selectionActive()) {
            List<Object> selected = new ArrayList<>();
            Set<String> unique = new LinkedHashSet<>();
            for (String canonical : filter.selectedValues()) {
                if (unique.add(canonical)) {
                    selected.add(PivotValueCodec.decodeCanonical(canonical, column));
                }
            }
            int chunk = Math.max(1, GridTuning.IN_CLAUSE_CHUNK_SIZE);
            if (!filter.exclude()) {
                List<String> selectionTerms = new ArrayList<>();
                for (int start = 0; start < selected.size(); start += chunk) {
                    int end = Math.min(selected.size(), start + chunk);
                    List<String> placeholders = new ArrayList<>();
                    for (int i = start; i < end; i++) {
                        placeholders.add("?");
                        params.add(selected.get(i));
                    }
                    selectionTerms.add(ref + " IN (" + String.join(", ", placeholders) + ")");
                }
                if (filter.includeNull()) {
                    selectionTerms.add(ref + " IS NULL");
                }
                if (selectionTerms.isEmpty()) {
                    terms.add("FALSE");
                } else {
                    terms.add(selectionTerms.size() == 1 ? selectionTerms.get(0)
                            : "(" + String.join(" OR ", selectionTerms) + ")");
                }
            } else if (!selected.isEmpty()) {
                // Excluding a set keeps values not in the set (and keeps NULL unless it is excluded).
                List<String> notInChunks = new ArrayList<>();
                for (int start = 0; start < selected.size(); start += chunk) {
                    int end = Math.min(selected.size(), start + chunk);
                    List<String> placeholders = new ArrayList<>();
                    for (int i = start; i < end; i++) {
                        placeholders.add("?");
                        params.add(selected.get(i));
                    }
                    notInChunks.add(ref + " NOT IN (" + String.join(", ", placeholders) + ")");
                }
                String notIn = notInChunks.size() == 1 ? notInChunks.get(0)
                        : "(" + String.join(" AND ", notInChunks) + ")";
                // NOT IN is NULL for NULL members; keep NULL unless it is explicitly excluded.
                terms.add("(" + notIn + (filter.includeNull() ? "" : " OR " + ref + " IS NULL") + ")");
            } else if (filter.includeNull()) {
                terms.add(ref + " IS NOT NULL");
            } else {
                terms.add("TRUE");
            }
        }
        if (filter.condition() != null) {
            terms.add(conditionPredicate(column, filter.condition(), ref, formats, params));
        }
        if (terms.isEmpty()) {
            return null;
        }
        return terms.size() == 1 ? terms.get(0) : "(" + String.join(" AND ", terms) + ")";
    }

    private static String conditionPredicate(ColumnMeta column, PivotSpec.Condition condition, String ref,
                                             DisplayFormats formats, List<Object> params) {
        if (condition.operator() == null) {
            throw new IllegalArgumentException("Filter condition has no operator for column \"" + column.name() + "\"");
        }
        if (condition.operator() == net.weichware.jtable.model.StyleOperator.IS_NULL) {
            return ref + " IS NULL";
        }
        Object first = PivotValueCodec.parseLiteral(condition.literal1(), column, formats);
        switch (condition.operator()) {
            case EQ, NE, GT, GE, LT, LE -> {
                String op = switch (condition.operator()) {
                    case EQ -> "=";
                    case NE -> "<>";
                    case GT -> ">";
                    case GE -> ">=";
                    case LT -> "<";
                    case LE -> "<=";
                    default -> throw new IllegalStateException();
                };
                params.add(first);
                return ref + " " + op + " ?";
            }
            case BETWEEN -> {
                Object second = PivotValueCodec.parseLiteral(condition.literal2(), column, formats);
                params.add(first);
                params.add(second);
                return ref + " BETWEEN ? AND ?";
            }
            case CONTAINS, STARTS_WITH -> {
                if (column.category() != DataCategory.TEXT) {
                    throw new IllegalArgumentException(condition.operator() + " is only supported for text columns");
                }
                String literal = String.valueOf(first).toLowerCase(Locale.ROOT);
                String pattern = (condition.operator() == net.weichware.jtable.model.StyleOperator.CONTAINS
                        ? "%" : "") + SqlQueryBuilder.escapeLike(literal) + "%";
                params.add(pattern);
                return "LOWER(" + ref + ") LIKE ? ESCAPE '\\'";
            }
            case IS_NULL -> {
                return ref + " IS NULL";
            }
        }
        throw new IllegalArgumentException("Unsupported filter operator: " + condition.operator());
    }

    private static ColumnMeta findColumn(TableMeta meta, String name) {
        if (meta == null || name == null) {
            return null;
        }
        ColumnMeta exact = meta.column(name);
        if (exact != null) {
            return exact;
        }
        for (ColumnMeta column : meta.columns()) {
            if (column.name().equalsIgnoreCase(name)) {
                return column;
            }
        }
        return null;
    }

    private static ColumnMeta requireField(TableMeta meta, String field, String axis) {
        if (field == null || field.isBlank()) {
            throw new IllegalArgumentException("A " + axis + " field is missing");
        }
        ColumnMeta column = meta.column(field);
        if (column == null) {
            throw new IllegalArgumentException("Unknown " + axis + " field \"" + field + "\"");
        }
        return column;
    }

    private static String nullCast(ColumnMeta column) {
        String type = column.typeName() == null || column.typeName().isBlank()
                ? "VARCHAR" : column.typeName().trim();
        return "CAST(NULL AS " + type + ")";
    }

    private static String col(String name) {
        return SqlIdentifiers.quote(name);
    }
}
