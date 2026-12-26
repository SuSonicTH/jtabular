package net.weichware.jtable.io;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import net.weichware.jtable.config.JsonDocumentStore;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.storage.ProjectSettings;
import net.weichware.jtable.storage.Workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Persists named fixed-width specifications both in the current project's settings document and
 * globally under {@code formats/fixedwidth/}. Names are unique within a scope but may coincide
 * between project and global; the scope label disambiguates them in export choices. Filename
 * patterns participate only in import matching.
 */
public final class FixedWidthSpecStore {

    public static final String FORMAT = "fixedwidth";
    public static final String GLOBAL_DIRECTORY = "formats/fixedwidth";
    public static final String PROJECT_SECTION = "fixedWidthSpecs";

    public enum Scope {
        PROJECT("project"),
        GLOBAL("global");

        private final String label;

        Scope(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public record SavedSpec(Scope scope, String name, List<String> filePatterns, FixedWidthSpec spec) {
        public SavedSpec {
            if (scope == null) {
                throw new IllegalArgumentException("Fixed-width specification scope is required");
            }
            name = name == null ? "" : name.trim();
            filePatterns = filePatterns == null ? List.of() : List.copyOf(filePatterns);
            if (spec == null) {
                throw new IllegalArgumentException("Fixed-width specification is required");
            }
        }

        public String label() {
            return name + " (" + scope.label() + ")";
        }

        @Override
        public String toString() {
            return label();
        }
    }

    private FixedWidthSpecStore() {
    }

    // ---- global specifications ----

    public static List<SavedSpec> listGlobal(SettingsStore store) {
        if (store == null) {
            return List.of();
        }
        List<SavedSpec> result = new ArrayList<>();
        for (ObjectNode node : store.documents().listLenient(GLOBAL_DIRECTORY,
                SettingsStore.SCHEMA_VERSION,
                error -> store.recordReadWarning("Ignored fixed-width import setting: " + error.getMessage()))) {
            try {
                result.add(readSavedSpec(Scope.GLOBAL, node));
            } catch (RuntimeException e) {
                store.recordReadWarning("Ignored malformed fixed-width import setting: " + e.getMessage());
            }
        }
        result.sort(Comparator.comparing(spec -> spec.name().toLowerCase(Locale.ROOT)));
        return List.copyOf(result);
    }

    public static Optional<SavedSpec> findGlobal(SettingsStore store, String name) {
        if (store == null || name == null || name.isBlank()) {
            return Optional.empty();
        }
        String wanted = name.trim();
        for (SavedSpec spec : listGlobal(store)) {
            if (spec.name().equalsIgnoreCase(wanted)) {
                return Optional.of(spec);
            }
        }
        return Optional.empty();
    }

    public static void saveGlobal(SettingsStore store, String name, List<String> filePatterns,
                                  FixedWidthSpec spec) {
        if (store == null || spec == null) {
            throw new IllegalArgumentException("Settings store and fixed-width specification are required");
        }
        String normalizedName = ImportSettingNames.validate(name);
        List<String> patterns = FilenamePatterns.normalize(filePatterns);
        validateSpec(spec);
        Optional<SavedSpec> existing = findGlobal(store, normalizedName);
        ObjectNode root = writeDocument(normalizedName, patterns, spec);
        String target = GLOBAL_DIRECTORY + "/" + ImportSettingNames.filename(normalizedName);
        Path targetPath = store.documents().resolve(target);
        try {
            if (Files.exists(targetPath)) {
                boolean ownExisting = existing.isPresent()
                        && Files.isSameFile(store.documents().resolve(GLOBAL_DIRECTORY + "/"
                                + ImportSettingNames.filename(existing.get().name())), targetPath);
                if (!ownExisting) {
                    throw new SettingsStore.SettingsException("Cannot overwrite unreadable fixed-width setting file "
                            + targetPath.getFileName() + "; repair or remove it first");
                }
            }
        } catch (IOException e) {
            throw new SettingsStore.SettingsException("Cannot inspect fixed-width setting target: "
                    + e.getMessage(), e);
        }
        store.documents().write(target, root);
        if (existing.isPresent()) {
            String old = GLOBAL_DIRECTORY + "/" + ImportSettingNames.filename(existing.get().name());
            if (!old.equals(target)) {
                Path oldPath = store.documents().resolve(old);
                Path newPath = store.documents().resolve(target);
                try {
                    if (!Files.exists(newPath) || !Files.isSameFile(oldPath, newPath)) {
                        store.documents().delete(old);
                    }
                } catch (IOException e) {
                    throw new SettingsStore.SettingsException("Cannot finalize renamed fixed-width setting: "
                            + e.getMessage(), e);
                }
            }
        }
    }

    public static void saveGlobal(SettingsStore store, String name, FixedWidthSpec spec) {
        saveGlobal(store, name, List.of(), spec);
    }

    public static void deleteGlobal(SettingsStore store, String name) {
        if (store == null || name == null) {
            return;
        }
        findGlobal(store, name).ifPresent(spec -> store.documents().delete(
                GLOBAL_DIRECTORY + "/" + ImportSettingNames.filename(spec.name())));
    }

    // ---- project specifications ----

    public static List<SavedSpec> listProject(Workspace workspace) {
        if (workspace == null) {
            return List.of();
        }
        return workspace.withConnection(FixedWidthSpecStore::listProject);
    }

    public static List<SavedSpec> listProject(Connection connection) throws SQLException {
        Map<String, String> raw = ProjectSettings.readJsonSection(connection, PROJECT_SECTION);
        List<SavedSpec> result = new ArrayList<>();
        for (Map.Entry<String, String> entry : raw.entrySet()) {
            try {
                JsonNode parsed = JsonDocumentStore.MAPPER.readTree(entry.getValue());
                if (!(parsed instanceof ObjectNode node)) {
                    throw new IllegalArgumentException("Project fixed-width setting must be a JSON object");
                }
                result.add(readSavedSpec(Scope.PROJECT, node));
            } catch (IOException | RuntimeException ignored) {
                // Malformed entries are ignored on load; validation happens before save.
            }
        }
        result.sort(Comparator.comparing(spec -> spec.name().toLowerCase(Locale.ROOT)));
        return List.copyOf(result);
    }

    public static Optional<SavedSpec> findProject(Workspace workspace, String name) {
        if (workspace == null || name == null || name.isBlank()) {
            return Optional.empty();
        }
        String wanted = name.trim();
        for (SavedSpec spec : listProject(workspace)) {
            if (spec.name().equalsIgnoreCase(wanted)) {
                return Optional.of(spec);
            }
        }
        return Optional.empty();
    }

    public static void saveProject(Workspace workspace, String name, List<String> filePatterns,
                                   FixedWidthSpec spec) {
        if (workspace == null || spec == null) {
            throw new IllegalArgumentException("Workspace and fixed-width specification are required");
        }
        String normalizedName = ImportSettingNames.validate(name);
        List<String> patterns = FilenamePatterns.normalize(filePatterns);
        validateSpec(spec);
        ObjectNode root = writeDocument(normalizedName, patterns, spec);
        String json;
        try {
            json = JsonDocumentStore.MAPPER.writeValueAsString(root);
        } catch (IOException e) {
            throw new IllegalArgumentException("Could not serialize fixed-width specification: " + e.getMessage(), e);
        }
        workspace.withConnection(connection -> {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                ProjectSettings.updateJsonSection(connection, PROJECT_SECTION, current -> {
                    Map<String, String> next = new LinkedHashMap<>();
                    for (Map.Entry<String, String> entry : current.entrySet()) {
                        if (!entry.getKey().equalsIgnoreCase(normalizedName)) {
                            next.put(entry.getKey(), entry.getValue());
                        }
                    }
                    next.put(normalizedName, json);
                    return next;
                });
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
                throw e;
            } finally {
                try {
                    connection.setAutoCommit(autoCommit);
                } catch (SQLException ignored) {
                    // best effort
                }
            }
            return null;
        });
        workspace.markDirty();
        workspace.bumpGeneration();
    }

    public static void saveProject(Workspace workspace, String name, FixedWidthSpec spec) {
        saveProject(workspace, name, List.of(), spec);
    }

    public static void deleteProject(Workspace workspace, String name) {
        if (workspace == null || name == null || name.isBlank()) {
            return;
        }
        String wanted = name.trim();
        boolean[] removed = {false};
        workspace.withConnection(connection -> {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                ProjectSettings.updateJsonSection(connection, PROJECT_SECTION, current -> {
                    Map<String, String> next = new LinkedHashMap<>();
                    for (Map.Entry<String, String> entry : current.entrySet()) {
                        if (entry.getKey().equalsIgnoreCase(wanted)) {
                            removed[0] = true;
                        } else {
                            next.put(entry.getKey(), entry.getValue());
                        }
                    }
                    return next;
                });
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
                throw e;
            } finally {
                try {
                    connection.setAutoCommit(autoCommit);
                } catch (SQLException ignored) {
                    // best effort
                }
            }
            return null;
        });
        if (removed[0]) {
            workspace.markDirty();
            workspace.bumpGeneration();
        }
    }

    // ---- combined selection ----

    /** All project and global specifications, sorted by scope then case-insensitive name. */
    public static List<SavedSpec> listAll(Workspace workspace, SettingsStore store) {
        List<SavedSpec> result = new ArrayList<>();
        result.addAll(listProject(workspace));
        result.addAll(listGlobal(store));
        return List.copyOf(result);
    }

    /**
     * Specifications whose filename patterns match the file, ordered for implicit import selection:
     * project before global, then pattern specificity descending, then name.
     */
    public static List<SavedSpec> matchingForFile(Workspace workspace, SettingsStore store, Path file) {
        if (file == null) {
            return List.of();
        }
        String filename = file.getFileName() == null ? file.toString() : file.getFileName().toString();
        List<SavedSpec> result = new ArrayList<>();
        addMatching(result, listProject(workspace), filename);
        addMatching(result, listGlobal(store), filename);
        return List.copyOf(result);
    }

    public static Optional<SavedSpec> findMatchingForFile(Workspace workspace, SettingsStore store, Path file) {
        List<SavedSpec> matches = matchingForFile(workspace, store, file);
        return matches.isEmpty() ? Optional.empty() : Optional.of(matches.get(0));
    }

    private static void addMatching(List<SavedSpec> result, List<SavedSpec> candidates, String filename) {
        List<SavedSpec> matches = new ArrayList<>();
        for (SavedSpec candidate : candidates) {
            if (!FilenamePatterns.matching(candidate.filePatterns(), filename).isEmpty()) {
                matches.add(candidate);
            }
        }
        matches.sort(Comparator
                .comparingInt((SavedSpec spec) -> bestSpecificity(spec, filename)).reversed()
                .thenComparing(spec -> spec.name().toLowerCase(Locale.ROOT)));
        result.addAll(matches);
    }

    private static int bestSpecificity(SavedSpec spec, String filename) {
        int best = Integer.MIN_VALUE;
        for (String pattern : FilenamePatterns.matching(spec.filePatterns(), filename)) {
            best = Math.max(best, FilenamePatterns.specificity(pattern));
        }
        return best;
    }

    // ---- serialization ----

    private static void validateSpec(FixedWidthSpec spec) {
        new FixedWidthLayout(spec);
    }

    private static SavedSpec readSavedSpec(Scope scope, ObjectNode node) {
        String name = ImportSettingNames.validate(node.path("name").asText(""));
        List<String> patterns = readPatterns(node.path("filePatterns"));
        JsonNode settings = node.path("settings");
        if (!settings.isObject()) {
            throw new IllegalArgumentException("Missing settings object");
        }
        FixedWidthSpec spec = readSpec(settings);
        validateSpec(spec);
        return new SavedSpec(scope, name, patterns, spec);
    }

    private static ObjectNode writeDocument(String name, List<String> patterns, FixedWidthSpec spec) {
        ObjectNode root = JsonDocumentStore.MAPPER.createObjectNode();
        root.put("schemaVersion", SettingsStore.SCHEMA_VERSION);
        root.put("format", FORMAT);
        root.put("name", name);
        ArrayNode patternArray = root.putArray("filePatterns");
        patterns.forEach(patternArray::add);
        root.set("settings", writeSpec(spec));
        return root;
    }

    private static ObjectNode writeSpec(FixedWidthSpec spec) {
        ObjectNode node = JsonDocumentStore.MAPPER.createObjectNode();
        node.put("charset", spec.charset().name());
        node.put("marker", spec.marker().name());
        node.put("paddingMode", spec.padding().mode().name());
        node.put("paddingCustomByte", spec.padding().customByte());
        node.put("terminator", spec.lineTerminator().kind().name());
        node.put("terminatorHex", spec.lineTerminator().hex());
        node.put("overlongPolicy", spec.overlongPolicy().name());
        ArrayNode columns = node.putArray("columns");
        for (FixedWidthColumn column : spec.columns()) {
            ObjectNode col = columns.addObject();
            col.put("name", column.name());
            col.put("width", column.width());
            col.put("type", column.type().sql());
            col.put("formatPattern", column.formatPattern());
            col.put("alignment", column.alignment().name());
            col.put("emptyAsNull", column.emptyAsNull());
        }
        return node;
    }

    private static FixedWidthSpec readSpec(JsonNode node) {
        FixedWidthCharset charset = FixedWidthCharset.fromName(requiredText(node, "charset"));
        FixedWidthMarker marker = parseEnum(FixedWidthMarker.class, requiredText(node, "marker"), "marker");
        FixedWidthPadding.Mode paddingMode = parseEnum(FixedWidthPadding.Mode.class,
                requiredText(node, "paddingMode"), "padding mode");
        int customByte = 0;
        if (paddingMode == FixedWidthPadding.Mode.CUSTOM) {
            JsonNode byteNode = node.get("paddingCustomByte");
            if (byteNode == null || !byteNode.isNumber()) {
                throw new IllegalArgumentException("Missing custom padding byte");
            }
            customByte = byteNode.asInt();
        }
        FixedWidthPadding padding = new FixedWidthPadding(paddingMode, customByte);
        FixedWidthLineTerminator.Kind terminatorKind = parseEnum(FixedWidthLineTerminator.Kind.class,
                requiredText(node, "terminator"), "line terminator");
        FixedWidthLineTerminator terminator = switch (terminatorKind) {
            case NONE -> FixedWidthLineTerminator.none();
            case LF -> FixedWidthLineTerminator.lf();
            case CRLF -> FixedWidthLineTerminator.crlf();
            case CUSTOM -> FixedWidthLineTerminator.custom(
                    FixedWidthLineTerminator.parseHex(requiredText(node, "terminatorHex")));
        };
        FixedWidthOverlongPolicy policy = parseEnum(FixedWidthOverlongPolicy.class,
                requiredText(node, "overlongPolicy"), "overlong policy");
        JsonNode columnNodes = node.path("columns");
        if (!columnNodes.isArray() || columnNodes.isEmpty()) {
            throw new IllegalArgumentException("Saved fixed-width columns are missing");
        }
        List<FixedWidthColumn> columns = new ArrayList<>();
        for (JsonNode col : columnNodes) {
            if (!col.isObject()) {
                throw new IllegalArgumentException("Malformed fixed-width column");
            }
            JsonNode widthNode = col.get("width");
            if (widthNode == null || !widthNode.isNumber()) {
                throw new IllegalArgumentException("Missing fixed-width column width");
            }
            columns.add(new FixedWidthColumn(requiredText(col, "name"), widthNode.asInt(),
                    CsvTypeSpec.parse(requiredText(col, "type")),
                    col.path("formatPattern").asText(""),
                    parseEnum(FixedWidthAlignment.class, requiredText(col, "alignment"), "alignment"),
                    col.path("emptyAsNull").asBoolean(true)));
        }
        return new FixedWidthSpec(charset, marker, padding, terminator, policy, columns);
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

    private static String requiredText(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException("Missing fixed-width setting: " + field);
        }
        return value.asText();
    }

    private static <T extends Enum<T>> T parseEnum(Class<T> type, String value, String label) {
        try {
            return Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unsupported fixed-width " + label + ": " + value);
        }
    }
}
