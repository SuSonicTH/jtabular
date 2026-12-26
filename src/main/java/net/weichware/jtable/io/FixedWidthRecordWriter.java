package net.weichware.jtable.io;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.CharacterCodingException;
import java.util.Arrays;
import java.util.List;

/**
 * Streaming byte-level fixed-width record writer. Handles field encoding, truncation, markers,
 * padding and line terminators without buffering the whole export.
 */
public final class FixedWidthRecordWriter {

    @FunctionalInterface
    public interface TruncationListener {
        void onTruncation(FixedWidthTruncation truncation);
    }

    private final OutputStream out;
    private final FixedWidthSpec spec;
    private final FixedWidthLayout layout;
    private final TruncationListener listener;
    private final Charset charset;
    private final byte paddingByte;
    private final byte[] record;
    private long rowNumber;

    public FixedWidthRecordWriter(OutputStream out, FixedWidthSpec spec, TruncationListener listener) {
        this(out, spec, new FixedWidthLayout(spec), listener);
    }

    public FixedWidthRecordWriter(OutputStream out, FixedWidthSpec spec, FixedWidthLayout layout,
                                  TruncationListener listener) {
        if (out == null) {
            throw new IllegalArgumentException("Output stream is required");
        }
        if (spec == null || layout == null) {
            throw new IllegalArgumentException("Fixed-width specification is required");
        }
        this.out = out;
        this.spec = spec;
        this.layout = layout;
        this.listener = listener;
        this.charset = spec.charset().charset();
        this.paddingByte = (byte) spec.padding().byteValue(charset);
        this.record = new byte[layout.recordLength()];
        byte[] terminator = spec.lineTerminator().bytes();
        System.arraycopy(terminator, 0, record, layout.dataLength(), terminator.length);
    }

    public long rowsWritten() {
        return rowNumber;
    }

    public void writeRecord(List<FixedWidthValue> values) throws IOException {
        List<FixedWidthColumn> columns = spec.columns();
        if (values == null || values.size() != columns.size()) {
            throw new FixedWidthException("Record " + (rowNumber + 1) + ": expected " + columns.size()
                    + " field value(s) but got " + (values == null ? 0 : values.size()));
        }
        long currentRow = rowNumber + 1;
        for (int i = 0; i < columns.size(); i++) {
            FixedWidthColumn column = columns.get(i);
            byte[] content = encodeContent(column, values.get(i), currentRow, i);
            placeField(record, i, column, content);
        }
        out.write(record);
        rowNumber = currentRow;
    }

    public void flush() throws IOException {
        out.flush();
    }

    private byte[] encodeContent(FixedWidthColumn column, FixedWidthValue value, long row,
                                 int columnIndex) {
        byte[] content;
        if (column.binary()) {
            if (value == null) {
                content = new byte[0];
            } else {
                byte[] bytes = value.bytes();
                if (bytes == null) {
                    if (value.text() != null && !value.text().isEmpty()) {
                        throw new FixedWidthException("Row " + row + ", column \"" + column.name()
                                + "\": BLOB values require raw bytes");
                    }
                    content = new byte[0];
                } else {
                    content = bytes;
                }
            }
        } else {
            String text = value == null ? null : value.text();
            if (text == null || text.isEmpty()) {
                content = new byte[0];
            } else {
                try {
                    content = FixedWidthCodec.encode(charset, text);
                } catch (CharacterCodingException e) {
                    throw new FixedWidthException("Row " + row + ", column \"" + column.name()
                            + "\": value cannot be encoded as " + spec.charset().charsetName(), e);
                }
            }
        }

        int capacity = layout.contentCapacity(columnIndex);
        if (content.length > capacity) {
            int originalBytes = content.length;
            if (spec.overlongPolicy() == FixedWidthOverlongPolicy.ERROR) {
                throw new FixedWidthException("Row " + row + ", column \"" + column.name()
                        + "\": encoded value is " + originalBytes + " byte(s), exceeding capacity "
                        + capacity);
            }
            int cut = column.binary() ? capacity
                    : FixedWidthCodec.completePrefixLength(charset, content, capacity);
            content = Arrays.copyOf(content, cut);
            if (spec.overlongPolicy() == FixedWidthOverlongPolicy.TRUNCATE_WARN && listener != null) {
                listener.onTruncation(new FixedWidthTruncation(column.name(), row, originalBytes, cut));
            }
        }

        if (spec.marker().enabled()) {
            for (byte b : content) {
                if (b == 0) {
                    throw new FixedWidthException("Row " + row + ", column \"" + column.name()
                            + "\": emitted content contains a NUL byte while the NUL marker is enabled");
                }
            }
        }
        return content;
    }

    private void placeField(byte[] target, int columnIndex, FixedWidthColumn column, byte[] content) {
        int pos = layout.fieldOffset(columnIndex);
        int width = column.width();
        int contentLength = content.length;
        int markerOffset = pos + width;
        switch (spec.marker()) {
            case NONE -> {
                if (column.alignment() == FixedWidthAlignment.LEFT) {
                    System.arraycopy(content, 0, target, pos, contentLength);
                    fill(target, pos + contentLength, pos + width);
                } else {
                    int padding = width - contentLength;
                    fill(target, pos, pos + padding);
                    System.arraycopy(content, 0, target, pos + padding, contentLength);
                }
            }
            case INSIDE -> {
                if (column.alignment() == FixedWidthAlignment.LEFT) {
                    System.arraycopy(content, 0, target, pos, contentLength);
                    target[pos + contentLength] = 0;
                    fill(target, pos + contentLength + 1, pos + width);
                } else {
                    int padding = width - 1 - contentLength;
                    fill(target, pos, pos + padding);
                    System.arraycopy(content, 0, target, pos + padding, contentLength);
                    target[pos + width - 1] = 0;
                }
            }
            case OUTSIDE -> {
                if (column.alignment() == FixedWidthAlignment.LEFT) {
                    System.arraycopy(content, 0, target, pos, contentLength);
                    fill(target, pos + contentLength, pos + width);
                } else {
                    int padding = width - contentLength;
                    fill(target, pos, pos + padding);
                    System.arraycopy(content, 0, target, pos + padding, contentLength);
                }
                target[markerOffset] = 0;
            }
        }
    }

    private void fill(byte[] target, int from, int to) {
        if (to > from) {
            Arrays.fill(target, from, to, paddingByte);
        }
    }
}
