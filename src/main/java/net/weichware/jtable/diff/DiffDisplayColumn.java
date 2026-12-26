package net.weichware.jtable.diff;

import net.weichware.jtable.model.ColumnMeta;

/**
 * One aligned display column in a diff result. Metadata for each side comes from that side's
 * physical source column, allowing cross-type mapped columns without coercion.
 */
public record DiffDisplayColumn(
        DiffColumnRule rule,
        ColumnMeta leftMeta,
        ColumnMeta rightMeta) {

    public boolean mapped() {
        return leftMeta != null && rightMeta != null;
    }

    public boolean leftPresent() {
        return leftMeta != null;
    }

    public boolean rightPresent() {
        return rightMeta != null;
    }

    public String leftLabel() {
        return leftMeta != null ? leftMeta.name() : "";
    }

    public String rightLabel() {
        return rightMeta != null ? rightMeta.name() : "";
    }

    public String key() {
        return (leftLabel() + "\u0000" + rightLabel());
    }
}
