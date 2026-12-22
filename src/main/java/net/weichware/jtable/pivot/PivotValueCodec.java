package net.weichware.jtable.pivot;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.TypeConverter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;

/** Conversion between canonical filter keys, condition literal text and typed JDBC values. */
final class PivotValueCodec {

    private PivotValueCodec() {
    }

    /** Decodes a canonical filter key back into the typed value for the column. */
    static Object decodeCanonical(String canonical, ColumnMeta column) {
        if (canonical == null) {
            return null;
        }
        if (column == null) {
            return canonical;
        }
        DataCategory category = column.category();
        try {
            return switch (category) {
                case TEXT, JSON, OTHER -> canonical;
                case BOOLEAN -> Boolean.parseBoolean(canonical);
                case INTEGER -> Long.valueOf(new BigDecimal(canonical).longValueExact());
                case DECIMAL -> new BigDecimal(canonical);
                case FLOAT -> Double.valueOf(canonical);
                case DATE -> LocalDate.parse(canonical);
                case TIME -> LocalTime.parse(canonical);
                case TIMESTAMP -> LocalDateTime.parse(canonical);
                case TIMESTAMP_TZ -> OffsetDateTime.parse(canonical);
                case BINARY, LOB -> throw new IllegalArgumentException(
                        "Filter value lists are not supported for " + column.displayType() + " columns");
            };
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid filter value \"" + canonical + "\" for column \""
                    + column.name() + "\"");
        }
    }

    /** Parses user-entered condition literal text for the column's type. */
    static Object parseLiteral(String text, ColumnMeta column, DisplayFormats formats) {
        if (column == null) {
            return text;
        }
        if (text == null) {
            throw new IllegalArgumentException("Condition value is required");
        }
        if (column.category() == DataCategory.TEXT) {
            return text;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Condition value is required for column \"" + column.name() + "\"");
        }
        DisplayFormats effective = formats == null ? DisplayFormats.defaults() : formats;
        try {
            return TypeConverter.parseForColumn(trimmed, column, effective);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid value \"" + text + "\" for column \""
                    + column.name() + "\": " + e.getMessage());
        }
    }

    static Object normalize(Object raw) {
        return TypeConverter.normalize(raw);
    }
}
