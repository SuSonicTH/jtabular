package net.weichware.jtable.io;

/**
 * One configured CSV column: final header/name, H2 type, optional date/time pattern and
 * create-table constraints. Primary-key and identity columns are always non-nullable.
 */
public record CsvColumnConfig(String name, CsvTypeSpec type, String formatPattern,
                              boolean nullable, boolean primaryKey, boolean identity) {

    public CsvColumnConfig {
        name = name == null ? "" : name;
        if (type == null) {
            throw new IllegalArgumentException("Column type is required");
        }
        formatPattern = formatPattern == null ? "" : formatPattern.trim();
        if (primaryKey || identity) {
            nullable = false;
        }
        if (identity && !supportsIdentity(type)) {
            throw new IllegalArgumentException("Identity requires an integer type");
        }
    }

    /** Backward-compatible nullable column without constraints. */
    public CsvColumnConfig(String name, CsvTypeSpec type, String formatPattern) {
        this(name, type, formatPattern, true, false, false);
    }

    public static boolean supportsIdentity(CsvTypeSpec type) {
        return type != null && (type.base() == CsvTypeSpec.Base.SMALLINT
                || type.base() == CsvTypeSpec.Base.INTEGER || type.base() == CsvTypeSpec.Base.BIGINT);
    }

    public CsvColumnConfig withName(String newName) {
        return new CsvColumnConfig(newName, type, formatPattern, nullable, primaryKey, identity);
    }

    public CsvColumnConfig withType(CsvTypeSpec newType) {
        boolean keepIdentity = identity && supportsIdentity(newType);
        return new CsvColumnConfig(name, newType, formatPattern, nullable, primaryKey, keepIdentity);
    }

    public CsvColumnConfig withFormatPattern(String pattern) {
        return new CsvColumnConfig(name, type, pattern, nullable, primaryKey, identity);
    }

    public CsvColumnConfig withConstraints(boolean newNullable, boolean newPrimaryKey, boolean newIdentity) {
        return new CsvColumnConfig(name, type, formatPattern, newNullable, newPrimaryKey, newIdentity);
    }

    public CsvColumnConfig withNullable(boolean newNullable) {
        return withConstraints(newNullable, primaryKey, identity);
    }

    public CsvColumnConfig withPrimaryKey(boolean newPrimaryKey) {
        return withConstraints(nullable, newPrimaryKey, identity);
    }

    public CsvColumnConfig withIdentity(boolean newIdentity) {
        return withConstraints(nullable, primaryKey, newIdentity);
    }
}
