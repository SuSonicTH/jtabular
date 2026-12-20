package net.weichware.jtable.io;

import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.DisplayFormats;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

/**
 * Export configuration: output file/format, row source, header/delimiter/encoding/null
 * representation options, raw vs formatted values and xlsx sheet name.
 */
public record ExportRequest(
        Path file,
        ExportFormat format,
        ExportSource source,
        boolean includeHeader,
        Charset charset,
        char delimiter,
        char quote,
        String nullRepresentation,
        boolean formattedValues,
        String xlsxSheetName,
        ColumnDisplayLayout layout,
        DisplayFormats formats) {

    public ExportRequest {
        format = format == null ? ExportFormat.CSV : format;
        charset = format == ExportFormat.JSON || format == ExportFormat.NDJSON || format == ExportFormat.SQL
                ? StandardCharsets.UTF_8 : (charset == null ? StandardCharsets.UTF_8 : charset);
        if (delimiter == 0) {
            delimiter = format == ExportFormat.TSV ? '\t' : format.defaultDelimiter();
        }
        if (quote == 0) {
            quote = '"';
        }
        nullRepresentation = nullRepresentation == null ? "" : nullRepresentation;
        xlsxSheetName = xlsxSheetName == null || xlsxSheetName.isBlank() ? "Export" : xlsxSheetName.trim();
    }

    public static ExportRequest of(Path file, ExportFormat format, ExportSource source) {
        return new ExportRequest(file, format, source, true, StandardCharsets.UTF_8,
                format == ExportFormat.TSV ? '\t' : ',', '"', "", false, "Export", null,
                DisplayFormats.defaults());
    }
}
