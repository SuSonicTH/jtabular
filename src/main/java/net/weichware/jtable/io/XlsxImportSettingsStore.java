package net.weichware.jtable.io;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import net.weichware.jtable.config.JsonDocumentStore;
import net.weichware.jtable.config.SettingsStore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

/**
 * Persists one user-named XLSX import specification per JSON file under
 * {@code formats/xlsx/} and exact workbook/sheet history under
 * {@code state/import-history/xlsx/}. Patterns match the workbook filename only.
 */
public final class XlsxImportSettingsStore {

    public static final String FORMAT = "xlsx";
    private static final String DIRECTORY = "formats/xlsx";
    private static final String HISTORY_DIRECTORY = "state/import-history/xlsx";
    private static final int MAX_HISTORY_PER_SHEET = 20;

    public record XlsxImportSettings(boolean hasHeader, List<CsvColumnConfig> columns,
                                     String targetTableName) {
        public XlsxImportSettings {
            columns = columns == null ? List.of() : List.copyOf(columns);
            targetTableName = targetTableName == null ? "" : targetTableName.trim();
        }
    }

    public record SavedPreset(String name, List<String> filePatterns, XlsxImportSettings settings) {
        public SavedPreset {
            filePatterns = filePatterns == null ? List.of() : List.copyOf(filePatterns);
        }
    }

    public record HistoryEntry(Instant appliedAt, String name, XlsxImportSettings settings) {
    }

    public record Suggestion(String name, XlsxImportSettings settings, List<String> matchedPatterns,
                             boolean fromHistory) {
        public Suggestion {
            matchedPatterns = matchedPatterns == null ? List.of() : List.copyOf(matchedPatterns);
        }
    }

    private XlsxImportSettingsStore() {
    }

    /** Returns named XLSX presets sorted case-insensitively by name. */
    public static List<SavedPreset> listPresets(SettingsStore store) {
        if (store == null) {
            return List.of();
        }
        List<SavedPreset> result = new ArrayList<>();
        for (ObjectNode node : store.documents().listLenient(DIRECTORY, SettingsStore.SCHEMA_VERSION,
                error -> store.recordReadWarning("Ignored XLSX import setting: " + error.getMessage()))) {
            try {
                String name = ImportSettingNames.validate(node.path("name").asText(""));
                List<String> patterns = readPatterns(node.path("filePatterns"));
                JsonNode settingsNode = node.path("settings");
                if (!settingsNode.isObject()) {
                    throw new IllegalArgumentException("Missing settings object");
                }
                result.add(new SavedPreset(name, patterns, readSettings(settingsNode)));
            } catch (RuntimeException e) {
                store.recordReadWarning("Ignored malformed XLSX import setting: " + e.getMessage());
            }
        }
        result.sort(Comparator.comparing(preset -> preset.name().toLowerCase(java.util.Locale.ROOT)));
        return List.copyOf(result);
    }

    public static Optional<SavedPreset> findPreset(SettingsStore store, String name) {
        if (store == null || name == null || name.isBlank()) {
            return Optional.empty();
        }
        String wanted = name.trim();
        for (SavedPreset preset : listPresets(store)) {
            if (preset.name().equalsIgnoreCase(wanted)) {
                return Optional.of(preset);
            }
        }
        return Optional.empty();
    }

    /** Saves or replaces a named preset without filename patterns. */
    public static void savePreset(SettingsStore store, String name, XlsxImportSettings settings) {
        savePreset(store, name, List.of(), settings);
    }

    /** Saves or replaces a named preset and its filename patterns. */
    public static void savePreset(SettingsStore store, String name, List<String> filePatterns,
                                  XlsxImportSettings settings) {
        if (store == null || settings == null) {
            throw new IllegalArgumentException("Settings store and configuration are required");
        }
        String normalizedName = ImportSettingNames.validate(name);
        List<String> patterns = FilenamePatterns.normalize(filePatterns);
        Optional<SavedPreset> existing = findPreset(store, normalizedName);
        ObjectNode root = JsonDocumentStore.MAPPER.createObjectNode();
        root.put("schemaVersion", SettingsStore.SCHEMA_VERSION);
        root.put("format", FORMAT);
        root.put("name", normalizedName);
        ArrayNode patternArray = root.putArray("filePatterns");
        patterns.forEach(patternArray::add);
        root.set("settings", writeSettings(settings));
        String target = DIRECTORY + "/" + ImportSettingNames.filename(normalizedName);
        Path targetPath = store.documents().resolve(target);
        try {
            if (java.nio.file.Files.exists(targetPath)) {
                boolean ownExisting = existing.isPresent()
                        && java.nio.file.Files.isSameFile(
                                store.documents().resolve(DIRECTORY + "/"
                                        + ImportSettingNames.filename(existing.get().name())), targetPath);
                if (!ownExisting) {
                    throw new SettingsStore.SettingsException("Cannot overwrite unreadable import setting file "
                            + targetPath.getFileName() + "; repair or remove it first");
                }
            }
        } catch (java.io.IOException e) {
            throw new SettingsStore.SettingsException("Cannot inspect import setting target: " + e.getMessage(), e);
        }
        store.documents().write(target, root);
        if (existing.isPresent()) {
            String old = DIRECTORY + "/" + ImportSettingNames.filename(existing.get().name());
            if (!old.equals(target)) {
                Path oldPath = store.documents().resolve(old);
                Path newPath = store.documents().resolve(target);
                try {
                    if (!java.nio.file.Files.exists(newPath) || !java.nio.file.Files.isSameFile(oldPath, newPath)) {
                        store.documents().delete(old);
                    }
                } catch (java.io.IOException e) {
                    throw new SettingsStore.SettingsException("Cannot finalize renamed XLSX import setting: "
                            + e.getMessage(), e);
                }
            }
        }
    }

    public static void deletePreset(SettingsStore store, String name) {
        if (store == null || name == null) {
            return;
        }
        findPreset(store, name).ifPresent(preset -> store.documents().delete(
                DIRECTORY + "/" + ImportSettingNames.filename(preset.name())));
    }

    /** Returns configurations previously applied to this workbook sheet, newest first. */
    public static List<HistoryEntry> history(SettingsStore store, Path file, String sheetName) {
        if (store == null || file == null || sheetName == null) {
            return List.of();
        }
        try {
            Optional<ObjectNode> root = store.documents().read(historyPath(file, sheetName),
                    SettingsStore.SCHEMA_VERSION);
            if (root.isEmpty()) {
                return List.of();
            }
            JsonNode entries = root.get().path("entries");
            if (!entries.isArray()) {
                return List.of();
            }
            List<HistoryEntry> result = new ArrayList<>();
            for (JsonNode entry : entries) {
                if (entry != null && entry.isObject()) {
                    try {
                        Instant appliedAt = entry.path("appliedAt").isTextual()
                                ? Instant.parse(entry.path("appliedAt").asText()) : Instant.EPOCH;
                        result.add(new HistoryEntry(appliedAt, entry.path("name").asText(""),
                                readSettings(entry.path("settings"))));
                    } catch (RuntimeException ignored) {
                        // Skip malformed entries.
                    }
                }
            }
            return List.copyOf(result);
        } catch (SettingsStore.SettingsException e) {
            store.recordReadWarning("XLSX import history could not be read: " + e.getMessage());
            return List.of();
        }
    }

    /** Proposes specifications from exact history and matching workbook filename patterns. */
    public static List<Suggestion> suggestions(SettingsStore store, Path file, String sheetName) {
        if (store == null || file == null) {
            return List.of();
        }
        String filename = file.getFileName() == null ? file.toString() : file.getFileName().toString();
        List<HistoryEntry> history = history(store, file, sheetName);
        List<SavedPreset> presets = listPresets(store);
        List<Suggestion> result = new ArrayList<>();
        for (HistoryEntry entry : history) {
            List<String> matched = matchingPatternsForSameSettings(presets, entry, filename);
            result.add(new Suggestion(entry.name(), entry.settings(), matched, true));
        }
        List<SavedPreset> patternMatches = new ArrayList<>();
        for (SavedPreset preset : presets) {
            if (!FilenamePatterns.matching(preset.filePatterns(), filename).isEmpty()) {
                patternMatches.add(preset);
            }
        }
        patternMatches.sort(Comparator
                .comparingInt((SavedPreset preset) -> bestSpecificity(preset, filename)).reversed()
                .thenComparing(preset -> preset.name().toLowerCase(java.util.Locale.ROOT)));
        for (SavedPreset preset : patternMatches) {
            boolean historyHasSameSpec = history.stream().anyMatch(entry -> !entry.name().isBlank()
                    && entry.name().equalsIgnoreCase(preset.name())
                    && entry.settings().equals(preset.settings()));
            if (!historyHasSameSpec) {
                result.add(new Suggestion(preset.name(), preset.settings(),
                        FilenamePatterns.matching(preset.filePatterns(), filename), false));
            }
        }
        return List.copyOf(result);
    }

    /** Records a validated XLSX configuration as applied to its source file and sheet. */
    public static void recordApplied(SettingsStore store, Path file, String sheetName, String name,
                                     XlsxImportSettings settings) {
        if (store == null || file == null || sheetName == null || settings == null) {
            return;
        }
        try {
            ObjectNode freshSettings = writeSettings(settings);
            String path = historyPath(file, sheetName);
            store.documents().update(path, SettingsStore.SCHEMA_VERSION, root -> {
                root.put("format", FORMAT);
                root.put("sourceKey", fileKey(file));
                root.put("sheet", sheetName);
                ArrayNode entries = JsonDocumentStore.MAPPER.createArrayNode();
                ObjectNode current = JsonDocumentStore.MAPPER.createObjectNode();
                current.put("appliedAt", Instant.now().toString());
                current.put("name", name == null ? "" : name.trim());
                current.set("settings", freshSettings);
                entries.add(current);
                int count = 1;
                JsonNode existing = root.path("entries");
                if (existing.isArray()) {
                    for (JsonNode old : existing) {
                        if (count >= MAX_HISTORY_PER_SHEET) {
                            break;
                        }
                        JsonNode oldSettings = old.path("settings");
                        if (oldSettings.isObject() && oldSettings.equals(freshSettings)) {
                            continue;
                        }
                        entries.add(old);
                        count++;
                    }
                }
                root.set("entries", entries);
                return null;
            });
        } catch (RuntimeException e) {
            // Persisting wizard history is best effort and must never fail an import.
        }
    }

    private static String historyPath(Path file, String sheetName) {
        return HISTORY_DIRECTORY + "/" + hash(fileKey(file) + "\u0000" + sheetName) + ".json";
    }

    private static List<String> readPatterns(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw new IllegalArgumentException("filePatterns must be an array");
        }
        List<String> patterns = new ArrayList<>();
        for (JsonNode entry : node) {
            if (!entry.isTextual()) {
                throw new IllegalArgumentException("filePatterns entries must be strings");
            }
            patterns.add(entry.asText());
        }
        return FilenamePatterns.normalize(patterns);
    }

    private static List<String> matchingPatternsForSameSettings(List<SavedPreset> presets, HistoryEntry entry,
                                                                 String filename) {
        if (entry.name() == null || entry.name().isBlank()) {
            return List.of();
        }
        for (SavedPreset preset : presets) {
            if (preset.name().equalsIgnoreCase(entry.name())
                    && preset.settings().equals(entry.settings())) {
                return FilenamePatterns.matching(preset.filePatterns(), filename);
            }
        }
        return List.of();
    }

    private static int bestSpecificity(SavedPreset preset, String filename) {
        int best = Integer.MIN_VALUE;
        for (String pattern : FilenamePatterns.matching(preset.filePatterns(), filename)) {
            best = Math.max(best, FilenamePatterns.specificity(pattern));
        }
        return best;
    }

    private static String fileKey(Path file) {
        Path name = file.getFileName();
        return name == null ? file.toString() : name.toString();
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ObjectNode writeSettings(XlsxImportSettings settings) {
        ObjectNode node = JsonDocumentStore.MAPPER.createObjectNode();
        node.put("hasHeader", settings.hasHeader());
        node.put("targetTableName", settings.targetTableName());
        ArrayNode columns = node.putArray("columns");
        for (CsvColumnConfig column : settings.columns()) {
            ObjectNode col = columns.addObject();
            col.put("name", column.name());
            col.put("type", column.type().sql());
            col.put("formatPattern", column.formatPattern());
            col.put("nullable", column.nullable());
            col.put("primaryKey", column.primaryKey());
            col.put("identity", column.identity());
        }
        return node;
    }

    private static XlsxImportSettings readSettings(JsonNode node) {
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("Malformed XLSX import settings");
        }
        List<CsvColumnConfig> columns = new ArrayList<>();
        JsonNode columnNodes = node.path("columns");
        if (!columnNodes.isArray()) {
            throw new IllegalArgumentException("Saved XLSX columns are missing");
        }
        for (JsonNode col : columnNodes) {
            JsonNode name = col.get("name");
            JsonNode type = col.get("type");
            if (name == null || !name.isTextual() || type == null || !type.isTextual()) {
                throw new IllegalArgumentException("Malformed saved XLSX column");
            }
            columns.add(new CsvColumnConfig(name.asText(), CsvTypeSpec.parse(type.asText()),
                    col.path("formatPattern").asText(""), col.path("nullable").asBoolean(true),
                    col.path("primaryKey").asBoolean(false), col.path("identity").asBoolean(false)));
        }
        return new XlsxImportSettings(node.path("hasHeader").asBoolean(true), columns,
                node.path("targetTableName").asText(""));
    }
}
