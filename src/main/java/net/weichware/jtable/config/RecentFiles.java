package net.weichware.jtable.config;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Recent project files stored as JSON in UI state ({@code settings.db}). Paths are
 * normalized, deduplicated and missing files are pruned on load.
 */
public final class RecentFiles {

    public static final int MAX_ENTRIES = 10;
    public static final String KEY = "recent_files";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private RecentFiles() {
    }

    public static List<Path> load(SettingsStore store) {
        return parse(store.getUiWithFallback(KEY, "[]").orElse("[]"));
    }

    /** Parses a recent-files JSON payload (used by the batched UI-state load). */
    public static List<Path> parse(String json) {
        List<String> raw;
        try {
            raw = MAPPER.readValue(json == null ? "[]" : json, new TypeReference<List<String>>() { });
        } catch (IOException | RuntimeException e) {
            raw = List.of();
        }
        LinkedHashSet<Path> result = new LinkedHashSet<>();
        for (String entry : raw) {
            try {
                Path path = Path.of(entry).toAbsolutePath().normalize();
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

    public static void add(SettingsStore store, Path file, List<Path> current) {
        Path normalized = file.toAbsolutePath().normalize();
        List<Path> updated = new ArrayList<>();
        updated.add(normalized);
        for (Path existing : current) {
            if (existing != null && !existing.toAbsolutePath().normalize().equals(normalized)) {
                updated.add(existing.toAbsolutePath().normalize());
            }
        }
        if (updated.size() > MAX_ENTRIES) {
            updated = new ArrayList<>(updated.subList(0, MAX_ENTRIES));
        }
        save(store, updated);
    }

    public static void save(SettingsStore store, List<Path> files) {
        List<String> strings = new ArrayList<>();
        for (Path file : files) {
            if (file != null) {
                strings.add(file.toAbsolutePath().normalize().toString());
            }
        }
        try {
            store.putUiBestEffort(KEY, MAPPER.writeValueAsString(strings));
        } catch (IOException e) {
            store.putUiBestEffort(KEY, "[]");
        }
    }
}
