package net.weichware.jtable.io;

import java.util.Arrays;

/** One decoded fixed-width field; binary fields carry raw bytes with {@code text == null}. */
public record FixedWidthField(byte[] content, String text, boolean empty) {

    public FixedWidthField {
        content = content == null ? new byte[0] : content.clone();
        empty = content.length == 0;
    }

    public static FixedWidthField binary(byte[] content) {
        byte[] copy = content == null ? new byte[0] : content.clone();
        return new FixedWidthField(copy, null, copy.length == 0);
    }

    public static FixedWidthField text(byte[] content, String text) {
        return new FixedWidthField(content, text, content == null || content.length == 0);
    }

    @Override
    public byte[] content() {
        return content.clone();
    }

    public int byteLength() {
        return content.length;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof FixedWidthField field
                && empty == field.empty
                && Arrays.equals(content, field.content)
                && java.util.Objects.equals(text, field.text);
    }

    @Override
    public int hashCode() {
        return 31 * (31 * Arrays.hashCode(content) + java.util.Objects.hashCode(text)) + Boolean.hashCode(empty);
    }
}
