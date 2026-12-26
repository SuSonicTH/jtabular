package net.weichware.jtable.io;

import java.util.Arrays;

/** A value handed to {@link FixedWidthRecordWriter}: text for text columns or bytes for BLOBs. */
public record FixedWidthValue(String text, byte[] bytes) {

    public FixedWidthValue {
        bytes = bytes == null ? null : bytes.clone();
    }

    public static FixedWidthValue text(String value) {
        return new FixedWidthValue(value, null);
    }

    public static FixedWidthValue binary(byte[] value) {
        return new FixedWidthValue(null, value == null ? new byte[0] : value.clone());
    }

    public static FixedWidthValue empty() {
        return new FixedWidthValue(null, null);
    }

    public boolean isEmpty() {
        return bytes != null ? bytes.length == 0 : text == null || text.isEmpty();
    }

    @Override
    public byte[] bytes() {
        return bytes == null ? null : bytes.clone();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof FixedWidthValue value
                && java.util.Objects.equals(text, value.text)
                && Arrays.equals(bytes, value.bytes);
    }

    @Override
    public int hashCode() {
        return 31 * java.util.Objects.hashCode(text) + Arrays.hashCode(bytes);
    }
}
