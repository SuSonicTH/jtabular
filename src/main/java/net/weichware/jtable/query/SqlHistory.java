package net.weichware.jtable.query;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import net.weichware.jtable.config.SettingsStore;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * SQL console history stored in {@code state/sql-history.json} (newest first, capped).
 * SQL text is stored verbatim and never logged at INFO/DEBUG levels.
 */
public final class SqlHistory {

    public static final int MAX_ENTRIES = 50;

    private SqlHistory() {
    }

    /** Loads history newest first; unreadable/corrupt history returns an empty list. */
    public static List<String> load(SettingsStore store) {
        if (store == null) {
            return List.of();
        }
        try {
            JsonNode entries = store.readDocument(SettingsStore.SQL_HISTORY_FILE).path("entries");
            if (!entries.isArray()) {
                return List.of();
            }
            LinkedHashSet<String> unique = new LinkedHashSet<>();
            for (JsonNode entry : entries) {
                if (entry.isTextual() && !entry.asText().isBlank()) {
                    unique.add(entry.asText());
                }
            }
            return unique.stream().limit(MAX_ENTRIES).toList();
        } catch (SettingsStore.SettingsException e) {
            store.recordReadWarning("SQL history could not be read: " + e.getMessage());
            return List.of();
        }
    }

    /** Records one executed script, newest first. Best effort; never throws. */
    public static boolean record(SettingsStore store, String sql) {
        if (store == null || sql == null || sql.isBlank()) {
            return false;
        }
        try {
            store.updateDocument(SettingsStore.SQL_HISTORY_FILE, root -> {
                JsonNode existing = root.path("entries");
                List<String> entries = new ArrayList<>();
                entries.add(sql);
                if (existing.isArray()) {
                    for (JsonNode node : existing) {
                        if (node.isTextual() && !node.asText().isBlank() && !node.asText().equals(sql)) {
                            entries.add(node.asText());
                        }
                    }
                }
                ArrayNode array = root.putArray("entries");
                entries.stream().limit(MAX_ENTRIES).forEach(array::add);
                return null;
            });
            return true;
        } catch (SettingsStore.SettingsException e) {
            store.recordReadWarning("SQL history could not be saved: " + e.getMessage());
            return false;
        }
    }

    /** Clears persisted history. Best effort; never throws. */
    public static boolean clear(SettingsStore store) {
        if (store == null) {
            return false;
        }
        try {
            store.updateDocument(SettingsStore.SQL_HISTORY_FILE, root -> {
                ObjectNode node = root;
                node.putArray("entries");
                return null;
            });
            return true;
        } catch (SettingsStore.SettingsException e) {
            store.recordReadWarning("SQL history could not be cleared: " + e.getMessage());
            return false;
        }
    }
}
