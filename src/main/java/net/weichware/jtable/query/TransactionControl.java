package net.weichware.jtable.query;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Detects transaction-control statements rejected by the M2 SQL console: the console runs
 * each statement with auto-commit and does not support cross-statement transactions.
 */
public final class TransactionControl {

    private TransactionControl() {
    }

    /** True when the statement is transaction control or changes auto-commit behavior. */
    public static boolean isRejected(String sql) {
        List<String> tokens = leadingTokens(sql, 3);
        if (tokens.isEmpty()) {
            return false;
        }
        String first = tokens.get(0);
        String second = tokens.size() > 1 ? tokens.get(1) : "";
        return switch (first) {
            case "BEGIN", "COMMIT", "ROLLBACK", "SAVEPOINT" -> true;
            case "START" -> second.equals("TRANSACTION");
            case "SET" -> second.equals("AUTOCOMMIT") || (second.equals("TRANSACTION")
                    && tokens.size() > 2);
            case "PREPARE" -> second.equals("COMMIT");
            case "RELEASE" -> second.equals("SAVEPOINT");
            default -> false;
        };
    }

    /** Human-readable rejection text including statement number and original offset. */
    public static String rejectionMessage(int statementNumber, int offset, String sql) {
        List<String> tokens = leadingTokens(sql, 2);
        String keyword = String.join(" ", tokens);
        if (keyword.isBlank()) {
            keyword = "transaction control";
        }
        return "Statement " + statementNumber + " (offset " + offset + "): transaction control is not "
                + "supported in the SQL console (" + keyword.toUpperCase(Locale.ROOT) + ")";
    }

    /** Extracts the first few unquoted identifier keywords, skipping whitespace and comments. */
    public static List<String> leadingTokens(String sql, int max) {
        List<String> tokens = new ArrayList<>();
        if (sql == null) {
            return tokens;
        }
        int i = 0;
        int length = sql.length();
        while (i < length && tokens.size() < max) {
            char ch = sql.charAt(i);
            if (Character.isWhitespace(ch)) {
                i++;
                continue;
            }
            if (ch == '-' && i + 1 < length && sql.charAt(i + 1) == '-') {
                i += 2;
                while (i < length && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') {
                    i++;
                }
                continue;
            }
            if (ch == '/' && i + 1 < length && sql.charAt(i + 1) == '*') {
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
                continue;
            }
            if (Character.isLetter(ch) || ch == '_') {
                int start = i;
                i++;
                while (i < length && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_')) {
                    i++;
                }
                tokens.add(sql.substring(start, i).toUpperCase(Locale.ROOT));
                continue;
            }
            // Some other token (literal, punctuation): stop keyword detection at the first
            // meaningful non-identifier token for these leading constructs.
            break;
        }
        return tokens;
    }
}
