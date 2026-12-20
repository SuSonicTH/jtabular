package net.weichware.jtable.io;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** BOM-first charset detection, strict UTF-8 validation, then system default fallback. */
public final class CsvCharsetDetector {

    public record Detection(Charset charset, String reason, int bomLength) {
    }

    private CsvCharsetDetector() {
    }

    public static Detection detect(byte[] sample) {
        if (startsWith(sample, 0x00, 0x00, 0xFE, 0xFF)) {
            return new Detection(Charset.forName("UTF-32BE"), "BOM UTF-32BE", 4);
        }
        if (startsWith(sample, 0xFF, 0xFE, 0x00, 0x00)) {
            return new Detection(Charset.forName("UTF-32LE"), "BOM UTF-32LE", 4);
        }
        if (startsWith(sample, 0xEF, 0xBB, 0xBF)) {
            return new Detection(StandardCharsets.UTF_8, "BOM UTF-8", 3);
        }
        if (startsWith(sample, 0xFE, 0xFF)) {
            return new Detection(StandardCharsets.UTF_16BE, "BOM UTF-16BE", 2);
        }
        if (startsWith(sample, 0xFF, 0xFE)) {
            return new Detection(StandardCharsets.UTF_16LE, "BOM UTF-16LE", 2);
        }
        try {
            StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(sample));
            return new Detection(StandardCharsets.UTF_8, "valid UTF-8 sample", 0);
        } catch (CharacterCodingException e) {
            return new Detection(Charset.defaultCharset(), "invalid UTF-8; system default", 0);
        }
    }

    /** BOM length only when it matches the charset being used to read the file. */
    public static int bomLengthFor(byte[] head, Charset charset) {
        Detection detection = detect(head);
        if (detection.bomLength() == 0) {
            return 0;
        }
        // Generic UTF-16 consumes the BOM itself to choose byte order; only skip BOM bytes
        // when the explicitly selected charset exactly matches the detected BOM encoding.
        return detection.charset().equals(charset) ? detection.bomLength() : 0;
    }

    private static boolean startsWith(byte[] data, int... prefix) {
        if (data == null || data.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if ((data[i] & 0xFF) != prefix[i]) {
                return false;
            }
        }
        return true;
    }
}
