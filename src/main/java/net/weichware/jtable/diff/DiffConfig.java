package net.weichware.jtable.diff;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import net.weichware.jtable.model.TableRef;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Complete versioned table-diff configuration. */
public record DiffConfig(
        DiffSource sourceA,
        DiffSource sourceB,
        List<DiffColumnRule> rules,
        DiffKeyResolution keyResolution,
        int version) {

    public static final int CURRENT_VERSION = 1;

    public DiffConfig {
        rules = rules == null ? List.of() : List.copyOf(rules);
        keyResolution = keyResolution == null ? DiffKeyResolution.REQUIRE_UNIQUE : keyResolution;
    }

    public DiffConfig withRules(List<DiffColumnRule> nextRules) {
        return new DiffConfig(sourceA, sourceB, nextRules, keyResolution, version);
    }

    public DiffConfig withKeyResolution(DiffKeyResolution next) {
        return new DiffConfig(sourceA, sourceB, rules, next, version);
    }

    public DiffConfig withSources(DiffSource a, DiffSource b) {
        return new DiffConfig(a, b, rules, keyResolution, version);
    }

    public List<DiffColumnRule> keyRules() {
        List<DiffColumnRule> result = new ArrayList<>();
        for (DiffColumnRule rule : rules) {
            if (rule.key() && rule.mapped() && !rule.ignored() && !rule.unimportant()) {
                result.add(rule);
            }
        }
        return List.copyOf(result);
    }

    /** Rules that form the key for the current key resolution. */
    public List<DiffColumnRule> effectiveKeyRules() {
        if (keyResolution == DiffKeyResolution.ALL_COMPARED_COLUMNS) {
            List<DiffColumnRule> result = new ArrayList<>();
            for (DiffColumnRule rule : rules) {
                if (rule.mapped() && rule.important()) {
                    result.add(rule);
                }
            }
            return List.copyOf(result);
        }
        return keyRules();
    }

    /** Display columns are non-ignored rules in configuration order. */
    public List<DiffColumnRule> displayRules() {
        List<DiffColumnRule> result = new ArrayList<>();
        for (DiffColumnRule rule : rules) {
            if (!rule.ignored()) {
                result.add(rule);
            }
        }
        return List.copyOf(result);
    }

    public boolean sameStructure(DiffConfig other) {
        if (other == null || !Objects.equals(sourceA, other.sourceA)
                || !Objects.equals(sourceB, other.sourceB)
                || keyResolution != other.keyResolution || version != other.version
                || rules.size() != other.rules.size()) {
            return false;
        }
        for (int i = 0; i < rules.size(); i++) {
            if (!rules.get(i).sameStructure(other.rules.get(i))) {
                return false;
            }
        }
        return true;
    }

    /** JSON codec. Newer format versions are rejected explicitly. */
    public static final class Json {
        private static final ObjectMapper MAPPER = new ObjectMapper();

        private Json() {
        }

        public static String toJson(DiffConfig config) {
            try {
                return MAPPER.writeValueAsString(toNode(config));
            } catch (Exception e) {
                throw new IllegalArgumentException("Could not serialize diff configuration: " + e.getMessage(), e);
            }
        }

        public static ObjectNode toNode(DiffConfig config) {
            ObjectNode root = MAPPER.createObjectNode();
            root.put("version", config.version());
            root.set("sourceA", sourceNode(config.sourceA()));
            root.set("sourceB", sourceNode(config.sourceB()));
            root.put("keyResolution", config.keyResolution().name());
            ArrayNode array = root.putArray("rules");
            for (DiffColumnRule rule : config.rules()) {
                ObjectNode node = array.addObject();
                if (rule.columnA() != null) {
                    node.put("columnA", rule.columnA());
                } else {
                    node.putNull("columnA");
                }
                if (rule.columnB() != null) {
                    node.put("columnB", rule.columnB());
                } else {
                    node.putNull("columnB");
                }
                node.put("ignored", rule.ignored());
                node.put("unimportant", rule.unimportant());
                node.put("key", rule.key());
                node.put("mode", rule.mode().name());
                node.put("absoluteTolerance", rule.effectiveAbsoluteTolerance());
                node.put("relativeTolerance", rule.effectiveRelativeTolerance());
                node.put("blankEqualsNull", rule.blankEqualsNull());
                if (rule.newColumn()) {
                    node.put("newColumn", true);
                }
            }
            return root;
        }

        private static ObjectNode sourceNode(DiffSource source) {
            ObjectNode node = MAPPER.createObjectNode();
            node.put("schema", source.table().schema());
            node.put("table", source.table().name());
            if (source.viewName() == null) {
                node.putNull("view");
            } else {
                node.put("view", source.viewName());
            }
            return node;
        }

        public static DiffConfig fromJson(String json) {
            if (json == null || json.isBlank()) {
                throw new IllegalArgumentException("Diff configuration metadata is missing");
            }
            try {
                JsonNode tree = MAPPER.readTree(json);
                if (tree == null || !tree.isObject()) {
                    throw new IllegalArgumentException("Diff configuration metadata is not a JSON object");
                }
                JsonNode versionNode = tree.get("version");
                if (versionNode != null && !versionNode.isNull()) {
                    if (!versionNode.canConvertToInt()) {
                        throw new IllegalArgumentException("Invalid diff configuration version");
                    }
                    int version = versionNode.asInt();
                    if (version > CURRENT_VERSION) {
                        throw new IllegalArgumentException("Diff configuration was created by a newer jtabular "
                                + "(config version " + version + ", supported " + CURRENT_VERSION + ")");
                    }
                    if (version < 1) {
                        throw new IllegalArgumentException("Invalid diff configuration version " + version);
                    }
                }
                return fromNode(tree);
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalArgumentException("Invalid diff configuration metadata: " + e.getMessage(), e);
            }
        }

        public static DiffConfig fromNode(JsonNode tree) {
            if (tree == null || !tree.isObject()) {
                throw new IllegalArgumentException("Diff configuration is not a JSON object");
            }
            JsonNode versionNode = tree.get("version");
            int version = versionNode == null || versionNode.isNull() ? CURRENT_VERSION
                    : versionNode.canConvertToInt() ? versionNode.asInt() : -1;
            if (version < 1) {
                throw new IllegalArgumentException("Invalid diff configuration version " + version);
            }
            if (version > CURRENT_VERSION) {
                throw new IllegalArgumentException("Diff configuration was created by a newer jtabular "
                        + "(config version " + version + ", supported " + CURRENT_VERSION + ")");
            }
            DiffSource a = readSource(tree.get("sourceA"), "A");
            DiffSource b = readSource(tree.get("sourceB"), "B");
            DiffKeyResolution resolution;
            try {
                resolution = DiffKeyResolution.valueOf(tree.path("keyResolution")
                        .asText(DiffKeyResolution.REQUIRE_UNIQUE.name()).trim().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Invalid key resolution: "
                        + tree.path("keyResolution").asText(""));
            }
            JsonNode rulesNode = tree.get("rules");
            if (rulesNode == null || !rulesNode.isArray()) {
                throw new IllegalArgumentException("Diff configuration rules must be an array");
            }
            List<DiffColumnRule> rules = new ArrayList<>();
            for (JsonNode node : rulesNode) {
                if (!node.isObject()) {
                    throw new IllegalArgumentException("Diff column rule must be a JSON object");
                }
                String columnA = nullableText(node.get("columnA"));
                String columnB = nullableText(node.get("columnB"));
                boolean ignored = booleanField(node, "ignored", false);
                boolean unimportant = booleanField(node, "unimportant", false);
                boolean key = booleanField(node, "key", false);
                boolean blank = booleanField(node, "blankEqualsNull", false);
                boolean newColumn = booleanField(node, "newColumn", false);
                DiffMatchMode mode;
                try {
                    String modeText = node.path("mode").asText(DiffMatchMode.EXACT.name());
                    mode = DiffMatchMode.valueOf(modeText.trim().toUpperCase(java.util.Locale.ROOT));
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("Invalid match mode: " + node.path("mode").asText(""));
                }
                BigDecimal abs = decimalField(node.get("absoluteTolerance"), "absoluteTolerance");
                BigDecimal rel = decimalField(node.get("relativeTolerance"), "relativeTolerance");
                rules.add(new DiffColumnRule(columnA, columnB, ignored, unimportant, key, mode, abs, rel,
                        blank, newColumn));
            }
            return new DiffConfig(a, b, rules, resolution, version);
        }

        private static DiffSource readSource(JsonNode node, String side) {
            if (node == null || !node.isObject()) {
                throw new IllegalArgumentException("Diff source " + side + " is required");
            }
            String schema = textField(node, "schema", "PUBLIC");
            String table = textField(node, "table", null);
            if (table == null || table.isBlank()) {
                throw new IllegalArgumentException("Diff source " + side + " table is required");
            }
            String view = nullableText(node.get("view"));
            return new DiffSource(new TableRef(schema, table), view);
        }

        private static String textField(JsonNode node, String field, String fallback) {
            JsonNode value = node.get(field);
            if (value == null || value.isNull()) {
                return fallback;
            }
            if (!value.isTextual()) {
                throw new IllegalArgumentException("Field " + field + " must be text");
            }
            return value.asText();
        }

        private static String nullableText(JsonNode node) {
            if (node == null || node.isNull()) {
                return null;
            }
            if (!node.isTextual()) {
                throw new IllegalArgumentException("Column names must be text or null");
            }
            String value = node.asText();
            return value.isBlank() ? null : value.trim();
        }

        private static boolean booleanField(JsonNode node, String field, boolean fallback) {
            JsonNode value = node.get(field);
            if (value == null || value.isNull()) {
                return fallback;
            }
            if (!value.isBoolean()) {
                throw new IllegalArgumentException("Field " + field + " must be a boolean");
            }
            return value.asBoolean();
        }

        private static BigDecimal decimalField(JsonNode node, String field) {
            if (node == null || node.isNull()) {
                return BigDecimal.ZERO;
            }
            if (!node.isNumber() && !node.isTextual()) {
                throw new IllegalArgumentException("Field " + field + " must be a number");
            }
            String text = node.asText().trim();
            if (text.isEmpty()) {
                return BigDecimal.ZERO;
            }
            try {
                return new BigDecimal(text);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Field " + field + " must be a finite number: " + text);
            }
        }
    }
}
