package net.weichware.jtable.io;

/** One configured CSV column: final header/name, H2 type and optional date/time pattern. */
public record CsvColumnConfig(String name, CsvTypeSpec type, String formatPattern) {

    public CsvColumnConfig {
        name = name == null ? "" : name.trim();
        if (type == null) {
            throw new IllegalArgumentException("Column type is required");
        }
        formatPattern = formatPattern == null ? "" : formatPattern.trim();
    }

    public CsvColumnConfig withName(String newName) {
        return new CsvColumnConfig(newName, type, formatPattern);
    }

    public CsvColumnConfig withType(CsvTypeSpec newType) {
        return new CsvColumnConfig(name, newType, formatPattern);
    }

    public CsvColumnConfig withFormatPattern(String pattern) {
        return new CsvColumnConfig(name, type, pattern);
    }
}
