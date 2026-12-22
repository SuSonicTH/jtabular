package net.weichware.jtable.m0;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * M0 prototype of SQL statement splitting and view-SQL validation. The production splitter
 * arrives in M2 and validator in M3; this prototype verifies the SQL splitting and view
 * validation rules.
 */
public final class SqlPrototype {

    private static final Pattern SELECT_OR_WITH = Pattern.compile("(?is)^(SELECT|WITH)\\b.*");

    private SqlPrototype() {
    }

    public record SqlStatement(String sql, int offset) {
    }

    public record Validation(boolean valid, String error, List<String> labels, List<String> typeNames) {
    }

    /** Splits on top-level semicolons, honoring strings, identifiers, comments and $$ blocks. */
    public static List<SqlStatement> split(String input) {
        List<SqlStatement> result = new ArrayList<>();
        if (input == null) {
            return result;
        }
        int n = input.length();
        int i = 0;
        int statementStart = -1;
        int statementEnd = -1;

        while (i < n) {
            char ch = input.charAt(i);
            if (Character.isWhitespace(ch)) {
                i++;
                continue;
            }
            if (startsWith(input, i, "--")) {
                i = skipLineComment(input, i);
                continue;
            }
            if (startsWith(input, i, "/*")) {
                i = skipBlockComment(input, i);
                continue;
            }
            if (ch == ';') {
                if (statementStart >= 0) {
                    result.add(new SqlStatement(input.substring(statementStart, statementEnd), statementStart));
                    statementStart = -1;
                    statementEnd = -1;
                }
                i++;
                continue;
            }
            if (statementStart < 0) {
                statementStart = i;
            }
            int tokenEnd;
            if (ch == '\'') {
                tokenEnd = skipQuoted(input, i, '\'');
            } else if (ch == '"') {
                tokenEnd = skipQuoted(input, i, '"');
            } else if (startsWith(input, i, "$$")) {
                tokenEnd = skipDollarQuoted(input, i);
            } else {
                tokenEnd = i + 1;
            }
            statementEnd = tokenEnd;
            i = tokenEnd;
        }
        if (statementStart >= 0) {
            result.add(new SqlStatement(input.substring(statementStart, statementEnd), statementStart));
        }
        return result;
    }

    public static Validation validate(Connection connection, String sql) {
        List<SqlStatement> statements = split(sql);
        if (statements.isEmpty()) {
            return invalid("SQL is empty");
        }
        if (statements.size() > 1) {
            return invalid("Only a single SELECT/WITH statement is allowed (found " + statements.size() + ")");
        }
        SqlStatement statement = statements.get(0);
        if (!SELECT_OR_WITH.matcher(statement.sql()).matches()) {
            return invalid("Only SELECT or WITH queries are allowed");
        }
        if (containsParameterMarker(statement.sql())) {
            return invalid("SQL parameters (?) are not supported in views");
        }
        String wrapped = "SELECT * FROM (" + statement.sql() + ") LIMIT 0";
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(wrapped)) {
            ResultSetMetaData md = rs.getMetaData();
            List<String> labels = new ArrayList<>();
            List<String> typeNames = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (int col = 1; col <= md.getColumnCount(); col++) {
                String label = md.getColumnLabel(col);
                if (!seen.add(label)) {
                    return invalid("Duplicate output column label \"" + label + "\"; alias columns uniquely");
                }
                labels.add(label);
                typeNames.add(md.getColumnTypeName(col));
            }
            return new Validation(true, null, List.copyOf(labels), List.copyOf(typeNames));
        } catch (SQLException e) {
            return invalid(e.getMessage());
        }
    }

    private static Validation invalid(String error) {
        return new Validation(false, error, List.of(), List.of());
    }

    static boolean containsParameterMarker(String sql) {
        int i = 0;
        int n = sql.length();
        while (i < n) {
            char ch = sql.charAt(i);
            if (ch == '\'') {
                i = skipQuoted(sql, i, '\'');
            } else if (ch == '"') {
                i = skipQuoted(sql, i, '"');
            } else if (startsWith(sql, i, "--")) {
                i = skipLineComment(sql, i);
            } else if (startsWith(sql, i, "/*")) {
                i = skipBlockComment(sql, i);
            } else if (startsWith(sql, i, "$$")) {
                i = skipDollarQuoted(sql, i);
            } else if (ch == '?') {
                return true;
            } else {
                i++;
            }
        }
        return false;
    }

    private static boolean startsWith(String input, int index, String prefix) {
        return input.startsWith(prefix, index);
    }

    private static int skipLineComment(String input, int start) {
        int j = input.indexOf('\n', start);
        return j < 0 ? input.length() : j + 1;
    }

    private static int skipBlockComment(String input, int start) {
        int end = input.indexOf("*/", start + 2);
        return end < 0 ? input.length() : end + 2;
    }

    private static int skipQuoted(String input, int start, char quote) {
        int i = start + 1;
        while (i < input.length()) {
            if (input.charAt(i) == quote) {
                if (i + 1 < input.length() && input.charAt(i + 1) == quote) {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        return input.length();
    }

    private static int skipDollarQuoted(String input, int start) {
        int end = input.indexOf("$$", start + 2);
        return end < 0 ? input.length() : end + 2;
    }
}
