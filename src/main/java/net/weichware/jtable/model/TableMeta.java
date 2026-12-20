package net.weichware.jtable.model;

import java.util.ArrayList;
import java.util.List;

/** Physical table metadata in ordinal column order. */
public final class TableMeta {

    private final TableRef ref;
    private final List<ColumnMeta> columns;
    private final List<ColumnMeta> primaryKeyColumns;

    public TableMeta(TableRef ref, List<ColumnMeta> columns) {
        this.ref = ref;
        this.columns = List.copyOf(columns);
        List<ColumnMeta> pk = new ArrayList<>();
        for (ColumnMeta column : this.columns) {
            if (column.primaryKey()) {
                pk.add(column);
            }
        }
        pk.sort((a, b) -> Integer.compare(a.pkPosition(), b.pkPosition()));
        this.primaryKeyColumns = List.copyOf(pk);
    }

    public TableRef ref() {
        return ref;
    }

    public List<ColumnMeta> columns() {
        return columns;
    }

    public List<ColumnMeta> primaryKeyColumns() {
        return primaryKeyColumns;
    }

    public boolean hasPrimaryKey() {
        return !primaryKeyColumns.isEmpty();
    }

    /** True when row identity is H2 {@code _ROWID_} instead of primary-key columns. */
    public boolean usesRowId() {
        return primaryKeyColumns.isEmpty();
    }

    public ColumnMeta column(String name) {
        for (ColumnMeta column : columns) {
            if (column.name().equals(name)) {
                return column;
            }
        }
        return null;
    }

    public int columnIndex(String name) {
        for (int i = 0; i < columns.size(); i++) {
            if (columns.get(i).name().equals(name)) {
                return i;
            }
        }
        return -1;
    }

    public ColumnMeta identityColumn() {
        for (ColumnMeta column : columns) {
            if (column.identity()) {
                return column;
            }
        }
        return null;
    }
}
