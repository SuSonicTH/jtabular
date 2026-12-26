package net.weichware.jtable.io;

/** One fixed-width column: name, byte width, type/pattern, alignment and empty-field policy. */
public record FixedWidthColumn(String name, int width, CsvTypeSpec type, String formatPattern,
                               FixedWidthAlignment alignment, boolean emptyAsNull) {

    public FixedWidthColumn {
        name = name == null ? "" : name.trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("Fixed-width column name is required");
        }
        if (width <= 0) {
            throw new IllegalArgumentException("Column \"" + name + "\" width must be a positive byte count");
        }
        if (type == null) {
            throw new IllegalArgumentException("Column \"" + name + "\" type is required");
        }
        formatPattern = formatPattern == null ? "" : formatPattern.trim();
        if (alignment == null) {
            throw new IllegalArgumentException("Column \"" + name + "\" alignment is required");
        }
        CsvValueConverter.validateFormatPattern(new CsvColumnConfig(name, type, formatPattern));
    }

    public FixedWidthColumn(String name, int width, CsvTypeSpec type, String formatPattern,
                            FixedWidthAlignment alignment) {
        this(name, width, type, formatPattern, alignment, true);
    }

    public CsvColumnConfig asCsvColumn() {
        return new CsvColumnConfig(name, type, formatPattern, true, false, false);
    }

    public boolean binary() {
        return type.base() == CsvTypeSpec.Base.BLOB;
    }

    public int contentCapacity(FixedWidthMarker marker) {
        return marker == FixedWidthMarker.INSIDE ? width - 1 : width;
    }

    public int storageWidth(FixedWidthMarker marker) {
        return width + (marker == FixedWidthMarker.OUTSIDE ? 1 : 0);
    }
}
