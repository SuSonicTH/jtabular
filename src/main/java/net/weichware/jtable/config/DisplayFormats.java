package net.weichware.jtable.config;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;

/**
 * Effective display format patterns from a file snapshot or global defaults.
 * Invalid patterns never break rendering or editing: they fall back to the built-in pattern.
 */
public final class DisplayFormats {

    private final Map<String, String> values;
    private final Locale locale;
    private final ThreadLocal<DecimalFormat> cachedDecimalFormat;
    private volatile DateTimeFormatter cachedDateFormatter;
    private volatile DateTimeFormatter cachedTimeFormatter;
    private volatile DateTimeFormatter cachedTimestampFormatter;
    private volatile DateTimeFormatter cachedTimestampTzFormatter;

    public DisplayFormats(Map<String, String> values, Locale locale) {
        this.values = DisplayDefaults.completeSnapshot(values);
        this.locale = locale == null ? Locale.getDefault() : locale;
        this.cachedDecimalFormat = ThreadLocal.withInitial(
                () -> createDecimalFormat(get(DisplayDefaults.KEY_DECIMAL_FORMAT)));
    }

    public static DisplayFormats defaults() {
        return new DisplayFormats(Map.of(), Locale.getDefault());
    }

    public Map<String, String> values() {
        return values;
    }

    public Locale locale() {
        return locale;
    }

    public String get(String key) {
        return values.getOrDefault(key, DisplayDefaults.BUILT_IN.getOrDefault(key, ""));
    }

    public String nullDisplay() {
        return get(DisplayDefaults.KEY_NULL_DISPLAY);
    }

    public DateTimeFormatter dateFormatter() {
        DateTimeFormatter formatter = cachedDateFormatter;
        if (formatter == null) {
            formatter = dateFormatter(get(DisplayDefaults.KEY_DATE_FORMAT), DisplayDefaults.KEY_DATE_FORMAT);
            cachedDateFormatter = formatter;
        }
        return formatter;
    }

    public DateTimeFormatter timeFormatter() {
        DateTimeFormatter formatter = cachedTimeFormatter;
        if (formatter == null) {
            formatter = dateFormatter(get(DisplayDefaults.KEY_TIME_FORMAT), DisplayDefaults.KEY_TIME_FORMAT);
            cachedTimeFormatter = formatter;
        }
        return formatter;
    }

    public DateTimeFormatter timestampFormatter() {
        DateTimeFormatter formatter = cachedTimestampFormatter;
        if (formatter == null) {
            formatter = dateFormatter(get(DisplayDefaults.KEY_TIMESTAMP_FORMAT),
                    DisplayDefaults.KEY_TIMESTAMP_FORMAT);
            cachedTimestampFormatter = formatter;
        }
        return formatter;
    }

    public DateTimeFormatter timestampTzFormatter() {
        DateTimeFormatter formatter = cachedTimestampTzFormatter;
        if (formatter == null) {
            formatter = dateFormatter(get(DisplayDefaults.KEY_TIMESTAMP_TZ_FORMAT),
                    DisplayDefaults.KEY_TIMESTAMP_TZ_FORMAT);
            cachedTimestampTzFormatter = formatter;
        }
        return formatter;
    }

    private static DateTimeFormatter dateFormatter(String pattern, String builtInKey) {
        try {
            return DateTimeFormatter.ofPattern(pattern);
        } catch (RuntimeException e) {
            return DateTimeFormatter.ofPattern(DisplayDefaults.BUILT_IN.get(builtInKey));
        }
    }

    public DecimalFormat decimalFormat() {
        return cachedDecimalFormat.get();
    }

    public DecimalFormat decimalFormat(String pattern) {
        return createDecimalFormat(pattern);
    }

    private DecimalFormat createDecimalFormat(String pattern) {
        try {
            if (pattern == null || (pattern.indexOf('0') < 0 && pattern.indexOf('#') < 0)) {
                throw new IllegalArgumentException("Numeric pattern needs a digit placeholder");
            }
            return new DecimalFormat(pattern, DecimalFormatSymbols.getInstance(locale));
        } catch (RuntimeException e) {
            return new DecimalFormat(DisplayDefaults.BUILT_IN.get(DisplayDefaults.KEY_DECIMAL_FORMAT),
                    DecimalFormatSymbols.getInstance(locale));
        }
    }

    public String formatDate(LocalDate value) {
        try {
            return dateFormatter().format(value);
        } catch (RuntimeException e) {
            try {
                return DisplayDefaults.BUILT_IN.get(DisplayDefaults.KEY_DATE_FORMAT).isEmpty()
                        ? value.toString()
                        : DateTimeFormatter.ofPattern(DisplayDefaults.BUILT_IN.get(DisplayDefaults.KEY_DATE_FORMAT))
                                .format(value);
            } catch (RuntimeException ignored) {
                return value.toString();
            }
        }
    }

    public String formatTime(LocalTime value) {
        try {
            return timeFormatter().format(value);
        } catch (RuntimeException e) {
            return value.toString();
        }
    }

    public String formatTimestamp(LocalDateTime value) {
        try {
            return timestampFormatter().format(value);
        } catch (RuntimeException e) {
            return value.toString();
        }
    }

    public String formatTimestampTz(OffsetDateTime value) {
        try {
            return timestampTzFormatter().format(value);
        } catch (RuntimeException e) {
            return value.toString();
        }
    }

    public String formatDecimal(BigDecimal value) {
        try {
            return decimalFormat().format(value);
        } catch (RuntimeException e) {
            return value.toPlainString();
        }
    }
}
