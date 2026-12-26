package net.weichware.jtable.diff;

import net.weichware.jtable.model.ColumnMeta;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.Objects;

/** Pure comparison pipeline shared by mapped values, duplicate ordering and key normalization. */
public final class DiffValueComparator {

    private DiffValueComparator() {
    }

    /** Direct comparison convenience for callers holding raw values. */
    public static boolean valuesEqual(Object left, ColumnMeta leftColumn, Object right, ColumnMeta rightColumn,
                                      DiffColumnRule rule, boolean keyContext) {
        if (keyContext) {
            return Objects.equals(keyToken(left, leftColumn, rule), keyToken(right, rightColumn, rule));
        }
        return tokensEqual(comparisonToken(left, leftColumn, rule), comparisonToken(right, rightColumn, rule),
                rule);
    }

    /** Equality between tokens produced by {@link #comparisonToken}. */
    public static boolean tokensEqual(String leftToken, String rightToken, DiffColumnRule rule) {
        if (rule.mode() != DiffMatchMode.NUMERIC_TOLERANCE) {
            return Objects.equals(leftToken, rightToken);
        }
        if (leftToken == null || rightToken == null) {
            return leftToken == null && rightToken == null;
        }
        NumericToken left = NumericToken.parse(leftToken);
        NumericToken right = NumericToken.parse(rightToken);
        if (left.kind == 'F' && right.kind == 'F') {
            BigDecimal a = new BigDecimal(left.value);
            BigDecimal b = new BigDecimal(right.value);
            BigDecimal diff = a.subtract(b).abs();
            BigDecimal max = a.abs().max(b.abs());
            BigDecimal allowed = rule.effectiveAbsoluteTolerance()
                    .add(rule.effectiveRelativeTolerance().multiply(max));
            return diff.compareTo(allowed) <= 0;
        }
        if (left.kind == 'S' && right.kind == 'S') {
            return left.value.equals(right.value);
        }
        if ((left.kind == 'F' && right.kind == 'S') || (left.kind == 'S' && right.kind == 'F')) {
            return false;
        }
        // Either side is not numeric: fall back to EXACT canonical comparison of originals.
        return Objects.equals(left.original, right.original);
    }

    /** Comparison token used by row diffing (tolerance-aware for NUMERIC_TOLERANCE). */
    public static String comparisonToken(Object raw, ColumnMeta column, DiffColumnRule rule) {
        if (rule.mode() != DiffMatchMode.NUMERIC_TOLERANCE) {
            return normalizeForMode(raw, column, rule.mode(), rule.blankEqualsNull());
        }
        String original = DiffValueNormalizer.canonical(raw, column);
        if (original == null) {
            return null;
        }
        boolean text = DiffValueNormalizer.isTextValue(raw, column);
        if (text && rule.blankEqualsNull() && original.strip().isEmpty()) {
            return null;
        }
        String parseText = text ? original.strip() : original;
        String special = specialToken(parseText);
        if (special != null) {
            return new NumericToken('S', special, original).encode();
        }
        try {
            if (parseText.isEmpty()) {
                return new NumericToken('E', "", original).encode();
            }
            BigDecimal number = new BigDecimal(parseText);
            return new NumericToken('F', DiffValueNormalizer.normalizeDecimal(number), original).encode();
        } catch (NumberFormatException e) {
            return new NumericToken('E', "", original).encode();
        }
    }

    /**
     * Key token. Exact/trim/case/blank-to-NULL rules use their normal normalized equality;
     * tolerance-mode columns used as keys compare exact canonical numeric equality instead.
     */
    public static String keyToken(Object raw, ColumnMeta column, DiffColumnRule rule) {
        if (rule.mode() != DiffMatchMode.NUMERIC_TOLERANCE) {
            return normalizeForMode(raw, column, rule.mode(), rule.blankEqualsNull());
        }
        return exactNumericToken(raw, column, rule.blankEqualsNull());
    }

    /**
     * Canonical non-tolerance token used to order duplicate groups. Tolerance rules use exact
     * canonical numeric equality; other modes use their canonical normalized value.
     */
    public static String sortToken(Object raw, ColumnMeta column, DiffColumnRule rule) {
        if (rule.mode() == DiffMatchMode.NUMERIC_TOLERANCE) {
            return exactNumericToken(raw, column, rule.blankEqualsNull());
        }
        return normalizeForMode(raw, column, rule.mode(), rule.blankEqualsNull());
    }

    private static String exactNumericToken(Object raw, ColumnMeta column, boolean blankEqualsNull) {
        String original = DiffValueNormalizer.canonical(raw, column);
        if (original == null) {
            return null;
        }
        boolean text = DiffValueNormalizer.isTextValue(raw, column);
        if (text && blankEqualsNull && original.strip().isEmpty()) {
            return null;
        }
        String parseText = text ? original.strip() : original;
        String special = specialToken(parseText);
        if (special != null) {
            return "S:" + special;
        }
        try {
            if (parseText.isEmpty()) {
                return "E:" + original;
            }
            return "N:" + DiffValueNormalizer.normalizeDecimal(new BigDecimal(parseText));
        } catch (NumberFormatException e) {
            return "E:" + original;
        }
    }

    /** Shared pipeline for EXACT/TRIM/CASE_INSENSITIVE/TRIM_CASE_INSENSITIVE. */
    public static String normalizeForMode(Object raw, ColumnMeta column, DiffMatchMode mode,
                                          boolean blankEqualsNull) {
        String canonical = DiffValueNormalizer.canonical(raw, column);
        if (canonical == null) {
            return null;
        }
        boolean text = DiffValueNormalizer.isTextValue(raw, column);
        if (!text) {
            return canonical;
        }
        if (!mode.isExact() && blankEqualsNull && canonical.strip().isEmpty()) {
            return null;
        }
        String value = canonical;
        if (mode.trims()) {
            value = value.strip();
        }
        if (mode.foldsCase()) {
            value = value.toLowerCase(Locale.ROOT);
        }
        return value;
    }

    private static String specialToken(String text) {
        if ("NaN".equals(text)) {
            return "NaN";
        }
        if ("Infinity".equals(text) || "+Infinity".equals(text)) {
            return "Infinity";
        }
        if ("-Infinity".equals(text)) {
            return "-Infinity";
        }
        return null;
    }

    private static final class NumericToken {
        final char kind;
        final String value;
        final String original;

        NumericToken(char kind, String value, String original) {
            this.kind = kind;
            this.value = value;
            this.original = original;
        }

        String encode() {
            String encodedOriginal = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(original.getBytes(StandardCharsets.UTF_8));
            if (kind == 'E') {
                return "E:" + encodedOriginal;
            }
            return kind + ":" + value + ":" + encodedOriginal;
        }

        static NumericToken parse(String token) {
            if (token.startsWith("E:")) {
                String encoded = token.substring(2);
                return new NumericToken('E', "", decodeOriginal(encoded, token));
            }
            if (token.length() >= 3 && token.charAt(1) == ':') {
                char kind = token.charAt(0);
                int second = token.indexOf(':', 2);
                if (second >= 0) {
                    String value = token.substring(2, second);
                    String encoded = token.substring(second + 1);
                    return new NumericToken(kind, value, decodeOriginal(encoded, token));
                }
            }
            return new NumericToken('E', "", token);
        }

        private static String decodeOriginal(String encoded, String fallback) {
            try {
                return new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                return fallback;
            }
        }
    }
}
