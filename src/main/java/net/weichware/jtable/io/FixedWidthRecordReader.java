package net.weichware.jtable.io;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.CharacterCodingException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Streaming byte-level fixed-width record reader. Records are consumed by their computed length;
 * embedded line endings and zero bytes are never used to split records.
 */
public final class FixedWidthRecordReader implements AutoCloseable {

    private final InputStream in;
    private final FixedWidthSpec spec;
    private final FixedWidthLayout layout;
    private final Charset charset;
    private final byte paddingByte;
    private final byte[] data;
    private final byte[] terminator;
    private final byte[] terminatorBuffer;
    private long bytesConsumed;
    private int recordNumber;

    public FixedWidthRecordReader(InputStream in, FixedWidthSpec spec) {
        this(in, spec, new FixedWidthLayout(spec));
    }

    public FixedWidthRecordReader(InputStream in, FixedWidthSpec spec, FixedWidthLayout layout) {
        if (in == null) {
            throw new IllegalArgumentException("Input stream is required");
        }
        if (spec == null || layout == null) {
            throw new IllegalArgumentException("Fixed-width specification is required");
        }
        this.in = in;
        this.spec = spec;
        this.layout = layout;
        this.charset = spec.charset().charset();
        this.paddingByte = (byte) spec.padding().byteValue(charset);
        this.data = new byte[layout.dataLength()];
        this.terminator = spec.lineTerminator().bytes();
        this.terminatorBuffer = new byte[terminator.length];
    }

    public long bytesConsumed() {
        return bytesConsumed;
    }

    public int recordsRead() {
        return recordNumber;
    }

    /** Returns the next record, or {@code null} at a clean end of file. */
    public FixedWidthRecord nextRecord() throws IOException {
        long recordStart = bytesConsumed;
        int candidateNumber = recordNumber + 1;
        int dataRead = readUpTo(in, data, 0, data.length);
        if (dataRead == 0) {
            return null;
        }
        if (dataRead < data.length) {
            throw malformed(candidateNumber, recordStart + dataRead,
                    "short record or trailing bytes: expected " + data.length + " data byte(s), found "
                            + dataRead);
        }
        bytesConsumed += data.length;

        List<FixedWidthField> fields = new ArrayList<>(spec.columns().size());
        for (int i = 0; i < spec.columns().size(); i++) {
            fields.add(parseField(candidateNumber, recordStart, i));
        }

        if (terminator.length > 0) {
            long terminatorStart = bytesConsumed;
            int termRead = readUpTo(in, terminatorBuffer, 0, terminator.length);
            if (termRead == 0) {
                // The final record may omit its terminator when its length is exact.
            } else if (termRead < terminator.length) {
                throw malformed(candidateNumber, terminatorStart,
                        "short or missing line terminator: expected " + terminator.length
                                + " byte(s), found " + termRead);
            } else {
                if (!Arrays.equals(terminator, terminatorBuffer)) {
                    throw malformed(candidateNumber, terminatorStart,
                            "wrong line terminator: expected " + hex(terminator) + ", found "
                                    + hex(terminatorBuffer));
                }
                bytesConsumed += terminator.length;
            }
        }

        recordNumber = candidateNumber;
        return new FixedWidthRecord(candidateNumber, recordStart, fields);
    }

    @Override
    public void close() {
        // The caller owns the underlying input stream.
    }

    private FixedWidthField parseField(int record, long recordStart, int columnIndex) {
        FixedWidthColumn column = spec.columns().get(columnIndex);
        int pos = layout.fieldOffset(columnIndex);
        int width = column.width();
        long fieldOffset = recordStart + pos;
        int contentStart;
        int contentEnd;

        if (spec.marker() == FixedWidthMarker.OUTSIDE) {
            if (data[pos + width] != 0) {
                throw malformed(record, fieldOffset + width, "column \"" + column.name()
                        + "\": expected NUL marker after the field width, found 0x"
                        + String.format("%02X", data[pos + width] & 0xFF));
            }
            if (column.alignment() == FixedWidthAlignment.LEFT) {
                contentStart = pos;
                contentEnd = pos + width;
                while (contentEnd > contentStart && data[contentEnd - 1] == paddingByte) {
                    contentEnd--;
                }
            } else {
                contentStart = pos;
                contentEnd = pos + width;
                while (contentStart < contentEnd && data[contentStart] == paddingByte) {
                    contentStart++;
                }
            }
        } else if (spec.marker() == FixedWidthMarker.INSIDE) {
            if (column.alignment() == FixedWidthAlignment.LEFT) {
                int markerIndex = -1;
                for (int i = 0; i < width; i++) {
                    if (data[pos + i] == 0) {
                        markerIndex = i;
                        break;
                    }
                }
                if (markerIndex < 0) {
                    throw malformed(record, fieldOffset, "column \"" + column.name()
                            + "\": missing NUL marker inside the field width");
                }
                for (int i = markerIndex + 1; i < width; i++) {
                    if (data[pos + i] != paddingByte) {
                        throw malformed(record, fieldOffset + i, "column \"" + column.name()
                                + "\": wrong marker placement or invalid padding after the NUL marker");
                    }
                }
                contentStart = pos;
                contentEnd = pos + markerIndex;
            } else {
                if (data[pos + width - 1] != 0) {
                    throw malformed(record, fieldOffset + width - 1, "column \"" + column.name()
                            + "\": expected NUL marker at the end of the field width");
                }
                contentStart = pos;
                contentEnd = pos + width - 1;
                while (contentStart < contentEnd && data[contentStart] == paddingByte) {
                    contentStart++;
                }
            }
        } else {
            if (column.alignment() == FixedWidthAlignment.LEFT) {
                contentStart = pos;
                contentEnd = pos + width;
                while (contentEnd > contentStart && data[contentEnd - 1] == paddingByte) {
                    contentEnd--;
                }
            } else {
                contentStart = pos;
                contentEnd = pos + width;
                while (contentStart < contentEnd && data[contentStart] == paddingByte) {
                    contentStart++;
                }
            }
        }

        int length = contentEnd - contentStart;
        byte[] content = Arrays.copyOfRange(data, contentStart, contentEnd);
        if (spec.marker().enabled()) {
            for (int i = 0; i < length; i++) {
                if (content[i] == 0) {
                    throw malformed(record, fieldOffset + (contentStart - pos) + i, "column \""
                            + column.name() + "\": content contains a NUL byte while the NUL marker is enabled");
                }
            }
        }
        boolean empty = length == 0;
        if (column.binary()) {
            return new FixedWidthField(content, null, empty);
        }
        try {
            String text = FixedWidthCodec.decode(charset, content, 0, content.length);
            return new FixedWidthField(content, text, empty);
        } catch (CharacterCodingException e) {
            throw malformed(record, fieldOffset + (contentStart - pos), "column \"" + column.name()
                    + "\": invalid " + spec.charset().charsetName() + " encoded input", e);
        }
    }

    private static FixedWidthException malformed(int record, long byteOffset, String message) {
        return new FixedWidthException("Record " + record + " at byte offset " + byteOffset + ": " + message);
    }

    private static FixedWidthException malformed(int record, long byteOffset, String message, Throwable cause) {
        return new FixedWidthException("Record " + record + " at byte offset " + byteOffset + ": " + message,
                cause);
    }

    private static int readUpTo(InputStream in, byte[] buffer, int offset, int length) throws IOException {
        int total = 0;
        while (total < length) {
            int read = in.read(buffer, offset + total, length - total);
            if (read < 0) {
                break;
            }
            if (read == 0) {
                int single = in.read();
                if (single < 0) {
                    break;
                }
                buffer[offset + total] = (byte) single;
                total++;
            } else {
                total += read;
            }
        }
        return total;
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(String.format("%02X", b & 0xFF));
        }
        return sb.toString();
    }
}
