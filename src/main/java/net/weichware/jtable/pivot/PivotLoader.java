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
import java.util.List;
import java.util.concurrent.CancellationException;

/** Executes a pivot query and decodes typed group keys and aggregated measure values. */
public final class PivotLoader {

    private PivotLoader() {
    }

    public static PivotDataset load(Workspace workspace, ResolvedSource source, PivotSpec spec,
                                    DisplayFormats formats, QueryCancel cancel) {
        PivotSqlBuilder.BuiltSql built = PivotSqlBuilder.build(source, spec, formats);
        QueryCancel effectiveCancel = cancel == null ? new QueryCancel() : cancel;
        if (effectiveCancel.isCancelled()) {
            throw new CancellationException("Pivot query cancelled");
        }
        int rowFields = spec.rows().size();
        int colFields = spec.columns().size();
        int valueCount = spec.values().size();
        List<ColumnMeta> rowColumns = new ArrayList<>();
        for (PivotSpec.AxisField field : spec.rows()) {
            rowColumns.add(source.meta().column(field.field()));
        }
        List<ColumnMeta> colColumns = new ArrayList<>();
        for (PivotSpec.AxisField field : spec.columns()) {
            colColumns.add(source.meta().column(field.field()));
        }
        PivotDataset dataset = new PivotDataset(rowFields, colFields, valueCount);
        try {
            workspace.withConnection(connection -> {
                if (effectiveCancel.isCancelled()) {
                    throw new CancellationException("Pivot query cancelled");
                }
                try (PreparedStatement ps = connection.prepareStatement(built.sql())) {
                    bind(ps, built.params());
                    Object result = effectiveCancel.run(ps, () -> {
                        try (ResultSet rs = ps.executeQuery()) {
                            int rowIndex = 1;
                            int colBase = 1 + rowFields;
                            int rdIndex = colBase + colFields;
                            int cdIndex = rdIndex + 1;
                            int measureBase = cdIndex + 1;
                            while (rs.next()) {
                                if (effectiveCancel.isCancelled()) {
                                    throw new CancellationException("Pivot query cancelled");
                                }
                                int rd = rs.getInt(rdIndex);
                                int cd = rs.getInt(cdIndex);
                                List<String> rowKeys = new ArrayList<>(rowFields);
                                List<Object> rowValues = new ArrayList<>(rowFields);
                                for (int i = 0; i < rowFields; i++) {
                                    Object value = i < rd ? readValue(rs, rowIndex + i, rowColumns.get(i)) : null;
                                    String canonical = TypeConverter.canonicalKey(value);
                                    rowKeys.add(canonical);
                                    rowValues.add(value);
                                    if (i < rd) {
                                        dataset.putMember(rowColumns.get(i).name(), canonical, value);
                                    }
                                }
                                List<String> colKeys = new ArrayList<>(colFields);
                                List<Object> colValues = new ArrayList<>(colFields);
                                for (int i = 0; i < colFields; i++) {
                                    Object value = i < cd ? readValue(rs, colBase + i, colColumns.get(i)) : null;
                                    String canonical = TypeConverter.canonicalKey(value);
                                    colKeys.add(canonical);
                                    colValues.add(value);
                                    if (i < cd) {
                                        dataset.putMember(colColumns.get(i).name(), canonical, value);
                                    }
                                }
                                Object[] measures = new Object[valueCount];
                                for (int v = 0; v < valueCount; v++) {
                                    measures[v] = TypeConverter.normalize(rs.getObject(measureBase + v));
                                }
                                dataset.put(new PivotDataset.GroupKey(rd,
                                        rowKeys.subList(0, rd), cd, colKeys.subList(0, cd)), measures);
                            }
                        }
                        return null;
                    });
                    if (result == null && effectiveCancel.isCancelled()) {
                        throw new CancellationException("Pivot query cancelled");
                    }
                } catch (SQLException e) {
                    if (effectiveCancel.isCancelled()) {
                        throw new CancellationException("Pivot query cancelled");
                    }
                    throw new StorageException("Pivot query failed: " + e.getMessage(), e);
                }
                return null;
            });
        } catch (CancellationException e) {
            throw e;
        } catch (RuntimeException e) {
            if (effectiveCancel.isCancelled()) {
                throw new CancellationException("Pivot query cancelled");
            }
            throw e;
        }
        return dataset;
    }

    private static void bind(PreparedStatement ps, List<Object> params) throws SQLException {
        for (int i = 0; i < params.size(); i++) {
            ps.setObject(i + 1, params.get(i));
        }
    }

    private static Object readValue(ResultSet rs, int index, ColumnMeta column) throws SQLException {
        Object raw = rs.getObject(index);
        if (raw instanceof Clob clob) {
            long length = clob.length();
            raw = length == 0 ? "" : clob.getSubString(1, (int) Math.min(Integer.MAX_VALUE, length));
        } else if (raw instanceof Blob blob) {
            long length = blob.length();
            raw = length == 0 ? new byte[0] : blob.getBytes(1, (int) Math.min(Integer.MAX_VALUE, length));
        }
        return TypeConverter.normalize(raw);
    }
}
