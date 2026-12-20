package net.weichware.jtable.io;

/** Supported import/export file formats (M4). */
public enum ImportFormat {
    CSV, TSV, JSON, NDJSON, XLSX, SQL;

    public String displayName() {
        return switch (this) {
            case CSV -> "CSV";
            case TSV -> "TSV";
            case JSON -> "JSON array";
            case NDJSON -> "NDJSON";
            case XLSX -> "Excel workbook (XLSX)";
            case SQL -> "SQL script";
        };
    }

    public static ImportFormat fromFileName(String fileName) {
        String lower = fileName == null ? "" : fileName.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".tsv") || lower.endsWith(".tab")) {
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
        return CSV;
    }
}
