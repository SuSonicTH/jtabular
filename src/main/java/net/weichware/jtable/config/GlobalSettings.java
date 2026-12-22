package net.weichware.jtable.config;

import net.weichware.jtable.model.StyleRule;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Effective global display defaults read from {@code settings.db}. Built-in defaults are
 * used for keys not explicitly stored. Reads fall back to built-ins with a warning if the
 * settings database cannot be opened.
 */
public final class GlobalSettings {

    private final Map<String, String> defaults;

    private GlobalSettings(Map<String, String> defaults) {
        this.defaults = Collections.unmodifiableMap(new LinkedHashMap<>(defaults));
    }

    /** Global display defaults and default style rules loaded in one connection. */
    public record Loaded(GlobalSettings settings, List<StyleRule> defaultRules) {
    }

    public static GlobalSettings load(SettingsStore store) {
        Map<String, String> stored = store.getScopeWithFallback(
                SettingsStore.SCOPE_GLOBAL, SettingsStore.OWNER_DEFAULT);
        return new GlobalSettings(DisplayDefaults.completeSnapshot(stored));
    }

    /**
     * Loads global display defaults and default style rules together in a single short-lived
     * connection, falling back to built-ins and no rules (with a warning) on read failure.
     */
    public static Loaded loadWithDefaultRules(SettingsStore store) {
        try {
            return store.query(connection -> new Loaded(
                    new GlobalSettings(DisplayDefaults.completeSnapshot(SettingsStore.readScope(
                            connection, SettingsStore.SCOPE_GLOBAL, SettingsStore.OWNER_DEFAULT))),
                    List.copyOf(net.weichware.jtable.storage.MetadataSchema.readRules(
                            connection, "DEFAULT", "DEFAULT"))));
        } catch (SettingsStore.SettingsException e) {
            store.recordReadWarning("Settings database could not be read; using built-in defaults ("
                    + e.getMessage() + ")");
            return new Loaded(new GlobalSettings(DisplayDefaults.completeSnapshot(Map.of())), List.of());
        }
    }

    /** Persists a complete global display-defaults map into settings.db. */
    public static void write(SettingsStore store, Map<String, String> values) {
        Map<String, String> complete = DisplayDefaults.completeSnapshot(values);
        for (String key : DisplayDefaults.BUILT_IN.keySet()) {
            store.put(SettingsStore.SCOPE_GLOBAL, SettingsStore.OWNER_DEFAULT, key,
                    complete.getOrDefault(key, DisplayDefaults.BUILT_IN.get(key)));
        }
    }

    public Map<String, String> defaults() {
        return defaults;
    }

    public String get(String key) {
        return defaults.getOrDefault(key, DisplayDefaults.BUILT_IN.get(key));
    }

    /** Snapshot of the global default style rules stored with owner_scope DEFAULT. */
    public static List<StyleRule> loadDefaultRules(SettingsStore store) {
        try {
            return store.query(connection -> net.weichware.jtable.storage.MetadataSchema.readRules(
                    connection, "DEFAULT", "DEFAULT"));
        } catch (SettingsStore.SettingsException e) {
            store.recordReadWarning("Settings database could not be read; using built-in defaults ("
                    + e.getMessage() + ")");
            return List.of();
        }
    }

    /** Replaces the global default style rule list in settings.db atomically. */
    public static void writeDefaultRules(SettingsStore store, List<StyleRule> rules) {
        List<StyleRule> normalized = net.weichware.jtable.model.StyleRuleValidator.normalize(
                "DEFAULT", "DEFAULT", rules);
        store.query(connection -> {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                net.weichware.jtable.storage.MetadataSchema.replaceRules(
                        connection, "DEFAULT", "DEFAULT", normalized);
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
    }

    private static Integer nullableInt(ResultSet rs, int index) throws SQLException {
        int value = rs.getInt(index);
        return rs.wasNull() ? null : value;
    }

    private static Boolean nullableBoolean(ResultSet rs, int index) throws SQLException {
        boolean value = rs.getBoolean(index);
        return rs.wasNull() ? null : value;
    }
}
