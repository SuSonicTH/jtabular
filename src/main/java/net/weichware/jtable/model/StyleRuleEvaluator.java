package net.weichware.jtable.model;

import net.weichware.jtable.config.DisplayFormats;

import java.math.BigDecimal;
import java.time.temporal.Temporal;
import java.util.List;

/**
 * Pure typed evaluator for ordered conditional style rules. Rules are evaluated against
 * the raw cell value in order and the first matching rule wins; non-null style fields of
 * that rule apply. NULL never matches any operator except IS_NULL.
 */
public final class StyleRuleEvaluator {

    public record Result(Integer fgArgb, Integer bgArgb, Boolean bold, Boolean italic) {
        public static final Result NONE = new Result(null, null, null, null);

        public boolean isEmpty() {
            return fgArgb == null && bgArgb == null && bold == null && italic == null;
        }

        boolean matchesRule(StyleRule rule) {
            return java.util.Objects.equals(fgArgb, rule.fgArgb())
                    && java.util.Objects.equals(bgArgb, rule.bgArgb())
                    && java.util.Objects.equals(bold, rule.bold())
                    && java.util.Objects.equals(italic, rule.italic());
        }
    }

    private StyleRuleEvaluator() {
    }

    public static Result evaluate(List<StyleRule> rules, ColumnMeta column, String displayLabel,
                                  Object rawValue, DisplayFormats formats) {
        if (rules == null || rules.isEmpty()) {
            return Result.NONE;
        }
        DisplayFormats effectiveFormats = formats == null ? DisplayFormats.defaults() : formats;
        for (StyleRule rule : rules) {
            if (rule == null || !columnMatches(rule, column, displayLabel)) {
                continue;
            }
            if (matches(rule, column, rawValue, effectiveFormats)) {
                return new Result(rule.fgArgb(), rule.bgArgb(), rule.bold(), rule.italic());
            }
        }
        return Result.NONE;
    }

    public static Result evaluate(List<StyleRule> rules, ColumnMeta column, Object rawValue,
                                  DisplayFormats formats) {
        return evaluate(rules, column, column == null ? null : column.name(), rawValue, formats);
    }

    public static boolean matches(StyleRule rule, ColumnMeta column, Object rawValue, DisplayFormats formats) {
        if (rule == null || column == null) {
            return false;
        }
        StyleOperator operator;
        try {
            operator = StyleOperator.parse(rule.operator());
        } catch (IllegalArgumentException e) {
            return false;
        }
        Object value = TypeConverter.normalize(rawValue);
        if (operator == StyleOperator.IS_NULL) {
            return value == null;
        }
        if (value == null) {
            return false;
        }
        if (operator == StyleOperator.CONTAINS || operator == StyleOperator.STARTS_WITH) {
            String text = TypeConverter.formatForDisplay(value, column,
                    formats == null ? DisplayFormats.defaults() : formats);
            String literal = rule.literal1() == null ? "" : rule.literal1();
            return operator == StyleOperator.CONTAINS ? text.contains(literal) : text.startsWith(literal);
        }
        DisplayFormats effectiveFormats = formats == null ? DisplayFormats.defaults() : formats;
        Object literal1;
        Object literal2 = null;
        try {
            literal1 = TypeConverter.parseNonNull(rule.literal1(), column.category(), effectiveFormats);
            if (operator == StyleOperator.BETWEEN) {
                literal2 = TypeConverter.parseNonNull(rule.literal2(), column.category(), effectiveFormats);
            }
        } catch (RuntimeException e) {
            return false;
        }
        if (literal1 == null || (operator == StyleOperator.BETWEEN && literal2 == null)) {
            return false;
        }
        Integer comparison = compare(column.category(), value, literal1);
        if (comparison == null) {
            return false;
        }
        return switch (operator) {
            case EQ -> comparison == 0;
            case NE -> comparison != 0;
            case GT -> comparison > 0;
            case GE -> comparison >= 0;
            case LT -> comparison < 0;
            case LE -> comparison <= 0;
            case BETWEEN -> {
                Integer upper = compare(column.category(), value, literal2);
                yield comparison >= 0 && upper != null && upper <= 0;
            }
            case CONTAINS, STARTS_WITH, IS_NULL -> false;
        };
    }

    private static boolean columnMatches(StyleRule rule, ColumnMeta column, String displayLabel) {
        if (column == null || rule.columnName() == null) {
            return false;
        }
        if (rule.columnName().equals(column.name())) {
            return true;
        }
        return displayLabel != null && rule.columnName().equals(displayLabel);
    }

    private static Integer compare(DataCategory category, Object rawValue, Object literal) {
        try {
            return switch (category) {
                case INTEGER, DECIMAL -> compareBigDecimal(toBigDecimal(rawValue), toBigDecimal(literal));
                case FLOAT -> compareDouble(toDouble(rawValue), toDouble(literal));
                case BOOLEAN -> compareComparable(toBoolean(rawValue), (Boolean) literal);
                case DATE, TIME, TIMESTAMP, TIMESTAMP_TZ -> compareTemporal(rawValue, literal);
                case TEXT, JSON, OTHER -> compareComparable(rawValue.toString(), literal == null ? null : literal.toString());
                case BINARY, LOB -> compareComparable(rawValue, literal);
            };
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Integer compareBigDecimal(BigDecimal left, BigDecimal right) {
        if (left == null || right == null) {
            return null;
        }
        return left.compareTo(right);
    }

    private static BigDecimal toBigDecimal(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof java.math.BigInteger integer) {
            return new BigDecimal(integer);
        }
        if (value instanceof Number number) {
            return new BigDecimal(number.toString());
        }
        return new BigDecimal(value.toString().trim());
    }

    private static Integer compareDouble(Double left, Double right) {
        if (left == null || right == null) {
            return null;
        }
        return Double.compare(left, right);
    }

    private static Double toDouble(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        return Double.parseDouble(value.toString().trim());
    }

    private static Boolean toBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        return TypeConverter.parseBoolean(value.toString());
    }

    private static Integer compareTemporal(Object raw, Object literal) {
        if (raw == null || literal == null) {
            return null;
        }
        if (raw instanceof Temporal && literal instanceof Temporal) {
            return compareComparable(raw, literal);
        }
        return compareComparable(raw.toString(), literal.toString());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Integer compareComparable(Object left, Object right) {
        if (left == null || right == null) {
            return null;
        }
        if (left instanceof Comparable comparable && left.getClass().isInstance(right)) {
            return comparable.compareTo(right);
        }
        if (left instanceof Comparable comparable && right.getClass().isInstance(left)) {
            return comparable.compareTo(right);
        }
        return left.toString().compareTo(right.toString());
    }
}
