package net.weichware.jtable.model;

import net.weichware.jtable.config.DisplayDefaults;
import net.weichware.jtable.config.DisplayFormats;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.ParsePosition;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Validation and effective-format helpers for column format overrides. Patterns are
 * validated against a sample value before being accepted by the column display settings
 * dialog; invalid patterns never break rendering (DisplayFormats falls back to built-ins).
 */
public final class DisplayFormatValidator {

    private DisplayFormatValidator() {
    }

    /** True when the category supports a format override pattern. */
    public static boolean supportsFormatOverride(DataCategory category) {
        return switch (category) {
            case INTEGER, DECIMAL, FLOAT, DATE, TIME, TIMESTAMP, TIMESTAMP_TZ -> true;
            default -> false;
        };
    }

    /** Validates a pattern for a category; blank/empty means "use inherited/default format". */
    public static Optional<String> validate(DataCategory category, String pattern) {
        if (pattern == null || pattern.isBlank()) {
            return Optional.empty();
        }
        if (!supportsFormatOverride(category)) {
            return Optional.of("Format patterns are supported for numeric and date/time columns only");
        }
        return switch (category) {
            case DATE -> validateTemporal(category, pattern, LocalDate.of(2024, 1, 2));
            case TIME -> validateTemporal(category, pattern, LocalTime.of(13, 4, 5));
            case TIMESTAMP -> validateTemporal(category, pattern, LocalDateTime.of(2024, 1, 2, 13, 4, 5));
            case TIMESTAMP_TZ -> validateTemporal(category, pattern,
                    OffsetDateTime.parse("2024-01-02T13:04:05+02:00"));
            case INTEGER, DECIMAL, FLOAT -> validateNumeric(pattern);
            default -> Optional.of("Format patterns are supported for numeric and date/time columns only");
        };
    }

    private static Optional<String> validateNumeric(String pattern) {
        if (pattern.indexOf('0') < 0 && pattern.indexOf('#') < 0) {
            return Optional.of("Numeric format pattern needs a digit placeholder (0 or #)");
        }
        try {
            DecimalFormat format = new DecimalFormat(pattern,
                    DecimalFormatSymbols.getInstance(Locale.getDefault()));
            format.setParseBigDecimal(true);
            String sample = format.format(new BigDecimal("12345.678"));
            if (sample.isEmpty()) {
                return Optional.of("Numeric format pattern renders an empty sample");
            }
            ParsePosition position = new ParsePosition(0);
            Number parsed = format.parse(sample, position);
            if (parsed == null || position.getErrorIndex() >= 0 || position.getIndex() != sample.length()) {
                return Optional.of("Numeric format pattern cannot be parsed back from its formatted sample");
            }
            return Optional.empty();
        } catch (RuntimeException e) {
            return Optional.of("Invalid numeric format pattern: " + messageOf(e));
        }
    }

    private static Optional<String> validateTemporal(DataCategory category, String pattern, Object sample) {
        try {
            DateTimeFormatter formatter = DateTimeFormatter.ofPattern(TypeConverter.strictPattern(pattern))
                    .withResolverStyle(ResolverStyle.STRICT);
            String rendered = formatter.format((java.time.temporal.TemporalAccessor) sample);
            if (rendered.isEmpty()) {
                return Optional.of("Date/time format pattern renders an empty sample");
            }
            // Parse using the same type-converter path used by grid editing to ensure the
            // pattern is a usable display/edit round-trip.
            DisplayFormats formats = new DisplayFormats(Map.of(formatKey(category), pattern), Locale.getDefault());
            TypeConverter.parseNonNull(rendered, category, formats);
            return Optional.empty();
        } catch (RuntimeException e) {
            return Optional.of("Invalid date/time format pattern: " + messageOf(e));
        }
    }

    private static String messageOf(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    /** Key in DisplayFormats replaced by a column format override, or null when unsupported. */
    public static String formatKey(DataCategory category) {
        return switch (category) {
            case INTEGER, DECIMAL, FLOAT -> DisplayDefaults.KEY_DECIMAL_FORMAT;
            case DATE -> DisplayDefaults.KEY_DATE_FORMAT;
            case TIME -> DisplayDefaults.KEY_TIME_FORMAT;
            case TIMESTAMP -> DisplayDefaults.KEY_TIMESTAMP_FORMAT;
            case TIMESTAMP_TZ -> DisplayDefaults.KEY_TIMESTAMP_TZ_FORMAT;
            default -> null;
        };
    }

    /**
     * Returns base formats with the column's non-blank override pattern applied to the
     * category's format key. Invalid patterns still fall back safely inside DisplayFormats.
     */
    public static DisplayFormats applyOverride(DisplayFormats base, ColumnMeta column, String pattern) {
        DisplayFormats effectiveBase = base == null ? DisplayFormats.defaults() : base;
        if (column == null || pattern == null || pattern.isBlank()) {
            return effectiveBase;
        }
        String key = formatKey(column.category());
        if (key == null) {
            return effectiveBase;
        }
        Map<String, String> values = new LinkedHashMap<>(effectiveBase.values());
        values.put(key, pattern);
        return new DisplayFormats(values, effectiveBase.locale());
    }
}
