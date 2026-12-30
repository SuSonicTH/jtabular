package net.weichware.jtable.io;

import net.weichware.jtable.grid.GridTuning;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.SchemaIntrospector;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.SqlIdentifiers;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Streaming fixed-width import sharing CSV conversion/DDL rules. New-table mode creates columns
 * from the specification; existing-table mode maps specification columns onto destination columns
 * without creating any destination columns. Any error or cancellation rolls back and removes a
 * newly created table.
 */
public final class FixedWidthImportService {

    private record Mapping(int sourceIndex, String sourceName, ColumnMeta target) {
    }

    private FixedWidthImportService() {
    }

    public static void validateConfig(Workspace workspace, FixedWidthImportConfig config) {
        if (config == null) {
            throw new CsvImportException("No import configuration");
        }
        if (config.spec() == null) {
            throw new CsvImportException("Fixed-width specification is required");
        }
        Path file = config.file();
        if (file == null || !Files.isRegularFile(file) || !Files.isReadable(file)) {
            throw new CsvImportException("Import file is missing or not readable: " + file);
        }
        try {
            new FixedWidthLayout(config.spec());
            CsvTableNames.validate(config.targetTableName());
        } catch (IllegalArgumentException e) {
            throw new CsvImportException(e.getMessage());
        }
        CsvImportService.validateColumns(csvColumns(config.spec()), false);
        if (workspace != null) {
            try {
                workspace.withConnection(connection -> {
                    validateTarget(connection, config);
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

    private static void validateTarget(Connection connection, FixedWidthImportConfig config) throws SQLException {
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

    private static List<Mapping> resolveMappings(FixedWidthImportConfig config, TableMeta targetMeta) {
        List<String> mapping = config.targetColumns();
        int sourceCount = config.spec().columns().size();
        if (!mapping.isEmpty() && mapping.size() != sourceCount) {
            throw new CsvImportException("Column mapping must match the number of specification columns ("
                    + sourceCount + ")");
        }
        List<Mapping> result = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (int i = 0; i < sourceCount; i++) {
            FixedWidthColumn source = config.spec().columns().get(i);
            String targetName = mapping.isEmpty() ? source.name() : mapping.get(i).trim();
            if (targetName.isBlank()) {
                continue;
            }
            ColumnMeta target = targetMeta.column(targetName);
            if (target == null) {
                for (ColumnMeta column : targetMeta.columns()) {
                    if (column.name().equalsIgnoreCase(targetName)) {
                        target = column;
                        break;
                    }
                }
            }
            if (target == null) {
                throw new CsvImportException("Column \"" + source.name()
                        + "\" maps to unknown target column \"" + targetName + "\" in table \""
                        + targetMeta.ref().name() + "\"");
            }
            if (!used.add(CsvHeaders.identifierKey(target.name()))) {
                throw new CsvImportException("Target column \"" + target.name() + "\" is mapped more than once");
            }
            result.add(new Mapping(i, source.name(), target));
        }
        if (result.isEmpty()) {
            throw new CsvImportException("At least one specification column must map to a target column");
        }
        return result;
    }

    public static CsvImportService.ImportResult importFixedWidth(Workspace workspace, FixedWidthImportConfig config,
                                                                 CsvImportService.ProgressListener progress,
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
            result = workspace.withConnection(connection -> importWithConnection(connection, config, progress,
                    cancelled));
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
                                                                      FixedWidthImportConfig config,
                                                                      CsvImportService.ProgressListener progress,
                                                                      BooleanSupplier cancelled)
            throws SQLException {
        String target = config.targetTableName().trim();
        List<CsvColumnConfig> newColumns = csvColumns(config.spec());
        List<Mapping> mappings = List.of();
        if (config.append()) {
            if (!SchemaIntrospector.tableExists(connection, "PUBLIC", target)) {
                throw new CsvImportException("Target table \"" + target + "\" does not exist in PUBLIC");
            }
            TableMeta targetMeta = SchemaIntrospector.loadTable(connection, new TableRef("PUBLIC", target));
            mappings = resolveMappings(config, targetMeta);
        } else if (SchemaIntrospector.tableExists(connection, "PUBLIC", target)) {
            throw new CsvImportException("A table named \"" + target + "\" already exists in PUBLIC");
        }

        List<FormatCandidate> formatCandidates = formatCandidates(config, newColumns, mappings);
        boolean createdTable = false;
        long rowNumber = 0;
        boolean autoCommit = connection.getAutoCommit();
        try {
            connection.setAutoCommit(false);
            if (!config.append()) {
                try (Statement statement = connection.createStatement()) {
                    statement.executeUpdate(CsvImportService.createTableSql(target, newColumns));
                }
                createdTable = true;
            }
            String insertSql = config.append() ? appendInsertSql(target, mappings)
                    : CsvImportService.insertSql(target, newColumns);
            Path file = config.file();
            try (InputStream input = Files.newInputStream(file);
                 FixedWidthRecordReader reader = new FixedWidthRecordReader(input, config.spec());
                 PreparedStatement insert = connection.prepareStatement(insertSql)) {
                int batch = 0;
                long imported = 0;
                while (true) {
                    CsvImportService.checkCancelled(cancelled);
                    FixedWidthRecord record;
                    try {
                        record = reader.nextRecord();
                    } catch (FixedWidthException e) {
                        throw new CsvImportException(e.getMessage(), e);
                    }
                    if (record == null) {
                        break;
                    }
                    rowNumber = record.number();
                    CsvImportService.checkCancelled(cancelled);
                    for (FormatCandidate candidate : formatCandidates) {
                        candidate.observe(record.fields().get(candidate.sourceIndex));
                    }
                    Object[] values;
                    if (config.append()) {
                        values = new Object[mappings.size()];
                        for (int param = 0; param < mappings.size(); param++) {
                            Mapping mapping = mappings.get(param);
                            FixedWidthColumn source = config.spec().columns().get(mapping.sourceIndex());
                            FixedWidthField field = record.fields().get(mapping.sourceIndex());
                            try {
                                values[param] = convertToTarget(field, source, config.spec(), mapping.target());
                            } catch (IllegalArgumentException e) {
                                throw new CsvImportException("Row " + rowNumber + ", column \""
                                        + mapping.sourceName() + "\" -> \"" + mapping.target().name() + "\": "
                                        + e.getMessage());
                            }
                        }
                    } else {
                        values = new Object[newColumns.size()];
                        for (int col = 0; col < newColumns.size(); col++) {
                            FixedWidthColumn column = config.spec().columns().get(col);
                            FixedWidthField field = record.fields().get(col);
                            try {
                                values[col] = convertNew(field, column, config.spec());
                            } catch (IllegalArgumentException e) {
                                throw new CsvImportException("Row " + rowNumber + ", column \""
                                        + column.name() + "\": " + e.getMessage());
                            }
                        }
                    }
                    int parameter = 1;
                    for (Object value : values) {
                        insert.setObject(parameter++, value);
                    }
                    insert.addBatch();
                    batch++;
                    imported++;
                    if (batch >= GridTuning.CSV_IMPORT_BATCH_SIZE) {
                        CsvImportService.checkCancelled(cancelled);
                        insert.executeBatch();
                        batch = 0;
                        if (progress != null) {
                            progress.onProgress(imported);
                        }
                    }
                }
                if (batch > 0) {
                    CsvImportService.checkCancelled(cancelled);
                    insert.executeBatch();
                }
                CsvImportService.checkCancelled(cancelled);
                Map<String, String> numericPatterns = new LinkedHashMap<>();
                for (FormatCandidate candidate : formatCandidates) {
                    if (candidate.pattern() != null) {
                        numericPatterns.put(candidate.columnName, candidate.pattern());
                    }
                }
                FixedWidthFormatHints.save(connection, "PUBLIC", target, numericPatterns);
                connection.commit();
                if (progress != null) {
                    progress.onProgress(imported);
                }
                return new CsvImportService.ImportResult(target, imported);
            }
        } catch (IOException e) {
            CsvImportService.rollbackAndDrop(connection, target, createdTable, e);
            throw new CsvImportException("Import failed at row " + Math.max(1, rowNumber) + ": "
                    + e.getMessage(), e);
        } catch (CsvImportException e) {
            CsvImportService.rollbackAndDrop(connection, target, createdTable, e);
            throw e;
        } catch (SQLException | RuntimeException e) {
            CsvImportService.rollbackAndDrop(connection, target, createdTable, e);
            throw new CsvImportException("Import failed at row " + Math.max(1, rowNumber) + ": "
                    + messageOf(e), e);
        } finally {
            try {
                connection.setAutoCommit(autoCommit);
            } catch (SQLException ignored) {
                // Connection is closing/returned to the pool.
            }
        }
    }

    private static List<FormatCandidate> formatCandidates(FixedWidthImportConfig config,
                                                          List<CsvColumnConfig> newColumns,
                                                          List<Mapping> mappings) {
        List<FormatCandidate> result = new ArrayList<>();
        if (config.append()) {
            for (Mapping mapping : mappings) {
                FixedWidthColumn source = config.spec().columns().get(mapping.sourceIndex());
                addFormatCandidate(result, source, mapping.sourceIndex(), mapping.target().name());
            }
        } else {
            List<FixedWidthColumn> sourceColumns = config.spec().columns();
            for (int i = 0; i < sourceColumns.size(); i++) {
                addFormatCandidate(result, sourceColumns.get(i), i, newColumns.get(i).name());
            }
        }
        return result;
    }

    private static void addFormatCandidate(List<FormatCandidate> candidates, FixedWidthColumn source,
                                           int sourceIndex, String targetColumn) {
        if (source.formatPattern().isBlank() && isInteger(source.type())) {
            candidates.add(new FormatCandidate(sourceIndex, targetColumn, source.width()));
        }
    }

    private static boolean isInteger(CsvTypeSpec type) {
        CsvTypeSpec.Base base = type.base();
        return base == CsvTypeSpec.Base.INTEGER || base == CsvTypeSpec.Base.BIGINT
                || base == CsvTypeSpec.Base.SMALLINT;
    }

    private static final class FormatCandidate {
        private final int sourceIndex;
        private final String columnName;
        private final int width;
        private boolean valid = true;
        private boolean leadingZero;

        private FormatCandidate(int sourceIndex, String columnName, int width) {
            this.sourceIndex = sourceIndex;
            this.columnName = columnName;
            this.width = width;
        }

        private void observe(FixedWidthField field) {
            if (!valid || field.empty()) {
                return;
            }
            String text = field.text();
            if (text == null || text.length() != width) {
                valid = false;
                return;
            }
            for (int i = 0; i < text.length(); i++) {
                if (!Character.isDigit(text.charAt(i))) {
                    valid = false;
                    return;
                }
            }
            if (text.charAt(0) == '0') {
                leadingZero = true;
            }
        }

        private String pattern() {
            return valid && leadingZero ? "0".repeat(width) : null;
        }
    }

    private static Object convertNew(FixedWidthField field, FixedWidthColumn column, FixedWidthSpec spec) {
        if (column.binary()) {
            if (field.empty()) {
                return column.emptyAsNull() ? null : new byte[0];
            }
            return field.content();
        }
        CsvField csvField = csvField(field, column);
        return CsvValueConverter.convert(csvField, column.asCsvColumn(), CsvNumberFormat.defaults());
    }

    private static Object convertToTarget(FixedWidthField field, FixedWidthColumn source, FixedWidthSpec spec,
                                          ColumnMeta target) {
        boolean targetBinary = target.category() == DataCategory.BINARY
                || (target.category() == DataCategory.LOB && target.isBlob());
        if (targetBinary) {
            if (!source.binary()) {
                throw new IllegalArgumentException("Text fixed-width column cannot be mapped to binary target column "
                        + target.displayType());
            }
            if (field.empty()) {
                return source.emptyAsNull() ? null : new byte[0];
            }
            return field.content();
        }
        if (source.binary() && !field.empty()) {
            throw new IllegalArgumentException("BLOB fixed-width field cannot be mapped to non-binary target column "
                    + target.displayType());
        }
        if (field.empty()) {
            boolean textual = target.category() == DataCategory.TEXT
                    || (target.category() == DataCategory.LOB && !target.isBlob());
            if (source.emptyAsNull()) {
                return null;
            }
            return textual ? "" : null;
        }
        CsvField csvField = new CsvField(field.text(), false);
        return CsvValueConverter.convertToTarget(csvField, source.asCsvColumn(), target,
                CsvNumberFormat.defaults());
    }

    private static CsvField csvField(FixedWidthField field, FixedWidthColumn column) {
        if (field.empty()) {
            // Quoted empty maps to "" for text types and NULL for non-text types in the shared converter.
            return new CsvField("", !column.emptyAsNull());
        }
        return new CsvField(field.text(), false);
    }

    private static List<CsvColumnConfig> csvColumns(FixedWidthSpec spec) {
        List<CsvColumnConfig> result = new ArrayList<>(spec.columns().size());
        for (FixedWidthColumn column : spec.columns()) {
            result.add(column.asCsvColumn());
        }
        return result;
    }

    private static String appendInsertSql(String target, List<Mapping> mappings) {
        List<String> names = new ArrayList<>();
        List<String> placeholders = new ArrayList<>();
        for (Mapping mapping : mappings) {
            names.add(SqlIdentifiers.quote(mapping.target().name()));
            placeholders.add("?");
        }
        if (names.isEmpty()) {
            return "INSERT INTO " + SqlIdentifiers.qualified("PUBLIC", target) + " DEFAULT VALUES";
        }
        return "INSERT INTO " + SqlIdentifiers.qualified("PUBLIC", target) + " ("
                + String.join(", ", names) + ") VALUES (" + String.join(", ", placeholders) + ")";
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
