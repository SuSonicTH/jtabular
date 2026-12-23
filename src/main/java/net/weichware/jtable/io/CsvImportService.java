package net.weichware.jtable.io;

import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.SchemaIntrospector;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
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
        final CsvImportConfig cfg = normalizeConfig(config);
        Path file = cfg.file();
        if (file == null || !Files.isRegularFile(file) || !Files.isReadable(file)) {
            throw new CsvImportException("CSV file is missing or not readable: " + file);
        }
        if (cfg.delimiter() == '\r' || cfg.delimiter() == '\n') {
            throw new CsvImportException("Delimiter must be a visible character");
        }
        if (cfg.quote() == '\r' || cfg.quote() == '\n') {
            throw new CsvImportException("Quote character must be a visible character");
        }
        if (cfg.quote() == cfg.delimiter()) {
            throw new CsvImportException("Quote character and delimiter must differ");
        }
        try {
            CsvTableNames.validate(cfg.targetTableName());
        } catch (IllegalArgumentException e) {
            throw new CsvImportException(e.getMessage());
        }
        validateColumns(cfg.columns(), !cfg.append());
        if (workspace != null) {
            try {
                workspace.withConnection(connection -> {
                    validateTarget(connection, cfg);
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

    /** Shared column validation for CSV and structured tabular imports. */
    static void validateColumns(List<CsvColumnConfig> columns, boolean enforceIdentity) {
        if (columns == null || columns.isEmpty()) {
            throw new CsvImportException("At least one column is required");
        }
        Set<String> names = new HashSet<>();
        int identityCount = 0;
        for (int i = 0; i < columns.size(); i++) {
            CsvColumnConfig column = columns.get(i);
            String label = "Column " + (i + 1);
            if (column.name().isBlank()) {
                throw new CsvImportException(label + ": column name is required");
            }
            if (SchemaIntrospector.isInternalName(column.name())) {
                throw new CsvImportException(label + ": names starting with _jtabular_ are reserved");
            }
            if (!names.add(CsvHeaders.identifierKey(column.name()))) {
                throw new CsvImportException(label + ": duplicate column name \"" + column.name() + "\"");
            }
            try {
                CsvValueConverter.validateFormatPattern(column);
            } catch (IllegalArgumentException e) {
                throw new CsvImportException(label + " (\"" + column.name() + "\"): " + e.getMessage());
            }
            if (enforceIdentity && column.identity()) {
                identityCount++;
                if (!CsvColumnConfig.supportsIdentity(column.type())) {
                    throw new CsvImportException(label + " (\"" + column.name()
                            + "\"): identity requires an integer type");
                }
            }
        }
        if (enforceIdentity && identityCount > 1) {
            throw new CsvImportException("At most one identity column is allowed");
        }
    }

    private static void validateTarget(Connection connection, CsvImportConfig config) throws SQLException {
        String target = config.targetTableName().trim();
        boolean exists = SchemaIntrospector.tableExists(connection, "PUBLIC", target);
        if (config.append()) {
            if (!exists) {
                throw new CsvImportException("Target table \"" + target + "\" does not exist in PUBLIC");
            }
            TableMeta targetMeta = SchemaIntrospector.loadTable(connection, new TableRef("PUBLIC", target));
            resolveMappings(config, targetMeta);
        } else if (exists) {
            throw new CsvImportException("A table named \"" + target + "\" already exists in PUBLIC");
        }
    }

    record TargetMapping(int sourceIndex, String sourceName, String targetName, ColumnMeta target) {
    }

    static List<TargetMapping> resolveMappings(CsvImportConfig config, TableMeta targetMeta) {
        List<String> mapping = config.targetColumns();
        if (!mapping.isEmpty() && mapping.size() != config.columns().size()) {
            throw new CsvImportException("Column mapping must match the number of source columns ("
                    + config.columns().size() + ")");
        }
        List<TargetMapping> result = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (int i = 0; i < config.columns().size(); i++) {
            String targetName = mapping.isEmpty() ? config.columns().get(i).name()
                    : mapping.get(i).trim();
            if (targetName.isBlank()) {
                continue;
            }
            ColumnMeta target = targetMeta.column(targetName);
            if (target == null) {
                // H2 unquoted metadata names are uppercase; match exact first, then case-insensitively.
                for (ColumnMeta column : targetMeta.columns()) {
                    if (column.name().equalsIgnoreCase(targetName)) {
                        target = column;
                        break;
                    }
                }
            }
            if (target == null) {
                throw new CsvImportException("Column \"" + config.columns().get(i).name()
                        + "\" maps to unknown target column \"" + targetName + "\" in table \""
                        + targetMeta.ref().name() + "\"");
            }
            if (!used.add(CsvHeaders.identifierKey(target.name()))) {
                throw new CsvImportException("Target column \"" + target.name()
                        + "\" is mapped more than once");
            }
            result.add(new TargetMapping(i, config.columns().get(i).name(), target.name(), target));
        }
        if (result.isEmpty()) {
            throw new CsvImportException("At least one source column must map to a target column");
        }
        return result;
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
        CsvImportConfig effective = normalizeConfig(config);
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
        List<TargetMapping> mappings = List.of();
        if (config.append()) {
            if (!SchemaIntrospector.tableExists(connection, "PUBLIC", target)) {
                throw new CsvImportException("Target table \"" + target + "\" does not exist in PUBLIC");
            }
            TableMeta targetMeta = SchemaIntrospector.loadTable(connection, new TableRef("PUBLIC", target));
            mappings = resolveMappings(config, targetMeta);
        } else if (SchemaIntrospector.tableExists(connection, "PUBLIC", target)) {
            throw new CsvImportException("A table named \"" + target + "\" already exists in PUBLIC");
        }
        boolean createdTable = false;
        long rowNumber = 0;
        boolean autoCommit = connection.getAutoCommit();
        try {
            connection.setAutoCommit(false);
            if (!config.append()) {
                String createSql = createTableSql(target, config.columns());
                try (Statement statement = connection.createStatement()) {
                    statement.executeUpdate(createSql);
                }
                createdTable = true;
            }

            int identityParam = -1;
            if (config.append()) {
                for (int i = 0; i < mappings.size(); i++) {
                    if (mappings.get(i).target().identity()) {
                        identityParam = i;
                        break;
                    }
                }
            } else {
                for (int i = 0; i < config.columns().size(); i++) {
                    if (config.columns().get(i).identity()) {
                        identityParam = i;
                        break;
                    }
                }
            }
            String insertSql = config.append()
                    ? appendInsertSql(target, mappings)
                    : insertSql(target, config.columns());
            String insertWithoutIdentitySql = null;
            if (identityParam >= 0) {
                insertWithoutIdentitySql = config.append()
                        ? appendInsertSqlExcept(target, mappings, identityParam)
                        : insertSqlExcept(target, config.columns(), identityParam);
            }
            CharSetReaderHolder readerHolder = openReader(config);
            try (Reader input = readerHolder.reader;
                 CsvReader csv = new CsvReader(input, config.delimiter(), config.quote(),
                         config.backslashEscape());
                 PreparedStatement insert = connection.prepareStatement(insertSql);
                 PreparedStatement insertWithoutIdentity = insertWithoutIdentitySql == null
                         ? null : connection.prepareStatement(insertWithoutIdentitySql)) {
                if (config.hasHeader()) {
                    // Skip exactly the header row in the file; names/types come from the wizard.
                    csv.nextRow();
                }
                int batch = 0;
                long imported = 0;
                PreparedStatement activeInsert = null;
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
                    Object[] values;
                    if (config.append()) {
                        values = new Object[mappings.size()];
                        for (int param = 0; param < mappings.size(); param++) {
                            TargetMapping mapping = mappings.get(param);
                            CsvColumnConfig column = config.columns().get(mapping.sourceIndex());
                            CsvField field = mapping.sourceIndex() < row.size()
                                    ? row.get(mapping.sourceIndex()) : new CsvField("", false);
                            field = prepareField(field, config.trimColumns());
                            try {
                                values[param] = CsvValueConverter.convertToTarget(field, column,
                                        mapping.target(), config.numberFormat());
                            } catch (IllegalArgumentException e) {
                                throw new CsvImportException("Row " + rowNumber + ", column \""
                                        + mapping.sourceName() + "\" -> \"" + mapping.targetName() + "\": "
                                        + e.getMessage() + " (value: \"" + abbreviate(field.value())
                                        + "\", expected " + mapping.target().displayType() + ")");
                            }
                        }
                    } else {
                        values = new Object[config.columns().size()];
                        for (int col = 0; col < config.columns().size(); col++) {
                            CsvColumnConfig column = config.columns().get(col);
                            CsvField field = col < row.size() ? row.get(col) : new CsvField("", false);
                            field = prepareField(field, config.trimColumns());
                            try {
                                Object value = CsvValueConverter.convert(field, column, config.numberFormat());
                                if (value == null && !column.nullable() && !column.identity()) {
                                    throw new IllegalArgumentException("NULL is not allowed for NOT NULL column "
                                            + column.type().sql());
                                }
                                values[col] = value;
                            } catch (IllegalArgumentException e) {
                                throw new CsvImportException("Row " + rowNumber + ", column \""
                                        + column.name() + "\": " + e.getMessage() + " (value: \""
                                        + abbreviate(field.value()) + "\", expected "
                                        + column.type().sql() + ")");
                            }
                        }
                    }
                    boolean generateIdentity = identityParam >= 0 && values[identityParam] == null;
                    PreparedStatement targetInsert = generateIdentity ? insertWithoutIdentity : insert;
                    if (activeInsert != null && activeInsert != targetInsert && batch > 0) {
                        checkCancelled(cancelled);
                        activeInsert.executeBatch();
                        batch = 0;
                        if (progress != null) {
                            progress.onProgress(imported);
                        }
                    }
                    activeInsert = targetInsert;
                    int parameter = 1;
                    for (int i = 0; i < values.length; i++) {
                        if (generateIdentity && i == identityParam) {
                            continue;
                        }
                        targetInsert.setObject(parameter++, values[i]);
                    }
                    targetInsert.addBatch();
                    batch++;
                    imported++;
                    if (batch >= net.weichware.jtable.grid.GridTuning.CSV_IMPORT_BATCH_SIZE) {
                        checkCancelled(cancelled);
                        activeInsert.executeBatch();
                        batch = 0;
                        if (progress != null) {
                            progress.onProgress(imported);
                        }
                    }
                }
                if (batch > 0) {
                    checkCancelled(cancelled);
                    activeInsert.executeBatch();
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

    /** Applies header/name options to the configured table and column names. */
    static CsvImportConfig normalizeConfig(CsvImportConfig config) {
        String target = config.targetTableName();
        if (!config.append() && config.uppercaseSnake()) {
            target = CsvHeaders.toUpperSnake(target);
        }
        List<CsvColumnConfig> columns = new ArrayList<>(config.columns().size());
        for (CsvColumnConfig column : config.columns()) {
            String name = CsvHeaders.normalizeName(column.name(), config.trimHeader(),
                    config.uppercaseSnake());
            columns.add(name.equals(column.name()) ? column : column.withName(name));
        }
        return new CsvImportConfig(config.file(), config.charset(), config.delimiter(),
                config.quote(), config.backslashEscape(), config.hasHeader(), columns,
                target, config.append(), config.targetColumns(),
                config.trimHeader(), config.trimColumns(), config.uppercaseSnake(),
                config.numberFormat());
    }

    private static CsvField prepareField(CsvField field, boolean trimColumns) {
        if (!trimColumns) {
            return field;
        }
        return new CsvField(field.value().trim(), field.quoted());
    }

    private record CharSetReaderHolder(Reader reader) {
    }

    private static CharSetReaderHolder openReader(CsvImportConfig config) throws IOException {
        return new CharSetReaderHolder(CsvIo.openReader(config.file(), config.charset()));
    }

    static void checkCancelled(BooleanSupplier cancelled) {
        if ((cancelled != null && cancelled.getAsBoolean()) || Thread.currentThread().isInterrupted()) {
            throw new CsvImportCancelledException();
        }
    }

    static void rollbackAndDrop(Connection connection, String target, boolean createdTable,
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

    static String createTableSql(String target, List<CsvColumnConfig> columns) {
        List<String> definitions = new ArrayList<>();
        List<String> primaryKey = new ArrayList<>();
        for (CsvColumnConfig column : columns) {
            StringBuilder definition = new StringBuilder(SqlIdentifiers.quote(column.name()))
                    .append(' ').append(column.type().sql());
            if (column.identity()) {
                definition.append(" GENERATED BY DEFAULT AS IDENTITY");
            }
            if (!column.nullable()) {
                definition.append(" NOT NULL");
            }
            definitions.add(definition.toString());
            if (column.primaryKey()) {
                primaryKey.add(SqlIdentifiers.quote(column.name()));
            }
        }
        if (!primaryKey.isEmpty()) {
            definitions.add("PRIMARY KEY (" + String.join(", ", primaryKey) + ")");
        }
        return "CREATE TABLE " + SqlIdentifiers.qualified("PUBLIC", target) + " ("
                + String.join(", ", definitions) + ")";
    }

    static String insertSql(String target, List<CsvColumnConfig> columns) {
        return insertSqlExcept(target, columns, -1);
    }

    static String insertSqlExcept(String target, List<CsvColumnConfig> columns, int excludedIndex) {
        List<String> names = new ArrayList<>();
        List<String> placeholders = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            if (i == excludedIndex) {
                continue;
            }
            names.add(SqlIdentifiers.quote(columns.get(i).name()));
            placeholders.add("?");
        }
        if (names.isEmpty()) {
            return "INSERT INTO " + SqlIdentifiers.qualified("PUBLIC", target) + " DEFAULT VALUES";
        }
        return "INSERT INTO " + SqlIdentifiers.qualified("PUBLIC", target) + " ("
                + String.join(", ", names) + ") VALUES (" + String.join(", ", placeholders) + ")";
    }

    private static String appendInsertSql(String target, List<TargetMapping> mappings) {
        return appendInsertSqlExcept(target, mappings, -1);
    }

    private static String appendInsertSqlExcept(String target, List<TargetMapping> mappings, int excludedIndex) {
        List<String> names = new ArrayList<>();
        List<String> placeholders = new ArrayList<>();
        for (int i = 0; i < mappings.size(); i++) {
            if (i == excludedIndex) {
                continue;
            }
            names.add(SqlIdentifiers.quote(mappings.get(i).targetName()));
            placeholders.add("?");
        }
        if (names.isEmpty()) {
            return "INSERT INTO " + SqlIdentifiers.qualified("PUBLIC", target) + " DEFAULT VALUES";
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
