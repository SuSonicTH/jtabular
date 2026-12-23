package net.weichware.jtable.query;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import net.weichware.jtable.config.SettingsStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * SQL console history persisted in {@code settings.db}. SQL text is stored verbatim
 * (newest first, capped) and never logged at INFO/DEBUG levels.
 */
public final class SqlHistory {

    private static final Logger LOG = LoggerFactory.getLogger(SqlHistory.class);
    public static final String SCOPE = "SQL_HISTORY";
    public static final String OWNER = SettingsStore.OWNER_MAIN;
    public static final String KEY = "entries";
    public static final int MAX_ENTRIES = 50;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<List<String>> LIST_TYPE = new TypeReference<>() {
    };

    private SqlHistory() {
    }

    /** Loads history newest first; unreadable/corrupt history returns an empty list. */
    public static List<String> load(SettingsStore store) {
        if (store == null) {
            return List.of();
        }
        try {
            Optional<String> raw = store.get(SCOPE, OWNER, KEY);
            if (raw.isEmpty() || raw.get().isBlank()) {
                return List.of();
            }
            List<String> entries = MAPPER.readValue(raw.get(), LIST_TYPE);
            if (entries == null) {
                return List.of();
            }
            java.util.LinkedHashSet<String> unique = new java.util.LinkedHashSet<>();
            for (String entry : entries) {
                if (entry != null && !entry.isBlank()) {
                    unique.add(entry);
                }
            }
            return unique.stream().limit(MAX_ENTRIES).toList();
        } catch (SettingsStore.SettingsException e) {
            LOG.warn("SQL history could not be read: {}", e.getMessage());
            return List.of();
        } catch (Exception e) {
            LOG.warn("SQL history is unreadable and was ignored: {}", e.getClass().getSimpleName());
            return List.of();
        }
    }

    /** Records one executed script, newest first. Best effort; never throws. */
    public static boolean record(SettingsStore store, String sql) {
        if (store == null || sql == null || sql.isBlank()) {
            return false;
        }
        try {
            List<String> entries = new ArrayList<>();
            entries.add(sql);
            for (String existing : load(store)) {
                if (!existing.equals(sql)) {
                    entries.add(existing);
                }
            }
            if (entries.size() > MAX_ENTRIES) {
                entries = new ArrayList<>(entries.subList(0, MAX_ENTRIES));
            }
            store.put(SCOPE, OWNER, KEY, MAPPER.writeValueAsString(entries));
            return true;
        } catch (SettingsStore.SettingsException e) {
            LOG.warn("SQL history could not be saved: {}", e.getMessage());
            return false;
        } catch (Exception e) {
            LOG.warn("SQL history could not be saved: {}", e.getClass().getSimpleName());
            return false;
        }
    }

    /** Clears persisted history. Best effort; never throws. */
    public static boolean clear(SettingsStore store) {
        if (store == null) {
            return false;
        }
        try {
            store.delete(SCOPE, OWNER, KEY);
            return true;
        } catch (SettingsStore.SettingsException e) {
            LOG.warn("SQL history could not be cleared: {}", e.getMessage());
            return false;
        }
    }
}
