package net.weichware.jtable.storage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import net.weichware.jtable.config.StyleRulesJson;
import net.weichware.jtable.model.StyleRule;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Project-scoped settings stored as a single versioned JSON document inside
 * {@code _jtabular_settings_}. Display overrides are grouped by scope and owner; default
 * and object-scoped style rules live in the same document so they participate in project
 * working-copy transactions.
 */
public final class ProjectSettings {

    public static final int SCHEMA_VERSION = 1;
    public static final String DOCUMENT_KEY = "settings.json";
    public static final String TABLE = "_jtabular_settings_";
    public static final String CREATE_TABLE = "CREATE TABLE IF NOT EXISTS _jtabular_settings_ ("
            + "doc_key VARCHAR PRIMARY KEY, json_body CLOB NOT NULL)";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final List<String> DISPLAY_SCOPES = List.of("FILE", "TABLE", "VIEW", "COLUMN", "PIVOT");
    private static final Object WRITE_LOCK = new Object();

    private ProjectSettings() {
    }

    public record SettingEntry(String scope, String owner, String name, String value) {
    }

    /** Reads one scope/owner's setting map. */
    public static Map<String, String> readScope(Connection connection, String scope, String owner)
            throws SQLException {
        ObjectNode root = read(connection);
        Map<String, String> result = new LinkedHashMap<>();
        JsonNode values = root.path("display").path(scope).path(owner);
        if (values.isObject()) {
            values.fields().forEachRemaining(entry -> {
                if (entry.getValue().isTextual()) {
                    result.put(entry.getKey(), entry.getValue().asText());
                }
            });
        }
        return result;
    }

    /** Replaces one scope/owner's setting map. */
    public static void writeScope(Connection connection, String scope, String owner, Map<String, String> values)
            throws SQLException {
        synchronized (WRITE_LOCK) {
            ObjectNode root = read(connection);
            ObjectNode display = root.withObject("/display");
            ObjectNode target = scopeObject(scopeObject(display, scope), owner);
            target.removeAll();
            if (values != null) {
                values.forEach(target::put);
            }
            write(connection, root);
        }
    }

    public static String getSetting(Connection connection, String scope, String owner, String name)
            throws SQLException {
        JsonNode value = read(connection).path("display").path(scope).path(owner).get(name);
        return value != null && value.isTextual() ? value.asText() : null;
    }

    public static void putSetting(Connection connection, String scope, String owner, String name, String value)
            throws SQLException {
        synchronized (WRITE_LOCK) {
            ObjectNode root = read(connection);
            ObjectNode display = root.withObject("/display");
            scopeObject(scopeObject(display, scope), owner).put(name, value);
            write(connection, root);
        }
    }

    public static void deleteSetting(Connection connection, String scope, String owner, String name)
            throws SQLException {
        synchronized (WRITE_LOCK) {
            ObjectNode root = read(connection);
            JsonNode ownerNode = root.path("display").path(scope).path(owner);
            if (ownerNode instanceof ObjectNode values) {
                values.remove(name);
                if (values.isEmpty()) {
                    JsonNode scopeNode = root.path("display").path(scope);
                    if (scopeNode instanceof ObjectNode scopeObject) {
                        scopeObject.remove(owner);
                    }
                }
                write(connection, root);
            }
        }
    }

    /** Deletes every setting for one scope/owner. */
    public static void deleteScopeOwner(Connection connection, String scope, String owner) throws SQLException {
        synchronized (WRITE_LOCK) {
            ObjectNode root = read(connection);
            JsonNode scopeNode = root.path("display").path(scope);
            if (scopeNode instanceof ObjectNode object) {
                object.remove(owner);
                write(connection, root);
            }
        }
    }

    /** Deletes COLUMN-scope owners beginning with the supplied prefix. */
    public static void deleteColumnPrefix(Connection connection, String prefix) throws SQLException {
        synchronized (WRITE_LOCK) {
            ObjectNode root = read(connection);
            JsonNode columns = root.path("display").path("COLUMN");
            if (!(columns instanceof ObjectNode object)) {
                return;
            }
            List<String> matching = new ArrayList<>();
            object.fieldNames().forEachRemaining(owner -> {
                if (owner.startsWith(prefix)) {
                    matching.add(owner);
                }
            });
            if (!matching.isEmpty()) {
                matching.forEach(object::remove);
                write(connection, root);
            }
        }
    }

    public static Map<String, Map<String, String>> readColumnPrefix(Connection connection, String prefix)
            throws SQLException {
        Map<String, Map<String, String>> result = new LinkedHashMap<>();
        JsonNode columns = read(connection).path("display").path("COLUMN");
        if (!columns.isObject()) {
            return result;
        }
        var owners = columns.fields();
        while (owners.hasNext()) {
            var owner = owners.next();
            if (!owner.getKey().startsWith(prefix) || !owner.getValue().isObject()) {
                continue;
            }
            String column = owner.getKey().substring(prefix.length());
            Map<String, String> values = result.computeIfAbsent(column, ignored -> new LinkedHashMap<>());
            owner.getValue().fields().forEachRemaining(entry -> {
                if (entry.getValue().isTextual()) {
                    values.put(entry.getKey(), entry.getValue().asText());
                }
            });
        }
        return result;
    }

    public static List<SettingEntry> readAllSettings(Connection connection) throws SQLException {
        List<SettingEntry> result = new ArrayList<>();
        JsonNode display = read(connection).path("display");
        if (!display.isObject()) {
            return result;
        }
        var scopes = display.fields();
        while (scopes.hasNext()) {
            var scope = scopes.next();
            if (!scope.getValue().isObject()) {
                continue;
            }
            var owners = scope.getValue().fields();
            while (owners.hasNext()) {
                var owner = owners.next();
                if (!owner.getValue().isObject()) {
                    continue;
                }
                var values = owner.getValue().fields();
                while (values.hasNext()) {
                    var value = values.next();
                    if (value.getValue().isTextual()) {
                        result.add(new SettingEntry(scope.getKey(), owner.getKey(), value.getKey(),
                                value.getValue().asText()));
                    }
                }
            }
        }
        return result;
    }

    public static void replaceAllSettings(Connection connection, List<SettingEntry> entries) throws SQLException {
        synchronized (WRITE_LOCK) {
            ObjectNode root = read(connection);
            ObjectNode display = root.putObject("display");
            for (SettingEntry entry : entries) {
                scopeObject(scopeObject(display, entry.scope()), entry.owner()).put(entry.name(), entry.value());
            }
            write(connection, root);
        }
    }

    public static List<StyleRule> readRules(Connection connection, String ownerScope, String ownerId)
            throws SQLException {
        List<StyleRule> result = new ArrayList<>();
        for (StyleRule rule : StyleRulesJson.read(read(connection).path("styleRules"))) {
            if (ownerScope.equals(rule.ownerScope()) && ownerId.equals(rule.ownerId())) {
                result.add(rule);
            }
        }
        result.sort(Comparator.comparingInt(StyleRule::ordinal));
        return List.copyOf(result);
    }

    public static List<StyleRule> readEffectiveRules(Connection connection, String ownerScope, String ownerId)
            throws SQLException {
        List<StyleRule> own = readRules(connection, ownerScope, ownerId);
        if (!own.isEmpty()) {
            return own;
        }
        if ("DEFAULT".equals(ownerScope) && "DEFAULT".equals(ownerId)) {
            return own;
        }
        return readRules(connection, "DEFAULT", "DEFAULT");
    }

    public static void replaceRules(Connection connection, String ownerScope, String ownerId,
                                    List<StyleRule> rules) throws SQLException {
        synchronized (WRITE_LOCK) {
            ObjectNode root = read(connection);
            List<StyleRule> kept = new ArrayList<>();
            for (StyleRule rule : StyleRulesJson.read(root.path("styleRules"))) {
                if (!ownerScope.equals(rule.ownerScope()) || !ownerId.equals(rule.ownerId())) {
                    kept.add(rule);
                }
            }
            int ordinal = 0;
            if (rules != null) {
                for (StyleRule rule : rules) {
                    if (rule != null) {
                        kept.add(new StyleRule(ownerScope, ownerId, ordinal++, rule.columnName(), rule.operator(),
                                rule.literal1(), rule.literal2(), rule.fgArgb(), rule.bgArgb(),
                                rule.bold(), rule.italic()));
                    }
                }
            }
            root.set("styleRules", StyleRulesJson.write(kept));
            write(connection, root);
        }
    }

    public static void deleteRules(Connection connection, String ownerScope, String ownerId) throws SQLException {
        replaceRules(connection, ownerScope, ownerId, List.of());
    }

    public static List<StyleRule> readAllRules(Connection connection) throws SQLException {
        return StyleRulesJson.read(read(connection).path("styleRules"));
    }

    public static void replaceAllRules(Connection connection, List<StyleRule> rules) throws SQLException {
        synchronized (WRITE_LOCK) {
            ObjectNode root = read(connection);
            root.set("styleRules", StyleRulesJson.write(rules));
            write(connection, root);
        }
    }

    /** Reads a top-level JSON section whose entries are name-to-JSON-text values. */
    public static Map<String, String> readJsonSection(Connection connection, String section)
            throws SQLException {
        Map<String, String> result = new LinkedHashMap<>();
        JsonNode node = read(connection).path(section);
        if (node.isObject()) {
            node.fields().forEachRemaining(entry -> {
                if (entry.getValue().isTextual()) {
                    result.put(entry.getKey(), entry.getValue().asText());
                }
            });
        }
        return result;
    }

    /** Atomically reads, updates and writes a named JSON-text section in the project settings document. */
    public static void updateJsonSection(Connection connection, String section,
                                         Function<Map<String, String>, Map<String, String>> update)
            throws SQLException {
        synchronized (WRITE_LOCK) {
            ObjectNode root = read(connection);
            Map<String, String> current = new LinkedHashMap<>();
            JsonNode node = root.path(section);
            if (node.isObject()) {
                node.fields().forEachRemaining(entry -> {
                    if (entry.getValue().isTextual()) {
                        current.put(entry.getKey(), entry.getValue().asText());
                    }
                });
            }
            Map<String, String> updated = update.apply(current);
            ObjectNode sectionNode = root.putObject(section);
            if (updated != null) {
                updated.forEach(sectionNode::put);
            }
            write(connection, root);
        }
    }

    private static ObjectNode scopeObject(ObjectNode parent, String scope) {
        JsonNode existing = parent.get(scope);
        if (existing instanceof ObjectNode object) {
            return object;
        }
        return parent.putObject(scope);
    }

    private static ObjectNode read(Connection connection) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT json_body FROM " + TABLE + " WHERE doc_key = ?")) {
            ps.setString(1, DOCUMENT_KEY);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return emptyDocument();
                }
                String raw = rs.getString(1);
                JsonNode parsed;
                try {
                    parsed = MAPPER.readTree(raw);
                } catch (java.io.IOException e) {
                    throw new StorageException("Project settings document is not valid JSON: " + e.getMessage(), e);
                }
                if (!(parsed instanceof ObjectNode object)) {
                    throw new StorageException("Project settings document must be a JSON object");
                }
                int version = object.path("schemaVersion").asInt(-1);
                if (version > SCHEMA_VERSION) {
                    throw new StorageException("Project settings were written by a newer jtabular (schema version "
                            + version + ", supported " + SCHEMA_VERSION + ")");
                }
                if (version != SCHEMA_VERSION) {
                    throw new StorageException("Unsupported project settings schema version " + version);
                }
                return object;
            }
        }
    }

    private static void write(Connection connection, ObjectNode root) throws SQLException {
        root.put("schemaVersion", SCHEMA_VERSION);
        String raw;
        try {
            raw = MAPPER.writeValueAsString(root);
        } catch (java.io.IOException e) {
            throw new StorageException("Could not serialize project settings: " + e.getMessage(), e);
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "MERGE INTO " + TABLE + " (doc_key, json_body) KEY (doc_key) VALUES (?, ?)")) {
            ps.setString(1, DOCUMENT_KEY);
            ps.setString(2, raw);
            ps.executeUpdate();
        }
    }

    private static ObjectNode emptyDocument() {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("schemaVersion", SCHEMA_VERSION);
        ObjectNode display = root.putObject("display");
        for (String scope : DISPLAY_SCOPES) {
            display.putObject(scope);
        }
        root.putArray("styleRules");
        return root;
    }
}
