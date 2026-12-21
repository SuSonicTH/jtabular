package net.weichware.jtable.foreign;

import net.weichware.jtable.model.DataCategory;

import java.sql.Types;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Maps foreign JDBC column metadata to safe H2 target types and parses/validates H2 type
 * overrides in the import review grid. Lossy/fallback mappings carry a warning shown to
 * the user. Unsupported/structured types fall back to VARCHAR.
 */
public final class JdbcTypeMapper {

    public record H2Type(String sql, DataCategory category, int length, int precision, int scale,
                         boolean binaryLob) {
        public H2Type {
            sql = sql == null ? "VARCHAR" : sql.trim().toUpperCase(Locale.ROOT);
        }
    }

    public record Mapping(String h2Type, DataCategory category, boolean lossy, String warning) {
    }

    private static final Pattern TYPE_WITH_PARAMS = Pattern.compile(
            "^([A-Z_ ]+?)\\s*(?:\\(\\s*(\\d+)\\s*(?:,\\s*(\\d+)\\s*)?\\))?$");

    private JdbcTypeMapper() {
    }

    public static Mapping map(int jdbcType, String typeName, int precision, int scale) {
        String upper = typeName == null ? "" : typeName.trim().toUpperCase(Locale.ROOT);
        if (jdbcType == Types.BIT || upper.startsWith("BIT")) {
            boolean multiBit = precision > 1 || upper.matches("^BIT\\(\\s*([2-9]|[1-9][0-9]+)\\s*\\)$");
            if (multiBit) {
                return new Mapping("VARBINARY", DataCategory.BINARY, true,
                        "BIT(n>1) mapped to VARBINARY; decode bits manually if needed");
            }
            return new Mapping("BOOLEAN", DataCategory.BOOLEAN, false, null);
        }
        if (jdbcType == Types.BOOLEAN || upper.equals("BOOL") || upper.equals("BOOLEAN")) {
            return new Mapping("BOOLEAN", DataCategory.BOOLEAN, false, null);
        }
        if (jdbcType == Types.TINYINT || upper.contains("TINYINT")) {
            return new Mapping("SMALLINT", DataCategory.INTEGER, true,
                    "TINYINT mapped to SMALLINT (wider)");
        }
        if (jdbcType == Types.SMALLINT || upper.equals("SMALLINT") || upper.equals("INT2")) {
            return new Mapping("SMALLINT", DataCategory.INTEGER, false, null);
        }
        if (jdbcType == Types.INTEGER || upper.equals("INTEGER") || upper.equals("INT")
                || upper.equals("INT4")) {
            return new Mapping("INTEGER", DataCategory.INTEGER, false, null);
        }
        if (jdbcType == Types.BIGINT || upper.equals("BIGINT") || upper.equals("INT8")) {
            return new Mapping("BIGINT", DataCategory.INTEGER, false, null);
        }
        if (jdbcType == Types.DECIMAL || jdbcType == Types.NUMERIC || upper.startsWith("DECIMAL")
                || upper.startsWith("NUMERIC")) {
            int p = precision;
            int s = Math.max(0, scale);
            boolean lossy = false;
            String warning = null;
            if (p > 0) {
                if (p > 100_000) {
                    p = 100_000;
                    lossy = true;
                    warning = "DECIMAL precision clamped to 100000";
                }
                if (s > p) {
                    s = p;
                    lossy = true;
                    warning = (warning == null ? "" : warning + "; ") + "DECIMAL scale clamped to precision";
                }
                return new Mapping("DECIMAL(" + p + "," + s + ")", DataCategory.DECIMAL, lossy, warning);
            }
            return new Mapping("DECIMAL", DataCategory.DECIMAL, false, null);
        }
        if (jdbcType == Types.FLOAT || jdbcType == Types.REAL || jdbcType == Types.DOUBLE
                || upper.equals("REAL") || upper.equals("FLOAT") || upper.equals("DOUBLE")
                || upper.equals("DOUBLE PRECISION") || upper.startsWith("FLOAT")) {
            return new Mapping("DOUBLE PRECISION", DataCategory.FLOAT, false, null);
        }
        if (jdbcType == Types.DATE || upper.equals("DATE")) {
            return new Mapping("DATE", DataCategory.DATE, false, null);
        }
        if (jdbcType == Types.TIME || upper.equals("TIME")) {
            return new Mapping("TIME", DataCategory.TIME, false, null);
        }
        if (jdbcType == Types.TIME_WITH_TIMEZONE || upper.equals("TIME WITH TIME ZONE")) {
            return new Mapping("TIME WITH TIME ZONE", DataCategory.OTHER, false, null);
        }
        if (jdbcType == Types.TIMESTAMP || upper.equals("TIMESTAMP")
                || upper.equals("DATETIME") || upper.equals("TIMESTAMP WITHOUT TIME ZONE")) {
            return new Mapping("TIMESTAMP", DataCategory.TIMESTAMP, false, null);
        }
        if (jdbcType == Types.TIMESTAMP_WITH_TIMEZONE || upper.equals("TIMESTAMP WITH TIME ZONE")
                || upper.equals("TIMESTAMPTZ")) {
            return new Mapping("TIMESTAMP WITH TIME ZONE", DataCategory.TIMESTAMP_TZ, false, null);
        }
        if (jdbcType == Types.CLOB || jdbcType == Types.NCLOB || jdbcType == Types.LONGVARCHAR
                || jdbcType == Types.LONGNVARCHAR || jdbcType == Types.SQLXML || upper.contains("CLOB")
                || upper.equals("TEXT") || upper.equals("LONGVARCHAR") || upper.equals("SQLXML")) {
            return new Mapping("CLOB", DataCategory.LOB, false, null);
        }
        if (jdbcType == Types.CHAR || jdbcType == Types.NCHAR || jdbcType == Types.VARCHAR
                || jdbcType == Types.NVARCHAR || upper.contains("CHAR") || upper.equals("TEXT")) {
            int size = precision;
            if (size > 0 && size <= 65_535) {
                return new Mapping("VARCHAR(" + size + ")", DataCategory.TEXT, false, null);
            }
            return new Mapping("CLOB", DataCategory.LOB, false, null);
        }
        if (jdbcType == Types.BLOB || jdbcType == Types.LONGVARBINARY || jdbcType == Types.BINARY
                || jdbcType == Types.VARBINARY || upper.contains("BLOB") || upper.contains("BINARY")) {
            if (jdbcType == Types.BLOB || upper.contains("BLOB") || jdbcType == Types.LONGVARBINARY) {
                return new Mapping("BLOB", DataCategory.LOB, false, null);
            }
            if (precision > 0 && precision <= 1_000_000) {
                return new Mapping("VARBINARY(" + precision + ")", DataCategory.BINARY, false, null);
            }
            return new Mapping("VARBINARY", DataCategory.BINARY, false, null);
        }
        if (jdbcType == Types.NULL || upper.equals("NULL")) {
            return new Mapping("VARCHAR", DataCategory.TEXT, true, "Unknown source type mapped to VARCHAR");
        }
        String source = upper.isBlank() ? "UNKNOWN" : upper;
        return new Mapping("VARCHAR", DataCategory.TEXT, true,
                "Source type " + source + " mapped to VARCHAR; structure/precision may be lost");
    }

    /** Parses a user-selected/override H2 type for target column validation. */
    public static H2Type parseH2Type(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("Target column type is required");
        }
        String normalized = text.trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", " ");
        Matcher matcher = TYPE_WITH_PARAMS.matcher(normalized);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Unsupported target H2 type: " + text);
        }
        String base = matcher.group(1).trim();
        Integer first = matcher.group(2) == null ? null : Integer.parseInt(matcher.group(2));
        Integer second = matcher.group(3) == null ? null : Integer.parseInt(matcher.group(3));
        if (second != null && !(base.equals("DECIMAL") || base.equals("NUMERIC"))) {
            throw new IllegalArgumentException("Type " + base + " does not take two parameters: " + text);
        }
        if (first != null && !(base.equals("VARCHAR") || base.equals("CHARACTER VARYING")
                || base.equals("VARCHAR2") || base.equals("CHAR") || base.equals("CHARACTER")
                || base.equals("NCHAR") || base.equals("DECIMAL") || base.equals("NUMERIC")
                || base.equals("VARBINARY") || base.equals("BINARY VARYING") || base.equals("BINARY"))) {
            throw new IllegalArgumentException("Type " + base + " does not take parameters: " + text);
        }
        return switch (base) {
            case "VARCHAR", "CHARACTER VARYING", "VARCHAR2" -> {
                if (first != null && (first <= 0 || first > 1_000_000)) {
                    throw new IllegalArgumentException("VARCHAR length must be between 1 and 1000000");
                }
                yield new H2Type(first == null ? "VARCHAR" : "VARCHAR(" + first + ")",
                        DataCategory.TEXT, first == null ? 0 : first, 0, 0, false);
            }
            case "CHAR", "CHARACTER", "NCHAR" -> {
                if (first != null && (first <= 0 || first > 1_000_000)) {
                    throw new IllegalArgumentException("CHAR length must be between 1 and 1000000");
                }
                int len = first == null ? 255 : first;
                yield new H2Type("CHAR(" + len + ")", DataCategory.TEXT, len, 0, 0, false);
            }
            case "CLOB", "CHARACTER LARGE OBJECT" -> new H2Type("CLOB", DataCategory.LOB, 0, 0, 0, false);
            case "INTEGER", "INT", "INT4" -> new H2Type("INTEGER", DataCategory.INTEGER, 0, 0, 0, false);
            case "BIGINT", "INT8" -> new H2Type("BIGINT", DataCategory.INTEGER, 0, 0, 0, false);
            case "SMALLINT", "INT2" -> new H2Type("SMALLINT", DataCategory.INTEGER, 0, 0, 0, false);
            case "TINYINT" -> new H2Type("TINYINT", DataCategory.INTEGER, 0, 0, 0, false);
            case "BOOLEAN", "BOOL" -> new H2Type("BOOLEAN", DataCategory.BOOLEAN, 0, 0, 0, false);
            case "DECIMAL", "NUMERIC" -> {
                if (first == null) {
                    yield new H2Type("DECIMAL", DataCategory.DECIMAL, 0, 0, 0, false);
                }
                int scale = second == null ? 0 : second;
                if (first <= 0 || first > 100_000) {
                    throw new IllegalArgumentException("DECIMAL precision must be between 1 and 100000");
                }
                if (scale < 0 || scale > first) {
                    throw new IllegalArgumentException("DECIMAL scale must be between 0 and precision");
                }
                yield new H2Type("DECIMAL(" + first + "," + scale + ")", DataCategory.DECIMAL, 0, first, scale, false);
            }
            case "DOUBLE PRECISION", "DOUBLE", "FLOAT", "REAL" -> new H2Type(
                    base.equals("REAL") || base.equals("FLOAT") ? "DOUBLE PRECISION" : base,
                    DataCategory.FLOAT, 0, 0, 0, false);
            case "DATE" -> new H2Type("DATE", DataCategory.DATE, 0, 0, 0, false);
            case "TIME" -> new H2Type("TIME", DataCategory.TIME, 0, 0, 0, false);
            case "TIME WITH TIME ZONE" -> new H2Type("TIME WITH TIME ZONE", DataCategory.OTHER, 0, 0, 0, false);
            case "TIMESTAMP", "TIMESTAMP WITHOUT TIME ZONE", "DATETIME" -> new H2Type(
                    "TIMESTAMP", DataCategory.TIMESTAMP, 0, 0, 0, false);
            case "TIMESTAMP WITH TIME ZONE", "TIMESTAMPTZ" -> new H2Type(
                    "TIMESTAMP WITH TIME ZONE", DataCategory.TIMESTAMP_TZ, 0, 0, 0, false);
            case "BLOB", "BINARY LARGE OBJECT" -> new H2Type("BLOB", DataCategory.LOB, 0, 0, 0, true);
            case "VARBINARY", "BINARY VARYING", "BINARY" -> {
                if (first != null && first > 0) {
                    if (first > 1_000_000) {
                        throw new IllegalArgumentException("VARBINARY length must be at most 1000000");
                    }
                    yield new H2Type((base.equals("BINARY") ? "BINARY(" : "VARBINARY(") + first + ")",
                            DataCategory.BINARY, first, 0, 0, false);
                } else if (first != null) {
                    throw new IllegalArgumentException("VARBINARY length must be between 1 and 1000000");
                }
                yield new H2Type("VARBINARY", DataCategory.BINARY, 0, 0, 0, false);
            }
            case "JSON" -> new H2Type("JSON", DataCategory.JSON, 0, 0, 0, false);
            default -> throw new IllegalArgumentException("Unsupported target H2 type: " + text);
        };
    }
}
