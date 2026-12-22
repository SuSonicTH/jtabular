package net.weichware.jtable.pivot;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.grid.QueryCancel;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TypeConverter;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.sql.Blob;
import java.sql.Clob;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

/** Typed pivot aggregation results from all depth-tagged branches. */
public final class PivotDataset {

    public record FieldKey(String field, String canonicalKey) {
    }

    public record GroupKey(int rowDepth, List<String> rowKeys, int colDepth, List<String> colKeys) {
        public GroupKey {
            rowKeys = immutableNullable(rowKeys);
            colKeys = immutableNullable(colKeys);
        }

        public boolean isLeaf(int rowCount, int colCount) {
            return rowDepth == rowCount && colDepth == colCount;
        }
    }

    private final Map<GroupKey, Object[]> cells = new LinkedHashMap<>();
    private final Map<FieldKey, Object> members = new HashMap<>();
    private final int rowCount;
    private final int colCount;
    private final int valueCount;

    public PivotDataset(int rowCount, int colCount, int valueCount) {
        this.rowCount = rowCount;
        this.colCount = colCount;
        this.valueCount = valueCount;
    }

    void put(GroupKey key, Object[] values) {
        cells.put(key, values);
    }

    void putMember(String field, String canonicalKey, Object value) {
        members.put(new FieldKey(field, canonicalKey), value);
    }

    public Object member(String field, String canonicalKey) {
        return members.get(new FieldKey(field, canonicalKey));
    }

    public boolean hasMember(String field, String canonicalKey) {
        return members.containsKey(new FieldKey(field, canonicalKey));
    }

    public Object[] measures(GroupKey key) {
        return cells.get(key);
    }

    public Object[] measures(int rowDepth, List<String> rowKeys, int colDepth, List<String> colKeys) {
        return cells.get(new GroupKey(rowDepth, rowKeys, colDepth, colKeys));
    }

    public Map<GroupKey, Object[]> cells() {
        return Collections.unmodifiableMap(cells);
    }

    public boolean isEmpty() {
        return cells.isEmpty();
    }

    public boolean hasLeafCells() {
        for (GroupKey key : cells.keySet()) {
            if (key.rowDepth == rowCount && key.colDepth == colCount) {
                return true;
            }
        }
        return false;
    }

    public int rowCount() {
        return rowCount;
    }

    public int colCount() {
        return colCount;
    }

    public int valueCount() {
        return valueCount;
    }

    private static <T> List<T> immutableNullable(List<T> source) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        return Collections.unmodifiableList(new ArrayList<>(source));
    }
}
