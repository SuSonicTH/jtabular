package net.weichware.jtable.pivot;

import net.weichware.jtable.model.StyleOperator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Saved pivot layout: ordered row/column fields, value measures, Filters-area fields and
 * per-field filters. Instances are immutable after construction and serialized as JSON.
 */
public record PivotSpec(
        int version,
        Layout layout,
        List<AxisField> rows,
        List<AxisField> columns,
        List<Value> values,
        List<String> filters,
        Map<String, FieldFilter> fieldFilters) {

    public static final int CURRENT_VERSION = 1;
    public static final String DEFAULT_LAYOUT = "TABULAR";

    public enum Layout {
        TABULAR,
        COMPACT
    }

    public enum Aggregation {
        COUNT("Count", false),
        COUNT_ROWS("Count Rows", false),
        COUNT_DISTINCT("Count Distinct", false),
        SUM("Sum", true),
        AVG("Average", true),
        MIN("Min", false),
        MAX("Max", false),
        STDDEV_POP("Std Dev Pop", true),
        STDDEV_SAMP("Std Dev Sample", true),
        VAR_POP("Variance Pop", true),
        VAR_SAMP("Variance Sample", true),
        MEDIAN("Median", true),
        PERCENTILE_CONT("Percentile (continuous)", true),
        PERCENTILE_DISC("Percentile (discrete)", true);

        private final String displayName;
        private final boolean numericOnly;

        Aggregation(String displayName, boolean numericOnly) {
            this.displayName = displayName;
            this.numericOnly = numericOnly;
        }

        public String displayName() {
            return displayName;
        }

        /** True when the aggregated expression must be numeric. */
        public boolean numericOnly() {
            return numericOnly;
        }

        public boolean percentile() {
            return this == PERCENTILE_CONT || this == PERCENTILE_DISC;
        }

        public boolean countRows() {
            return this == COUNT_ROWS;
        }
    }

    public enum DisplayMode {
        VALUE("Value", false, false),
        PERCENT_GRAND_TOTAL("Percent of Grand Total", true, false),
        PERCENT_ROW_TOTAL("Percent of Row Total", true, false),
        PERCENT_COLUMN_TOTAL("Percent of Column Total", true, false),
        PERCENT_PARENT_TOTAL("Percent of Parent Total", true, false),
        RUNNING_COLUMNS("Running Total Across Columns", true, true),
        RUNNING_ROWS("Running Total Down Rows", true, true);

        private final String displayName;
        private final boolean numericOnly;
        private final boolean running;

        DisplayMode(String displayName, boolean numericOnly, boolean running) {
            this.displayName = displayName;
            this.numericOnly = numericOnly;
            this.running = running;
        }

        public String displayName() {
            return displayName;
        }

        public boolean numericOnly() {
            return numericOnly;
        }

        public boolean running() {
            return running;
        }

        public boolean percent() {
            return numericOnly && !running;
        }
    }

    public record MeasureSort(String valueId, boolean descending) {
        public MeasureSort {
            valueId = valueId == null ? "" : valueId;
        }
    }

    public record AxisField(String field, boolean descending, MeasureSort measureSort) {
        public AxisField {
            field = field == null ? "" : field;
        }

        public AxisField withSort(boolean descending, MeasureSort measureSort) {
            return new AxisField(field, descending, measureSort);
        }
    }

    /**
     * One value measure. {@code expression} is an optional parsed scalar expression over
     * source columns; when blank, {@code column} is aggregated directly.
     */
    public record Value(
            String id,
            String caption,
            Aggregation aggregation,
            String column,
            String expression,
            Double percentile,
            DisplayMode displayMode,
            String baseField,
            String numberFormat) {

        public Value {
            id = id == null ? "" : id;
            caption = caption == null ? "" : caption;
            column = column == null ? "" : column;
            expression = expression == null ? "" : expression;
            displayMode = displayMode == null ? DisplayMode.VALUE : displayMode;
            baseField = baseField == null ? "" : baseField;
            numberFormat = numberFormat == null ? "" : numberFormat;
        }

        public String effectiveCaption() {
            if (!caption.isBlank()) {
                return caption;
            }
            String target = !expression.isBlank() ? expression : column;
            String agg = aggregation == null ? "Value" : aggregation.displayName();
            return target.isBlank() ? agg : agg + " of " + target;
        }
    }

    public record Condition(StyleOperator operator, String literal1, String literal2) {
        public Condition {
            literal1 = literal1 == null ? "" : literal1;
            literal2 = literal2 == null ? "" : literal2;
        }
    }

    /**
     * A field filter: optional include/exclude value selection (canonical typed keys) and
     * optional condition predicate. Both are ANDed when active.
     */
    public record FieldFilter(
            String field,
            boolean selectionActive,
            boolean exclude,
            List<String> selectedValues,
            boolean includeNull,
            Condition condition) {

        public FieldFilter {
            field = field == null ? "" : field;
            selectedValues = selectedValues == null
                    ? List.of()
                    : Collections.unmodifiableList(new ArrayList<>(selectedValues));
        }

        public static FieldFilter inactive(String field) {
            return new FieldFilter(field, false, false, List.of(), false, null);
        }

        public boolean isActive() {
            return selectionActive || condition != null;
        }
    }

    public PivotSpec {
        version = version <= 0 ? CURRENT_VERSION : version;
        layout = layout == null ? Layout.TABULAR : layout;
        rows = immutableNullable(rows);
        columns = immutableNullable(columns);
        values = immutableNullable(values);
        filters = filters == null ? List.of() : List.copyOf(filters);
        Map<String, FieldFilter> copy = new LinkedHashMap<>();
        if (fieldFilters != null) {
            for (Map.Entry<String, FieldFilter> entry : fieldFilters.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    copy.put(entry.getKey(), entry.getValue());
                }
            }
        }
        fieldFilters = Collections.unmodifiableMap(copy);
    }

    public static PivotSpec empty() {
        return new PivotSpec(CURRENT_VERSION, Layout.TABULAR, List.of(), List.of(), List.of(), List.of(),
                Map.of());
    }

    public List<String> allGroupFields() {
        List<String> result = new ArrayList<>();
        for (AxisField field : rows) {
            if (field != null) {
                result.add(field.field());
            }
        }
        for (AxisField field : columns) {
            if (field != null) {
                result.add(field.field());
            }
        }
        return result;
    }

    public AxisField axisField(String field) {
        for (AxisField axis : rows) {
            if (axis != null && axis.field().equals(field)) {
                return axis;
            }
        }
        for (AxisField axis : columns) {
            if (axis != null && axis.field().equals(field)) {
                return axis;
            }
        }
        return null;
    }

    public Value value(String id) {
        for (Value value : values) {
            if (value != null && value.id().equals(id)) {
                return value;
            }
        }
        return null;
    }

    public PivotSpec withLayout(Layout newLayout) {
        return new PivotSpec(version, newLayout, rows, columns, values, filters, fieldFilters);
    }

    public PivotSpec withRows(List<AxisField> newRows) {
        return new PivotSpec(version, layout, newRows, columns, values, filters, fieldFilters);
    }

    public PivotSpec withColumns(List<AxisField> newColumns) {
        return new PivotSpec(version, layout, rows, newColumns, values, filters, fieldFilters);
    }

    public PivotSpec withValues(List<Value> newValues) {
        return new PivotSpec(version, layout, rows, columns, newValues, filters, fieldFilters);
    }

    public PivotSpec withFilters(List<String> newFilters) {
        return new PivotSpec(version, layout, rows, columns, values, newFilters, fieldFilters);
    }

    public PivotSpec withFieldFilters(Map<String, FieldFilter> newFilters) {
        return new PivotSpec(version, layout, rows, columns, values, filters, newFilters);
    }

    private static <T> List<T> immutableNullable(List<T> source) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        return Collections.unmodifiableList(new ArrayList<>(source));
    }
}
