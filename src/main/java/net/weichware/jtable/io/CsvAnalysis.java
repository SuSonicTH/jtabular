package net.weichware.jtable.io;

import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.List;

/** Result of sampling/analyzing a CSV file for the wizard preview. */
public record CsvAnalysis(
        Path file,
        Charset charset,
        String charsetReason,
        char delimiter,
        char quote,
        boolean backslashEscape,
        boolean hasHeader,
        List<String> headers,
        List<CsvColumnConfig> columns,
        List<List<CsvField>> previewRows) {

    public CsvAnalysis {
        headers = List.copyOf(headers);
        columns = List.copyOf(columns);
        previewRows = previewRows == null ? List.of() : previewRows.stream().map(List::copyOf).toList();
    }
}
