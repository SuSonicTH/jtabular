package net.weichware.jtable.pivot;

import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TableMeta;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Flattened read-only pivot grid layout plus typed scope metadata for drill-down. */
public final class PivotResult {

    public enum RowKind {
        LEAF,
        SUBTOTAL,
        GRAND,
        COLLAPSED
    }

    public enum ColumnKind {
        ROW_LABEL,
        MEASURE
    }

    public record Column(
            String key,
            String title,
            List<String> headerLabels,
            ColumnKind kind,
            int measureIndex,
            PivotSpec.Value value,
            ColumnMeta meta,
            String numberFormat,
            PivotScope colScope) {

        public Column {
            key = key == null ? "" : key;
            title = title == null ? "" : title;
            headerLabels = headerLabels == null ? List.of()
                    : Collections.unmodifiableList(new ArrayList<>(headerLabels));
            colScope = colScope == null ? PivotScope.root() : colScope;
        }

        public boolean isMeasure() {
            return kind == ColumnKind.MEASURE;
        }
    }

    public record Row(
            RowKind kind,
            PivotScope rowScope,
            List<String> labelTexts,
            String toggleKey,
            boolean collapsed,
            int depth) {

        public Row {
            labelTexts = labelTexts == null ? List.of()
                    : Collections.unmodifiableList(new ArrayList<>(labelTexts));
            rowScope = rowScope == null ? PivotScope.root() : rowScope;
        }

        public boolean hasToggle() {
            return toggleKey != null && !toggleKey.isEmpty();
        }
    }

    public record ColumnGroup(
            int depth,
            List<String> keys,
            int startColumn,
            int endColumn,
            String toggleKey,
            boolean collapsed) {
        public ColumnGroup {
            keys = keys == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(keys));
        }
    }

    private final List<Column> columns;
    private final int headerRows;
    private final List<Row> rows;
    private final Object[][] cells;
    private final List<ColumnGroup> columnGroups;
    private final List<String> rowFieldNames;
    private final PivotSpec spec;
    private final TableMeta sourceMeta;
    private final boolean compact;
    private final int rowLabelColumns;

    public PivotResult(List<Column> columns, int headerRows, List<Row> rows, Object[][] cells,
                       List<ColumnGroup> columnGroups, List<String> rowFieldNames, PivotSpec spec,
                       TableMeta sourceMeta, boolean compact, int rowLabelColumns) {
        this.columns = Collections.unmodifiableList(new ArrayList<>(columns));
        this.headerRows = headerRows;
        this.rows = Collections.unmodifiableList(new ArrayList<>(rows));
        this.cells = cells;
        this.columnGroups = Collections.unmodifiableList(new ArrayList<>(columnGroups));
        this.rowFieldNames = Collections.unmodifiableList(new ArrayList<>(rowFieldNames));
        this.spec = spec;
        this.sourceMeta = sourceMeta;
        this.compact = compact;
        this.rowLabelColumns = rowLabelColumns;
    }

    public static PivotResult empty(TableMeta sourceMeta, PivotSpec spec) {
        return new PivotResult(List.of(), 1, List.of(), new Object[0][0], List.of(), spec == null
                ? List.of() : spec.rows().stream().map(PivotSpec.AxisField::field).toList(),
                spec, sourceMeta, spec != null && spec.layout() == PivotSpec.Layout.COMPACT, 0);
    }

    public List<Column> columns() {
        return columns;
    }

    public int headerRows() {
        return headerRows;
    }

    public List<Row> rows() {
        return rows;
    }

    public Object[][] cells() {
        return cells;
    }

    public List<ColumnGroup> columnGroups() {
        return columnGroups;
    }

    public List<String> rowFieldNames() {
        return rowFieldNames;
    }

    public PivotSpec spec() {
        return spec;
    }

    public TableMeta sourceMeta() {
        return sourceMeta;
    }

    public boolean compact() {
        return compact;
    }

    public int rowLabelColumns() {
        return rowLabelColumns;
    }

    public boolean isEmpty() {
        return rows.isEmpty() || columns.isEmpty();
    }

    public List<Column> measureColumns() {
        List<Column> result = new ArrayList<>();
        for (Column column : columns) {
            if (column.isMeasure()) {
                result.add(column);
            }
        }
        return result;
    }

    /** Stable column keys in display order, used for display metadata reconciliation. */
    public List<String> columnKeys() {
        List<String> keys = new ArrayList<>(columns.size());
        for (Column column : columns) {
            keys.add(column.key());
        }
        return keys;
    }

    public Column column(int index) {
        return index >= 0 && index < columns.size() ? columns.get(index) : null;
    }

    public Row row(int index) {
        return index >= 0 && index < rows.size() ? rows.get(index) : null;
    }

    public Object cell(int rowIndex, int colIndex) {
        if (cells == null || rowIndex < 0 || rowIndex >= cells.length) {
            return null;
        }
        Object[] row = cells[rowIndex];
        return colIndex >= 0 && colIndex < row.length ? row[colIndex] : null;
    }

    public ColumnGroup columnGroupAt(int headerLevel, int columnIndex) {
        ColumnGroup match = null;
        for (ColumnGroup group : columnGroups) {
            if (group.depth() - 1 == headerLevel && columnIndex >= group.startColumn()
                    && columnIndex <= group.endColumn()) {
                if (match == null || group.depth() > match.depth()) {
                    match = group;
                }
            }
        }
        return match;
    }
}
