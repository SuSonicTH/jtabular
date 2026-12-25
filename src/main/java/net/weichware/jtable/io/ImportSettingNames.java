package net.weichware.jtable.io;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Cross-platform validation for user-visible import-setting names. Normal accepted names
 * map directly to {@code <name>.json}; unsafe names are rejected instead of being silently
 * transformed.
 */
public final class ImportSettingNames {

    public static final int MAX_LENGTH = 200;
    private static final int MAX_UTF8_BYTES = 240;
    private static final Set<String> WINDOWS_RESERVED = Set.of(
            "CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7",
            "COM8", "COM9", "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

    private ImportSettingNames() {
    }

    /** Returns the normalized name or throws with a user-presentable explanation. */
    public static String validate(String rawName) {
        String name = rawName == null ? "" : Normalizer.normalize(rawName.trim(), Normalizer.Form.NFC);
        if (name.isEmpty()) {
            throw new IllegalArgumentException("Settings name is required");
        }
        if (name.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("Settings name must be at most " + MAX_LENGTH + " characters");
        }
        if (name.startsWith(".")) {
            throw new IllegalArgumentException("Settings name cannot start with a dot");
        }
        if (name.endsWith(".") || name.endsWith(" ")) {
            throw new IllegalArgumentException("Settings name cannot end with a dot or space");
        }
        if (name.equals(".") || name.equals("..")) {
            throw new IllegalArgumentException("Settings name is not a valid filename");
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 32 || c == 127 || "<>:\"/\\|?*".indexOf(c) >= 0) {
                throw new IllegalArgumentException(
                        "Settings name cannot contain control characters or any of < > : \" / \\ | ? *");
            }
        }
        String stem = name;
        int dot = stem.indexOf('.');
        if (dot >= 0) {
            stem = stem.substring(0, dot);
        }
        if (WINDOWS_RESERVED.contains(stem.toUpperCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Settings name \"" + name + "\" is reserved by Windows");
        }
        if (name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_UTF8_BYTES) {
            throw new IllegalArgumentException("Settings name is too long for a portable filename");
        }
        return name;
    }

    public static String filename(String validatedName) {
        return validate(validatedName) + ".json";
    }

    /** Finds a filename already used by a name differing only by case/Unicode normalization. */
    public static String findCaseInsensitive(List<String> existingNames, String wanted) {
        String normalized = Normalizer.normalize(wanted.trim(), Normalizer.Form.NFC);
        for (String existing : existingNames) {
            if (Normalizer.normalize(existing, Normalizer.Form.NFC).equalsIgnoreCase(normalized)) {
                return existing;
            }
        }
        return null;
    }

    public static List<String> sortedNames(List<String> names) {
        List<String> sorted = new ArrayList<>(names);
        sorted.sort(String.CASE_INSENSITIVE_ORDER);
        return List.copyOf(sorted);
    }
}
