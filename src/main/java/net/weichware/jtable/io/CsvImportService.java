package net.weichware.jtable.io;

import net.weichware.jtable.model.SchemaIntrospector;
import net.weichware.jtable.storage.SidecarLock;
import net.weichware.jtable.storage.SqlIdentifiers;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Streaming CSV/TSV import. Promotes a memory workspace first, creates the target table,
 * inserts in batches, and on any error/cancellation rolls back and explicitly drops the
 * created table so no partial table remains. Success commits, marks dirty and bumps the
 * workspace generation.
 */
public final class CsvImportService {

    public interface ProgressListener {
        void onProgress(long rowsImported);
    }

    public record ImportResult(String tableName, long rowCount) {
    }

    private CsvImportService() {
    }

    /**
     * Validates the config (file, target name, unique columns, types/patterns). Throws
     * {@link CsvImportException} with a clear message.
     */
    public static void validateConfig(Workspace workspace, CsvImportConfig config) {
        if (config == null) {
            throw new CsvImportException("No import configuration");
        }
        Path file = config.file();
        if (file == null || !Files.isRegularFile(file) || !Files.isReadable(file)) {
            throw new CsvImportException("CSV file is missing or not readable: " + file);
        }
        if (config.delimiter() == '\r' || config.delimiter() == '\n') {
            throw new CsvImportException("Delimiter must be a visible character");
        }
        if (config.quote() == '\r' || config.quote() == '\n') {
            throw new CsvImportException("Quote character must be a visible character");
        }
        if (config.quote() == config.delimiter()) {
            throw new CsvImportException("Quote character and delimiter must differ");
        }
        try {
            CsvTableNames.validate(config.targetTableName());
        } catch (IllegalArgumentException e) {
            throw new CsvImportException(e.getMessage());
        }
        if (config.columns().isEmpty()) {
            throw new CsvImportException("At least one column is required");
        }
        Set<String> names = new HashSet<>();
        for (int i = 0; i < config.columns().size(); i++) {
            CsvColumnConfig column = config.columns().get(i);
            String label = "Column " + (i + 1);
            if (column.name().isBlank()) {
                throw new CsvImportException(label + ": column name is required");
            }
            if (SchemaIntrospector.isInternalName(column.name())) {
                throw new CsvImportException(label + ": names starting with _jtabular_ are reserved");
            }
            if (!names.add(column.name())) {
                throw new CsvImportException(label + ": duplicate column name \"" + column.name() + "\"");
            }
            try {
                CsvValueConverter.validateFormatPattern(column);
            } catch (IllegalArgumentException e) {
                throw new CsvImportException(label + " (\"" + column.name() + "\"): " + e.getMessage());
            }
        }
        if (workspace != null) {
            boolean exists;
            try {
                exists = workspace.withConnection(connection ->
                        SchemaIntrospector.tableExists(connection, "PUBLIC", config.targetTableName().trim()));
            } catch (StorageException e) {
                throw new CsvImportException("Could not check target table: " + e.getMessage(), e);
            }
            if (exists) {
                throw new CsvImportException("A table named \"" + config.targetTableName().trim()
                        + "\" already exists in PUBLIC");
            }
        }
    }

    public static ImportResult importCsv(Workspace workspace, CsvImportConfig config,
                                         ProgressListener progress, BooleanSupplier cancelled) {
        validateConfig(workspace, config);
        if (workspace.isMemory()) {
            try {
                workspace.promoteToFile();
            } catch (StorageException e) {
                throw new CsvImportException("Could not promote project before import: " + e.getMessage(), e);
            }
        }
        CsvImportConfig effective = new CsvImportConfig(config.file(), config.charset(), config.delimiter(),
                config.quote(), config.backslashEscape(), config.hasHeader(), config.columns(),
                config.targetTableName().trim());
        ImportResult result;
        try {
            result = workspace.withConnection(connection ->
                    importWithConnection(connection, effective, progress, cancelled));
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

    private static ImportResult importWithConnection(Connection connection, CsvImportConfig config,
                                                     ProgressListener progress, BooleanSupplier cancelled)
            throws SQLException {
        String target = config.targetTableName().trim();
        if (SchemaIntrospector.tableExists(connection, "PUBLIC", target)) {
            throw new CsvImportException("A table named \"" + target + "\" already exists in PUBLIC");
        }
        boolean createdTable = false;
        long rowNumber = 0;
        boolean autoCommit = connection.getAutoCommit();
        try {
            connection.setAutoCommit(false);
            String createSql = createTableSql(target, config.columns());
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate(createSql);
            }
            createdTable = true;

            String insertSql = insertSql(target, config.columns());
            CharSetReaderHolder readerHolder = openReader(config);
            try (Reader input = readerHolder.reader;
                 CsvReader csv = new CsvReader(input, config.delimiter(), config.quote(),
                         config.backslashEscape());
                 PreparedStatement insert = connection.prepareStatement(insertSql)) {
                if (config.hasHeader()) {
                    // Skip exactly the header row in the file; names/types come from the wizard.
                    csv.nextRow();
                }
                int batch = 0;
                long imported = 0;
                List<CsvField> row;
                while (true) {
                    checkCancelled(cancelled);
                    try {
                        row = csv.nextRow();
                    } catch (IOException e) {
                        throw new CsvImportException("CSV parse error at row " + (rowNumber + 1) + ": "
                                + e.getMessage(), e);
                    }
                    if (row == null) {
                        break;
                    }
                    rowNumber++;
                    checkCancelled(cancelled);
                    if (row.size() > config.columns().size()) {
                        throw new CsvImportException("Row " + rowNumber + ": expected " + config.columns().size()
                                + " field(s) but found " + row.size());
                    }
                    for (int col = 0; col < config.columns().size(); col++) {
                        CsvColumnConfig column = config.columns().get(col);
                        CsvField field = col < row.size() ? row.get(col) : new CsvField("", false);
                        Object value;
                        try {
                            value = CsvValueConverter.convert(field, column);
                        } catch (IllegalArgumentException e) {
                            throw new CsvImportException("Row " + rowNumber + ", column \"" + column.name()
                                    + "\": " + e.getMessage() + " (value: \"" + abbreviate(field.value())
                                    + "\", expected " + column.type().sql() + ")");
                        }
                        insert.setObject(col + 1, value);
                    }
                    insert.addBatch();
                    batch++;
                    imported++;
                    if (batch >= net.weichware.jtable.grid.GridTuning.CSV_IMPORT_BATCH_SIZE) {
                        checkCancelled(cancelled);
                        insert.executeBatch();
                        batch = 0;
                        if (progress != null) {
                            progress.onProgress(imported);
                        }
                    }
                }
                if (batch > 0) {
                    checkCancelled(cancelled);
                    insert.executeBatch();
                }
                checkCancelled(cancelled);
                connection.commit();
                if (progress != null) {
                    progress.onProgress(imported);
                }
                return new ImportResult(target, imported);
            }
        } catch (IOException e) {
            rollbackAndDrop(connection, target, createdTable, e);
            throw new CsvImportException("Import failed at row " + Math.max(1, rowNumber) + ": "
                    + e.getMessage(), e);
        } catch (CsvImportException e) {
            rollbackAndDrop(connection, target, createdTable, e);
            throw e;
        } catch (SQLException | RuntimeException e) {
            rollbackAndDrop(connection, target, createdTable, e);
            throw new CsvImportException("Import failed at row " + Math.max(1, rowNumber) + ": "
                    + messageOf(e), e);
        } finally {
            try {
                connection.setAutoCommit(autoCommit);
            } catch (SQLException ignored) {
                // Connection is closing/returned to provider.
            }
        }
    }

    private record CharSetReaderHolder(Reader reader) {
    }

    private static CharSetReaderHolder openReader(CsvImportConfig config) throws IOException {
        return new CharSetReaderHolder(CsvIo.openReader(config.file(), config.charset()));
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if ((cancelled != null && cancelled.getAsBoolean()) || Thread.currentThread().isInterrupted()) {
            throw new CsvImportCancelledException();
        }
    }

    private static void rollbackAndDrop(Connection connection, String target, boolean createdTable,
                                        Throwable failure) {
        try {
            connection.rollback();
        } catch (SQLException e) {
            failure.addSuppressed(e);
        }
        if (createdTable) {
            // H2 DDL commits implicitly, so rollback alone would leave the created (empty) table.
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("DROP TABLE IF EXISTS " + SqlIdentifiers.qualified("PUBLIC", target));
                connection.commit();
            } catch (SQLException e) {
                failure.addSuppressed(e);
            }
        }
    }

    private static String createTableSql(String target, List<CsvColumnConfig> columns) {
        List<String> definitions = new ArrayList<>();
        for (CsvColumnConfig column : columns) {
            definitions.add(SqlIdentifiers.quote(column.name()) + " " + column.type().sql());
        }
        return "CREATE TABLE " + SqlIdentifiers.qualified("PUBLIC", target) + " ("
                + String.join(", ", definitions) + ")";
    }

    private static String insertSql(String target, List<CsvColumnConfig> columns) {
        List<String> names = new ArrayList<>();
        List<String> placeholders = new ArrayList<>();
        for (CsvColumnConfig column : columns) {
            names.add(SqlIdentifiers.quote(column.name()));
            placeholders.add("?");
        }
        return "INSERT INTO " + SqlIdentifiers.qualified("PUBLIC", target) + " ("
                + String.join(", ", names) + ") VALUES (" + String.join(", ", placeholders) + ")";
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
