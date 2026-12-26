package net.weichware.jtable.diff;

/** One aligned result cell holding independent left (A) and right (B) values. */
public record DiffCell(Object leftValue, Object rightValue,
                       boolean leftPresent, boolean rightPresent, boolean different) {
}
