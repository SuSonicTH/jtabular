package net.weichware.jtable.io;

import net.weichware.jtable.config.DisplayDefaults;
import net.weichware.jtable.model.TypeConverter;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/**
 * Shared date/time pattern parsing and formatting extracted from the CSV converter so fixed-width
 * import/export uses exactly the same strict pattern behavior.
 */
final class CsvTemporalFormat {

    private CsvTemporalFormat() {
    }

    static DateTimeFormatter strictFormatter(String pattern) {
        return TypeConverter.strictFormatter(pattern, DisplayDefaults.KEY_DATE_FORMAT);
    }

    static LocalDate parseDate(String value, String pattern) {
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

    static LocalTime parseTime(String value, String pattern) {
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

    static LocalDateTime parseTimestamp(String value, String pattern) {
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

    static String formatDate(LocalDate value, String pattern) {
        if (pattern == null || pattern.isBlank()) {
            return value.toString();
        }
        return strictFormatter(pattern).format(value);
    }

    static String formatTime(LocalTime value, String pattern) {
        if (pattern == null || pattern.isBlank()) {
            return value.toString();
        }
        return strictFormatter(pattern).format(value);
    }

    static String formatTimestamp(LocalDateTime value, String pattern) {
        if (pattern == null || pattern.isBlank()) {
            return value.toString();
        }
        return strictFormatter(pattern).format(value);
    }
}
