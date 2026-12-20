package net.weichware.jtable.security;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/** SHA-256 helpers used for driver-pin verification. */
public final class Sha256 {

    private static final HexFormat HEX = HexFormat.of();

    private Sha256() {
    }

    public static String hashHex(byte[] data) {
        return HEX.formatHex(digest(data));
    }

    public static String hashHex(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return hashHex(in);
        }
    }

    public static String hashHex(InputStream in) throws IOException {
        MessageDigest digest = newDigest();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) {
            digest.update(buffer, 0, read);
        }
        return HEX.formatHex(digest.digest());
    }

    /**
     * Constant-time comparison of the file's SHA-256 against a pinned hex digest.
     * Returns false for malformed pins.
     */
    public static boolean matchesPin(Path file, String pinnedSha256Hex) throws IOException {
        if (pinnedSha256Hex == null) {
            return false;
        }
        String normalized = pinnedSha256Hex.trim().toLowerCase(Locale.ROOT);
        if (!normalized.matches("[0-9a-f]{64}")) {
            return false;
        }
        byte[] actual = HEX.parseHex(hashHex(file));
        byte[] expected = HEX.parseHex(normalized);
        return MessageDigest.isEqual(actual, expected);
    }

    public static boolean matchesPin(byte[] data, String pinnedSha256Hex) {
        if (pinnedSha256Hex == null) {
            return false;
        }
        String normalized = pinnedSha256Hex.trim().toLowerCase(Locale.ROOT);
        if (!normalized.matches("[0-9a-f]{64}")) {
            return false;
        }
        return MessageDigest.isEqual(digest(data), HEX.parseHex(normalized));
    }

    private static byte[] digest(byte[] data) {
        return newDigest().digest(data);
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
