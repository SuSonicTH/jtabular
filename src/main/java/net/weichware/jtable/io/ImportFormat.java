package net.weichware.jtable.io;

import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.storage.Workspace;

import java.nio.file.Path;

/** Supported import/export file formats (M4). */
public enum ImportFormat {
    CSV, TSV, JSON, NDJSON, XLSX, SQL, FIXED_WIDTH;

    public String displayName() {
        return switch (this) {
            case CSV -> "CSV";
            case TSV -> "TSV";
            case JSON -> "JSON array";
            case NDJSON -> "NDJSON";
            case XLSX -> "Excel workbook (XLSX)";
            case SQL -> "SQL script";
            case FIXED_WIDTH -> "Fixed width";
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
        if (lower.endsWith(".dat")) {
            return FIXED_WIDTH;
        }
        return CSV;
    }

    /**
     * Implicit file selection: a matching fixed-width specification is considered before
     * extension-based selection. Explicit menu choices bypass this method.
     */
    /** Explicit format choices always win over filename-pattern matching. */
    public static ImportFormat resolve(Path file, ImportFormat explicit, Workspace workspace,
                                       SettingsStore settingsStore) {
        return explicit != null ? explicit : resolveImplicit(file, workspace, settingsStore);
    }

    public static ImportFormat resolveImplicit(Path file, Workspace workspace, SettingsStore settingsStore) {
        if (file != null && FixedWidthSpecStore.findMatchingForFile(workspace, settingsStore, file).isPresent()) {
            return FIXED_WIDTH;
        }
        String name = file == null || file.getFileName() == null ? "" : file.getFileName().toString();
        return fromFileName(name);
    }
}
