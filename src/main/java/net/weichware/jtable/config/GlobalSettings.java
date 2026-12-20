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

    public static GlobalSettings load(SettingsStore store) {
        Map<String, String> stored = new LinkedHashMap<>();
        for (String key : DisplayDefaults.BUILT_IN.keySet()) {
            store.getWithFallback(SettingsStore.SCOPE_GLOBAL, SettingsStore.OWNER_DEFAULT, key,
                    DisplayDefaults.BUILT_IN.get(key)).ifPresent(value -> stored.put(key, value));
        }
        return new GlobalSettings(DisplayDefaults.completeSnapshot(stored));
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
            return store.query(connection -> {
                List<StyleRule> rules = new ArrayList<>();
                try (PreparedStatement ps = connection.prepareStatement(
                        "SELECT owner_scope, owner_id, ordinal, column_name, operator, literal1, literal2, "
                                + "fg_argb, bg_argb, bold, italic FROM _jtabular_style_rule_ "
                                + "WHERE owner_scope = 'DEFAULT' ORDER BY owner_id, ordinal");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        rules.add(new StyleRule(
                                rs.getString(1), rs.getString(2), rs.getInt(3), rs.getString(4),
                                rs.getString(5), rs.getString(6), rs.getString(7),
                                nullableInt(rs, 8), nullableInt(rs, 9),
                                nullableBoolean(rs, 10), nullableBoolean(rs, 11)));
                    }
                }
                return rules;
            });
        } catch (SettingsStore.SettingsException e) {
            return List.of();
        }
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
