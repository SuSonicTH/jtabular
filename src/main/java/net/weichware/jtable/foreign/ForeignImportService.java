package net.weichware.jtable.foreign;

import net.weichware.jtable.config.ConnectionProfile;
import net.weichware.jtable.model.SchemaIntrospector;
import net.weichware.jtable.model.TypeConverter;
import net.weichware.jtable.security.DriverCatalog;
import net.weichware.jtable.security.JdbcConnectionFactory;
import net.weichware.jtable.security.SecretStore;
import net.weichware.jtable.storage.SqlIdentifiers;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLXML;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Streams foreign-database tables into H2 working-copy tables with type mapping, batch
 * inserts, progress/cancel, one transaction per table (H2 DDL commits implicitly so a
 * failed/cancelled table is explicitly dropped), and conversion error reporting with row
 * and column context. Source connections are read-only snapshots; no live link remains.
 */
public final class ForeignImportService {

    @FunctionalInterface
    public interface ProgressListener {
        void onProgress(long totalRows, String currentTargetTable);
    }

    public record TableResult(String sourceSchema, String sourceTable, String targetTable,
                              long rowCount, boolean success, boolean cancelled, String error) {
    }

    public record ImportResult(List<TableResult> tables, boolean success, boolean cancelled,
                               long totalRows, String errorMessage, boolean partialState) {
        public ImportResult {
            tables = tables == null ? List.of() : List.copyOf(tables);
        }

        public ImportResult(List<TableResult> tables, boolean success, boolean cancelled,
                            long totalRows, String errorMessage) {
            this(tables, success, cancelled, totalRows, errorMessage, false);
        }
    }

    public static class ForeignImportException extends RuntimeException {
        private final boolean partialState;

        public ForeignImportException(String message) {
            this(message, false, null);
        }

        public ForeignImportException(String message, Throwable cause) {
            this(message, false, cause);
        }

        public ForeignImportException(String message, boolean partialState, Throwable cause) {
            super(message, cause);
            this.partialState = partialState;
        }

        public boolean partialState() {
            return partialState;
        }
    }

    private ForeignImportService() {
    }

    /** Validates target/source names and target H2 types without touching either database. */
    public static void validateConfig(ForeignImportConfig config, Workspace workspace) {
        if (config == null || config.tables().isEmpty()) {
            throw new ForeignImportException("Select at least one source table to import");
        }
        Set<String> targetTables = new HashSet<>();
        for (ForeignImportConfig.ForeignTableSpec table : config.tables()) {
            if (table.sourceTable().isBlank()) {
                throw new ForeignImportException("Source table name is required");
            }
            if (table.targetTable().isBlank()) {
                throw new ForeignImportException("Target table name is required for "
                        + table.sourceTable());
            }
            if (SchemaIntrospector.isInternalName(table.targetTable())) {
                throw new ForeignImportException("Target table names starting with _jtabular_ are reserved: "
                        + table.targetTable());
            }
            if (!targetTables.add(table.targetTable().trim().toUpperCase(Locale.ROOT))) {
                throw new ForeignImportException("Duplicate target table name: " + table.targetTable());
            }
            if (table.columns().isEmpty()) {
                throw new ForeignImportException("Table \"" + table.sourceTable()
                        + "\" must map at least one column");
            }
            Set<String> targetColumns = new HashSet<>();
            for (ForeignImportConfig.ForeignColumnSpec column : table.columns()) {
                if (column.sourceName().isBlank()) {
                    throw new ForeignImportException("Source column name is required in "
                            + table.sourceTable());
                }
                if (column.targetName().isBlank()) {
                    throw new ForeignImportException("Target column name is required for source column \""
                            + column.sourceName() + "\"");
                }
                if (SchemaIntrospector.isInternalName(column.targetName())) {
                    throw new ForeignImportException("Target column names starting with _jtabular_ are reserved: "
                            + column.targetName());
                }
                if (!targetColumns.add(column.targetName().trim().toUpperCase(Locale.ROOT))) {
                    throw new ForeignImportException("Duplicate target column name \"" + column.targetName()
                            + "\" in table \"" + table.targetTable() + "\"");
                }
                try {
                    JdbcTypeMapper.parseH2Type(column.targetType());
                } catch (IllegalArgumentException e) {
                    throw new ForeignImportException("Column \"" + column.sourceName() + "\" -> \""
                            + column.targetName() + "\": " + e.getMessage());
                }
            }
            if (workspace != null) {
                boolean exists;
                try {
                    exists = workspace.withConnection(connection -> SchemaIntrospector.tableExists(connection,
                            "PUBLIC", table.targetTable()));
                } catch (StorageException e) {
                    throw new ForeignImportException("Could not check target table: " + e.getMessage(), e);
                }
                if (exists) {
                    throw new ForeignImportException("A table named \"" + table.targetTable()
                            + "\" already exists in PUBLIC");
                }
            }
        }
    }

    /**
     * Executes the foreign import. The password array is passed to the connection factory
     * and cleared there. Memory workspaces are promoted before import.
     */
    public static ImportResult importTables(Workspace workspace, JdbcConnectionFactory factory,
                                            ConnectionProfile profile, char[] password,
                                            ForeignImportConfig config, ProgressListener progress,
                                            BooleanSupplier cancelled) {
        try {
            validateConfig(config, workspace);
            if (workspace.isMemory()) {
                try {
                    workspace.promoteToFile();
                } catch (StorageException e) {
                    throw new ForeignImportException("Could not promote project before import: " + e.getMessage(), e);
                }
            }
            // Re-check targets after promotion in case another operation changed the workspace.
            validateConfig(config, workspace);
            Connection foreign = null;
            try {
                foreign = factory.connect(profile, password);
                DriverCatalog.DriverEntry driver = DriverCatalog.find(profile.driverId()).orElse(null);
                DriverCatalog.DatabaseType databaseType = driver == null ? null : driver.databaseType();
                try {
                    foreign.setReadOnly(true);
                } catch (SQLException ignored) {
                    // Best effort; some drivers reject setReadOnly after connection setup.
                }
                List<TableResult> results = new ArrayList<>();
                long totalRows = 0;
                boolean cancelledImport = false;
                boolean partialWorkspace = false;
                String failureMessage = null;
                for (ForeignImportConfig.ForeignTableSpec table : config.tables()) {
                if ((cancelled != null && cancelled.getAsBoolean())
                        || Thread.currentThread().isInterrupted()) {
                    cancelledImport = true;
                    failureMessage = "Import cancelled";
                    break;
                }
                long baseRows = totalRows;
                final long[] tableRows = {0};
                try {
                    Connection foreignConnection = foreign;
                    TableResult result = workspace.withConnection(wsConnection ->
                            importTable(wsConnection, foreignConnection, databaseType, table, cancelled, (rows) -> {
                                tableRows[0] = rows;
                                if (progress != null) {
                                    progress.onProgress(baseRows + rows, table.targetTable());
                                }
                            }));
                    results.add(result);
                    totalRows = baseRows + result.rowCount();
                    if (progress != null) {
                        progress.onProgress(totalRows, table.targetTable());
                    }
                    workspace.markDirty();
                    workspace.bumpGeneration();
                } catch (ForeignImportCancelledException e) {
                    cancelledImport = true;
                    failureMessage = "Import cancelled";
                    results.add(new TableResult(table.sourceSchema(), table.sourceTable(),
                            table.targetTable(), tableRows[0], false, true, "Import cancelled"));
                    break;
                } catch (ForeignImportException e) {
                    failureMessage = e.getMessage();
                    if (e.partialState()) {
                        partialWorkspace = true;
                        workspace.markDirty();
                        workspace.bumpGeneration();
                    }
                    results.add(new TableResult(table.sourceSchema(), table.sourceTable(),
                            table.targetTable(), tableRows[0], false, false, e.getMessage()));
                    break;
                } catch (RuntimeException e) {
                    failureMessage = "Import failed for table \"" + table.targetTable() + "\": "
                            + messageOf(e);
                    Throwable cause = e.getCause() instanceof ForeignImportException fie ? fie : e;
                    if (cause instanceof ForeignImportException fie && fie.getMessage() != null) {
                        failureMessage = fie.getMessage();
                        if (fie.partialState()) {
                            partialWorkspace = true;
                            workspace.markDirty();
                            workspace.bumpGeneration();
                        }
                    }
                    results.add(new TableResult(table.sourceSchema(), table.sourceTable(),
                            table.targetTable(), tableRows[0], false, false, failureMessage));
                    break;
                }
            }
            boolean success = failureMessage == null;
            boolean partialState = !success && (partialWorkspace
                    || results.stream().anyMatch(TableResult::success));
            return new ImportResult(results, success, cancelledImport, totalRows, failureMessage, partialState);
            } catch (ForeignImportCancelledException e) {
                return new ImportResult(List.of(), false, true, 0, "Import cancelled");
            } catch (ForeignImportException e) {
                return new ImportResult(List.of(), false, false, 0, e.getMessage(), e.partialState());
            } catch (RuntimeException e) {
                return new ImportResult(List.of(), false, false, 0, messageOf(e));
            } finally {
                if (foreign != null) {
                    try {
                        foreign.close();
                    } catch (SQLException ignored) {
                        // best effort
                    }
                }
            }
        } finally {
            SecretStore.clear(password);
        }
    }

    private static final class ForeignImportCancelledException extends RuntimeException {
        ForeignImportCancelledException() {
            super("Import cancelled");
        }
    }

    @FunctionalInterface
    private interface RowProgress {
        void accept(long rows);
    }

    private static TableResult importTable(Connection wsConnection, Connection foreignConnection,
                                           DriverCatalog.DatabaseType databaseType,
                                           ForeignImportConfig.ForeignTableSpec spec,
                                           BooleanSupplier cancelled, RowProgress rowProgress) {
        String targetTable = spec.targetTable();
        try {
            if (SchemaIntrospector.tableExists(wsConnection, "PUBLIC", targetTable)) {
                throw new ForeignImportException("A table named \"" + targetTable
                        + "\" already exists in PUBLIC");
            }
        } catch (SQLException e) {
            throw new ForeignImportException("Could not check target table \"" + targetTable + "\": "
                    + e.getMessage(), e);
        }
        boolean createdTable = false;
        long rowNumber = 0;
        boolean autoCommit = true;
        try {
            autoCommit = wsConnection.getAutoCommit();
            wsConnection.setAutoCommit(false);
            StringBuilder ddl = new StringBuilder("CREATE TABLE ")
                    .append(SqlIdentifiers.qualified("PUBLIC", targetTable)).append(" (");
            for (int i = 0; i < spec.columns().size(); i++) {
                ForeignImportConfig.ForeignColumnSpec column = spec.columns().get(i);
                if (i > 0) {
                    ddl.append(", ");
                }
                ddl.append(SqlIdentifiers.quote(column.targetName())).append(' ')
                        .append(JdbcTypeMapper.parseH2Type(column.targetType()).sql());
            }
            ddl.append(')');
            try (Statement st = wsConnection.createStatement()) {
                st.executeUpdate(ddl.toString());
            }
            createdTable = true;
            List<String> sourceCols = new ArrayList<>();
            List<String> targetCols = new ArrayList<>();
            for (ForeignImportConfig.ForeignColumnSpec column : spec.columns()) {
                sourceCols.add(ForeignMetadataBrowser.quote(foreignConnection, column.sourceName()));
                targetCols.add(SqlIdentifiers.quote(column.targetName()));
            }
            String selectSql = "SELECT " + String.join(", ", sourceCols) + " FROM "
                    + ForeignMetadataBrowser.qualified(foreignConnection, spec.sourceSchema(),
                    spec.sourceTable());
            String insertSql = "INSERT INTO " + SqlIdentifiers.qualified("PUBLIC", targetTable) + " ("
                    + String.join(", ", targetCols) + ") VALUES ("
                    + String.join(", ", java.util.Collections.nCopies(spec.columns().size(), "?")) + ")";
            long imported = 0;
            if (databaseType == DriverCatalog.DatabaseType.POSTGRESQL) {
                try {
                    foreignConnection.setAutoCommit(false);
                } catch (SQLException ignored) {
                    // best effort; some proxies reject read-only/auto-commit changes
                }
            }
            try (PreparedStatement insert = wsConnection.prepareStatement(insertSql);
                 Statement sourceStatement = foreignConnection.createStatement()) {
                if (databaseType == DriverCatalog.DatabaseType.MYSQL
                        || databaseType == DriverCatalog.DatabaseType.MARIADB) {
                    try {
                        sourceStatement.setFetchSize(Integer.MIN_VALUE);
                    } catch (SQLException ignored) {
                        sourceStatement.setFetchSize(1000);
                    }
                } else {
                    sourceStatement.setFetchSize(Math.min(1000, 5000));
                }
                java.util.concurrent.atomic.AtomicReference<Statement> activeSource =
                        new java.util.concurrent.atomic.AtomicReference<>(sourceStatement);
                java.util.concurrent.atomic.AtomicBoolean watcherDone = new java.util.concurrent.atomic.AtomicBoolean();
                Thread cancelWatcher = null;
                if (cancelled != null) {
                    cancelWatcher = new Thread(() -> {
                        while (!watcherDone.get() && !Thread.currentThread().isInterrupted()) {
                            if (cancelled.getAsBoolean()) {
                                Statement current = activeSource.get();
                                if (current != null) {
                                    try {
                                        current.cancel();
                                    } catch (SQLException | RuntimeException ignored) {
                                        // statement may already be closed
                                    }
                                }
                            }
                            try {
                                Thread.sleep(25);
                            } catch (InterruptedException e) {
                                return;
                            }
                        }
                    }, "jt-foreign-import-cancel");
                    cancelWatcher.setDaemon(true);
                    cancelWatcher.start();
                }
                try (ResultSet rs = sourceStatement.executeQuery(selectSql)) {
                int batch = 0;
                int batchStartRow = 1;
                while (true) {
                    if ((cancelled != null && cancelled.getAsBoolean())
                            || Thread.currentThread().isInterrupted()) {
                        throw new ForeignImportCancelledException();
                    }
                    boolean hasRow;
                    try {
                        hasRow = rs.next();
                    } catch (SQLException e) {
                        if ((cancelled != null && cancelled.getAsBoolean())
                                || Thread.currentThread().isInterrupted()) {
                            throw new ForeignImportCancelledException();
                        }
                        throw new ForeignImportException("Could not read source table \""
                                + spec.sourceTable() + "\": " + e.getMessage(), e);
                    }
                    if (!hasRow) {
                        break;
                    }
                    if (batch == 0) {
                        batchStartRow = (int) Math.min(Integer.MAX_VALUE, rowNumber + 1);
                    }
                    rowNumber++;
                    for (int i = 0; i < spec.columns().size(); i++) {
                        ForeignImportConfig.ForeignColumnSpec column = spec.columns().get(i);
                        Object sourceValue = readSourceValue(rs, i + 1);
                        Object converted;
                        try {
                            converted = ForeignValueConverter.convert(sourceValue, column.targetType());
                        } catch (IllegalArgumentException e) {
                            throw new ForeignImportException("Row " + rowNumber + ", column \""
                                    + column.sourceName() + "\" -> \"" + column.targetName() + "\": "
                                    + e.getMessage() + " (value: \"" + abbreviate(sourceValue)
                                    + "\", expected " + column.targetType() + ")");
                        }
                        if (converted == null) {
                            insert.setNull(i + 1, java.sql.Types.NULL);
                        } else if (converted instanceof byte[] bytes) {
                            insert.setBytes(i + 1, bytes);
                        } else {
                            insert.setObject(i + 1, converted);
                        }
                    }
                    insert.addBatch();
                    batch++;
                    imported++;
                    if (imported % 100 == 0) {
                        rowProgress.accept(imported);
                    }
                    if (batch >= net.weichware.jtable.grid.GridTuning.CSV_IMPORT_BATCH_SIZE) {
                        if ((cancelled != null && cancelled.getAsBoolean())
                                || Thread.currentThread().isInterrupted()) {
                            throw new ForeignImportCancelledException();
                        }
                        executeBatch(insert, batchStartRow, (int) Math.min(Integer.MAX_VALUE, rowNumber));
                        batch = 0;
                    }
                }
                if (batch > 0) {
                    if ((cancelled != null && cancelled.getAsBoolean())
                            || Thread.currentThread().isInterrupted()) {
                        throw new ForeignImportCancelledException();
                    }
                    executeBatch(insert, batchStartRow, (int) Math.min(Integer.MAX_VALUE, rowNumber));
                }
                wsConnection.commit();
                return new TableResult(spec.sourceSchema(), spec.sourceTable(), targetTable, imported,
                        true, false, null);
                } finally {
                    watcherDone.set(true);
                    if (cancelWatcher != null) {
                        cancelWatcher.interrupt();
                    }
                    if (databaseType == DriverCatalog.DatabaseType.POSTGRESQL) {
                        try {
                            foreignConnection.rollback();
                        } catch (SQLException ignored) {
                            // read-only stream rollback best effort
                        }
                    }
                }
            }
        } catch (SQLException e) {
            if ((cancelled != null && cancelled.getAsBoolean()) || Thread.currentThread().isInterrupted()) {
                boolean leftover = rollbackAndDrop(wsConnection, targetTable, createdTable, e);
                if (!leftover) {
                    throw new ForeignImportCancelledException();
                }
                throw new ForeignImportException("Import cancelled; partial table could not be dropped. "
                        + "Discard/reopen the project.", true, e);
            }
            boolean leftover = rollbackAndDrop(wsConnection, targetTable, createdTable, e);
            throw new ForeignImportException("Import failed for table \"" + targetTable + "\" at row "
                    + Math.max(1, rowNumber) + ": " + e.getMessage()
                    + (leftover ? "; partial table could not be dropped. Discard/reopen the project." : ""),
                    leftover, e);
        } catch (ForeignImportException e) {
            boolean leftover = rollbackAndDrop(wsConnection, targetTable, createdTable, e);
            if (!leftover) {
                throw e;
            }
            throw new ForeignImportException(e.getMessage()
                    + "; partial table could not be dropped. Discard/reopen the project.", true, e);
        } catch (ForeignImportCancelledException e) {
            boolean leftover = rollbackAndDrop(wsConnection, targetTable, createdTable, e);
            if (!leftover) {
                throw e;
            }
            throw new ForeignImportException("Import cancelled; partial table could not be dropped. "
                    + "Discard/reopen the project.", true, e);
        } catch (RuntimeException e) {
            boolean leftover = rollbackAndDrop(wsConnection, targetTable, createdTable, e);
            if (e instanceof ForeignImportCancelledException) {
                if (!leftover) {
                    throw e;
                }
                throw new ForeignImportException("Import cancelled; partial table could not be dropped. "
                        + "Discard/reopen the project.", true, e);
            }
            throw new ForeignImportException("Import failed for table \"" + targetTable + "\" at row "
                    + Math.max(1, rowNumber) + ": " + messageOf(e)
                    + (leftover ? "; partial table could not be dropped. Discard/reopen the project." : ""),
                    leftover, e);
        } finally {
            try {
                wsConnection.setAutoCommit(autoCommit);
            } catch (SQLException ignored) {
                // connection closing
            }
        }
    }

    private static void executeBatch(PreparedStatement insert, int firstRow, int lastRow) throws SQLException {
        try {
            insert.executeBatch();
        } catch (SQLException e) {
            String range = firstRow == lastRow ? "row " + firstRow : "rows " + firstRow + "-" + lastRow;
            throw new SQLException("Batch insert failed near " + range + ": " + e.getMessage(), e.getSQLState(),
                    e.getErrorCode(), e);
        }
    }

    /** Rolls back and drops the current table; returns true when a leftover table could not be removed. */
    private static boolean rollbackAndDrop(Connection connection, String targetTable, boolean createdTable,
                                           Throwable failure) {
        try {
            connection.rollback();
        } catch (SQLException e) {
            failure.addSuppressed(e);
        }
        boolean leftover = false;
        if (createdTable) {
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("DROP TABLE IF EXISTS " + SqlIdentifiers.qualified("PUBLIC", targetTable));
                connection.commit();
            } catch (SQLException e) {
                failure.addSuppressed(e);
                try {
                    leftover = SchemaIntrospector.tableExists(connection, "PUBLIC", targetTable);
                } catch (SQLException ignored) {
                    leftover = true;
                }
            }
        }
        return leftover;
    }

    /** Bounds one LOB value fetched into memory for a target INSERT batch. */
    private static final long MAX_LOB_BYTES = 64L * 1024 * 1024;

    private static Object readSourceValue(ResultSet rs, int index) throws SQLException {
        Object raw = rs.getObject(index);
        if (raw == null) {
            return null;
        }
        if (raw instanceof Clob clob) {
            try {
                long length = clob.length();
                if (length > MAX_LOB_BYTES) {
                    throw new SQLException("LOB value too large (" + length + " characters; maximum supported is "
                            + MAX_LOB_BYTES + ")");
                }
                return clob.getSubString(1, (int) length);
            } finally {
                try {
                    clob.free();
                } catch (SQLException ignored) {
                    // best effort
                }
            }
        }
        if (raw instanceof Blob blob) {
            try {
                long length = blob.length();
                if (length > MAX_LOB_BYTES) {
                    throw new SQLException("LOB value too large (" + length + " bytes; maximum supported is "
                            + MAX_LOB_BYTES + ")");
                }
                return blob.getBytes(1, (int) length);
            } finally {
                try {
                    blob.free();
                } catch (SQLException ignored) {
                    // best effort
                }
            }
        }
        if (raw instanceof SQLXML xml) {
            try {
                java.io.Reader reader = xml.getCharacterStream();
                if (reader == null) {
                    throw new SQLException("Could not read SQLXML value: the JDBC driver did not provide a "
                            + "character stream");
                }
                try (java.io.Reader bounded = reader) {
                    StringBuilder value = new StringBuilder();
                    char[] buffer = new char[8192];
                    long total = 0;
                    int read;
                    while ((read = bounded.read(buffer)) != -1) {
                        total += read;
                        if (total > MAX_LOB_BYTES) {
                            throw new SQLException("SQLXML value too large (more than "
                                    + MAX_LOB_BYTES + " characters)");
                        }
                        value.append(buffer, 0, read);
                    }
                    return value.toString();
                } catch (java.io.IOException e) {
                    throw new SQLException("Could not read SQLXML value: " + e.getMessage(), e);
                }
            } finally {
                try {
                    xml.free();
                } catch (SQLException ignored) {
                    // best effort
                }
            }
        }
        return raw;
    }

    private static String abbreviate(Object value) {
        if (value == null) {
            return "";
        }
        String text = value instanceof byte[] bytes
                ? "[bytes " + bytes.length + "]" : String.valueOf(value);
        text = text.replace('\n', ' ').replace('\r', ' ');
        return text.length() <= 60 ? text : text.substring(0, 57) + "...";
    }

    private static String messageOf(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && (current.getMessage() == null || current.getMessage().isBlank())) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    /** Conversion of foreign JDBC values to the selected H2 target type. */
    public static final class ForeignValueConverter {
        private ForeignValueConverter() {
        }

        public static Object convert(Object raw, String targetTypeText) {
            if (raw == null) {
                return null;
            }
            JdbcTypeMapper.H2Type target = JdbcTypeMapper.parseH2Type(targetTypeText);
            return switch (target.category()) {
                case INTEGER -> toInteger(raw, target);
                case DECIMAL -> toDecimal(raw, target);
                case FLOAT -> toDouble(raw);
                case BOOLEAN -> toBoolean(raw);
                case TEXT -> toText(raw, target);
                case LOB -> target.binaryLob() ? toBytes(raw) : toLobText(raw);
                case BINARY -> toBytes(raw);
                case DATE -> toDate(raw);
                case TIME -> toTime(raw);
                case TIMESTAMP -> toTimestamp(raw);
                case TIMESTAMP_TZ -> toTimestampTz(raw);
                case JSON -> toStringValue(raw);
                case OTHER -> toOther(raw, target);
            };
        }

        private static Long toInteger(Object raw, JdbcTypeMapper.H2Type target) {
            long value;
            if (raw instanceof BigDecimal decimal) {
                try {
                    value = decimal.longValueExact();
                } catch (ArithmeticException e) {
                    throw new IllegalArgumentException("Expected an integer, got: " + raw);
                }
            } else if (raw instanceof BigInteger integer) {
                try {
                    value = integer.longValueExact();
                } catch (ArithmeticException e) {
                    throw new IllegalArgumentException("Integer out of range: " + raw);
                }
            } else if (raw instanceof Byte || raw instanceof Short || raw instanceof Integer
                    || raw instanceof Long) {
                value = ((Number) raw).longValue();
            } else if (raw instanceof Number number) {
                double d = number.doubleValue();
                if (Double.isNaN(d) || Double.isInfinite(d) || d != Math.rint(d)) {
                    throw new IllegalArgumentException("Expected an integer, got: " + raw);
                }
                value = (long) d;
            } else if (raw instanceof CharSequence chars) {
                try {
                    value = new BigDecimal(chars.toString().trim()).longValueExact();
                } catch (NumberFormatException | ArithmeticException e) {
                    throw new IllegalArgumentException("Expected an integer, got: " + raw);
                }
            } else {
                throw new IllegalArgumentException("Cannot convert " + raw.getClass().getSimpleName()
                        + " to an integer");
            }
            String sql = target.sql();
            long min = Long.MIN_VALUE;
            long max = Long.MAX_VALUE;
            if (sql.equals("TINYINT")) {
                min = Byte.MIN_VALUE;
                max = Byte.MAX_VALUE;
            } else if (sql.equals("SMALLINT")) {
                min = Short.MIN_VALUE;
                max = Short.MAX_VALUE;
            } else if (sql.equals("INTEGER")) {
                min = Integer.MIN_VALUE;
                max = Integer.MAX_VALUE;
            }
            if (value < min || value > max) {
                throw new IllegalArgumentException("Value " + value + " is out of range for " + sql);
            }
            return value;
        }

        private static BigDecimal toDecimal(Object raw, JdbcTypeMapper.H2Type target) {
            BigDecimal value;
            if (raw instanceof BigDecimal decimal) {
                value = decimal;
            } else if (raw instanceof BigInteger integer) {
                value = new BigDecimal(integer);
            } else if (raw instanceof Number number) {
                double d = number.doubleValue();
                if (Double.isNaN(d) || Double.isInfinite(d)) {
                    throw new IllegalArgumentException("Invalid decimal value: " + raw);
                }
                value = new BigDecimal(raw.toString());
            } else if (raw instanceof CharSequence chars) {
                try {
                    value = new BigDecimal(chars.toString().trim());
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Expected a decimal, got: " + raw);
                }
            } else {
                throw new IllegalArgumentException("Cannot convert " + raw.getClass().getSimpleName()
                        + " to a decimal");
            }
            if (target.precision() > 0) {
                try {
                    value = value.setScale(target.scale(), RoundingMode.UNNECESSARY);
                } catch (ArithmeticException e) {
                    throw new IllegalArgumentException("Value " + value.toPlainString()
                            + " has more than " + target.scale() + " fractional digit(s) for " + target.sql());
                }
                if (value.precision() > target.precision()) {
                    throw new IllegalArgumentException("Value " + value.toPlainString()
                            + " exceeds precision " + target.precision() + " for " + target.sql());
                }
            }
            return value;
        }

        private static Double toDouble(Object raw) {
            if (raw instanceof Number number) {
                return number.doubleValue();
            }
            if (raw instanceof CharSequence chars) {
                try {
                    return Double.parseDouble(chars.toString().trim());
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Expected a number, got: " + raw);
                }
            }
            throw new IllegalArgumentException("Cannot convert " + raw.getClass().getSimpleName()
                    + " to a floating-point number");
        }

        private static Boolean toBoolean(Object raw) {
            if (raw instanceof Boolean bool) {
                return bool;
            }
            if (raw instanceof Number number) {
                if (number instanceof BigDecimal decimal) {
                    if (decimal.compareTo(BigDecimal.ZERO) == 0) {
                        return false;
                    }
                    if (decimal.compareTo(BigDecimal.ONE) == 0) {
                        return true;
                    }
                } else if (number.doubleValue() == 0.0) {
                    return false;
                } else if (number.doubleValue() == 1.0) {
                    return true;
                }
                throw new IllegalArgumentException("Expected 0/1 or boolean, got: " + raw);
            }
            if (raw instanceof CharSequence chars) {
                return TypeConverter.parseBoolean(chars.toString());
            }
            throw new IllegalArgumentException("Cannot convert " + raw.getClass().getSimpleName()
                    + " to BOOLEAN");
        }

        private static String toText(Object raw, JdbcTypeMapper.H2Type target) {
            String text;
            if (raw instanceof byte[] bytes) {
                text = Base64.getEncoder().encodeToString(bytes);
            } else if (raw instanceof Clob clob) {
                try {
                    text = clob.getSubString(1, Math.toIntExact(clob.length()));
                } catch (SQLException e) {
                    throw new IllegalArgumentException("Could not read CLOB value: " + e.getMessage());
                }
            } else if (raw instanceof Blob blob) {
                try {
                    text = Base64.getEncoder().encodeToString(blob.getBytes(1, Math.toIntExact(blob.length())));
                } catch (SQLException e) {
                    throw new IllegalArgumentException("Could not read BLOB value: " + e.getMessage());
                }
            } else {
                text = raw.toString();
            }
            if (target.length() > 0 && text.length() > target.length()) {
                throw new IllegalArgumentException("Value is too long for " + target.sql() + " (max "
                        + target.length() + " characters)");
            }
            return text;
        }

        private static String toLobText(Object raw) {
            if (raw instanceof byte[] bytes) {
                return new String(bytes, StandardCharsets.UTF_8);
            }
            if (raw instanceof Clob clob) {
                try {
                    return clob.getSubString(1, Math.toIntExact(clob.length()));
                } catch (SQLException e) {
                    throw new IllegalArgumentException("Could not read CLOB value: " + e.getMessage());
                }
            }
            return raw.toString();
        }

        private static byte[] toBytes(Object raw) {
            if (raw instanceof byte[] bytes) {
                return bytes;
            }
            if (raw instanceof Blob blob) {
                try {
                    return blob.getBytes(1, Math.toIntExact(blob.length()));
                } catch (SQLException e) {
                    throw new IllegalArgumentException("Could not read BLOB value: " + e.getMessage());
                }
            }
            if (raw instanceof InputStream in) {
                try {
                    return in.readAllBytes();
                } catch (IOException e) {
                    throw new IllegalArgumentException("Could not read binary stream: " + e.getMessage());
                }
            }
            if (raw instanceof CharSequence chars) {
                return chars.toString().getBytes(StandardCharsets.UTF_8);
            }
            throw new IllegalArgumentException("Cannot convert " + raw.getClass().getSimpleName()
                    + " to binary");
        }

        private static LocalDate toDate(Object raw) {
            if (raw instanceof LocalDate date) {
                return date;
            }
            if (raw instanceof java.sql.Date date) {
                return date.toLocalDate();
            }
            if (raw instanceof java.sql.Timestamp ts) {
                return ts.toLocalDateTime().toLocalDate();
            }
            if (raw instanceof LocalDateTime ts) {
                return ts.toLocalDate();
            }
            if (raw instanceof CharSequence chars) {
                try {
                    return LocalDate.parse(chars.toString().trim());
                } catch (DateTimeParseException e) {
                    throw new IllegalArgumentException("Expected a date, got: " + raw);
                }
            }
            throw new IllegalArgumentException("Cannot convert " + raw.getClass().getSimpleName() + " to DATE");
        }

        private static LocalTime toTime(Object raw) {
            if (raw instanceof LocalTime time) {
                return time;
            }
            if (raw instanceof java.sql.Time time) {
                return time.toLocalTime();
            }
            if (raw instanceof LocalDateTime ts) {
                return ts.toLocalTime();
            }
            if (raw instanceof java.sql.Timestamp ts) {
                return ts.toLocalDateTime().toLocalTime();
            }
            if (raw instanceof OffsetTime time) {
                return time.toLocalTime();
            }
            if (raw instanceof CharSequence chars) {
                try {
                    return LocalTime.parse(chars.toString().trim());
                } catch (DateTimeParseException e) {
                    throw new IllegalArgumentException("Expected a time, got: " + raw);
                }
            }
            throw new IllegalArgumentException("Cannot convert " + raw.getClass().getSimpleName() + " to TIME");
        }

        private static LocalDateTime toTimestamp(Object raw) {
            if (raw instanceof LocalDateTime ts) {
                return ts;
            }
            if (raw instanceof java.sql.Timestamp ts) {
                return ts.toLocalDateTime();
            }
            if (raw instanceof java.sql.Date date) {
                return date.toLocalDate().atStartOfDay();
            }
            if (raw instanceof LocalDate date) {
                return date.atStartOfDay();
            }
            if (raw instanceof OffsetDateTime ts) {
                return ts.toLocalDateTime();
            }
            if (raw instanceof ZonedDateTime ts) {
                return ts.toLocalDateTime();
            }
            if (raw instanceof CharSequence chars) {
                String normalized = normalizeTimestamp(chars.toString().trim());
                try {
                    return LocalDateTime.parse(normalized);
                } catch (DateTimeParseException e) {
                    throw new IllegalArgumentException("Expected a timestamp, got: " + raw);
                }
            }
            throw new IllegalArgumentException("Cannot convert " + raw.getClass().getSimpleName()
                    + " to TIMESTAMP");
        }

        private static OffsetDateTime toTimestampTz(Object raw) {
            if (raw instanceof OffsetDateTime ts) {
                return ts;
            }
            if (raw instanceof ZonedDateTime ts) {
                return ts.toOffsetDateTime();
            }
            if (raw instanceof java.time.Instant instant) {
                return instant.atOffset(java.time.ZoneOffset.UTC);
            }
            if (raw instanceof LocalDateTime ts) {
                return ts.atOffset(java.time.ZoneOffset.UTC);
            }
            if (raw instanceof java.sql.Date date) {
                return date.toLocalDate().atStartOfDay().atOffset(java.time.ZoneOffset.UTC);
            }
            if (raw instanceof java.sql.Timestamp ts) {
                return ts.toInstant().atOffset(java.time.ZoneOffset.UTC);
            }
            if (raw instanceof CharSequence chars) {
                String normalized = normalizeTimestamp(chars.toString().trim());
                try {
                    return OffsetDateTime.parse(normalized);
                } catch (DateTimeParseException e) {
                    throw new IllegalArgumentException("Expected a timestamp with time zone, got: " + raw);
                }
            }
            throw new IllegalArgumentException("Cannot convert " + raw.getClass().getSimpleName()
                    + " to TIMESTAMP WITH TIME ZONE");
        }

        private static String normalizeTimestamp(String text) {
            int space = text.indexOf(' ');
            return space > 0 && text.indexOf('T') < 0
                    ? text.substring(0, space) + "T" + text.substring(space + 1) : text;
        }

        private static String toStringValue(Object raw) {
            if (raw instanceof byte[] bytes) {
                return Base64.getEncoder().encodeToString(bytes);
            }
            return raw.toString();
        }

        private static Object toOther(Object raw, JdbcTypeMapper.H2Type target) {
            if (target.sql().equals("TIME WITH TIME ZONE")) {
                if (raw instanceof OffsetTime time) {
                    return time;
                }
                if (raw instanceof LocalTime time) {
                    return time;
                }
                if (raw instanceof java.sql.Time time) {
                    return time.toLocalTime();
                }
                if (raw instanceof java.sql.Timestamp ts) {
                    return ts.toLocalDateTime().toLocalTime();
                }
                if (raw instanceof LocalDateTime ts) {
                    return ts.toLocalTime();
                }
                if (raw instanceof CharSequence chars) {
                    try {
                        return OffsetTime.parse(chars.toString().trim());
                    } catch (DateTimeParseException e) {
                        throw new IllegalArgumentException("Expected a time with time zone, got: " + raw);
                    }
                }
                throw new IllegalArgumentException("Cannot convert " + raw.getClass().getSimpleName()
                        + " to TIME WITH TIME ZONE");
            }
            return raw;
        }
    }
}
