package net.weichware.jtable.io;

/** Supported export output formats (M4). */
public enum ExportFormat {
    CSV("CSV", ".csv", ',', false),
    TSV("TSV", ".tsv", '\t', false),
    JSON("JSON array", ".json", ',', false),
    NDJSON("NDJSON", ".ndjson", ',', false),
    XLSX("Excel workbook (XLSX)", ".xlsx", ',', false),
    SQL("SQL script", ".sql", ',', false),
    FIXED_WIDTH("Fixed width", ".dat", ',', true);

    private final String displayName;
    private final String extension;
    private final char defaultDelimiter;
    private final boolean binary;

    ExportFormat(String displayName, String extension, char defaultDelimiter, boolean binary) {
        this.displayName = displayName;
        this.extension = extension;
        this.defaultDelimiter = defaultDelimiter;
        this.binary = binary;
    }

    public String displayName() {
        return displayName;
    }

    public String extension() {
        return extension;
    }

    public char defaultDelimiter() {
        return defaultDelimiter;
    }

    public boolean binary() {
        return binary;
    }

    public static ExportFormat fromFileName(String fileName) {
        String lower = fileName == null ? "" : fileName.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".tsv")) {
            return TSV;
        }
        if (lower.endsWith(".json")) {
            return JSON;
        }
        if (lower.endsWith(".ndjson") || lower.endsWith(".jsonl")) {
            return NDJSON;
        }
        if (lower.endsWith(".xlsx")) {
            return XLSX;
        }
        if (lower.endsWith(".sql")) {
            return SQL;
        }
        if (lower.endsWith(".dat")) {
            return FIXED_WIDTH;
        }
        return CSV;
    }
}
