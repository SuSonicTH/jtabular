package net.weichware.jtable.ui;

import net.weichware.jtable.io.CsvColumnConfig;
import net.weichware.jtable.io.CsvTypeSpec;

import javax.swing.table.AbstractTableModel;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Shared editable column configuration model for CSV and structured (JSON/NDJSON/XLSX)
 * imports: names, types, nullability, primary key, identity, date/time patterns and optional
 * append target mapping.
 */
public final class ImportColumnTableModel extends AbstractTableModel {

    private static final String[] NAMES = {"Name", "Type", "Nullable", "Primary key", "Identity",
            "Format pattern (DATE/TIME/TIMESTAMP)", "Target column (append)"};

    private final List<CsvColumnConfig> columns = new ArrayList<>();
    private final List<String> targetNames = new ArrayList<>();
    private final List<String> availableTargets = new ArrayList<>();
    private final Map<Integer, String> invalidTypes = new LinkedHashMap<>();
    private boolean appendMode;
    private Consumer<String> hintHandler = message -> {
    };
    private Runnable structureChanged = () -> {
    };
    private Runnable valuesChanged = () -> {
    };

    public void setHintHandler(Consumer<String> hintHandler) {
        this.hintHandler = hintHandler == null ? message -> {
        } : hintHandler;
    }

    public void setPreviewCallbacks(Runnable structureChanged, Runnable valuesChanged) {
        this.structureChanged = structureChanged == null ? () -> {
        } : structureChanged;
        this.valuesChanged = valuesChanged == null ? () -> {
        } : valuesChanged;
    }

    public void setColumns(List<CsvColumnConfig> newColumns) {
        columns.clear();
        columns.addAll(newColumns == null ? List.of() : newColumns);
        targetNames.clear();
        for (int i = 0; i < columns.size(); i++) {
            targetNames.add("");
        }
        invalidTypes.clear();
        autoMapTargets();
        fireTableDataChanged();
    }

    public List<CsvColumnConfig> columns() {
        return List.copyOf(columns);
    }

    public void setAppendMode(boolean append) {
        appendMode = append;
        fireTableStructureChanged();
    }

    public boolean isAppendMode() {
        return appendMode;
    }

    public void setTargetColumns(List<String> targetColumns) {
        availableTargets.clear();
        if (targetColumns != null) {
            availableTargets.addAll(targetColumns);
        }
        if (appendMode && !columns.isEmpty()) {
            autoMapTargets();
        }
        fireTableDataChanged();
    }

    public List<String> targetColumns() {
        List<String> result = new ArrayList<>(columns.size());
        for (int i = 0; i < columns.size(); i++) {
            result.add(i < targetNames.size() ? targetNames.get(i) : "");
        }
        return result;
    }

    public void setTargetMappings(List<String> mappings) {
        if (mappings == null || mappings.size() != columns.size()) {
            return;
        }
        targetNames.clear();
        for (String mapping : mappings) {
            String normalized = mapping == null ? "" : mapping.trim();
            targetNames.add("(skip)".equals(normalized) ? "" : normalized);
        }
        fireTableDataChanged();
    }

    public List<String> validationErrors() {
        List<String> errors = new ArrayList<>();
        for (Map.Entry<Integer, String> entry : invalidTypes.entrySet()) {
            int row = entry.getKey();
            String name = row < columns.size() ? columns.get(row).name() : "column " + (row + 1);
            errors.add("Column \"" + name + "\": invalid type \"" + entry.getValue() + "\"");
        }
        return errors;
    }

    private void autoMapTargets() {
        if (!appendMode) {
            return;
        }
        while (targetNames.size() < columns.size()) {
            targetNames.add("");
        }
        for (int i = 0; i < columns.size(); i++) {
            String sourceName = columns.get(i).name();
            String matched = "";
            for (String target : availableTargets) {
                if (target.equalsIgnoreCase(sourceName)) {
                    matched = target;
                    break;
                }
            }
            targetNames.set(i, matched);
        }
    }

    @Override
    public int getRowCount() {
        return columns.size();
    }

    @Override
    public int getColumnCount() {
        return appendMode ? NAMES.length : NAMES.length - 1;
    }

    @Override
    public String getColumnName(int column) {
        return NAMES[column];
    }

    @Override
    public Class<?> getColumnClass(int columnIndex) {
        return switch (columnIndex) {
            case 2, 3, 4 -> Boolean.class;
            default -> String.class;
        };
    }

    @Override
    public boolean isCellEditable(int rowIndex, int columnIndex) {
        return switch (columnIndex) {
            case 2, 3, 4 -> !appendMode;
            case 6 -> appendMode;
            default -> true;
        };
    }

    @Override
    public Object getValueAt(int rowIndex, int columnIndex) {
        CsvColumnConfig column = columns.get(rowIndex);
        return switch (columnIndex) {
            case 0 -> column.name();
            case 1 -> invalidTypes.containsKey(rowIndex)
                    ? invalidTypes.get(rowIndex) : column.type().sql();
            case 2 -> column.nullable();
            case 3 -> column.primaryKey();
            case 4 -> column.identity();
            case 5 -> column.formatPattern();
            default -> {
                String target = rowIndex < targetNames.size() ? targetNames.get(rowIndex) : "";
                yield target.isBlank() ? "(skip)" : target;
            }
        };
    }

    @Override
    public void setValueAt(Object aValue, int rowIndex, int columnIndex) {
        if (rowIndex < 0 || rowIndex >= columns.size()) {
            return;
        }
        CsvColumnConfig column = columns.get(rowIndex);
        String value = aValue == null ? "" : aValue.toString();
        switch (columnIndex) {
            case 0 -> {
                columns.set(rowIndex, column.withName(value.trim()));
                fireTableRowsUpdated(rowIndex, rowIndex);
                structureChanged.run();
            }
            case 1 -> {
                try {
                    CsvTypeSpec parsed = CsvTypeSpec.parse(value);
                    columns.set(rowIndex, column.withType(parsed));
                    invalidTypes.remove(rowIndex);
                    hintHandler.accept(" ");
                    fireTableRowsUpdated(rowIndex, rowIndex);
                    valuesChanged.run();
                } catch (IllegalArgumentException e) {
                    invalidTypes.put(rowIndex, value);
                    hintHandler.accept("Invalid type for column \"" + column.name()
                            + "\": " + e.getMessage());
                    fireTableRowsUpdated(rowIndex, rowIndex);
                }
            }
            case 2 -> {
                columns.set(rowIndex, column.withNullable(Boolean.TRUE.equals(aValue)));
                if (column.primaryKey() || column.identity()) {
                    hintHandler.accept("Primary key and identity columns are always NOT NULL");
                }
                fireTableRowsUpdated(rowIndex, rowIndex);
            }
            case 3 -> {
                columns.set(rowIndex, column.withPrimaryKey(Boolean.TRUE.equals(aValue)));
                fireTableRowsUpdated(rowIndex, rowIndex);
            }
            case 4 -> {
                boolean identity = Boolean.TRUE.equals(aValue);
                if (identity && !CsvColumnConfig.supportsIdentity(column.type())) {
                    hintHandler.accept("Identity requires SMALLINT, INTEGER or BIGINT");
                } else {
                    columns.set(rowIndex, column.withIdentity(identity));
                }
                fireTableRowsUpdated(rowIndex, rowIndex);
            }
            case 5 -> {
                columns.set(rowIndex, column.withFormatPattern(value));
                fireTableRowsUpdated(rowIndex, rowIndex);
                valuesChanged.run();
            }
            default -> {
                while (targetNames.size() < columns.size()) {
                    targetNames.add("");
                }
                String mapped = "(skip)".equals(value.trim()) ? "" : value.trim();
                targetNames.set(rowIndex, mapped);
                fireTableRowsUpdated(rowIndex, rowIndex);
            }
        }
    }
}
