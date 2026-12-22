package net.weichware.jtable.model;

import net.weichware.jtable.foreign.JdbcTypeMapper;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Business-copy table modification service. H2 DDL commits implicitly, so altering a table
 * never modifies it in place with ALTER COLUMN: a new table is created with the desired
 * definition, data is copied with type conversion, row counts are validated, and only then
 * the old table is dropped/swapped (with restore attempts on failure). Non-primary indexes
 * and column/table/view display/style metadata are preserved or updated with warnings.
 */
public final class TableAlterService {

    public record AlterResult(TableRef oldRef, TableRef newRef, long rowCount,
                              List<IndexInfo> indexes, List<String> warnings) {
        public AlterResult {
            indexes = indexes == null ? List.of() : List.copyOf(indexes);
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
        }
    }

    public static class AlterException extends RuntimeException {
        private final boolean partialState;

        public AlterException(String message) {
            this(message, false, null);
        }

        public AlterException(String message, boolean partialState, Throwable cause) {
            super(message, cause);
            this.partialState = partialState;
        }

        public boolean partialState() {
            return partialState;
        }
    }

    private record PlannedColumn(String sourceName, String name, String typeSql, DataCategory category,
                                 boolean nullable, boolean primaryKey, boolean identity,
                                 boolean generated, String generationExpression, String defaultExpression,
                                 String identityGeneration, int primaryKeyOrder) {
    }

    private record UniqueConstraintDef(String name, List<String> columns) {
    }

    private record CheckConstraintDef(String name, String clause) {
    }

    private record ForeignKeyDef(String name, List<String> localColumns, String refSchema, String refTable,
                                 List<String> refColumns, String updateAction, String deleteAction) {
    }

    private record ConstraintDefs(List<UniqueConstraintDef> uniques, List<CheckConstraintDef> checks,
                                  List<ForeignKeyDef> foreignKeys) {
    }

    private record Plan(TableRef oldRef, TableRef newRef, boolean rename, boolean pureRename, TableMeta oldMeta,
                        List<PlannedColumn> columns, List<IndexInfo> indexes, Map<String, String> columnRenames,
                        List<String> droppedColumns, List<String> warnings, ConstraintDefs constraints) {
    }

    private TableAlterService() {
    }

    /** Returns the SQL type string suitable for H2 DDL for an existing metadata column. */
    public static String sqlType(ColumnMeta column) {
        String upper = column.typeName() == null ? "" : column.typeName().trim().toUpperCase(Locale.ROOT);
        int size = column.size();
        int digits = Math.max(0, column.decimalDigits());
        switch (upper) {
            case "CHARACTER VARYING", "VARCHAR" -> {
                return size > 0 && size < 1_000_000_000 ? "VARCHAR(" + size + ")" : "VARCHAR";
            }
            case "VARCHAR_IGNORECASE" -> {
                return size > 0 && size < 1_000_000_000 ? "VARCHAR_IGNORECASE(" + size + ")"
                        : "VARCHAR_IGNORECASE";
            }
            case "CHARACTER", "CHAR" -> {
                return size > 0 && size < 1_000_000_000 ? "CHAR(" + size + ")" : "CHAR(1)";
            }
            case "CHARACTER LARGE OBJECT", "CLOB" -> {
                return "CLOB";
            }
            case "BINARY LARGE OBJECT", "BLOB" -> {
                return "BLOB";
            }
            case "BINARY VARYING", "VARBINARY" -> {
                return size > 0 && size < 1_000_000_000 ? "VARBINARY(" + size + ")" : "VARBINARY";
            }
            case "BINARY", "BINARY FIXED" -> {
                return size > 0 && size < 1_000_000_000 ? "BINARY(" + size + ")" : "BINARY(1)";
            }
            case "DECIMAL", "NUMERIC" -> {
                return size > 0 && size <= 100_000 ? "DECIMAL(" + size + "," + Math.min(digits, size) + ")" : "DECIMAL";
            }
            case "DOUBLE PRECISION", "DOUBLE" -> {
                return "DOUBLE PRECISION";
            }
            case "REAL" -> {
                return "REAL";
            }
            case "FLOAT" -> {
                return "FLOAT";
            }
            default -> {
                // Fall through to type-specific/category handling.
            }
        }
        switch (column.category()) {
            case INTEGER -> {
                if (upper.contains("TINYINT")) {
                    return "TINYINT";
                }
                if (upper.contains("SMALLINT")) {
                    return "SMALLINT";
                }
                if (upper.equals("INTEGER") || upper.equals("INT") || upper.equals("INT4")) {
                    return "INTEGER";
                }
                return "BIGINT";
            }
            case DECIMAL -> {
                return size > 0 && size <= 100_000 ? "DECIMAL(" + size + "," + Math.min(digits, size) + ")" : "DECIMAL";
            }
            case FLOAT -> {
                return upper.equals("REAL") ? "REAL" : "DOUBLE PRECISION";
            }
            case BOOLEAN -> {
                return "BOOLEAN";
            }
            case TEXT -> {
                if (column.isClob()) {
                    return "CLOB";
                }
                return size > 0 && size < 1_000_000_000 ? "VARCHAR(" + size + ")" : "VARCHAR";
            }
            case DATE -> {
                return "DATE";
            }
            case TIME -> {
                return upper.contains("WITH TIME ZONE") ? "TIME WITH TIME ZONE" : "TIME";
            }
            case TIMESTAMP -> {
                return "TIMESTAMP";
            }
            case TIMESTAMP_TZ -> {
                return "TIMESTAMP WITH TIME ZONE";
            }
            case LOB -> {
                return column.isClob() ? "CLOB" : "BLOB";
            }
            case BINARY -> {
                if (upper.equals("BINARY") || upper.equals("BINARY FIXED")) {
                    return size > 0 && size < 1_000_000_000 ? "BINARY(" + size + ")" : "BINARY(1)";
                }
                return size > 0 && size < 1_000_000_000 ? "VARBINARY(" + size + ")" : "VARBINARY";
            }
            case JSON -> {
                return "JSON";
            }
            case OTHER -> {
                return upper.isEmpty() || !upper.matches("[A-Z0-9_ (),]+") ? "VARCHAR" : upper;
            }
        }
        return "VARCHAR";
    }

    /** Builds a modification that keeps a table's current structure (used for rename). */
    public static TableModification identityModification(TableMeta meta, String newTableName) {
        List<TableModification.ColumnDef> columns = new ArrayList<>();
        for (ColumnMeta column : meta.columns()) {
            columns.add(new TableModification.ColumnDef(column.name(), column.name(), sqlType(column),
                    column.nullable(), column.primaryKey(), column.identity(),
                    column.primaryKey() ? column.pkPosition() : 0));
        }
        return new TableModification(meta.ref(), newTableName, columns);
    }

    private static boolean isPureRename(TableModification spec, TableMeta oldMeta) {
        if (spec.newTableName().isBlank() || spec.newTableName().equals(oldMeta.ref().name())) {
            return false;
        }
        if (spec.columns().size() != oldMeta.columns().size()) {
            return false;
        }
        for (int i = 0; i < spec.columns().size(); i++) {
            TableModification.ColumnDef def = spec.columns().get(i);
            ColumnMeta old = oldMeta.columns().get(i);
            if (def.sourceName() == null || !def.sourceName().equals(old.name())
                    || !def.name().equals(old.name())) {
                return false;
            }
            if (def.nullable() != old.nullable() || def.primaryKey() != old.primaryKey()
                    || def.identity() != old.identity()) {
                return false;
            }
            if (old.primaryKey() && def.primaryKeyOrder() > 0
                    && def.primaryKeyOrder() != old.pkPosition()) {
                return false;
            }
            String originalSql = sqlType(old);
            if (!def.typeSql().isBlank() && !def.typeSql().equalsIgnoreCase(originalSql)) {
                return false;
            }
        }
        return true;
    }

    public static List<String> validate(Workspace workspace, TableModification spec) {
        try {
            return workspace.withConnection(connection -> validate(connection, spec));
        } catch (StorageException e) {
            if (e.getCause() instanceof AlterException ae) {
                return List.of(ae.getMessage());
            }
            return List.of("Could not validate table modification: " + e.getMessage());
        }
    }

    private static List<String> validate(Connection connection, TableModification spec) throws SQLException {
        List<String> errors = new ArrayList<>();
        if (spec == null || spec.original() == null) {
            return List.of("No table selected for modification");
        }
        try {
            plan(connection, spec, errors);
        } catch (SQLException e) {
            errors.add("Could not read table metadata: " + e.getMessage());
        }
        return errors;
    }

    private static Plan plan(Connection connection, TableModification spec, List<String> errors)
            throws SQLException {
        TableRef oldRef = spec.original();
        if (!SchemaIntrospector.tableExists(connection, oldRef.schema(), oldRef.name())) {
            errors.add("Table not found: " + oldRef.displayName());
            return null;
        }
        TableMeta oldMeta = SchemaIntrospector.loadTable(connection, oldRef);
        String newName = spec.newTableName();
        if (newName.isBlank()) {
            errors.add("Table name is required");
        } else if (SchemaIntrospector.isInternalName(newName)) {
            errors.add("Table names starting with _jtabular_ are reserved");
        } else if (newName.length() > 200) {
            errors.add("Table name must be at most 200 characters");
        }
        boolean rename = !newName.isBlank() && !newName.equals(oldRef.name());
        if (rename && !newName.isBlank()
                && SchemaIntrospector.tableExists(connection, oldRef.schema(), newName)) {
            errors.add("A table named \"" + newName + "\" already exists in " + oldRef.schema());
        }
        if (spec.columns().isEmpty()) {
            errors.add("A table must have at least one column");
            return null;
        }
        boolean pureRename = isPureRename(spec, oldMeta);
        Map<String, GeneratedInfo> generatedInfo = loadGeneratedInfo(connection, oldRef);
        Map<String, ColumnMeta> originalByName = new LinkedHashMap<>();
        for (ColumnMeta col : oldMeta.columns()) {
            originalByName.put(col.name(), col);
        }
        Set<String> usedSources = new HashSet<>();
        Set<String> newNames = new HashSet<>();
        List<PlannedColumn> planned = new ArrayList<>();
        Map<String, String> columnRenames = new LinkedHashMap<>();
        List<String> droppedColumns = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        int identityCount = 0;
        for (int i = 0; i < spec.columns().size(); i++) {
            TableModification.ColumnDef def = spec.columns().get(i);
            String label = "Column " + (i + 1);
            if (def.name().isBlank()) {
                errors.add(label + ": column name is required");
                continue;
            }
            if (SchemaIntrospector.isInternalName(def.name())) {
                errors.add(label + " (" + def.name() + "): names starting with _jtabular_ are reserved");
            }
            if (!newNames.add(def.name().toUpperCase(Locale.ROOT))) {
                errors.add(label + " (" + def.name() + "): duplicate column name");
                continue;
            }
            ColumnMeta original = def.sourceName() == null ? null : originalByName.get(def.sourceName());
            if (def.sourceName() != null) {
                if (original == null) {
                    errors.add(label + " (" + def.name() + "): source column \""
                            + def.sourceName() + "\" no longer exists");
                    continue;
                }
                if (!usedSources.add(def.sourceName())) {
                    errors.add(label + " (" + def.name() + "): source column \""
                            + def.sourceName() + "\" is used more than once");
                    continue;
                }
            }
            String typeSql;
            DataCategory category;
            boolean generated = original != null && original.generated();
            String generationExpression = null;
            String defaultExpression = null;
            String identityGeneration = "BY DEFAULT";
            String originalSql = original == null ? null : sqlType(original);
            boolean typeChanged = false;
            GeneratedInfo info = original == null ? null : generatedInfo.get(original.name());
            if (info == null && original != null) {
                info = new GeneratedInfo(null, original.defaultValue(), "BY DEFAULT");
            }
            if (generated) {
                generationExpression = info == null ? null : info.expression();
                if (def.typeSql().isBlank() || def.typeSql().equalsIgnoreCase(originalSql)) {
                    typeSql = originalSql;
                    category = original.category();
                } else {
                    errors.add(label + " (" + def.name()
                            + "): generated columns cannot change type; drop and re-add it via SQL if needed");
                    typeSql = originalSql;
                    category = original.category();
                }
                if (!def.name().equals(original.name()) || def.nullable() != original.nullable()
                        || def.primaryKey() != original.primaryKey() || def.identity()) {
                    errors.add(label + " (" + def.name()
                            + "): generated columns cannot be renamed or have nullability/PK/identity changed");
                }
            } else if (original != null && (def.typeSql().isBlank()
                    || def.typeSql().equalsIgnoreCase(originalSql))) {
                typeSql = originalSql;
                category = original.category();
                defaultExpression = info == null ? original.defaultValue() : info.defaultValue();
            } else {
                try {
                    JdbcTypeMapper.H2Type parsed = JdbcTypeMapper.parseH2Type(def.typeSql());
                    typeSql = parsed.sql();
                    category = parsed.category();
                } catch (IllegalArgumentException e) {
                    errors.add(label + " (" + def.name() + "): " + e.getMessage());
                    typeSql = "VARCHAR";
                    category = DataCategory.TEXT;
                }
                typeChanged = original != null;
                if (original != null && info != null) {
                    // Defaults are not carried across type changes; an old literal may not convert.
                    if (!typeChanged) {
                        defaultExpression = info.defaultValue();
                    } else if (info.defaultValue() != null && !info.defaultValue().isBlank()) {
                        warnings.add("Default for column \"" + def.name()
                                + "\" was dropped because its type changed");
                    }
                }
            }
            if (def.identity()) {
                identityCount++;
                if (category != DataCategory.INTEGER) {
                    errors.add(label + " (" + def.name() + "): identity requires an integer type");
                }
                if (def.nullable()) {
                    errors.add(label + " (" + def.name() + "): identity columns must be NOT NULL");
                }
                if (original != null && original.identity() && info != null
                        && info.identityGeneration() != null && !info.identityGeneration().isBlank()) {
                    identityGeneration = info.identityGeneration().toUpperCase(Locale.ROOT);
                }
                defaultExpression = null;
            }
            if (def.primaryKey() && def.nullable()) {
                errors.add(label + " (" + def.name() + "): primary key columns must be NOT NULL");
            }
            if (original != null && !original.name().equals(def.name())) {
                columnRenames.put(original.name(), def.name());
            }
            int pkOrder = 0;
            if (def.primaryKey()) {
                if (def.primaryKeyOrder() > 0) {
                    pkOrder = def.primaryKeyOrder();
                } else if (original != null && original.primaryKey() && original.pkPosition() > 0) {
                    pkOrder = original.pkPosition();
                } else {
                    pkOrder = 10_000 + i;
                }
            }
            planned.add(new PlannedColumn(original == null ? null : original.name(), def.name(), typeSql,
                    category, def.nullable(), def.primaryKey(), def.identity(), generated,
                    generationExpression, defaultExpression, identityGeneration, pkOrder));
        }
        if (identityCount > 1) {
            errors.add("At most one identity column is allowed");
        }
        Set<String> keptSources = new HashSet<>(usedSources);
        for (String oldName : originalByName.keySet()) {
            if (!keptSources.contains(oldName)) {
                droppedColumns.add(oldName);
            }
        }
        // Generated expressions cannot be rewritten safely; catch renamed/dropped references early.
        Set<String> referencedChanges = new HashSet<>(columnRenames.keySet());
        referencedChanges.addAll(droppedColumns);
        for (PlannedColumn col : planned) {
            if (!col.generated() || col.generationExpression() == null || referencedChanges.isEmpty()) {
                continue;
            }
            for (String changed : referencedChanges) {
                if (referencesIdentifier(col.generationExpression(), changed)) {
                    errors.add("Column \"" + col.name() + "\" generated expression references column \""
                            + changed + "\" which is being renamed or dropped; drop or recreate the "
                            + "generated column via SQL first");
                    break;
                }
            }
        }
        if (!errors.isEmpty()) {
            return null;
        }
        List<IndexInfo> indexes = new ArrayList<>();
        Set<String> droppedSet = new HashSet<>(droppedColumns);
        for (IndexInfo idx : IndexService.listIndexes(connection, oldRef)) {
            if (idx.primaryKey() || idx.generated() || idx.columns().isEmpty()) {
                continue;
            }
            List<IndexInfo.IndexColumn> mappedColumns = new ArrayList<>();
            boolean skip = false;
            for (IndexInfo.IndexColumn indexColumn : idx.columns()) {
                if (droppedSet.contains(indexColumn.columnName())) {
                    skip = true;
                    break;
                }
                String mappedName = columnRenames.getOrDefault(indexColumn.columnName(),
                        indexColumn.columnName());
                mappedColumns.add(new IndexInfo.IndexColumn(mappedName, indexColumn.descending()));
            }
            if (skip) {
                warnings.add("Index \"" + idx.name() + "\" was dropped because an indexed column was dropped");
            } else {
                indexes.add(new IndexInfo(idx.name(), idx.unique(), mappedColumns, false, false,
                        idx.indexType()));
            }
        }
        List<ViewRow> views = loadViews(connection, oldRef);
        if (rename && !views.isEmpty()) {
            for (ViewRow view : views) {
                warnings.add("View \"" + view.name() + "\" SQL still references the old table name \""
                        + oldRef.name() + "\"; edit the view if needed");
            }
        }
        if (!columnRenames.isEmpty() || !droppedColumns.isEmpty()) {
            for (ViewRow view : views) {
                warnings.add("View \"" + view.name() + "\" may need editing after column changes on "
                        + oldRef.displayName());
            }
            if (!droppedColumns.isEmpty()) {
                warnings.add("Dropped column(s) " + droppedColumns
                        + "; related display settings and style rules were removed");
            }
        }
        ConstraintDefs constraints = loadConstraints(connection, oldRef, newName, columnRenames, droppedColumns,
                pureRename, warnings, errors);
        if (!errors.isEmpty()) {
            return null;
        }
        return new Plan(oldRef, new TableRef(oldRef.schema(), newName), rename, pureRename, oldMeta, planned,
                indexes, columnRenames, droppedColumns, warnings, constraints);
    }

    private static boolean referencesIdentifier(String expression, String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return false;
        }
        String code = stripStringLiteralsAndComments(expression);
        if (code.contains(SqlIdentifiers.quote(identifier))) {
            return true;
        }
        try {
            java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(
                    "(?i)(?<![A-Za-z0-9_$\"])" + java.util.regex.Pattern.quote(identifier)
                            + "(?![A-Za-z0-9_$\"])");
            return pattern.matcher(code).find();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Removes single-quoted string literals and SQL comments (keeping double-quoted
     * identifiers intact) so identifier reference checks do not match literal text.
     */
    private static String stripStringLiteralsAndComments(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        int i = 0;
        while (i < sql.length()) {
            char ch = sql.charAt(i);
            if (ch == '\'') {
                out.append(' ');
                i++;
                while (i < sql.length()) {
                    if (sql.charAt(i) == '\'') {
                        if (i + 1 < sql.length() && sql.charAt(i + 1) == '\'') {
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    i++;
                }
            } else if (ch == '"') {
                out.append(ch);
                i++;
                while (i < sql.length()) {
                    char c = sql.charAt(i);
                    out.append(c);
                    i++;
                    if (c == '"') {
                        if (i < sql.length() && sql.charAt(i) == '"') {
                            out.append('"');
                            i++;
                            continue;
                        }
                        break;
                    }
                }
            } else if (ch == '-' && i + 1 < sql.length() && sql.charAt(i + 1) == '-') {
                out.append(' ');
                i += 2;
                while (i < sql.length() && sql.charAt(i) != '\n') {
                    i++;
                }
            } else if (ch == '/' && i + 1 < sql.length() && sql.charAt(i + 1) == '*') {
                out.append(' ');
                i += 2;
                while (i + 1 < sql.length() && !(sql.charAt(i) == '*' && sql.charAt(i + 1) == '/')) {
                    i++;
                }
                i = Math.min(sql.length(), i + 2);
            } else {
                out.append(ch);
                i++;
            }
        }
        return out.toString();
    }

    private static ConstraintDefs loadConstraints(Connection connection, TableRef oldRef, String newName,
                                                  Map<String, String> columnRenames, List<String> droppedColumns,
                                                  boolean pureRename, List<String> warnings, List<String> errors)
            throws SQLException {
        Map<String, String> types = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT CONSTRAINT_NAME, CONSTRAINT_TYPE FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS "
                        + "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? ORDER BY CONSTRAINT_NAME")) {
            ps.setString(1, oldRef.schema());
            ps.setString(2, oldRef.name());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    types.put(rs.getString(1), rs.getString(2));
                }
            }
        } catch (SQLException ignored) {
            // Non-H2 metadata provider: constraints are preserved only for the native rename path.
        }
        Map<String, List<OrderedName>> uniqueColumns = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT CONSTRAINT_NAME, COLUMN_NAME, ORDINAL_POSITION FROM INFORMATION_SCHEMA.KEY_COLUMN_USAGE "
                        + "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? ORDER BY CONSTRAINT_NAME, ORDINAL_POSITION")) {
            ps.setString(1, oldRef.schema());
            ps.setString(2, oldRef.name());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    uniqueColumns.computeIfAbsent(rs.getString(1), k -> new ArrayList<>())
                            .add(new OrderedName(rs.getInt(3), rs.getString(2)));
                }
            }
        } catch (SQLException ignored) {
            // Optional metadata.
        }
        List<UniqueConstraintDef> uniques = new ArrayList<>();
        List<CheckConstraintDef> checks = new ArrayList<>();
        Set<String> droppedSet = new HashSet<>(droppedColumns);
        for (Map.Entry<String, String> entry : types.entrySet()) {
            String name = entry.getKey();
            String type = entry.getValue() == null ? "" : entry.getValue().toUpperCase(Locale.ROOT);
            if (type.contains("UNIQUE")) {
                List<OrderedName> cols = uniqueColumns.getOrDefault(name, List.of());
                List<String> mapped = new ArrayList<>();
                boolean skip = false;
                for (OrderedName col : cols.stream().sorted(java.util.Comparator.comparingInt(OrderedName::ordinal))
                        .toList()) {
                    if (droppedSet.contains(col.name())) {
                        skip = true;
                        break;
                    }
                    mapped.add(columnRenames.getOrDefault(col.name(), col.name()));
                }
                if (skip || mapped.isEmpty()) {
                    warnings.add("Unique constraint \"" + name + "\" was dropped because a column was dropped");
                } else {
                    uniques.add(new UniqueConstraintDef(name, mapped));
                }
            } else if (type.contains("CHECK")) {
                String clause = null;
                try (PreparedStatement ps = connection.prepareStatement(
                        "SELECT CHECK_CLAUSE FROM INFORMATION_SCHEMA.CHECK_CONSTRAINTS "
                                + "WHERE CONSTRAINT_SCHEMA = ? AND CONSTRAINT_NAME = ?")) {
                    ps.setString(1, oldRef.schema());
                    ps.setString(2, name);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            clause = rs.getString(1);
                        }
                    }
                } catch (SQLException ignored) {
                    // Optional metadata.
                }
                if (clause != null && !clause.isBlank()) {
                    if (!columnRenames.isEmpty() || !droppedColumns.isEmpty()) {
                        errors.add("Table has CHECK constraint \"" + name
                                + "\"; rename/drop columns requires recreating that constraint via SQL console first");
                    } else {
                        checks.add(new CheckConstraintDef(name, clause));
                    }
                }
            }
        }
        List<ForeignKeyDef> fks = new ArrayList<>();
        List<OrderedForeignKey> imported = new ArrayList<>();
        DatabaseMetaData md = connection.getMetaData();
        try (ResultSet rs = md.getImportedKeys(null, oldRef.schema(), oldRef.name())) {
            while (rs.next()) {
                String parentSchema = rs.getString("PKTABLE_SCHEM");
                String parentTable = rs.getString("PKTABLE_NAME");
                if (!oldRef.schema().equals(rs.getString("FKTABLE_SCHEM"))
                        || !oldRef.name().equals(rs.getString("FKTABLE_NAME"))) {
                    continue;
                }
                imported.add(new OrderedForeignKey(rs.getString("FK_NAME"), rs.getShort("KEY_SEQ"),
                        rs.getString("FKCOLUMN_NAME"), parentSchema, parentTable,
                        rs.getString("PKCOLUMN_NAME"), rs.getShort("UPDATE_RULE"),
                        rs.getShort("DELETE_RULE")));
            }
        } catch (SQLException ignored) {
            // Optional metadata.
        }
        Map<String, List<OrderedForeignKey>> groupedFks = new LinkedHashMap<>();
        for (OrderedForeignKey fk : imported) {
            groupedFks.computeIfAbsent(fk.name(), k -> new ArrayList<>()).add(fk);
        }
        for (Map.Entry<String, List<OrderedForeignKey>> group : groupedFks.entrySet()) {
            List<OrderedForeignKey> rows = group.getValue().stream()
                    .sorted(java.util.Comparator.comparingInt(OrderedForeignKey::seq)).toList();
            OrderedForeignKey first = rows.get(0);
            boolean self = oldRef.schema().equals(first.parentSchema())
                    && oldRef.name().equals(first.parentTable());
            boolean skip = false;
            List<String> local = new ArrayList<>();
            List<String> parent = new ArrayList<>();
            for (OrderedForeignKey row : rows) {
                if (droppedSet.contains(row.localColumn())) {
                    skip = true;
                    break;
                }
                local.add(columnRenames.getOrDefault(row.localColumn(), row.localColumn()));
                String parentCol = row.parentColumn();
                if (self && droppedSet.contains(parentCol)) {
                    skip = true;
                    break;
                }
                if (self) {
                    parentCol = columnRenames.getOrDefault(parentCol, parentCol);
                }
                parent.add(parentCol);
            }
            if (skip) {
                warnings.add("Foreign key \"" + group.getKey()
                        + "\" was dropped because a column was dropped");
                continue;
            }
            String refSchema = first.parentSchema();
            String refTable = self ? newName : first.parentTable();
            fks.add(new ForeignKeyDef(group.getKey(), local, refSchema, refTable, parent,
                    actionSql(first.updateRule()), actionSql(first.deleteRule())));
        }
        if (!pureRename) {
            Set<String> externalRefs = new HashSet<>();
            try (ResultSet rs = md.getExportedKeys(null, oldRef.schema(), oldRef.name())) {
                while (rs.next()) {
                    String fkSchema = rs.getString("FKTABLE_SCHEM");
                    String fkTable = rs.getString("FKTABLE_NAME");
                    if (oldRef.schema().equals(fkSchema) && oldRef.name().equals(fkTable)) {
                        continue;
                    }
                    externalRefs.add(rs.getString("FK_NAME") + " on " + fkSchema + "." + fkTable);
                }
            } catch (SQLException ignored) {
                // Optional metadata.
            }
            for (String ref : externalRefs) {
                errors.add("Table \"" + oldRef.displayName() + "\" is referenced by foreign key " + ref
                        + "; drop that foreign key via SQL console before modifying this table");
            }
        }
        return new ConstraintDefs(uniques, checks, fks);
    }

    private record OrderedName(int ordinal, String name) {
    }

    private record OrderedForeignKey(String name, short seq, String localColumn, String parentSchema,
                                     String parentTable, String parentColumn, short updateRule,
                                     short deleteRule) {
    }

    private static String actionSql(short rule) {
        return switch (rule) {
            case DatabaseMetaData.importedKeyCascade -> "CASCADE";
            case DatabaseMetaData.importedKeyRestrict -> "RESTRICT";
            case DatabaseMetaData.importedKeySetNull -> "SET NULL";
            case DatabaseMetaData.importedKeySetDefault -> "SET DEFAULT";
            case DatabaseMetaData.importedKeyNoAction -> null;
            default -> null;
        };
    }

    private record GeneratedInfo(String expression, String defaultValue, String identityGeneration) {
    }

    private record ViewRow(String name, String sql) {
    }

    private static Map<String, GeneratedInfo> loadGeneratedInfo(Connection connection, TableRef ref)
            throws SQLException {
        Map<String, GeneratedInfo> result = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT COLUMN_NAME, GENERATION_EXPRESSION, COLUMN_DEFAULT, IS_GENERATED, IDENTITY_GENERATION "
                        + "FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?")) {
            ps.setString(1, ref.schema());
            ps.setString(2, ref.name());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    boolean generated = "ALWAYS".equalsIgnoreCase(rs.getString(4));
                    result.put(rs.getString(1), new GeneratedInfo(
                            generated ? rs.getString(2) : null, rs.getString(3), rs.getString(5)));
                }
            }
        } catch (SQLException ignored) {
            // Fall back to ColumnMeta defaults when generation metadata is unavailable.
        }
        return result;
    }

    private static List<ViewRow> loadViews(Connection connection, TableRef ref) throws SQLException {
        List<ViewRow> views = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT view_name, sql_text FROM _jtabular_view_ WHERE schema_name = ? AND table_name = ? "
                        + "ORDER BY view_name")) {
            ps.setString(1, ref.schema());
            ps.setString(2, ref.name());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    views.add(new ViewRow(rs.getString(1), rs.getString(2)));
                }
            }
        }
        return views;
    }

    public static AlterResult alter(Workspace workspace, TableModification spec) {
        boolean[] partial = {false};
        AlterResult result;
        try {
            result = workspace.withConnection(connection -> alterOnConnection(connection, spec, partial));
        } catch (StorageException e) {
            if (e.getCause() instanceof AlterException ae) {
                if (ae.partialState() || partial[0]) {
                    workspace.markDirty();
                    workspace.bumpGeneration();
                }
                throw ae;
            }
            if (partial[0]) {
                workspace.markDirty();
                workspace.bumpGeneration();
                throw new AlterException("Table modification failed: " + e.getMessage()
                        + "; the workspace may be partially modified. Discard the project or reopen the original file.",
                        true, e);
            }
            throw new AlterException("Table modification failed: " + e.getMessage()
                    + "; the original table is unchanged", false, e);
        } catch (AlterException e) {
            if (e.partialState() || partial[0]) {
                workspace.markDirty();
                workspace.bumpGeneration();
            }
            throw e;
        }
        workspace.markDirty();
        workspace.bumpGeneration();
        return result;
    }

    private record TempConstraint(String tempName, String originalName) {
    }

    private static AlterResult alterOnConnection(Connection connection, TableModification spec, boolean[] partial)
            throws SQLException {
        List<String> errors = new ArrayList<>();
        Plan plan = plan(connection, spec, errors);
        if (plan == null || !errors.isEmpty()) {
            throw new AlterException(errors.isEmpty() ? "Invalid table modification"
                    : String.join("\n", errors));
        }
        String schema = plan.oldRef().schema();
        String oldName = plan.oldRef().name();
        String newName = plan.newRef().name();
        if (plan.pureRename()) {
            long rowCount = count(connection, schema, oldName);
            try {
                execute(connection, "ALTER TABLE " + SqlIdentifiers.qualified(schema, oldName)
                        + " RENAME TO " + SqlIdentifiers.quote(newName));
            } catch (SQLException e) {
                throw new AlterException("Could not rename table \"" + oldName + "\": " + e.getMessage()
                        + "; the original table is unchanged", false, e);
            }
            List<String> warnings = new ArrayList<>(plan.warnings());
            try {
                updateMetadata(connection, plan, warnings);
            } catch (SQLException | RuntimeException e) {
                partial[0] = true;
                throw new AlterException("Table renamed to \"" + newName + "\", but metadata update failed: "
                        + e.getMessage() + ". The workspace may be partially modified; discard the project or "
                        + "reopen the original file.", true, e);
            }
            return new AlterResult(plan.oldRef(), plan.newRef(), rowCount, plan.indexes(), warnings);
        }
        TableRef targetRef;
        String createName;
        if (plan.rename()) {
            targetRef = plan.newRef();
            createName = newName;
        } else {
            targetRef = plan.oldRef();
            createName = internalName("_jtabular_alter_");
        }
        String createSql = createTableSql(schema, createName, plan.columns());
        try (Statement st = connection.createStatement()) {
            st.executeUpdate(createSql);
        }
        long rowCount = 0;
        long expected = count(connection, schema, oldName);
        List<TempConstraint> tempConstraints = new ArrayList<>();
        try {
            String copySql = copySql(schema, createName, plan, expected);
            if (copySql == null) {
                for (long i = 0; i < expected; i++) {
                    execute(connection, "INSERT INTO " + SqlIdentifiers.qualified(schema, createName)
                            + " DEFAULT VALUES");
                }
            } else {
                execute(connection, copySql);
            }
            rowCount = count(connection, schema, createName);
            if (rowCount != expected) {
                throw new AlterException("Row count validation failed after copy (" + rowCount
                        + " copied, " + expected + " expected)");
            }
            restartIdentity(connection, schema, createName, plan.columns());
            tempConstraints = addTempConstraints(connection, schema, createName, plan);
        } catch (SQLException | RuntimeException e) {
            boolean cleaned = dropTableSafely(connection, schema, createName);
            if (!cleaned) {
                partial[0] = true;
            }
            String suffix = cleaned ? "; the original table is unchanged"
                    : "; temporary table cleanup failed, so the workspace may contain an extra hidden table";
            if (e instanceof AlterException ae) {
                if (!cleaned && !ae.partialState()) {
                    throw new AlterException(ae.getMessage() + suffix, true, ae);
                }
                throw ae;
            }
            throw new AlterException("Could not copy table data: " + e.getMessage() + suffix, !cleaned, e);
        }
        List<IndexInfo> recreated = new ArrayList<>();
        if (plan.rename()) {
            // Rename path: final table already exists; drop old only after copy/constraint validation.
            try {
                execute(connection, "DROP TABLE " + SqlIdentifiers.qualified(schema, oldName));
            } catch (SQLException e) {
                boolean cleaned = dropTableSafely(connection, schema, createName);
                if (!cleaned) {
                    partial[0] = true;
                }
                throw new AlterException("Could not replace table \"" + oldName + "\": " + e.getMessage()
                        + (cleaned ? "; the original table is unchanged"
                        : "; temporary table cleanup failed, workspace may be partially modified"), !cleaned, e);
            }
            List<String> renameWarnings = new ArrayList<>(plan.warnings());
            try {
                renameTempConstraints(connection, targetRef, tempConstraints);
                recreateIndexes(connection, targetRef, plan.indexes(), recreated);
                updateMetadata(connection, plan, renameWarnings);
            } catch (SQLException | RuntimeException e) {
                partial[0] = true;
                throw new AlterException("Table renamed to \"" + newName + "\", but "
                        + (e.getMessage() == null ? "follow-up schema work failed" : e.getMessage())
                        + ". The workspace may be partially modified; discard the project or reopen the original file.",
                        true, e);
            }
            return new AlterResult(plan.oldRef(), targetRef, rowCount, recreated, renameWarnings);
        }
        // In-place modification: swap original -> backup, temp -> target, then drop backup.
        String backup = internalName("_jtabular_backup_");
        boolean oldRenamed = false;
        boolean tempRenamed = false;
        boolean backupDropped = false;
        try {
            execute(connection, "ALTER TABLE " + SqlIdentifiers.qualified(schema, oldName)
                    + " RENAME TO " + SqlIdentifiers.quote(backup));
            oldRenamed = true;
            execute(connection, "ALTER TABLE " + SqlIdentifiers.qualified(schema, createName)
                    + " RENAME TO " + SqlIdentifiers.quote(newName));
            tempRenamed = true;
            execute(connection, "DROP TABLE " + SqlIdentifiers.qualified(schema, backup));
            backupDropped = true;
            renameTempConstraints(connection, targetRef, tempConstraints);
            recreateIndexes(connection, targetRef, plan.indexes(), recreated);
            List<String> modifyWarnings = new ArrayList<>(plan.warnings());
            updateMetadata(connection, plan, modifyWarnings);
            return new AlterResult(plan.oldRef(), targetRef, rowCount, recreated, modifyWarnings);
        } catch (SQLException | RuntimeException e) {
            boolean restored = restoreSwap(connection, schema, oldName, newName, backup, createName,
                    oldRenamed, tempRenamed, backupDropped);
            boolean partialState = backupDropped || !restored;
            partial[0] = partialState;
            String state = partialState
                    ? "the workspace may be partially modified; discard the project or reopen the original file"
                    : "the original table was restored";
            if (e instanceof AlterException ae && ae.partialState() == partialState) {
                throw ae;
            }
            throw new AlterException("Table modification failed: " + e.getMessage()
                    + "; " + state, partialState, e);
        }
    }

    private static boolean restoreSwap(Connection connection, String schema, String oldName, String newName,
                                       String backup, String tempName, boolean oldRenamed, boolean tempRenamed,
                                       boolean backupDropped) {
        if (backupDropped) {
            return false;
        }
        try {
            if (tempRenamed) {
                dropTableIfExists(connection, schema, newName);
            }
            if (oldRenamed) {
                execute(connection, "ALTER TABLE " + SqlIdentifiers.qualified(schema, backup)
                        + " RENAME TO " + SqlIdentifiers.quote(oldName));
            } else {
                dropTableIfExists(connection, schema, tempName);
            }
            if (!tempRenamed) {
                dropTableIfExists(connection, schema, tempName);
            }
            return true;
        } catch (SQLException | RuntimeException ignored) {
            return false;
        }
    }

    private static List<TempConstraint> addTempConstraints(Connection connection, String schema, String tableName,
                                                           Plan plan) throws SQLException {
        List<TempConstraint> added = new ArrayList<>();
        String qualified = SqlIdentifiers.qualified(schema, tableName);
        for (UniqueConstraintDef unique : plan.constraints().uniques()) {
            String temp = internalName("_jtab_c_");
            List<String> cols = unique.columns().stream().map(SqlIdentifiers::quote).toList();
            execute(connection, "ALTER TABLE " + qualified + " ADD CONSTRAINT " + SqlIdentifiers.quote(temp)
                    + " UNIQUE (" + String.join(", ", cols) + ")");
            added.add(new TempConstraint(temp, unique.name()));
        }
        for (CheckConstraintDef check : plan.constraints().checks()) {
            String temp = internalName("_jtab_c_");
            execute(connection, "ALTER TABLE " + qualified + " ADD CONSTRAINT " + SqlIdentifiers.quote(temp)
                    + " CHECK (" + check.clause() + ")");
            added.add(new TempConstraint(temp, check.name()));
        }
        for (ForeignKeyDef fk : plan.constraints().foreignKeys()) {
            String temp = internalName("_jtab_c_");
            StringBuilder sql = new StringBuilder("ALTER TABLE ").append(qualified)
                    .append(" ADD CONSTRAINT ").append(SqlIdentifiers.quote(temp)).append(" FOREIGN KEY (");
            sql.append(fk.localColumns().stream().map(SqlIdentifiers::quote)
                    .reduce((a, b) -> a + ", " + b).orElse(""));
            String refTable = fk.refTable();
            if (fk.refSchema().equals(schema) && refTable.equals(plan.newRef().name())) {
                refTable = tableName; // self-reference targets the temp/new table itself
            }
            sql.append(") REFERENCES ").append(SqlIdentifiers.qualified(fk.refSchema(), refTable))
                    .append(" (");
            sql.append(fk.refColumns().stream().map(SqlIdentifiers::quote)
                    .reduce((a, b) -> a + ", " + b).orElse(""));
            sql.append(")");
            if (fk.updateAction() != null) {
                sql.append(" ON UPDATE ").append(fk.updateAction());
            }
            if (fk.deleteAction() != null) {
                sql.append(" ON DELETE ").append(fk.deleteAction());
            }
            execute(connection, sql.toString());
            added.add(new TempConstraint(temp, fk.name()));
        }
        return added;
    }

    private static void renameTempConstraints(Connection connection, TableRef target,
                                              List<TempConstraint> constraints) throws SQLException {
        String qualified = SqlIdentifiers.qualified(target.schema(), target.name());
        for (TempConstraint constraint : constraints) {
            execute(connection, "ALTER TABLE " + qualified + " RENAME CONSTRAINT "
                    + SqlIdentifiers.quote(constraint.tempName()) + " TO "
                    + SqlIdentifiers.quote(constraint.originalName()));
        }
    }

    private static String internalName(String prefix) {
        return prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }

    private static String createTableSql(String schema, String tableName, List<PlannedColumn> columns) {
        StringBuilder sql = new StringBuilder("CREATE TABLE ")
                .append(SqlIdentifiers.qualified(schema, tableName)).append(" (");
        List<Integer> pkIndexes = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            PlannedColumn col = columns.get(i);
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(SqlIdentifiers.quote(col.name())).append(' ').append(col.typeSql());
            if (col.generated()) {
                sql.append(" GENERATED ALWAYS AS (").append(col.generationExpression()).append(')');
            } else if (col.identity()) {
                String generation = col.identityGeneration() == null || col.identityGeneration().isBlank()
                        ? "BY DEFAULT" : col.identityGeneration().toUpperCase(Locale.ROOT);
                if (!generation.equals("ALWAYS") && !generation.equals("BY DEFAULT")) {
                    generation = "BY DEFAULT";
                }
                sql.append(" GENERATED ").append(generation).append(" AS IDENTITY");
            } else if (col.defaultExpression() != null && !col.defaultExpression().isBlank()) {
                sql.append(" DEFAULT ").append(col.defaultExpression());
            }
            boolean notNull = col.primaryKey() || !col.nullable() || col.identity();
            if (notNull) {
                sql.append(" NOT NULL");
            }
            if (col.primaryKey()) {
                pkIndexes.add(i);
            }
        }
        pkIndexes.sort((a, b) -> {
            int order = Integer.compare(columns.get(a).primaryKeyOrder(), columns.get(b).primaryKeyOrder());
            return order != 0 ? order : Integer.compare(a, b);
        });
        if (!pkIndexes.isEmpty()) {
            List<String> pk = pkIndexes.stream().map(i -> SqlIdentifiers.quote(columns.get(i).name())).toList();
            sql.append(", PRIMARY KEY (").append(String.join(", ", pk)).append(')');
        }
        sql.append(')');
        return sql.toString();
    }

    private static String copySql(String schema, String targetName, Plan plan, long expectedRows) {
        List<String> targetCols = new ArrayList<>();
        List<String> selectExprs = new ArrayList<>();
        for (PlannedColumn col : plan.columns()) {
            if (col.sourceName() != null && !col.generated()) {
                targetCols.add(SqlIdentifiers.quote(col.name()));
                selectExprs.add(SqlIdentifiers.quote(col.sourceName()));
            }
        }
        String target = SqlIdentifiers.qualified(schema, targetName);
        String source = SqlIdentifiers.qualified(schema, plan.oldRef().name());
        if (!targetCols.isEmpty()) {
            boolean overridingIdentity = plan.columns().stream().anyMatch(c -> c.identity()
                    && c.sourceName() != null && !c.generated()
                    && "ALWAYS".equalsIgnoreCase(c.identityGeneration()));
            return "INSERT INTO " + target + " (" + String.join(", ", targetCols) + ")"
                    + (overridingIdentity ? " OVERRIDING SYSTEM VALUE" : "") + " SELECT "
                    + String.join(", ", selectExprs) + " FROM " + source;
        }
        List<PlannedColumn> newCols = plan.columns().stream().filter(c -> !c.generated()).toList();
        if (newCols.isEmpty()) {
            return "INSERT INTO " + target + " SELECT FROM " + source + " WHERE 1=0";
        }
        if (expectedRows == 0) {
            return "INSERT INTO " + target + " (" + SqlIdentifiers.quote(newCols.get(0).name())
                    + ") SELECT NULL FROM " + source;
        }
        for (PlannedColumn col : newCols) {
            if (col.nullable() && !col.identity()) {
                return "INSERT INTO " + target + " (" + SqlIdentifiers.quote(col.name())
                        + ") SELECT NULL FROM " + source;
            }
        }
        for (PlannedColumn col : newCols) {
            if (col.defaultExpression() != null && !col.defaultExpression().isBlank() && !col.identity()) {
                return "INSERT INTO " + target + " (" + SqlIdentifiers.quote(col.name()) + ") SELECT "
                        + col.defaultExpression() + " FROM " + source;
            }
        }
        if (newCols.stream().anyMatch(PlannedColumn::identity)) {
            List<String> missing = newCols.stream()
                    .filter(c -> !c.identity() && !c.nullable()
                            && (c.defaultExpression() == null || c.defaultExpression().isBlank()))
                    .map(PlannedColumn::name).toList();
            if (!missing.isEmpty()) {
                throw new AlterException("Cannot preserve " + expectedRows + " row(s): new NOT NULL column(s) "
                        + missing + " have no default; the original table is unchanged");
            }
            return null; // caller inserts one DEFAULT VALUES row per original row
        }
        throw new AlterException("Cannot preserve " + expectedRows
                + " row(s) when all existing columns are dropped and every new column is NOT NULL "
                + "without a default; the original table is unchanged");
    }

    private static long count(Connection connection, String schema, String table) throws SQLException {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM "
                     + SqlIdentifiers.qualified(schema, table))) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static void restartIdentity(Connection connection, String schema, String table,
                                        List<PlannedColumn> columns) throws SQLException {
        for (PlannedColumn column : columns) {
            if (!column.identity()) {
                continue;
            }
            long next = 1;
            try (Statement st = connection.createStatement();
                 ResultSet rs = st.executeQuery("SELECT MAX(" + SqlIdentifiers.quote(column.name())
                         + ") FROM " + SqlIdentifiers.qualified(schema, table))) {
                if (rs.next()) {
                    long max = rs.getLong(1);
                    if (!rs.wasNull()) {
                        next = max == Long.MAX_VALUE ? Long.MAX_VALUE : max + 1;
                    }
                }
            }
            execute(connection, "ALTER TABLE " + SqlIdentifiers.qualified(schema, table)
                    + " ALTER COLUMN " + SqlIdentifiers.quote(column.name()) + " RESTART WITH " + next);
        }
    }

    private static void recreateIndexes(Connection connection, TableRef table, List<IndexInfo> indexes,
                                        List<IndexInfo> recreated) throws SQLException {
        for (IndexInfo index : indexes) {
            IndexService.CreateSpec spec = new IndexService.CreateSpec(index.name(), index.unique(),
                    index.columns());
            String sql = IndexService.createIndexSql(table, spec, index.name());
            try (Statement st = connection.createStatement()) {
                st.executeUpdate(sql);
            }
            recreated.add(index);
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement st = connection.createStatement()) {
            st.executeUpdate(sql);
        }
    }

    private static void executeQuietly(Connection connection, String sql) throws SQLException {
        execute(connection, sql);
    }

    private static void dropTableQuietly(Connection connection, String schema, String table) {
        dropTableSafely(connection, schema, table);
    }

    private static boolean dropTableSafely(Connection connection, String schema, String table) {
        try {
            dropTableIfExists(connection, schema, table);
            return true;
        } catch (SQLException ignored) {
            return false;
        }
    }

    private static void dropTableIfExists(Connection connection, String schema, String table) throws SQLException {
        try (Statement st = connection.createStatement()) {
            st.executeUpdate("DROP TABLE IF EXISTS " + SqlIdentifiers.qualified(schema, table));
        }
    }

    private record SettingRow(String scope, String owner, String name, String value) {
    }

    private record StyleRow(String scope, String owner, int ordinal, String column, String operator,
                            String lit1, String lit2, Integer fg, Integer bg, Boolean bold, Boolean italic) {
    }

    private static void updateMetadata(Connection connection, Plan plan, List<String> warnings)
            throws SQLException {
        String schema = plan.oldRef().schema();
        String oldTable = schema + "." + plan.oldRef().name();
        String newTable = schema + "." + plan.newRef().name();
        Map<String, String> colMap = plan.columnRenames();
        Set<String> dropped = new HashSet<>(plan.droppedColumns());
        boolean tableRenamed = !plan.oldRef().name().equals(plan.newRef().name());
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            if (tableRenamed) {
                try (PreparedStatement ps = connection.prepareStatement(
                        "UPDATE _jtabular_view_ SET table_name = ? WHERE schema_name = ? AND table_name = ?")) {
                    ps.setString(1, plan.newRef().name());
                    ps.setString(2, schema);
                    ps.setString(3, plan.oldRef().name());
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = connection.prepareStatement(
                        "UPDATE _jtabular_pivot_ SET table_name = ? WHERE schema_name = ? AND table_name = ?")) {
                    ps.setString(1, plan.newRef().name());
                    ps.setString(2, schema);
                    ps.setString(3, plan.oldRef().name());
                    ps.executeUpdate();
                } catch (SQLException ignored) {
                    // Older workspaces may not have the pivot table yet.
                }
            }
            List<SettingRow> settings = new ArrayList<>();
            try (Statement st = connection.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT scope, owner, name, \"value\" FROM _jtabular_setting_")) {
                while (rs.next()) {
                    settings.add(new SettingRow(rs.getString(1), rs.getString(2), rs.getString(3),
                            rs.getString(4)));
                }
            }
            List<SettingRow> newSettings = new ArrayList<>();
            int removedSettings = 0;
            for (SettingRow row : settings) {
                String owner = row.owner();
                boolean remove = false;
                if ("COLUMN".equals(row.scope())) {
                    if (owner.startsWith(oldTable + "#")) {
                        if (tableRenamed) {
                            owner = newTable + owner.substring(oldTable.length());
                        }
                        newSettings.add(new SettingRow(row.scope(), owner, row.name(), row.value()));
                        continue;
                    }
                    if (owner.startsWith(oldTable + ":")) {
                        String oldCol = owner.substring((oldTable + ":").length());
                        if (dropped.contains(oldCol)) {
                            remove = true;
                            removedSettings++;
                        } else {
                            String newCol = colMap.getOrDefault(oldCol, oldCol);
                            String prefix = tableRenamed ? newTable : oldTable;
                            owner = prefix + ":" + newCol;
                        }
                    }
                } else if (("TABLE".equals(row.scope()) || "VIEW".equals(row.scope())
                        || "PIVOT".equals(row.scope()))) {
                    if (owner.equals(oldTable)) {
                        owner = newTable;
                    } else if (owner.startsWith(oldTable + "#")) {
                        owner = newTable + owner.substring(oldTable.length());
                    }
                }
                if (!remove) {
                    newSettings.add(new SettingRow(row.scope(), owner, row.name(), row.value()));
                }
            }
            Map<String, SettingRow> dedupSettings = new LinkedHashMap<>();
            for (SettingRow row : newSettings) {
                dedupSettings.put(row.scope() + "\u0000" + row.owner() + "\u0000" + row.name(), row);
            }
            List<SettingRow> finalSettings = new ArrayList<>(dedupSettings.values());
            if (!finalSettings.equals(settings)) {
                try (Statement st = connection.createStatement()) {
                    st.executeUpdate("DELETE FROM _jtabular_setting_");
                }
                try (PreparedStatement ps = connection.prepareStatement(
                        "INSERT INTO _jtabular_setting_ (scope, owner, name, \"value\") VALUES (?, ?, ?, ?)")) {
                    for (SettingRow row : finalSettings) {
                        ps.setString(1, row.scope());
                        ps.setString(2, row.owner());
                        ps.setString(3, row.name());
                        ps.setString(4, row.value());
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                if (removedSettings > 0 && !warnings.stream().anyMatch(w -> w.contains("display settings"))) {
                    warnings.add("Removed display settings for dropped column(s)");
                }
            }
            List<StyleRow> styles = new ArrayList<>();
            try (Statement st = connection.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT owner_scope, owner_id, ordinal, column_name, operator, literal1, literal2, "
                                 + "fg_argb, bg_argb, bold, italic FROM _jtabular_style_rule_ "
                                 + "ORDER BY owner_scope, owner_id, ordinal")) {
                while (rs.next()) {
                    styles.add(new StyleRow(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getString(4),
                            rs.getString(5), rs.getString(6), rs.getString(7),
                            (Integer) rs.getObject(8), (Integer) rs.getObject(9),
                            (Boolean) rs.getObject(10), (Boolean) rs.getObject(11)));
                }
            }
            List<StyleRow> newStyles = new ArrayList<>();
            int removedRules = 0;
            for (StyleRow row : styles) {
                String owner = row.owner();
                if (!("TABLE".equals(row.scope()) || "VIEW".equals(row.scope())
                        || "PIVOT".equals(row.scope()))) {
                    newStyles.add(row);
                    continue;
                }
                boolean belongs = owner.equals(oldTable) || owner.startsWith(oldTable + "#");
                if (!belongs) {
                    newStyles.add(row);
                    continue;
                }
                if (tableRenamed) {
                    owner = newTable + owner.substring(oldTable.length());
                }
                String column = row.column();
                if ("TABLE".equals(row.scope())) {
                    // Table style rules target physical column names; view rules target output labels.
                    if (dropped.contains(column)) {
                        removedRules++;
                        continue;
                    }
                    column = colMap.getOrDefault(column, column);
                }
                newStyles.add(new StyleRow(row.scope(), owner, row.ordinal(), column, row.operator(),
                        row.lit1(), row.lit2(), row.fg(), row.bg(), row.bold(), row.italic()));
            }
            Map<String, List<StyleRow>> groupedStyles = new LinkedHashMap<>();
            for (StyleRow row : newStyles) {
                groupedStyles.computeIfAbsent(row.scope() + "\u0000" + row.owner(), key -> new ArrayList<>())
                        .add(row);
            }
            List<StyleRow> finalStyles = new ArrayList<>();
            for (List<StyleRow> group : groupedStyles.values()) {
                int ordinal = 0;
                for (StyleRow row : group) {
                    finalStyles.add(new StyleRow(row.scope(), row.owner(), ordinal++, row.column(),
                            row.operator(), row.lit1(), row.lit2(), row.fg(), row.bg(), row.bold(),
                            row.italic()));
                }
            }
            if (!finalStyles.equals(styles)) {
                try (Statement st = connection.createStatement()) {
                    st.executeUpdate("DELETE FROM _jtabular_style_rule_");
                }
                try (PreparedStatement ps = connection.prepareStatement(
                        "INSERT INTO _jtabular_style_rule_ (owner_scope, owner_id, ordinal, column_name, operator, "
                                + "literal1, literal2, fg_argb, bg_argb, bold, italic) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                    for (StyleRow row : finalStyles) {
                        ps.setString(1, row.scope());
                        ps.setString(2, row.owner());
                        ps.setInt(3, row.ordinal());
                        ps.setString(4, row.column());
                        ps.setString(5, row.operator());
                        ps.setString(6, row.lit1());
                        ps.setString(7, row.lit2());
                        if (row.fg() == null) {
                            ps.setNull(8, java.sql.Types.INTEGER);
                        } else {
                            ps.setInt(8, row.fg());
                        }
                        if (row.bg() == null) {
                            ps.setNull(9, java.sql.Types.INTEGER);
                        } else {
                            ps.setInt(9, row.bg());
                        }
                        if (row.bold() == null) {
                            ps.setNull(10, java.sql.Types.BOOLEAN);
                        } else {
                            ps.setBoolean(10, row.bold());
                        }
                        if (row.italic() == null) {
                            ps.setNull(11, java.sql.Types.BOOLEAN);
                        } else {
                            ps.setBoolean(11, row.italic());
                        }
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                if (removedRules > 0) {
                    warnings.add("Removed " + removedRules + " conditional style rule(s) for dropped column(s)");
                }
            }
            connection.commit();
        } catch (SQLException | RuntimeException e) {
            try {
                connection.rollback();
            } catch (SQLException rollbackFailure) {
                e.addSuppressed(rollbackFailure);
            }
            throw e;
        } finally {
            try {
                connection.setAutoCommit(autoCommit);
            } catch (SQLException ignored) {
                // best effort
            }
        }
    }
}
