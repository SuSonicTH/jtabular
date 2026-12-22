package net.weichware.jtable.pivot;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.DisplayFormatValidator;
import net.weichware.jtable.model.StyleOperator;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Structural and H2 compile validation for saved pivot definitions and live drafts. */
public final class PivotValidator {

    public record ValidationResult(boolean valid, String errorMessage, ResolvedSource source) {
        public static ValidationResult invalid(String message) {
            return new ValidationResult(false, message, null);
        }
    }

    private PivotValidator() {
    }

    public static ValidationResult validate(Workspace workspace, PivotDefinition definition) {
        if (definition == null) {
            return ValidationResult.invalid("Pivot definition is required");
        }
        String nameError = PivotDefinition.validateName(definition.name());
        if (nameError != null) {
            return ValidationResult.invalid(nameError);
        }
        if (definition.table() == null) {
            return ValidationResult.invalid("Pivot table is required");
        }
        ResolvedSource source;
        try {
            source = ResolvedSource.resolve(workspace, definition.table(), definition.sourceView());
        } catch (RuntimeException e) {
            return ValidationResult.invalid(messageOf(e));
        }
        DisplayFormats formats;
        try {
            formats = workspace.displayFormats();
        } catch (RuntimeException e) {
            formats = DisplayFormats.defaults();
        }
        String error = validateSpec(definition.spec(), source.meta(), formats);
        if (error != null) {
            return ValidationResult.invalid(error);
        }
        DisplayFormats finalFormats = formats;
        try {
            return workspace.withConnection(connection -> validateSql(connection, source, definition.spec(),
                    finalFormats));
        } catch (RuntimeException e) {
            return ValidationResult.invalid(messageOf(e));
        }
    }

    public static ValidationResult validate(Connection connection, ResolvedSource source, PivotSpec spec,
                                            DisplayFormats formats, Workspace workspace) {
        if (spec != null && spec.version() > PivotSpec.CURRENT_VERSION) {
            return ValidationResult.invalid("Pivot layout was created by a newer jtabular (layout version "
                    + spec.version() + ", supported " + PivotSpec.CURRENT_VERSION + ")");
        }
        String error = validateSpec(spec, source.meta(), formats == null ? DisplayFormats.defaults() : formats);
        if (error != null) {
            return ValidationResult.invalid(error);
        }
        try {
            return validateSql(connection, source, spec, formats == null ? DisplayFormats.defaults() : formats);
        } catch (RuntimeException e) {
            return ValidationResult.invalid(messageOf(e));
        }
    }

    private static ValidationResult validateSql(Connection connection, ResolvedSource source, PivotSpec spec,
                                                DisplayFormats formats) {
        try {
            PivotSqlBuilder.BuiltSql built = PivotSqlBuilder.build(source, spec, formats);
            try (PreparedStatement ps = connection.prepareStatement(built.sql())) {
                // Compile/type-check only; never execute during validation.
            }
            return new ValidationResult(true, null, source);
        } catch (SQLException e) {
            String message = e.getMessage() == null || e.getMessage().isBlank()
                    ? "SQL compilation failed" : e.getMessage();
            return ValidationResult.invalid("Invalid pivot layout: " + message);
        }
    }

    /** Pure structural validation before SQL compilation; returns null when valid. */
    public static String validateSpec(PivotSpec spec, TableMeta meta, DisplayFormats formats) {
        if (spec == null) {
            return "Pivot layout is required";
        }
        if (spec.version() > PivotSpec.CURRENT_VERSION) {
            return "Pivot layout was created by a newer jtabular (layout version " + spec.version()
                    + ", supported " + PivotSpec.CURRENT_VERSION + ")";
        }
        if (meta == null) {
            return "Pivot source metadata is missing";
        }
        List<String> errors = new ArrayList<>();
        if (spec.values().isEmpty()) {
            errors.add("Add at least one value field");
        }
        if (spec.rows().isEmpty() && spec.columns().isEmpty()) {
            errors.add("Add at least one row or column field");
        }
        if (spec.rows().size() > PivotSqlBuilder.MAX_FIELDS_PER_AXIS) {
            errors.add("Too many row fields (maximum " + PivotSqlBuilder.MAX_FIELDS_PER_AXIS + ")");
        }
        if (spec.columns().size() > PivotSqlBuilder.MAX_FIELDS_PER_AXIS) {
            errors.add("Too many column fields (maximum " + PivotSqlBuilder.MAX_FIELDS_PER_AXIS + ")");
        }
        if (spec.rows().size() + spec.columns().size() > PivotSqlBuilder.MAX_AXIS_FIELDS_TOTAL) {
            errors.add("Too many row/column fields in total (maximum "
                    + PivotSqlBuilder.MAX_AXIS_FIELDS_TOTAL + ")");
        }

        Set<String> valueIds = new HashSet<>();
        for (PivotSpec.Value value : spec.values()) {
            if (value == null) {
                errors.add("A value field is missing");
                continue;
            }
            if (value.id().isBlank()) {
                errors.add("Every value field needs an id");
            } else if (!valueIds.add(value.id())) {
                errors.add("Duplicate value field id \"" + value.id() + "\"");
            }
            if (value.caption().length() > 200) {
                errors.add("Value caption is too long (maximum 200 characters)");
            }
            if (value.aggregation() == null) {
                errors.add("Value \"" + value.effectiveCaption() + "\" has no aggregation");
            } else {
                validateValue(value, meta, errors);
            }
            if (!value.numberFormat().isBlank()) {
                DisplayFormatValidator.validate(DataCategory.DECIMAL, value.numberFormat())
                        .ifPresent(message -> errors.add("Value \"" + value.effectiveCaption()
                                + "\": " + message));
            }
        }

        Set<String> placedFields = new HashSet<>();
        validateAxis("Row", spec.rows(), meta, valueIds, placedFields, errors);
        validateAxis("Column", spec.columns(), meta, valueIds, placedFields, errors);

        Set<String> filterFields = new HashSet<>();
        for (String field : spec.filters()) {
            if (field == null || field.isBlank()) {
                errors.add("A filter field is missing");
                continue;
            }
            ColumnMeta column = meta.column(field);
            if (column == null) {
                errors.add("Unknown filter field \"" + field + "\"");
                continue;
            }
            if (!filterFields.add(field)) {
                errors.add("Filter field \"" + field + "\" is listed more than once");
            } else if (!placedFields.add(field)) {
                errors.add("Field \"" + field + "\" can only appear once across Filters, Rows and Columns");
            }
        }
        if (spec.rows().size() + spec.columns().size() > 0) {
            // Field placement uniqueness across axis and filter fields is checked above.
        }

        Set<String> allowedFilterFields = new HashSet<>(filterFields);
        for (PivotSpec.AxisField axis : spec.rows()) {
            if (axis != null) {
                allowedFilterFields.add(axis.field());
            }
        }
        for (PivotSpec.AxisField axis : spec.columns()) {
            if (axis != null) {
                allowedFilterFields.add(axis.field());
            }
        }
        DisplayFormats effectiveFormats = formats == null ? DisplayFormats.defaults() : formats;
        for (var entry : spec.fieldFilters().entrySet()) {
            String key = entry.getKey();
            PivotSpec.FieldFilter filter = entry.getValue();
            if (key == null || filter == null) {
                continue;
            }
            if (!key.equals(filter.field())) {
                errors.add("Filter key \"" + key + "\" does not match its field \""
                        + filter.field() + "\"");
            }
            if (!filter.isActive()) {
                continue;
            }
            ColumnMeta column = meta.column(filter.field());
            if (column == null) {
                errors.add("Unknown filter field \"" + filter.field() + "\"");
                continue;
            }
            if (!allowedFilterFields.contains(filter.field())) {
                errors.add("Filter field \"" + filter.field()
                        + "\" must be placed in Filters, Rows or Columns");
            }
            if (filter.selectionActive()) {
                for (String canonical : filter.selectedValues()) {
                    if (canonical == null) {
                        errors.add("Filter for \"" + filter.field() + "\" contains an empty selection");
                        break;
                    }
                    try {
                        PivotValueCodec.decodeCanonical(canonical, column);
                    } catch (IllegalArgumentException e) {
                        errors.add("Filter for \"" + filter.field() + "\": " + e.getMessage());
                        break;
                    }
                }
            }
            if (filter.condition() != null) {
                validateCondition(column, filter.condition(), effectiveFormats, errors);
            }
        }

        // Validate base fields for display modes that need one.
        for (PivotSpec.Value value : spec.values()) {
            if (value == null || value.aggregation() == null) {
                continue;
            }
            PivotSpec.DisplayMode mode = value.displayMode();
            if (mode == PivotSpec.DisplayMode.PERCENT_PARENT_TOTAL) {
                boolean inRows = containsField(spec.rows(), value.baseField());
                boolean inCols = containsField(spec.columns(), value.baseField());
                if (value.baseField().isBlank() || (!inRows && !inCols)) {
                    errors.add("Value \"" + value.effectiveCaption()
                            + "\" needs a base row or column field for Percent of Parent Total");
                }
            } else if (mode == PivotSpec.DisplayMode.RUNNING_COLUMNS) {
                if (value.baseField().isBlank() || !containsField(spec.columns(), value.baseField())) {
                    errors.add("Value \"" + value.effectiveCaption()
                            + "\" needs a base column field for Running Total Across Columns");
                }
            } else if (mode == PivotSpec.DisplayMode.RUNNING_ROWS) {
                if (value.baseField().isBlank() || !containsField(spec.rows(), value.baseField())) {
                    errors.add("Value \"" + value.effectiveCaption()
                            + "\" needs a base row field for Running Total Down Rows");
                }
            }
        }
        return errors.isEmpty() ? null : String.join("; ", errors);
    }

    private static void validateAxis(String label, List<PivotSpec.AxisField> axis, TableMeta meta,
                                     Set<String> valueIds, Set<String> placedFields, List<String> errors) {
        Set<String> seen = new HashSet<>();
        for (PivotSpec.AxisField field : axis) {
            if (field == null) {
                errors.add("A " + label.toLowerCase() + " field is missing");
                continue;
            }
            if (field.field().isBlank()) {
                errors.add(label + " field name is required");
                continue;
            }
            ColumnMeta column = meta.column(field.field());
            if (column == null) {
                errors.add("Unknown " + label.toLowerCase() + " field \"" + field.field() + "\"");
            }
            if (!seen.add(field.field())) {
                errors.add(label + " field \"" + field.field() + "\" is listed more than once");
            } else if (!placedFields.add(field.field())) {
                errors.add("Field \"" + field.field()
                        + "\" can only appear once across Filters, Rows and Columns");
            }
            if (field.measureSort() != null) {
                if (field.measureSort().valueId().isBlank()
                        || !valueIds.contains(field.measureSort().valueId())) {
                    errors.add(label + " field \"" + field.field()
                            + "\" sorts by an unknown value field");
                }
            }
        }
    }

    private static void validateValue(PivotSpec.Value value, TableMeta meta, List<String> errors) {
        PivotSpec.Aggregation aggregation = value.aggregation();
        if (aggregation == PivotSpec.Aggregation.COUNT_ROWS) {
            // No source expression is required for row counts; any stale column reference is ignored.
            if (value.displayMode() != null && value.displayMode().numericOnly()
                    && !resultCategory(value, meta).isNumeric()) {
                errors.add("Value \"" + value.effectiveCaption() + "\": "
                        + value.displayMode().displayName() + " requires a numeric value");
            }
            return;
        }
        DataCategory outputCategory = resultCategory(value, meta);
        if (!value.expression().isBlank()) {
            PivotExpression expression;
            try {
                expression = PivotExpression.parse(value.expression());
            } catch (IllegalArgumentException e) {
                errors.add("Value \"" + value.effectiveCaption() + "\": Expression error: "
                        + e.getMessage());
                return;
            }
            for (String columnName : expression.columns()) {
                if (findColumn(meta, columnName) == null) {
                    errors.add("Value \"" + value.effectiveCaption()
                            + "\" references unknown column \"" + columnName + "\"");
                }
            }
            if (aggregation.numericOnly() && !outputCategory.isNumeric()) {
                errors.add("Value \"" + value.effectiveCaption() + "\": " + aggregation.displayName()
                        + " requires a numeric expression, but the expression is " + outputCategory);
            }
        } else if (value.column().isBlank()) {
            errors.add("Value \"" + value.effectiveCaption() + "\" needs a source column or expression");
        } else {
            ColumnMeta column = findColumn(meta, value.column());
            if (column == null) {
                errors.add("Value \"" + value.effectiveCaption() + "\" references unknown column \""
                        + value.column() + "\"");
            } else if (aggregation.numericOnly() && !column.category().isNumeric()) {
                errors.add("Value \"" + value.effectiveCaption() + "\": " + aggregation.displayName()
                        + " requires a numeric column, but \"" + column.name() + "\" is "
                        + column.displayType());
            }
        }
        if (aggregation.percentile()) {
            Double p = value.percentile();
            if (p == null || p.isNaN() || p < 0 || p > 100) {
                errors.add("Value \"" + value.effectiveCaption()
                        + "\": percentile must be between 0 and 100");
            }
        }
        PivotSpec.DisplayMode mode = value.displayMode();
        if (mode == null) {
            errors.add("Value \"" + value.effectiveCaption() + "\" has no display mode");
        } else if (mode.numericOnly() && !outputCategory.isNumeric()) {
            errors.add("Value \"" + value.effectiveCaption() + "\": " + mode.displayName()
                    + " requires a numeric value");
        }
        if (outputCategory == null) {
            errors.add("Value \"" + value.effectiveCaption() + "\" has an unknown result type");
        }
    }

    /** Best-effort result data category for a pivot value measure. */
    public static DataCategory resultCategory(PivotSpec.Value value, TableMeta meta) {
        if (value == null || value.aggregation() == null) {
            return DataCategory.OTHER;
        }
        PivotSpec.Aggregation aggregation = value.aggregation();
        if (aggregation == PivotSpec.Aggregation.MIN || aggregation == PivotSpec.Aggregation.MAX) {
            if (!value.expression().isBlank()) {
                try {
                    return PivotExpression.parse(value.expression()).inferCategory(meta);
                } catch (IllegalArgumentException e) {
                    return DataCategory.OTHER;
                }
            }
            ColumnMeta column = findColumn(meta, value.column());
            return column == null ? DataCategory.OTHER : column.category();
        }
        return DataCategory.DECIMAL;
    }

    private static void validateCondition(ColumnMeta column, PivotSpec.Condition condition,
                                          DisplayFormats formats, List<String> errors) {
        StyleOperator operator = condition.operator();
        if (operator == null) {
            errors.add("Filter condition for \"" + column.name() + "\" has no operator");
            return;
        }
        if (operator == StyleOperator.IS_NULL) {
            return;
        }
        if (operator == StyleOperator.CONTAINS || operator == StyleOperator.STARTS_WITH) {
            if (column.category() != DataCategory.TEXT) {
                errors.add(operator + " is only supported for text columns, but \""
                        + column.name() + "\" is " + column.displayType());
                return;
            }
            if (condition.literal1().isEmpty()) {
                errors.add(operator + " filter for \"" + column.name() + "\" needs a value");
                return;
            }
        } else if (condition.literal1().isEmpty()) {
            errors.add("Filter condition for \"" + column.name() + "\" needs a value");
            return;
        }
        try {
            PivotValueCodec.parseLiteral(condition.literal1(), column, formats);
        } catch (IllegalArgumentException e) {
            errors.add("Filter condition for \"" + column.name() + "\": " + e.getMessage());
            return;
        }
        if (operator == StyleOperator.BETWEEN) {
            if (condition.literal2().isEmpty()) {
                errors.add("BETWEEN filter for \"" + column.name() + "\" needs a second value");
                return;
            }
            try {
                PivotValueCodec.parseLiteral(condition.literal2(), column, formats);
            } catch (IllegalArgumentException e) {
                errors.add("Filter condition for \"" + column.name() + "\": " + e.getMessage());
            }
        }
    }

    private static ColumnMeta findColumn(TableMeta meta, String name) {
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

    private static boolean containsField(List<PivotSpec.AxisField> fields, String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        for (PivotSpec.AxisField field : fields) {
            if (field != null && name.equals(field.field())) {
                return true;
            }
        }
        return false;
    }

    private static String messageOf(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }
}
