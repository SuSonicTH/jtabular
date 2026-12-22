package net.weichware.jtable.io;

import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.List;

/**
 * Fully configured CSV/TSV import request. For append mode ({@code append == true}) the
 * target table must already exist and {@code targetColumns} optionally maps each source
 * column position to a target column name (blank skips that source column); an empty list
 * maps by matching source column names to target columns.
 */
public record CsvImportConfig(
        Path file,
        Charset charset,
        char delimiter,
        char quote,
        boolean backslashEscape,
        boolean hasHeader,
        List<CsvColumnConfig> columns,
        String targetTableName,
        boolean append,
        List<String> targetColumns,
        boolean trimHeader,
        boolean trimColumns,
        boolean uppercaseSnake,
        CsvNumberFormat numberFormat) {

    public CsvImportConfig {
        columns = columns == null ? List.of() : List.copyOf(columns);
        targetTableName = targetTableName == null ? "" : targetTableName.trim();
        charset = charset == null ? java.nio.charset.StandardCharsets.UTF_8 : charset;
        targetColumns = targetColumns == null ? List.of()
                : targetColumns.stream().map(v -> v == null ? "" : v.trim()).toList();
        numberFormat = numberFormat == null ? CsvNumberFormat.defaults() : numberFormat;
    }

    /** Configuration with default English number separators. */
    public CsvImportConfig(Path file, Charset charset, char delimiter, char quote,
                           boolean backslashEscape, boolean hasHeader,
                           List<CsvColumnConfig> columns, String targetTableName,
                           boolean append, List<String> targetColumns,
                           boolean trimHeader, boolean trimColumns, boolean uppercaseSnake) {
        this(file, charset, delimiter, quote, backslashEscape, hasHeader, columns, targetTableName,
                append, targetColumns, trimHeader, trimColumns, uppercaseSnake, CsvNumberFormat.defaults());
    }

    /** Backward-compatible create-new-table configuration. */
    public CsvImportConfig(Path file, Charset charset, char delimiter, char quote,
                           boolean backslashEscape, boolean hasHeader,
                           List<CsvColumnConfig> columns, String targetTableName) {
        this(file, charset, delimiter, quote, backslashEscape, hasHeader, columns, targetTableName,
                false, List.of(), true, false, false, CsvNumberFormat.defaults());
    }

    /** Backward-compatible create/append configuration with legacy header trimming. */
    public CsvImportConfig(Path file, Charset charset, char delimiter, char quote,
                           boolean backslashEscape, boolean hasHeader,
                           List<CsvColumnConfig> columns, String targetTableName,
                           boolean append, List<String> targetColumns) {
        this(file, charset, delimiter, quote, backslashEscape, hasHeader, columns, targetTableName,
                append, targetColumns, true, false, false, CsvNumberFormat.defaults());
    }

    public CsvImportConfig withAppend(boolean appendValue) {
        return new CsvImportConfig(file, charset, delimiter, quote, backslashEscape, hasHeader,
                columns, targetTableName, appendValue, targetColumns,
                trimHeader, trimColumns, uppercaseSnake, numberFormat);
    }

    public CsvImportConfig withTargetColumns(List<String> mapping) {
        return new CsvImportConfig(file, charset, delimiter, quote, backslashEscape, hasHeader,
                columns, targetTableName, append, mapping,
                trimHeader, trimColumns, uppercaseSnake, numberFormat);
    }

    public CsvImportConfig withOptions(boolean trimHeaderValue, boolean trimColumnsValue,
                                       boolean uppercaseSnakeValue) {
        return new CsvImportConfig(file, charset, delimiter, quote, backslashEscape, hasHeader,
                columns, targetTableName, append, targetColumns,
                trimHeaderValue, trimColumnsValue, uppercaseSnakeValue, numberFormat);
    }

    public CsvImportConfig withNumberFormat(CsvNumberFormat numberFormatValue) {
        return new CsvImportConfig(file, charset, delimiter, quote, backslashEscape, hasHeader,
                columns, targetTableName, append, targetColumns,
                trimHeader, trimColumns, uppercaseSnake, numberFormatValue);
    }
}
