package net.weichware.jtable.io;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;

/** Charset-aware input helpers that skip a matching BOM byte sequence. */
public final class CsvIo {

    public static final int DETECTION_SAMPLE_BYTES = 64 * 1024;

    private CsvIo() {
    }

    public static byte[] readHead(Path file, int maxBytes) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return in.readNBytes(maxBytes);
        }
    }

    public static Reader openReader(Path file, Charset charset) throws IOException {
        byte[] head = readHead(file, 4);
        int skip = CsvCharsetDetector.bomLengthFor(head, charset);
        InputStream in = Files.newInputStream(file);
        if (skip > 0) {
            in.skipNBytes(skip);
        }
        return new InputStreamReader(in, charset);
    }
}
