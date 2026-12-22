package net.weichware.jtable.io;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Column type inference over up to the first 10,000 data rows (empty fields ignored):
 * BOOLEAN, BIGINT, DECIMAL(p,s), DOUBLE for scientific/overflow, strict ISO DATE/TIME/
 * TIMESTAMP, otherwise VARCHAR. Mixed categories become VARCHAR.
 */
public final class CsvTypeInference {

    private static final Pattern INTEGER = Pattern.compile("[+-]?\\d+");
    private static final Pattern DECIMAL = Pattern.compile("[+-]?(\\d+(\\.\\d+)?|\\.\\d+)");
    private static final Pattern SCIENTIFIC = Pattern.compile("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)[eE][+-]?\\d+");
    private static final Pattern ISO_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern ISO_TIME = Pattern.compile("\\d{2}:\\d{2}(:\\d{2}(\\.\\d{1,9})?)?");
    private static final Pattern ISO_TIMESTAMP =
            Pattern.compile("\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}(:\\d{2}(\\.\\d{1,9})?)?");
    private static final int MAX_DECIMAL_PRECISION = 100_000;

    private CsvTypeInference() {
    }

    public static CsvTypeSpec infer(List<String> values, int maxRows) {
        return infer(values, maxRows, CsvNumberFormat.defaults());
    }

    public static CsvTypeSpec infer(List<String> values, int maxRows, CsvNumberFormat numberFormat) {
        CsvNumberFormat format = numberFormat == null ? CsvNumberFormat.defaults() : numberFormat;
        int limit = Math.min(maxRows, values.size());
        boolean allBoolean = true;
        boolean allInteger = true;
        boolean allDecimal = true;
        boolean allScientificOrOverflow = true;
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
            String numeric = format.normalizeOrNull(s);
            boolean integerSyntax = numeric != null && INTEGER.matcher(numeric).matches();
            boolean isInteger = integerSyntax && fitsLong(numeric);
            if (!isInteger) {
                allInteger = false;
            }
            if (integerSyntax && !isInteger) {
                anyIntegerOverflow = true;
            }
            boolean isDecimal = numeric != null && DECIMAL.matcher(numeric).matches();
            if (!isInteger && !isDecimal) {
                allDecimal = false;
            }
            boolean isScientific = numeric != null && SCIENTIFIC.matcher(numeric).matches();
            if (!isScientific && !isInteger && !isDecimal) {
                allScientificOrOverflow = false;
            }
            if (isScientific) {
                anyScientific = true;
            }
            if (isInteger || isDecimal) {
                String unsigned = numeric.startsWith("+") || numeric.startsWith("-")
                        ? numeric.substring(1) : numeric;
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
            return CsvTypeSpec.of(CsvTypeSpec.Base.VARCHAR);
        }
        if (allBoolean) {
            return CsvTypeSpec.of(CsvTypeSpec.Base.BOOLEAN);
        }
        if (allInteger) {
            return CsvTypeSpec.of(CsvTypeSpec.Base.BIGINT);
        }
        if (allDecimal && !anyScientific && !anyIntegerOverflow) {
            // Numbers written without a leading zero (for example ".123456") still need room
            // for an integer digit, otherwise DECIMAL(6,6) cannot accept a later value like 1.02.
            int integerDigits = maxIntegerDigits == 0 && maxFractionDigits > 0 ? 1 : maxIntegerDigits;
            int precision = Math.max(1, integerDigits + maxFractionDigits);
            if (precision <= MAX_DECIMAL_PRECISION) {
                return CsvTypeSpec.of(CsvTypeSpec.Base.DECIMAL, 0, precision, maxFractionDigits);
            }
            return CsvTypeSpec.of(CsvTypeSpec.Base.VARCHAR);
        }
        if (allScientificOrOverflow && (anyScientific || anyIntegerOverflow)) {
            return CsvTypeSpec.of(CsvTypeSpec.Base.DOUBLE_PRECISION);
        }
        if (allDate) {
            return CsvTypeSpec.of(CsvTypeSpec.Base.DATE);
        }
        if (allTime) {
            return CsvTypeSpec.of(CsvTypeSpec.Base.TIME);
        }
        if (allTimestamp) {
            return CsvTypeSpec.of(CsvTypeSpec.Base.TIMESTAMP);
        }
        return CsvTypeSpec.of(CsvTypeSpec.Base.VARCHAR);
    }

    private static boolean fitsLong(String s) {
        try {
            Long.parseLong(s);
            return true;
        } catch (NumberFormatException e) {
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
