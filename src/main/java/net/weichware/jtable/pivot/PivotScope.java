package net.weichware.jtable.pivot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Member prefix identifying a row or column scope in a pivot result (leaf, subtotal or grand). */
public record PivotScope(int depth, List<String> fieldNames, List<String> canonicalKeys, List<Object> values) {

    public PivotScope {
        fieldNames = immutableNullable(fieldNames);
        canonicalKeys = immutableNullable(canonicalKeys);
        values = immutableNullable(values);
        depth = Math.max(0, Math.min(depth, Math.min(fieldNames.size(), Math.min(canonicalKeys.size(),
                values.size()))));
    }

    public static PivotScope root() {
        return new PivotScope(0, List.of(), List.of(), List.of());
    }

    public PivotScope prefix(int newDepth) {
        int d = Math.max(0, Math.min(newDepth, fieldNames.size()));
        List<String> names = new ArrayList<>(fieldNames.subList(0, d));
        List<String> keys = new ArrayList<>(canonicalKeys.subList(0, d));
        List<Object> vals = new ArrayList<>(values.subList(0, d));
        return new PivotScope(d, names, keys, vals);
    }

    /** True when the scope fixes no members at this field position. */
    public boolean isLeafFor(int axisFieldCount) {
        return depth == axisFieldCount;
    }

    private static <T> List<T> immutableNullable(List<T> source) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        return Collections.unmodifiableList(new ArrayList<>(source));
    }
}
