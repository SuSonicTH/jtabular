package net.weichware.jtable.io;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.TypeConverter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;

/**
 * Converts tokenized CSV fields to typed JDBC values using the wizard's column type and
 * optional date/time pattern. Unquoted empty fields are NULL; quoted empty fields are ''
 * for text types (VARCHAR/CHAR/CLOB) and NULL for non-text types.
 */
public final class CsvValueConverter {

    private CsvValueConverter() {
    }

    public static Object convert(CsvField field, CsvColumnConfig column) {
        return convert(field, column, CsvNumberFormat.defaults());
    }

    public static Object convert(CsvField field, CsvColumnConfig column, CsvNumberFormat numberFormat) {
        if (field == null) {
            return null;
        }
        CsvNumberFormat format = numberFormat == null ? CsvNumberFormat.defaults() : numberFormat;
        String value = field.value();
        if (value.isEmpty()) {
            if (!field.quoted()) {
                return null;
            }
            return column.type().isTextual() ? "" : null;
        }
        CsvTypeSpec.Base base = column.type().base();
        return switch (base) {
            case VARCHAR, CHAR -> {
                if (column.type().length() > 0 && value.length() > column.type().length()) {
                    throw new IllegalArgumentException("Value is too long for " + column.type().sql()
                            + " (max " + column.type().length() + " characters)");
                }
                yield value;
            }
            case CLOB -> value;
            case BOOLEAN -> TypeConverter.parseBoolean(value);
            case INTEGER -> checkedInteger(TypeConverter.parseInteger(format.normalize(value),
                    DisplayFormats.defaults()), Integer.MIN_VALUE, Integer.MAX_VALUE, column.type().sql());
            case SMALLINT -> checkedInteger(TypeConverter.parseInteger(format.normalize(value),
                    DisplayFormats.defaults()), Short.MIN_VALUE, Short.MAX_VALUE, column.type().sql());
            case BIGINT -> TypeConverter.parseInteger(format.normalize(value), DisplayFormats.defaults());
            case DECIMAL -> checkedDecimal(TypeConverter.parseDecimal(format.normalize(value),
                    DisplayFormats.defaults()), column.type());
            case DOUBLE_PRECISION -> TypeConverter.parseDouble(format.normalize(value),
                    DisplayFormats.defaults());
            case DATE -> parseDate(value, column.formatPattern());
            case TIME -> parseTime(value, column.formatPattern());
            case TIMESTAMP -> parseTimestamp(value, column.formatPattern());
            case BLOB -> throw new IllegalArgumentException(
                    "BLOB columns cannot be imported from CSV text; choose VARCHAR or CLOB");
        };
    }


    /**
     * Converts a CSV field for append-import into an existing target column, applying the
     * target's type/length/precision constraints while keeping CSV quoted/unquoted empty
     * semantics and the wizard's optional date/time pattern.
     */
    public static Object convertToTarget(CsvField field, CsvColumnConfig sourceConfig,
                                         net.weichware.jtable.model.ColumnMeta target) {
        return convertToTarget(field, sourceConfig, target, CsvNumberFormat.defaults());
    }

    public static Object convertToTarget(CsvField field, CsvColumnConfig sourceConfig,
                                         net.weichware.jtable.model.ColumnMeta target,
                                         CsvNumberFormat numberFormat) {
        if (field == null) {
            return null;
        }
        CsvNumberFormat format = numberFormat == null ? CsvNumberFormat.defaults() : numberFormat;
        String value = field.value();
        net.weichware.jtable.model.DataCategory category = target.category();
        boolean textual = category == net.weichware.jtable.model.DataCategory.TEXT
                || (category == net.weichware.jtable.model.DataCategory.LOB && !target.isBlob());
        if (value.isEmpty()) {
            if (!field.quoted()) {
                return null;
            }
            return textual ? "" : null;
        }
        return switch (category) {
            case TEXT -> {
                if ((target.isClob() || target.typeName().toUpperCase(Locale.ROOT).contains("VARBINARY"))) {
                    yield value;
                }
                if (target.size() > 0 && target.size() < 1_000_000_000 && value.length() > target.size()) {
                    throw new IllegalArgumentException("Value is too long for " + target.displayType()
                            + " (max " + target.size() + " characters)");
                }
                yield value;
            }
            case LOB -> {
                if (target.isBlob()) {
                    throw new IllegalArgumentException(
                            "BLOB target columns cannot be imported from text; map to a text/numeric column");
                }
                yield value;
            }
            case BOOLEAN -> TypeConverter.parseBoolean(value);
            case INTEGER -> {
                Long parsed = TypeConverter.parseInteger(format.normalize(value), DisplayFormats.defaults());
                String type = target.typeName().toUpperCase(Locale.ROOT).trim();
                if (type.equals("SMALLINT") || type.equals("INT2")) {
                    yield checkedInteger(parsed, Short.MIN_VALUE, Short.MAX_VALUE, "SMALLINT");
                }
                if (type.equals("TINYINT")) {
                    yield checkedInteger(parsed, Byte.MIN_VALUE, Byte.MAX_VALUE, "TINYINT");
                }
                if (type.equals("INTEGER") || type.equals("INT") || type.equals("INT4")) {
                    yield checkedInteger(parsed, Integer.MIN_VALUE, Integer.MAX_VALUE, "INTEGER");
                }
                yield parsed;
            }
            case DECIMAL -> {
                BigDecimal parsed = TypeConverter.parseDecimal(format.normalize(value),
                        DisplayFormats.defaults());
                int precision = target.size() > 0 ? target.size() : 100_000;
                int scale = Math.max(0, target.decimalDigits());
                yield checkedDecimal(parsed, new CsvTypeSpec(CsvTypeSpec.Base.DECIMAL, 0, precision, scale));
            }
            case FLOAT -> TypeConverter.parseDouble(format.normalize(value), DisplayFormats.defaults());
            case DATE -> parseDate(value, sourceConfig.formatPattern());
            case TIME -> parseTime(value, sourceConfig.formatPattern());
            case TIMESTAMP -> parseTimestamp(value, sourceConfig.formatPattern());
            case TIMESTAMP_TZ -> TypeConverter.parseNonNull(value,
                    net.weichware.jtable.model.DataCategory.TIMESTAMP_TZ, DisplayFormats.defaults());
            case BINARY, JSON, OTHER -> throw new IllegalArgumentException(
                    "Target column " + target.displayType() + " cannot be imported from CSV text");
        };
    }

    private static Long checkedInteger(Long value, long min, long max, String type) {
        if (value == null) {
            return null;
        }
        if (value < min || value > max) {
            throw new IllegalArgumentException("Value " + value + " is out of range for " + type
                    + " (" + min + ".." + max + ")");
        }
        return value;
    }

    private static BigDecimal checkedDecimal(BigDecimal value, CsvTypeSpec type) {
        if (value == null) {
            return null;
        }
        BigDecimal scaled;
        try {
            scaled = value.setScale(type.scale(), java.math.RoundingMode.UNNECESSARY);
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("Value " + value.toPlainString() + " has more than "
                    + type.scale() + " fractional digit(s) for " + type.sql());
        }
        if (scaled.precision() > type.precision()) {
            throw new IllegalArgumentException("Value " + value.toPlainString() + " exceeds precision "
                    + type.precision() + " for " + type.sql());
        }
        return value;
    }

    public static void validateFormatPattern(CsvColumnConfig column) {
        String pattern = column.formatPattern();
        CsvTypeSpec.Base base = column.type().base();
        boolean temporal = base == CsvTypeSpec.Base.DATE || base == CsvTypeSpec.Base.TIME
                || base == CsvTypeSpec.Base.TIMESTAMP;
        if (!temporal && !pattern.isBlank()) {
            throw new IllegalArgumentException("Format pattern is only supported for DATE, TIME and TIMESTAMP columns");
        }
        if (!pattern.isBlank()) {
            try {
                DateTimeFormatter.ofPattern(net.weichware.jtable.model.TypeConverter.strictPattern(pattern));
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("Invalid format pattern \"" + pattern + "\": " + e.getMessage());
            }
        }
    }

    private static DateTimeFormatter strictFormatter(String pattern) {
        return net.weichware.jtable.model.TypeConverter.strictFormatter(pattern,
                net.weichware.jtable.config.DisplayDefaults.KEY_DATE_FORMAT);
    }

    private static LocalDate parseDate(String value, String pattern) {
        if (pattern == null || pattern.isBlank()) {
            try {
                return LocalDate.parse(value, DateTimeFormatter.ISO_LOCAL_DATE);
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException("Expected ISO date yyyy-MM-dd, got: " + value);
            }
        }
        try {
            return LocalDate.parse(value, strictFormatter(pattern));
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Expected date matching pattern \"" + pattern + "\", got: " + value);
        }
    }

    private static LocalTime parseTime(String value, String pattern) {
        if (pattern == null || pattern.isBlank()) {
            try {
                return LocalTime.parse(value, DateTimeFormatter.ISO_LOCAL_TIME);
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException("Expected ISO time HH:mm[:ss[.fraction]], got: " + value);
            }
        }
        try {
            return LocalTime.parse(value, strictFormatter(pattern));
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Expected time matching pattern \"" + pattern + "\", got: " + value);
        }
    }

    private static LocalDateTime parseTimestamp(String value, String pattern) {
        if (pattern == null || pattern.isBlank()) {
            try {
                String normalized = value.indexOf(' ') > 0
                        ? value.substring(0, value.indexOf(' ')) + "T" + value.substring(value.indexOf(' ') + 1)
                        : value;
                return LocalDateTime.parse(normalized, DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException(
                        "Expected ISO timestamp yyyy-MM-dd[T| ]HH:mm[:ss[.fraction]], got: " + value);
            }
        }
        try {
            return LocalDateTime.parse(value, strictFormatter(pattern));
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(
                    "Expected timestamp matching pattern \"" + pattern + "\", got: " + value);
        }
    }

    /** Human-readable preview conversion; parse failures display the raw value. */
    public static String previewText(CsvField field, CsvColumnConfig column) {
        return previewText(field, column, CsvNumberFormat.defaults());
    }

    public static String previewText(CsvField field, CsvColumnConfig column, CsvNumberFormat numberFormat) {
        try {
            Object value = convert(field, column, numberFormat);
            if (value == null) {
                return "";
            }
            if (value instanceof BigDecimal decimal) {
                return decimal.toPlainString();
            }
            if (value instanceof Boolean bool) {
                return bool ? "true" : "false";
            }
            return value.toString();
        } catch (RuntimeException e) {
            return field.value();
        }
    }

    public static DataCategory category(CsvTypeSpec type) {
        return type.category();
    }
}
