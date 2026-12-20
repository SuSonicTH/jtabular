package net.weichware.jtable.views;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.StyleOperator;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.model.TypeConverter;
import net.weichware.jtable.storage.SqlIdentifiers;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Validation, H2 literal rendering and SQL generation for the visual view builder.
 * Generated SQL uses quoted identifiers and validated H2 literals; values are never
 * interpolated without type validation and escaping.
 */
public final class ViewBuilderSql {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private ViewBuilderSql() {
    }

    public static ViewBuilderSpec defaultSpec(TableRef base, TableMeta baseMeta) {
        List<ViewBuilderSpec.Column> columns = new ArrayList<>();
        if (baseMeta != null) {
            for (ColumnMeta column : baseMeta.columns()) {
                columns.add(new ViewBuilderSpec.Column("t1", column.name(), column.name()));
            }
        }
        return new ViewBuilderSpec("t1", List.of(), columns, List.of());
    }

    public static String toJson(ViewBuilderSpec spec) {
        try {
            return MAPPER.writeValueAsString(spec);
        } catch (Exception e) {
            throw new IllegalArgumentException("Could not serialize builder specification: " + e.getMessage(), e);
        }
    }

    public static ViewBuilderSpec fromJson(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("Builder metadata is missing");
        }
        try {
            ViewBuilderSpec spec = MAPPER.readValue(json, ViewBuilderSpec.class);
            if (spec == null) {
                throw new IllegalArgumentException("Builder metadata is empty");
            }
            return spec;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid builder metadata: " + messageOf(e), e);
        }
    }

    public static String effectiveBaseAlias(ViewBuilderSpec spec) {
        if (spec == null || spec.baseAlias() == null || spec.baseAlias().trim().isEmpty()) {
            return "t1";
        }
        return spec.baseAlias().trim();
    }

    public static String effectiveJoinAlias(ViewBuilderSpec spec, int index) {
        ViewBuilderSpec.Join join = spec.joins().get(index);
        if (join == null || join.alias() == null || join.alias().trim().isEmpty()) {
            return "t" + (index + 2);
        }
        return join.alias().trim();
    }

    public static List<String> aliases(ViewBuilderSpec spec) {
        List<String> aliases = new ArrayList<>();
        aliases.add(effectiveBaseAlias(spec));
        if (spec != null) {
            for (int i = 0; i < spec.joins().size(); i++) {
                aliases.add(effectiveJoinAlias(spec, i));
            }
        }
        return aliases;
    }

    public static String uniqueJoinAlias(ViewBuilderSpec spec) {
        Set<String> used = new HashSet<>(aliases(spec));
        int n = spec == null ? 1 : spec.joins().size() + 2;
        while (used.contains("t" + n)) {
            n++;
        }
        return "t" + n;
    }

    public static String uniqueOutputAlias(ViewBuilderSpec spec, String baseAlias) {
        Set<String> used = new HashSet<>();
        if (spec != null) {
            for (ViewBuilderSpec.Column column : spec.columns()) {
                if (column != null && column.outputAlias() != null) {
                    used.add(column.outputAlias());
                }
            }
        }
        String base = baseAlias == null || baseAlias.isBlank() ? "column" : baseAlias;
        if (!used.contains(base)) {
            return base;
        }
        int suffix = 2;
        while (used.contains(base + "_" + suffix)) {
            suffix++;
        }
        return base + "_" + suffix;
    }

    public static List<String> validate(TableRef base, ViewBuilderSpec spec) {
        List<String> errors = new ArrayList<>();
        if (base == null) {
            errors.add("Base table is required");
        }
        if (spec == null) {
            errors.add("Builder specification is required");
            return errors;
        }
        String baseAlias = effectiveBaseAlias(spec);
        Set<String> usedAliases = new LinkedHashSet<>();
        if (!addAlias(usedAliases, baseAlias, "Base table", errors)) {
            // keep validating other parts
        }
        // Validate joins and track aliases available up to each join.
        Set<String> availableForJoin = new LinkedHashSet<>();
        availableForJoin.add(baseAlias);
        for (int i = 0; i < spec.joins().size(); i++) {
            ViewBuilderSpec.Join join = spec.joins().get(i);
            String joinLabel = "Join " + (i + 1);
            if (join == null) {
                errors.add(joinLabel + ": join definition is missing");
                continue;
            }
            Set<String> priorAliases = new LinkedHashSet<>(availableForJoin);
            String alias = effectiveJoinAlias(spec, i);
            addAlias(usedAliases, alias, joinLabel, errors);
            if (join.type() == null) {
                errors.add(joinLabel + ": join type is required");
            }
            if (join.table() == null || join.table().isBlank()) {
                errors.add(joinLabel + ": joined table is required");
            }
            List<ViewBuilderSpec.Condition> conditions = join.conditions();
            if (join.type() == ViewBuilderSpec.JoinType.CROSS) {
                if (!conditions.isEmpty()) {
                    errors.add(joinLabel + ": CROSS join must not have conditions");
                }
            } else if (join.type() != null && conditions.isEmpty()) {
                errors.add(joinLabel + ": " + join.type().name() + " join requires at least one condition");
            }
            if (join.type() == ViewBuilderSpec.JoinType.FULL && !conditions.isEmpty()) {
                boolean crosses = false;
                for (ViewBuilderSpec.Condition condition : conditions) {
                    if (condition == null) {
                        continue;
                    }
                    String left = condition.leftAlias() == null ? "" : condition.leftAlias().trim();
                    String right = condition.rightAlias() == null ? "" : condition.rightAlias().trim();
                    if ((priorAliases.contains(left) && right.equals(alias))
                            || (priorAliases.contains(right) && left.equals(alias))) {
                        crosses = true;
                        break;
                    }
                }
                if (!crosses) {
                    errors.add(joinLabel + ": FULL join requires an equality condition between the joined "
                            + "table and a previous table");
                }
            }
            availableForJoin.add(alias);
            for (int c = 0; c < conditions.size(); c++) {
                ViewBuilderSpec.Condition condition = conditions.get(c);
                String conditionLabel = joinLabel + " condition " + (c + 1);
                if (condition == null) {
                    errors.add(conditionLabel + ": condition is missing");
                    continue;
                }
                validateAliasColumn(condition.leftAlias(), condition.leftColumn(), conditionLabel + " left",
                        availableForJoin, errors);
                validateAliasColumn(condition.rightAlias(), condition.rightColumn(), conditionLabel + " right",
                        availableForJoin, errors);
            }
        }
        // Output columns.
        if (spec.columns().isEmpty()) {
            errors.add("Select at least one output column");
        }
        Set<String> outputAliases = new HashSet<>();
        for (int i = 0; i < spec.columns().size(); i++) {
            ViewBuilderSpec.Column column = spec.columns().get(i);
            String label = "Column " + (i + 1);
            if (column == null) {
                errors.add(label + ": column is missing");
                continue;
            }
            validateAliasColumn(column.alias(), column.column(), label, usedAliases, errors);
            String output = column.outputAlias() == null ? "" : column.outputAlias().trim();
            if (output.isEmpty()) {
                errors.add(label + ": output alias is required");
            } else if (!outputAliases.add(output)) {
                errors.add(label + ": duplicate output alias \"" + output + "\"");
            }
        }
        // Base filter conditions.
        for (int i = 0; i < spec.filters().size(); i++) {
            ViewBuilderSpec.Filter filter = spec.filters().get(i);
            String label = "Filter " + (i + 1);
            if (filter == null) {
                errors.add(label + ": filter is missing");
                continue;
            }
            validateAliasColumn(filter.alias(), filter.column(), label, usedAliases, errors);
            StyleOperator operator;
            try {
                operator = StyleOperator.parse(filter.operator());
            } catch (IllegalArgumentException e) {
                errors.add(label + ": " + e.getMessage());
                continue;
            }
            if (!operator.usesLiteral1()) {
                continue;
            }
            if (filter.literal1() == null) {
                errors.add(label + ": value is required for " + operator.name());
                continue;
            }
            if (operator.usesLiteral2() && filter.literal2() == null) {
                errors.add(label + ": second value is required for BETWEEN");
                continue;
            }
            DataCategory category = filter.category() == null ? DataCategory.TEXT : filter.category();
            if (operator == StyleOperator.CONTAINS || operator == StyleOperator.STARTS_WITH) {
                continue;
            }
            try {
                literalSql(category, filter.literal1());
            } catch (IllegalArgumentException e) {
                errors.add(label + ": " + e.getMessage());
            }
            if (operator == StyleOperator.BETWEEN) {
                try {
                    literalSql(category, filter.literal2());
                } catch (IllegalArgumentException e) {
                    errors.add(label + ": " + e.getMessage());
                }
            }
        }
        return errors;
    }

    private static boolean addAlias(Set<String> used, String alias, String label, List<String> errors) {
        if (alias == null || alias.isBlank()) {
            errors.add(label + ": alias is required");
            return false;
        }
        if (!used.add(alias)) {
            errors.add(label + ": duplicate alias \"" + alias + "\"");
            return false;
        }
        return true;
    }

    private static void validateAliasColumn(String alias, String column, String label,
                                            Set<String> availableAliases, List<String> errors) {
        String effectiveAlias = alias == null ? "" : alias.trim();
        if (effectiveAlias.isEmpty()) {
            errors.add(label + ": table alias is required");
        } else if (!availableAliases.contains(effectiveAlias)) {
            errors.add(label + ": unknown table alias \"" + effectiveAlias + "\"");
        }
        if (column == null || column.isBlank()) {
            errors.add(label + ": column is required");
        }
    }

    public static String generateSql(TableRef base, ViewBuilderSpec spec) {
        List<String> errors = validate(base, spec);
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException(String.join("\n", errors));
        }
        boolean hasFullJoin = spec.joins().stream().anyMatch(j -> j != null
                && j.type() == ViewBuilderSpec.JoinType.FULL);
        if (hasFullJoin) {
            return generateSqlWithFullJoins(base, spec);
        }
        String baseAlias = effectiveBaseAlias(spec);
        StringBuilder sql = new StringBuilder("SELECT ");
        for (int i = 0; i < spec.columns().size(); i++) {
            ViewBuilderSpec.Column column = spec.columns().get(i);
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(columnRef(column.alias(), column.column()))
                    .append(" AS ").append(SqlIdentifiers.quote(column.outputAlias().trim()));
        }
        sql.append(" FROM ").append(tableRef(base)).append(' ').append(SqlIdentifiers.quote(baseAlias));
        for (int i = 0; i < spec.joins().size(); i++) {
            ViewBuilderSpec.Join join = spec.joins().get(i);
            String alias = effectiveJoinAlias(spec, i);
            String schema = join.schema() == null || join.schema().isBlank() ? "PUBLIC" : join.schema();
            sql.append(' ').append(join.type().name()).append(" JOIN ")
                    .append(SqlIdentifiers.qualified(schema, join.table()))
                    .append(' ').append(SqlIdentifiers.quote(alias));
            if (join.type() != ViewBuilderSpec.JoinType.CROSS) {
                sql.append(" ON ");
                for (int c = 0; c < join.conditions().size(); c++) {
                    ViewBuilderSpec.Condition condition = join.conditions().get(c);
                    if (c > 0) {
                        sql.append(" AND ");
                    }
                    sql.append(columnRef(condition.leftAlias(), condition.leftColumn()))
                            .append(" = ")
                            .append(columnRef(condition.rightAlias(), condition.rightColumn()));
                }
            }
        }
        if (!spec.filters().isEmpty()) {
            sql.append(" WHERE ");
            for (int i = 0; i < spec.filters().size(); i++) {
                if (i > 0) {
                    sql.append(" AND ");
                }
                sql.append(filterSql(spec.filters().get(i)));
            }
        }
        return sql.toString();
    }

    public static String filterSql(ViewBuilderSpec.Filter filter) {
        return filterSqlWithRefs(filter, (alias, column) -> columnRef(alias, column));
    }

    private interface ColumnRefResolver {
        String resolve(String alias, String column);
    }

    private static String filterSqlWithRefs(ViewBuilderSpec.Filter filter, ColumnRefResolver resolver) {
        StyleOperator operator = StyleOperator.parse(filter.operator());
        String ref = resolver.resolve(filter.alias(), filter.column());
        if (operator == StyleOperator.IS_NULL) {
            return ref + " IS NULL";
        }
        DataCategory category = filter.category() == null ? DataCategory.TEXT : filter.category();
        if (operator == StyleOperator.CONTAINS || operator == StyleOperator.STARTS_WITH) {
            String literal = filter.literal1() == null ? "" : filter.literal1();
            String escaped = escapeLike(literal);
            String pattern = operator == StyleOperator.CONTAINS ? "%" + escaped + "%" : escaped + "%";
            return "CAST(" + ref + " AS VARCHAR) LIKE " + stringLiteral(pattern) + " ESCAPE '\\'";
        }
        String literal1 = literalSql(category, filter.literal1());
        if (operator == StyleOperator.BETWEEN) {
            String literal2 = literalSql(category, filter.literal2());
            return ref + " BETWEEN " + literal1 + " AND " + literal2;
        }
        String sqlOperator = switch (operator) {
            case EQ -> "=";
            case NE -> "<>";
            case GT -> ">";
            case GE -> ">=";
            case LT -> "<";
            case LE -> "<=";
            default -> throw new IllegalArgumentException("Unsupported filter operator: " + operator);
        };
        return ref + " " + sqlOperator + " " + literal1;
    }

    private record InternalColumn(String alias, String column, String internalName) {
    }

    /**
     * H2 does not support FULL OUTER JOIN syntax; emulate each FULL join as the disjoint union
     * of a LEFT JOIN branch and an unmatched-RIGHT JOIN branch over the already-built relation.
     * The derived relation exposes stable internal column names jointly for all branches.
     */
    private static String generateSqlWithFullJoins(TableRef base, ViewBuilderSpec spec) {
        List<String> aliases = aliases(spec);
        Map<String, InternalColumn> columnsByKey = new LinkedHashMap<>();
        Map<String, List<InternalColumn>> columnsByAlias = new LinkedHashMap<>();
        for (String alias : aliases) {
            columnsByAlias.put(alias, new ArrayList<>());
        }
        // Collect every referenced alias.column deterministically.
        java.util.function.BiConsumer<String, String> register = (aliasRaw, column) -> {
            String alias = aliasRaw == null ? "" : aliasRaw.trim();
            String key = alias + "\u0001" + column;
            if (columnsByKey.containsKey(key)) {
                return;
            }
            InternalColumn internal = new InternalColumn(alias, column, "__jc" + columnsByKey.size());
            columnsByKey.put(key, internal);
            columnsByAlias.computeIfAbsent(alias, k -> new ArrayList<>()).add(internal);
        };
        for (ViewBuilderSpec.Column column : spec.columns()) {
            register.accept(column.alias(), column.column());
        }
        for (ViewBuilderSpec.Join join : spec.joins()) {
            for (ViewBuilderSpec.Condition condition : join.conditions()) {
                register.accept(condition.leftAlias(), condition.leftColumn());
                register.accept(condition.rightAlias(), condition.rightColumn());
            }
        }
        for (ViewBuilderSpec.Filter filter : spec.filters()) {
            register.accept(filter.alias(), filter.column());
        }
        java.util.function.BiFunction<String, String, String> internalName = (aliasRaw, column) -> {
            String alias = aliasRaw == null ? "" : aliasRaw.trim();
            InternalColumn internal = columnsByKey.get(alias + "\u0001" + column);
            if (internal == null) {
                throw new IllegalArgumentException("Unknown column \"" + column + "\" for alias \"" + alias + "\"");
            }
            return internal.internalName();
        };

        String baseAlias = effectiveBaseAlias(spec);
        StringBuilder baseSql = new StringBuilder("SELECT ");
        List<InternalColumn> baseColumns = columnsByAlias.getOrDefault(baseAlias, List.of());
        for (int i = 0; i < baseColumns.size(); i++) {
            InternalColumn column = baseColumns.get(i);
            baseSql.append(columnRef(baseAlias, column.column())).append(" AS ")
                    .append(SqlIdentifiers.quote(column.internalName())).append(", ");
        }
        baseSql.append("1 AS \"__present\" FROM ").append(tableRef(base)).append(' ')
                .append(SqlIdentifiers.quote(baseAlias));
        String prevSql = baseSql.toString();
        Set<String> processedAliases = new LinkedHashSet<>();
        processedAliases.add(baseAlias);

        for (int i = 0; i < spec.joins().size(); i++) {
            ViewBuilderSpec.Join join = spec.joins().get(i);
            String alias = effectiveJoinAlias(spec, i);
            String schema = join.schema() == null || join.schema().isBlank() ? "PUBLIC" : join.schema();
            String tableSql = SqlIdentifiers.qualified(schema, join.table()) + " b";
            List<InternalColumn> prevColumns = new ArrayList<>();
            for (String processed : processedAliases) {
                prevColumns.addAll(columnsByAlias.getOrDefault(processed, List.of()));
            }
            List<InternalColumn> newColumns = columnsByAlias.getOrDefault(alias, List.of());
            String onClause = "";
            if (join.type() != ViewBuilderSpec.JoinType.CROSS) {
                StringBuilder on = new StringBuilder(" ON ");
                for (int c = 0; c < join.conditions().size(); c++) {
                    ViewBuilderSpec.Condition condition = join.conditions().get(c);
                    if (c > 0) {
                        on.append(" AND ");
                    }
                    on.append(joinConditionRef(condition.leftAlias(), condition.leftColumn(), alias, internalName))
                            .append(" = ")
                            .append(joinConditionRef(condition.rightAlias(), condition.rightColumn(), alias,
                                    internalName));
                }
                onClause = on.toString();
            }
            String joinSql = switch (join.type()) {
                case INNER -> " INNER JOIN " + tableSql + onClause;
                case LEFT -> " LEFT JOIN " + tableSql + onClause;
                case RIGHT -> " RIGHT JOIN " + tableSql + onClause;
                case CROSS -> " CROSS JOIN " + tableSql;
                case FULL -> null;
            };
            if (join.type() == ViewBuilderSpec.JoinType.FULL) {
                String leftPrefix = "SELECT ";
                StringBuilder leftProjection = new StringBuilder();
                for (InternalColumn column : prevColumns) {
                    leftProjection.append("p.").append(SqlIdentifiers.quote(column.internalName()))
                            .append(" AS ").append(SqlIdentifiers.quote(column.internalName())).append(", ");
                }
                for (InternalColumn column : newColumns) {
                    leftProjection.append("b.").append(SqlIdentifiers.quote(column.column()))
                            .append(" AS ").append(SqlIdentifiers.quote(column.internalName())).append(", ");
                }
                leftProjection.append("1 AS \"__present\"");
                String branchLeft = leftPrefix + leftProjection + " FROM (" + prevSql + ") p LEFT JOIN "
                        + tableSql + onClause;
                StringBuilder rightProjection = new StringBuilder();
                for (InternalColumn column : prevColumns) {
                    rightProjection.append("NULL AS ").append(SqlIdentifiers.quote(column.internalName()))
                            .append(", ");
                }
                for (InternalColumn column : newColumns) {
                    rightProjection.append("b.").append(SqlIdentifiers.quote(column.column()))
                            .append(" AS ").append(SqlIdentifiers.quote(column.internalName())).append(", ");
                }
                rightProjection.append("1 AS \"__present\"");
                String branchRight = "SELECT " + rightProjection + " FROM (" + prevSql
                        + ") p RIGHT JOIN " + tableSql + onClause + " WHERE p.\"__present\" IS NULL";
                prevSql = branchLeft + " UNION ALL " + branchRight;
            } else {
                StringBuilder projection = new StringBuilder();
                for (InternalColumn column : prevColumns) {
                    projection.append("p.").append(SqlIdentifiers.quote(column.internalName()))
                            .append(" AS ").append(SqlIdentifiers.quote(column.internalName())).append(", ");
                }
                for (InternalColumn column : newColumns) {
                    projection.append("b.").append(SqlIdentifiers.quote(column.column()))
                            .append(" AS ").append(SqlIdentifiers.quote(column.internalName())).append(", ");
                }
                projection.append("1 AS \"__present\"");
                prevSql = "SELECT " + projection + " FROM (" + prevSql + ") p" + joinSql;
            }
            processedAliases.add(alias);
        }

        StringBuilder sql = new StringBuilder("SELECT ");
        for (int i = 0; i < spec.columns().size(); i++) {
            ViewBuilderSpec.Column column = spec.columns().get(i);
            if (i > 0) {
                sql.append(", ");
            }
            sql.append("rel.").append(SqlIdentifiers.quote(internalName.apply(column.alias(), column.column())))
                    .append(" AS ").append(SqlIdentifiers.quote(column.outputAlias().trim()));
        }
        sql.append(" FROM (").append(prevSql).append(") rel");
        if (!spec.filters().isEmpty()) {
            sql.append(" WHERE ");
            for (int i = 0; i < spec.filters().size(); i++) {
                if (i > 0) {
                    sql.append(" AND ");
                }
                sql.append(filterSqlWithRefs(spec.filters().get(i),
                        (alias, column) -> "rel." + SqlIdentifiers.quote(internalName.apply(alias, column))));
            }
        }
        return sql.toString();
    }

    private static String joinConditionRef(String aliasRaw, String column, String newAlias,
                                            java.util.function.BiFunction<String, String, String> internalName) {
        String alias = aliasRaw == null ? "" : aliasRaw.trim();
        if (alias.equals(newAlias)) {
            return "b." + SqlIdentifiers.quote(column);
        }
        return "p." + SqlIdentifiers.quote(internalName.apply(alias, column));
    }

    /** Renders a validated typed literal using H2 SQL literal syntax. */
    public static String literalSql(DataCategory category, String text) {
        if (category == null) {
            category = DataCategory.TEXT;
        }
        if (text == null) {
            throw new IllegalArgumentException("Literal value is required");
        }
        String trimmed = text.trim();
        DisplayFormats formats = DisplayFormats.defaults();
        try {
            return switch (category) {
                case TEXT -> stringLiteral(text);
                case INTEGER -> {
                    BigDecimal decimal = new BigDecimal(trimmed);
                    yield decimal.stripTrailingZeros().longValueExact() + "";
                }
                case DECIMAL -> {
                    if (trimmed.isEmpty()) {
                        throw new NumberFormatException("empty number");
                    }
                    yield new BigDecimal(trimmed).toPlainString();
                }
                case FLOAT -> {
                    Double value = TypeConverter.parseDouble(trimmed, formats);
                    if (value == null || value.isNaN() || value.isInfinite()) {
                        throw new IllegalArgumentException("Special floating-point values are not supported in builder filters; use SQL mode");
                    }
                    yield Double.toString(value);
                }
                case BOOLEAN -> TypeConverter.parseBoolean(trimmed) ? "TRUE" : "FALSE";
                case DATE -> "DATE '" + LocalDate.parse(trimmed, DateTimeFormatter.ISO_LOCAL_DATE) + "'";
                case TIME -> "TIME '" + LocalTime.parse(trimmed, DateTimeFormatter.ISO_LOCAL_TIME) + "'";
                case TIMESTAMP -> "TIMESTAMP '" + timestampText(trimmed) + "'";
                case TIMESTAMP_TZ -> "TIMESTAMP WITH TIME ZONE '" + timestampTzText(trimmed) + "'";
                case BINARY, LOB, JSON, OTHER -> throw new IllegalArgumentException(
                        "Filter literals of type " + category + " are not supported in the builder; use SQL mode");
            };
        } catch (IllegalArgumentException e) {
            if (e.getMessage() != null && e.getMessage().contains("not supported in the builder")) {
                throw e;
            }
            throw new IllegalArgumentException("Invalid " + category + " literal \"" + text + "\": "
                    + messageOf(e), e);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid " + category + " literal \"" + text + "\": "
                    + messageOf(e), e);
        }
    }

    private static String timestampText(String input) {
        LocalDateTime value = parseLocalDateTime(input);
        return value.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME).replace('T', ' ');
    }

    private static String timestampTzText(String input) {
        OffsetDateTime value;
        try {
            value = OffsetDateTime.parse(input, DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        } catch (DateTimeParseException e) {
            String converted = input.indexOf(' ') > 0
                    ? input.substring(0, input.indexOf(' ')) + "T" + input.substring(input.indexOf(' ') + 1)
                    : input;
            value = OffsetDateTime.parse(converted, DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        }
        return value.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME).replace('T', ' ');
    }

    private static LocalDateTime parseLocalDateTime(String input) {
        try {
            return LocalDateTime.parse(input, DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        } catch (DateTimeParseException e) {
            int space = input.indexOf(' ');
            if (space > 0) {
                return LocalDateTime.parse(input.substring(0, space) + "T" + input.substring(space + 1),
                        DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            }
            throw e;
        }
    }

    private static String stringLiteral(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static String columnRef(String alias, String column) {
        return SqlIdentifiers.quote(alias.trim()) + "." + SqlIdentifiers.quote(column);
    }

    private static String tableRef(TableRef ref) {
        return SqlIdentifiers.qualified(ref.schema(), ref.name());
    }

    private static String messageOf(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && (current.getMessage() == null || current.getMessage().isBlank())) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }
}
