package net.weichware.jtable.model;

import net.weichware.jtable.config.DisplayDefaults;
import net.weichware.jtable.config.DisplayFormats;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.sql.Time;
import java.sql.Timestamp;
import java.text.DecimalFormat;
import java.text.ParsePosition;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Typed parsing, JDBC value normalization, canonical filter keys and display formatting.
 * Parsing never silently coerces invalid input: failures throw {@link IllegalArgumentException}
 * with a user-presentable message.
 */
public final class TypeConverter {

    private TypeConverter() {
    }

    /**
     * Parses editor/CSV input for a column. Empty text stores {@code ""} for text columns;
     * empty input for non-text types stores SQL NULL.
     */
    public static Object parseForColumn(String input, ColumnMeta column, DisplayFormats formats) {
        if (input == null) {
            return null;
        }
        if (column.category() == DataCategory.TEXT) {
            return input;
        }
        if (input.isEmpty() || input.trim().isEmpty()) {
            return null;
        }
        return parseNonNull(input, column.category(), formats);
    }

    /** Parses a non-empty value for a category. */
    public static Object parseNonNull(String input, DataCategory category, DisplayFormats formats) {
        DisplayFormats effective = formats == null ? DisplayFormats.defaults() : formats;
        String text = input == null ? "" : input;
        return switch (category) {
            case TEXT -> text;
            case BOOLEAN -> parseBoolean(text);
            case INTEGER -> parseInteger(text, effective);
            case DECIMAL -> parseDecimal(text, effective);
            case FLOAT -> parseDouble(text, effective);
            case DATE -> parseDate(text.trim(), effective);
            case TIME -> parseTime(text.trim(), effective);
            case TIMESTAMP -> parseTimestamp(text.trim(), effective);
            case TIMESTAMP_TZ -> parseTimestampTz(text.trim(), effective);
            case BINARY, LOB, JSON, OTHER -> throw new IllegalArgumentException(
                    "Values of this type cannot be edited as plain text");
        };
    }

    public static Boolean parseBoolean(String input) {
        String s = input.trim().toLowerCase(Locale.ROOT);
        return switch (s) {
            case "true", "yes", "1" -> Boolean.TRUE;
            case "false", "no", "0" -> Boolean.FALSE;
            default -> throw new IllegalArgumentException("Expected a boolean (true/false/yes/no/1/0), got: " + input);
        };
    }

    public static Long parseInteger(String input, DisplayFormats formats) {
        BigDecimal value = parseNumber(input, formats);
        try {
            BigDecimal stripped = value.stripTrailingZeros();
            if (stripped.scale() > 0) {
                throw new IllegalArgumentException("Expected an integer, got: " + input);
            }
            return stripped.longValueExact();
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("Integer is out of range for BIGINT: " + input);
        }
    }

    public static BigDecimal parseDecimal(String input, DisplayFormats formats) {
        return parseNumber(input, formats);
    }

    public static Double parseDouble(String input, DisplayFormats formats) {
        String trimmed = input.trim();
        if (trimmed.equalsIgnoreCase("NaN")) {
            return Double.NaN;
        }
        if (trimmed.equalsIgnoreCase("Infinity") || trimmed.equalsIgnoreCase("+Infinity")) {
            return Double.POSITIVE_INFINITY;
        }
        if (trimmed.equalsIgnoreCase("-Infinity")) {
            return Double.NEGATIVE_INFINITY;
        }
        return parseNumber(trimmed, formats).doubleValue();
    }

    private static BigDecimal parseNumber(String input, DisplayFormats formats) {
        String trimmed = input.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Expected a number, got empty input");
        }
        try {
            return new BigDecimal(trimmed);
        } catch (NumberFormatException ignored) {
            // Try locale decimal separator then configured DecimalFormat pattern.
        }
        DisplayFormats effective = formats == null ? DisplayFormats.defaults() : formats;
        char decimalSeparator = java.text.DecimalFormatSymbols.getInstance(effective.locale()).getDecimalSeparator();
        if (decimalSeparator != '.' && trimmed.indexOf('.') < 0 && trimmed.indexOf(decimalSeparator) >= 0) {
            String converted = trimmed.replace(decimalSeparator, '.');
            try {
                return new BigDecimal(converted);
            } catch (NumberFormatException ignored) {
                // fall through to configured pattern
            }
        }
        DecimalFormat df = effective.decimalFormat();
        df.setParseBigDecimal(true);
        ParsePosition position = new ParsePosition(0);
        Number parsed;
        try {
            parsed = df.parse(trimmed, position);
        } catch (RuntimeException e) {
            parsed = null;
        }
        if (parsed == null || position.getErrorIndex() >= 0 || position.getIndex() != trimmed.length()) {
            throw new IllegalArgumentException("Expected a number, got: " + input);
        }
        if (parsed instanceof BigDecimal bd) {
            return bd;
        }
        return new BigDecimal(parsed.toString());
    }

    private static LocalDate parseDate(String input, DisplayFormats formats) {
        try {
            return LocalDate.parse(input, DateTimeFormatter.ISO_LOCAL_DATE);
        } catch (DateTimeParseException ignored) {
            // Try configured display pattern.
        }
        try {
            return LocalDate.parse(input, strictFormatter(formats.get(DisplayDefaults.KEY_DATE_FORMAT),
                    DisplayDefaults.KEY_DATE_FORMAT));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Expected a date (ISO or pattern), got: " + input);
        }
    }

    private static LocalTime parseTime(String input, DisplayFormats formats) {
        try {
            return LocalTime.parse(input, DateTimeFormatter.ISO_LOCAL_TIME);
        } catch (DateTimeParseException ignored) {
            // Try configured display pattern.
        }
        try {
            return LocalTime.parse(input, strictFormatter(formats.get(DisplayDefaults.KEY_TIME_FORMAT),
                    DisplayDefaults.KEY_TIME_FORMAT));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Expected a time (ISO or pattern), got: " + input);
        }
    }

    private static LocalDateTime parseTimestamp(String input, DisplayFormats formats) {
        try {
            return LocalDateTime.parse(input, DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        } catch (DateTimeParseException ignored) {
            // space-separated ISO
        }
        int space = input.indexOf(' ');
        if (space > 0) {
            try {
                return LocalDateTime.parse(input.substring(0, space) + "T" + input.substring(space + 1),
                        DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            } catch (DateTimeParseException ignored) {
                // fall through
            }
        }
        try {
            DateTimeFormatter formatter = strictFormatter(formats.get(DisplayDefaults.KEY_TIMESTAMP_FORMAT),
                    DisplayDefaults.KEY_TIMESTAMP_FORMAT);
            return LocalDateTime.parse(input, formatter);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Expected a timestamp (ISO or pattern), got: " + input);
        }
    }

    private static OffsetDateTime parseTimestampTz(String input, DisplayFormats formats) {
        try {
            return OffsetDateTime.parse(input, DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        } catch (DateTimeParseException ignored) {
            // Try configured display pattern.
        }
        try {
            DateTimeFormatter formatter = strictFormatter(formats.get(DisplayDefaults.KEY_TIMESTAMP_TZ_FORMAT),
                    DisplayDefaults.KEY_TIMESTAMP_TZ_FORMAT);
            return OffsetDateTime.parse(input, formatter);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Expected a timestamp with time zone (ISO or pattern), got: " + input);
        }
    }

    /**
     * Builds a strict parser for a display pattern. Unquoted pattern letter {@code y}
     * (year-of-era) is normalized to {@code u} (proleptic year) so strict resolution works
     * with common user patterns like {@code yyyy-MM-dd} and rejects invalid dates such as
     * February 30 instead of silently clamping them.
     */
    public static DateTimeFormatter strictFormatter(String pattern, String builtInKey) {
        try {
            return DateTimeFormatter.ofPattern(strictPattern(pattern)).withResolverStyle(ResolverStyle.STRICT);
        } catch (RuntimeException e) {
            return DateTimeFormatter.ofPattern(DisplayDefaults.BUILT_IN.get(builtInKey))
                    .withResolverStyle(ResolverStyle.STRICT);
        }
    }

    public static String strictPattern(String pattern) {
        StringBuilder out = new StringBuilder(pattern.length());
        boolean inQuote = false;
        for (int i = 0; i < pattern.length(); i++) {
            char ch = pattern.charAt(i);
            if (ch == '\'') {
                if (i + 1 < pattern.length() && pattern.charAt(i + 1) == '\'' && !inQuote) {
                    out.append("''");
                    i++;
                    continue;
                }
                inQuote = !inQuote;
                out.append(ch);
            } else if (!inQuote && ch == 'y') {
                out.append('u');
            } else {
                out.append(ch);
            }
        }
        return out.toString();
    }

    /** Normalizes JDBC temporal classes to java.time values and leaves other values typed. */
    public static Object normalize(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof java.sql.Date date) {
            return date.toLocalDate();
        }
        if (raw instanceof Time time) {
            return time.toLocalTime();
        }
        if (raw instanceof Timestamp timestamp) {
            return timestamp.toLocalDateTime();
        }
        return raw;
    }

    /** Stable key for matching selected filter values against fetched distinct/result rows. */
    public static String canonicalKey(Object raw) {
        Object value = normalize(raw);
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal decimal) {
            BigDecimal normalized = decimal.stripTrailingZeros();
            if (normalized.signum() == 0) {
                return "0";
            }
            return normalized.toPlainString();
        }
        if (value instanceof BigInteger integer) {
            return integer.toString();
        }
        if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte) {
            return BigInteger.valueOf(((Number) value).longValue()).toString();
        }
        if (value instanceof Number number) {
            double d = number.doubleValue();
            if (Double.isNaN(d)) {
                return "NaN";
            }
            if (Double.isInfinite(d)) {
                return d > 0 ? "Infinity" : "-Infinity";
            }
            return BigDecimal.valueOf(d).stripTrailingZeros().toPlainString();
        }
        if (value instanceof byte[] bytes) {
            return HexFormat.of().formatHex(bytes);
        }
        if (value instanceof Boolean bool) {
            return bool ? "true" : "false";
        }
        return value.toString();
    }

    /** Renders a raw JDBC/grid value according to the effective display formats. */
    public static String formatForDisplay(Object raw, ColumnMeta column, DisplayFormats formats) {
        DisplayFormats effective = formats == null ? DisplayFormats.defaults() : formats;
        Object value = normalize(raw);
        if (value == null) {
            return effective.nullDisplay();
        }
        DataCategory category = column == null ? DataCategory.OTHER : column.category();
        return switch (category) {
            case INTEGER, DECIMAL, FLOAT -> formatNumber(value, effective);
            case BOOLEAN -> ((Boolean) value)
                    ? effective.get(DisplayDefaults.KEY_BOOLEAN_TRUE)
                    : effective.get(DisplayDefaults.KEY_BOOLEAN_FALSE);
            case DATE -> value instanceof LocalDate date ? effective.formatDate(date) : value.toString();
            case TIME -> value instanceof LocalTime time ? effective.formatTime(time) : value.toString();
            case TIMESTAMP -> value instanceof LocalDateTime ts ? effective.formatTimestamp(ts) : value.toString();
            case TIMESTAMP_TZ -> value instanceof OffsetDateTime ts
                    ? effective.formatTimestampTz(ts) : value.toString();
            case LOB, BINARY -> formatLobSummary(value, column);
            case TEXT, JSON, OTHER -> value.toString();
        };
    }

    private static String formatNumber(Object value, DisplayFormats formats) {
        try {
            if (value instanceof BigDecimal decimal) {
                return formats.formatDecimal(decimal);
            }
            if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long
                    || value instanceof BigInteger) {
                return formats.formatDecimal(new BigDecimal(value.toString()));
            }
            double d = ((Number) value).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                return Double.toString(d);
            }
            return formats.formatDecimal(BigDecimal.valueOf(d));
        } catch (RuntimeException e) {
            return value.toString();
        }
    }

    private static String formatLobSummary(Object value, ColumnMeta column) {
        String label;
        String unit;
        if (column != null && column.isClob()) {
            label = "CLOB";
            unit = "chars";
        } else if (column != null && column.isBinary()) {
            label = "BINARY";
            unit = "bytes";
        } else {
            label = "BLOB";
            unit = "bytes";
        }
        if (value instanceof Number number) {
            return "[" + label + " " + number.longValue() + " " + unit + "]";
        }
        if (value instanceof byte[] bytes) {
            return "[" + label + " " + bytes.length + " " + unit + "]";
        }
        if (value instanceof CharSequence chars) {
            return "[" + label + " " + chars.length() + " chars]";
        }
        return "[" + label + "]";
    }

    /** Simple hex dump helper for diagnostics/tests (never used for grid content). */
    public static String bytesSummary(byte[] bytes) {
        return "[BLOB " + bytes.length + " bytes]";
    }

    /** Unused but retained for callers needing raw UTF-8 canonical bytes. */
    public static byte[] utf8(String value) {
        return value == null ? new byte[0] : ByteBuffer.wrap(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)).array();
    }
}
