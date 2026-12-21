package net.weichware.jtable.model;

import java.util.List;

/**
 * Desired table structure for the modify-table dialog/service: existing columns are
 * identified by their exact source name (null for newly added columns), with a new name,
 * SQL type, nullability, primary-key membership and identity flag.
 */
public record TableModification(TableRef original, String newTableName, List<ColumnDef> columns) {

    public TableModification {
        newTableName = newTableName == null ? "" : newTableName.trim();
        columns = columns == null ? List.of() : List.copyOf(columns);
    }

    public record ColumnDef(String sourceName, String name, String typeSql, boolean nullable,
                            boolean primaryKey, boolean identity, int primaryKeyOrder) {
        public ColumnDef {
            sourceName = sourceName == null || sourceName.isBlank() ? null : sourceName;
            name = name == null ? "" : name.trim();
            typeSql = typeSql == null ? "" : typeSql.trim();
            if (primaryKeyOrder < 0) {
                primaryKeyOrder = 0;
            }
        }

        /** Convenience constructor with primary-key order handled by column-list position. */
        public ColumnDef(String sourceName, String name, String typeSql, boolean nullable,
                         boolean primaryKey, boolean identity) {
            this(sourceName, name, typeSql, nullable, primaryKey, identity, 0);
        }

        public boolean isNew() {
            return sourceName == null;
        }
    }
}
