package net.weichware.jtable.diff;

import net.weichware.jtable.model.TableRef;

/** One comparison input: a base table with an optional saved view name. */
public record DiffSource(TableRef table, String viewName) {

    public DiffSource {
        if (table == null) {
            throw new IllegalArgumentException("Diff source table is required");
        }
        viewName = viewName == null || viewName.isBlank() ? null : viewName.trim();
    }

    public boolean usesView() {
        return viewName != null;
    }

    public String displayName() {
        return viewName == null ? table.displayName() : table.displayName() + " / " + viewName;
    }

    public static DiffSource table(TableRef table) {
        return new DiffSource(table, null);
    }

    public static DiffSource view(TableRef table, String viewName) {
        return new DiffSource(table, viewName);
    }
}
