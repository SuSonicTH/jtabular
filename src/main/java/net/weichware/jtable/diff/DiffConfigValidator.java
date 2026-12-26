package net.weichware.jtable.diff;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Shared validation and canonicalization used by both the setup UI and JSON loading. */
public final class DiffConfigValidator {

    public static final class DiffValidationException extends IllegalArgumentException {
        public DiffValidationException(String message) {
            super(message);
        }
    }

    private DiffConfigValidator() {
    }

    /** Validates and canonicalizes a configuration, throwing a user-facing exception on error. */
    public static DiffConfig normalize(DiffConfig input) {
        if (input == null) {
            throw new DiffValidationException("Diff configuration is required");
        }
        if (input.sourceA() == null || input.sourceB() == null) {
            throw new DiffValidationException("Both Table A and Table B sources are required");
        }
        if (input.version() > DiffConfig.CURRENT_VERSION) {
            throw new DiffValidationException("Diff configuration was created by a newer jtabular "
                    + "(config version " + input.version() + ", supported " + DiffConfig.CURRENT_VERSION + ")");
        }
        if (input.version() < 1) {
            throw new DiffValidationException("Invalid diff configuration version " + input.version());
        }
        List<DiffColumnRule> normalizedRules = new ArrayList<>();
        Set<String> usedA = new HashSet<>();
        Set<String> usedB = new HashSet<>();
        boolean hasMappedImportant = false;
        for (int i = 0; i < input.rules().size(); i++) {
            DiffColumnRule rule = input.rules().get(i);
            if (rule == null) {
                throw new DiffValidationException("Column rule " + (i + 1) + " is missing");
            }
            if (rule.columnA() == null && rule.columnB() == null) {
                throw new DiffValidationException("Column rule " + (i + 1) + " must reference a column");
            }
            int flagCount = (rule.ignored() ? 1 : 0) + (rule.unimportant() ? 1 : 0) + (rule.key() ? 1 : 0);
            if (flagCount > 1) {
                throw new DiffValidationException("Column rule " + describe(rule)
                        + " cannot combine ignored, unimportant and key flags");
            }
            DiffMatchMode mode = rule.mode() == null ? DiffMatchMode.EXACT : rule.mode();
            BigDecimal abs = rule.effectiveAbsoluteTolerance();
            BigDecimal rel = rule.effectiveRelativeTolerance();
            if (abs.signum() < 0 || rel.signum() < 0) {
                throw new DiffValidationException("Tolerance values cannot be negative for " + describe(rule));
            }
            if (abs.stripTrailingZeros().abs().compareTo(new BigDecimal("1e308")) > 0
                    || rel.stripTrailingZeros().abs().compareTo(new BigDecimal("1e308")) > 0) {
                throw new DiffValidationException("Tolerance values must be finite for " + describe(rule));
            }
            boolean hasTolerance = abs.signum() != 0 || rel.signum() != 0;
            if (mode != DiffMatchMode.NUMERIC_TOLERANCE && hasTolerance) {
                throw new DiffValidationException("Tolerance values are only allowed with numeric tolerance mode ("
                        + describe(rule) + ")");
            }
            if (mode != DiffMatchMode.NUMERIC_TOLERANCE) {
                abs = BigDecimal.ZERO;
                rel = BigDecimal.ZERO;
            }
            if (mode == DiffMatchMode.EXACT) {
                rule = new DiffColumnRule(rule.columnA(), rule.columnB(), rule.ignored(), rule.unimportant(),
                        rule.key(), mode, abs, rel, false, rule.newColumn());
            } else {
                rule = new DiffColumnRule(rule.columnA(), rule.columnB(), rule.ignored(), rule.unimportant(),
                        rule.key(), mode, abs, rel, rule.blankEqualsNull(), rule.newColumn());
            }
            if (!rule.mapped()) {
                if (rule.key()) {
                    throw new DiffValidationException("Unmatched column " + describe(rule) + " cannot be a key");
                }
                rule = new DiffColumnRule(rule.columnA(), rule.columnB(), rule.ignored(), rule.unimportant(),
                        false, DiffMatchMode.EXACT, BigDecimal.ZERO, BigDecimal.ZERO, false, rule.newColumn());
            } else {
                if (rule.key() && (rule.ignored() || rule.unimportant())) {
                    throw new DiffValidationException("Key column " + describe(rule)
                            + " cannot be ignored or unimportant");
                }
                if (rule.key() && mode == DiffMatchMode.NUMERIC_TOLERANCE) {
                    throw new DiffValidationException("Key column " + describe(rule)
                            + " cannot use numeric tolerance mode");
                }
            }
            if (rule.columnA() != null) {
                String key = rule.columnA().toLowerCase(Locale.ROOT);
                if (!usedA.add(key)) {
                    throw new DiffValidationException("Column A \"" + rule.columnA()
                            + "\" is mapped to more than one rule");
                }
            }
            if (rule.columnB() != null) {
                String key = rule.columnB().toLowerCase(Locale.ROOT);
                if (!usedB.add(key)) {
                    throw new DiffValidationException("Column B \"" + rule.columnB()
                            + "\" is mapped to more than one rule");
                }
            }
            if (rule.mapped() && !rule.ignored()) {
                hasMappedImportant = true;
            }
            normalizedRules.add(rule);
        }
        if (!hasMappedImportant) {
            throw new DiffValidationException("At least one non-ignored mapped column pair is required");
        }
        return new DiffConfig(input.sourceA(), input.sourceB(), normalizedRules,
                input.keyResolution(), input.version());
    }

    private static String describe(DiffColumnRule rule) {
        if (rule.columnA() != null && rule.columnB() != null) {
            return "\"" + rule.columnA() + "\" -> \"" + rule.columnB() + "\"";
        }
        return "\"" + (rule.columnA() != null ? rule.columnA() : rule.columnB()) + "\"";
    }

    /**
     * UI/controller remapping helper: assigning a B column already used by another rule steals
     * it. The previous rule becomes B-unmatched (or disappears when it was B-only), loses any
     * key flag, and retains its A-side ignored/unimportant flags.
     */
    public static List<DiffColumnRule> remapBColumn(List<DiffColumnRule> rules, int index, String newColumnB) {
        if (rules == null || index < 0 || index >= rules.size()) {
            throw new IllegalArgumentException("Invalid rule index");
        }
        String normalizedB = newColumnB == null || newColumnB.isBlank() ? null : newColumnB.trim();
        List<DiffColumnRule> result = new ArrayList<>(rules);
        DiffColumnRule target = result.get(index);
        if (normalizedB != null) {
            for (int j = 0; j < result.size(); j++) {
                if (j == index) {
                    continue;
                }
                DiffColumnRule other = result.get(j);
                if (other.columnB() != null && other.columnB().equalsIgnoreCase(normalizedB)) {
                    if (other.columnA() == null) {
                        // Remove and adjust the target index if it was after this rule.
                        result.remove(j);
                        if (j < index) {
                            index--;
                        }
                    } else {
                        result.set(j, canonicalizeUnmatched(
                                new DiffColumnRule(other.columnA(), null, other.ignored(), other.unimportant(),
                                        false, other.mode(), other.absoluteTolerance(), other.relativeTolerance(),
                                        other.blankEqualsNull(), other.newColumn())));
                    }
                    break;
                }
            }
        }
        DiffColumnRule updated = result.get(index).withB(normalizedB);
        if (!updated.mapped()) {
            updated = canonicalizeUnmatched(updated.withKey(false));
        }
        result.set(index, updated);
        return List.copyOf(result);
    }

    private static DiffColumnRule canonicalizeUnmatched(DiffColumnRule rule) {
        return new DiffColumnRule(rule.columnA(), rule.columnB(), rule.ignored(), rule.unimportant(), false,
                DiffMatchMode.EXACT, BigDecimal.ZERO, BigDecimal.ZERO, false, rule.newColumn());
    }

    /** Validates current rules against source metas; returns unresolved rule descriptions. */
    public static List<String> unresolvedRules(DiffConfig config,
                                               net.weichware.jtable.model.TableMeta metaA,
                                               net.weichware.jtable.model.TableMeta metaB) {
        List<String> result = new ArrayList<>();
        for (DiffColumnRule rule : config.rules()) {
            if (rule.columnA() != null && metaA.column(rule.columnA()) == null) {
                result.add("Column A \"" + rule.columnA() + "\" is missing");
            }
            if (rule.columnB() != null && metaB.column(rule.columnB()) == null) {
                result.add("Column B \"" + rule.columnB() + "\" is missing");
            }
        }
        return result;
    }
}
