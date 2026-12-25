package net.weichware.jtable.io;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Excel sheet-name sanitization and case-insensitive unique naming helpers. */
public final class WorkbookSheetNames {

    public static final int MAX_LENGTH = 31;
    public static final String DEFAULT_NAME = "Export";

    private WorkbookSheetNames() {
    }

    /** Sanitizes one requested name using Excel's sheet naming rules. */
    public static String sanitize(String requested) {
        String name = requested == null ? "" : requested.trim();
        StringBuilder sb = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (ch == '\\' || ch == '/' || ch == '?' || ch == '*' || ch == '[' || ch == ']'
                    || ch == ':' || ch < 0x20 || ch == 0x7f) {
                sb.append('_');
            } else {
                sb.append(ch);
            }
        }
        name = sb.toString();
        while (name.startsWith("'")) {
            name = name.substring(1);
        }
        while (name.endsWith("'")) {
            name = name.substring(0, name.length() - 1);
        }
        if (name.length() > MAX_LENGTH) {
            name = name.substring(0, MAX_LENGTH);
        }
        while (name.endsWith("'")) {
            name = name.substring(0, name.length() - 1);
        }
        return name.isBlank() ? DEFAULT_NAME : name;
    }

    /**
     * Sanitizes every requested name and resolves collisions case-insensitively by appending
     * numeric suffixes within Excel's 31-character limit.
     */
    public static List<String> sanitizeAndDeduplicate(List<String> requested) {
        if (requested == null) {
            return List.of();
        }
        List<String> result = new ArrayList<>(requested.size());
        Set<String> used = new HashSet<>();
        for (String raw : requested) {
            String base = sanitize(raw);
            String candidate = base;
            int suffix = 2;
            while (!used.add(candidate.toLowerCase(Locale.ROOT))) {
                candidate = withSuffix(base, suffix++);
            }
            result.add(candidate);
        }
        return List.copyOf(result);
    }

    static String withSuffix(String base, int suffix) {
        String marker = " (" + suffix + ")";
        int maxBase = Math.max(0, MAX_LENGTH - marker.length());
        String trimmed = base.length() > maxBase ? base.substring(0, maxBase) : base;
        while (trimmed.endsWith("'")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed + marker;
    }
}
