package net.weichware.jtable.model;

/** Ordered conditional style rule (M3 UI; schema introduced in M1). */
public record StyleRule(
        String ownerScope,
        String ownerId,
        int ordinal,
        String columnName,
        String operator,
        String literal1,
        String literal2,
        Integer fgArgb,
        Integer bgArgb,
        Boolean bold,
        Boolean italic) {
}
