package net.weichware.jtable.model;

import java.util.Locale;

/** Operators supported by conditional style rules and the visual view builder filters. */
public enum StyleOperator {
    EQ,
    NE,
    GT,
    GE,
    LT,
    LE,
    BETWEEN,
    CONTAINS,
    STARTS_WITH,
    IS_NULL;

    public static StyleOperator parse(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("Style operator is required");
        }
        try {
            return valueOf(text.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown style operator: " + text);
        }
    }

    public static boolean isKnown(String text) {
        try {
            parse(text);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public boolean usesLiteral1() {
        return this != IS_NULL;
    }

    public boolean usesLiteral2() {
        return this == BETWEEN;
    }
}
