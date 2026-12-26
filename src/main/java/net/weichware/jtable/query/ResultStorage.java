package net.weichware.jtable.query;

import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.TypeConverter;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Locale;

/** Shared H2 storage-type selection and typed value read/write helpers for result and diff tables. */
public final class ResultStorage {

    public enum ValueKind {
        OBJECT, TEXT, BYTES
    }

    public record StorageColumn(String h2Type, ValueKind valueKind) {
    }

    private ResultStorage() {
    }

    public static StorageColumn forColumn(ColumnMeta column) {
        return storageColumn(column.jdbcType(), column.typeName(), column.size(), column.decimalDigits(),
                column.category());
    }

    public static StorageColumn storageColumn(int jdbcType, String typeName, int precision, int scale,
                                              DataCategory category) {
        String upper = typeName == null ? "" : typeName.toUpperCase(Locale.ROOT);
        if (upper.contains("TIMESTAMP WITH TIME ZONE") || jdbcType == Types.TIMESTAMP_WITH_TIMEZONE) {
            return new StorageColumn("TIMESTAMP WITH TIME ZONE", ValueKind.OBJECT);
        }
        if (upper.contains("TIME WITH TIME ZONE") || jdbcType == 2013) {
            return new StorageColumn("TIME WITH TIME ZONE", ValueKind.OBJECT);
        }
        if (upper.contains("TIMESTAMP")) {
            return new StorageColumn("TIMESTAMP", ValueKind.OBJECT);
        }
        if (upper.equals("DATE") || jdbcType == Types.DATE) {
            return new StorageColumn("DATE", ValueKind.OBJECT);
        }
        if (upper.equals("TIME") || jdbcType == Types.TIME) {
            return new StorageColumn("TIME", ValueKind.OBJECT);
        }
        return switch (category) {
            case BOOLEAN -> new StorageColumn("BOOLEAN", ValueKind.OBJECT);
            case INTEGER -> new StorageColumn(switch (jdbcType) {
                case Types.TINYINT -> "TINYINT";
                case Types.SMALLINT -> "SMALLINT";
                case Types.INTEGER -> "INTEGER";
                default -> "BIGINT";
            }, ValueKind.OBJECT);
            case DECIMAL -> new StorageColumn(decimalType(precision, scale), ValueKind.OBJECT);
            case FLOAT -> new StorageColumn("DOUBLE PRECISION", ValueKind.OBJECT);
            case TEXT -> new StorageColumn("VARCHAR", ValueKind.OBJECT);
            case LOB -> {
                if (upper.contains("BINARY") || jdbcType == Types.BLOB || jdbcType == Types.LONGVARBINARY) {
                    yield new StorageColumn("BLOB", ValueKind.BYTES);
                }
                yield new StorageColumn("CLOB", ValueKind.TEXT);
            }
            case BINARY -> new StorageColumn("VARBINARY", ValueKind.BYTES);
            case JSON, OTHER -> new StorageColumn("VARCHAR", ValueKind.TEXT);
            default -> new StorageColumn("VARCHAR", ValueKind.TEXT);
        };
    }

    public static String decimalType(int precision, int scale) {
        if (precision > 0 && precision <= 100_000 && scale >= 0 && scale <= precision) {
            return "DECIMAL(" + precision + "," + scale + ")";
        }
        return "DECIMAL";
    }

    public static Object readValue(ResultSet resultSet, int index, StorageColumn storage) throws SQLException {
        return switch (storage.valueKind()) {
            case TEXT -> resultSet.getString(index);
            case BYTES -> resultSet.getBytes(index);
            case OBJECT -> TypeConverter.normalize(resultSet.getObject(index));
        };
    }

    public static void bindValue(PreparedStatement ps, int index, Object value, StorageColumn storage)
            throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.NULL);
        } else if (value instanceof byte[] bytes) {
            ps.setBytes(index, bytes);
        } else {
            ps.setObject(index, value);
        }
    }

    /** Reads a raw JDBC value from a live source result set for canonical comparison/staging. */
    public static Object readSourceValue(ResultSet rs, int index, ColumnMeta column) throws SQLException {
        if (column.isBlob()) {
            return rs.getBytes(index);
        }
        if (column.isClob()) {
            return rs.getString(index);
        }
        Object raw = rs.getObject(index);
        if (raw instanceof java.sql.Clob clob) {
            return clob.getSubString(1, (int) Math.min(Integer.MAX_VALUE, clob.length()));
        }
        if (raw instanceof java.sql.Blob blob) {
            return blob.getBytes(1, (int) Math.min(Integer.MAX_VALUE, blob.length()));
        }
        return TypeConverter.normalize(raw);
    }
}
