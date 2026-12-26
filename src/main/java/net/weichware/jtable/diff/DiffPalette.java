package net.weichware.jtable.diff;

import java.awt.Color;

/** Fixed testable semantic palette for light and dark diff rendering. */
public final class DiffPalette {

    public record Colors(Color addedBackground, Color removedBackground, Color changedBackground,
                         Color addedForeground, Color removedForeground, Color changedForeground,
                         Color addedBorder, Color removedBorder, Color changedBorder) {
    }

    public static final Color LIGHT_ADDED = new Color(0xDDF4E4);
    public static final Color LIGHT_REMOVED = new Color(0xFBE0E0);
    public static final Color LIGHT_CHANGED = new Color(0xD8E8FF);
    public static final Color DARK_ADDED = new Color(0x1E4D2B);
    public static final Color DARK_REMOVED = new Color(0x5A2222);
    public static final Color DARK_CHANGED = new Color(0x1F3A5F);

    private static final Colors LIGHT = new Colors(
            LIGHT_ADDED, LIGHT_REMOVED, LIGHT_CHANGED,
            new Color(0x163D22), new Color(0x6E1B1B), new Color(0x173A66),
            new Color(0x1E7A3A), new Color(0xB23A3A), new Color(0x2E6DB4));
    private static final Colors DARK = new Colors(
            DARK_ADDED, DARK_REMOVED, DARK_CHANGED,
            new Color(0xD7F5DE), new Color(0xF8D7D7), new Color(0xD6E6FF),
            new Color(0x4CAF6A), new Color(0xD96A6A), new Color(0x5B9BD5));

    private DiffPalette() {
    }

    public static Colors colors(boolean dark) {
        return dark ? DARK : LIGHT;
    }

    /** Semantic background for a cell, or null for default table background. */
    public static Color background(DiffRowState state, boolean different, boolean dark) {
        Colors colors = colors(dark);
        if (state == DiffRowState.ADDED) {
            return colors.addedBackground();
        }
        if (state == DiffRowState.REMOVED) {
            return colors.removedBackground();
        }
        if (state == DiffRowState.CHANGED && different) {
            return colors.changedBackground();
        }
        if (state == DiffRowState.EQUAL && different) {
            return colors.changedBackground();
        }
        return null;
    }

    public static Color foreground(DiffRowState state, boolean different, boolean dark) {
        Colors colors = colors(dark);
        if (state == DiffRowState.ADDED) {
            return colors.addedForeground();
        }
        if (state == DiffRowState.REMOVED) {
            return colors.removedForeground();
        }
        if (different && (state == DiffRowState.CHANGED || state == DiffRowState.EQUAL)) {
            return colors.changedForeground();
        }
        return null;
    }

    /** Selection inset border semantic color, or null when the cell has no diff meaning. */
    public static Color selectionBorder(DiffRowState state, boolean different, boolean dark) {
        Colors colors = colors(dark);
        if (state == DiffRowState.ADDED) {
            return colors.addedBorder();
        }
        if (state == DiffRowState.REMOVED) {
            return colors.removedBorder();
        }
        if (different) {
            return colors.changedBorder();
        }
        return null;
    }
}
