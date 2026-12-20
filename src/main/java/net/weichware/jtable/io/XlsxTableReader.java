package net.weichware.jtable.io;

import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.RichTextString;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.model.SharedStrings;
import org.apache.poi.xssf.model.StylesTable;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Streaming XLSX reader built on POI's event-model {@link XSSFReader} and StAX. Supports
 * sheet listing/picking, shared/inline strings, numbers, booleans and date-formatted numeric
 * cells without loading the whole workbook into memory.
 */
public final class XlsxTableReader {

    @FunctionalInterface
    public interface RowHandler {
        void accept(List<CsvField> row) throws Exception;
    }

    private XlsxTableReader() {
    }

    public static List<String> listSheets(Path file) throws IOException {
        try (OPCPackage pkg = OPCPackage.open(file.toFile());
             InputStream ignored = null) {
            XSSFReader reader = new XSSFReader(pkg);
            XSSFReader.SheetIterator iterator = (XSSFReader.SheetIterator) reader.getSheetsData();
            List<String> names = new ArrayList<>();
            while (iterator.hasNext()) {
                try (InputStream sheet = iterator.next()) {
                    names.add(iterator.getSheetName());
                }
            }
            return names;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Could not read XLSX workbook: " + messageOf(e), e);
        }
    }

    public static TabularAnalysis analyze(Path file, ImportFormat format, int sheetIndex, Boolean hasHeaderOverride)
            throws IOException {
        return analyze(file, format, sheetIndex, hasHeaderOverride, null);
    }

    public static TabularAnalysis analyze(Path file, ImportFormat format, int sheetIndex,
                                          Boolean hasHeaderOverride,
                                          java.util.function.BooleanSupplier cancelled) throws IOException {
        int sheet = Math.max(0, sheetIndex);
        List<List<CsvField>> rows = new ArrayList<>();
        int[] cols = {0};
        int rowLimit = CsvAnalyzer.INFERENCE_ROWS + 1;
        try {
            streamRows(file, sheet, row -> {
                if (rows.size() >= rowLimit) {
                    throw new StopStreaming();
                }
                cols[0] = Math.max(cols[0], row.size());
                rows.add(row);
            }, cancelled);
        } catch (StopStreaming ignored) {
            // Only the inference/preview window is needed for analysis.
        }
        if (rows.isEmpty()) {
            throw new IOException("XLSX sheet is empty: " + file);
        }
        int columnCount = cols[0];
        if (columnCount == 0) {
            throw new IOException("XLSX sheet has no columns: " + file);
        }
        boolean hasHeader = hasHeaderOverride != null ? hasHeaderOverride
                : CsvHeaders.looksLikeHeader(rows);
        int dataStart = hasHeader ? 1 : 0;
        List<String> headers;
        if (hasHeader) {
            List<String> rawHeader = new ArrayList<>();
            List<CsvField> first = rows.get(0);
            for (int c = 0; c < columnCount; c++) {
                rawHeader.add(c < first.size() ? first.get(c).value() : "");
            }
            headers = CsvHeaders.sanitize(rawHeader);
        } else {
            headers = CsvHeaders.generated(columnCount);
        }
        List<List<CsvField>> inferenceRows = new ArrayList<>();
        List<List<CsvField>> preview = new ArrayList<>();
        for (int r = dataStart; r < rows.size(); r++) {
            List<CsvField> normalized = normalize(rows.get(r), columnCount);
            if (inferenceRows.size() < CsvAnalyzer.INFERENCE_ROWS) {
                inferenceRows.add(normalized);
            }
            if (preview.size() < CsvAnalyzer.PREVIEW_ROWS) {
                preview.add(normalized);
            }
        }
        List<CsvColumnConfig> columns = JsonTableReader.inferColumns(headers, inferenceRows);
        List<String> sheets = listSheets(file);
        return new TabularAnalysis(file, ImportFormat.XLSX, StandardCharsets.UTF_8, hasHeader, headers,
                headers, columns, preview, sheets, sheet);
    }

    private static final class StopStreaming extends RuntimeException {
    }

    private static List<CsvField> normalize(List<CsvField> row, int columnCount) {
        List<CsvField> normalized = new ArrayList<>(columnCount);
        for (int c = 0; c < columnCount; c++) {
            normalized.add(c < row.size() ? row.get(c) : new CsvField("", false));
        }
        return normalized;
    }

    /** Streams rows of the selected sheet (0-based index). */
    public static void streamRows(Path file, int sheetIndex, RowHandler handler) throws IOException {
        streamRows(file, sheetIndex, handler, null);
    }

    public static void streamRows(Path file, int sheetIndex, RowHandler handler,
                                  java.util.function.BooleanSupplier cancelled) throws IOException {
        try (OPCPackage pkg = OPCPackage.open(file.toFile())) {
            XSSFReader reader = new XSSFReader(pkg);
            SharedStrings shared = reader.getSharedStringsTable();
            StylesTable styles = reader.getStylesTable();
            boolean date1904 = readDate1904(reader);
            XSSFReader.SheetIterator iterator = (XSSFReader.SheetIterator) reader.getSheetsData();
            int index = 0;
            InputStream selected = null;
            try {
                while (iterator.hasNext()) {
                    InputStream sheet = iterator.next();
                    if (index == sheetIndex) {
                        selected = sheet;
                        break;
                    }
                    try {
                        sheet.close();
                    } catch (IOException ignored) {
                        // continue
                    }
                    index++;
                }
                if (selected == null) {
                    throw new IOException("XLSX sheet index " + sheetIndex + " does not exist");
                }
                parseSheet(selected, shared, styles, date1904, handler, cancelled);
            } finally {
                if (selected != null) {
                    try {
                        selected.close();
                    } catch (IOException ignored) {
                        // best effort
                    }
                }
            }
        } catch (CsvImportCancelledException | StopStreaming e) {
            throw e;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Could not read XLSX workbook: " + messageOf(e), e);
        }
    }

    private static boolean readDate1904(XSSFReader reader) throws IOException {
        try (InputStream workbook = reader.getWorkbookData()) {
            if (workbook == null) {
                return false;
            }
            XMLInputFactory factory = XMLInputFactory.newFactory();
            try {
                factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
                factory.setProperty("javax.xml.stream.isSupportingExternalEntities", false);
            } catch (IllegalArgumentException ignored) {
                // best effort
            }
            XMLStreamReader xml = factory.createXMLStreamReader(workbook);
            try {
                boolean date1904 = false;
                while (xml.hasNext()) {
                    int event = xml.next();
                    if (event == XMLStreamConstants.START_ELEMENT
                            && "workbookPr".equals(xml.getLocalName())) {
                        for (int i = 0; i < xml.getAttributeCount(); i++) {
                            if ("date1904".equals(xml.getAttributeLocalName(i))) {
                                String value = xml.getAttributeValue(i);
                                date1904 = "1".equals(value) || "true".equalsIgnoreCase(value);
                            }
                        }
                    }
                }
                return date1904;
            } catch (XMLStreamException e) {
                throw new IOException("Invalid XLSX workbook XML: " + e.getMessage(), e);
            } finally {
                try {
                    xml.close();
                } catch (XMLStreamException ignored) {
                    // best effort
                }
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Could not read XLSX workbook metadata: " + e.getMessage(), e);
        }
    }

    private static void parseSheet(InputStream input, SharedStrings shared, StylesTable styles,
                                   boolean date1904, RowHandler handler,
                                   java.util.function.BooleanSupplier cancelled)
            throws IOException, Exception {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        try {
            factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
            factory.setProperty("javax.xml.stream.isSupportingExternalEntities", false);
        } catch (IllegalArgumentException ignored) {
            // best effort on providers that do not expose these properties
        }
        XMLStreamReader xml = factory.createXMLStreamReader(input);
        try {
            List<CsvField> currentRow = new ArrayList<>();
            int rowCol = -1;
            String cellType = null;
            int cellStyle = -1;
            int cellCol = -1;
            StringBuilder text = new StringBuilder();
            boolean inValue = false;
            boolean inInlineText = false;
            boolean cellHasValue = false;
            String pendingCellRef = null;
            int events = 0;
            while (xml.hasNext()) {
                if ((++events & 0xFFF) == 0 && cancelled != null
                        && (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())) {
                    throw new CsvImportCancelledException();
                }
                int event = xml.next();
                if (event == XMLStreamConstants.START_ELEMENT) {
                    String name = xml.getLocalName();
                    switch (name) {
                        case "row" -> {
                            currentRow = new ArrayList<>();
                            rowCol = -1;
                        }
                        case "c" -> {
                            cellType = attribute(xml, "t");
                            cellStyle = parseInt(attribute(xml, "s"), -1);
                            pendingCellRef = attribute(xml, "r");
                            cellCol = columnIndex(pendingCellRef, rowCol + 1);
                            cellHasValue = false;
                            text.setLength(0);
                        }
                        case "v" -> {
                            inValue = true;
                            text.setLength(0);
                        }
                        case "t" -> {
                            if (inInlineText) {
                                String t = xml.getElementText();
                                text.append(t);
                            }
                        }
                        case "is" -> inInlineText = true;
                        default -> {
                            // ignore
                        }
                    }
                } else if (event == XMLStreamConstants.CHARACTERS || event == XMLStreamConstants.CDATA) {
                    if (inValue) {
                        text.append(xml.getText());
                    }
                } else if (event == XMLStreamConstants.END_ELEMENT) {
                    String name = xml.getLocalName();
                    switch (name) {
                        case "v" -> {
                            inValue = false;
                            cellHasValue = true;
                        }
                        case "is" -> {
                            inInlineText = false;
                            cellHasValue = true;
                        }
                        case "c" -> {
                            while (currentRow.size() <= cellCol) {
                                currentRow.add(new CsvField("", false));
                            }
                            CsvField field = cellType != null && "inlineStr".equals(cellType)
                                    ? new CsvField(text.toString(), true)
                                    : convertCell(cellType, cellStyle, text.toString(), shared, styles,
                                    cellHasValue, date1904);
                            currentRow.set(cellCol, field);
                            rowCol = cellCol;
                            cellType = null;
                            cellStyle = -1;
                        }
                        case "row" -> {
                            if (cancelled != null && (cancelled.getAsBoolean()
                                    || Thread.currentThread().isInterrupted())) {
                                throw new CsvImportCancelledException();
                            }
                            handler.accept(currentRow);
                            currentRow = new ArrayList<>();
                            rowCol = -1;
                        }
                        default -> {
                            // ignore
                        }
                    }
                }
            }
        } catch (XMLStreamException e) {
            throw new IOException("Invalid XLSX sheet XML: " + e.getMessage(), e);
        } finally {
            try {
                xml.close();
            } catch (XMLStreamException ignored) {
                // best effort
            }
        }
    }

    private static CsvField convertCell(String type, int styleIndex, String raw, SharedStrings shared,
                                        StylesTable styles, boolean hasValue, boolean date1904) {
        if (!hasValue || (raw == null && !"inlineStr".equals(type))) {
            return new CsvField("", false);
        }
        String value = raw == null ? "" : raw;
        if (type == null || type.isEmpty() || "n".equals(type)) {
            if (value.isEmpty()) {
                return new CsvField("", false);
            }
            try {
                BigDecimal number = new BigDecimal(value);
                if (styleIndex >= 0 && styles != null) {
                    String date = dateText(number.doubleValue(), styleIndex, styles, date1904);
                    if (date != null) {
                        return new CsvField(date, false);
                    }
                }
                String plain = number.stripTrailingZeros().toPlainString();
                return new CsvField(plain, false);
            } catch (NumberFormatException e) {
                return new CsvField(value, false);
            }
        }
        return switch (type) {
            case "s" -> new CsvField(sharedString(shared, value), true);
            case "inlineStr", "str" -> new CsvField(value, true);
            case "b" -> new CsvField("1".equals(value) ? "true" : "false", false);
            default -> new CsvField(value, false);
        };
    }

    private static String sharedString(SharedStrings shared, String indexText) {
        try {
            int index = Integer.parseInt(indexText.trim());
            if (shared == null || index < 0 || index >= shared.getCount()) {
                return "";
            }
            RichTextString item = shared.getItemAt(index);
            return item == null ? "" : item.getString();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static String dateText(double value, int styleIndex, StylesTable styles, boolean date1904) {
        try {
            XSSFCellStyle style = styles.getStyleAt(styleIndex);
            if (style == null) {
                return null;
            }
            String format = style.getDataFormatString();
            if (format == null || !DateUtil.isADateFormat(style.getDataFormat(), format)) {
                return null;
            }
            LocalDateTime dateTime = DateUtil.getLocalDateTime(value, date1904);
            String tokens = formatTokens(format);
            boolean hasDate = tokens.indexOf('y') >= 0 || tokens.indexOf('d') >= 0
                    || (tokens.indexOf('m') >= 0 && tokens.indexOf('h') < 0 && tokens.indexOf('s') < 0);
            boolean hasTime = tokens.indexOf('h') >= 0 || tokens.indexOf('s') >= 0
                    || tokens.contains("am/pm") || tokens.contains("a/p");
            if (hasDate && hasTime) {
                return dateTime.toString();
            }
            if (hasDate) {
                return dateTime.toLocalDate().toString();
            }
            return dateTime.toLocalTime().toString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Extracts lower-case format tokens, ignoring quoted literals, escapes and bracket sections. */
    private static String formatTokens(String format) {
        StringBuilder tokens = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < format.length(); i++) {
            char ch = format.charAt(i);
            if (quoted) {
                if (ch == '"') {
                    quoted = false;
                }
            } else if (ch == '"') {
                quoted = true;
            } else if (ch == '[') {
                int end = format.indexOf(']', i + 1);
                if (end < 0) {
                    break;
                }
                String inside = format.substring(i + 1, end).trim().toLowerCase(java.util.Locale.ROOT);
                // Elapsed-time brackets ([h], [mm], [ss]) are time tokens; color/locale/currency
                // brackets such as [Red], [$-409] or [$$-409] are ignored.
                if (!inside.isEmpty() && inside.matches("h+|m+|s+")) {
                    tokens.append(inside);
                }
                i = end;
            } else if (ch == '\\' || ch == '_' || ch == '*') {
                i++;
            } else {
                tokens.append(Character.toLowerCase(ch));
            }
        }
        return tokens.toString();
    }

    private static String attribute(XMLStreamReader xml, String name) {
        for (int i = 0; i < xml.getAttributeCount(); i++) {
            String attrName = xml.getAttributeLocalName(i);
            if (name.equals(attrName)) {
                return xml.getAttributeValue(i);
            }
        }
        return null;
    }

    private static int parseInt(String value, int fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int columnIndex(String ref, int fallback) {
        if (ref == null || ref.isEmpty()) {
            return Math.max(0, fallback);
        }
        int col = 0;
        int i = 0;
        while (i < ref.length() && Character.isLetter(ref.charAt(i))) {
            col = col * 26 + (Character.toUpperCase(ref.charAt(i)) - 'A' + 1);
            i++;
        }
        return col > 0 ? col - 1 : Math.max(0, fallback);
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
