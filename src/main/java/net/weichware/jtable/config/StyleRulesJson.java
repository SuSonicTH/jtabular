package net.weichware.jtable.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import net.weichware.jtable.model.StyleRule;

import java.util.ArrayList;
import java.util.List;

/** JSON representation of ordered conditional style rules. */
public final class StyleRulesJson {

    private StyleRulesJson() {
    }

    public static ArrayNode write(List<StyleRule> rules) {
        ArrayNode array = JsonDocumentStore.MAPPER.createArrayNode();
        if (rules == null) {
            return array;
        }
        for (StyleRule rule : rules) {
            if (rule == null) {
                continue;
            }
            ObjectNode node = array.addObject();
            putNullableText(node, "ownerScope", rule.ownerScope());
            putNullableText(node, "ownerId", rule.ownerId());
            node.put("ordinal", rule.ordinal());
            node.put("columnName", rule.columnName());
            node.put("operator", rule.operator());
            putNullableText(node, "literal1", rule.literal1());
            putNullableText(node, "literal2", rule.literal2());
            putNullable(node, "fgArgb", rule.fgArgb());
            putNullable(node, "bgArgb", rule.bgArgb());
            putNullable(node, "bold", rule.bold());
            putNullable(node, "italic", rule.italic());
        }
        return array;
    }

    public static List<StyleRule> read(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw new SettingsStore.SettingsException("Style rules must be a JSON array");
        }
        List<StyleRule> rules = new ArrayList<>();
        for (JsonNode entry : node) {
            if (!entry.isObject()) {
                throw new SettingsStore.SettingsException("Style rule entries must be JSON objects");
            }
            String column = text(entry, "columnName", true);
            String operator = text(entry, "operator", true);
            rules.add(new StyleRule(
                    text(entry, "ownerScope", false),
                    text(entry, "ownerId", false),
                    entry.path("ordinal").asInt(rules.size()),
                    column, operator,
                    text(entry, "literal1", false),
                    text(entry, "literal2", false),
                    nullableInt(entry, "fgArgb"),
                    nullableInt(entry, "bgArgb"),
                    nullableBoolean(entry, "bold"),
                    nullableBoolean(entry, "italic")));
        }
        return List.copyOf(rules);
    }

    private static String text(JsonNode node, String field, boolean required) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            if (required) {
                throw new SettingsStore.SettingsException("Style rule is missing " + field);
            }
            return null;
        }
        if (!value.isTextual()) {
            throw new SettingsStore.SettingsException("Style rule field " + field + " must be a string");
        }
        return value.asText();
    }

    private static Integer nullableInt(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.canConvertToInt()) {
            throw new SettingsStore.SettingsException("Style rule field " + field + " must be an integer");
        }
        return value.asInt();
    }

    private static Boolean nullableBoolean(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isBoolean()) {
            throw new SettingsStore.SettingsException("Style rule field " + field + " must be a boolean");
        }
        return value.asBoolean();
    }

    private static void putNullableText(ObjectNode node, String field, String value) {
        if (value == null) {
            node.putNull(field);
        } else {
            node.put(field, value);
        }
    }

    private static void putNullable(ObjectNode node, String field, Object value) {
        if (value == null) {
            node.putNull(field);
        } else if (value instanceof Integer number) {
            node.put(field, number);
        } else if (value instanceof Boolean bool) {
            node.put(field, bool);
        }
    }
}
