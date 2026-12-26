package net.weichware.jtable.diff;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * One aligned column rule. A rule may be mapped (both names), A-unmatched (only columnA),
 * or B-unmatched (only columnB). Unmatched rules are always important unless marked ignored
 * or unimportant.
 */
public record DiffColumnRule(
        String columnA,
        String columnB,
        boolean ignored,
        boolean unimportant,
        boolean key,
        DiffMatchMode mode,
        BigDecimal absoluteTolerance,
        BigDecimal relativeTolerance,
        boolean blankEqualsNull,
        boolean newColumn) {

    public DiffColumnRule {
        columnA = blankToNull(columnA);
        columnB = blankToNull(columnB);
        mode = mode == null ? DiffMatchMode.EXACT : mode;
        absoluteTolerance = absoluteTolerance == null ? BigDecimal.ZERO : absoluteTolerance;
        relativeTolerance = relativeTolerance == null ? BigDecimal.ZERO : relativeTolerance;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    public boolean mapped() {
        return columnA != null && columnB != null;
    }

    public boolean unmatched() {
        return !mapped();
    }

    public boolean important() {
        return !ignored && !unimportant;
    }

    public static DiffColumnRule mapped(String columnA, String columnB) {
        return new DiffColumnRule(columnA, columnB, false, false, false,
                DiffMatchMode.EXACT, BigDecimal.ZERO, BigDecimal.ZERO, false, false);
    }

    public static DiffColumnRule unmatchedA(String columnA) {
        return new DiffColumnRule(columnA, null, false, false, false,
                DiffMatchMode.EXACT, BigDecimal.ZERO, BigDecimal.ZERO, false, false);
    }

    public static DiffColumnRule unmatchedB(String columnB) {
        return new DiffColumnRule(null, columnB, false, false, false,
                DiffMatchMode.EXACT, BigDecimal.ZERO, BigDecimal.ZERO, false, false);
    }

    public DiffColumnRule withEmptyColumn() {
        return new DiffColumnRule(null, null, ignored, unimportant, key, mode,
                absoluteTolerance, relativeTolerance, blankEqualsNull, newColumn);
    }

    public DiffColumnRule withA(String value) {
        return new DiffColumnRule(value, columnB, ignored, unimportant, key, mode,
                absoluteTolerance, relativeTolerance, blankEqualsNull, newColumn);
    }

    public DiffColumnRule withB(String value) {
        return new DiffColumnRule(columnA, value, ignored, unimportant, key, mode,
                absoluteTolerance, relativeTolerance, blankEqualsNull, newColumn);
    }

    public DiffColumnRule withIgnored(boolean value) {
        return new DiffColumnRule(columnA, columnB, value, false, false, mode,
                absoluteTolerance, relativeTolerance, blankEqualsNull, newColumn);
    }

    public DiffColumnRule withUnimportant(boolean value) {
        return new DiffColumnRule(columnA, columnB, false, value, false, mode,
                absoluteTolerance, relativeTolerance, blankEqualsNull, newColumn);
    }

    public DiffColumnRule withKey(boolean value) {
        boolean keep = value && mapped() && !ignored && !unimportant;
        DiffMatchMode nextMode = keep && mode.numericTolerance() ? DiffMatchMode.EXACT : mode;
        BigDecimal abs = nextMode.numericTolerance() ? absoluteTolerance : BigDecimal.ZERO;
        BigDecimal rel = nextMode.numericTolerance() ? relativeTolerance : BigDecimal.ZERO;
        return new DiffColumnRule(columnA, columnB, ignored, unimportant, keep, nextMode, abs, rel,
                nextMode.isExact() ? false : blankEqualsNull, newColumn);
    }

    public DiffColumnRule withMode(DiffMatchMode value) {
        DiffMatchMode next = value == null ? DiffMatchMode.EXACT : value;
        boolean nextKey = key;
        if (next.numericTolerance() && nextKey) {
            nextKey = false;
        }
        BigDecimal abs = next.numericTolerance() ? absoluteTolerance : BigDecimal.ZERO;
        BigDecimal rel = next.numericTolerance() ? relativeTolerance : BigDecimal.ZERO;
        boolean blank = next.isExact() ? false : blankEqualsNull;
        return new DiffColumnRule(columnA, columnB, ignored, unimportant, nextKey, next, abs, rel,
                blank, newColumn);
    }

    public DiffColumnRule withAbsoluteTolerance(BigDecimal value) {
        return new DiffColumnRule(columnA, columnB, ignored, unimportant, key, mode,
                value == null ? BigDecimal.ZERO : value, relativeTolerance, blankEqualsNull, newColumn);
    }

    public DiffColumnRule withRelativeTolerance(BigDecimal value) {
        return new DiffColumnRule(columnA, columnB, ignored, unimportant, key, mode,
                absoluteTolerance, value == null ? BigDecimal.ZERO : value, blankEqualsNull, newColumn);
    }

    public DiffColumnRule withBlankEqualsNull(boolean value) {
        return new DiffColumnRule(columnA, columnB, ignored, unimportant, key, mode,
                absoluteTolerance, relativeTolerance, !mode.isExact() && value, newColumn);
    }

    public DiffColumnRule withNewColumn(boolean value) {
        if (newColumn == value) {
            return this;
        }
        return new DiffColumnRule(columnA, columnB, ignored, unimportant, key, mode,
                absoluteTolerance, relativeTolerance, blankEqualsNull, value);
    }

    public BigDecimal effectiveAbsoluteTolerance() {
        return absoluteTolerance == null ? BigDecimal.ZERO : absoluteTolerance;
    }

    public BigDecimal effectiveRelativeTolerance() {
        return relativeTolerance == null ? BigDecimal.ZERO : relativeTolerance;
    }

    /** Structural equality used by the setup controller (ignores transient new-column flag). */
    public boolean sameStructure(DiffColumnRule other) {
        if (other == null) {
            return false;
        }
        return Objects.equals(columnA, other.columnA)
                && Objects.equals(columnB, other.columnB)
                && ignored == other.ignored
                && unimportant == other.unimportant
                && key == other.key
                && mode == other.mode
                && effectiveAbsoluteTolerance().compareTo(other.effectiveAbsoluteTolerance()) == 0
                && effectiveRelativeTolerance().compareTo(other.effectiveRelativeTolerance()) == 0
                && blankEqualsNull == other.blankEqualsNull;
    }
}
