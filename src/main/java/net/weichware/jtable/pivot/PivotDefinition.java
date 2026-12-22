package net.weichware.jtable.pivot;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import net.weichware.jtable.model.SchemaIntrospector;
import net.weichware.jtable.model.TableRef;

/** Saved pivot definition: base table identity, source view (or base table), name and layout spec. */
public record PivotDefinition(TableRef table, String name, String sourceView, PivotSpec spec) {

    public PivotDefinition {
        name = name == null ? "" : name;
        sourceView = sourceView == null || sourceView.isBlank() ? null : sourceView.trim();
        spec = spec == null ? PivotSpec.empty() : spec;
    }

    public boolean usesBaseTable() {
        return sourceView == null;
    }

    public boolean usesView() {
        return sourceView != null;
    }

    public PivotDefinition withName(String newName) {
        return new PivotDefinition(table, newName, sourceView, spec);
    }

    public PivotDefinition withSourceView(String newSourceView) {
        return new PivotDefinition(table, name, newSourceView, spec);
    }

    public PivotDefinition withSpec(PivotSpec newSpec) {
        return new PivotDefinition(table, name, sourceView, newSpec == null ? PivotSpec.empty() : newSpec);
    }

    /** Returns a user-facing validation error for a pivot name, or null when acceptable. */
    public static String validateName(String name) {
        if (name == null || name.trim().isEmpty()) {
            return "Pivot name is required";
        }
        String trimmed = name.trim();
        if (SchemaIntrospector.isInternalName(trimmed)) {
            return "Pivot names starting with _jtabular_ are reserved";
        }
        if (trimmed.length() > 200) {
            return "Pivot name is too long (maximum 200 characters)";
        }
        return null;
    }

    /** Versioned JSON serialization for {@link PivotSpec}; newer versions are rejected explicitly. */
    public static final class Json {
        private static final ObjectMapper MAPPER = new ObjectMapper()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

        private Json() {
        }

        public static String toJson(PivotSpec spec) {
            try {
                return MAPPER.writeValueAsString(spec == null ? PivotSpec.empty() : spec);
            } catch (Exception e) {
                throw new IllegalArgumentException("Could not serialize pivot layout: " + e.getMessage(), e);
            }
        }

        public static PivotSpec fromJson(String json) {
            if (json == null || json.isBlank()) {
                throw new IllegalArgumentException("Pivot layout metadata is missing");
            }
            try {
                JsonNode tree = MAPPER.readTree(json);
                if (tree == null || !tree.isObject()) {
                    throw new IllegalArgumentException("Pivot layout metadata is not a JSON object");
                }
                JsonNode versionNode = tree.get("version");
                int version = versionNode == null || !versionNode.canConvertToInt()
                        ? PivotSpec.CURRENT_VERSION : versionNode.asInt();
                if (version > PivotSpec.CURRENT_VERSION) {
                    throw new IllegalArgumentException("Pivot layout was created by a newer jtabular "
                            + "(layout version " + version + ", supported " + PivotSpec.CURRENT_VERSION + ")");
                }
                PivotSpec spec = MAPPER.treeToValue(tree, PivotSpec.class);
                if (spec == null) {
                    throw new IllegalArgumentException("Pivot layout metadata is empty");
                }
                return spec;
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalArgumentException("Invalid pivot layout metadata: " + e.getMessage(), e);
            }
        }
    }
}
