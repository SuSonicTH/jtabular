package net.weichware.jtable.io;

import net.weichware.jtable.model.SchemaIntrospector;
import net.weichware.jtable.storage.SqlIdentifiers;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Streaming JSON/NDJSON/XLSX import sharing the CSV conversion/DDL policy: type inference
 * columns come from the wizard, rows are converted/inserted in batches, and any error or
 * cancellation rolls back and drops the created table.
 */
public final class TabularImportService {

    public interface ProgressListener {
        void onProgress(long rowsImported);
    }

    /** Progress for a multi-sheet workbook import: sheet identity and cumulative rows. */
    @FunctionalInterface
    public interface WorkbookProgressListener {
        void onProgress(int sheetIndex, int sheetCount, String tableName, long sheetRows, long totalRows);
    }

    public record WorkbookImportResult(List<CsvImportService.ImportResult> sheets, long totalRows) {
        public WorkbookImportResult {
            sheets = sheets == null ? List.of() : List.copyOf(sheets);
        }

        public int sheetCount() {
            return sheets.size();
        }
    }

    private static final class PartialCleanupException extends CsvImportException {
        PartialCleanupException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private TabularImportService() {
    }

    public static void validateConfig(Workspace workspace, TabularImportConfig config) {
        if (config == null) {
            throw new CsvImportException("No import configuration");
        }
        Path file = config.file();
        if (file == null || !Files.isRegularFile(file) || !Files.isReadable(file)) {
            throw new CsvImportException("Import file is missing or not readable: " + file);
        }
        if (config.format() != ImportFormat.JSON && config.format() != ImportFormat.NDJSON
                && config.format() != ImportFormat.XLSX) {
            throw new CsvImportException("Unsupported tabular import format: " + config.format());
        }
        try {
            CsvTableNames.validate(config.targetTableName());
        } catch (IllegalArgumentException e) {
            throw new CsvImportException(e.getMessage());
        }
        CsvImportService.validateColumns(config.columns(), true);
        if (workspace != null) {
            try {
                workspace.withConnection(connection -> {
                    if (SchemaIntrospector.tableExists(connection, "PUBLIC", config.targetTableName().trim())) {
                        throw new CsvImportException("A table named \"" + config.targetTableName().trim()
                                + "\" already exists in PUBLIC");
                    }
                    return null;
                });
            } catch (StorageException e) {
                if (e.getCause() instanceof CsvImportException cie) {
                    throw cie;
                }
                throw new CsvImportException("Could not check target table: " + e.getMessage(), e);
            }
        }
    }

    /** Validates all sheet configs and unique target names before anything is created. */
    public static void validateWorkbookConfigs(Workspace workspace, List<TabularImportConfig> configs) {
        if (configs == null || configs.isEmpty()) {
            throw new CsvImportException("At least one sheet is required for workbook import");
        }
        Set<String> targets = new HashSet<>();
        for (int i = 0; i < configs.size(); i++) {
            TabularImportConfig config = configs.get(i);
            if (config == null) {
                throw new CsvImportException("Sheet " + (i + 1) + " has no import configuration");
            }
            validateConfig(workspace, config);
            String key = config.targetTableName().trim().toLowerCase(Locale.ROOT);
            if (!targets.add(key)) {
                throw new CsvImportException("Duplicate target table name \"" + config.targetTableName().trim()
                        + "\" in workbook import (names are case-insensitive)");
            }
        }
    }

    public static CsvImportService.ImportResult importTable(Workspace workspace, TabularImportConfig config,
                                                            ProgressListener progress,
                                                            BooleanSupplier cancelled) {
        validateConfig(workspace, config);
        if (workspace.isMemory()) {
            try {
                workspace.promoteToFile();
            } catch (StorageException e) {
                throw new CsvImportException("Could not promote project before import: " + e.getMessage(), e);
            }
        }
        CsvImportService.ImportResult result;
        try {
            result = workspace.withConnection(connection ->
                    importWithConnection(connection, config, progress, cancelled));
        } catch (CsvImportException e) {
            throw e;
        } catch (StorageException e) {
            if (e.getCause() instanceof CsvImportException cie) {
                throw cie;
            }
            throw new CsvImportException("Import failed: " + e.getMessage(), e);
        }
        workspace.markDirty();
        workspace.bumpGeneration();
        return result;
    }

    /**
     * Imports a workbook of selected sheets into multiple tables with all-or-nothing
     * semantics. All configs are validated before promotion; H2 DDL commits implicitly, so
     * on any error/cancellation every table created in this batch is explicitly dropped.
     * If cleanup itself fails, the exception reports the cleanup failure and the workspace
     * is marked dirty/generation-bumped so partial state is not hidden.
     */
    public static WorkbookImportResult importWorkbook(Workspace workspace, List<TabularImportConfig> configs,
                                                      WorkbookProgressListener progress,
                                                      BooleanSupplier cancelled) {
        validateWorkbookConfigs(workspace, configs);
        if (workspace.isMemory()) {
            try {
                workspace.promoteToFile();
            } catch (StorageException e) {
                throw new CsvImportException("Could not promote project before import: " + e.getMessage(), e);
            }
        }
        WorkbookImportResult result;
        try {
            result = workspace.withConnection(connection ->
                    importWorkbookWithConnection(connection, configs, progress, cancelled));
        } catch (PartialCleanupException e) {
            workspace.markDirty();
            workspace.bumpGeneration();
            throw e;
        } catch (CsvImportException e) {
            throw e;
        } catch (StorageException e) {
            if (e.getCause() instanceof CsvImportException cie) {
                throw cie;
            }
            throw new CsvImportException("Import failed: " + e.getMessage(), e);
        }
        workspace.markDirty();
        workspace.bumpGeneration();
        return result;
    }

    private static CsvImportService.ImportResult importWithConnection(Connection connection,
                                                                      TabularImportConfig config,
                                                                      ProgressListener progress,
                                                                      BooleanSupplier cancelled)
            throws SQLException {
        String target = config.targetTableName().trim();
        if (SchemaIntrospector.tableExists(connection, "PUBLIC", target)) {
            throw new CsvImportException("A table named \"" + target + "\" already exists in PUBLIC");
        }
        boolean createdTable = false;
        boolean autoCommit = connection.getAutoCommit();
        try {
            connection.setAutoCommit(false);
            createTable(connection, target, config.columns());
            createdTable = true;
            long rows = insertRows(connection, config, progress, cancelled);
            CsvImportService.checkCancelled(cancelled);
            connection.commit();
            return new CsvImportService.ImportResult(target, rows);
        } catch (CsvImportException e) {
            CsvImportService.rollbackAndDrop(connection, target, createdTable, e);
            throw e;
        } catch (SQLException | RuntimeException e) {
            CsvImportService.rollbackAndDrop(connection, target, createdTable, e);
            throw new CsvImportException("Import failed: " + messageOf(e), e);
        } finally {
            try {
                connection.setAutoCommit(autoCommit);
            } catch (SQLException ignored) {
                // connection closing
            }
        }
    }

    private static WorkbookImportResult importWorkbookWithConnection(
            Connection connection, List<TabularImportConfig> configs,
            WorkbookProgressListener progress, BooleanSupplier cancelled) {
        List<String> createdTables = new ArrayList<>();
        List<CsvImportService.ImportResult> results = new ArrayList<>();
        long completedRows = 0;
        TabularImportConfig current = null;
        boolean autoCommit = true;
        try {
            autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            for (int i = 0; i < configs.size(); i++) {
                current = configs.get(i);
                checkCancelled(cancelled);
                String target = current.targetTableName().trim();
                if (SchemaIntrospector.tableExists(connection, "PUBLIC", target)) {
                    throw new CsvImportException("A table named \"" + target + "\" already exists in PUBLIC");
                }
                createTable(connection, target, current.columns());
                createdTables.add(target);
                final int sheetIndex = i;
                final long baseRows = completedRows;
                final String sheetTable = target;
                ProgressListener sheetProgress = progress == null ? null
                        : rows -> progress.onProgress(sheetIndex, configs.size(), sheetTable, rows,
                        baseRows + rows);
                if (progress != null) {
                    progress.onProgress(sheetIndex, configs.size(), target, 0, completedRows);
                }
                long rows = insertRows(connection, current, sheetProgress, cancelled);
                CsvImportService.checkCancelled(cancelled);
                completedRows += rows;
                results.add(new CsvImportService.ImportResult(target, rows));
            }
            connection.commit();
            return new WorkbookImportResult(results, completedRows);
        } catch (Throwable failure) {
            String sheetName = current == null ? null : sheetNameOf(current);
            String failingTable = current == null ? null : current.targetTableName().trim();
            List<Throwable> cleanupErrors = new ArrayList<>();
            try {
                connection.rollback();
            } catch (SQLException e) {
                cleanupErrors.add(new SQLException("Could not roll back active import transaction: "
                        + messageOf(e), e));
            }
            for (int i = createdTables.size() - 1; i >= 0; i--) {
                String table = createdTables.get(i);
                try (Statement statement = connection.createStatement()) {
                    statement.executeUpdate("DROP TABLE IF EXISTS "
                            + SqlIdentifiers.qualified("PUBLIC", table));
                } catch (SQLException e) {
                    cleanupErrors.add(new SQLException("Could not drop table \"" + table + "\": "
                            + messageOf(e), e));
                }
            }
            if (!createdTables.isEmpty()) {
                try {
                    connection.commit();
                } catch (SQLException e) {
                    cleanupErrors.add(new SQLException("Could not commit cleanup drops: "
                            + messageOf(e), e));
                }
            }
            if (!cleanupErrors.isEmpty()) {
                StringBuilder message = new StringBuilder(workbookErrorPrefix(sheetName, failingTable))
                        .append(messageOf(failure))
                        .append("; cleanup failed and partial tables may remain: ");
                for (int i = 0; i < cleanupErrors.size(); i++) {
                    if (i > 0) {
                        message.append("; ");
                    }
                    message.append(messageOf(cleanupErrors.get(i)));
                }
                PartialCleanupException partial = new PartialCleanupException(message.toString(), failure);
                for (Throwable cleanupError : cleanupErrors) {
                    partial.addSuppressed(cleanupError);
                }
                throw partial;
            }
            if (failure instanceof CsvImportCancelledException) {
                throw new CsvImportCancelledException();
            }
            if (failure instanceof CsvImportException cie) {
                throw new CsvImportException(workbookErrorPrefix(sheetName, failingTable)
                        + cie.getMessage(), cie);
            }
            if (failure instanceof Error error) {
                throw error;
            }
            throw new CsvImportException(workbookErrorPrefix(sheetName, failingTable)
                    + messageOf(failure), failure);
        } finally {
            try {
                connection.setAutoCommit(autoCommit);
            } catch (SQLException ignored) {
                // connection closing
            }
        }
    }

    private static void createTable(Connection connection, String target, List<CsvColumnConfig> columns)
            throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.executeUpdate(CsvImportService.createTableSql(target, columns));
        }
    }

    private static long insertRows(Connection connection, TabularImportConfig config,
                                   ProgressListener progress, BooleanSupplier cancelled)
            throws SQLException {
        String target = config.targetTableName().trim();
        int identityIndex = -1;
        for (int i = 0; i < config.columns().size(); i++) {
            if (config.columns().get(i).identity()) {
                identityIndex = i;
                break;
            }
        }
        String insertSql = CsvImportService.insertSql(target, config.columns());
        try (PreparedStatement insert = connection.prepareStatement(insertSql);
             PreparedStatement insertWithoutIdentity = identityIndex >= 0
                     ? connection.prepareStatement(
                             CsvImportService.insertSqlExcept(target, config.columns(), identityIndex))
                     : null) {
            RowInserter inserter = new RowInserter(insert, insertWithoutIdentity, identityIndex,
                    config.columns(), progress, cancelled);
            try {
                if (config.format() == ImportFormat.XLSX) {
                    importXlsx(config, inserter);
                } else {
                    importJson(config, inserter);
                }
                inserter.finish();
                return inserter.rows;
            } catch (CsvImportException | SQLException e) {
                throw e;
            } catch (IOException e) {
                long row = Math.max(1, inserter.rows + 1);
                throw new CsvImportException("Import failed at row " + row + ": " + e.getMessage(), e);
            } catch (Exception e) {
                if (e instanceof RuntimeException re) {
                    throw re;
                }
                throw new CsvImportException("Import failed: " + messageOf(e), e);
            }
        }
    }

    private static void importXlsx(TabularImportConfig config, RowInserter inserter) throws Exception {
        BooleanSupplier cancelled = inserter.cancelled;
        boolean[] first = {true};
        XlsxTableReader.streamRows(config.file(), Math.max(0, config.sheetIndex()), row -> {
            if (first[0] && config.hasHeader()) {
                first[0] = false;
                return;
            }
            first[0] = false;
            inserter.accept(normalizeXlsx(row, config.columns().size()));
        }, cancelled);
    }

    private static List<CsvField> normalizeXlsx(List<CsvField> row, int columnCount) {
        if (row.size() > columnCount) {
            for (int i = columnCount; i < row.size(); i++) {
                if (!row.get(i).value().isEmpty()) {
                    throw new CsvImportException("Row has " + row.size() + " field(s) but expected "
                            + columnCount + " (extra data at column " + (i + 1) + ")");
                }
            }
        }
        java.util.List<CsvField> out = new java.util.ArrayList<>(columnCount);
        for (int c = 0; c < columnCount; c++) {
            out.add(c < row.size() ? row.get(c) : new CsvField("", false));
        }
        return out;
    }

    private static void importJson(TabularImportConfig config, RowInserter inserter) throws Exception {
        BooleanSupplier cancelled = inserter.cancelled;
        JsonTableReader.ScanResult scan = JsonTableReader.scanKeys(config.file(), cancelled);
        JsonTableReader.streamNormalized(config.file(), scan.keys(), inserter::accept, cancelled);
    }

    private static String sheetNameOf(TabularImportConfig config) {
        if (config.format() == ImportFormat.XLSX) {
            try {
                List<String> sheets = XlsxTableReader.listSheets(config.file());
                int index = config.sheetIndex();
                if (index >= 0 && index < sheets.size()) {
                    return sheets.get(index);
                }
                return "index " + (index + 1);
            } catch (IOException | RuntimeException e) {
                return "index " + (config.sheetIndex() + 1);
            }
        }
        return config.file() == null || config.file().getFileName() == null
                ? "?" : config.file().getFileName().toString();
    }

    private static String workbookErrorPrefix(String sheetName, String tableName) {
        StringBuilder sb = new StringBuilder("Sheet ");
        if (sheetName == null) {
            sb.append("?");
        } else {
            sb.append('"').append(sheetName).append('"');
        }
        if (tableName != null && !tableName.isBlank()) {
            sb.append(" into table \"").append(tableName).append('"');
        }
        sb.append(" failed: ");
        return sb.toString();
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        CsvImportService.checkCancelled(cancelled);
    }

    private static final class RowInserter {
        private final PreparedStatement insert;
        private final PreparedStatement insertWithoutIdentity;
        private final int identityIndex;
        private final List<CsvColumnConfig> columns;
        private final ProgressListener progress;
        private final BooleanSupplier cancelled;
        private PreparedStatement activeInsert;
        private int batch;
        private long rows;

        RowInserter(PreparedStatement insert, PreparedStatement insertWithoutIdentity, int identityIndex,
                    List<CsvColumnConfig> columns, ProgressListener progress, BooleanSupplier cancelled) {
            this.insert = insert;
            this.insertWithoutIdentity = insertWithoutIdentity;
            this.identityIndex = identityIndex;
            this.columns = columns;
            this.progress = progress;
            this.cancelled = cancelled;
        }

        void accept(List<CsvField> row) throws Exception {
            CsvImportService.checkCancelled(cancelled);
            rows++;
            if (row.size() > columns.size()) {
                throw new CsvImportException("Row " + rows + ": expected " + columns.size()
                        + " field(s) but found " + row.size());
            }
            Object[] values = new Object[columns.size()];
            for (int col = 0; col < columns.size(); col++) {
                CsvColumnConfig column = columns.get(col);
                CsvField field = col < row.size() ? row.get(col) : new CsvField("", false);
                Object value;
                try {
                    value = CsvValueConverter.convert(field, column);
                } catch (IllegalArgumentException e) {
                    throw new CsvImportException("Row " + rows + ", column \"" + column.name() + "\": "
                            + e.getMessage() + " (value: \"" + abbreviate(field.value()) + "\", expected "
                            + column.type().sql() + ")");
                }
                if (value == null && !column.nullable() && !column.identity()) {
                    throw new CsvImportException("Row " + rows + ", column \"" + column.name()
                            + "\": NULL is not allowed for NOT NULL column " + column.type().sql());
                }
                values[col] = value;
            }
            boolean generateIdentity = identityIndex >= 0 && values[identityIndex] == null
                    && insertWithoutIdentity != null;
            PreparedStatement target = generateIdentity ? insertWithoutIdentity : insert;
            if (activeInsert != null && activeInsert != target && batch > 0) {
                flush();
            }
            activeInsert = target;
            int parameter = 1;
            for (int col = 0; col < values.length; col++) {
                if (generateIdentity && col == identityIndex) {
                    continue;
                }
                target.setObject(parameter++, values[col]);
            }
            target.addBatch();
            batch++;
            if (batch >= net.weichware.jtable.grid.GridTuning.CSV_IMPORT_BATCH_SIZE) {
                flush();
            }
        }

        void flush() throws SQLException {
            CsvImportService.checkCancelled(cancelled);
            if (batch > 0 && activeInsert != null) {
                activeInsert.executeBatch();
            }
            batch = 0;
            if (progress != null) {
                progress.onProgress(rows);
            }
        }

        void finish() throws SQLException {
            if (batch > 0) {
                flush();
            }
            if (progress != null) {
                progress.onProgress(rows);
            }
        }
    }

    private static String abbreviate(String value) {
        if (value == null) {
            return "";
        }
        String singleLine = value.replace('\n', ' ').replace('\r', ' ');
        return singleLine.length() <= 60 ? singleLine : singleLine.substring(0, 57) + "...";
    }

    private static String messageOf(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && (current.getMessage() == null || current.getMessage().isBlank())) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }
}
