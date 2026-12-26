package net.weichware.jtable.io;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Complete fixed-width format specification shared by import and export. */
public record FixedWidthSpec(FixedWidthCharset charset,
                             FixedWidthMarker marker,
                             FixedWidthPadding padding,
                             FixedWidthLineTerminator lineTerminator,
                             FixedWidthOverlongPolicy overlongPolicy,
                             List<FixedWidthColumn> columns) {

    public FixedWidthSpec(FixedWidthCharset charset, FixedWidthMarker marker, FixedWidthPadding padding,
                          FixedWidthLineTerminator lineTerminator, FixedWidthOverlongPolicy overlongPolicy,
                          List<FixedWidthColumn> columns) {
        if (charset == null) {
            throw new IllegalArgumentException("Fixed-width character set is required");
        }
        if (marker == null) {
            throw new IllegalArgumentException("Fixed-width NUL marker mode is required");
        }
        if (padding == null) {
            throw new IllegalArgumentException("Fixed-width padding is required");
        }
        if (lineTerminator == null) {
            throw new IllegalArgumentException("Fixed-width line terminator is required");
        }
        if (overlongPolicy == null) {
            throw new IllegalArgumentException("Fixed-width overlong policy is required");
        }
        List<FixedWidthColumn> copied = columns == null ? List.of() : List.copyOf(columns);
        if (copied.isEmpty()) {
            throw new IllegalArgumentException("At least one fixed-width column is required");
        }
        Set<String> names = new HashSet<>();
        for (int i = 0; i < copied.size(); i++) {
            FixedWidthColumn column = copied.get(i);
            if (column == null) {
                throw new IllegalArgumentException("Fixed-width column " + (i + 1) + " is missing");
            }
            if (!names.add(CsvHeaders.identifierKey(column.name()))) {
                throw new IllegalArgumentException("Duplicate fixed-width column name \"" + column.name()
                        + "\" (names are case-insensitive)");
            }
        }
        this.charset = charset;
        this.marker = marker;
        this.padding = padding;
        this.lineTerminator = lineTerminator;
        this.overlongPolicy = overlongPolicy;
        this.columns = copied;
        // Constructing the layout validates checked arithmetic and the record-size guard.
        new FixedWidthLayout(this);
    }

    public static FixedWidthSpec defaults(List<FixedWidthColumn> columns) {
        return new FixedWidthSpec(FixedWidthCharset.UTF_8, FixedWidthMarker.NONE,
                FixedWidthPadding.space(), FixedWidthLineTerminator.lf(),
                FixedWidthOverlongPolicy.ERROR, columns);
    }
}
