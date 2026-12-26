package net.weichware.jtable.diff;

import net.weichware.jtable.model.SchemaIntrospector;
import net.weichware.jtable.model.TableRef;

/** Saved table-diff definition anchored to Table A with a unique name. */
public record DiffDefinition(TableRef tableA, String name, DiffConfig config) {

    public static final int MAX_NAME_LENGTH = 200;

    public DiffDefinition {
        name = name == null ? "" : name;
        if (tableA == null) {
            throw new IllegalArgumentException("Diff definition Table A is required");
        }
    }

    public DiffDefinition withName(String newName) {
        return new DiffDefinition(tableA, newName, config);
    }

    public DiffDefinition withConfig(DiffConfig newConfig) {
        return new DiffDefinition(tableA, name, newConfig);
    }

    /** Returns a user-facing validation error for a diff definition name, or null when acceptable. */
    public static String validateName(String name) {
        if (name == null || name.trim().isEmpty()) {
            return "Diff definition name is required";
        }
        String trimmed = name.trim();
        if (SchemaIntrospector.isInternalName(trimmed)) {
            return "Diff definition names starting with _jtabular_ are reserved";
        }
        if (trimmed.length() > MAX_NAME_LENGTH) {
            return "Diff definition name is too long (maximum " + MAX_NAME_LENGTH + " characters)";
        }
        return null;
    }
}
