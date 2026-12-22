package net.weichware.jtable.query;

import net.weichware.jtable.grid.ResultSource;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.SchemaIntrospector;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.model.TypeConverter;
import net.weichware.jtable.storage.SqlIdentifiers;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

/**
 * Streams one row-returning SQL statement into a session-local temporary table with
 * positional internal columns ({@code c0..cN} plus {@code pos}) and builds a read-only
 * {@link ResultSource}. Duplicate/blank output labels receive unique display labels;
 * original labels are retained for tooltips/properties.
 */
public final class ResultMaterializer {

    private static final AtomicLong TEMP_SEQ = new AtomicLong();
    private static final int INSERT_BATCH = 1_000;

    private enum ValueKind {
        OBJECT, TEXT, BYTES
    }

    private record StorageColumn(String h2Type, ValueKind valueKind) {
    }

    public static final class CancelledException extends RuntimeException {
        public CancelledException() {
            super("Cancelled");
        }
    }

    private ResultMaterializer() {
    }

    public static ResultSource materialize(Workspace workspace, ResultSet resultSet, String title,
                                           BooleanSupplier cancelled, LongConsumer rowsProgress)
            throws SQLException {
        return materialize(workspace, resultSet, title, null, null, cancelled, rowsProgress);
    }

    public static ResultSource materialize(Workspace workspace, ResultSet resultSet, String title,
                                           TableRef suppliedRef, BooleanSupplier cancelled,
                                           LongConsumer rowsProgress) throws SQLException {
        return materialize(workspace, resultSet, title, suppliedRef, null, cancelled, rowsProgress);
    }

    public static ResultSource materialize(Workspace workspace, ResultSet resultSet, String title,
                                           TableRef suppliedRef, String sourceSql,
                                           BooleanSupplier cancelled, LongConsumer rowsProgress)
            throws SQLException {
        ResultSetMetaData metaData = resultSet.getMetaData();
        int columnCount = metaData.getColumnCount();
        List<ColumnMeta> columns = new ArrayList<>(columnCount);
        List<StorageColumn> storageColumns = new ArrayList<>(columnCount);
        List<String> originalLabels = new ArrayList<>(columnCount);
        Set<String> usedLabels = new HashSet<>();

        for (int i = 1; i <= columnCount; i++) {
            String original = metaData.getColumnLabel(i);
            if (original == null || original.isBlank()) {
                original = metaData.getColumnName(i);
            }
            if (original == null) {
                original = "";
            }
            originalLabels.add(original);
            String label = uniqueLabel(original.isBlank() ? "column_" + i : original, usedLabels);
            int jdbcType = metaData.getColumnType(i);
            String typeName = metaData.getColumnTypeName(i);
            if (typeName == null) {
                typeName = "";
            }
            int precision = metaData.getPrecision(i);
            int scale = metaData.getScale(i);
            DataCategory category = SchemaIntrospector.mapCategory(typeName, jdbcType);
            columns.add(new ColumnMeta(label, jdbcType, typeName, precision, scale, true, i, null,
                    false, 0, false, false, category));
            storageColumns.add(storageColumn(jdbcType, typeName, precision, scale, category));
        }
        TableRef syntheticRef = suppliedRef != null ? suppliedRef
                : new TableRef("RESULT", title == null || title.isBlank() ? "Result" : title);
        TableMeta tableMeta = new TableMeta(syntheticRef, columns);

        String tempName = "jres_" + TEMP_SEQ.incrementAndGet();
        Workspace.Session session = workspace.openSession();
        long started = System.nanoTime();
        try {
            long rowCount = session.execute(connection -> fillTemporaryTable(connection, tempName, resultSet,
                    storageColumns, cancelled, rowsProgress));
            long elapsed = Math.max(0, (System.nanoTime() - started) / 1_000_000L);
            return new ResultSource(session, tempName, tableMeta, originalLabels, rowCount, elapsed,
                    title == null || title.isBlank() ? "Result" : title, sourceSql, workspace.generation());
        } catch (RuntimeException e) {
            session.close();
            throw e;
        }
    }

    private static String uniqueLabel(String base, Set<String> used) {
        if (used.add(base)) {
            return base;
        }
        int suffix = 2;
        while (true) {
            String candidate = base + "_" + suffix;
            if (used.add(candidate)) {
                return candidate;
            }
            suffix++;
        }
    }

    private static long fillTemporaryTable(Connection connection, String tempName, ResultSet resultSet,
                                           List<StorageColumn> storageColumns, BooleanSupplier cancelled,
                                           LongConsumer rowsProgress) throws SQLException {
        String quotedTemp = SqlIdentifiers.quote(tempName);
        StringBuilder ddl = new StringBuilder("CREATE LOCAL TEMPORARY TABLE ").append(quotedTemp)
                .append(" (").append(SqlIdentifiers.quote(ResultSource.POS_COLUMN)).append(" BIGINT PRIMARY KEY");
        StringBuilder insertColumns = new StringBuilder(SqlIdentifiers.quote(ResultSource.POS_COLUMN));
        StringBuilder placeholders = new StringBuilder("?");
        for (int i = 0; i < storageColumns.size(); i++) {
            String name = SqlIdentifiers.quote("c" + i);
            ddl.append(", ").append(name).append(' ').append(storageColumns.get(i).h2Type());
            insertColumns.append(", ").append(name);
            placeholders.append(", ?");
        }
        ddl.append(')');
        String insertSql = "INSERT INTO " + quotedTemp + " (" + insertColumns + ") VALUES (" + placeholders + ")";
        try (Statement statement = connection.createStatement()) {
            statement.execute(ddl.toString());
        }
        long rowCount = 0;
        try (PreparedStatement ps = connection.prepareStatement(insertSql)) {
            int pendingBatch = 0;
            while (resultSet.next()) {
                checkCancelled(cancelled);
                Object[] values = new Object[storageColumns.size()];
                for (int i = 0; i < storageColumns.size(); i++) {
                    StorageColumn storage = storageColumns.get(i);
                    values[i] = readValue(resultSet, i + 1, storage);
                }
                rowCount++;
                ps.setLong(1, rowCount);
                for (int i = 0; i < values.length; i++) {
                    Object value = values[i];
                    if (value == null) {
                        ps.setNull(i + 2, Types.NULL);
                    } else if (value instanceof byte[] bytes) {
                        ps.setBytes(i + 2, bytes);
                    } else {
                        ps.setObject(i + 2, value);
                    }
                }
                ps.addBatch();
                pendingBatch++;
                if (pendingBatch >= INSERT_BATCH) {
                    checkCancelled(cancelled);
                    ps.executeBatch();
                    pendingBatch = 0;
                    if (rowsProgress != null) {
                        rowsProgress.accept(rowCount);
                    }
                }
            }
            if (pendingBatch > 0) {
                checkCancelled(cancelled);
                ps.executeBatch();
            }
            if (rowsProgress != null) {
                rowsProgress.accept(rowCount);
            }
        } catch (SQLException e) {
            throw new StorageException("Could not materialize result: " + e.getMessage(), e);
        }
        return rowCount;
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled != null && cancelled.getAsBoolean()) {
            throw new CancelledException();
        }
    }

    private static Object readValue(ResultSet resultSet, int index, StorageColumn storage) throws SQLException {
        return switch (storage.valueKind()) {
            case TEXT -> resultSet.getString(index);
            case BYTES -> resultSet.getBytes(index);
            case OBJECT -> TypeConverter.normalize(resultSet.getObject(index));
        };
    }

    private static StorageColumn storageColumn(int jdbcType, String typeName, int precision, int scale,
                                               DataCategory category) {
        String upper = typeName.toUpperCase(Locale.ROOT);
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

    private static String decimalType(int precision, int scale) {
        if (precision > 0 && precision <= 100_000 && scale >= 0 && scale <= precision) {
            return "DECIMAL(" + precision + "," + scale + ")";
        }
        return "DECIMAL";
    }
}
