package net.weichware.jtable.io;

import net.weichware.jtable.model.ColumnMeta;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Resolves a fixed-width specification against an export source by column name
 * (case-insensitively). Output follows the specification order; extra source columns are ignored.
 */
public record FixedWidthExportBinding(FixedWidthSpec spec, FixedWidthLayout layout,
                                      List<Integer> sourceIndexes) {

    public FixedWidthExportBinding {
        if (spec == null) {
            throw new IllegalArgumentException("Fixed-width specification is required");
        }
        if (layout == null) {
            layout = new FixedWidthLayout(spec);
        }
        sourceIndexes = sourceIndexes == null ? List.of() : List.copyOf(sourceIndexes);
        if (sourceIndexes.size() != spec.columns().size()) {
            throw new IllegalArgumentException("Fixed-width binding does not match the specification");
        }
    }

    public static FixedWidthExportBinding bind(FixedWidthSpec spec, List<ColumnMeta> sourceColumns) {
        if (spec == null) {
            throw new IllegalArgumentException("Fixed-width specification is required");
        }
        if (sourceColumns == null || sourceColumns.isEmpty()) {
            throw new IllegalArgumentException("Export source has no columns");
        }
        Map<String, Integer> byName = new LinkedHashMap<>();
        for (int i = 0; i < sourceColumns.size(); i++) {
            ColumnMeta column = sourceColumns.get(i);
            if (column != null && column.name() != null) {
                byName.putIfAbsent(CsvHeaders.identifierKey(column.name()), i);
            }
        }
        List<Integer> indexes = new ArrayList<>(spec.columns().size());
        List<String> missing = new ArrayList<>();
        for (FixedWidthColumn column : spec.columns()) {
            Integer index = byName.get(CsvHeaders.identifierKey(column.name()));
            if (index == null) {
                missing.add(column.name());
            } else {
                indexes.add(index);
            }
        }
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("Source does not contain fixed-width column(s): "
                    + String.join(", ", missing));
        }
        return new FixedWidthExportBinding(spec, new FixedWidthLayout(spec), indexes);
    }
}
