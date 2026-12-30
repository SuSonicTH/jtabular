package net.weichware.jtable.grid;

import net.weichware.jtable.model.TypeConverter;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Header filter state for one column. Values are keyed by their canonical typed key and
 * retain the typed value used for bound {@code IN} parameters. NULL is a separate flag.
 */
public final class ColumnFilter {

    private final boolean active;
    private final Map<String, Object> selectedValues;
    private final boolean includeNull;
    private final FilterCondition condition;

    private ColumnFilter(boolean active, Map<String, Object> selectedValues, boolean includeNull,
                         FilterCondition condition) {
        this.active = active;
        this.selectedValues = Collections.unmodifiableMap(new LinkedHashMap<>(selectedValues));
        this.includeNull = includeNull;
        this.condition = condition;
    }

    public static ColumnFilter inactive() {
        return new ColumnFilter(false, Map.of(), false, null);
    }

    public static ColumnFilter active(Map<String, Object> selectedValues, boolean includeNull) {
        return new ColumnFilter(true, selectedValues == null ? Map.of() : selectedValues, includeNull, null);
    }

    /** Active whole-column pattern or comparison; value selection is empty. */
    public static ColumnFilter activeCondition(FilterCondition condition, boolean includeNull) {
        if (condition == null) {
            throw new IllegalArgumentException("A filter condition is required");
        }
        return new ColumnFilter(true, Map.of(), includeNull, condition);
    }

    public boolean isActive() {
        return active;
    }

    public Map<String, Object> selectedValues() {
        return selectedValues;
    }

    public boolean includeNull() {
        return includeNull;
    }

    /** Pattern or typed comparison applied when no individual values are selected. */
    public FilterCondition condition() {
        return condition;
    }

    public boolean hasCondition() {
        return condition != null;
    }

    public int selectedCount() {
        return selectedValues.size();
    }

    public boolean isEmptyValueSet() {
        return selectedValues.isEmpty();
    }

    public ColumnFilter withAllSelected(Map<String, Object> values, boolean nullSelected) {
        return active(values, nullSelected);
    }

    /** Stable map key for a typed value (BigDecimal scale-insensitive, date/time ISO). */
    public static String keyOf(Object value) {
        return TypeConverter.canonicalKey(value);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ColumnFilter that)) {
            return false;
        }
        return active == that.active && includeNull == that.includeNull
                && selectedValues.equals(that.selectedValues)
                && java.util.Objects.equals(condition, that.condition);
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(active, selectedValues, includeNull, condition);
    }
}
