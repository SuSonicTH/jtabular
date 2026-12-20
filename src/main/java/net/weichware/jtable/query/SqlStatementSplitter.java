package net.weichware.jtable.query;

import java.util.ArrayList;
import java.util.List;

/**
 * Small SQL script splitter for the SQL console. Splits on top-level semicolons while
 * respecting single-quoted strings (with doubled quotes), double-quoted identifiers (with
 * doubled quotes), {@code --} line comments, {@code /* ... *}{@code /} block comments
 * (nestable) and H2 {@code $$...$$} dollar-quoted blocks.
 *
 * <p>Leading whitespace/comments are skipped and the recorded offset is the 0-based index
 * of the first meaningful character of each statement in the original script. Empty and
 * comment-only segments are ignored. Statement numbers are 1-based over meaningful
 * statements. Unclosed constructs raise {@link SqlSplitException} carrying the original
 * offset.</p>
 */
public final class SqlStatementSplitter {

    public record Statement(int number, int offset, String sql) {
    }

    public static final class SqlSplitException extends IllegalArgumentException {
        private final int offset;

        public SqlSplitException(String message, int offset) {
            super(message + " (offset " + offset + ")");
            this.offset = offset;
        }

        public int offset() {
            return offset;
        }
    }

    private SqlStatementSplitter() {
    }

    public static List<Statement> split(String script) {
        String text = script == null ? "" : script;
        List<Statement> statements = new ArrayList<>();
        int length = text.length();
        int i = 0;
        int statementStart = -1;

        while (i < length) {
            char ch = text.charAt(i);
            if (ch == '-' && i + 1 < length && text.charAt(i + 1) == '-') {
                // Line comment. If it is inside a statement it remains part of the text.
                i += 2;
                while (i < length && text.charAt(i) != '\n' && text.charAt(i) != '\r') {
                    i++;
                }
                continue;
            }
            if (ch == '/' && i + 1 < length && text.charAt(i + 1) == '*') {
                i = skipBlockComment(text, i);
                continue;
            }
            if (Character.isWhitespace(ch)) {
                i++;
                continue;
            }
            if (ch == ';') {
                if (statementStart >= 0) {
                    addStatement(statements, text, statementStart, i);
                    statementStart = -1;
                }
                i++;
                continue;
            }
            if (statementStart < 0) {
                statementStart = i;
            }
            if (ch == '\'') {
                i = scanQuoted(text, i, '\'', "Unterminated string literal");
            } else if (ch == '"') {
                i = scanQuoted(text, i, '"', "Unterminated quoted identifier");
            } else if (ch == '$' && i + 1 < length && text.charAt(i + 1) == '$') {
                i = scanDollarQuote(text, i);
            } else {
                i++;
            }
        }

        if (statementStart >= 0) {
            addStatement(statements, text, statementStart, length);
        }
        return List.copyOf(statements);
    }

    private static void addStatement(List<Statement> statements, String text, int start, int end) {
        int trimmedEnd = end;
        while (trimmedEnd > start && Character.isWhitespace(text.charAt(trimmedEnd - 1))) {
            trimmedEnd--;
        }
        if (trimmedEnd <= start) {
            return;
        }
        String sql = text.substring(start, trimmedEnd);
        if (onlyCommentsOrWhitespace(sql)) {
            return;
        }
        statements.add(new Statement(statements.size() + 1, start, sql));
    }

    private static boolean onlyCommentsOrWhitespace(String sql) {
        int i = 0;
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
                try {
                    i = skipBlockComment(sql, i);
                } catch (SqlSplitException e) {
                    return false;
                }
            } else {
                return false;
            }
        }
        return true;
    }

    private static int skipBlockComment(String text, int start) {
        int depth = 1;
        int i = start + 2;
        int length = text.length();
        while (i < length) {
            char ch = text.charAt(i);
            if (ch == '/' && i + 1 < length && text.charAt(i + 1) == '*') {
                depth++;
                i += 2;
            } else if (ch == '*' && i + 1 < length && text.charAt(i + 1) == '/') {
                depth--;
                i += 2;
                if (depth == 0) {
                    return i;
                }
            } else {
                i++;
            }
        }
        throw new SqlSplitException("Unterminated block comment", start);
    }

    private static int scanQuoted(String text, int start, char quote, String errorLabel) {
        int i = start + 1;
        int length = text.length();
        while (i < length) {
            char ch = text.charAt(i);
            if (ch == quote) {
                if (i + 1 < length && text.charAt(i + 1) == quote) {
                    i += 2; // doubled quote escapes the quote character
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        throw new SqlSplitException(errorLabel, start);
    }

    private static int scanDollarQuote(String text, int start) {
        int close = text.indexOf("$$", start + 2);
        if (close < 0) {
            throw new SqlSplitException("Unterminated dollar-quoted block", start);
        }
        return close + 2;
    }
}
