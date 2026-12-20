package net.weichware.jtable.views;

import net.weichware.jtable.model.SchemaIntrospector;
import net.weichware.jtable.model.TableRef;

/** Saved app-only view definition belonging to one base table. */
public record ViewDefinition(
        TableRef table,
        String name,
        String sqlText,
        String sourceMode,
        String builderJson,
        boolean isDefault) {

    public static final String MODE_BUILDER = "BUILDER";
    public static final String MODE_SQL = "SQL";

    public ViewDefinition {
        name = name == null ? "" : name;
        sqlText = sqlText == null ? "" : sqlText;
        sourceMode = sourceMode == null || sourceMode.isBlank() ? MODE_SQL : sourceMode;
        if (MODE_SQL.equals(sourceMode)) {
            builderJson = null;
        }
    }

    public boolean isBuilderMode() {
        return MODE_BUILDER.equals(sourceMode);
    }

    public boolean isSqlMode() {
        return MODE_SQL.equals(sourceMode);
    }

    public ViewDefinition withDefault(boolean value) {
        return new ViewDefinition(table, name, sqlText, sourceMode, builderJson, value);
    }

    /** Returns a user-facing validation error for a view name, or null when acceptable. */
    public static String validateName(String name) {
        if (name == null || name.trim().isEmpty()) {
            return "View name is required";
        }
        String trimmed = name.trim();
        if (SchemaIntrospector.isInternalName(trimmed)) {
            return "View names starting with _jtabular_ are reserved";
        }
        if ("Table".equalsIgnoreCase(trimmed)) {
            return "The view name \"Table\" is reserved for the base table picker entry";
        }
        if (trimmed.length() > 200) {
            return "View name is too long (maximum 200 characters)";
        }
        return null;
    }
}
