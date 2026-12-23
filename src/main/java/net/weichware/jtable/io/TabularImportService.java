package net.weichware.jtable.io;

import net.weichware.jtable.model.SchemaIntrospector;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.List;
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
        RowInserter activeInserter = null;
        boolean autoCommit = connection.getAutoCommit();
        try {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate(CsvImportService.createTableSql(target, config.columns()));
            }
            createdTable = true;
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
                activeInserter = inserter;
                if (config.format() == ImportFormat.XLSX) {
                    importXlsx(config, inserter);
                } else {
                    importJson(config, inserter);
                }
                inserter.finish();
                CsvImportService.checkCancelled(cancelled);
                connection.commit();
                return new CsvImportService.ImportResult(target, inserter.rows);
            }
        } catch (IOException e) {
            CsvImportService.rollbackAndDrop(connection, target, createdTable, e);
            long row = activeInserter == null ? 1 : Math.max(1, activeInserter.rows + 1);
            throw new CsvImportException("Import failed at row " + row + ": " + e.getMessage(), e);
        } catch (CsvImportException e) {
            CsvImportService.rollbackAndDrop(connection, target, createdTable, e);
            throw e;
        } catch (SQLException | RuntimeException e) {
            CsvImportService.rollbackAndDrop(connection, target, createdTable, e);
            throw new CsvImportException("Import failed: " + messageOf(e), e);
        } catch (Exception e) {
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
