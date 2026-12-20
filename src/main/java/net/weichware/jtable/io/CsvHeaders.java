package net.weichware.jtable.io;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Header sanitization and first-row header heuristic for CSV import. */
public final class CsvHeaders {

    private CsvHeaders() {
    }

    /** Trims headers; blank/duplicate names become col_&lt;1-based-position&gt;, made unique. */
    public static List<String> sanitize(List<String> rawHeaders) {
        List<String> result = new ArrayList<>();
        Set<String> used = new HashSet<>();
        if (rawHeaders == null) {
            return result;
        }
        for (int i = 0; i < rawHeaders.size(); i++) {
            String raw = rawHeaders.get(i);
            String trimmed = raw == null ? "" : raw.trim();
            String name = trimmed;
            if (name.isEmpty() || used.contains(name)) {
                String base = "col_" + (i + 1);
                name = base;
                int suffix = 2;
                while (used.contains(name)) {
                    name = base + "_" + suffix++;
                }
            }
            used.add(name);
            result.add(name);
        }
        return result;
    }

    public static List<String> generated(int count) {
        List<String> headers = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            headers.add("col_" + i);
        }
        return headers;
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
            if (!seen.add(value)) {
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
