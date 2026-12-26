package net.weichware.jtable.io;

import java.util.List;

/**
 * Precomputed fixed-width record layout with checked field/record arithmetic and a practical
 * record-size guard. A record is the sum of field storage widths plus one marker byte per field
 * for outside markers plus the line terminator.
 */
public final class FixedWidthLayout {

    /** Practical guard against accidentally creating multi-gigabyte record buffers. */
    public static final int MAX_RECORD_BYTES = 4_000_000;

    private final FixedWidthSpec spec;
    private final int[] fieldOffsets;
    private final int[] fieldStorageLengths;
    private final int[] contentCapacities;
    private final int dataLength;
    private final int recordLength;

    public FixedWidthLayout(FixedWidthSpec spec) {
        if (spec == null) {
            throw new IllegalArgumentException("Fixed-width specification is required");
        }
        this.spec = spec;
        List<FixedWidthColumn> columns = spec.columns();
        if (columns == null || columns.isEmpty()) {
            throw new IllegalArgumentException("At least one fixed-width column is required");
        }
        this.fieldOffsets = new int[columns.size()];
        this.fieldStorageLengths = new int[columns.size()];
        this.contentCapacities = new int[columns.size()];
        long cursor = 0;
        for (int i = 0; i < columns.size(); i++) {
            FixedWidthColumn column = columns.get(i);
            if (column.width() <= 0) {
                throw new IllegalArgumentException("Column \"" + column.name()
                        + "\" width must be a positive byte count");
            }
            long storage = (long) column.width() + (spec.marker() == FixedWidthMarker.OUTSIDE ? 1L : 0L);
            if (storage > MAX_RECORD_BYTES) {
                throw new IllegalArgumentException("Column \"" + column.name() + "\" width " + column.width()
                        + " exceeds the maximum record size of " + MAX_RECORD_BYTES + " bytes");
            }
            long next = cursor + storage;
            if (next > MAX_RECORD_BYTES) {
                throw new IllegalArgumentException("Fixed-width record length exceeds the maximum of "
                        + MAX_RECORD_BYTES + " bytes");
            }
            fieldOffsets[i] = (int) cursor;
            fieldStorageLengths[i] = (int) storage;
            contentCapacities[i] = column.contentCapacity(spec.marker());
            cursor = next;
        }
        long withTerminator = cursor + spec.lineTerminator().length();
        if (withTerminator > MAX_RECORD_BYTES) {
            throw new IllegalArgumentException("Fixed-width record length " + withTerminator
                    + " exceeds the maximum of " + MAX_RECORD_BYTES + " bytes");
        }
        this.dataLength = (int) cursor;
        this.recordLength = (int) withTerminator;
    }

    public FixedWidthSpec spec() {
        return spec;
    }

    public int columnCount() {
        return fieldOffsets.length;
    }

    public int fieldOffset(int columnIndex) {
        return fieldOffsets[columnIndex];
    }

    public int fieldStorageLength(int columnIndex) {
        return fieldStorageLengths[columnIndex];
    }

    public int contentCapacity(int columnIndex) {
        return contentCapacities[columnIndex];
    }

    /** Bytes occupied by all fields (including markers) without the line terminator. */
    public int dataLength() {
        return dataLength;
    }

    /** Total bytes per record, including the configured line terminator. */
    public int recordLength() {
        return recordLength;
    }

    public int terminatorLength() {
        return spec.lineTerminator().length();
    }
}
