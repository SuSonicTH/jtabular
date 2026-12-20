package net.weichware.jtable.io;

import net.weichware.jtable.model.SchemaIntrospector;

import java.nio.file.Path;
import java.util.Locale;

/** Sanitizes a default target table name from a CSV file stem. */
public final class CsvTableNames {

    public static final int MAX_LENGTH = 100;

    private CsvTableNames() {
    }

    public static String sanitizeFileName(Path file) {
        if (file == null || file.getFileName() == null) {
            return "table";
        }
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        return sanitize(stem);
    }

    public static String sanitize(String raw) {
        if (raw == null || raw.isBlank()) {
            return "table";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')
                    || (ch >= '0' && ch <= '9') || ch == '_') {
                sb.append(ch);
            } else {
                sb.append('_');
            }
        }
        String name = sb.toString();
        while (name.contains("__")) {
            name = name.replace("__", "_");
        }
        name = name.replaceAll("^_+|_+$", "");
        if (name.isEmpty()) {
            name = "table";
        }
        if (Character.isDigit(name.charAt(0))) {
            name = "t_" + name;
        }
        if (SchemaIntrospector.isInternalName(name)) {
            name = "t_" + name;
        }
        if (name.length() > MAX_LENGTH) {
            name = name.substring(0, MAX_LENGTH);
        }
        return name;
    }

    public static void validate(String tableName) {
        if (tableName == null || tableName.isBlank()) {
            throw new IllegalArgumentException("Target table name is required");
        }
        if (SchemaIntrospector.isInternalName(tableName.trim())) {
            throw new IllegalArgumentException("Target table names starting with _jtabular_ are reserved");
        }
    }

    public static char newlineSafe(char ch) {
        return ch;
    }
}
