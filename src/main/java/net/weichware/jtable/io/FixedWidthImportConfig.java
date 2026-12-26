package net.weichware.jtable.io;

import java.nio.file.Path;
import java.util.List;

/**
 * Fixed-width import request. For existing-table mode ({@code append == true}),
 * {@code targetColumns} maps each specification column position to a destination column name
 * (blank skips that field); an empty list maps by matching column names.
 */
public record FixedWidthImportConfig(Path file, FixedWidthSpec spec, String targetTableName,
                                     boolean append, List<String> targetColumns) {

    public FixedWidthImportConfig {
        targetTableName = targetTableName == null ? "" : targetTableName.trim();
        targetColumns = targetColumns == null ? List.of()
                : targetColumns.stream().map(value -> value == null ? "" : value.trim()).toList();
    }

    public FixedWidthImportConfig(Path file, FixedWidthSpec spec, String targetTableName) {
        this(file, spec, targetTableName, false, List.of());
    }
}
