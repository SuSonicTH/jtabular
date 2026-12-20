package net.weichware.jtable.grid;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Per-column header filters for a tab (temporary, never saved to the project file). */
public final class FilterSet {

    private static final FilterSet EMPTY = new FilterSet(Map.of());

    private final Map<String, ColumnFilter> filters;

    private FilterSet(Map<String, ColumnFilter> filters) {
        this.filters = Collections.unmodifiableMap(new LinkedHashMap<>(filters));
    }

    public static FilterSet empty() {
        return EMPTY;
    }

    public Map<String, ColumnFilter> filters() {
        return filters;
    }

    public ColumnFilter filter(String columnName) {
        ColumnFilter filter = filters.get(columnName);
        return filter == null ? ColumnFilter.inactive() : filter;
    }

    public FilterSet with(String columnName, ColumnFilter filter) {
        Map<String, ColumnFilter> updated = new LinkedHashMap<>(filters);
        if (filter == null || !filter.isActive()) {
            updated.remove(columnName);
        } else {
            updated.put(columnName, filter);
        }
        return updated.isEmpty() ? EMPTY : new FilterSet(updated);
    }

    public FilterSet without(String columnName) {
        Map<String, ColumnFilter> updated = new LinkedHashMap<>(filters);
        updated.remove(columnName);
        return updated.isEmpty() ? EMPTY : new FilterSet(updated);
    }

    /** Returns a filter set excluding one column (used for distinct-list queries). */
    public FilterSet excluding(String columnName) {
        if (!filters.containsKey(columnName)) {
            return this;
        }
        Map<String, ColumnFilter> updated = new LinkedHashMap<>(filters);
        updated.remove(columnName);
        return updated.isEmpty() ? EMPTY : new FilterSet(updated);
    }

    public boolean isEmpty() {
        return filters.isEmpty();
    }

    public int activeCount() {
        return filters.size();
    }

    public Set<String> activeColumns() {
        return filters.keySet();
    }

    public Map<String, Object> valuesFor(String columnName) {
        return filter(columnName).selectedValues();
    }
}
