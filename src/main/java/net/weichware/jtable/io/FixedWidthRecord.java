package net.weichware.jtable.io;

import java.util.List;

/** One parsed fixed-width record with its 1-based record number and absolute starting byte offset. */
public record FixedWidthRecord(int number, long byteOffset, List<FixedWidthField> fields) {

    public FixedWidthRecord {
        fields = fields == null ? List.of() : List.copyOf(fields);
    }
}
