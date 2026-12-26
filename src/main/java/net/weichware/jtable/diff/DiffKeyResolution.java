package net.weichware.jtable.diff;

/** How duplicate normalized keys are handled when comparing two sources. */
public enum DiffKeyResolution {
    REQUIRE_UNIQUE,
    PAIR_DUPLICATES_BY_ORDER,
    ALL_COMPARED_COLUMNS
}
