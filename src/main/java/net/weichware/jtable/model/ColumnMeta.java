package net.weichware.jtable.model;

import java.util.Locale;

/** One physical table column with JDBC metadata and H2-specific identity/generated flags. */
public record ColumnMeta(
        String name,
        int jdbcType,
        String typeName,
        int size,
        int decimalDigits,
        boolean nullable,
        int ordinal,
        String defaultValue,
        boolean primaryKey,
        int pkPosition,
        boolean identity,
        boolean generated,
        DataCategory category) {

    public ColumnMeta {
        typeName = typeName == null ? "" : typeName;
        name = name == null ? "" : name;
    }

    /** True when the cell can be edited inline in the grid. */
    public boolean isEditable() {
        return category.isEditable() && !identity && !generated;
    }

    public boolean isText() {
        return category == DataCategory.TEXT;
    }

    public boolean isBlob() {
        String upper = typeName.toUpperCase(Locale.ROOT);
        return upper.contains("BLOB") || upper.contains("BINARY LARGE OBJECT");
    }

    public boolean isClob() {
        String upper = typeName.toUpperCase(Locale.ROOT);
        return upper.contains("CLOB") || upper.contains("CHARACTER LARGE OBJECT");
    }

    public boolean isBinary() {
        return category == DataCategory.BINARY;
    }

    public boolean isListable() {
        return category.isListable();
    }

    /** Short display text for the column type (properties panel). */
    public String displayType() {
        if (category == DataCategory.DECIMAL && size > 0) {
            return "DECIMAL(" + size + "," + decimalDigits + ")";
        }
        if (category == DataCategory.TEXT && size > 0 && size < 1_000_000_000) {
            return typeName + "(" + size + ")";
        }
        return typeName;
    }
}
