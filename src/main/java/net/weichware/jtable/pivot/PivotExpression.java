package net.weichware.jtable.pivot;

import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.storage.SqlIdentifiers;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Small parser and SQL renderer for optional custom value expressions. Only source column
 * references, literals, arithmetic, parentheses and a whitelist of scalar functions are
 * accepted; raw SQL, subqueries, comments and statement separators are rejected.
 */
public final class PivotExpression {

    private static final Set<String> FUNCTIONS = Set.of(
            "ABS", "ROUND", "COALESCE", "NULLIF", "UPPER", "LOWER", "TRIM", "LENGTH", "CEIL", "FLOOR");
    private static final Pattern CAST_TYPE = Pattern.compile(
            "^(TINYINT|SMALLINT|INTEGER|INT|BIGINT|DECIMAL|NUMERIC|DOUBLE|REAL|FLOAT|VARCHAR|CHAR|"
                    + "BOOLEAN|DATE|TIME|TIMESTAMP)(\\s*\\(\\s*\\d+(\\s*,\\s*\\d+)?\\s*\\))?"
                    + "(\\s+WITH\\s+TIME\\s+ZONE)?$");
    private static final Pattern NUMBER = Pattern.compile(
            "^(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?$");

    private final Node root;
    private final String source;

    private PivotExpression(Node root, String source) {
        this.root = root;
        this.source = source;
    }

    public static PivotExpression parse(String input) {
        if (input == null || input.isBlank()) {
            throw new IllegalArgumentException("Expression is empty");
        }
        Parser parser = new Parser(input);
        Node root = parser.parseExpression();
        parser.expectEnd();
        return new PivotExpression(root, input.trim());
    }

    public String source() {
        return source;
    }

    public Set<String> columns() {
        Set<String> columns = new LinkedHashSet<>();
        root.collectColumns(columns);
        return Set.copyOf(columns);
    }

    public String toSql(String alias) {
        return root.toSql(alias);
    }

    public boolean isBareColumn() {
        return root instanceof ColumnNode;
    }

    /** Best-effort result category used for metadata and numeric display-mode validation. */
    public DataCategory inferCategory(TableMeta meta) {
        return root.inferCategory(meta);
    }

    private static ColumnMeta findColumn(TableMeta meta, String name) {
        if (meta == null) {
            return null;
        }
        ColumnMeta exact = meta.column(name);
        if (exact != null) {
            return exact;
        }
        for (ColumnMeta column : meta.columns()) {
            if (column.name().equalsIgnoreCase(name)) {
                return column;
            }
        }
        return null;
    }

    private sealed interface Node permits NumberNode, StringNode, NullNode, ColumnNode, UnaryNode,
            BinaryNode, FunctionNode, CastNode {
        String toSql(String alias);

        void collectColumns(Set<String> columns);

        default DataCategory inferCategory(TableMeta meta) {
            return DataCategory.OTHER;
        }
    }

    private record NumberNode(String text) implements Node {
        @Override
        public String toSql(String alias) {
            return text;
        }

        @Override
        public void collectColumns(Set<String> columns) {
        }

        @Override
        public DataCategory inferCategory(TableMeta meta) {
            return DataCategory.DECIMAL;
        }
    }

    private record StringNode(String value) implements Node {
        @Override
        public String toSql(String alias) {
            return "'" + value.replace("'", "''") + "'";
        }

        @Override
        public void collectColumns(Set<String> columns) {
        }

        @Override
        public DataCategory inferCategory(TableMeta meta) {
            return DataCategory.TEXT;
        }
    }

    private record NullNode() implements Node {
        @Override
        public String toSql(String alias) {
            return "NULL";
        }

        @Override
        public void collectColumns(Set<String> columns) {
        }
    }

    private record ColumnNode(String name) implements Node {
        @Override
        public String toSql(String alias) {
            String ref = SqlIdentifiers.quote(name);
            return alias == null || alias.isBlank() ? ref : alias + "." + ref;
        }

        @Override
        public void collectColumns(Set<String> columns) {
            columns.add(name);
        }

        @Override
        public DataCategory inferCategory(TableMeta meta) {
            ColumnMeta column = findColumn(meta, name);
            return column == null ? DataCategory.OTHER : column.category();
        }
    }

    private record UnaryNode(char operator, Node operand) implements Node {
        @Override
        public String toSql(String alias) {
            return operator + "(" + operand.toSql(alias) + ")";
        }

        @Override
        public void collectColumns(Set<String> columns) {
            operand.collectColumns(columns);
        }

        @Override
        public DataCategory inferCategory(TableMeta meta) {
            return DataCategory.DECIMAL;
        }
    }

    private record BinaryNode(char operator, Node left, Node right) implements Node {
        @Override
        public String toSql(String alias) {
            return "(" + left.toSql(alias) + " " + operator + " " + right.toSql(alias) + ")";
        }

        @Override
        public void collectColumns(Set<String> columns) {
            left.collectColumns(columns);
            right.collectColumns(columns);
        }

        @Override
        public DataCategory inferCategory(TableMeta meta) {
            return DataCategory.DECIMAL;
        }
    }

    private record FunctionNode(String name, List<Node> args) implements Node {
        @Override
        public String toSql(String alias) {
            List<String> rendered = new ArrayList<>();
            for (Node arg : args) {
                rendered.add(arg.toSql(alias));
            }
            return name + "(" + String.join(", ", rendered) + ")";
        }

        @Override
        public void collectColumns(Set<String> columns) {
            for (Node arg : args) {
                arg.collectColumns(columns);
            }
        }

        @Override
        public DataCategory inferCategory(TableMeta meta) {
            return switch (name) {
                case "UPPER", "LOWER", "TRIM" -> DataCategory.TEXT;
                case "ABS", "ROUND", "CEIL", "FLOOR", "LENGTH" -> DataCategory.DECIMAL;
                case "NULLIF" -> args.isEmpty() ? DataCategory.OTHER : args.get(0).inferCategory(meta);
                case "COALESCE" -> {
                    DataCategory inferred = DataCategory.OTHER;
                    for (Node arg : args) {
                        if (arg instanceof NullNode) {
                            continue;
                        }
                        DataCategory candidate = arg.inferCategory(meta);
                        if (candidate == DataCategory.OTHER) {
                            continue;
                        }
                        if (inferred == DataCategory.OTHER) {
                            inferred = candidate;
                        } else if (inferred != candidate) {
                            if (inferred.isNumeric() && candidate.isNumeric()) {
                                inferred = DataCategory.DECIMAL;
                            } else if (inferred == DataCategory.TEXT || candidate == DataCategory.TEXT) {
                                inferred = DataCategory.TEXT;
                            } else {
                                inferred = DataCategory.TEXT;
                            }
                        }
                    }
                    yield inferred;
                }
                default -> DataCategory.OTHER;
            };
        }
    }

    private record CastNode(Node value, String type) implements Node {
        @Override
        public String toSql(String alias) {
            return "CAST(" + value.toSql(alias) + " AS " + type + ")";
        }

        @Override
        public void collectColumns(Set<String> columns) {
            value.collectColumns(columns);
        }

        @Override
        public DataCategory inferCategory(TableMeta meta) {
            if (type.startsWith("VARCHAR") || type.startsWith("CHAR")) {
                return DataCategory.TEXT;
            }
            if (type.startsWith("BOOLEAN")) {
                return DataCategory.BOOLEAN;
            }
            if (type.startsWith("TIMESTAMP") && type.contains("WITH TIME ZONE")) {
                return DataCategory.TIMESTAMP_TZ;
            }
            if (type.startsWith("TIMESTAMP")) {
                return DataCategory.TIMESTAMP;
            }
            if (type.startsWith("DATE")) {
                return DataCategory.DATE;
            }
            if (type.startsWith("TIME")) {
                return DataCategory.TIME;
            }
            return DataCategory.DECIMAL;
        }
    }

    private static final class Parser {
        private final String text;
        private int pos;

        Parser(String text) {
            this.text = text;
        }

        Node parseExpression() {
            Node node = parseTerm();
            while (true) {
                skipSpace();
                if (match('+')) {
                    node = new BinaryNode('+', node, parseTerm());
                } else if (match('-')) {
                    node = new BinaryNode('-', node, parseTerm());
                } else {
                    return node;
                }
            }
        }

        Node parseTerm() {
            Node node = parseUnary();
            while (true) {
                skipSpace();
                if (match('*')) {
                    node = new BinaryNode('*', node, parseUnary());
                } else if (match('/')) {
                    node = new BinaryNode('/', node, parseUnary());
                } else {
                    return node;
                }
            }
        }

        Node parseUnary() {
            skipSpace();
            if (match('-')) {
                return new UnaryNode('-', parseUnary());
            }
            if (match('+')) {
                return parseUnary();
            }
            return parsePrimary();
        }

        Node parsePrimary() {
            skipSpace();
            if (pos >= text.length()) {
                throw error("Expected an expression");
            }
            char ch = text.charAt(pos);
            if (ch == '(') {
                pos++;
                Node node = parseExpression();
                skipSpace();
                if (!match(')')) {
                    throw error("Expected ')'");
                }
                return node;
            }
            if (ch == '\'') {
                return new StringNode(readString());
            }
            if (ch == '"') {
                return new ColumnNode(readQuotedIdentifier());
            }
            if (Character.isDigit(ch) || (ch == '.' && pos + 1 < text.length()
                    && Character.isDigit(text.charAt(pos + 1)))) {
                int start = pos;
                while (pos < text.length()) {
                    char c = text.charAt(pos);
                    if (Character.isDigit(c) || c == '.' || c == 'e' || c == 'E'
                            || ((c == '+' || c == '-') && pos > start
                            && (text.charAt(pos - 1) == 'e' || text.charAt(pos - 1) == 'E'))) {
                        pos++;
                    } else {
                        break;
                    }
                }
                String token = text.substring(start, pos);
                if (!NUMBER.matcher(token).matches()) {
                    throw error("Invalid number literal: " + token);
                }
                return new NumberNode(token);
            }
            if (Character.isLetter(ch) || ch == '_') {
                String word = readBareWord();
                skipSpace();
                if (pos < text.length() && text.charAt(pos) == '(') {
                    String upper = word.toUpperCase(Locale.ROOT);
                    if ("CAST".equals(upper)) {
                        return parseCast();
                    }
                    if (!FUNCTIONS.contains(upper)) {
                        throw error("Unsupported function: " + word);
                    }
                    pos++; // '('
                    List<Node> args = new ArrayList<>();
                    skipSpace();
                    if (!match(')')) {
                        while (true) {
                            args.add(parseExpression());
                            skipSpace();
                            if (match(',')) {
                                continue;
                            }
                            if (match(')')) {
                                break;
                            }
                            throw error("Expected ',' or ')' in " + upper + " arguments");
                        }
                    }
                    validateFunctionArity(upper, args.size());
                    return new FunctionNode(upper, List.copyOf(args));
                }
                String upper = word.toUpperCase(Locale.ROOT);
                if ("NULL".equals(upper)) {
                    return new NullNode();
                }
                if ("TRUE".equals(upper) || "FALSE".equals(upper)) {
                    return new NumberNode(upper);
                }
                return new ColumnNode(word);
            }
            throw error("Unexpected character: " + ch);
        }

        private Node parseCast() {
            pos++; // '('
            Node value = parseExpression();
            skipSpace();
            expectWord("AS");
            skipSpace();
            int start = pos;
            int depth = 0;
            while (pos < text.length()) {
                char ch = text.charAt(pos);
                if (ch == '(') {
                    depth++;
                    pos++;
                } else if (ch == ')') {
                    if (depth == 0) {
                        break;
                    }
                    depth--;
                    pos++;
                } else {
                    pos++;
                }
            }
            if (pos >= text.length()) {
                throw error("Expected ')' closing CAST");
            }
            String type = text.substring(start, pos).trim().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
            if (!CAST_TYPE.matcher(type).matches()) {
                throw error("Unsupported CAST type: " + type);
            }
            pos++; // ')'
            return new CastNode(value, type);
        }

        private void validateFunctionArity(String name, int count) {
            switch (name) {
                case "ABS", "UPPER", "LOWER", "TRIM", "LENGTH", "CEIL", "FLOOR" -> {
                    if (count != 1) {
                        throw error(name + " expects 1 argument");
                    }
                }
                case "ROUND" -> {
                    if (count < 1 || count > 2) {
                        throw error("ROUND expects 1 or 2 arguments");
                    }
                }
                case "NULLIF" -> {
                    if (count != 2) {
                        throw error("NULLIF expects 2 arguments");
                    }
                }
                case "COALESCE" -> {
                    if (count < 2) {
                        throw error("COALESCE expects at least 2 arguments");
                    }
                }
                default -> throw error("Unsupported function: " + name);
            }
        }

        void expectEnd() {
            skipSpace();
            if (pos != text.length()) {
                throw error("Unexpected text after expression: " + text.substring(pos));
            }
        }

        private void expectWord(String expected) {
            int start = pos;
            if (pos < text.length() && (Character.isLetter(text.charAt(pos)) || text.charAt(pos) == '_')) {
                readBareWord();
            }
            if (!text.substring(start, pos).equalsIgnoreCase(expected)) {
                throw error("Expected " + expected);
            }
        }

        private String readBareWord() {
            int start = pos;
            while (pos < text.length()) {
                char ch = text.charAt(pos);
                if (Character.isLetterOrDigit(ch) || ch == '_' || ch == '$') {
                    pos++;
                } else {
                    break;
                }
            }
            return text.substring(start, pos);
        }

        private String readQuotedIdentifier() {
            pos++; // opening quote
            StringBuilder sb = new StringBuilder();
            while (pos < text.length()) {
                char ch = text.charAt(pos++);
                if (ch == '"') {
                    if (pos < text.length() && text.charAt(pos) == '"') {
                        sb.append('"');
                        pos++;
                    } else {
                        return sb.toString();
                    }
                } else {
                    sb.append(ch);
                }
            }
            throw error("Unterminated quoted identifier");
        }

        private String readString() {
            pos++; // opening quote
            StringBuilder sb = new StringBuilder();
            while (pos < text.length()) {
                char ch = text.charAt(pos++);
                if (ch == '\'') {
                    if (pos < text.length() && text.charAt(pos) == '\'') {
                        sb.append('\'');
                        pos++;
                    } else {
                        return sb.toString();
                    }
                } else {
                    sb.append(ch);
                }
            }
            throw error("Unterminated string literal");
        }

        private boolean match(char expected) {
            if (pos < text.length() && text.charAt(pos) == expected) {
                pos++;
                return true;
            }
            return false;
        }

        private void skipSpace() {
            while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) {
                pos++;
            }
        }

        private IllegalArgumentException error(String message) {
            return new IllegalArgumentException(message + " at position " + (pos + 1));
        }
    }
}
