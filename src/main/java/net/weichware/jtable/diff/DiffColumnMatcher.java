package net.weichware.jtable.diff;

import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TableMeta;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Auto-pairing, default key selection and saved-definition loading against current schemas. */
public final class DiffColumnMatcher {

    private DiffColumnMatcher() {
    }

    /** Auto-pairs columns by case-insensitive, locale-independent name in A then B-only order. */
    public static List<DiffColumnRule> autoMatch(TableMeta metaA, TableMeta metaB) {
        List<DiffColumnRule> rules = new ArrayList<>();
        Set<String> matchedB = new HashSet<>();
        for (ColumnMeta columnA : metaA.columns()) {
            ColumnMeta columnB = findIgnoreCase(metaB, columnA.name());
            if (columnB != null) {
                rules.add(DiffColumnRule.mapped(columnA.name(), columnB.name()));
                matchedB.add(columnB.name().toLowerCase(Locale.ROOT));
            } else {
                rules.add(DiffColumnRule.unmatchedA(columnA.name()));
            }
        }
        for (ColumnMeta columnB : metaB.columns()) {
            if (!matchedB.contains(columnB.name().toLowerCase(Locale.ROOT))) {
                rules.add(DiffColumnRule.unmatchedB(columnB.name()));
            }
        }
        return List.copyOf(rules);
    }

    /**
     * Selects key columns only when both sources have primary keys and mapped PK pairs
     * correspond exactly. Otherwise clears all key flags.
     */
    public static List<DiffColumnRule> preselectKeys(TableMeta metaA, TableMeta metaB,
                                                     List<DiffColumnRule> rules) {
        List<DiffColumnRule> result = new ArrayList<>();
        boolean select = metaA.hasPrimaryKey() && metaB.hasPrimaryKey();
        if (select) {
            Set<String> pkA = new HashSet<>();
            Set<String> pkB = new HashSet<>();
            for (ColumnMeta column : metaA.primaryKeyColumns()) {
                pkA.add(column.name().toLowerCase(Locale.ROOT));
            }
            for (ColumnMeta column : metaB.primaryKeyColumns()) {
                pkB.add(column.name().toLowerCase(Locale.ROOT));
            }
            Set<String> mappedPkA = new HashSet<>();
            Set<String> mappedPkB = new HashSet<>();
            for (DiffColumnRule rule : rules) {
                if (!rule.mapped()) {
                    continue;
                }
                boolean isA = pkA.contains(rule.columnA().toLowerCase(Locale.ROOT));
                boolean isB = pkB.contains(rule.columnB().toLowerCase(Locale.ROOT));
                if (isA != isB) {
                    select = false;
                    break;
                }
                if (isA) {
                    mappedPkA.add(rule.columnA().toLowerCase(Locale.ROOT));
                    mappedPkB.add(rule.columnB().toLowerCase(Locale.ROOT));
                }
            }
            if (select && (!mappedPkA.equals(pkA) || !mappedPkB.equals(pkB))) {
                select = false;
            }
        }
        for (DiffColumnRule rule : rules) {
            boolean key = select && rule.mapped()
                    && pkA(metaA, rule.columnA()) && pkB(metaB, rule.columnB());
            if (key) {
                DiffColumnRule next = rule.withKey(false).withKey(true);
                result.add(next);
            } else {
                result.add(rule.withKey(false));
            }
        }
        return List.copyOf(result);
    }

    private static boolean pkA(TableMeta meta, String name) {
        ColumnMeta column = meta.column(name);
        return column != null && column.primaryKey();
    }

    private static boolean pkB(TableMeta meta, String name) {
        ColumnMeta column = meta.column(name);
        return column != null && column.primaryKey();
    }

    /** Fresh auto-matched defaults including PK preselect. */
    public static DiffConfig defaultConfig(DiffSource sourceA, DiffSource sourceB,
                                           TableMeta metaA, TableMeta metaB) {
        List<DiffColumnRule> rules = preselectKeys(metaA, metaB, autoMatch(metaA, metaB));
        return new DiffConfig(sourceA, sourceB, rules, DiffKeyResolution.REQUIRE_UNIQUE,
                DiffConfig.CURRENT_VERSION);
    }

    /**
     * Loads a saved definition against current schemas: saved rules are retained (missing
     * source columns become unresolved visible rows) and new source columns are appended as
     * important EXACT unmatched rules flagged newColumn.
     */
    public static DiffConfig loadDefinition(DiffConfig saved, TableMeta metaA, TableMeta metaB) {
        List<DiffColumnRule> rules = new ArrayList<>();
        Set<String> coveredA = new HashSet<>();
        Set<String> coveredB = new HashSet<>();
        for (DiffColumnRule rule : saved.rules()) {
            ColumnMeta actualA = rule.columnA() == null ? null : findIgnoreCase(metaA, rule.columnA());
            ColumnMeta actualB = rule.columnB() == null ? null : findIgnoreCase(metaB, rule.columnB());
            String nameA = rule.columnA() == null ? null : actualA != null ? actualA.name() : rule.columnA();
            String nameB = rule.columnB() == null ? null : actualB != null ? actualB.name() : rule.columnB();
            if (actualA != null) {
                coveredA.add(actualA.name().toLowerCase(Locale.ROOT));
            }
            if (actualB != null) {
                coveredB.add(actualB.name().toLowerCase(Locale.ROOT));
            }
            rules.add(new DiffColumnRule(nameA, nameB, rule.ignored(), rule.unimportant(), rule.key(),
                    rule.mode(), rule.effectiveAbsoluteTolerance(), rule.effectiveRelativeTolerance(),
                    rule.blankEqualsNull(), rule.newColumn()));
        }
        for (ColumnMeta column : metaA.columns()) {
            if (!coveredA.contains(column.name().toLowerCase(Locale.ROOT))) {
                rules.add(DiffColumnRule.unmatchedA(column.name()).withNewColumn(true));
            }
        }
        for (ColumnMeta column : metaB.columns()) {
            if (!coveredB.contains(column.name().toLowerCase(Locale.ROOT))) {
                rules.add(DiffColumnRule.unmatchedB(column.name()).withNewColumn(true));
            }
        }
        return new DiffConfig(saved.sourceA(), saved.sourceB(), rules, saved.keyResolution(), saved.version());
    }

    public static ColumnMeta findIgnoreCase(TableMeta meta, String name) {
        if (meta == null || name == null) {
            return null;
        }
        for (ColumnMeta column : meta.columns()) {
            if (column.name().equalsIgnoreCase(name)) {
                return column;
            }
        }
        return null;
    }

    public static boolean hasUnresolved(TableMeta metaA, TableMeta metaB, List<DiffColumnRule> rules) {
        for (DiffColumnRule rule : rules) {
            if (rule.columnA() != null && findIgnoreCase(metaA, rule.columnA()) == null) {
                return true;
            }
            if (rule.columnB() != null && findIgnoreCase(metaB, rule.columnB()) == null) {
                return true;
            }
        }
        return false;
    }
}
