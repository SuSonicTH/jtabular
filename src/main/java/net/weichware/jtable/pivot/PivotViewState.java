package net.weichware.jtable.pivot;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Transient expand/collapse state for one open pivot tab. Keys are typed group keys
 * (axis, depth and canonical member values); collapsed state survives refreshes but is not
 * saved in the pivot definition.
 */
public final class PivotViewState {

    private final Set<String> collapsedRows = new LinkedHashSet<>();
    private final Set<String> collapsedColumns = new LinkedHashSet<>();

    public static String groupKey(char axis, int depth, List<String> keys) {
        StringBuilder sb = new StringBuilder();
        sb.append(axis).append('|').append(depth).append('|');
        for (String key : keys) {
            sb.append(encode(key)).append(',');
        }
        return sb.toString();
    }

    private static String encode(String key) {
        if (key == null) {
            return "~";
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(key.getBytes(StandardCharsets.UTF_8));
    }

    public boolean isCollapsed(char axis, int depth, List<String> keys) {
        String key = groupKey(axis, depth, keys);
        return (axis == 'r' ? collapsedRows : collapsedColumns).contains(key);
    }

    public boolean isRowCollapsed(int depth, List<String> keys) {
        return isCollapsed('r', depth, keys);
    }

    public boolean isColumnCollapsed(int depth, List<String> keys) {
        return isCollapsed('c', depth, keys);
    }

    public void toggleGroup(String key) {
        if (key == null || key.isEmpty()) {
            return;
        }
        Set<String> target = key.charAt(0) == 'r' ? collapsedRows : collapsedColumns;
        if (!target.remove(key)) {
            target.add(key);
        }
    }

    public void setCollapsed(String key, boolean collapsed) {
        if (key == null || key.isEmpty()) {
            return;
        }
        Set<String> target = key.charAt(0) == 'r' ? collapsedRows : collapsedColumns;
        if (collapsed) {
            target.add(key);
        } else {
            target.remove(key);
        }
    }

    public void prune(String rowKeyPrefix, int rowDepth, String colKeyPrefix, int colDepth) {
        // Kept simple: collapse keys for groups that disappeared are ignored on render.
    }

    public Set<String> collapsedRows() {
        return Set.copyOf(collapsedRows);
    }

    public Set<String> collapsedColumns() {
        return Set.copyOf(collapsedColumns);
    }

    public void clear() {
        collapsedRows.clear();
        collapsedColumns.clear();
    }
}
