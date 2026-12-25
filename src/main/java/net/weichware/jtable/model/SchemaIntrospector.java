package net.weichware.jtable.model;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** JDBC/H2 metadata introspection for tables, columns, keys and internal metadata flags. */
public final class SchemaIntrospector {

    public static final String INTERNAL_PREFIX = "_JTABULAR_";

    private SchemaIntrospector() {
    }

    public static boolean isInternalName(String name) {
        return name != null && name.toUpperCase(Locale.ROOT).startsWith(INTERNAL_PREFIX);
    }

    public static boolean isSystemSchema(String schema) {
        return schema == null || schema.equalsIgnoreCase("INFORMATION_SCHEMA");
    }

    /** Lists user base tables, hiding system schemas and {@code _jtabular_} internal tables. */
    public static List<TableRef> listTables(Connection connection) throws SQLException {
        DatabaseMetaData md = connection.getMetaData();
        List<TableRef> tables = new ArrayList<>();
        try (ResultSet rs = md.getTables(null, null, "%", new String[]{"BASE TABLE"})) {
            while (rs.next()) {
                String schema = rs.getString("TABLE_SCHEM");
                String name = rs.getString("TABLE_NAME");
                if (isSystemSchema(schema) || isInternalName(name)) {
                    continue;
                }
                tables.add(new TableRef(schema, name));
            }
        }
        tables.sort(Comparator.comparing(TableRef::schema).thenComparing(TableRef::name));
        return List.copyOf(tables);
    }

    public static boolean tableExists(Connection connection, String schema, String name) throws SQLException {
        return resolveTable(connection, schema, name) != null;
    }

    /** Returns the on-disk casing for a table, or {@code null} when it does not exist. */
    public static TableRef actualRef(Connection connection, TableRef ref) throws SQLException {
        if (ref == null) {
            return null;
        }
        TableIdentity identity = resolveTable(connection, ref.schema(), ref.name());
        return identity == null ? null : new TableRef(identity.schema(), identity.name());
    }

    /** Resolved on-disk schema/table names for a case-insensitive identifier lookup. */
    private record TableIdentity(String schema, String name) {
    }

    /**
     * Finds a base table by schema and name using the same case-insensitive identifier
     * rules as H2's {@code CASE_INSENSITIVE_IDENTIFIERS} mode. JDBC metadata pattern
     * arguments are case-sensitive in H2, so filter the full table list instead of passing
     * the requested spelling as a LIKE pattern.
     */
    private static TableIdentity resolveTable(Connection connection, String schema, String name)
            throws SQLException {
        if (schema == null || name == null) {
            return null;
        }
        DatabaseMetaData md = connection.getMetaData();
        try (ResultSet rs = md.getTables(null, null, "%", new String[]{"BASE TABLE"})) {
            while (rs.next()) {
                String actualSchema = rs.getString("TABLE_SCHEM");
                String actualName = rs.getString("TABLE_NAME");
                if (schema.equalsIgnoreCase(actualSchema) && name.equalsIgnoreCase(actualName)) {
                    return new TableIdentity(actualSchema, actualName);
                }
            }
        }
        return null;
    }

    public static TableMeta loadTable(Connection connection, TableRef ref) throws SQLException {
        TableIdentity actual = resolveTable(connection, ref.schema(), ref.name());
        if (actual == null) {
            throw new SQLException("Table not found: " + ref.displayName());
        }
        Map<String, Map<String, Object>> h2Info = loadH2ColumnInfo(connection, actual);
        Map<String, Integer> pkPositions = loadPrimaryKeyPositions(connection, actual);

        List<ColumnMeta> columns = new ArrayList<>();
        DatabaseMetaData md = connection.getMetaData();
        try (ResultSet rs = md.getColumns(null, actual.schema(), actual.name(), "%")) {
            while (rs.next()) {
                // JDBC treats schema/table arguments as LIKE patterns; "_" and "%" in
                // identifiers must not pull in columns from sibling tables.
                if (!actual.schema().equals(rs.getString("TABLE_SCHEM"))
                        || !actual.name().equals(rs.getString("TABLE_NAME"))) {
                    continue;
                }
                String name = rs.getString("COLUMN_NAME");
                int jdbcType = rs.getInt("DATA_TYPE");
                String typeName = rs.getString("TYPE_NAME");
                int size = rs.getInt("COLUMN_SIZE");
                int digits = rs.getInt("DECIMAL_DIGITS");
                boolean nullable = rs.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls;
                int ordinal = rs.getInt("ORDINAL_POSITION");
                String defaultValue = rs.getString("COLUMN_DEF");
                boolean identity = false;
                boolean generated = false;
                Map<String, Object> info = h2Info.get(name);
                if (info != null) {
                    identity = Boolean.TRUE.equals(info.get("identity"));
                    generated = Boolean.TRUE.equals(info.get("generated"));
                    if (info.get("default") != null) {
                        defaultValue = (String) info.get("default");
                    }
                    if (info.get("nullable") != null) {
                        nullable = (Boolean) info.get("nullable");
                    }
                }
                Integer pkPos = pkPositions.get(name);
                boolean primaryKey = pkPos != null;
                DataCategory category = mapCategory(typeName, jdbcType);
                columns.add(new ColumnMeta(
                        name,
                        jdbcType,
                        typeName,
                        size,
                        digits,
                        nullable,
                        ordinal,
                        defaultValue,
                        primaryKey,
                        primaryKey ? pkPos : 0,
                        identity,
                        generated,
                        category));
            }
        }
        columns.sort(Comparator.comparingInt(ColumnMeta::ordinal));
        if (columns.isEmpty()) {
            throw new SQLException("Table has no columns or was not found: " + ref.displayName());
        }
        return new TableMeta(new TableRef(actual.schema(), actual.name()), columns);
    }

    private static Map<String, Map<String, Object>> loadH2ColumnInfo(Connection connection,
                                                                    TableIdentity ref) throws SQLException {
        Map<String, Map<String, Object>> result = new HashMap<>();
        String sql = "SELECT COLUMN_NAME, IS_NULLABLE, COLUMN_DEFAULT, IS_IDENTITY, IS_GENERATED "
                + "FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, ref.schema());
            ps.setString(2, ref.name());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> info = new HashMap<>();
                    String nullable = rs.getString("IS_NULLABLE");
                    info.put("nullable", nullable == null || !nullable.equalsIgnoreCase("NO"));
                    info.put("default", rs.getString("COLUMN_DEFAULT"));
                    String identity = rs.getString("IS_IDENTITY");
                    info.put("identity", identity != null && identity.equalsIgnoreCase("YES"));
                    String generated = rs.getString("IS_GENERATED");
                    info.put("generated", generated != null && generated.equalsIgnoreCase("ALWAYS"));
                    result.put(rs.getString("COLUMN_NAME"), info);
                }
            }
        }
        return result;
    }

    private static Map<String, Integer> loadPrimaryKeyPositions(Connection connection, TableIdentity ref)
            throws SQLException {
        Map<String, Integer> result = new HashMap<>();
        List<Map.Entry<String, Integer>> entries = new ArrayList<>();
        DatabaseMetaData md = connection.getMetaData();
        try (ResultSet rs = md.getPrimaryKeys(null, ref.schema(), ref.name())) {
            while (rs.next()) {
                if (!ref.schema().equals(rs.getString("TABLE_SCHEM"))
                        || !ref.name().equals(rs.getString("TABLE_NAME"))) {
                    continue;
                }
                String column = rs.getString("COLUMN_NAME");
                int keySeq = rs.getInt("KEY_SEQ");
                entries.add(Map.entry(column, keySeq));
            }
        }
        for (Map.Entry<String, Integer> entry : entries) {
            result.put(entry.getKey(), entry.getValue());
        }
        return result;
    }

    /** Maps JDBC type name/code to the coarse editing/formatting category. */
    public static DataCategory mapCategory(String typeName, int jdbcType) {
        String upper = typeName == null ? "" : typeName.toUpperCase(Locale.ROOT);
        if (upper.contains("TIMESTAMP WITH TIME ZONE") || jdbcType == 2014) {
            return DataCategory.TIMESTAMP_TZ;
        }
        if (upper.contains("TIME WITH TIME ZONE")) {
            return DataCategory.OTHER;
        }
        if (upper.contains("TIMESTAMP")) {
            return DataCategory.TIMESTAMP;
        }
        if (upper.equals("DATE") || jdbcType == java.sql.Types.DATE) {
            return DataCategory.DATE;
        }
        if (upper.equals("TIME") || jdbcType == java.sql.Types.TIME) {
            return DataCategory.TIME;
        }
        if (upper.contains("CHARACTER LARGE OBJECT") || upper.contains("CLOB")) {
            return DataCategory.LOB;
        }
        if (upper.contains("BINARY LARGE OBJECT") || upper.contains("BLOB")) {
            return DataCategory.LOB;
        }
        if (upper.contains("BINARY VARYING") || upper.equals("VARBINARY") || upper.equals("BINARY")
                || upper.contains("BINARY")) {
            return DataCategory.BINARY;
        }
        if (upper.equals("JSON") || jdbcType == java.sql.Types.OTHER && upper.contains("JSON")) {
            return DataCategory.JSON;
        }
        if (upper.contains("ARRAY") || upper.contains("GEOMETRY") || upper.contains("INTERVAL")
                || upper.equals("UUID") || upper.equals("OTHER")) {
            return DataCategory.OTHER;
        }
        if (upper.startsWith("CHARACTER VARYING") || upper.equals("VARCHAR") || upper.equals("VARCHAR_IGNORECASE")
                || upper.equals("CHARACTER") || upper.equals("CHAR") || upper.equals("CHARACTER LARGE OBJECT")) {
            return DataCategory.TEXT;
        }
        if (upper.equals("BOOLEAN") || jdbcType == java.sql.Types.BOOLEAN) {
            return DataCategory.BOOLEAN;
        }
        if (upper.equals("TINYINT") || upper.equals("SMALLINT") || upper.equals("INTEGER")
                || upper.equals("INT") || upper.equals("BIGINT")) {
            return DataCategory.INTEGER;
        }
        if (upper.startsWith("DECIMAL") || upper.startsWith("NUMERIC") || jdbcType == java.sql.Types.NUMERIC
                || jdbcType == java.sql.Types.DECIMAL) {
            return DataCategory.DECIMAL;
        }
        if (upper.equals("DOUBLE PRECISION") || upper.equals("DOUBLE") || upper.equals("REAL")
                || upper.equals("FLOAT")) {
            return DataCategory.FLOAT;
        }
        return switch (jdbcType) {
            case java.sql.Types.CLOB, java.sql.Types.NCLOB -> DataCategory.LOB;
            case java.sql.Types.BLOB -> DataCategory.LOB;
            case java.sql.Types.BINARY, java.sql.Types.VARBINARY, java.sql.Types.LONGVARBINARY -> DataCategory.BINARY;
            case java.sql.Types.DATE -> DataCategory.DATE;
            case java.sql.Types.TIME -> DataCategory.TIME;
            case java.sql.Types.TIMESTAMP -> DataCategory.TIMESTAMP;
            case java.sql.Types.BOOLEAN, java.sql.Types.BIT -> DataCategory.BOOLEAN;
            case java.sql.Types.TINYINT, java.sql.Types.SMALLINT, java.sql.Types.INTEGER, java.sql.Types.BIGINT ->
                    DataCategory.INTEGER;
            case java.sql.Types.DECIMAL, java.sql.Types.NUMERIC -> DataCategory.DECIMAL;
            case java.sql.Types.FLOAT, java.sql.Types.REAL, java.sql.Types.DOUBLE -> DataCategory.FLOAT;
            case java.sql.Types.CHAR, java.sql.Types.VARCHAR, java.sql.Types.LONGVARCHAR, java.sql.Types.NCHAR,
                    java.sql.Types.NVARCHAR, java.sql.Types.LONGNVARCHAR -> DataCategory.TEXT;
            default -> DataCategory.OTHER;
        };
    }
}
