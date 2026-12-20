package net.weichware.jtable.views;

import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.SchemaIntrospector;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.model.TypeConverter;
import net.weichware.jtable.query.SqlStatementSplitter;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Validation and preview of saved view SQL: single SELECT/WITH statement, parsed by the
 * SQL statement splitter, no {@code ?} parameters outside literals/comments, and executable
 * by H2 with unique output column labels.
 */
public final class ViewValidator {

    public record ValidationResult(boolean valid, String errorMessage, String normalizedSql, TableMeta meta) {
        public List<String> labels() {
            if (meta == null) {
                return List.of();
            }
            return meta.columns().stream().map(ColumnMeta::name).toList();
        }
    }

    public record PreviewResult(boolean valid, String errorMessage, TableMeta meta, Object[][] rows) {
    }

    private ViewValidator() {
    }

    public static ValidationResult validate(Workspace workspace, String sql) {
        try {
            return workspace.withConnection(connection -> validate(connection, sql));
        } catch (StorageException e) {
            String message = e.getMessage() == null || e.getMessage().isBlank()
                    ? "Could not validate view SQL" : e.getMessage();
            return new ValidationResult(false, message, null, null);
        }
    }

    public static ValidationResult validate(Connection connection, String sql) {
        String precheck = precheckSql(sql);
        if (precheck != null) {
            return new ValidationResult(false, precheck, null, null);
        }
        String statementSql = normalizedStatement(sql);
        if (statementSql == null) {
            return new ValidationResult(false, "View SQL must not be empty", null, null);
        }
        String keyword = firstKeyword(statementSql);
        if (!"SELECT".equals(keyword) && !"WITH".equals(keyword)) {
            return new ValidationResult(false,
                    "View SQL must be a SELECT or WITH ... SELECT statement", statementSql, null);
        }
        if (containsParameterMarker(statementSql)) {
            return new ValidationResult(false,
                    "View SQL must not contain ? parameters (use literal values)", statementSql, null);
        }
        // Validate with H2 using the M0-verified derived-table wrapper.
        try (PreparedStatement ps = connection.prepareStatement("SELECT * FROM (" + statementSql + "\n) LIMIT 0");
             ResultSet rs = ps.executeQuery()) {
            ResultSetMetaData md = rs.getMetaData();
            List<ColumnMeta> columns = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            int count = md.getColumnCount();
            for (int i = 1; i <= count; i++) {
                String label = md.getColumnLabel(i);
                if (label == null || label.isBlank()) {
                    label = md.getColumnName(i);
                }
                if (label == null || label.isBlank()) {
                    return new ValidationResult(false,
                            "View SQL produced a blank output column label at position " + i
                                    + "; alias columns uniquely in the SELECT list", statementSql, null);
                }
                if (!seen.add(label)) {
                    return new ValidationResult(false,
                            "View SQL has duplicate output column label \"" + label
                                    + "\"; alias columns uniquely in the SELECT list", statementSql, null);
                }
                int jdbcType = md.getColumnType(i);
                String typeName = md.getColumnTypeName(i);
                if (typeName == null) {
                    typeName = "";
                }
                DataCategory category = SchemaIntrospector.mapCategory(typeName, jdbcType);
                columns.add(new ColumnMeta(label, jdbcType, typeName, md.getPrecision(i), md.getScale(i),
                        true, i, null, false, 0, false, false, category));
            }
            if (columns.isEmpty()) {
                return new ValidationResult(false, "View SQL produced no output columns", statementSql, null);
            }
            TableMeta meta = new TableMeta(new TableRef("RESULT", "View"), columns);
            return new ValidationResult(true, null, statementSql, meta);
        } catch (SQLException e) {
            String message = e.getMessage() == null || e.getMessage().isBlank()
                    ? "SQL execution failed" : e.getMessage();
            String lower = message.toLowerCase(Locale.ROOT);
            if (lower.contains("duplicate column")) {
                message = message + "; alias columns uniquely in the SELECT list (each output label must be unique)";
            }
            return new ValidationResult(false, "Invalid view SQL: " + message, statementSql, null);
        }
    }

    public static PreviewResult preview(Workspace workspace, String sql, int limit) {
        try {
            return workspace.withConnection(connection -> preview(connection, sql, limit));
        } catch (StorageException e) {
            String message = e.getMessage() == null || e.getMessage().isBlank()
                    ? "Could not preview view SQL" : e.getMessage();
            return new PreviewResult(false, message, null, new Object[0][]);
        }
    }

    public static PreviewResult preview(Connection connection, String sql, int limit) {
        ValidationResult validation = validate(connection, sql);
        if (!validation.valid()) {
            return new PreviewResult(false, validation.errorMessage(), null, new Object[0][]);
        }
        int capped = Math.max(1, Math.min(limit <= 0 ? 50 : limit, 500));
        String statementSql = validation.normalizedSql();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT * FROM (" + statementSql + "\n) LIMIT " + capped);
             ResultSet rs = ps.executeQuery()) {
            List<ColumnMeta> columns = validation.meta().columns();
            List<Object[]> rows = new ArrayList<>();
            while (rs.next()) {
                Object[] row = new Object[columns.size()];
                for (int i = 0; i < columns.size(); i++) {
                    ColumnMeta column = columns.get(i);
                    if (column.isBlob()) {
                        row[i] = rs.getBytes(i + 1);
                    } else if (column.isClob()) {
                        row[i] = rs.getString(i + 1);
                    } else {
                        row[i] = TypeConverter.normalize(rs.getObject(i + 1));
                    }
                }
                rows.add(row);
            }
            return new PreviewResult(true, null, validation.meta(), rows.toArray(new Object[0][]));
        } catch (SQLException e) {
            String message = e.getMessage() == null || e.getMessage().isBlank()
                    ? "SQL preview failed" : e.getMessage();
            return new PreviewResult(false, "Invalid view SQL: " + message, null, new Object[0][]);
        }
    }

    /** Returns a user-facing error for pre-execution checks, or null when the SQL passes them. */
    private static String precheckSql(String sql) {
        if (sql == null || sql.trim().isEmpty()) {
            return "View SQL must not be empty";
        }
        List<SqlStatementSplitter.Statement> statements;
        try {
            statements = SqlStatementSplitter.split(sql);
        } catch (SqlStatementSplitter.SqlSplitException e) {
            return "View SQL is invalid: " + e.getMessage();
        }
        if (statements.isEmpty()) {
            return "View SQL must not be empty";
        }
        if (statements.size() > 1) {
            return "View SQL must contain a single SELECT/WITH statement (multiple statements found)";
        }
        return null;
    }

    static String normalizedStatement(String sql) {
        if (sql == null) {
            return null;
        }
        try {
            List<SqlStatementSplitter.Statement> statements = SqlStatementSplitter.split(sql);
            if (statements.size() != 1) {
                return null;
            }
            return statements.get(0).sql();
        } catch (SqlStatementSplitter.SqlSplitException e) {
            return null;
        }
    }

    static String firstKeyword(String sql) {
        int i = skipWhitespaceAndComments(sql, 0);
        int start = i;
        int length = sql.length();
        while (i < length && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_')) {
            i++;
        }
        return start == i ? "" : sql.substring(start, i).toUpperCase(Locale.ROOT);
    }

    /** True when a '?' appears outside string/identifier literals, comments and dollar quotes. */
    static boolean containsParameterMarker(String sql) {
        int i = 0;
        int length = sql.length();
        while (i < length) {
            char ch = sql.charAt(i);
            if (ch == '-' && i + 1 < length && sql.charAt(i + 1) == '-') {
                i += 2;
                while (i < length && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') {
                    i++;
                }
            } else if (ch == '/' && i + 1 < length && sql.charAt(i + 1) == '*') {
                int depth = 1;
                i += 2;
                while (i < length && depth > 0) {
                    if (sql.charAt(i) == '/' && i + 1 < length && sql.charAt(i + 1) == '*') {
                        depth++;
                        i += 2;
                    } else if (sql.charAt(i) == '*' && i + 1 < length && sql.charAt(i + 1) == '/') {
                        depth--;
                        i += 2;
                    } else {
                        i++;
                    }
                }
            } else if (ch == '\'' || ch == '"') {
                char quote = ch;
                i++;
                while (i < length) {
                    if (sql.charAt(i) == quote) {
                        if (i + 1 < length && sql.charAt(i + 1) == quote) {
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    i++;
                }
            } else if (ch == '$' && i + 1 < length && sql.charAt(i + 1) == '$') {
                int close = sql.indexOf("$$", i + 2);
                i = close < 0 ? length : close + 2;
            } else if (ch == '?') {
                return true;
            } else {
                i++;
            }
        }
        return false;
    }

    private static int skipWhitespaceAndComments(String sql, int index) {
        int i = index;
        int length = sql.length();
        while (i < length) {
            char ch = sql.charAt(i);
            if (Character.isWhitespace(ch)) {
                i++;
            } else if (ch == '-' && i + 1 < length && sql.charAt(i + 1) == '-') {
                i += 2;
                while (i < length && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') {
                    i++;
                }
            } else if (ch == '/' && i + 1 < length && sql.charAt(i + 1) == '*') {
                int depth = 1;
                i += 2;
                while (i < length && depth > 0) {
                    if (sql.charAt(i) == '/' && i + 1 < length && sql.charAt(i + 1) == '*') {
                        depth++;
                        i += 2;
                    } else if (sql.charAt(i) == '*' && i + 1 < length && sql.charAt(i + 1) == '/') {
                        depth--;
                        i += 2;
                    } else {
                        i++;
                    }
                }
            } else {
                break;
            }
        }
        return i;
    }
}
