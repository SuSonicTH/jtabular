package net.weichware.jtable.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import net.weichware.jtable.model.StyleRule;
import net.weichware.jtable.model.StyleRuleValidator;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * JSON-backed configuration store. General preferences, display defaults, default style
 * rules and window/UI state live in {@code settings.json}; feature data uses separate
 * versioned documents through the shared {@link JsonDocumentStore}.
 */
public final class SettingsStore implements AutoCloseable {

    public static final int SCHEMA_VERSION = 1;
    public static final String SETTINGS_FILE = "settings.json";
    public static final String CONNECTIONS_FILE = "connections.json";
    public static final String SECRETS_FILE = "secrets.json";
    public static final String DRIVERS_FILE = "state/drivers.json";
    public static final String SQL_HISTORY_FILE = "state/sql-history.json";
    public static final String RECENT_FILES_FILE = "state/recent-files.json";

    private final ConfigLocator config;
    private final JsonDocumentStore documents;
    private final AtomicReference<String> lastReadWarning = new AtomicReference<>();
    private volatile String degradedReason;

    public SettingsStore(ConfigLocator config) {
        this.config = config;
        this.documents = new JsonDocumentStore(config.configDir());
    }

    /** Creates the config directory and validates or creates the main settings document. */
    public void initialize() {
        documents.initialize();
        documents.read(SETTINGS_FILE, SCHEMA_VERSION).orElse(null);
        documents.update(SETTINGS_FILE, SCHEMA_VERSION, document -> document);
    }

    public ConfigLocator config() {
        return config;
    }

    public JsonDocumentStore documents() {
        return documents;
    }

    /** Marks the store as permanently degraded for this session (built-in defaults only). */
    public void markDegraded(String reason) {
        this.degradedReason = reason == null ? "settings storage unavailable" : reason;
    }

    public boolean isDegraded() {
        return degradedReason != null;
    }

    public String degradedReason() {
        return degradedReason;
    }

    public Optional<String> drainReadWarning() {
        return Optional.ofNullable(lastReadWarning.getAndSet(null));
    }

    /** Records a user-visible read-fallback warning (deduplicated against the last warning). */
    public void recordReadWarning(String warning) {
        lastReadWarning.set(warning);
    }

    /** Reads the main settings document, returning built-in defaults and recording a warning on failure. */
    public ObjectNode readSettingsWithFallback() {
        if (isDegraded()) {
            return newEmptySettings();
        }
        try {
            return documents.read(SETTINGS_FILE, SCHEMA_VERSION)
                    .orElseGet(() -> newEmptySettings());
        } catch (SettingsException e) {
            recordReadWarning("Settings could not be read; using built-in defaults (" + e.getMessage() + ")");
            return newEmptySettings();
        }
    }

    /** Reads the main settings document; failures are reported rather than hidden. */
    public ObjectNode readSettings() {
        if (isDegraded()) {
            return newEmptySettings();
        }
        return documents.read(SETTINGS_FILE, SCHEMA_VERSION).orElseGet(this::newEmptySettings);
    }

    /** Atomically updates the main settings document. */
    public <T> T updateSettings(Function<ObjectNode, T> update) {
        if (isDegraded()) {
            throw new SettingsException("Settings storage is unavailable: " + degradedReason);
        }
        return documents.update(SETTINGS_FILE, SCHEMA_VERSION, update);
    }

    public Map<String, String> loadDisplayDefaults() {
        ObjectNode root = readSettingsWithFallback();
        Map<String, String> values = new LinkedHashMap<>();
        JsonNode node = root.path("displayDefaults");
        if (node.isObject()) {
            node.fields().forEachRemaining(entry -> {
                if (entry.getValue().isTextual()) {
                    values.put(entry.getKey(), entry.getValue().asText());
                }
            });
        }
        return values;
    }

    public void saveDisplayDefaults(Map<String, String> values) {
        updateSettings(root -> {
            ObjectNode target = root.putObject("displayDefaults");
            values.forEach(target::put);
            return null;
        });
    }

    public List<StyleRule> loadDefaultRules() {
        ObjectNode root = readSettingsWithFallback();
        try {
            return readRules(root.get("defaultStyleRules"));
        } catch (RuntimeException e) {
            recordReadWarning("Default style rules could not be read and were ignored (" + e.getMessage() + ")");
            return List.of();
        }
    }

    public void saveDefaultRules(List<StyleRule> rules) {
        List<StyleRule> normalized = StyleRuleValidator.normalize("DEFAULT", "DEFAULT", rules);
        updateSettings(root -> {
            root.set("defaultStyleRules", StyleRulesJson.write(normalized));
            return null;
        });
    }

    /** UI state stored under the {@code ui} object of settings.json. */
    public Map<String, String> loadUiState() {
        ObjectNode root = readSettingsWithFallback();
        Map<String, String> values = new LinkedHashMap<>();
        JsonNode ui = root.path("ui");
        if (ui.isObject()) {
            ui.fields().forEachRemaining(entry -> {
                if (entry.getValue().isTextual()) {
                    values.put(entry.getKey(), entry.getValue().asText());
                }
            });
        }
        return values;
    }

    public Optional<String> getUi(String name) {
        if (name == null) {
            return Optional.empty();
        }
        try {
            JsonNode value = readSettings().path("ui").path(name);
            return value.isTextual() ? Optional.of(value.asText()) : Optional.empty();
        } catch (SettingsException e) {
            recordReadWarning("Settings could not be read; using built-in defaults (" + e.getMessage() + ")");
            return Optional.empty();
        }
    }

    /** Best-effort UI-state write; failures are logged and never abort the UI action. */
    public boolean putUiBestEffort(String name, String value) {
        if (name == null || name.isBlank()) {
            return false;
        }
        try {
            updateSettings(root -> {
                JsonNode uiNode = root.get("ui");
                ObjectNode ui = uiNode != null && uiNode.isObject()
                        ? (ObjectNode) uiNode : root.putObject("ui");
                if (value == null) {
                    ui.remove(name);
                } else {
                    ui.put(name, value);
                }
                return null;
            });
            return true;
        } catch (SettingsException e) {
            lastReadWarning.set("Could not persist UI state '" + name + "': " + e.getMessage());
            return false;
        }
    }

    /** Updates one UI value based on the freshly reread document under the document lock. */
    public boolean updateUiBestEffort(String name, Function<Optional<String>, Optional<String>> update) {
        if (name == null || name.isBlank()) {
            return false;
        }
        try {
            updateSettings(root -> {
                JsonNode uiNode = root.get("ui");
                ObjectNode ui = uiNode != null && uiNode.isObject()
                        ? (ObjectNode) uiNode : root.putObject("ui");
                JsonNode current = ui.get(name);
                Optional<String> currentValue = current != null && current.isTextual()
                        ? Optional.of(current.asText()) : Optional.empty();
                Optional<String> replacement = update.apply(currentValue);
                if (replacement.isPresent()) {
                    ui.put(name, replacement.get());
                } else {
                    ui.remove(name);
                }
                return null;
            });
            return true;
        } catch (SettingsException e) {
            lastReadWarning.set("Could not persist UI state '" + name + "': " + e.getMessage());
            return false;
        }
    }

    public ObjectNode readDocument(String relativePath) {
        return documents.read(relativePath, SCHEMA_VERSION)
                .orElseGet(() -> newEmptyDocument());
    }

    public Optional<ObjectNode> findDocument(String relativePath) {
        return documents.read(relativePath, SCHEMA_VERSION);
    }

    public <T> T updateDocument(String relativePath, Function<ObjectNode, T> update) {
        return documents.update(relativePath, SCHEMA_VERSION, update);
    }

    private ObjectNode newEmptySettings() {
        return newEmptyDocument();
    }

    private static ObjectNode newEmptyDocument() {
        return JsonDocumentStore.MAPPER.createObjectNode().put("schemaVersion", SCHEMA_VERSION);
    }

    private static List<StyleRule> readRules(JsonNode node) {
        return StyleRulesJson.read(node);
    }

    @Override
    public void close() {
        // Operations use short-lived file handles and require no close.
    }

    /** Unchecked settings failure with a user-presentable message. */
    public static final class SettingsException extends RuntimeException {
        public SettingsException(String message) {
            super(message);
        }

        public SettingsException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
