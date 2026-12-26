package net.weichware.jtable.io;

import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.DisplayFormats;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

/**
 * Export configuration: output file/format, row source, header/delimiter/encoding/null
 * representation options, raw vs formatted values, xlsx sheet name and optional fixed-width spec.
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
        DisplayFormats formats,
        ExportLineEnding lineEnding,
        FixedWidthSpec fixedWidthSpec) {

    public ExportRequest {
        format = format == null ? ExportFormat.CSV : format;
        charset = format == ExportFormat.JSON || format == ExportFormat.NDJSON || format == ExportFormat.SQL
                ? StandardCharsets.UTF_8 : (charset == null ? StandardCharsets.UTF_8 : charset);
        nullRepresentation = nullRepresentation == null ? "" : nullRepresentation;
        xlsxSheetName = xlsxSheetName == null || xlsxSheetName.isBlank() ? "Export" : xlsxSheetName.trim();
        lineEnding = lineEnding == null ? ExportLineEnding.LF : lineEnding;
    }

    /** Creates a request using LF record separators without a fixed-width specification. */
    public ExportRequest(Path file, ExportFormat format, ExportSource source, boolean includeHeader,
                         Charset charset, char delimiter, char quote, String nullRepresentation,
                         boolean formattedValues, String xlsxSheetName, ColumnDisplayLayout layout,
                         DisplayFormats formats) {
        this(file, format, source, includeHeader, charset, delimiter, quote, nullRepresentation,
                formattedValues, xlsxSheetName, layout, formats, ExportLineEnding.LF, null);
    }

    /** Backward-compatible canonical constructor without a fixed-width specification. */
    public ExportRequest(Path file, ExportFormat format, ExportSource source, boolean includeHeader,
                         Charset charset, char delimiter, char quote, String nullRepresentation,
                         boolean formattedValues, String xlsxSheetName, ColumnDisplayLayout layout,
                         DisplayFormats formats, ExportLineEnding lineEnding) {
        this(file, format, source, includeHeader, charset, delimiter, quote, nullRepresentation,
                formattedValues, xlsxSheetName, layout, formats, lineEnding, null);
    }

    public static ExportRequest of(Path file, ExportFormat format, ExportSource source) {
        return new ExportRequest(file, format, source, true, StandardCharsets.UTF_8,
                format == ExportFormat.TSV ? '\t' : ',', '"', "", false, "Export", null,
                DisplayFormats.defaults(), ExportLineEnding.LF, null);
    }

    public ExportRequest withFixedWidthSpec(FixedWidthSpec spec) {
        return new ExportRequest(file, format, source, includeHeader, charset, delimiter, quote,
                nullRepresentation, formattedValues, xlsxSheetName, layout, formats, lineEnding, spec);
    }
}
