package net.weichware.jtable.model;

import net.weichware.jtable.storage.SqlIdentifiers;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** M1 New Table specification, validation and H2 DDL generation. */
public final class TableDdl {

    public enum NewColumnType {
        VARCHAR, CHAR, INTEGER, BIGINT, SMALLINT, BOOLEAN, DECIMAL, DOUBLE_PRECISION, DATE, TIME, TIMESTAMP, CLOB, BLOB;

        public String displayName() {
            return switch (this) {
                case DOUBLE_PRECISION -> "DOUBLE PRECISION";
                default -> name();
            };
        }

        public boolean isInteger() {
            return this == INTEGER || this == BIGINT || this == SMALLINT;
        }

        public boolean usesLength() {
            return this == VARCHAR || this == CHAR;
        }

        public boolean usesPrecisionScale() {
            return this == DECIMAL;
        }

        public static NewColumnType fromDisplay(String text) {
            if (text == null) {
                throw new IllegalArgumentException("Column type is required");
            }
            String normalized = text.trim().toUpperCase(Locale.ROOT).replace(' ', '_');
            for (NewColumnType type : values()) {
                if (type.name().equals(normalized) || type.displayName().equalsIgnoreCase(text.trim())) {
                    return type;
                }
            }
            throw new IllegalArgumentException("Unsupported column type: " + text);
        }
    }

    public record NewColumn(
            String name,
            NewColumnType type,
            int length,
            int precision,
            int scale,
            boolean nullable,
            boolean primaryKey,
            boolean identity) {

        public NewColumn {
            name = name == null ? "" : name.trim();
            if (type == null) {
                type = NewColumnType.VARCHAR;
            }
        }

        public static NewColumn simple(String name, NewColumnType type, boolean nullable) {
            return new NewColumn(name, type, type.usesLength() ? 255 : 0, type.usesPrecisionScale() ? 10 : 0,
                    type.usesPrecisionScale() ? 2 : 0, nullable, false, false);
        }
    }

    public record NewTableSpec(String tableName, List<NewColumn> columns) {
        public NewTableSpec {
            tableName = tableName == null ? "" : tableName.trim();
            columns = columns == null ? List.of() : List.copyOf(columns);
        }
    }

    private TableDdl() {
    }

    /** Returns validation errors; empty means the spec can be executed. */
    public static List<String> validate(NewTableSpec spec) {
        List<String> errors = new ArrayList<>();
        String tableName = spec.tableName();
        if (tableName.isBlank()) {
            errors.add("Table name is required");
        } else if (SchemaIntrospector.isInternalName(tableName)) {
            errors.add("Table names starting with _jtabular_ are reserved");
        }
        if (spec.columns().isEmpty()) {
            errors.add("At least one column is required");
            return errors;
        }
        Set<String> names = new HashSet<>();
        int identityCount = 0;
        for (int i = 0; i < spec.columns().size(); i++) {
            NewColumn column = spec.columns().get(i);
            String label = "Column " + (i + 1);
            String name = column.name();
            if (name.isBlank()) {
                errors.add(label + ": name is required");
            } else if (SchemaIntrospector.isInternalName(name)) {
                errors.add(label + " (" + name + "): names starting with _jtabular_ are reserved");
            } else if (!names.add(name.toUpperCase(Locale.ROOT))) {
                errors.add(label + " (" + name + "): duplicate column name");
            }
            NewColumnType type = column.type();
            if (type.usesLength() && column.length() <= 0) {
                errors.add(label + " (" + name + "): length must be positive");
            }
            if (type.usesPrecisionScale()) {
                if (column.precision() <= 0) {
                    errors.add(label + " (" + name + "): precision must be at least 1");
                }
                if (column.scale() < 0) {
                    errors.add(label + " (" + name + "): scale must not be negative");
                }
                if (column.scale() > column.precision()) {
                    errors.add(label + " (" + name + "): scale must not exceed precision");
                }
            }
            if (column.identity()) {
                identityCount++;
                if (!type.isInteger()) {
                    errors.add(label + " (" + name + "): identity requires an integer type");
                }
            }
            if (column.type() == NewColumnType.BLOB && !column.nullable()) {
                errors.add(label + " (" + name + "): NOT NULL BLOB columns are not supported by the M1 "
                        + "Add Row dialog; allow NULL");
            }
            if (column.primaryKey() && column.nullable()) {
                errors.add(label + " (" + name + "): primary key columns must be NOT NULL");
            }
        }
        if (identityCount > 1) {
            errors.add("At most one identity column is allowed");
        }
        return errors;
    }

    /** Generates the CREATE TABLE statement in schema PUBLIC with quoted identifiers. */
    public static String createSql(NewTableSpec spec) {
        List<String> errors = validate(spec);
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException(String.join("; ", errors));
        }
        StringBuilder sql = new StringBuilder("CREATE TABLE ")
                .append(SqlIdentifiers.qualified("PUBLIC", spec.tableName()))
                .append(" (");
        List<String> pkNames = new ArrayList<>();
        for (int i = 0; i < spec.columns().size(); i++) {
            NewColumn column = spec.columns().get(i);
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(SqlIdentifiers.quote(column.name())).append(' ').append(sqlType(column));
            if (column.identity()) {
                sql.append(" GENERATED BY DEFAULT AS IDENTITY");
            }
            boolean notNull = column.primaryKey() || !column.nullable() || column.identity();
            if (notNull) {
                sql.append(" NOT NULL");
            }
            if (column.primaryKey()) {
                pkNames.add(SqlIdentifiers.quote(column.name()));
            }
        }
        if (!pkNames.isEmpty()) {
            sql.append(", PRIMARY KEY (").append(String.join(", ", pkNames)).append(')');
        }
        sql.append(')');
        return sql.toString();
    }

    private static String sqlType(NewColumn column) {
        return switch (column.type()) {
            case VARCHAR -> "VARCHAR(" + column.length() + ")";
            case CHAR -> "CHAR(" + column.length() + ")";
            case INTEGER -> "INTEGER";
            case BIGINT -> "BIGINT";
            case SMALLINT -> "SMALLINT";
            case BOOLEAN -> "BOOLEAN";
            case DECIMAL -> "DECIMAL(" + column.precision() + "," + column.scale() + ")";
            case DOUBLE_PRECISION -> "DOUBLE PRECISION";
            case DATE -> "DATE";
            case TIME -> "TIME";
            case TIMESTAMP -> "TIMESTAMP";
            case CLOB -> "CLOB";
            case BLOB -> "BLOB";
        };
    }

    /**
     * Validates that the table does not exist and executes the CREATE TABLE. H2 DDL commits
     * implicitly; callers handle a failing statement and report the H2 message.
     */
    public static void createTable(Connection connection, NewTableSpec spec) throws SQLException {
        List<String> errors = validate(spec);
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException(String.join("; ", errors));
        }
        if (SchemaIntrospector.tableExists(connection, "PUBLIC", spec.tableName())) {
            throw new SQLException("A table named \"" + spec.tableName() + "\" already exists in PUBLIC");
        }
        String sql = createSql(spec);
        try (Statement statement = connection.createStatement()) {
            statement.executeUpdate(sql);
        }
    }
}
