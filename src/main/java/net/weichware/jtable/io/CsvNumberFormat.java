package net.weichware.jtable.io;

/**
 * Import-wide number syntax: decimal separator and optional thousands (grouping)
 * separator. Defaults are English ({@code .} decimal, {@code ,} thousands).
 */
public record CsvNumberFormat(char decimalSeparator, char thousandsSeparator) {

    /** A NUL thousands separator disables grouping. */
    public static final char NO_THOUSANDS_SEPARATOR = '\0';

    public CsvNumberFormat {
        if (decimalSeparator != '.' && decimalSeparator != ',') {
            throw new IllegalArgumentException("Decimal separator must be '.' or ','");
        }
        if (thousandsSeparator != NO_THOUSANDS_SEPARATOR) {
            if (thousandsSeparator == decimalSeparator) {
                throw new IllegalArgumentException(
                        "Decimal separator and thousands separator must differ");
            }
            if (Character.isDigit(thousandsSeparator) || thousandsSeparator == '+'
                    || thousandsSeparator == '-' || thousandsSeparator == 'e'
                    || thousandsSeparator == 'E'
                    || (Character.isWhitespace(thousandsSeparator) && thousandsSeparator != ' ')) {
                throw new IllegalArgumentException("Invalid thousands separator");
            }
        }
    }

    public static CsvNumberFormat defaults() {
        return new CsvNumberFormat('.', ',');
    }

    public boolean hasThousandsSeparator() {
        return thousandsSeparator != NO_THOUSANDS_SEPARATOR;
    }

    /**
     * Validates and normalizes a plain or scientific number to Java/BigDecimal syntax
     * (dot decimal, no grouping). Returns {@code null} when the text is not numeric in
     * this format.
     */
    public String normalizeOrNull(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        String mantissa = raw;
        String exponent = "";
        int expIndex = indexOfExponent(raw);
        if (expIndex >= 0) {
            mantissa = raw.substring(0, expIndex);
            String exp = raw.substring(expIndex + 1);
            if (!exp.matches("[+-]?\\d+")) {
                return null;
            }
            exponent = raw.substring(expIndex);
        }
        int decimalIndex = mantissa.indexOf(decimalSeparator);
        if (decimalIndex != mantissa.lastIndexOf(decimalSeparator)) {
            return null;
        }
        String integerPart = decimalIndex < 0 ? mantissa : mantissa.substring(0, decimalIndex);
        String fractionPart = decimalIndex < 0 ? null : mantissa.substring(decimalIndex + 1);
        if (fractionPart != null && (fractionPart.isEmpty()
                || !allDigits(fractionPart))) {
            return null;
        }
        String sign = "";
        if (!integerPart.isEmpty() && (integerPart.charAt(0) == '+' || integerPart.charAt(0) == '-')) {
            sign = integerPart.substring(0, 1);
            integerPart = integerPart.substring(1);
        }
        if (integerPart.isEmpty() && (fractionPart == null || fractionPart.isEmpty())) {
            return null;
        }
        String digits = hasThousandsSeparator()
                ? stripAndValidateGrouping(integerPart) : plainDigits(integerPart);
        if (digits == null) {
            return null;
        }
        if (digits.isEmpty() && (fractionPart == null || fractionPart.isEmpty())) {
            return null;
        }
        return sign + digits + (fractionPart == null ? "" : "." + fractionPart) + exponent;
    }

    /** Normalizes a numeric value or throws with a user-facing explanation. */
    public String normalize(String raw) {
        String normalized = normalizeOrNull(raw == null ? null : raw.trim());
        if (normalized == null) {
            throw new IllegalArgumentException("Value \"" + raw + "\" is not a valid number for decimal separator '"
                    + decimalSeparator + "'" + (hasThousandsSeparator()
                    ? " and thousands separator '" + thousandsSeparator + "'" : ""));
        }
        return normalized;
    }

    private static int indexOfExponent(String value) {
        int lower = value.indexOf('e');
        int upper = value.indexOf('E');
        if (lower >= 0 && upper >= 0) {
            return Math.min(lower, upper);
        }
        return Math.max(lower, upper);
    }

    private String plainDigits(String integerPart) {
        if (integerPart.isEmpty()) {
            return "";
        }
        if (!allDigits(integerPart)) {
            return null;
        }
        return integerPart;
    }

    private String stripAndValidateGrouping(String integerPart) {
        if (integerPart.isEmpty()) {
            return "";
        }
        String[] groups = integerPart.split(java.util.regex.Pattern.quote(
                String.valueOf(thousandsSeparator)), -1);
        if (groups.length == 1) {
            return allDigits(groups[0]) ? groups[0] : null;
        }
        if (groups[0].isEmpty() || groups[0].length() > 3 || !allDigits(groups[0])) {
            return null;
        }
        StringBuilder result = new StringBuilder(groups[0]);
        for (int i = 1; i < groups.length; i++) {
            if (groups[i].length() != 3 || !allDigits(groups[i])) {
                return null;
            }
            result.append(groups[i]);
        }
        return result.toString();
    }

    private static boolean allDigits(String value) {
        if (value.isEmpty()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }
}
