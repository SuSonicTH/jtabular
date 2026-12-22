package net.weichware.jtable.io;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Header sanitization and first-row header heuristic for CSV import. */
public final class CsvHeaders {

    private CsvHeaders() {
    }

    /** Trims headers; blank/duplicate names become col_&lt;1-based-position&gt;, made unique. */
    public static List<String> sanitize(List<String> rawHeaders) {
        return sanitize(rawHeaders, true, false);
    }

    /**
     * Normalizes headers with optional trimming and uppercase-snake conversion; blank/duplicate
     * names become unique {@code col_<position>} placeholders.
     */
    public static List<String> sanitize(List<String> rawHeaders, boolean trimHeader,
                                        boolean uppercaseSnake) {
        List<String> result = new ArrayList<>();
        Set<String> used = new HashSet<>();
        if (rawHeaders == null) {
            return result;
        }
        for (int i = 0; i < rawHeaders.size(); i++) {
            String raw = rawHeaders.get(i);
            String name = normalizeName(raw, trimHeader, uppercaseSnake);
            if (name.isBlank() || used.contains(identifierKey(name))) {
                String base = normalizeName("col_" + (i + 1), false, uppercaseSnake);
                name = base;
                int suffix = 2;
                while (used.contains(identifierKey(name))) {
                    name = base + "_" + suffix++;
                }
            }
            used.add(identifierKey(name));
            result.add(name);
        }
        return result;
    }

    public static List<String> generated(int count) {
        return generated(count, false);
    }

    public static List<String> generated(int count, boolean uppercaseSnake) {
        List<String> headers = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            headers.add(normalizeName("col_" + i, false, uppercaseSnake));
        }
        return headers;
    }

    /** Applies the import dialog's header/column-name options to a single identifier. */
    public static String normalizeName(String raw, boolean trimHeader, boolean uppercaseSnake) {
        String value = raw == null ? "" : raw;
        if (trimHeader) {
            value = value.trim();
        }
        if (uppercaseSnake) {
            value = toUpperSnake(value);
        }
        return value;
    }

    /** Normalizes an identifier for case-insensitive uniqueness checks. */
    public static String identifierKey(String name) {
        return name == null ? "" : name.toUpperCase(Locale.ROOT);
    }

    /** Uppercases a table/column name and replaces spaces with underscores. */
    public static String toUpperSnake(String value) {
        return value == null ? "" : value.toUpperCase(Locale.ROOT).replace(' ', '_');
    }

    /**
     * Heuristic: first row is a header when there are data rows, every trimmed cell is
     * non-blank and unique, and no cell looks numeric/date/time/timestamp typed.
     */
    public static boolean looksLikeHeader(List<List<CsvField>> rows) {
        if (rows == null || rows.size() < 2) {
            return false;
        }
        List<CsvField> first = rows.get(0);
        if (first.isEmpty()) {
            return false;
        }
        Set<String> seen = new HashSet<>();
        for (CsvField field : first) {
            String value = field.value().trim();
            if (value.isEmpty()) {
                return false;
            }
            if (!seen.add(identifierKey(value))) {
                return false;
            }
            if (looksTyped(value)) {
                return false;
            }
        }
        return true;
    }

    private static boolean looksTyped(String value) {
        return value.matches("[+-]?\\d+")
                || value.matches("[+-]?(\\d+(\\.\\d+)?|\\.\\d+)")
                || value.matches("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)[eE][+-]?\\d+")
                || value.matches("\\d{4}-\\d{2}-\\d{2}")
                || value.matches("\\d{2}:\\d{2}(:\\d{2}(\\.\\d{1,9})?)?")
                || value.matches("\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}(:\\d{2}(\\.\\d{1,9})?)?");
    }
}
