package net.weichware.jtable.diff;

import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.TypeConverter;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZonedDateTime;
import java.util.Base64;
import java.util.Locale;

/**
 * Pure canonical value conversion shared by values, keys and display comparison. Canonical
 * numbers are plain decimals without exponent or trailing fractional zeros; temporal values
 * use one deterministic representation; binary values use standard Base64.
 */
public final class DiffValueNormalizer {

    private DiffValueNormalizer() {
    }

    public static String canonical(Object raw, ColumnMeta column) {
        if (raw == null) {
            return null;
        }
        Object value = raw;
        if (value instanceof CharSequence chars) {
            value = chars.toString();
        }
        if (value instanceof Clob clob) {
            try {
                String text = clob.getSubString(1, (int) Math.min(Integer.MAX_VALUE, clob.length()));
                return text;
            } catch (SQLException e) {
                throw new IllegalArgumentException("Could not read CLOB value: " + e.getMessage(), e);
            }
        }
        if (value instanceof Blob blob) {
            try {
                byte[] bytes = blob.getBytes(1, (int) Math.min(Integer.MAX_VALUE, blob.length()));
                return Base64.getEncoder().encodeToString(bytes);
            } catch (SQLException e) {
                throw new IllegalArgumentException("Could not read BLOB value: " + e.getMessage(), e);
            }
        }
        DataCategory category = categoryOf(value, column);
        return switch (category) {
            case INTEGER, DECIMAL, FLOAT -> canonicalNumber(value);
            case BOOLEAN -> canonicalBoolean(value);
            case DATE, TIME, TIMESTAMP, TIMESTAMP_TZ -> canonicalTemporal(value);
            case BINARY, LOB -> canonicalBinaryOrLob(value, column);
            case TEXT, JSON, OTHER -> canonicalText(raw, value);
        };
    }

    /** True when the value should follow the TEXT branch of the comparison pipeline. */
    public static boolean isTextValue(Object raw, ColumnMeta column) {
        if (raw == null) {
            return column != null && (column.category() == DataCategory.TEXT || column.isClob());
        }
        if (raw instanceof String || raw instanceof CharSequence || raw instanceof Clob) {
            return column == null || column.category() == DataCategory.TEXT || column.category() == DataCategory.JSON
                    || column.category() == DataCategory.OTHER || column.isClob();
        }
        return false;
    }

    public static boolean isTextColumn(ColumnMeta column) {
        return column != null && (column.category() == DataCategory.TEXT
                || column.category() == DataCategory.JSON || column.category() == DataCategory.OTHER
                || column.isClob());
    }

    private static DataCategory categoryOf(Object value, ColumnMeta column) {
        if (column != null) {
            if (column.category() == DataCategory.TEXT) {
                return DataCategory.TEXT;
            }
            if (column.isClob()) {
                return value instanceof byte[] ? DataCategory.BINARY : DataCategory.TEXT;
            }
            if (column.isBlob() || column.category() == DataCategory.BINARY) {
                return DataCategory.BINARY;
            }
            if (column.category().isNumeric()) {
                return column.category();
            }
            if (column.category().isTemporal()) {
                return column.category();
            }
            if (column.category() == DataCategory.BOOLEAN) {
                return DataCategory.BOOLEAN;
            }
        }
        if (value instanceof Number) {
            return DataCategory.DECIMAL;
        }
        if (value instanceof Boolean) {
            return DataCategory.BOOLEAN;
        }
        if (value instanceof byte[] || value instanceof ByteBuffer) {
            return DataCategory.BINARY;
        }
        if (value instanceof java.sql.Date || value instanceof LocalDate) {
            return DataCategory.DATE;
        }
        if (value instanceof java.sql.Time || value instanceof LocalTime || value instanceof OffsetTime) {
            return DataCategory.TIME;
        }
        if (value instanceof java.sql.Timestamp || value instanceof LocalDateTime) {
            return DataCategory.TIMESTAMP;
        }
        if (value instanceof Instant || value instanceof OffsetDateTime || value instanceof ZonedDateTime) {
            return DataCategory.TIMESTAMP_TZ;
        }
        if (value instanceof byte[]) {
            return DataCategory.BINARY;
        }
        return DataCategory.TEXT;
    }

    private static String canonicalText(Object original, Object converted) {
        if (original instanceof Clob) {
            return (String) converted;
        }
        if (converted instanceof String s) {
            return s;
        }
        return String.valueOf(converted);
    }

    public static String canonicalNumber(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Boolean bool) {
            return bool ? "true" : "false";
        }
        if (value instanceof BigDecimal decimal) {
            return normalizeDecimal(decimal);
        }
        if (value instanceof BigInteger integer) {
            return integer.toString();
        }
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
            return Long.toString(((Number) value).longValue());
        }
        if (value instanceof Float || value instanceof Double) {
            double d = ((Number) value).doubleValue();
            if (Double.isNaN(d)) {
                return "NaN";
            }
            if (Double.isInfinite(d)) {
                return d > 0 ? "Infinity" : "-Infinity";
            }
            return normalizeDecimal(BigDecimal.valueOf(d));
        }
        if (value instanceof Number number) {
            try {
                return normalizeDecimal(new BigDecimal(number.toString()));
            } catch (NumberFormatException e) {
                double d = number.doubleValue();
                if (Double.isNaN(d)) {
                    return "NaN";
                }
                if (Double.isInfinite(d)) {
                    return d > 0 ? "Infinity" : "-Infinity";
                }
                return normalizeDecimal(BigDecimal.valueOf(d));
            }
        }
        String text = String.valueOf(value).trim();
        if (text.equalsIgnoreCase("NaN")) {
            return "NaN";
        }
        if (text.equalsIgnoreCase("Infinity") || text.equals("+Infinity")) {
            return "Infinity";
        }
        if (text.equals("-Infinity")) {
            return "-Infinity";
        }
        try {
            return normalizeDecimal(new BigDecimal(text));
        } catch (NumberFormatException e) {
            return text;
        }
    }

    public static String normalizeDecimal(BigDecimal value) {
        if (value == null) {
            return null;
        }
        if (value.signum() == 0) {
            return "0";
        }
        BigDecimal stripped = value.stripTrailingZeros();
        if (stripped.scale() < 0) {
            stripped = stripped.setScale(0);
        }
        return stripped.toPlainString();
    }

    private static String canonicalBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool ? "true" : "false";
        }
        String text = String.valueOf(value).trim().toLowerCase(Locale.ROOT);
        if ("true".equals(text) || "1".equals(text) || "yes".equals(text)) {
            return "true";
        }
        if ("false".equals(text) || "0".equals(text) || "no".equals(text)) {
            return "false";
        }
        return text;
    }

    private static String canonicalTemporal(Object value) {
        Object normalized = TypeConverter.normalize(value);
        if (normalized == null) {
            return null;
        }
        if (normalized instanceof Instant instant) {
            return formatInstant(instant);
        }
        if (normalized instanceof OffsetDateTime offset) {
            return formatInstant(offset.toInstant());
        }
        if (normalized instanceof ZonedDateTime zoned) {
            return formatInstant(zoned.toInstant());
        }
        if (normalized instanceof LocalDateTime local) {
            return formatLocalDateTime(local);
        }
        if (normalized instanceof LocalDate date) {
            return date.toString();
        }
        if (normalized instanceof LocalTime time) {
            return formatLocalTime(time);
        }
        if (normalized instanceof OffsetTime offsetTime) {
            return formatLocalTime(offsetTime.toLocalTime()) + offsetTime.getOffset();
        }
        // java.sql.Timestamp that was not converted by TypeConverter.normalize (e.g. subclass).
        if (normalized instanceof java.sql.Timestamp ts) {
            return formatLocalDateTime(ts.toLocalDateTime());
        }
        if (normalized instanceof java.util.Date date) {
            return formatInstant(date.toInstant());
        }
        return normalized.toString();
    }

    public static String formatInstant(Instant instant) {
        return formatLocalDateTime(LocalDateTime.ofInstant(instant, java.time.ZoneOffset.UTC)) + "Z";
    }

    public static String formatLocalDateTime(LocalDateTime value) {
        return value.toLocalDate() + "T" + formatLocalTime(value.toLocalTime());
    }

    public static String formatLocalTime(LocalTime value) {
        StringBuilder out = new StringBuilder();
        pad2(out, value.getHour());
        out.append(':');
        pad2(out, value.getMinute());
        out.append(':');
        pad2(out, value.getSecond());
        int nanos = value.getNano();
        if (nanos > 0) {
            String fraction = String.format(Locale.ROOT, "%09d", nanos);
            int end = fraction.length();
            while (end > 0 && fraction.charAt(end - 1) == '0') {
                end--;
            }
            if (end > 0) {
                out.append('.').append(fraction, 0, end);
            }
        }
        return out.toString();
    }

    private static void pad2(StringBuilder out, int value) {
        if (value < 10) {
            out.append('0');
        }
        out.append(value);
    }

    private static String canonicalBinaryOrLob(Object value, ColumnMeta column) {
        if (value instanceof byte[] bytes) {
            return Base64.getEncoder().encodeToString(bytes);
        }
        if (value instanceof ByteBuffer buffer) {
            ByteBuffer copy = buffer.slice();
            byte[] bytes = new byte[copy.remaining()];
            copy.get(bytes);
            return Base64.getEncoder().encodeToString(bytes);
        }
        if (value instanceof String text) {
            return text;
        }
        if (column != null && column.isText()) {
            return String.valueOf(value);
        }
        return String.valueOf(value);
    }
}
