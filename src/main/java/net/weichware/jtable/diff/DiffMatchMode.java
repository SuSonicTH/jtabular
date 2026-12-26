package net.weichware.jtable.diff;

import java.util.Locale;

/** Value comparison mode for one mapped column pair. */
public enum DiffMatchMode {
    EXACT,
    TRIM,
    CASE_INSENSITIVE,
    TRIM_CASE_INSENSITIVE,
    NUMERIC_TOLERANCE;

    public boolean trims() {
        return this == TRIM || this == TRIM_CASE_INSENSITIVE;
    }

    public boolean foldsCase() {
        return this == CASE_INSENSITIVE || this == TRIM_CASE_INSENSITIVE;
    }

    public boolean numericTolerance() {
        return this == NUMERIC_TOLERANCE;
    }

    public boolean isExact() {
        return this == EXACT;
    }

    static String key(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }
}
