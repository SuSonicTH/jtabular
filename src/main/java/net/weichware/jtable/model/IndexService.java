package net.weichware.jtable.model;

import net.weichware.jtable.storage.SqlIdentifiers;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Index metadata listing, creation and removal for base tables. User-created index names are
 * validated and quoted; non-PK indexes reveal their column order and ASC/DESC direction so
 * alter-table copy/swap can recreate them.
 */
public final class IndexService {

    public record CreateSpec(String name, boolean unique, List<IndexInfo.IndexColumn> columns) {
        public CreateSpec {
            name = name == null ? "" : name.trim();
            columns = columns == null ? List.of() : List.copyOf(columns);
        }
    }

    public static class IndexException extends RuntimeException {
        private final boolean partialState;

        public IndexException(String message) {
            this(message, false, null);
        }

        public IndexException(String message, boolean partialState, Throwable cause) {
            super(message, cause);
            this.partialState = partialState;
        }

        public boolean partialState() {
            return partialState;
        }
    }

    private IndexService() {
    }

    public static List<IndexInfo> listIndexes(Workspace workspace, TableRef table) {
        return workspace.withConnection(connection -> listIndexes(connection, table));
    }

    public static List<IndexInfo> listIndexes(Connection connection, TableRef table) throws SQLException {
        DatabaseMetaData md = connection.getMetaData();
        Map<String, IndexBuilder> builders = new LinkedHashMap<>();
        try (ResultSet rs = md.getIndexInfo(null, table.schema(), table.name(), false, false)) {
            while (rs.next()) {
                String schema = rs.getString("TABLE_SCHEM");
                String tableName = rs.getString("TABLE_NAME");
                if (!table.schema().equals(schema) || !table.name().equals(tableName)) {
                    continue;
                }
                String indexName = rs.getString("INDEX_NAME");
                String column = rs.getString("COLUMN_NAME");
                if (indexName == null || indexName.isBlank() || column == null) {
                    continue;
                }
                boolean nonUnique = rs.getBoolean("NON_UNIQUE");
                short ordinal = rs.getShort("ORDINAL_POSITION");
                String direction = rs.getString("ASC_OR_DESC");
                boolean descending = direction != null && direction.equalsIgnoreCase("D");
                builders.computeIfAbsent(indexName, key -> new IndexBuilder(key, !nonUnique))
                        .columns.add(new OrderedColumn(ordinal, new IndexInfo.IndexColumn(column, descending)));
            }
        }
        // Enrich generated/primary/type flags from INFORMATION_SCHEMA.INDEXES when available (H2).
        Map<String, String> types = new LinkedHashMap<>();
        Map<String, Boolean> generated = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT INDEX_NAME, INDEX_TYPE_NAME, IS_GENERATED FROM INFORMATION_SCHEMA.INDEXES "
                        + "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?")) {
            ps.setString(1, table.schema());
            ps.setString(2, table.name());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString(1);
                    types.put(name, rs.getString(2));
                    String gen = rs.getString(3);
                    generated.put(name, "YES".equalsIgnoreCase(gen) || "TRUE".equalsIgnoreCase(gen)
                            || "1".equals(gen));
                }
            }
        } catch (SQLException ignored) {
            // Non-H2 or limited metadata provider: fall back to name/type heuristics.
        }
        List<IndexInfo> result = new ArrayList<>();
        for (IndexBuilder builder : builders.values()) {
            builder.columns.sort(Comparator.comparingInt(OrderedColumn::ordinal));
            List<IndexInfo.IndexColumn> columns = builder.columns.stream().map(OrderedColumn::column).toList();
            String type = types.getOrDefault(builder.name, "");
            boolean isGenerated = generated.getOrDefault(builder.name,
                    builder.name.toUpperCase(Locale.ROOT).startsWith("PRIMARY_KEY"));
            boolean primary = type.toUpperCase(Locale.ROOT).contains("PRIMARY KEY")
                    || builder.name.toUpperCase(Locale.ROOT).startsWith("PRIMARY_KEY");
            result.add(new IndexInfo(builder.name, builder.unique, columns, primary, isGenerated, type));
        }
        result.sort(Comparator.comparing(IndexInfo::name, String.CASE_INSENSITIVE_ORDER));
        return List.copyOf(result);
    }

    private record OrderedColumn(short ordinal, IndexInfo.IndexColumn column) {
    }

    private static final class IndexBuilder {
        final String name;
        final boolean unique;
        final List<OrderedColumn> columns = new ArrayList<>();

        IndexBuilder(String name, boolean unique) {
            this.name = name;
            this.unique = unique;
        }
    }

    public static List<String> validateCreate(Connection connection, TableRef table, CreateSpec spec)
            throws SQLException {
        List<String> errors = new ArrayList<>();
        if (!SchemaIntrospector.tableExists(connection, table.schema(), table.name())) {
            errors.add("Table not found: " + table.displayName());
            return errors;
        }
        if (spec.name().isBlank()) {
            errors.add("Index name is required");
        } else if (SchemaIntrospector.isInternalName(spec.name())) {
            errors.add("Index names starting with _jtabular_ are reserved");
        } else if (spec.name().length() > 200) {
            errors.add("Index name must be at most 200 characters");
        } else {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT COUNT(*) FROM INFORMATION_SCHEMA.INDEXES "
                            + "WHERE INDEX_SCHEMA = ? AND UPPER(INDEX_NAME) = UPPER(?)")) {
                ps.setString(1, table.schema());
                ps.setString(2, spec.name());
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    if (rs.getInt(1) > 0) {
                        errors.add("An index named \"" + spec.name() + "\" already exists in "
                                + table.schema());
                    }
                }
            } catch (SQLException ignored) {
                // Some metadata providers lack INFORMATION_SCHEMA.INDEXES; H2 remains final validator.
            }
        }
        if (spec.columns().isEmpty()) {
            errors.add("An index requires at least one column");
        }
        TableMeta meta = SchemaIntrospector.loadTable(connection, table);
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < spec.columns().size(); i++) {
            IndexInfo.IndexColumn column = spec.columns().get(i);
            ColumnMeta match = column.columnName() == null ? null : meta.column(column.columnName());
            if (match == null && column.columnName() != null && !column.columnName().isBlank()) {
                for (ColumnMeta candidate : meta.columns()) {
                    if (candidate.name().equalsIgnoreCase(column.columnName().trim())) {
                        match = candidate;
                        break;
                    }
                }
            }
            if (column.columnName() == null || column.columnName().isBlank()) {
                errors.add("Index column " + (i + 1) + " name is required");
            } else if (match == null) {
                errors.add("Unknown column \"" + column.columnName() + "\" in " + table.displayName());
            } else if (!seen.add(match.name().toUpperCase(Locale.ROOT))) {
                errors.add("Column \"" + match.name() + "\" appears more than once");
            }
        }
        return errors;
    }

    public static IndexInfo createIndex(Workspace workspace, TableRef table, CreateSpec spec) {
        IndexInfo created;
        try {
            created = workspace.withConnection(connection -> {
                List<String> errors = validateCreate(connection, table, spec);
                if (!errors.isEmpty()) {
                    throw new IndexException(String.join("\n", errors));
                }
                String sql = createIndexSql(table, spec, spec.name());
                try (Statement st = connection.createStatement()) {
                    st.executeUpdate(sql);
                }
                return listIndexes(connection, table).stream()
                        .filter(i -> i.name().equals(spec.name())).findFirst()
                        .orElse(new IndexInfo(spec.name(), spec.unique(), spec.columns(), false, false,
                                spec.unique() ? "UNIQUE INDEX" : "INDEX"));
            });
        } catch (StorageException e) {
            if (e.getCause() instanceof IndexException ie) {
                throw ie;
            }
            throw new IndexException("Could not create index \"" + spec.name() + "\": " + e.getMessage(), false, e);
        }
        workspace.markDirty();
        workspace.bumpGeneration();
        return created;
    }

    static String createIndexSql(TableRef table, CreateSpec spec, String indexName) {
        List<String> parts = new ArrayList<>();
        for (IndexInfo.IndexColumn column : spec.columns()) {
            parts.add(SqlIdentifiers.quote(column.columnName()) + " " + column.sqlDirection());
        }
        return "CREATE " + (spec.unique() ? "UNIQUE " : "") + "INDEX "
                + SqlIdentifiers.qualified(table.schema(), indexName) + " ON "
                + SqlIdentifiers.qualified(table.schema(), table.name()) + " ("
                + String.join(", ", parts) + ")";
    }

    public static void dropIndex(Workspace workspace, TableRef table, String indexName) {
        String name = indexName == null ? "" : indexName.trim();
        try {
            workspace.withConnection(connection -> {
                if (!SchemaIntrospector.tableExists(connection, table.schema(), table.name())) {
                    throw new IndexException("Table not found: " + table.displayName());
                }
                List<IndexInfo> indexes = listIndexes(connection, table);
                IndexInfo target = indexes.stream().filter(i -> i.name().equals(name)).findFirst().orElse(null);
                if (target == null) {
                    throw new IndexException("Index \"" + name + "\" was not found on " + table.displayName());
                }
                if (target.primaryKey() || target.generated()) {
                    throw new IndexException("Index \"" + name
                            + "\" is a system/primary-key index and cannot be dropped");
                }
                try (Statement st = connection.createStatement()) {
                    st.executeUpdate("DROP INDEX " + SqlIdentifiers.qualified(table.schema(), name));
                }
                return null;
            });
        } catch (StorageException e) {
            if (e.getCause() instanceof IndexException ie) {
                throw ie;
            }
            throw new IndexException("Could not drop index \"" + name + "\": " + e.getMessage(), false, e);
        }
        workspace.markDirty();
        workspace.bumpGeneration();
    }
}
