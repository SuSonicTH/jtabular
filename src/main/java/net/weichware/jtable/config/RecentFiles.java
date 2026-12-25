package net.weichware.jtable.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Recent project files stored in {@code state/recent-files.json}. Paths are normalized,
 * deduplicated and missing files are pruned on load.
 */
public final class RecentFiles {

    public static final int MAX_ENTRIES = 10;

    private RecentFiles() {
    }

    public static List<Path> load(SettingsStore store) {
        try {
            ObjectNode root = store.readDocument(SettingsStore.RECENT_FILES_FILE);
            return paths(root.get("files"));
        } catch (SettingsStore.SettingsException e) {
            store.recordReadWarning("Recent files could not be read and were ignored (" + e.getMessage() + ")");
            return List.of();
        }
    }

    public static void add(SettingsStore store, Path file, List<Path> current) {
        Path normalized = file.toAbsolutePath().normalize();
        try {
            store.updateDocument(SettingsStore.RECENT_FILES_FILE, root -> {
                List<Path> merged = new ArrayList<>();
                merged.add(normalized);
                // Merge against the freshly reread document so concurrent additions are retained.
                for (Path existing : paths(root.get("files"))) {
                    if (existing != null && !existing.toAbsolutePath().normalize().equals(normalized)) {
                        merged.add(existing.toAbsolutePath().normalize());
                    }
                }
                for (Path existing : current == null ? List.<Path>of() : current) {
                    Path normalizedExisting = existing == null ? null : existing.toAbsolutePath().normalize();
                    if (normalizedExisting != null && !merged.contains(normalizedExisting)) {
                        merged.add(normalizedExisting);
                    }
                }
                if (merged.size() > MAX_ENTRIES) {
                    merged = new ArrayList<>(merged.subList(0, MAX_ENTRIES));
                }
                writePaths(root, merged);
                return null;
            });
        } catch (SettingsStore.SettingsException e) {
            store.recordReadWarning("Recent files could not be saved (" + e.getMessage() + ")");
        }
    }

    public static void save(SettingsStore store, List<Path> files) {
        try {
            store.updateDocument(SettingsStore.RECENT_FILES_FILE, root -> {
                writePaths(root, files);
                return null;
            });
        } catch (SettingsStore.SettingsException e) {
            store.recordReadWarning("Recent files could not be saved (" + e.getMessage() + ")");
        }
    }

    private static void writePaths(ObjectNode root, List<Path> files) {
        ArrayNode array = root.putArray("files");
        for (Path file : files) {
            if (file != null) {
                array.add(file.toAbsolutePath().normalize().toString());
            }
        }
    }

    private static List<Path> paths(JsonNode array) {
        if (array == null || !array.isArray()) {
            return List.of();
        }
        LinkedHashSet<Path> result = new LinkedHashSet<>();
        for (JsonNode entry : array) {
            if (!entry.isTextual()) {
                continue;
            }
            try {
                Path path = Path.of(entry.asText()).toAbsolutePath().normalize();
                if (Files.isRegularFile(path)) {
                    result.add(path);
                }
            } catch (RuntimeException ignored) {
                // Ignore malformed entries.
            }
        }
        List<Path> list = new ArrayList<>(result);
        return list.size() > MAX_ENTRIES ? List.copyOf(list.subList(0, MAX_ENTRIES)) : List.copyOf(list);
    }
}
