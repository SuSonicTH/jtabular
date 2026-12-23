package net.weichware.jtable.io;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import net.weichware.jtable.config.SettingsStore;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Persists XLSX import presets and per-workbook-name/per-sheet applied settings in
 * {@code settings.db}. Sheet history is keyed by the workbook filename and sheet name
 * (not sheet index or full directory path) so copying/moving a workbook or selecting a
 * different sheet can suggest its saved configuration.
 */
public final class XlsxImportSettingsStore {

    public static final String KEY = "xlsx_import.settings";
    private static final int MAX_HISTORY_PER_SHEET = 20;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public record XlsxImportSettings(boolean hasHeader, List<CsvColumnConfig> columns,
                                     String targetTableName) {
        public XlsxImportSettings {
            columns = columns == null ? List.of() : List.copyOf(columns);
            targetTableName = targetTableName == null ? "" : targetTableName.trim();
        }
    }

    public record SavedPreset(String name, XlsxImportSettings settings) {
    }

    public record HistoryEntry(Instant appliedAt, String name, XlsxImportSettings settings) {
    }

    private XlsxImportSettingsStore() {
    }

    /** Returns named XLSX presets sorted case-insensitively by name. */
    public static List<SavedPreset> listPresets(SettingsStore store) {
        if (store == null) {
            return List.of();
        }
        JsonNode presets = readRoot(store).path("presets");
        if (!presets.isObject()) {
            return List.of();
        }
        List<SavedPreset> result = new ArrayList<>();
        Iterator<Map.Entry<String, JsonNode>> fields = presets.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            try {
                if (field.getValue().isObject()) {
                    result.add(new SavedPreset(field.getKey(), readSettings(field.getValue())));
                }
            } catch (RuntimeException ignored) {
                // Skip malformed presets rather than hiding valid ones.
            }
        }
        result.sort(Comparator.comparing(preset -> preset.name().toLowerCase(Locale.ROOT)));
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

    public static void savePreset(SettingsStore store, String name, XlsxImportSettings settings) {
        if (store == null || settings == null) {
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
        List<String> toRemove = new ArrayList<>();
        Iterator<String> names = presets.fieldNames();
        while (names.hasNext()) {
            String existing = names.next();
            if (existing.equalsIgnoreCase(normalizedName)) {
                toRemove.add(existing);
            }
        }
        for (String existing : toRemove) {
            presets.remove(existing);
        }
        presets.set(normalizedName, writeSettings(settings));
        root.set("presets", presets);
        if (!writeRoot(store, root)) {
            throw new IllegalStateException("Could not persist import settings");
        }
    }

    /** Returns configurations previously applied to this workbook sheet, newest first. */
    public static List<HistoryEntry> history(SettingsStore store, Path file, String sheetName) {
        if (store == null || file == null || sheetName == null) {
            return List.of();
        }
        JsonNode entries = readRoot(store).path("history").path(fileKey(file)).path(sheetName);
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
    }

    /** Records a validated XLSX configuration as applied to its source file and sheet. */
    public static void recordApplied(SettingsStore store, Path file, String sheetName, String name,
                                     XlsxImportSettings settings) {
        if (store == null || file == null || sheetName == null || settings == null) {
            return;
        }
        try {
            ObjectNode root = readRoot(store);
            ObjectNode historyRoot = root.has("history") && root.get("history").isObject()
                    ? (ObjectNode) root.get("history") : MAPPER.createObjectNode();
            ObjectNode fileNode = historyRoot.has(fileKey(file)) && historyRoot.get(fileKey(file)).isObject()
                    ? (ObjectNode) historyRoot.get(fileKey(file)) : MAPPER.createObjectNode();
            ObjectNode newSettings = writeSettings(settings);
            ArrayNode entries = MAPPER.createArrayNode();
            ObjectNode current = MAPPER.createObjectNode();
            current.put("appliedAt", Instant.now().toString());
            current.put("name", name == null ? "" : name.trim());
            current.set("settings", newSettings);
            entries.add(current);
            int count = 1;
            JsonNode existing = fileNode.path(sheetName);
            if (existing.isArray()) {
                for (JsonNode old : existing) {
                    if (count >= MAX_HISTORY_PER_SHEET) {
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
            fileNode.set(sheetName, entries);
            historyRoot.set(fileKey(file), fileNode);
            root.set("history", historyRoot);
            writeRoot(store, root);
        } catch (RuntimeException e) {
            // Persisting wizard history is best effort and must never fail an import.
        }
    }

    private static ObjectNode readRoot(SettingsStore store) {
        try {
            String raw = store.getUiWithFallback(KEY, "{}").orElse("{}");
            JsonNode parsed = MAPPER.readTree(raw);
            if (parsed != null && parsed.isObject()) {
                return (ObjectNode) parsed;
            }
        } catch (IOException | RuntimeException ignored) {
            // Fall back to empty settings.
        }
        return MAPPER.createObjectNode();
    }

    private static boolean writeRoot(SettingsStore store, ObjectNode root) {
        try {
            return store.putUiBestEffort(KEY, MAPPER.writeValueAsString(root));
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
    }

    private static String fileKey(Path file) {
        Path name = file.getFileName();
        return name == null ? file.toString() : name.toString();
    }

    private static ObjectNode writeSettings(XlsxImportSettings settings) {
        ObjectNode node = MAPPER.createObjectNode();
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
