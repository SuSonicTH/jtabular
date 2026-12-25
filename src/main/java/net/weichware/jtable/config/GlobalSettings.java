package net.weichware.jtable.config;

import net.weichware.jtable.model.StyleRule;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Effective global display defaults and default style rules. Built-in defaults fill keys
 * not explicitly present in {@code settings.json}.
 */
public final class GlobalSettings {

    private final Map<String, String> defaults;

    private GlobalSettings(Map<String, String> defaults) {
        this.defaults = Collections.unmodifiableMap(new LinkedHashMap<>(defaults));
    }

    /** Global display defaults and default style rules loaded together. */
    public record Loaded(GlobalSettings settings, List<StyleRule> defaultRules) {
    }

    public static GlobalSettings load(SettingsStore store) {
        return new GlobalSettings(DisplayDefaults.completeSnapshot(store.loadDisplayDefaults()));
    }

    public static Loaded loadWithDefaultRules(SettingsStore store) {
        return new Loaded(new GlobalSettings(DisplayDefaults.completeSnapshot(store.loadDisplayDefaults())),
                store.loadDefaultRules());
    }

    public static void write(SettingsStore store, Map<String, String> values) {
        Map<String, String> complete = DisplayDefaults.completeSnapshot(values);
        store.saveDisplayDefaults(complete);
    }

    public Map<String, String> defaults() {
        return defaults;
    }

    public String get(String key) {
        return defaults.getOrDefault(key, DisplayDefaults.BUILT_IN.get(key));
    }

    public static List<StyleRule> loadDefaultRules(SettingsStore store) {
        return store.loadDefaultRules();
    }

    public static void writeDefaultRules(SettingsStore store, List<StyleRule> rules) {
        store.saveDefaultRules(rules);
    }
}
