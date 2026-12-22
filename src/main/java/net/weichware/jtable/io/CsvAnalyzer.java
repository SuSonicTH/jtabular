package net.weichware.jtable.io;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Samples a CSV file: charset/delimiter/header detection, preview rows and type inference. */
public final class CsvAnalyzer {

    public static final int PREVIEW_ROWS = 500;
    public static final int INFERENCE_ROWS = 10_000;
    private static final int READ_ROWS = INFERENCE_ROWS + 1;

    private CsvAnalyzer() {
    }

    public static CsvAnalysis analyze(Path file) throws IOException {
        byte[] sampleBytes = CsvIo.readHead(file, CsvIo.DETECTION_SAMPLE_BYTES);
        CsvCharsetDetector.Detection detection = CsvCharsetDetector.detect(sampleBytes);
        Charset charset = detection.charset();
        String sampleText = new String(sampleBytes, charset);
        if (!sampleText.isEmpty() && sampleText.charAt(0) == '\uFEFF') {
            sampleText = sampleText.substring(1);
        }
        char delimiter = CsvDelimiterDetector.detect(sampleText);
        return analyze(file, charset, detection.reason(), delimiter, '"', false, true, false, false);
    }

    public static CsvAnalysis analyze(Path file, Charset charset, char delimiter, char quote,
                                      boolean backslashEscape) throws IOException {
        return analyze(file, charset, delimiter, quote, backslashEscape, true, false, false);
    }

    public static CsvAnalysis analyze(Path file, Charset charset, char delimiter, char quote,
                                      boolean backslashEscape, boolean trimHeader,
                                      boolean uppercaseSnake) throws IOException {
        return analyze(file, charset, delimiter, quote, backslashEscape, trimHeader, false, uppercaseSnake);
    }

    public static CsvAnalysis analyze(Path file, Charset charset, char delimiter, char quote,
                                      boolean backslashEscape, boolean trimHeader, boolean trimColumns,
                                      boolean uppercaseSnake) throws IOException {
        return analyze(file, charset, delimiter, quote, backslashEscape, trimHeader, trimColumns,
                uppercaseSnake, CsvNumberFormat.defaults());
    }

    public static CsvAnalysis analyze(Path file, Charset charset, char delimiter, char quote,
                                      boolean backslashEscape, boolean trimHeader, boolean trimColumns,
                                      boolean uppercaseSnake, CsvNumberFormat numberFormat) throws IOException {
        CsvCharsetDetector.Detection detection = CsvCharsetDetector.detect(CsvIo.readHead(file, 4));
        return analyze(file, charset, detection.reason(), delimiter, quote, backslashEscape,
                trimHeader, trimColumns, uppercaseSnake,
                numberFormat == null ? CsvNumberFormat.defaults() : numberFormat);
    }

    private static CsvAnalysis analyze(Path file, Charset charset, String reason, char delimiter,
                                       char quote, boolean backslashEscape, boolean trimHeader,
                                       boolean trimColumns, boolean uppercaseSnake) throws IOException {
        return analyze(file, charset, reason, delimiter, quote, backslashEscape, trimHeader,
                trimColumns, uppercaseSnake, CsvNumberFormat.defaults());
    }

    private static CsvAnalysis analyze(Path file, Charset charset, String reason, char delimiter,
                                       char quote, boolean backslashEscape, boolean trimHeader,
                                       boolean trimColumns, boolean uppercaseSnake,
                                       CsvNumberFormat numberFormat) throws IOException {
        List<List<CsvField>> rows = new ArrayList<>();
        try (Reader input = CsvIo.openReader(file, charset);
             CsvReader reader = new CsvReader(input, delimiter, quote, backslashEscape)) {
            List<CsvField> row;
            while (rows.size() < READ_ROWS && (row = reader.nextRow()) != null) {
                rows.add(row);
            }
        }
        if (rows.isEmpty()) {
            throw new IOException("CSV file is empty or contains no data: " + file);
        }
        int columnCount = rows.get(0).size();
        if (columnCount == 0) {
            throw new IOException("CSV file has no columns: " + file);
        }
        boolean hasHeader = CsvHeaders.looksLikeHeader(rows);
        List<String> rawFirst = new ArrayList<>();
        for (CsvField field : rows.get(0)) {
            rawFirst.add(field.value());
        }
        List<String> headers = hasHeader ? CsvHeaders.sanitize(rawFirst, trimHeader, uppercaseSnake)
                : CsvHeaders.generated(columnCount, uppercaseSnake);

        int dataStart = hasHeader ? 1 : 0;
        int dataEnd = Math.min(rows.size(), dataStart + INFERENCE_ROWS);
        List<List<CsvField>> dataRows = rows.subList(dataStart, Math.min(rows.size(), dataEnd));
        List<CsvColumnConfig> columns = new ArrayList<>();
        for (int col = 0; col < columnCount; col++) {
            List<String> values = new ArrayList<>(dataRows.size());
            for (List<CsvField> row : dataRows) {
                String value = col < row.size() ? row.get(col).value() : "";
                values.add(trimColumns ? value.trim() : value);
            }
            CsvTypeSpec inferred = CsvTypeInference.infer(values, INFERENCE_ROWS, numberFormat);
            columns.add(new CsvColumnConfig(headers.get(col), inferred, ""));
        }
        List<List<CsvField>> preview = new ArrayList<>();
        int previewEnd = Math.min(rows.size(), dataStart + PREVIEW_ROWS);
        for (int r = dataStart; r < previewEnd; r++) {
            List<CsvField> row = rows.get(r);
            List<CsvField> normalized = new ArrayList<>(columnCount);
            for (int col = 0; col < columnCount; col++) {
                normalized.add(col < row.size() ? row.get(col) : new CsvField("", false));
            }
            preview.add(normalized);
        }
        return new CsvAnalysis(file, charset, reason, delimiter, quote, backslashEscape, hasHeader,
                headers, columns, preview);
    }

    /** Re-analyzes preview/inference for changed charset/delimiter/header options in the wizard. */
    public static CsvAnalysis reanalyze(CsvAnalysis base, Charset charset, char delimiter, char quote,
                                        boolean backslashEscape, Boolean hasHeaderOverride) throws IOException {
        return reanalyze(base, charset, delimiter, quote, backslashEscape, hasHeaderOverride,
                true, false, false);
    }

    /** Re-analyzes with explicit header trimming and uppercase-snake name options. */
    public static CsvAnalysis reanalyze(CsvAnalysis base, Charset charset, char delimiter, char quote,
                                        boolean backslashEscape, Boolean hasHeaderOverride,
                                        boolean trimHeader, boolean uppercaseSnake) throws IOException {
        return reanalyze(base, charset, delimiter, quote, backslashEscape, hasHeaderOverride,
                trimHeader, false, uppercaseSnake);
    }

    /** Re-analyzes with explicit header/column trimming and uppercase-snake name options. */
    public static CsvAnalysis reanalyze(CsvAnalysis base, Charset charset, char delimiter, char quote,
                                        boolean backslashEscape, Boolean hasHeaderOverride,
                                        boolean trimHeader, boolean trimColumns,
                                        boolean uppercaseSnake) throws IOException {
        return reanalyze(base, charset, delimiter, quote, backslashEscape, hasHeaderOverride,
                trimHeader, trimColumns, uppercaseSnake, CsvNumberFormat.defaults());
    }

    /** Re-analyzes using explicit number separators; inferred types use the same syntax. */
    public static CsvAnalysis reanalyze(CsvAnalysis base, Charset charset, char delimiter, char quote,
                                        boolean backslashEscape, Boolean hasHeaderOverride,
                                        boolean trimHeader, boolean trimColumns,
                                        boolean uppercaseSnake, CsvNumberFormat numberFormat)
            throws IOException {
        CsvNumberFormat format = numberFormat == null ? CsvNumberFormat.defaults() : numberFormat;
        CsvAnalysis detected = analyze(base.file(), charset, delimiter, quote, backslashEscape,
                trimHeader, trimColumns, uppercaseSnake, format);
        if (hasHeaderOverride == null || detected.hasHeader() == hasHeaderOverride) {
            return detected;
        }
        // Re-run with explicit header choice: read rows and build columns accordingly.
        List<List<CsvField>> rows = new ArrayList<>();
        try (Reader input = CsvIo.openReader(base.file(), charset);
             CsvReader reader = new CsvReader(input, delimiter, quote, backslashEscape)) {
            List<CsvField> row;
            while (rows.size() < READ_ROWS && (row = reader.nextRow()) != null) {
                rows.add(row);
            }
        }
        if (rows.isEmpty()) {
            throw new IOException("CSV file is empty or contains no data: " + base.file());
        }
        int columnCount = rows.get(0).size();
        int dataStart = hasHeaderOverride ? 1 : 0;
        List<String> headers = hasHeaderOverride
                ? CsvHeaders.sanitize(rows.get(0).stream().map(CsvField::value).toList(),
                        trimHeader, uppercaseSnake)
                : CsvHeaders.generated(columnCount, uppercaseSnake);
        List<List<CsvField>> dataRows = rows.subList(dataStart, Math.min(rows.size(), dataStart + INFERENCE_ROWS));
        List<CsvColumnConfig> columns = new ArrayList<>();
        for (int col = 0; col < columnCount; col++) {
            List<String> values = new ArrayList<>();
            for (List<CsvField> row : dataRows) {
                String value = col < row.size() ? row.get(col).value() : "";
                values.add(trimColumns ? value.trim() : value);
            }
            columns.add(new CsvColumnConfig(headers.get(col),
                    CsvTypeInference.infer(values, INFERENCE_ROWS, format), ""));
        }
        List<List<CsvField>> preview = new ArrayList<>();
        for (int r = dataStart; r < Math.min(rows.size(), dataStart + PREVIEW_ROWS); r++) {
            List<CsvField> row = rows.get(r);
            List<CsvField> normalized = new ArrayList<>(columnCount);
            for (int col = 0; col < columnCount; col++) {
                normalized.add(col < row.size() ? row.get(col) : new CsvField("", false));
            }
            preview.add(normalized);
        }
        return new CsvAnalysis(base.file(), charset, detected.charsetReason(), delimiter, quote,
                backslashEscape, hasHeaderOverride, headers, columns, preview);
    }

    public static String charsetLabel(Charset charset) {
        String name = charset.name();
        return name.toUpperCase(Locale.ROOT);
    }
}
