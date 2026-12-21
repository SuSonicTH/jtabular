package net.weichware.jtable.foreign;

import javax.sql.rowset.serial.SerialBlob;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLXML;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Read-only JDBC metadata browsing for the foreign import wizard: schemas, tables,
 * columns with H2 type mappings, and small row previews. Quoted identifiers and exact
 * schema/table filtering avoid LIKE-pattern false matches.
 */
public final class ForeignMetadataBrowser {

    public record ForeignTableInfo(String schema, String table, String type) {
        public String displayName() {
            return schema == null || schema.isBlank() ? table : schema + "." + table;
        }
    }

    public record ForeignColumnInfo(String schema, String table, String name, int jdbcType,
                                    String typeName, int size, int decimalDigits, boolean nullable,
                                    int ordinal, String targetType, boolean lossy, String warning) {
    }

    public record PreviewData(List<String> columns, List<Object[]> rows) {
    }

    private ForeignMetadataBrowser() {
    }

    private static final Set<String> SYSTEM_SCHEMAS = Set.of(
            "information_schema", "pg_catalog", "pg_toast", "mysql", "performance_schema", "sys",
            "sysadmin", "guest", "system", "master", "model", "msdb", "tempdb");

    public static List<String> listSchemas(Connection connection) throws SQLException {
        DatabaseMetaData meta = connection.getMetaData();
        Set<String> schemas = new LinkedHashSet<>();
        try (ResultSet rs = meta.getSchemas()) {
            while (rs.next()) {
                String schema = rs.getString("TABLE_SCHEM");
                if (schema != null && !schema.isBlank() && !isSystemSchema(schema)) {
                    schemas.add(schema);
                }
            }
        } catch (SQLException ignored) {
            // Some drivers do not implement getSchemas; fall back to table metadata below.
        }
        if (schemas.isEmpty()) {
            for (ForeignTableInfo table : listTables(connection, null)) {
                if (table.schema() != null && !table.schema().isBlank()) {
                    schemas.add(table.schema());
                }
            }
        }
        if (schemas.isEmpty()) {
            schemas.add("");
        }
        List<String> result = new ArrayList<>(schemas);
        result.sort(String.CASE_INSENSITIVE_ORDER);
        return result;
    }

    public static boolean isSystemSchema(String schema) {
        if (schema == null) {
            return false;
        }
        String lower = schema.toLowerCase(Locale.ROOT);
        return SYSTEM_SCHEMAS.contains(lower) || lower.startsWith("pg_");
    }

    public static List<ForeignTableInfo> listTables(Connection connection, String schema) throws SQLException {
        DatabaseMetaData meta = connection.getMetaData();
        String schemaArg = schema == null || schema.isBlank() ? null : schema;
        List<ForeignTableInfo> tables = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        try (ResultSet rs = meta.getTables(null, schemaArg, "%", null)) {
            while (rs.next()) {
                String tableSchema = rs.getString("TABLE_SCHEM");
                String tableName = rs.getString("TABLE_NAME");
                String type = rs.getString("TABLE_TYPE");
                if (tableName == null || tableName.isBlank()) {
                    continue;
                }
                if (schemaArg != null && !schemaArg.equals(tableSchema)) {
                    continue;
                }
                if (tableSchema != null && isSystemSchema(tableSchema)) {
                    continue;
                }
                String upperType = type == null ? "" : type.toUpperCase(Locale.ROOT);
                if (!upperType.contains("TABLE") && !upperType.contains("VIEW")) {
                    continue;
                }
                String key = (tableSchema == null ? "" : tableSchema) + "\u0000" + tableName;
                if (seen.add(key)) {
                    tables.add(new ForeignTableInfo(tableSchema, tableName, type));
                }
            }
        }
        tables.sort((a, b) -> {
            int bySchema = String.valueOf(a.schema()).compareToIgnoreCase(String.valueOf(b.schema()));
            return bySchema != 0 ? bySchema : a.table().compareToIgnoreCase(b.table());
        });
        return tables;
    }

    public static List<ForeignColumnInfo> listColumns(Connection connection, String schema, String table)
            throws SQLException {
        DatabaseMetaData meta = connection.getMetaData();
        String tableArg = table;
        String schemaArg = schema == null || schema.isBlank() ? null : schema;
        List<ForeignColumnInfo> columns = new ArrayList<>();
        try (ResultSet rs = meta.getColumns(null, schemaArg, tableArg, "%")) {
            while (rs.next()) {
                String rowSchema = rs.getString("TABLE_SCHEM");
                String rowTable = rs.getString("TABLE_NAME");
                if (schema != null && !schema.isBlank() && !schema.equals(rowSchema)) {
                    continue;
                }
                if (!table.equals(rowTable)) {
                    continue;
                }
                String name = rs.getString("COLUMN_NAME");
                int jdbcType = rs.getInt("DATA_TYPE");
                String typeName = rs.getString("TYPE_NAME");
                int size = rs.getInt("COLUMN_SIZE");
                int digits = rs.getInt("DECIMAL_DIGITS");
                boolean nullable = rs.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls;
                int ordinal = rs.getInt("ORDINAL_POSITION");
                JdbcTypeMapper.Mapping mapping = JdbcTypeMapper.map(jdbcType, typeName, size, digits);
                columns.add(new ForeignColumnInfo(rowSchema, rowTable, name, jdbcType, typeName, size, digits,
                        nullable, ordinal, mapping.h2Type(), mapping.lossy(), mapping.warning()));
            }
        }
        columns.sort((a, b) -> Integer.compare(a.ordinal(), b.ordinal()));
        return columns;
    }

    public static PreviewData preview(Connection connection, String schema, String table, int limit)
            throws SQLException {
        String sql = "SELECT * FROM " + qualified(connection, schema, table);
        try (Statement statement = connection.createStatement()) {
            statement.setMaxRows(Math.max(1, Math.min(limit, 500)));
            try (ResultSet rs = statement.executeQuery(sql)) {
                ResultSetMetaData meta = rs.getMetaData();
                List<String> labels = new ArrayList<>();
                for (int i = 1; i <= meta.getColumnCount(); i++) {
                    labels.add(meta.getColumnLabel(i));
                }
                List<Object[]> rows = new ArrayList<>();
                while (rs.next()) {
                    Object[] row = new Object[labels.size()];
                    for (int i = 0; i < labels.size(); i++) {
                        row[i] = previewValue(rs, i + 1);
                    }
                    rows.add(row);
                }
                return new PreviewData(labels, rows);
            }
        }
    }

    private static Object previewValue(ResultSet rs, int index) throws SQLException {
        Object value = rs.getObject(index);
        if (value instanceof Clob clob) {
            try {
                long length = clob.length();
                return length > 200 ? clob.getSubString(1, 200) + "…" : clob.getSubString(1, (int) length);
            } finally {
                try {
                    clob.free();
                } catch (SQLException ignored) {
                    // best effort
                }
            }
        }
        if (value instanceof Blob blob) {
            try {
                return "[BLOB " + blob.length() + " bytes]";
            } finally {
                try {
                    blob.free();
                } catch (SQLException ignored) {
                    // best effort
                }
            }
        }
        if (value instanceof SQLXML xml) {
            try {
                String text = xml.getString();
                return text != null && text.length() > 200 ? text.substring(0, 200) + "…" : text;
            } finally {
                try {
                    xml.free();
                } catch (SQLException ignored) {
                    // best effort
                }
            }
        }
        if (value instanceof byte[] bytes) {
            return "[BINARY " + bytes.length + " bytes]";
        }
        if (value instanceof CharSequence text && text.length() > 500) {
            return text.subSequence(0, 500) + "…";
        }
        return value;
    }

    public static String qualified(Connection connection, String schema, String table) throws SQLException {
        String q = quote(connection, table);
        if (schema == null || schema.isBlank()) {
            return q;
        }
        return quote(connection, schema) + "." + q;
    }

    public static String quote(Connection connection, String identifier) throws SQLException {
        String quote = connection.getMetaData().getIdentifierQuoteString();
        if (quote == null || quote.isBlank()) {
            return identifier;
        }
        String q = quote.trim();
        if (q.equals("[")) {
            return "[" + identifier.replace("]", "]]") + "]";
        }
        return q + identifier.replace(q, q + q) + q;
    }
}
