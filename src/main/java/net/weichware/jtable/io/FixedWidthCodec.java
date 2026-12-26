package net.weichware.jtable.io;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;

/** Strict stateless encoding/decoding helpers (no BOM, no replacement characters). */
final class FixedWidthCodec {

    private FixedWidthCodec() {
    }

    static byte[] encode(Charset charset, String text) throws CharacterCodingException {
        CharsetEncoder encoder = charset.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        ByteBuffer buffer = encoder.encode(CharBuffer.wrap(text));
        byte[] result = new byte[buffer.remaining()];
        buffer.get(result);
        return result;
    }

    static String decode(Charset charset, byte[] bytes, int offset, int length) throws CharacterCodingException {
        CharsetDecoder decoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        CharBuffer chars = decoder.decode(ByteBuffer.wrap(bytes, offset, length));
        return chars.toString();
    }

    static boolean decodesFully(Charset charset, byte[] bytes, int length) {
        try {
            decode(charset, bytes, 0, length);
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    /**
     * Returns the length of the longest prefix of {@code bytes} no longer than {@code capacity}
     * that ends on a complete character boundary. The source bytes were produced by the same
     * charset's strict encoder, so only the trailing partial character needs to be removed.
     */
    static int completePrefixLength(Charset charset, byte[] bytes, int capacity) {
        if (capacity <= 0) {
            return 0;
        }
        if (capacity >= bytes.length) {
            return bytes.length;
        }
        int maxBytes = Math.max(1, (int) Math.ceil(charset.newEncoder().maxBytesPerChar()));
        int minimum = Math.max(0, capacity - maxBytes);
        for (int candidate = capacity; candidate >= minimum; candidate--) {
            if (candidate == 0 || decodesFully(charset, bytes, candidate)) {
                return candidate;
            }
        }
        return 0;
    }
}
