package net.weichware.jtable.m0;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PushbackReader;
import java.io.Reader;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** M0 CSV prototype: quote-aware tokenizer, charset detection, header cleanup, type inference. */
public final class CsvPrototype {

    private CsvPrototype() {
    }

    public record Field(String value, boolean quoted) {
    }

    public enum InferredType {
        BOOLEAN, BIGINT, DECIMAL, DOUBLE, DATE, TIME, TIMESTAMP, VARCHAR
    }

    public record Inference(InferredType type, int precision, int scale) {
        public String typeName() {
            return switch (type) {
                case BOOLEAN -> "BOOLEAN";
                case BIGINT -> "BIGINT";
                case DECIMAL -> "DECIMAL(" + precision + "," + scale + ")";
                case DOUBLE -> "DOUBLE PRECISION";
                case DATE -> "DATE";
                case TIME -> "TIME";
                case TIMESTAMP -> "TIMESTAMP";
                case VARCHAR -> "VARCHAR";
            };
        }
    }

    public record CharsetDetection(Charset charset, String reason, int bomLength) {
    }

    /** Streaming quote-aware CSV reader. */
    public static final class CsvReader implements AutoCloseable {
        private final PushbackReader reader;
        private final char delimiter;
        private final boolean backslashEscape;

        public CsvReader(Reader reader, char delimiter, boolean backslashEscape) {
            this.reader = new PushbackReader(new BufferedReader(reader), 2);
            this.delimiter = delimiter;
            this.backslashEscape = backslashEscape;
        }

        public List<Field> nextRow() throws IOException {
            List<Field> row = new ArrayList<>();
            StringBuilder field = new StringBuilder();
            boolean quoted = false;
            boolean inQuotes = false;
            boolean afterClosingQuote = false;
            boolean sawAnyChar = false;
            boolean sawDelimiter = false;
            while (true) {
                int raw = reader.read();
                if (raw == -1) {
                    if (inQuotes) {
                        throw new IOException("Unterminated quoted field");
                    }
                    if (!sawAnyChar && row.isEmpty()) {
                        return null;
                    }
                    row.add(new Field(field.toString(), quoted));
                    return row;
                }
                char ch = (char) raw;
                sawAnyChar = true;
                if (inQuotes) {
                    if (backslashEscape && ch == '\\') {
                        int next = reader.read();
                        if (next == -1) {
                            throw new IOException("Unterminated escape in quoted field");
                        }
                        field.append((char) next);
                    } else if (ch == '"') {
                        int next = reader.read();
                        if (next == '"') {
                            field.append('"');
                        } else {
                            inQuotes = false;
                            afterClosingQuote = true;
                            if (next != -1) {
                                reader.unread(next);
                            }
                        }
                    } else {
                        field.append(ch);
                    }
                    continue;
                }
                if (afterClosingQuote) {
                    if (ch == delimiter) {
                        row.add(new Field(field.toString(), true));
                        field.setLength(0);
                        quoted = false;
                        afterClosingQuote = false;
                        sawDelimiter = true;
                    } else if (ch == '\r' || ch == '\n') {
                        consumeLineFeedAfterCr(ch);
                        row.add(new Field(field.toString(), true));
                        return row;
                    } else if (Character.isWhitespace(ch)) {
                        // Tolerate trailing whitespace after a closing quote.
                    } else {
                        throw new IOException("Unexpected character after closing quote: '" + ch + "'");
                    }
                    continue;
                }
                if (ch == '"' && field.length() == 0 && !quoted) {
                    inQuotes = true;
                    quoted = true;
                } else if (ch == delimiter) {
                    row.add(new Field(field.toString(), quoted));
                    field.setLength(0);
                    quoted = false;
                    sawDelimiter = true;
                } else if (ch == '\r' || ch == '\n') {
                    consumeLineFeedAfterCr(ch);
                    if (!sawDelimiter && row.isEmpty() && field.length() == 0 && !quoted) {
                        // Skip completely empty line.
                        sawAnyChar = false;
                        continue;
                    }
                    row.add(new Field(field.toString(), quoted));
                    return row;
                } else {
                    field.append(ch);
                }
            }
        }

        private void consumeLineFeedAfterCr(char ch) throws IOException {
            if (ch == '\r') {
                int next = reader.read();
                if (next != -1 && next != '\n') {
                    reader.unread(next);
                }
            }
        }

        @Override
        public void close() throws IOException {
            reader.close();
        }
    }

    public static List<List<Field>> parseAll(String csv, char delimiter, boolean backslashEscape) throws IOException {
        List<List<Field>> rows = new ArrayList<>();
        try (CsvReader reader = new CsvReader(new StringReader(stripUtf8Bom(csv)), delimiter, backslashEscape)) {
            List<Field> row;
            while ((row = reader.nextRow()) != null) {
                rows.add(row);
            }
        }
        return rows;
    }

    public static String stripUtf8Bom(String text) {
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }

    /** BOM-based detection, else strict UTF-8 validation, else system default charset. */
    public static CharsetDetection detectCharset(byte[] sample) {
        if (startsWith(sample, 0x00, 0x00, 0xFE, 0xFF)) {
            return new CharsetDetection(StandardCharsets.UTF_32BE, "BOM UTF-32BE", 4);
        }
        if (startsWith(sample, 0xFF, 0xFE, 0x00, 0x00)) {
            return new CharsetDetection(StandardCharsets.UTF_32LE, "BOM UTF-32LE", 4);
        }
        if (startsWith(sample, 0xEF, 0xBB, 0xBF)) {
            return new CharsetDetection(StandardCharsets.UTF_8, "BOM UTF-8", 3);
        }
        if (startsWith(sample, 0xFE, 0xFF)) {
            return new CharsetDetection(StandardCharsets.UTF_16BE, "BOM UTF-16BE", 2);
        }
        if (startsWith(sample, 0xFF, 0xFE)) {
            return new CharsetDetection(StandardCharsets.UTF_16LE, "BOM UTF-16LE", 2);
        }
        try {
            StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(sample));
            return new CharsetDetection(StandardCharsets.UTF_8, "valid UTF-8 sample", 0);
        } catch (CharacterCodingException e) {
            return new CharsetDetection(Charset.defaultCharset(), "invalid UTF-8; system default", 0);
        }
    }

    private static boolean startsWith(byte[] data, int... prefix) {
        if (data.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if ((data[i] & 0xFF) != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    /** Trims headers; blank and duplicate names become unique col_N names. */
    public static List<String> sanitizeHeaders(List<String> rawHeaders) {
        List<String> result = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (int i = 0; i < rawHeaders.size(); i++) {
            String raw = rawHeaders.get(i);
            String trimmed = raw == null ? "" : raw.trim();
            String name = trimmed;
            if (name.isEmpty() || used.contains(name)) {
                String base = "col_" + (i + 1);
                name = base;
                int suffix = 2;
                while (used.contains(name)) {
                    name = base + "_" + suffix++;
                }
            }
            used.add(name);
            result.add(name);
        }
        return result;
    }

    private static final Pattern INTEGER = Pattern.compile("[+-]?\\d+");
    private static final Pattern DECIMAL = Pattern.compile("[+-]?(\\d+(\\.\\d+)?|\\.\\d+)");
    private static final Pattern SCIENTIFIC = Pattern.compile("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)[eE][+-]?\\d+");
    private static final Pattern ISO_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern ISO_TIME = Pattern.compile("\\d{2}:\\d{2}(:\\d{2}(\\.\\d{1,9})?)?");
    private static final Pattern ISO_TIMESTAMP =
            Pattern.compile("\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}(:\\d{2}(\\.\\d{1,9})?)?");
    private static final int MAX_DECIMAL_PRECISION = 100_000;

    /** Infers a column type from the first 1000 data rows (empty values within them are ignored). */
    public static Inference inferType(List<String> values, int maxRows) {
        int limit = Math.min(maxRows, values.size());
        boolean allBoolean = true;
        boolean allInteger = true;
        boolean allDecimal = true;
        boolean allScientificOrOverflow = true;
        boolean hasNonIntegerNumeric = false;
        boolean anyScientific = false;
        boolean anyIntegerOverflow = false;
        boolean allDate = true;
        boolean allTime = true;
        boolean allTimestamp = true;
        int maxIntegerDigits = 0;
        int maxFractionDigits = 0;
        int nonEmpty = 0;
        for (int i = 0; i < limit; i++) {
            String raw = values.get(i);
            if (raw == null || raw.isEmpty()) {
                continue;
            }
            nonEmpty++;
            String s = raw;
            if (!(s.equalsIgnoreCase("true") || s.equalsIgnoreCase("false"))) {
                allBoolean = false;
            }
            boolean integerSyntax = INTEGER.matcher(s).matches();
            boolean isInteger = integerSyntax && fitsLong(s);
            if (!isInteger) {
                allInteger = false;
            }
            if (integerSyntax && !isInteger) {
                anyIntegerOverflow = true;
            }
            boolean isDecimal = DECIMAL.matcher(s).matches();
            if (!isInteger && !isDecimal) {
                allDecimal = false;
            }
            if (!isInteger) {
                hasNonIntegerNumeric = true;
            }
            boolean isScientific = SCIENTIFIC.matcher(s).matches();
            if (!isScientific && !isInteger && !isDecimal) {
                allScientificOrOverflow = false;
            }
            if (isScientific) {
                hasNonIntegerNumeric = true;
                anyScientific = true;
            }
            if (isInteger || isDecimal) {
                String unsigned = s.startsWith("+") || s.startsWith("-") ? s.substring(1) : s;
                int dot = unsigned.indexOf('.');
                String intPart = dot < 0 ? unsigned : unsigned.substring(0, dot);
                String fracPart = dot < 0 ? "" : unsigned.substring(dot + 1);
                maxIntegerDigits = Math.max(maxIntegerDigits, intPart.length());
                maxFractionDigits = Math.max(maxFractionDigits, fracPart.length());
            }
            if (!(ISO_DATE.matcher(s).matches() && parsesDate(s))) {
                allDate = false;
            }
            if (!(ISO_TIME.matcher(s).matches() && parsesTime(s))) {
                allTime = false;
            }
            if (!(ISO_TIMESTAMP.matcher(s).matches() && parsesTimestamp(s))) {
                allTimestamp = false;
            }
        }
        if (nonEmpty == 0) {
            return new Inference(InferredType.VARCHAR, 0, 0);
        }
        if (allBoolean) {
            return new Inference(InferredType.BOOLEAN, 0, 0);
        }
        if (allInteger) {
            return new Inference(InferredType.BIGINT, 0, 0);
        }
        if (allDecimal && !anyScientific && !anyIntegerOverflow) {
            int precision = Math.max(1, maxIntegerDigits + maxFractionDigits);
            if (precision <= MAX_DECIMAL_PRECISION) {
                return new Inference(InferredType.DECIMAL, precision, maxFractionDigits);
            }
            return new Inference(InferredType.VARCHAR, 0, 0);
        }
        if (allScientificOrOverflow && (anyScientific || anyIntegerOverflow)) {
            return new Inference(InferredType.DOUBLE, 0, 0);
        }
        if (allDate) {
            return new Inference(InferredType.DATE, 0, 0);
        }
        if (allTime) {
            return new Inference(InferredType.TIME, 0, 0);
        }
        if (allTimestamp) {
            return new Inference(InferredType.TIMESTAMP, 0, 0);
        }
        return new Inference(InferredType.VARCHAR, 0, 0);
    }

    private static boolean fitsLong(String s) {
        try {
            Long.parseLong(s);
            return true;
        } catch (NumberFormatException e) {
            // Could still be a decimal without a dot; plan says integer overflow -> DOUBLE.
            return false;
        }
    }

    private static boolean parsesDate(String s) {
        try {
            LocalDate.parse(s, DateTimeFormatter.ISO_LOCAL_DATE);
            return true;
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    private static boolean parsesTime(String s) {
        try {
            LocalTime.parse(s, DateTimeFormatter.ISO_LOCAL_TIME);
            return true;
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    private static boolean parsesTimestamp(String s) {
        try {
            LocalDateTime.parse(s.replace(' ', 'T'), DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            return true;
        } catch (DateTimeParseException e) {
            return false;
        }
    }
}
