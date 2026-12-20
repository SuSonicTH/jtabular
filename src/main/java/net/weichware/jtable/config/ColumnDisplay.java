package net.weichware.jtable.config;

import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;

import java.util.Locale;

/**
 * Effective display settings for one column: label, visibility, order index, width px,
 * alignment override and format override pattern. Resolution precedence is column &gt;
 * table/view &gt; file snapshot &gt; built-in/type default.
 */
public record ColumnDisplay(String columnName, String label, boolean visible, int order, int width,
                            Alignment alignment, String formatOverride) {

    public enum Alignment {
        DEFAULT, LEFT, CENTER, RIGHT;

        public static Alignment parse(String text) {
            if (text == null || text.isBlank()) {
                return DEFAULT;
            }
            try {
                return valueOf(text.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return DEFAULT;
            }
        }

        public String displayName() {
            return switch (this) {
                case DEFAULT -> "Default";
                case LEFT -> "Left";
                case CENTER -> "Center";
                case RIGHT -> "Right";
            };
        }

        @Override
        public String toString() {
            return displayName();
        }
    }

    public static final int DEFAULT_WIDTH = 140;
    public static final int MIN_WIDTH = 20;
    public static final int MAX_WIDTH = 5000;

    public ColumnDisplay {
        columnName = columnName == null ? "" : columnName;
        label = label == null || label.isBlank() ? columnName : label;
        width = width <= 0 ? DEFAULT_WIDTH : width;
        alignment = alignment == null ? Alignment.DEFAULT : alignment;
        formatOverride = formatOverride == null ? "" : formatOverride;
    }

    /** Concrete alignment used for rendering after applying the type default when DEFAULT. */
    public Alignment effectiveAlignment(ColumnMeta column) {
        if (alignment != Alignment.DEFAULT) {
            return alignment;
        }
        DataCategory category = column == null ? DataCategory.OTHER : column.category();
        if (category.isNumeric()) {
            return Alignment.RIGHT;
        }
        if (category == DataCategory.BOOLEAN) {
            return Alignment.CENTER;
        }
        return Alignment.LEFT;
    }
}
