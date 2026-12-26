package net.weichware.jtable.io;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;

/** Line terminator following each fixed-width record, outside the field widths. */
public record FixedWidthLineTerminator(Kind kind, byte[] bytes) {

    public static final int MAX_BYTES = 32;

    public enum Kind {
        NONE("None"),
        LF("LF"),
        CRLF("CRLF"),
        CUSTOM("Custom hex sequence");

        private final String displayName;

        Kind(String displayName) {
            this.displayName = displayName;
        }

        @Override
        public String toString() {
            return displayName;
        }
    }

    public FixedWidthLineTerminator {
        if (kind == null) {
            throw new IllegalArgumentException("Line terminator is required");
        }
        switch (kind) {
            case NONE -> bytes = new byte[0];
            case LF -> bytes = "\n".getBytes(StandardCharsets.ISO_8859_1);
            case CRLF -> bytes = "\r\n".getBytes(StandardCharsets.ISO_8859_1);
            case CUSTOM -> {
                if (bytes == null || bytes.length == 0) {
                    throw new IllegalArgumentException("Custom line terminator byte sequence is required");
                }
                if (bytes.length > MAX_BYTES) {
                    throw new IllegalArgumentException("Custom line terminator must be at most "
                            + MAX_BYTES + " bytes");
                }
                bytes = bytes.clone();
            }
        }
    }

    public static FixedWidthLineTerminator none() {
        return new FixedWidthLineTerminator(Kind.NONE, new byte[0]);
    }

    public static FixedWidthLineTerminator lf() {
        return new FixedWidthLineTerminator(Kind.LF, new byte[0]);
    }

    public static FixedWidthLineTerminator crlf() {
        return new FixedWidthLineTerminator(Kind.CRLF, new byte[0]);
    }

    public static FixedWidthLineTerminator custom(byte[] bytes) {
        return new FixedWidthLineTerminator(Kind.CUSTOM, bytes);
    }

    public int length() {
        return bytes.length;
    }

    public boolean isNone() {
        return kind == Kind.NONE;
    }

    public String hex() {
        return HexFormat.of().withUpperCase().formatHex(bytes);
    }

    public byte[] bytes() {
        return bytes.clone();
    }

    public static byte[] parseHex(String text) {
        String value = text == null ? "" : text.replaceAll("\\s+", "");
        if (value.isEmpty()) {
            throw new IllegalArgumentException("Line terminator hex sequence is required");
        }
        if (value.length() % 2 != 0 || !value.matches("(?i)[0-9a-f]+")) {
            throw new IllegalArgumentException("Line terminator must be an even number of hex digits");
        }
        byte[] parsed = HexFormat.of().parseHex(value);
        if (parsed.length > MAX_BYTES) {
            throw new IllegalArgumentException("Custom line terminator must be at most "
                    + MAX_BYTES + " bytes");
        }
        return parsed;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof FixedWidthLineTerminator terminator
                && kind == terminator.kind
                && Arrays.equals(bytes, terminator.bytes);
    }

    @Override
    public int hashCode() {
        return 31 * kind.hashCode() + Arrays.hashCode(bytes);
    }

    @Override
    public String toString() {
        return kind == Kind.CUSTOM ? "Custom (" + hex() + ")" : kind.toString();
    }
}
