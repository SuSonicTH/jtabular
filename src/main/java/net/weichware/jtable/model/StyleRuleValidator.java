package net.weichware.jtable.model;

import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.DisplayFormats;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * Validation and normalization of ordered conditional style rule lists.
 * Owner-bound rules (TABLE/VIEW) validate column names and typed literals; DEFAULT rules
 * edited globally/file-wide only validate syntax because their target column type is not
 * known until a table/view applies them.
 */
public final class StyleRuleValidator {

    public static final String SCOPE_TABLE = "TABLE";
    public static final String SCOPE_VIEW = "VIEW";
    public static final String SCOPE_PIVOT = "PIVOT";
    public static final String SCOPE_DEFAULT = "DEFAULT";
    public static final String DEFAULT_OWNER_ID = "DEFAULT";

    private StyleRuleValidator() {
    }

    public static List<String> validateUnbound(List<StyleRule> rules) {
        return validateRules(rules, null, null, null, null, false);
    }

    public static List<String> validate(List<StyleRule> rules, TableMeta meta, DisplayFormats formats) {
        return validate(rules, meta, null, formats);
    }

    public static List<String> validate(List<StyleRule> rules, TableMeta meta, ColumnDisplayLayout layout,
                                        DisplayFormats baseFormats) {
        Function<ColumnMeta, DisplayFormats> provider = meta == null || layout == null
                ? column -> baseFormats == null ? DisplayFormats.defaults() : baseFormats
                : column -> layout.formatsFor(column, baseFormats == null ? DisplayFormats.defaults() : baseFormats);
        return validateRules(rules, meta, layout, baseFormats, provider, true);
    }

    public static List<String> validate(List<StyleRule> rules, TableMeta meta,
                                        Function<ColumnMeta, DisplayFormats> formatsProvider) {
        return validateRules(rules, meta, null, null, formatsProvider, true);
    }

    private static List<String> validateRules(List<StyleRule> rules, TableMeta meta,
                                              ColumnDisplayLayout layout, DisplayFormats baseFormats,
                                              Function<ColumnMeta, DisplayFormats> formatsProvider,
                                              boolean bound) {
        List<String> errors = new ArrayList<>();
        if (rules == null) {
            return errors;
        }
        for (int i = 0; i < rules.size(); i++) {
            StyleRule rule = rules.get(i);
            String prefix = "Rule " + (i + 1);
            if (rule == null) {
                errors.add(prefix + ": rule is null");
                continue;
            }
            String columnName = rule.columnName() == null ? "" : rule.columnName().trim();
            if (columnName.isBlank()) {
                errors.add(prefix + ": column is required");
                continue;
            }
            StyleOperator operator;
            try {
                operator = StyleOperator.parse(rule.operator());
            } catch (IllegalArgumentException e) {
                errors.add(prefix + " (" + columnName + "): " + e.getMessage());
                continue;
            }
            ColumnMeta column = null;
            DisplayFormats formats = baseFormats == null ? DisplayFormats.defaults() : baseFormats;
            if (bound) {
                if (meta == null) {
                    errors.add(prefix + " (" + columnName + "): no columns available");
                    continue;
                }
                column = resolveColumn(meta, layout, columnName);
                if (column == null) {
                    errors.add(prefix + ": unknown column \"" + columnName + "\"");
                    continue;
                }
                if (formatsProvider != null) {
                    formats = formatsProvider.apply(column);
                }
            }
            if (!operator.usesLiteral1()) {
                continue;
            }
            if (rule.literal1() == null) {
                errors.add(prefix + " (" + columnName + "): a value is required for " + operator.name());
                continue;
            }
            if (operator.usesLiteral2() && rule.literal2() == null) {
                errors.add(prefix + " (" + columnName + "): a second value is required for BETWEEN");
                continue;
            }
            if (!bound || column == null) {
                continue;
            }
            if (operator == StyleOperator.CONTAINS || operator == StyleOperator.STARTS_WITH) {
                continue;
            }
            try {
                TypeConverter.parseNonNull(rule.literal1(), column.category(), formats);
            } catch (IllegalArgumentException e) {
                errors.add(prefix + " (" + columnName + "): " + e.getMessage());
            }
            if (operator == StyleOperator.BETWEEN) {
                try {
                    TypeConverter.parseNonNull(rule.literal2(), column.category(), formats);
                } catch (IllegalArgumentException e) {
                    errors.add(prefix + " (" + columnName + "): " + e.getMessage());
                }
            }
        }
        return errors;
    }

    /** Resolves a rule column name by exact source column name first, then display label. */
    public static ColumnMeta resolveColumn(TableMeta meta, ColumnDisplayLayout layout, String ruleColumn) {
        if (meta == null || ruleColumn == null) {
            return null;
        }
        ColumnMeta direct = meta.column(ruleColumn);
        if (direct != null) {
            return direct;
        }
        if (layout != null) {
            for (ColumnMeta column : meta.columns()) {
                String label = layout.display(column.name()).label();
                if (ruleColumn.equals(label)) {
                    return column;
                }
            }
        }
        return null;
    }

    /** Assigns sequential ordinals and owner scope/id without mutating the input rules. */
    public static List<StyleRule> normalize(String ownerScope, String ownerId, List<StyleRule> rules) {
        List<StyleRule> normalized = new ArrayList<>();
        if (rules == null) {
            return normalized;
        }
        String scope = ownerScope == null ? SCOPE_DEFAULT : ownerScope;
        String owner = ownerId == null ? DEFAULT_OWNER_ID : ownerId;
        int ordinal = 0;
        for (StyleRule rule : rules) {
            if (rule == null) {
                continue;
            }
            normalized.add(new StyleRule(scope, owner, ordinal++, rule.columnName(), rule.operator(),
                    rule.literal1(), rule.literal2(), rule.fgArgb(), rule.bgArgb(), rule.bold(), rule.italic()));
        }
        return normalized;
    }

    /** True when two rule lists are semantically identical ignoring owner/ordinal assignment. */
    public static boolean sameRules(List<StyleRule> a, List<StyleRule> b) {
        List<StyleRule> left = a == null ? List.of() : a;
        List<StyleRule> right = b == null ? List.of() : b;
        if (left.size() != right.size()) {
            return false;
        }
        for (int i = 0; i < left.size(); i++) {
            StyleRule x = left.get(i);
            StyleRule y = right.get(i);
            if (x == null || y == null) {
                if (x != y) {
                    return false;
                }
                continue;
            }
            if (!java.util.Objects.equals(x.columnName(), y.columnName())
                    || !java.util.Objects.equals(normalizeOperator(x), normalizeOperator(y))
                    || !java.util.Objects.equals(x.literal1(), y.literal1())
                    || !java.util.Objects.equals(x.literal2(), y.literal2())
                    || !java.util.Objects.equals(x.fgArgb(), y.fgArgb())
                    || !java.util.Objects.equals(x.bgArgb(), y.bgArgb())
                    || !java.util.Objects.equals(x.bold(), y.bold())
                    || !java.util.Objects.equals(x.italic(), y.italic())) {
                return false;
            }
        }
        return true;
    }

    private static String normalizeOperator(StyleRule rule) {
        if (rule.operator() == null) {
            return null;
        }
        try {
            return StyleOperator.parse(rule.operator()).name();
        } catch (IllegalArgumentException e) {
            return rule.operator();
        }
    }

    /** Columns referenced by rules that no longer exist in the supplied label/name set. */
    public static List<String> staleRuleColumns(List<StyleRule> rules, Set<String> availableNames) {
        Set<String> stale = new LinkedHashSet<>();
        if (rules != null) {
            for (StyleRule rule : rules) {
                if (rule != null && (rule.columnName() == null || !availableNames.contains(rule.columnName()))) {
                    stale.add(rule.columnName());
                }
            }
        }
        return new ArrayList<>(stale);
    }
}
