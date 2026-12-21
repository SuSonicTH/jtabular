package net.weichware.jtable.foreign;

import java.util.List;

/** Foreign import selection: one or more source tables with target names and column mappings. */
public record ForeignImportConfig(List<ForeignTableSpec> tables) {
    public ForeignImportConfig {
        tables = tables == null ? List.of() : List.copyOf(tables);
    }

    public record ForeignTableSpec(String sourceSchema, String sourceTable, String targetTable,
                                   List<ForeignColumnSpec> columns) {
        public ForeignTableSpec {
            sourceSchema = sourceSchema == null ? "" : sourceSchema;
            sourceTable = sourceTable == null ? "" : sourceTable;
            targetTable = targetTable == null ? "" : targetTable.trim();
            columns = columns == null ? List.of() : List.copyOf(columns);
        }
    }

    public record ForeignColumnSpec(String sourceName, String targetName, String targetType) {
        public ForeignColumnSpec {
            sourceName = sourceName == null ? "" : sourceName;
            targetName = targetName == null ? "" : targetName.trim();
            targetType = targetType == null ? "" : targetType.trim();
        }
    }
}
