package net.weichware.jtable.grid;

import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TypeConverter;

import java.util.ArrayList;
import java.util.List;

/**
 * Identity of a row in the current workspace generation: primary-key column values, or
 * H2 {@code _ROWID_} for tables without a primary key. Rowids are invalidated by Save,
 * reopen or DDL and must not be carried across generations.
 */
public record RowIdentity(List<String> keyColumns, List<Object> keyValues) {

    public static final String ROWID_COLUMN = "_ROWID_";

    public RowIdentity {
        keyColumns = List.copyOf(keyColumns);
        keyValues = List.copyOf(keyValues);
    }

    /** Builds an identity from a selected grid row (visible columns plus trailing rowid). */
    public static RowIdentity fromRow(TableMeta meta, Object[] row) {
        List<String> names = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        if (meta.hasPrimaryKey()) {
            for (ColumnMeta pk : meta.primaryKeyColumns()) {
                int index = meta.columnIndex(pk.name());
                names.add(pk.name());
                values.add(row[index]);
            }
        } else {
            if (row.length <= meta.columns().size()) {
                throw new IllegalArgumentException("Row is missing hidden _ROWID_ identity value");
            }
            names.add(ROWID_COLUMN);
            values.add(row[meta.columns().size()]);
        }
        return new RowIdentity(names, values);
    }

    /** Stable key used for pending edit maps (row identity + column). */
    public String stableKey() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < keyColumns.size(); i++) {
            if (i > 0) {
                sb.append('\u001f');
            }
            sb.append(keyColumns.get(i)).append('=').append(TypeConverter.canonicalKey(keyValues.get(i)));
        }
        return sb.toString();
    }
}
