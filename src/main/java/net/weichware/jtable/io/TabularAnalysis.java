package net.weichware.jtable.io;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

/**
 * Common preview/type-inference result for tabular file formats (CSV/TSV, JSON/NDJSON,
 * XLSX). Rows are represented as text fields so the same inference/conversion and wizard
 * components apply to every tabular format.
 */
public record TabularAnalysis(
        Path file,
        ImportFormat format,
        Charset charset,
        boolean hasHeader,
        List<String> headers,
        List<String> sourceKeys,
        List<CsvColumnConfig> columns,
        List<List<CsvField>> previewRows,
        List<String> sheets,
        int sheetIndex) {

    public TabularAnalysis {
        charset = charset == null ? StandardCharsets.UTF_8 : charset;
        headers = headers == null ? List.of() : List.copyOf(headers);
        sourceKeys = sourceKeys == null ? headers : List.copyOf(sourceKeys);
        columns = columns == null ? List.of() : List.copyOf(columns);
        previewRows = previewRows == null ? List.of() : previewRows.stream().map(List::copyOf).toList();
        sheets = sheets == null ? List.of() : List.copyOf(sheets);
    }

    public static TabularAnalysis fromCsv(CsvAnalysis csv) {
        return new TabularAnalysis(csv.file(), ImportFormat.CSV, csv.charset(), csv.hasHeader(),
                csv.headers(), csv.headers(), csv.columns(), csv.previewRows(), List.of(), -1);
    }

    public String name() {
        return file == null ? "" : file.getFileName().toString();
    }
}
