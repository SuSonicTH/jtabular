package net.weichware.jtable.grid;

import java.util.ArrayList;
import java.util.List;

/**
 * Multi-column sort state independent of UI. A plain click cycles that column
 * ASC -> DESC -> none and replaces any multi-sort; Shift-click toggles the column's
 * presence and cycles its direction while preserving priority order.
 */
public final class SortState {

    private final List<SortKey> keys;

    public SortState(List<SortKey> keys) {
        this.keys = keys == null ? List.of() : List.copyOf(keys);
    }

    public static SortState empty() {
        return new SortState(List.of());
    }

    public List<SortKey> keys() {
        return keys;
    }

    public boolean isEmpty() {
        return keys.isEmpty();
    }

    public int priorityOf(String columnName) {
        for (int i = 0; i < keys.size(); i++) {
            if (keys.get(i).columnName().equals(columnName)) {
                return i + 1;
            }
        }
        return 0;
    }

    public SortDirection directionOf(String columnName) {
        for (SortKey key : keys) {
            if (key.columnName().equals(columnName)) {
                return key.direction();
            }
        }
        return null;
    }

    public SortState click(String columnName, boolean shift) {
        if (!shift) {
            if (keys.size() == 1 && keys.get(0).columnName().equals(columnName)) {
                return keys.get(0).direction() == SortDirection.ASC
                        ? new SortState(List.of(new SortKey(columnName, SortDirection.DESC)))
                        : empty();
            }
            return new SortState(List.of(new SortKey(columnName, SortDirection.ASC)));
        }
        List<SortKey> updated = new ArrayList<>(keys);
        for (int i = 0; i < updated.size(); i++) {
            SortKey key = updated.get(i);
            if (key.columnName().equals(columnName)) {
                if (key.direction() == SortDirection.ASC) {
                    updated.set(i, new SortKey(columnName, SortDirection.DESC));
                } else {
                    updated.remove(i);
                }
                return new SortState(updated);
            }
        }
        updated.add(new SortKey(columnName, SortDirection.ASC));
        return new SortState(updated);
    }
}
