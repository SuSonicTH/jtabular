package net.weichware.jtable.io;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import net.weichware.jtable.config.ColumnDisplay;
import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.TypeConverter;
import net.weichware.jtable.storage.SqlIdentifiers;
import net.weichware.jtable.storage.StorageFiles;
import net.weichware.jtable.storage.StorageOperations;
import net.weichware.jtable.storage.Workspace;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

import java.io.BufferedOutputStream;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Date;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Streaming export service for CSV/TSV, JSON array, NDJSON, XLSX (POI SXSSF) and H2 SQL
 * scripts. Supports raw canonical values or effective display-formatted values, progress
 * callbacks and cooperative cancellation. Does not modify the workspace.
 */
public final class ExportService {

    @FunctionalInterface
    public interface ProgressListener {
        void onProgress(long rowsWritten);
    }

    @FunctionalInterface
    public interface WorkbookProgressListener {
        void onProgress(int sheetIndex, int sheetCount, String sheetName, long sheetRows,
                        long totalRows);
    }

    public record ExportResult(Path file, long rowCount, long elapsedMillis,
                               List<FixedWidthTruncation> truncations) {
        public ExportResult {
            truncations = truncations == null ? List.of() : List.copyOf(truncations);
        }

        public ExportResult(Path file, long rowCount, long elapsedMillis) {
            this(file, rowCount, elapsedMillis, List.of());
        }

        public boolean hasWarnings() {
            return !truncations.isEmpty();
        }

        public String warningSummary() {
            return FixedWidthTruncation.summarize(truncations);
        }
    }

    public record TextExportResult(String text, long rowCount, long elapsedMillis) {
    }

    public record WorkbookSheetResult(String sheetName, long rowCount) {
    }

    public record WorkbookExportResult(Path file, List<WorkbookSheetResult> sheets, long rowCount,
                                       long elapsedMillis) {
        public WorkbookExportResult {
            sheets = sheets == null ? List.of() : List.copyOf(sheets);
        }

        public int sheetCount() {
            return sheets.size();
        }
    }

    private static final JsonFactory JSON_FACTORY = new JsonFactory();

    private ExportService() {
    }

    private static void validateRequest(ExportRequest request) {
        if (request == null) {
            throw new ExportException("No export request");
        }
        if (request.source() == null) {
            throw new ExportException("Export source is required");
        }
        if (request.format() == null) {
            throw new ExportException("Export format is required");
        }
        if (request.format() == ExportFormat.CSV || request.format() == ExportFormat.TSV) {
            if (request.delimiter() == '\r' || request.delimiter() == '\n') {
                throw new ExportException("Delimiter must be a visible character");
            }
            if (request.quote() == '\r' || request.quote() == '\n') {
                throw new ExportException("Quote character must be a visible character");
            }
            if (request.quote() == request.delimiter()) {
                throw new ExportException("Quote character and delimiter must differ");
            }
        }
        if (request.format() == ExportFormat.SQL && request.formattedValues()) {
            throw new ExportException("Formatted values are not supported for SQL export; use raw values");
        }
        if (request.format() == ExportFormat.FIXED_WIDTH) {
            if (request.fixedWidthSpec() == null) {
                throw new ExportException("Fixed-width export requires an explicit specification");
            }
            try {
                FixedWidthExportBinding.bind(request.fixedWidthSpec(), request.source().columns());
            } catch (IllegalArgumentException e) {
                throw new ExportException(e.getMessage());
            }
        }
    }

    /** Renders a text-based export (CSV/TSV/JSON/NDJSON/SQL) into memory for clipboard use. */
    public static TextExportResult exportText(Workspace workspace, ExportRequest request,
                                              ProgressListener progress, BooleanSupplier cancelled) {
        validateRequest(request);
        if (request.format() == ExportFormat.XLSX || request.format() == ExportFormat.FIXED_WIDTH) {
            throw new ExportException("Clipboard export is not supported for " + request.format().displayName());
        }
        long started = System.nanoTime();
        java.io.StringWriter writer = new java.io.StringWriter();
        Counter counter = new Counter(progress);
        try {
            switch (request.format()) {
                case CSV, TSV -> writeDelimitedTo(writer, workspace, request, counter, cancelled);
                case JSON, NDJSON -> {
                    try (JsonGenerator generator = JSON_FACTORY.createGenerator(writer)) {
                        writeJsonTo(generator, workspace, request, counter, cancelled,
                                request.format() == ExportFormat.NDJSON);
                        generator.flush();
                    }
                }
                case SQL -> writeSqlTo(writer, workspace, request, counter, cancelled);
                default -> throw new ExportException("Unsupported clipboard export format: " + request.format());
            }
            writer.flush();
        } catch (ExportCancelledException | ExportException e) {
            throw e;
        } catch (Exception e) {
            throw new ExportException("Clipboard export failed: " + messageOf(e), e);
        } finally {
            counter.finish();
        }
        long elapsed = Math.max(0, (System.nanoTime() - started) / 1_000_000L);
        return new TextExportResult(writer.toString(), counter.rows, elapsed);
    }

    public static ExportResult export(Workspace workspace, ExportRequest request,
                                      ProgressListener progress, BooleanSupplier cancelled) {
        validateRequest(request);
        if (request.file() == null) {
            throw new ExportException("Export file path is required");
        }
        Path file = request.file().toAbsolutePath().normalize();
        Path temp = null;
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            temp = file.resolveSibling("." + file.getFileName() + ".tmp-" + java.util.UUID.randomUUID());
        } catch (IOException e) {
            throw new ExportException("Could not create export directory: " + e.getMessage(), e);
        }
        long started = System.nanoTime();
        long[] rows = {0};
        Counter counter = new Counter(progress);
        List<FixedWidthTruncation> truncations = new ArrayList<>();
        boolean installed = false;
        try {
            switch (request.format()) {
                case CSV, TSV -> writeDelimited(workspace, request, temp, counter, cancelled);
                case JSON -> writeJson(workspace, request, temp, counter, cancelled, false);
                case NDJSON -> writeJson(workspace, request, temp, counter, cancelled, true);
                case XLSX -> writeXlsx(workspace, request, temp, counter, cancelled);
                case SQL -> writeSql(workspace, request, temp, counter, cancelled);
                case FIXED_WIDTH -> writeFixedWidth(workspace, request, temp, counter, cancelled, truncations);
                default -> throw new ExportException("Unsupported export format: " + request.format());
            }
            StorageFiles.replaceWithUniqueBackup(StorageOperations.defaults(), temp, file);
            installed = true;
        } catch (ExportCancelledException e) {
            throw e;
        } catch (ExportException e) {
            throw e;
        } catch (Exception e) {
            throw new ExportException("Export failed: " + messageOf(e), e);
        } finally {
            counter.finish();
            if (!installed && temp != null) {
                deleteQuietly(temp);
            }
        }
        rows[0] = counter.rows;
        long elapsed = Math.max(0, (System.nanoTime() - started) / 1_000_000L);
        return new ExportResult(file, rows[0], elapsed, truncations);
    }

    /**
     * Exports multiple sheets into one XLSX workbook. At least one sheet with a non-blank
     * name is required; sheet names are sanitized to Excel rules and deduplicated
     * case-insensitively with numeric suffixes. All sheets are streamed into one SXSSF
     * workbook, written to a temp file and atomically installed only after every sheet
     * succeeds. Each resolved source is closed after its sheet is written (or during
     * failure/cancellation cleanup).
     */
    public static WorkbookExportResult exportWorkbook(Workspace workspace, WorkbookExportRequest request,
                                                      WorkbookProgressListener progress,
                                                      BooleanSupplier cancelled) {
        if (request == null) {
            throw new ExportException("No workbook export request");
        }
        if (request.file() == null) {
            throw new ExportException("Export file path is required");
        }
        List<WorkbookSheet> inputSheets = request.sheets();
        boolean[] sourceClosed = new boolean[inputSheets.size()];
        SXSSFWorkbook workbook = null;
        Path temp = null;
        boolean installed = false;
        long started = System.nanoTime();
        long totalRows = 0;
        List<WorkbookSheetResult> sheetResults = new ArrayList<>();
        try {
            List<WorkbookSheet> sheets = validateWorkbookRequest(request);
            Path file = request.file().toAbsolutePath().normalize();
            try {
                Path parent = file.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                temp = file.resolveSibling("." + file.getFileName() + ".tmp-"
                        + java.util.UUID.randomUUID());
            } catch (IOException e) {
                throw new ExportException("Could not create export directory: " + e.getMessage(), e);
            }
            workbook = new SXSSFWorkbook(100);
            CellStyle headerStyle = headerStyle(workbook);
            for (int i = 0; i < sheets.size(); i++) {
                checkCancelled(cancelled);
                WorkbookSheet sheetSpec = sheets.get(i);
                final int sheetIndex = i;
                final long baseTotal = totalRows;
                Sheet poiSheet = workbook.createSheet(sheetSpec.name());
                if (progress != null) {
                    progress.onProgress(sheetIndex, sheets.size(), sheetSpec.name(), 0, baseTotal);
                }
                long sheetRows;
                Exception primary = null;
                try {
                    sheetRows = writeXlsxSheet(workbook, poiSheet, headerStyle, workspace,
                            sheetSpec.source(), sheetSpec.layout(), sheetSpec.formats(),
                            request.includeHeader(), request.formattedValues(), rows -> {
                                if (progress != null && (rows == 1 || rows % 100 == 0)) {
                                    progress.onProgress(sheetIndex, sheets.size(), sheetSpec.name(), rows,
                                            baseTotal + rows);
                                }
                            }, cancelled);
                } catch (Exception e) {
                    primary = e;
                    throw e;
                } finally {
                    try {
                        sheetSpec.source().close();
                    } catch (RuntimeException closeError) {
                        if (primary != null) {
                            primary.addSuppressed(closeError);
                        } else {
                            throw closeError;
                        }
                    } finally {
                        sourceClosed[i] = true;
                    }
                }
                totalRows += sheetRows;
                if (progress != null) {
                    progress.onProgress(sheetIndex, sheets.size(), sheetSpec.name(), sheetRows,
                            totalRows);
                }
                sheetResults.add(new WorkbookSheetResult(sheetSpec.name(), sheetRows));
                checkCancelled(cancelled);
            }
            checkCancelled(cancelled);
            try (OutputStream out = Files.newOutputStream(temp)) {
                workbook.write(out);
            }
            checkCancelled(cancelled);
            StorageFiles.replaceWithUniqueBackup(StorageOperations.defaults(), temp, file);
            installed = true;
        } catch (ExportCancelledException | ExportException e) {
            throw e;
        } catch (Exception e) {
            throw new ExportException("Workbook export failed: " + messageOf(e), e);
        } finally {
            if (workbook != null) {
                try {
                    workbook.close();
                } catch (IOException ignored) {
                    // Best-effort workbook cleanup after write/install.
                } finally {
                    workbook.dispose();
                }
            }
            if (!installed && temp != null) {
                deleteQuietly(temp);
            }
            for (int i = 0; i < inputSheets.size(); i++) {
                WorkbookSheet sheet = inputSheets.get(i);
                if (!sourceClosed[i] && sheet != null && sheet.source() != null) {
                    try {
                        sheet.source().close();
                    } catch (RuntimeException ignored) {
                        // best effort cleanup of unprocessed sheet sources
                    }
                }
            }
        }
        long elapsed = Math.max(0, (System.nanoTime() - started) / 1_000_000L);
        Path file = request.file().toAbsolutePath().normalize();
        return new WorkbookExportResult(file, sheetResults, totalRows, elapsed);
    }

    private static List<WorkbookSheet> validateWorkbookRequest(WorkbookExportRequest request) {
        List<WorkbookSheet> sheets = request.sheets();
        if (sheets.isEmpty()) {
            throw new ExportException("At least one sheet is required for workbook export");
        }
        List<String> requestedNames = new ArrayList<>(sheets.size());
        Set<String> exactNames = new HashSet<>();
        for (int i = 0; i < sheets.size(); i++) {
            WorkbookSheet sheet = sheets.get(i);
            if (sheet == null) {
                throw new ExportException("Sheet " + (i + 1) + " is missing");
            }
            if (sheet.name() == null || sheet.name().isBlank()) {
                throw new ExportException("Sheet name is required for sheet " + (i + 1));
            }
            String requestedName = sheet.name().trim();
            if (!exactNames.add(requestedName)) {
                throw new ExportException("Duplicate sheet name: \"" + requestedName
                        + "\" (sheet names must be unique)");
            }
            if (sheet.source() == null) {
                throw new ExportException("Export source is required for sheet \"" + sheet.name() + "\"");
            }
            requestedNames.add(sheet.name());
        }
        List<String> uniqueNames = WorkbookSheetNames.sanitizeAndDeduplicate(requestedNames);
        List<WorkbookSheet> normalized = new ArrayList<>(sheets.size());
        for (int i = 0; i < sheets.size(); i++) {
            WorkbookSheet sheet = sheets.get(i);
            normalized.add(new WorkbookSheet(uniqueNames.get(i), sheet.source(), sheet.layout(),
                    sheet.formats()));
        }
        return normalized;
    }

    private static final class Counter {
        private final ProgressListener listener;
        long rows;

        Counter(ProgressListener listener) {
            this.listener = listener;
        }

        void increment() {
            rows++;
            if (listener != null && rows % 100 == 0) {
                listener.onProgress(rows);
            }
        }

        void finish() {
            if (listener != null && rows > 0) {
                listener.onProgress(rows);
            }
        }
    }

    private record ColumnRef(ColumnMeta column, int sourceIndex) {
    }

    private static List<ColumnRef> orderedColumns(ExportRequest request) {
        return orderedColumns(request.source().columns(), request.layout());
    }

    private static List<ColumnRef> orderedColumns(List<ColumnMeta> sourceColumns, ColumnDisplayLayout layout) {
        Map<String, Integer> sourceIndex = new LinkedHashMap<>();
        for (int i = 0; i < sourceColumns.size(); i++) {
            sourceIndex.put(sourceColumns.get(i).name(), i);
        }
        List<ColumnRef> refs = new ArrayList<>();
        if (layout != null) {
            for (ColumnDisplay display : layout.displays()) {
                Integer index = sourceIndex.remove(display.columnName());
                if (index != null) {
                    refs.add(new ColumnRef(sourceColumns.get(index), index));
                }
            }
        }
        for (int i = 0; i < sourceColumns.size(); i++) {
            String name = sourceColumns.get(i).name();
            if (sourceIndex.containsKey(name)) {
                refs.add(new ColumnRef(sourceColumns.get(i), i));
            }
        }
        return refs;
    }

    private static DisplayFormats formatsFor(ExportRequest request, ColumnMeta column) {
        return formatsFor(request.layout(), request.formats(), column);
    }

    private static DisplayFormats formatsFor(ColumnDisplayLayout layout, DisplayFormats baseFormats,
                                             ColumnMeta column) {
        DisplayFormats base = baseFormats == null ? DisplayFormats.defaults() : baseFormats;
        if (layout == null) {
            return base;
        }
        return layout.formatsFor(column, base);
    }

    private static String textValue(ExportRequest request, ColumnMeta column, Object raw) {
        return textValue(request.formattedValues(), request.layout(), request.formats(), column, raw);
    }

    private static String textValue(boolean formattedValues, ColumnDisplayLayout layout,
                                    DisplayFormats baseFormats, ColumnMeta column, Object raw) {
        if (raw == null) {
            return null;
        }
        if (formattedValues) {
            String formatted = TypeConverter.formatForDisplay(raw, column,
                    formatsFor(layout, baseFormats, column));
            return formatted == null ? null : formatted;
        }
        return rawText(raw);
    }

    static String rawText(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof byte[] bytes) {
            return Base64.getEncoder().encodeToString(bytes);
        }
        if (raw instanceof BigDecimal decimal) {
            return decimal.toPlainString();
        }
        if (raw instanceof Date date) {
            return date.toLocalDate().toString();
        }
        if (raw instanceof Time time) {
            return time.toLocalTime().toString();
        }
        if (raw instanceof Timestamp ts) {
            return ts.toLocalDateTime().toString();
        }
        return raw.toString();
    }

    private static Object jsonValue(ExportRequest request, ColumnMeta column, Object raw) {
        if (raw == null) {
            return null;
        }
        if (request.formattedValues()) {
            return TypeConverter.formatForDisplay(raw, column, formatsFor(request, column));
        }
        return raw;
    }

    private static Object jsonValue(boolean formattedValues, ColumnDisplayLayout layout,
                                    DisplayFormats baseFormats, ColumnMeta column, Object raw) {
        if (raw == null) {
            return null;
        }
        if (formattedValues) {
            return TypeConverter.formatForDisplay(raw, column, formatsFor(layout, baseFormats, column));
        }
        return raw;
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if ((cancelled != null && cancelled.getAsBoolean()) || Thread.currentThread().isInterrupted()) {
            throw new ExportCancelledException();
        }
    }

    // ---- delimited text ----

    private record DelimitedCell(String text, boolean nullValue) {
    }

    private static void writeDelimited(Workspace workspace, ExportRequest request, Path file,
                                       Counter counter, BooleanSupplier cancelled) throws Exception {
        try (Writer writer = new BufferedWriter(new OutputStreamWriter(
                Files.newOutputStream(file), request.charset()))) {
            writeDelimitedTo(writer, workspace, request, counter, cancelled);
        }
    }

    private static void writeDelimitedTo(Writer writer, Workspace workspace, ExportRequest request,
                                         Counter counter, BooleanSupplier cancelled) throws Exception {
        List<ColumnRef> columns = orderedColumns(request);
        if (request.includeHeader()) {
            List<DelimitedCell> cells = new ArrayList<>();
            for (ColumnRef ref : columns) {
                cells.add(new DelimitedCell(ref.column().name(), false));
            }
            writer.write(delimitedRow(cells, request.delimiter(), request.quote(),
                    request.nullRepresentation(), request.lineEnding()));
        }
        request.source().stream(workspace, cancelled, values -> {
            List<DelimitedCell> cells = new ArrayList<>(columns.size());
            for (ColumnRef ref : columns) {
                String text = textValue(request, ref.column(), values[ref.sourceIndex()]);
                if (text == null) {
                    cells.add(new DelimitedCell(request.nullRepresentation(), true));
                } else {
                    cells.add(new DelimitedCell(text, false));
                }
            }
            writer.write(delimitedRow(cells, request.delimiter(), request.quote(),
                    request.nullRepresentation(), request.lineEnding()));
            counter.increment();
        });
        writer.flush();
    }

    private static String delimitedRow(List<DelimitedCell> cells, char delimiter, char quote,
                                       String nullRepresentation, ExportLineEnding lineEnding) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                sb.append(delimiter);
            }
            DelimitedCell wrapped = cells.get(i);
            String cell = wrapped == null || wrapped.text() == null ? "" : wrapped.text();
            boolean needsQuote = cell.indexOf(delimiter) >= 0 || cell.indexOf(quote) >= 0
                    || cell.indexOf('\n') >= 0 || cell.indexOf('\r') >= 0
                    || (wrapped != null && !wrapped.nullValue() && cell.isEmpty())
                    || (wrapped != null && !wrapped.nullValue() && !nullRepresentation.isEmpty()
                    && cell.equals(nullRepresentation));
            if (needsQuote) {
                sb.append(quote);
                for (int j = 0; j < cell.length(); j++) {
                    char ch = cell.charAt(j);
                    if (ch == quote) {
                        sb.append(quote);
                    }
                    sb.append(ch);
                }
                sb.append(quote);
            } else {
                sb.append(cell);
            }
        }
        sb.append(lineEnding.sequence());
        return sb.toString();
    }

    // ---- fixed width ----

    private static void writeFixedWidth(Workspace workspace, ExportRequest request, Path file,
                                        Counter counter, BooleanSupplier cancelled,
                                        List<FixedWidthTruncation> truncations) throws Exception {
        FixedWidthSpec spec = request.fixedWidthSpec();
        FixedWidthExportBinding binding = FixedWidthExportBinding.bind(spec, request.source().columns());
        Map<String, String> formatHints = FixedWidthFormatHints.read(workspace);
        net.weichware.jtable.model.TableRef tableRef = request.source().tableRef();
        List<ColumnMeta> sourceColumns = request.source().columns();
        try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(file))) {
            FixedWidthRecordWriter writer = new FixedWidthRecordWriter(out, spec, binding.layout(), truncation -> {
                if (spec.overlongPolicy() == FixedWidthOverlongPolicy.TRUNCATE_WARN) {
                    truncations.add(truncation);
                }
            });
            request.source().stream(workspace, cancelled, values -> {
                checkCancelled(cancelled);
                List<FixedWidthValue> row = new ArrayList<>(spec.columns().size());
                for (int i = 0; i < spec.columns().size(); i++) {
                    int sourceIndex = binding.sourceIndexes().get(i);
                    String numericPattern = tableRef == null ? ""
                            : FixedWidthFormatHints.find(formatHints, tableRef.schema(), tableRef.name(),
                                    sourceColumns.get(sourceIndex).name());
                    row.add(FixedWidthExportValues.forColumn(values[sourceIndex], spec.columns().get(i),
                            request.formattedValues(), numericPattern));
                }
                writer.writeRecord(row);
                counter.increment();
            });
            writer.flush();
        }
    }

    // ---- JSON / NDJSON ----

    private static void writeJson(Workspace workspace, ExportRequest request, Path file,
                                  Counter counter, BooleanSupplier cancelled, boolean ndjson)
            throws Exception {
        Charset charset = request.charset() == null ? java.nio.charset.StandardCharsets.UTF_8 : request.charset();
        try (Writer writer = new BufferedWriter(new OutputStreamWriter(Files.newOutputStream(file), charset));
             JsonGenerator generator = JSON_FACTORY.createGenerator(writer)) {
            writeJsonTo(generator, workspace, request, counter, cancelled, ndjson);
            generator.flush();
        }
    }

    private static void writeJsonTo(JsonGenerator generator, Workspace workspace, ExportRequest request,
                                    Counter counter, BooleanSupplier cancelled, boolean ndjson)
            throws Exception {
        List<ColumnRef> columns = orderedColumns(request);
        if (!ndjson) {
            generator.writeStartArray();
        }
        request.source().stream(workspace, cancelled, values -> {
            if (ndjson && counter.rows > 0) {
                generator.writeRaw('\n');
            }
            generator.writeStartObject();
            for (ColumnRef ref : columns) {
                generator.writeFieldName(ref.column().name());
                Object value = jsonValue(request, ref.column(), values[ref.sourceIndex()]);
                writeJsonValue(generator, value);
            }
            generator.writeEndObject();
            if (ndjson) {
                generator.flush();
            }
            counter.increment();
        });
        if (!ndjson) {
            generator.writeEndArray();
        }
    }

    private static void writeJsonValue(JsonGenerator generator, Object value) throws IOException {
        if (value == null) {
            generator.writeNull();
        } else if (value instanceof BigDecimal decimal) {
            generator.writeNumber(decimal);
        } else if (value instanceof BigInteger integer) {
            generator.writeNumber(integer);
        } else if (value instanceof Integer i) {
            generator.writeNumber(i);
        } else if (value instanceof Long l) {
            generator.writeNumber(l);
        } else if (value instanceof Short s) {
            generator.writeNumber(s);
        } else if (value instanceof Byte b) {
            generator.writeNumber(b);
        } else if (value instanceof Double d) {
            generator.writeNumber(d);
        } else if (value instanceof Float f) {
            generator.writeNumber(f);
        } else if (value instanceof Boolean bool) {
            generator.writeBoolean(bool);
        } else if (value instanceof byte[] bytes) {
            generator.writeBinary(bytes);
        } else if (value instanceof LocalDate || value instanceof LocalTime
                || value instanceof LocalDateTime || value instanceof OffsetDateTime
                || value instanceof Date || value instanceof Time || value instanceof Timestamp) {
            generator.writeString(rawText(value));
        } else {
            generator.writeString(value.toString());
        }
    }

    // ---- XLSX ----

    private static void writeXlsx(Workspace workspace, ExportRequest request, Path file,
                                  Counter counter, BooleanSupplier cancelled) throws Exception {
        SXSSFWorkbook workbook = new SXSSFWorkbook(100);
        try {
            Sheet sheet = workbook.createSheet(sheetName(request.xlsxSheetName()));
            writeXlsxSheet(workbook, sheet, headerStyle(workbook), workspace, request.source(),
                    request.layout(), request.formats(), request.includeHeader(),
                    request.formattedValues(), rows -> counter.increment(), cancelled);
            try (OutputStream out = Files.newOutputStream(file)) {
                workbook.write(out);
            }
        } finally {
            workbook.close();
            workbook.dispose();
        }
    }

    private static CellStyle headerStyle(SXSSFWorkbook workbook) {
        CellStyle headerStyle = workbook.createCellStyle();
        Font bold = workbook.createFont();
        bold.setBold(true);
        headerStyle.setFont(bold);
        return headerStyle;
    }

    /**
     * Shared sheet writer for single-table and workbook XLSX exports: writes the optional
     * header and streamed rows using the layout's column order and effective formats.
     */
    private static long writeXlsxSheet(SXSSFWorkbook workbook, Sheet sheet, CellStyle headerStyle,
                                       Workspace workspace, ExportSource source,
                                       ColumnDisplayLayout layout, DisplayFormats formats,
                                       boolean includeHeader, boolean formattedValues,
                                       java.util.function.LongConsumer rowWritten,
                                       BooleanSupplier cancelled) throws Exception {
        List<ColumnRef> columns = orderedColumns(source.columns(), layout);
        int rowIndex = 0;
        if (includeHeader) {
            Row header = sheet.createRow(rowIndex++);
            for (int c = 0; c < columns.size(); c++) {
                Cell cell = header.createCell(c);
                cell.setCellValue(columns.get(c).column().name());
                cell.setCellStyle(headerStyle);
            }
        }
        int[] currentRow = {rowIndex};
        long[] rows = {0};
        source.stream(workspace, cancelled, values -> {
            checkCancelled(cancelled);
            Row row = sheet.createRow(currentRow[0]++);
            for (int c = 0; c < columns.size(); c++) {
                ColumnRef ref = columns.get(c);
                Object raw = values[ref.sourceIndex()];
                Cell cell = row.createCell(c);
                writeXlsxCell(formattedValues, layout, formats, ref.column(), raw, cell);
            }
            rows[0]++;
            if (rowWritten != null) {
                rowWritten.accept(rows[0]);
            }
        });
        return rows[0];
    }

    private static void writeXlsxCell(boolean formattedValues, ColumnDisplayLayout layout,
                                      DisplayFormats baseFormats, ColumnMeta column, Object raw,
                                      Cell cell) {
        if (raw == null) {
            cell.setBlank();
            return;
        }
        if (formattedValues) {
            cell.setCellValue(TypeConverter.formatForDisplay(raw, column,
                    formatsFor(layout, baseFormats, column)));
            return;
        }
        if (raw instanceof Boolean bool) {
            cell.setCellValue(bool);
        } else if (raw instanceof BigDecimal decimal) {
            double d = decimal.doubleValue();
            if (roundTrips(decimal, d)) {
                cell.setCellValue(d);
            } else {
                cell.setCellValue(decimal.toPlainString());
            }
        } else if (raw instanceof BigInteger integer) {
            double d = integer.doubleValue();
            if (roundTrips(new BigDecimal(integer), d)) {
                cell.setCellValue(d);
            } else {
                cell.setCellValue(integer.toString());
            }
        } else if (raw instanceof Long || raw instanceof Integer || raw instanceof Short || raw instanceof Byte) {
            BigDecimal exact = BigDecimal.valueOf(((Number) raw).longValue());
            double d = exact.doubleValue();
            if (roundTrips(exact, d)) {
                cell.setCellValue(d);
            } else {
                cell.setCellValue(exact.toPlainString());
            }
        } else if (raw instanceof Number number) {
            double d = number.doubleValue();
            if (Double.isFinite(d)) {
                cell.setCellValue(d);
            } else {
                cell.setCellValue(number.toString());
            }
        } else if (raw instanceof byte[] bytes) {
            cell.setCellValue(Base64.getEncoder().encodeToString(bytes));
        } else if (raw instanceof LocalDate date) {
            cell.setCellValue(date.toString());
        } else if (raw instanceof LocalDateTime ts) {
            cell.setCellValue(ts.toString());
        } else if (raw instanceof LocalTime time) {
            cell.setCellValue(time.toString());
        } else if (raw instanceof OffsetDateTime ts) {
            cell.setCellValue(ts.toString());
        } else if (raw instanceof Date date) {
            cell.setCellValue(date.toLocalDate().toString());
        } else if (raw instanceof Time time) {
            cell.setCellValue(time.toLocalTime().toString());
        } else if (raw instanceof Timestamp ts) {
            cell.setCellValue(ts.toLocalDateTime().toString());
        } else {
            cell.setCellValue(raw.toString());
        }
    }

    /** True when the double encodes the same decimal value Excel displays on round-trip. */
    private static boolean roundTrips(BigDecimal exact, double value) {
        return Double.isFinite(value) && BigDecimal.valueOf(value).compareTo(exact) == 0;
    }

    private static String sheetName(String requested) {
        return WorkbookSheetNames.sanitize(requested);
    }

    // ---- SQL script ----

    private static void writeSql(Workspace workspace, ExportRequest request, Path file,
                                 Counter counter, BooleanSupplier cancelled) throws Exception {
        try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                Files.newOutputStream(file), request.charset()))) {
            writeSqlTo(writer, workspace, request, counter, cancelled);
        }
    }

    private static void writeSqlTo(Writer writer, Workspace workspace, ExportRequest request,
                                   Counter counter, BooleanSupplier cancelled) throws Exception {
        List<ColumnRef> columns = orderedColumns(request);
        String table = CsvTableNames.sanitize(request.source().suggestedTableName());
        List<String> definitions = new ArrayList<>();
        List<String> names = new ArrayList<>();
        List<String> placeholders = new ArrayList<>();
        for (ColumnRef ref : columns) {
            definitions.add(SqlIdentifiers.quote(ref.column().name()) + " " + h2Type(ref.column()));
            names.add(SqlIdentifiers.quote(ref.column().name()));
            placeholders.add("?");
        }
        writer.write("-- jtabular SQL export\n");
        writer.write("CREATE TABLE " + SqlIdentifiers.quote(table) + " (\n  "
                + String.join(",\n  ", definitions) + "\n);\n");
        String insertPrefix = "INSERT INTO " + SqlIdentifiers.quote(table) + " ("
                + String.join(", ", names) + ") VALUES (";
        request.source().stream(workspace, cancelled, values -> {
            List<String> literals = new ArrayList<>(columns.size());
            for (ColumnRef ref : columns) {
                Object raw = values[ref.sourceIndex()];
                if (request.formattedValues()) {
                    if (raw == null) {
                        literals.add("NULL");
                    } else {
                        literals.add(sqlString(TypeConverter.formatForDisplay(raw, ref.column(),
                                formatsFor(request, ref.column()))));
                    }
                } else {
                    literals.add(sqlLiteral(raw, ref.column()));
                }
            }
            writer.write(insertPrefix + String.join(", ", literals) + ");\n");
            counter.increment();
        });
        writer.flush();
    }

    private static String sqlLiteral(Object raw, ColumnMeta column) {
        if (raw == null) {
            return "NULL";
        }
        if (raw instanceof byte[] bytes) {
            return "X'" + HexFormat.of().formatHex(bytes) + "'";
        }
        if (raw instanceof Boolean bool) {
            return bool ? "TRUE" : "FALSE";
        }
        if (raw instanceof BigDecimal decimal) {
            return decimal.toPlainString();
        }
        if (raw instanceof Number number) {
            return number instanceof Double d && (d.isNaN() || d.isInfinite())
                    ? sqlString(number.toString()) : number.toString();
        }
        if (raw instanceof LocalDate date) {
            return "DATE " + sqlString(date.toString());
        }
        if (raw instanceof LocalTime time) {
            return "TIME " + sqlString(time.toString());
        }
        if (raw instanceof LocalDateTime ts) {
            return "TIMESTAMP " + sqlString(ts.toString().replace('T', ' '));
        }
        if (raw instanceof OffsetDateTime ts) {
            return "TIMESTAMP WITH TIME ZONE " + sqlString(ts.toString());
        }
        if (raw instanceof Date date) {
            return "DATE " + sqlString(date.toLocalDate().toString());
        }
        if (raw instanceof Time time) {
            return "TIME " + sqlString(time.toLocalTime().toString());
        }
        if (raw instanceof Timestamp ts) {
            return "TIMESTAMP " + sqlString(ts.toLocalDateTime().toString().replace('T', ' '));
        }
        return sqlString(raw.toString());
    }

    private static String sqlString(String value) {
        return "'" + (value == null ? "" : value.replace("'", "''")) + "'";
    }

    static String h2Type(ColumnMeta column) {
        String typeName = column.typeName() == null ? "" : column.typeName().trim();
        String upper = typeName.toUpperCase(java.util.Locale.ROOT);
        DataCategory category = column.category();
        return switch (category) {
            case INTEGER -> {
                if (upper.contains("TINYINT")) {
                    yield "TINYINT";
                }
                if (upper.contains("SMALLINT")) {
                    yield "SMALLINT";
                }
                if (upper.equals("INTEGER") || upper.equals("INT") || upper.equals("INT4")) {
                    yield "INTEGER";
                }
                yield "BIGINT";
            }
            case DECIMAL -> column.size() > 0 && column.size() <= 100_000
                    ? "DECIMAL(" + column.size() + "," + Math.max(0, column.decimalDigits()) + ")"
                    : "DECIMAL";
            case FLOAT -> "DOUBLE PRECISION";
            case BOOLEAN -> "BOOLEAN";
            case TEXT -> column.isClob() ? "CLOB"
                    : column.size() > 0 && column.size() < 1_000_000_000
                    ? (upper.contains("CHAR") && !upper.contains("VARYING") ? "CHAR(" : "VARCHAR(")
                    + column.size() + ")" : "VARCHAR";
            case DATE -> "DATE";
            case TIME -> "TIME";
            case TIMESTAMP -> "TIMESTAMP";
            case TIMESTAMP_TZ -> "TIMESTAMP WITH TIME ZONE";
            case LOB -> column.isBlob() ? "BLOB" : "CLOB";
            case BINARY -> "VARBINARY";
            case JSON -> "VARCHAR";
            case OTHER -> upper.isEmpty() || !upper.matches("[A-Z0-9_ (),]+") ? "VARCHAR" : typeName;
        };
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // best effort
        }
    }

    private static String messageOf(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && (current.getMessage() == null || current.getMessage().isBlank())) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }
}
