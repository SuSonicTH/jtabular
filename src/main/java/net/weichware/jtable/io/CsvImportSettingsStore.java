package net.weichware.jtable.io;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import net.weichware.jtable.config.JsonDocumentStore;
import net.weichware.jtable.config.SettingsStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Persists one user-named CSV import specification per JSON file under
 * {@code formats/csv/} and exact-file history under {@code state/import-history/csv/}.
 * Filename patterns are suggestions only; a specification is never applied implicitly.
 */
public final class CsvImportSettingsStore {

    public static final String FORMAT = "csv";
    private static final String DIRECTORY = "formats/csv";
    private static final String HISTORY_DIRECTORY = "state/import-history/csv";
    private static final int MAX_HISTORY_PER_FILE = 20;
    public record SavedPreset(String name, List<String> filePatterns, CsvImportConfig settings) {
        public SavedPreset {
            filePatterns = filePatterns == null ? List.of() : List.copyOf(filePatterns);
        }
    }

    public record HistoryEntry(Instant appliedAt, String name, CsvImportConfig settings) {
    }

    /** A proposed specification: exact-file history and/or filename-pattern match. */
    public record Suggestion(String name, CsvImportConfig settings, List<String> matchedPatterns,
                             boolean fromHistory) {
        public Suggestion {
            matchedPatterns = matchedPatterns == null ? List.of() : List.copyOf(matchedPatterns);
        }
    }

    private CsvImportSettingsStore() {
    }

    /** Returns named presets sorted case-insensitively by name. */
    public static List<SavedPreset> listPresets(SettingsStore store) {
        if (store == null) {
            return List.of();
        }
        List<SavedPreset> result = new ArrayList<>();
        for (ObjectNode node : store.documents().listLenient(DIRECTORY, SettingsStore.SCHEMA_VERSION,
                error -> store.recordReadWarning("Ignored CSV import setting: " + error.getMessage()))) {
            try {
                String name = ImportSettingNames.validate(node.path("name").asText(""));
                List<String> patterns = readPatterns(node.path("filePatterns"));
                JsonNode settingsNode = node.path("settings");
                if (!settingsNode.isObject()) {
                    throw new IllegalArgumentException("Missing settings object");
                }
                CsvImportConfig config = readConfig(settingsNode, Path.of(""));
                result.add(new SavedPreset(name, patterns, config));
            } catch (RuntimeException e) {
                store.recordReadWarning("Ignored malformed CSV import setting: " + e.getMessage());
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
    public static void savePreset(SettingsStore store, String name, CsvImportConfig config) {
        savePreset(store, name, List.of(), config);
    }

    /** Saves or replaces a named preset and its filename patterns. */
    public static void savePreset(SettingsStore store, String name, List<String> filePatterns,
                                  CsvImportConfig config) {
        if (store == null || config == null) {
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
        root.set("settings", writeConfig(config));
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
                } catch (IOException e) {
                    throw new SettingsStore.SettingsException("Cannot finalize renamed CSV import setting: "
                            + e.getMessage(), e);
                }
            }
        }
    }

    public static void deletePreset(SettingsStore store, String name) {
        if (store == null || name == null) {
            return;
        }
        Optional<SavedPreset> existing = findPreset(store, name);
        existing.ifPresent(preset -> store.documents().delete(
                DIRECTORY + "/" + ImportSettingNames.filename(preset.name())));
    }

    /** Returns configurations previously applied to this filename, newest first. */
    public static List<HistoryEntry> history(SettingsStore store, Path file) {
        if (store == null || file == null) {
            return List.of();
        }
        try {
            Optional<ObjectNode> root = store.documents().read(historyPath(file), SettingsStore.SCHEMA_VERSION);
            if (root.isEmpty()) {
                return List.of();
            }
            JsonNode history = root.get().path("entries");
            if (!history.isArray()) {
                return List.of();
            }
            List<HistoryEntry> result = new ArrayList<>();
            for (JsonNode entry : history) {
                readHistoryEntry(entry, file).ifPresent(result::add);
            }
            return List.copyOf(result);
        } catch (SettingsStore.SettingsException e) {
            store.recordReadWarning("CSV import history could not be read: " + e.getMessage());
            return List.of();
        }
    }

    /**
     * Proposes specifications for a file: exact-file history first, then matching saved
     * specifications ordered by pattern specificity and name. Nothing is applied here.
     */
    public static List<Suggestion> suggestions(SettingsStore store, Path file) {
        if (store == null || file == null) {
            return List.of();
        }
        String filename = file.getFileName() == null ? file.toString() : file.getFileName().toString();
        List<HistoryEntry> history = history(store, file);
        List<SavedPreset> presets = listPresets(store);
        List<Suggestion> result = new ArrayList<>();
        for (HistoryEntry entry : history) {
            List<String> matched = matchingPatternsForSameSettings(presets, entry, filename);
            result.add(new Suggestion(entry.name(), entry.settings(), matched, true));
        }
        List<SavedPreset> patternMatches = new ArrayList<>();
        for (SavedPreset preset : presets) {
            List<String> matched = FilenamePatterns.matching(preset.filePatterns(), filename);
            if (!matched.isEmpty()) {
                patternMatches.add(preset);
            }
        }
        patternMatches.sort(Comparator
                .comparingInt((SavedPreset preset) -> bestSpecificity(preset, filename)).reversed()
                .thenComparing(preset -> preset.name().toLowerCase(java.util.Locale.ROOT)));
        for (SavedPreset preset : patternMatches) {
            boolean historyHasSameSpec = history.stream().anyMatch(entry -> !entry.name().isBlank()
                    && entry.name().equalsIgnoreCase(preset.name())
                    && writeConfig(entry.settings()).equals(writeConfig(preset.settings())));
            if (!historyHasSameSpec) {
                result.add(new Suggestion(preset.name(), preset.settings(),
                        FilenamePatterns.matching(preset.filePatterns(), filename), false));
            }
        }
        return List.copyOf(result);
    }

    /** Records a validated configuration as applied to its source filename. */
    public static void recordApplied(SettingsStore store, Path file, String name, CsvImportConfig config) {
        if (store == null || file == null || config == null) {
            return;
        }
        try {
            ObjectNode freshSettings = writeConfig(config);
            store.documents().update(historyPath(file), SettingsStore.SCHEMA_VERSION, root -> {
                root.put("format", FORMAT);
                root.put("sourceKey", fileKey(file));
                ArrayNode entries = JsonDocumentStore.MAPPER.createArrayNode();
                ObjectNode current = historyEntry(Instant.now(), name, freshSettings);
                entries.add(current);
                int count = 1;
                JsonNode existing = root.path("entries");
                if (existing.isArray()) {
                    for (JsonNode old : existing) {
                        if (count >= MAX_HISTORY_PER_FILE) {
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

    private static String historyPath(Path file) {
        return HISTORY_DIRECTORY + "/" + hash(fileKey(file)) + ".json";
    }

    private static List<String> matchingPatternsForSameSettings(List<SavedPreset> presets, HistoryEntry entry,
                                                                 String filename) {
        if (entry.name() == null || entry.name().isBlank()) {
            return List.of();
        }
        ObjectNode historySettings = writeConfig(entry.settings());
        for (SavedPreset preset : presets) {
            if (preset.name().equalsIgnoreCase(entry.name())
                    && writeConfig(preset.settings()).equals(historySettings)) {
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

    private static Optional<HistoryEntry> readHistoryEntry(JsonNode entry, Path file) {
        if (entry == null || !entry.isObject() || !entry.path("settings").isObject()) {
            return Optional.empty();
        }
        try {
            Instant appliedAt = entry.path("appliedAt").isTextual()
                    ? Instant.parse(entry.path("appliedAt").asText()) : Instant.EPOCH;
            return Optional.of(new HistoryEntry(appliedAt, entry.path("name").asText(""),
                    readConfig(entry.path("settings"), file)));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private static ObjectNode historyEntry(Instant appliedAt, String name, ObjectNode settings) {
        ObjectNode entry = JsonDocumentStore.MAPPER.createObjectNode();
        entry.put("appliedAt", appliedAt.toString());
        entry.put("name", name == null ? "" : name.trim());
        entry.set("settings", settings);
        return entry;
    }

    private static String fileKey(Path file) {
        return file.toAbsolutePath().normalize().toString();
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ObjectNode writeConfig(CsvImportConfig config) {
        ObjectNode node = JsonDocumentStore.MAPPER.createObjectNode();
        node.put("charset", config.charset().name());
        node.put("delimiter", String.valueOf(config.delimiter()));
        node.put("quote", String.valueOf(config.quote()));
        node.put("backslashEscape", config.backslashEscape());
        node.put("hasHeader", config.hasHeader());
        node.put("trimHeader", config.trimHeader());
        node.put("trimColumns", config.trimColumns());
        node.put("uppercaseSnake", config.uppercaseSnake());
        node.put("decimalSeparator", String.valueOf(config.numberFormat().decimalSeparator()));
        node.put("thousandsSeparator", String.valueOf(config.numberFormat().thousandsSeparator()));
        node.put("targetTableName", config.targetTableName());
        node.put("append", config.append());
        ArrayNode mappings = node.putArray("targetColumns");
        for (String mapping : config.targetColumns()) {
            mappings.add(mapping);
        }
        ArrayNode columns = node.putArray("columns");
        for (CsvColumnConfig column : config.columns()) {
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

    private static CsvImportConfig readConfig(JsonNode node, Path file) {
        java.nio.charset.Charset charset = java.nio.charset.Charset.forName(requiredText(node, "charset"));
        char delimiter = oneChar(node, "delimiter");
        char quote = oneChar(node, "quote");
        boolean backslashEscape = node.path("backslashEscape").asBoolean(false);
        boolean hasHeader = node.path("hasHeader").asBoolean(true);
        boolean trimHeader = node.path("trimHeader").asBoolean(true);
        boolean trimColumns = node.path("trimColumns").asBoolean(false);
        boolean uppercaseSnake = node.path("uppercaseSnake").asBoolean(false);
        String decimalText = node.path("decimalSeparator").asText(".");
        String thousandsText = node.path("thousandsSeparator").asText(",");
        CsvNumberFormat numberFormat = new CsvNumberFormat(decimalText.isEmpty() ? '.' : decimalText.charAt(0),
                thousandsText.isEmpty() ? CsvNumberFormat.NO_THOUSANDS_SEPARATOR : thousandsText.charAt(0));
        List<CsvColumnConfig> columns = new ArrayList<>();
        JsonNode columnNodes = node.path("columns");
        if (!columnNodes.isArray()) {
            throw new IllegalArgumentException("Saved CSV columns are missing");
        }
        for (JsonNode col : columnNodes) {
            CsvTypeSpec type = CsvTypeSpec.parse(requiredText(col, "type"));
            columns.add(new CsvColumnConfig(requiredText(col, "name"), type,
                    col.path("formatPattern").asText(""), col.path("nullable").asBoolean(true),
                    col.path("primaryKey").asBoolean(false), col.path("identity").asBoolean(false)));
        }
        List<String> mappings = new ArrayList<>();
        JsonNode mappingNodes = node.path("targetColumns");
        if (mappingNodes.isArray()) {
            for (JsonNode mapping : mappingNodes) {
                mappings.add(mapping.asText(""));
            }
        }
        return new CsvImportConfig(file, charset, delimiter, quote, backslashEscape, hasHeader, columns,
                node.path("targetTableName").asText(""), node.path("append").asBoolean(false), mappings,
                trimHeader, trimColumns, uppercaseSnake, numberFormat);
    }

    private static String requiredText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException("Missing saved CSV setting: " + field);
        }
        return value.asText();
    }

    private static char oneChar(JsonNode node, String field) {
        String value = requiredText(node, field);
        if (value.length() != 1) {
            throw new IllegalArgumentException("Invalid saved CSV setting: " + field);
        }
        return value.charAt(0);
    }
}
