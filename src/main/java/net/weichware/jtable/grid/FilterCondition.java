package net.weichware.jtable.grid;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TypeConverter;

import java.util.Locale;

/**
 * Parsed whole-column condition used when no individual filter values are checked.
 * Patterns are case-insensitive; a leading {@code !} inverts the match over non-NULL values.
 * Comparisons are available for numeric and temporal columns and compare typed operands.
 */
public sealed interface FilterCondition permits FilterCondition.Pattern, FilterCondition.Comparison {

    /** The exact expression entered by the user, used to restore the dialog. */
    String expression();

    enum ComparisonOperator {
        GREATER(">", ">"),
        GREATER_OR_EQUAL(">=", ">="),
        LESS("<", "<"),
        LESS_OR_EQUAL("<=", "<="),
        NOT_EQUAL("!=", "<>");

        private final String symbol;
        private final String sql;

        ComparisonOperator(String symbol, String sql) {
            this.symbol = symbol;
            this.sql = sql;
        }

        public String symbol() {
            return symbol;
        }

        String sql() {
            return sql;
        }
    }

    /**
     * A translated LIKE pattern. Without wildcards it contains implicit surrounding
     * {@code %} for the existing contains-search behaviour; with wildcards it is anchored.
     */
    record Pattern(String expression, String likePattern, boolean inverted) implements FilterCondition {
        public Pattern {
            if (expression == null || expression.isEmpty()) {
                throw new IllegalArgumentException("Enter a pattern after !");
            }
            if (likePattern == null || likePattern.isEmpty()) {
                throw new IllegalArgumentException("Enter a pattern after !");
            }
        }
    }

    /** A typed comparison; the operand is bound, never interpolated into SQL. */
    record Comparison(String expression, ComparisonOperator operator, Object operand)
            implements FilterCondition {
        public Comparison {
            if (operator == null || operand == null) {
                throw new IllegalArgumentException("Enter a value after " + (operator == null ? "the operator" : operator.symbol()));
            }
        }
    }

    /**
     * Parses a search/filter expression for one column.
     *
     * @return {@code null} for empty text
     * @throws IllegalArgumentException when the expression is syntactically or type-invalid
     */
    static FilterCondition parse(String input, ColumnMeta column, DisplayFormats formats) {
        if (input == null || input.isEmpty()) {
            return null;
        }
        boolean comparable = column.category().isNumeric() || column.category().isTemporal();
        if (!comparable && input.startsWith("!=")) {
            // != is comparison syntax only where comparisons are supported. On other columns keep the
            // previous contains-search behaviour instead of treating the leading ! as inversion.
            return parsePattern(input, input, false);
        }
        ComparisonOperator comparison = comparisonAtStart(input, comparable);
        if (comparison != null) {
            String operandText = input.substring(comparison.symbol().length()).trim();
            if (operandText.isEmpty()) {
                throw new IllegalArgumentException("Enter a value after " + comparison.symbol());
            }
            try {
                Object operand = TypeConverter.parseNonNull(operandText, column.category(), formats);
                return new Comparison(input, comparison, operand);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Invalid value for " + comparison.symbol() + ": "
                        + e.getMessage(), e);
            }
        }
        if (input.charAt(0) == '!') {
            String rest = input.substring(1);
            if (rest.isEmpty()) {
                throw new IllegalArgumentException("Enter a pattern after !");
            }
            if (startsWithComparisonOperator(rest)) {
                throw new IllegalArgumentException("! inverts a pattern and cannot be combined with a comparison");
            }
            return parsePattern(input, rest, true);
        }
        return parsePattern(input, input, false);
    }

    private static ComparisonOperator comparisonAtStart(String input, boolean comparable) {
        if (!comparable) {
            return null;
        }
        if (input.startsWith("!=")) {
            return ComparisonOperator.NOT_EQUAL;
        }
        if (input.startsWith(">=")) {
            return ComparisonOperator.GREATER_OR_EQUAL;
        }
        if (input.startsWith("<=")) {
            return ComparisonOperator.LESS_OR_EQUAL;
        }
        if (input.startsWith(">")) {
            return ComparisonOperator.GREATER;
        }
        if (input.startsWith("<")) {
            return ComparisonOperator.LESS;
        }
        return null;
    }

    private static boolean startsWithComparisonOperator(String text) {
        return text.startsWith(">") || text.startsWith("<") || text.startsWith("=");
    }

    private static Pattern parsePattern(String expression, String source, boolean inverted) {
        StringBuilder like = new StringBuilder();
        boolean wildcard = false;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '\\') {
                if (i + 1 < source.length() && isEscapable(source.charAt(i + 1))) {
                    appendLiteral(like, source.charAt(++i));
                } else {
                    // A backslash before any other character is ordinary data, so existing
                    // contains searches for paths or other backslash-containing text still work.
                    appendLiteral(like, '\\');
                }
            } else if (c == '*') {
                wildcard = true;
                like.append('%');
            } else if (c == '?') {
                wildcard = true;
                like.append('_');
            } else {
                appendLiteral(like, c);
            }
        }
        if (like.isEmpty()) {
            throw new IllegalArgumentException("Enter a value after !");
        }
        String pattern = wildcard ? like.toString() : "%" + like + "%";
        return new Pattern(expression, pattern, inverted);
    }

    private static boolean isEscapable(char c) {
        return c == '\\' || c == '*' || c == '?' || c == '!';
    }

    private static void appendLiteral(StringBuilder target, char c) {
        String lower = String.valueOf(c).toLowerCase(Locale.ROOT);
        for (int i = 0; i < lower.length(); i++) {
            char ch = lower.charAt(i);
            if (ch == '\\' || ch == '%' || ch == '_') {
                target.append('\\');
            }
            target.append(ch);
        }
    }
}
