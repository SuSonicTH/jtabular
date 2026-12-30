package net.weichware.jtable.io;

import net.weichware.jtable.model.TypeConverter;

import java.sql.Blob;
import java.sql.SQLException;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Locale;

/** Converts a source cell into the text or binary value written by fixed-width export. */
final class FixedWidthExportValues {

    private FixedWidthExportValues() {
    }

    static FixedWidthValue forColumn(Object raw, FixedWidthColumn column, boolean formattedValues) {
        return forColumn(raw, column, formattedValues, "");
    }

    static FixedWidthValue forColumn(Object raw, FixedWidthColumn column, boolean formattedValues,
                                     String numericPattern) {
        if (column.binary()) {
            if (raw == null) {
                return FixedWidthValue.binary(null);
            }
            if (raw instanceof byte[] bytes) {
                return FixedWidthValue.binary(bytes);
            }
            if (raw instanceof Blob blob) {
                try {
                    long length = blob.length();
                    if (length > Integer.MAX_VALUE) {
                        throw new FixedWidthException("BLOB value is too large for fixed-width export");
                    }
                    return FixedWidthValue.binary(blob.getBytes(1, (int) length));
                } catch (SQLException e) {
                    throw new FixedWidthException("Could not read BLOB value: " + e.getMessage(), e);
                }
            }
            throw new FixedWidthException("Column \"" + column.name()
                    + "\": BLOB specification requires a binary value");
        }
        if (raw == null) {
            return FixedWidthValue.text(null);
        }
        // Fixed-width serialization always honors the specification's date/time pattern;
        // the formatted flag only adds type normalization for non-temporal values.
        String text;
        if (isTemporal(column)) {
            text = specText(raw, column);
        } else if (numericPattern != null && !numericPattern.isBlank() && isInteger(column)) {
            text = formatNumeric(raw, column, numericPattern);
        } else if (formattedValues) {
            text = specText(raw, column);
        } else {
            text = ExportService.rawText(raw);
        }
        return FixedWidthValue.text(text);
    }

    private static boolean isInteger(FixedWidthColumn column) {
        CsvTypeSpec.Base base = column.type().base();
        return base == CsvTypeSpec.Base.INTEGER || base == CsvTypeSpec.Base.BIGINT
                || base == CsvTypeSpec.Base.SMALLINT;
    }

    private static String formatNumeric(Object raw, FixedWidthColumn column, String pattern) {
        Object value = TypeConverter.normalize(raw);
        if (!(value instanceof Number number)) {
            return specText(raw, column);
        }
        DecimalFormat format = new DecimalFormat(pattern, DecimalFormatSymbols.getInstance(Locale.ROOT));
        return format.format(number);
    }

    private static boolean isTemporal(FixedWidthColumn column) {
        CsvTypeSpec.Base base = column.type().base();
        return base == CsvTypeSpec.Base.DATE || base == CsvTypeSpec.Base.TIME
                || base == CsvTypeSpec.Base.TIMESTAMP;
    }

    private static String specText(Object raw, FixedWidthColumn column) {
        Object value = TypeConverter.normalize(raw);
        CsvTypeSpec.Base base = column.type().base();
        String pattern = column.formatPattern();
        return switch (base) {
            case DATE -> {
                LocalDate date;
                if (value instanceof LocalDate d) {
                    date = d;
                } else if (value instanceof String s) {
                    date = CsvTemporalFormat.parseDate(s, pattern);
                } else {
                    throw typeFailure(column, value, "DATE");
                }
                yield CsvTemporalFormat.formatDate(date, pattern);
            }
            case TIME -> {
                LocalTime time;
                if (value instanceof LocalTime t) {
                    time = t;
                } else if (value instanceof String s) {
                    time = CsvTemporalFormat.parseTime(s, pattern);
                } else {
                    throw typeFailure(column, value, "TIME");
                }
                yield CsvTemporalFormat.formatTime(time, pattern);
            }
            case TIMESTAMP -> {
                LocalDateTime timestamp;
                if (value instanceof LocalDateTime ts) {
                    timestamp = ts;
                } else if (value instanceof String s) {
                    timestamp = CsvTemporalFormat.parseTimestamp(s, pattern);
                } else {
                    throw typeFailure(column, value, "TIMESTAMP");
                }
                yield CsvTemporalFormat.formatTimestamp(timestamp, pattern);
            }
            case VARCHAR, CHAR, CLOB, BOOLEAN, INTEGER, BIGINT, SMALLINT, DECIMAL, DOUBLE_PRECISION -> {
                String text = ExportService.rawText(raw);
                try {
                    Object converted = CsvValueConverter.convert(new CsvField(text, false),
                            column.asCsvColumn(), CsvNumberFormat.defaults());
                    yield converted == null ? null : ExportService.rawText(converted);
                } catch (IllegalArgumentException e) {
                    throw new FixedWidthException("Column \"" + column.name() + "\": " + e.getMessage(), e);
                }
            }
            case BLOB -> throw new FixedWidthException("Column \"" + column.name()
                    + "\": BLOB values require raw bytes");
        };
    }

    private static FixedWidthException typeFailure(FixedWidthColumn column, Object value, String expected) {
        return new FixedWidthException("Column \"" + column.name() + "\": expected a " + expected
                + " value, got " + value.getClass().getSimpleName());
    }
}
