package net.weichware.jtable.io;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import net.weichware.jtable.config.SettingsStore;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Persists user-named CSV import presets and per-file history in {@code settings.db}.
 * Settings are never saved or loaded implicitly except that an applied configuration is
 * recorded against its source filename and can be offered when that file is reopened.
 */
public final class CsvImportSettingsStore {

    public static final String KEY = "csv_import.settings";
    private static final int MAX_HISTORY_PER_FILE = 20;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public record SavedPreset(String name, CsvImportConfig settings) {
    }

    public record HistoryEntry(Instant appliedAt, String name, CsvImportConfig settings) {
    }

    private CsvImportSettingsStore() {
    }

    /** Returns named presets sorted case-insensitively by name. */
    public static List<SavedPreset> listPresets(SettingsStore store) {
        if (store == null) {
            return List.of();
        }
        ObjectNode root = readRoot(store);
        JsonNode presets = root.path("presets");
        if (!presets.isObject()) {
            return List.of();
        }
        List<SavedPreset> result = new ArrayList<>();
        Iterator<Map.Entry<String, JsonNode>> fields = presets.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            if (field.getValue().isObject()) {
                try {
                    result.add(new SavedPreset(field.getKey(),
                            readConfig(field.getValue(), Path.of(""))));
                } catch (RuntimeException ignored) {
                    // Ignore malformed presets rather than hiding valid ones.
                }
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

    /** Saves or replaces a named preset. The caller supplies the current file only as context. */
    public static void savePreset(SettingsStore store, String name, CsvImportConfig config) {
        if (store == null || config == null) {
            throw new IllegalArgumentException("Settings store and configuration are required");
        }
        String normalizedName = name == null ? "" : name.trim();
        if (normalizedName.isEmpty()) {
            throw new IllegalArgumentException("Settings name is required");
        }
        if (normalizedName.length() > 200) {
            throw new IllegalArgumentException("Settings name must be at most 200 characters");
        }
        ObjectNode root = readRoot(store);
        ObjectNode presets = root.has("presets") && root.get("presets").isObject()
                ? (ObjectNode) root.get("presets") : MAPPER.createObjectNode();
        Iterator<String> names = presets.fieldNames();
        List<String> toRemove = new ArrayList<>();
        while (names.hasNext()) {
            String existing = names.next();
            if (existing.equalsIgnoreCase(normalizedName)) {
                toRemove.add(existing);
            }
        }
        for (String existing : toRemove) {
            presets.remove(existing);
        }
        presets.set(normalizedName, writeConfig(config));
        root.set("presets", presets);
        writeRoot(store, root);
    }

    /** Returns configurations previously applied to this filename, newest first. */
    public static List<HistoryEntry> history(SettingsStore store, Path file) {
        if (store == null || file == null) {
            return List.of();
        }
        ObjectNode root = readRoot(store);
        String key = fileKey(file);
        JsonNode history = root.path("history").path(key);
        List<HistoryEntry> result = new ArrayList<>();
        if (history.isArray()) {
            for (JsonNode entry : history) {
                readHistoryEntry(entry, file).ifPresent(result::add);
            }
            return List.copyOf(result);
        }
        // Compatibility with the earlier per-file map format.
        JsonNode legacy = root.path(key);
        if (legacy.isObject()) {
            try {
                result.add(new HistoryEntry(Instant.EPOCH, "", readConfig(legacy, file)));
            } catch (RuntimeException ignored) {
                // Ignore malformed legacy data.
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
            ObjectNode root = readRoot(store);
            ObjectNode historyRoot = root.has("history") && root.get("history").isObject()
                    ? (ObjectNode) root.get("history") : MAPPER.createObjectNode();
            String key = fileKey(file);
            ObjectNode newSettings = writeConfig(config);
            ArrayNode entries = MAPPER.createArrayNode();
            ObjectNode current = historyEntry(Instant.now(), name, newSettings);
            entries.add(current);
            int count = 1;
            JsonNode existing = historyRoot.path(key);
            if (existing.isArray()) {
                for (JsonNode old : existing) {
                    if (count >= MAX_HISTORY_PER_FILE) {
                        break;
                    }
                    JsonNode oldSettings = old.path("settings");
                    if (oldSettings.isObject() && oldSettings.equals(newSettings)) {
                        continue;
                    }
                    entries.add(old);
                    count++;
                }
            }
            historyRoot.set(key, entries);
            root.set("history", historyRoot);
            writeRoot(store, root);
        } catch (RuntimeException e) {
            // Persisting wizard history is best effort and must never fail an import.
        }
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
        ObjectNode entry = MAPPER.createObjectNode();
        entry.put("appliedAt", appliedAt.toString());
        entry.put("name", name == null ? "" : name.trim());
        entry.set("settings", settings);
        return entry;
    }

    private static ObjectNode readRoot(SettingsStore store) {
        try {
            String raw = store.getUiWithFallback(KEY, "{}").orElse("{}");
            JsonNode parsed = MAPPER.readTree(raw);
            if (parsed != null && parsed.isObject()) {
                return (ObjectNode) parsed;
            }
        } catch (IOException | RuntimeException ignored) {
            // Fall back to an empty settings tree.
        }
        return MAPPER.createObjectNode();
    }

    private static void writeRoot(SettingsStore store, ObjectNode root) {
        try {
            store.putUiBestEffort(KEY, MAPPER.writeValueAsString(root));
        } catch (IOException ignored) {
            // Best effort only.
        }
    }

    private static String fileKey(Path file) {
        return file.toAbsolutePath().normalize().toString();
    }

    private static ObjectNode writeConfig(CsvImportConfig config) {
        ObjectNode node = MAPPER.createObjectNode();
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
        Charset charset = Charset.forName(requiredText(node, "charset"));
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
