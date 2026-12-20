package net.weichware.jtable.io;

import java.nio.file.Path;
import java.util.List;

/** Configuration for JSON/NDJSON/XLSX tabular imports. */
public record TabularImportConfig(
        Path file,
        ImportFormat format,
        int sheetIndex,
        boolean hasHeader,
        List<CsvColumnConfig> columns,
        String targetTableName) {

    public TabularImportConfig {
        columns = columns == null ? List.of() : List.copyOf(columns);
        targetTableName = targetTableName == null ? "" : targetTableName.trim();
        format = format == null ? ImportFormat.CSV : format;
    }
}
