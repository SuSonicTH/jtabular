package net.weichware.jtable.io;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * Portable filename glob matching used for import-specification suggestions.
 *
 * <p>Only {@code *} (zero or more characters) and {@code ?} (exactly one character) are
 * special; all other characters are literal. Patterns match the complete filename
 * case-insensitively and never match directories. Invalid patterns are rejected before
 * they can broaden matching.</p>
 */
public final class FilenamePatterns {

    public static final int MAX_PATTERNS = 32;
    public static final int MAX_PATTERN_LENGTH = 200;

    private FilenamePatterns() {
    }

    /** Trims, validates, normalizes and deduplicates patterns while preserving order. */
    public static List<String> normalize(List<String> rawPatterns) {
        if (rawPatterns == null) {
            return List.of();
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String raw : rawPatterns) {
            String pattern = normalizePattern(raw);
            result.add(pattern);
        }
        if (result.size() > MAX_PATTERNS) {
            throw new IllegalArgumentException("At most " + MAX_PATTERNS + " filename patterns are allowed");
        }
        return List.copyOf(result);
    }

    public static String normalizePattern(String raw) {
        String pattern = Normalizer.normalize(raw == null ? "" : raw.trim(), Normalizer.Form.NFC);
        if (pattern.isEmpty()) {
            throw new IllegalArgumentException("Filename patterns cannot be blank");
        }
        if (pattern.length() > MAX_PATTERN_LENGTH) {
            throw new IllegalArgumentException(
                    "Filename patterns must be at most " + MAX_PATTERN_LENGTH + " characters");
        }
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c < 32 || c == 127) {
                throw new IllegalArgumentException("Filename patterns cannot contain control characters");
            }
            if (c == '/' || c == '\\') {
                throw new IllegalArgumentException("Filename patterns match filenames only and cannot contain path separators");
            }
        }
        return pattern;
    }

    /** True when the glob matches the complete filename, ignoring case. */
    public static boolean matches(String pattern, String filename) {
        String normalizedPattern = normalizePattern(pattern).toLowerCase(Locale.ROOT);
        if (filename != null && (filename.indexOf('/') >= 0 || filename.indexOf('\\') >= 0)) {
            return false;
        }
        String value = Normalizer.normalize(filename == null ? "" : filename, Normalizer.Form.NFC)
                .toLowerCase(Locale.ROOT);
        int p = 0;
        int f = 0;
        int star = -1;
        int starValue = -1;
        while (f < value.length()) {
            if (p < normalizedPattern.length()
                    && (normalizedPattern.charAt(p) == '?' || normalizedPattern.charAt(p) == value.charAt(f))) {
                p++;
                f++;
            } else if (p < normalizedPattern.length() && normalizedPattern.charAt(p) == '*') {
                star = p++;
                starValue = f;
            } else if (star >= 0) {
                p = star + 1;
                f = ++starValue;
            } else {
                return false;
            }
        }
        while (p < normalizedPattern.length() && normalizedPattern.charAt(p) == '*') {
            p++;
        }
        return p == normalizedPattern.length();
    }

    /** All patterns matching the filename, in their stored order. */
    public static List<String> matching(List<String> patterns, String filename) {
        List<String> matches = new ArrayList<>();
        for (String pattern : patterns) {
            try {
                if (matches(pattern, filename)) {
                    matches.add(pattern);
                }
            } catch (IllegalArgumentException ignored) {
                // External edits can introduce invalid patterns; never let one broaden a match.
            }
        }
        return List.copyOf(matches);
    }

    /**
     * Higher values sort first: literal (wildcard-free) patterns, then more literal
     * characters, then fewer wildcards, then the pattern text.
     */
    public static int specificity(String pattern) {
        int literals = 0;
        int wildcards = 0;
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c == '*' || c == '?') {
                wildcards++;
            } else {
                literals++;
            }
        }
        int exactBonus = wildcards == 0 ? 10_000 : 0;
        return exactBonus + literals * 10 - wildcards;
    }
}
