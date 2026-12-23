package net.weichware.jtable.ui;

import java.util.Locale;
import java.util.Optional;

/** Supported application zoom levels, ordered from smallest to largest. */
public enum UiZoomLevel {
    Z50(50),
    Z67(67),
    Z75(75),
    Z80(80),
    Z90(90),
    Z100(100),
    Z110(110),
    Z125(125),
    Z150(150),
    Z175(175),
    Z200(200);

    public static final UiZoomLevel DEFAULT = Z100;

    private final int percent;

    UiZoomLevel(int percent) {
        this.percent = percent;
    }

    public int percent() {
        return percent;
    }

    public float factor() {
        return percent / 100f;
    }

    public String label() {
        return percent + "%";
    }

    public Optional<UiZoomLevel> higher() {
        int next = ordinal() + 1;
        return next < values().length ? Optional.of(values()[next]) : Optional.empty();
    }

    public Optional<UiZoomLevel> lower() {
        int previous = ordinal() - 1;
        return previous >= 0 ? Optional.of(values()[previous]) : Optional.empty();
    }

    /** Moves {@code steps} levels upward (positive) or downward (negative), stopping at the ends. */
    public UiZoomLevel shift(int steps) {
        int target = Math.max(0, Math.min(values().length - 1, ordinal() + steps));
        return values()[target];
    }

    /** Parses the persisted percentage form, falling back to 100% for absent or unknown values. */
    public static UiZoomLevel parseStored(String stored) {
        if (stored == null || stored.isBlank()) {
            return DEFAULT;
        }
        String value = stored.trim().toLowerCase(Locale.ROOT);
        if (value.endsWith("%")) {
            value = value.substring(0, value.length() - 1).trim();
        }
        try {
            int percent = Integer.parseInt(value);
            for (UiZoomLevel level : values()) {
                if (level.percent == percent) {
                    return level;
                }
            }
        } catch (NumberFormatException ignored) {
            // Unknown UI state falls back to the default instead of failing startup.
        }
        return DEFAULT;
    }
}
