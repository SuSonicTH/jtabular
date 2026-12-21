package net.weichware.jtable.model;

import java.util.List;

/** H2 index definition for the table index manager and alter-table preservation. */
public record IndexInfo(String name, boolean unique, List<IndexColumn> columns, boolean primaryKey,
                        boolean generated, String indexType) {

    public IndexInfo {
        columns = columns == null ? List.of() : List.copyOf(columns);
        indexType = indexType == null ? "" : indexType;
    }

    public record IndexColumn(String columnName, boolean descending) {
        public String sqlDirection() {
            return descending ? "DESC" : "ASC";
        }
    }
}
