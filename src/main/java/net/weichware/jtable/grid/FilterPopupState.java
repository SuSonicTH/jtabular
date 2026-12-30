package net.weichware.jtable.grid;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Headless state machine for a header filter popup: full stored selection, visible/loaded
 * distinct list, search/truncation flags, 5,000-value cap, Select All/None and apply
 * normalization rules. UI components bind to this state.
 */
public final class FilterPopupState {

    private final String columnName;
    private final Map<String, Object> selectedValues = new LinkedHashMap<>();
    private boolean includeNull;
    private java.util.List<DistinctValuesService.FilterValue> listed = java.util.List.of();
    private boolean truncated;
    private boolean hasNull;
    private boolean listable = true;
    private String search = "";
    private String message = "";
    private FilterCondition condition;
    private boolean invalidCondition;
    private String validationMessage = "";

    public FilterPopupState(String columnName, ColumnFilter initial) {
        this.columnName = columnName;
        if (initial != null && initial.isActive()) {
            selectedValues.putAll(initial.selectedValues());
            includeNull = initial.includeNull();
            condition = initial.condition();
        }
    }

    /** Copies the freshly loaded list into state; selection of hidden/old values is kept. */
    public void setLoadedList(DistinctValuesService.DistinctValuesResult result, String search) {
        this.listed = result.values();
        this.truncated = result.truncated();
        this.hasNull = result.hasNull();
        this.listable = result.listable();
        this.search = search == null ? "" : search;
        this.message = "";
    }

    public String columnName() {
        return columnName;
    }

    public java.util.List<DistinctValuesService.FilterValue> listed() {
        return listed;
    }

    public boolean truncated() {
        return truncated;
    }

    public boolean hasNull() {
        return hasNull;
    }

    public boolean listable() {
        return listable;
    }

    public String search() {
        return search;
    }

    /** Current valid whole-column condition, or {@code null} when the field is empty/invalid. */
    public FilterCondition condition() {
        return condition;
    }

    public void setCondition(FilterCondition condition) {
        this.condition = condition;
        this.invalidCondition = false;
        this.validationMessage = "";
        this.message = "";
    }

    /** Marks the current field text invalid without discarding the loaded list. */
    public void setInvalidCondition(String message) {
        this.condition = null;
        this.invalidCondition = true;
        this.validationMessage = message == null ? "" : message;
    }

    public boolean isConditionValid() {
        return !invalidCondition;
    }

    public String validationMessage() {
        return validationMessage;
    }

    /** True when Apply will filter the whole column instead of using checked values. */
    public boolean usesCondition() {
        return selectedValues.isEmpty() && !invalidCondition && condition != null;
    }

    /** Restores the expression entered for an active condition, or empty text. */
    public String conditionExpression() {
        return condition == null ? "" : condition.expression();
    }

    public boolean isSelected(String key) {
        return selectedValues.containsKey(key);
    }

    public boolean isNullSelected() {
        return includeNull;
    }

    public Map<String, Object> selectedValues() {
        return java.util.Collections.unmodifiableMap(selectedValues);
    }

    public int selectedCount() {
        return selectedValues.size() + (includeNull ? 1 : 0);
    }

    /** Toggles one displayed value; enforces the per-column 5,000 selected-value cap. */
    public boolean toggleValue(String key, Object typedValue) {
        if (selectedValues.containsKey(key)) {
            selectedValues.remove(key);
            message = "";
            return true;
        }
        if (selectedValues.size() >= GridTuning.FILTER_SELECTED_VALUE_LIMIT) {
            message = "Selection limited to 5,000 values per column";
            return false;
        }
        selectedValues.put(key, typedValue);
        message = "";
        return true;
    }

    public void toggleNull() {
        includeNull = !includeNull;
        message = "";
    }

    public void setNullSelected(boolean selected) {
        includeNull = selected;
        message = "";
    }

    public boolean selectAllEnabled() {
        return listable && !truncated;
    }

    /**
     * Selects all values currently loaded/visible. Disabled when the list is truncated (the
     * hint asks the user to refine the search); selection preserves hidden selected values.
     */
    public boolean selectAllVisible() {
        if (truncated) {
            message = "Value list is truncated; refine the search to use Select All";
            return false;
        }
        java.util.Set<String> keys = new java.util.HashSet<>();
        for (DistinctValuesService.FilterValue value : listed) {
            keys.add(value.key());
        }
        int additional = 0;
        for (String key : keys) {
            if (!selectedValues.containsKey(key)) {
                additional++;
            }
        }
        if (selectedValues.size() + additional > GridTuning.FILTER_SELECTED_VALUE_LIMIT) {
            message = "Selection limited to 5,000 values per column";
            return false;
        }
        for (DistinctValuesService.FilterValue value : listed) {
            selectedValues.putIfAbsent(value.key(), value.value());
        }
        message = "";
        return true;
    }

    /** Clears all checkboxes (including hidden selections and NULL). */
    public void selectNone() {
        selectedValues.clear();
        includeNull = false;
        message = "";
    }

    public int selectedNotInLoadedList() {
        int count = 0;
        java.util.Set<String> listedKeys = new java.util.HashSet<>();
        for (DistinctValuesService.FilterValue value : listed) {
            listedKeys.add(value.key());
        }
        for (String key : selectedValues.keySet()) {
            if (!listedKeys.contains(key)) {
                count++;
            }
        }
        return count;
    }

    public String hiddenSelectionNote() {
        int hidden = selectedNotInLoadedList();
        return hidden == 0 ? "" : hidden + " selected value" + (hidden == 1 ? "" : "s")
                + " not in current list";
    }

    public String message() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message == null ? "" : message;
    }

    /**
     * Builds the applied filter. Selecting all values on a complete, unfiltered (no search)
     * list plus NULL (or when the column has no NULLs) normalizes to inactive.
     */
    public ColumnFilter applyFilter() {
        if (!selectedValues.isEmpty()) {
            boolean completeList = !truncated && condition == null;
            if (completeList) {
                java.util.Set<String> listedKeys = new java.util.HashSet<>();
                for (DistinctValuesService.FilterValue value : listed) {
                    listedKeys.add(value.key());
                }
                boolean coversAllValues = listedKeys.equals(selectedValues.keySet());
                boolean nullCoversAll = includeNull || !hasNull;
                if (coversAllValues && nullCoversAll) {
                    return ColumnFilter.inactive();
                }
            }
            return ColumnFilter.active(selectedValues, includeNull);
        }
        if (condition != null && !invalidCondition) {
            return ColumnFilter.activeCondition(condition, includeNull);
        }
        return ColumnFilter.active(Map.of(), includeNull); // false unless NULL is selected
    }

    /** Explicit Clear Filter action always returns inactive regardless of checkboxes. */
    public ColumnFilter clearFilter() {
        return ColumnFilter.inactive();
    }
}
