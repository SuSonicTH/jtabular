package net.weichware.jtable.io;

import net.weichware.jtable.model.DataCategory;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** CSV wizard column type: selectable H2 type plus length/precision/scale. */
public record CsvTypeSpec(Base base, int length, int precision, int scale) {

    public enum Base {
        VARCHAR, CHAR, INTEGER, BIGINT, SMALLINT, BOOLEAN, DECIMAL, DOUBLE_PRECISION, DATE, TIME, TIMESTAMP, CLOB, BLOB
    }

    private static final Pattern PARAM_TYPE = Pattern.compile("^([A-Z _]+?)\\s*\\(\\s*(\\d+)\\s*(?:,\\s*(\\d+)\\s*)?\\)$");

    public CsvTypeSpec {
        if (base == null) {
            throw new IllegalArgumentException("CSV column type is required");
        }
        switch (base) {
            case VARCHAR -> {
                if (length < 0) {
                    throw new IllegalArgumentException("VARCHAR length must not be negative");
                }
            }
            case CHAR -> {
                if (length <= 0) {
                    throw new IllegalArgumentException("CHAR requires a positive length");
                }
            }
            case DECIMAL -> {
                if (precision <= 0) {
                    throw new IllegalArgumentException("DECIMAL requires a positive precision");
                }
                if (precision > 100_000) {
                    throw new IllegalArgumentException("DECIMAL precision must not exceed 100000");
                }
                if (scale < 0 || scale > precision) {
                    throw new IllegalArgumentException("DECIMAL scale must be between 0 and precision");
                }
            }
            default -> {
                // no parameters
            }
        }
    }

    public static CsvTypeSpec of(Base base) {
        return switch (base) {
            case VARCHAR -> new CsvTypeSpec(base, 0, 0, 0);
            case CHAR -> new CsvTypeSpec(base, 255, 0, 0);
            case DECIMAL -> new CsvTypeSpec(base, 0, 10, 0);
            default -> new CsvTypeSpec(base, 0, 0, 0);
        };
    }

    public static CsvTypeSpec of(Base base, int length, int precision, int scale) {
        return new CsvTypeSpec(base, length, precision, scale);
    }

    public static CsvTypeSpec parse(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("CSV column type is required");
        }
        String trimmed = text.trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", " ");
        Matcher matcher = PARAM_TYPE.matcher(trimmed);
        if (matcher.matches()) {
            String name = matcher.group(1).trim().replace(' ', '_');
            int first = Integer.parseInt(matcher.group(2));
            int second = matcher.group(3) == null ? 0 : Integer.parseInt(matcher.group(3));
            return switch (name) {
                case "VARCHAR", "CHARACTER_VARYING" -> new CsvTypeSpec(Base.VARCHAR, first, 0, 0);
                case "CHAR", "CHARACTER" -> new CsvTypeSpec(Base.CHAR, first, 0, 0);
                case "DECIMAL", "NUMERIC" -> new CsvTypeSpec(Base.DECIMAL, 0, first, second);
                default -> throw new IllegalArgumentException("Unsupported CSV column type: " + text);
            };
        }
        String normalized = trimmed.replace(' ', '_');
        return switch (normalized) {
            case "VARCHAR", "CHARACTER_VARYING", "TEXT" -> new CsvTypeSpec(Base.VARCHAR, 0, 0, 0);
            case "INTEGER", "INT" -> new CsvTypeSpec(Base.INTEGER, 0, 0, 0);
            case "BIGINT" -> new CsvTypeSpec(Base.BIGINT, 0, 0, 0);
            case "SMALLINT" -> new CsvTypeSpec(Base.SMALLINT, 0, 0, 0);
            case "BOOLEAN", "BOOL" -> new CsvTypeSpec(Base.BOOLEAN, 0, 0, 0);
            case "DECIMAL", "NUMERIC" -> new CsvTypeSpec(Base.DECIMAL, 0, 10, 0);
            case "DOUBLE_PRECISION", "DOUBLE", "REAL", "FLOAT" -> new CsvTypeSpec(Base.DOUBLE_PRECISION, 0, 0, 0);
            case "DATE" -> new CsvTypeSpec(Base.DATE, 0, 0, 0);
            case "TIME" -> new CsvTypeSpec(Base.TIME, 0, 0, 0);
            case "TIMESTAMP" -> new CsvTypeSpec(Base.TIMESTAMP, 0, 0, 0);
            case "CLOB" -> new CsvTypeSpec(Base.CLOB, 0, 0, 0);
            case "BLOB" -> new CsvTypeSpec(Base.BLOB, 0, 0, 0);
            default -> throw new IllegalArgumentException("Unsupported CSV column type: " + text);
        };
    }

    public String sql() {
        return switch (base) {
            case VARCHAR -> length > 0 ? "VARCHAR(" + length + ")" : "VARCHAR";
            case CHAR -> "CHAR(" + length + ")";
            case INTEGER -> "INTEGER";
            case BIGINT -> "BIGINT";
            case SMALLINT -> "SMALLINT";
            case BOOLEAN -> "BOOLEAN";
            case DECIMAL -> "DECIMAL(" + precision + "," + scale + ")";
            case DOUBLE_PRECISION -> "DOUBLE PRECISION";
            case DATE -> "DATE";
            case TIME -> "TIME";
            case TIMESTAMP -> "TIMESTAMP";
            case CLOB -> "CLOB";
            case BLOB -> "BLOB";
        };
    }

    public DataCategory category() {
        return switch (base) {
            case VARCHAR, CHAR -> DataCategory.TEXT;
            case INTEGER, BIGINT, SMALLINT -> DataCategory.INTEGER;
            case BOOLEAN -> DataCategory.BOOLEAN;
            case DECIMAL -> DataCategory.DECIMAL;
            case DOUBLE_PRECISION -> DataCategory.FLOAT;
            case DATE -> DataCategory.DATE;
            case TIME -> DataCategory.TIME;
            case TIMESTAMP -> DataCategory.TIMESTAMP;
            case CLOB -> DataCategory.LOB;
            case BLOB -> DataCategory.BINARY;
        };
    }

    public boolean isTextual() {
        return base == Base.VARCHAR || base == Base.CHAR || base == Base.CLOB;
    }

    @Override
    public String toString() {
        return sql();
    }
}
