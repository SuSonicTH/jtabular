package net.weichware.jtable.io;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.util.Locale;

/** Padding byte configuration: the encoding's space, 0x00, or one custom byte. */
public record FixedWidthPadding(Mode mode, int customByte) {

    public enum Mode {
        SPACE("Encoding space"),
        ZERO("0x00"),
        CUSTOM("Custom hex byte");

        private final String displayName;

        Mode(String displayName) {
            this.displayName = displayName;
        }

        @Override
        public String toString() {
            return displayName;
        }
    }

    public FixedWidthPadding {
        if (mode == null) {
            throw new IllegalArgumentException("Padding mode is required");
        }
        if (mode == Mode.CUSTOM) {
            if (customByte < 0 || customByte > 255) {
                throw new IllegalArgumentException("Custom padding byte must be between 00 and FF");
            }
        } else {
            customByte = 0;
        }
    }

    public static FixedWidthPadding space() {
        return new FixedWidthPadding(Mode.SPACE, 0);
    }

    public static FixedWidthPadding zero() {
        return new FixedWidthPadding(Mode.ZERO, 0);
    }

    public static FixedWidthPadding custom(int byteValue) {
        return new FixedWidthPadding(Mode.CUSTOM, byteValue & 0xFF);
    }

    /** Resolves the actual padding byte for the selected character set. */
    public int byteValue(Charset charset) {
        if (mode == Mode.ZERO) {
            return 0;
        }
        if (mode == Mode.CUSTOM) {
            return customByte;
        }
        CharsetEncoder encoder = charset.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            ByteBuffer encoded = encoder.encode(CharBuffer.wrap(" "));
            if (encoded.remaining() != 1) {
                throw new IllegalArgumentException("Character set " + charset.name()
                        + " does not encode the space character as exactly one byte");
            }
            return encoded.get() & 0xFF;
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("Character set " + charset.name()
                    + " cannot encode the space character", e);
        }
    }

    public String hex() {
        return String.format(Locale.ROOT, "%02X", customByte);
    }

    public static int parseHexByte(String text) {
        String value = text == null ? "" : text.trim();
        if (value.startsWith("0x") || value.startsWith("0X")) {
            value = value.substring(2);
        }
        if (!value.matches("(?i)[0-9a-f]{1,2}")) {
            throw new IllegalArgumentException("Custom padding byte must be one hex byte (00-FF)");
        }
        return Integer.parseInt(value, 16);
    }
}
