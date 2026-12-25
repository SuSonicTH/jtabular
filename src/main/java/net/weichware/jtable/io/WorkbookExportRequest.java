package net.weichware.jtable.io;

import java.nio.file.Path;
import java.util.List;

/**
 * Workbook-level XLSX export request: output file, ordered sheet descriptors and shared
 * header/formatted-value options.
 */
public record WorkbookExportRequest(
        Path file,
        List<WorkbookSheet> sheets,
        boolean includeHeader,
        boolean formattedValues) {

    public WorkbookExportRequest {
        sheets = sheets == null ? List.of() : List.copyOf(sheets);
    }

    public static WorkbookExportRequest of(Path file, List<WorkbookSheet> sheets) {
        return new WorkbookExportRequest(file, sheets, true, false);
    }
}
