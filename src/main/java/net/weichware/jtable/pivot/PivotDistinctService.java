package net.weichware.jtable.pivot;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.grid.GridTuning;
import net.weichware.jtable.grid.SqlQueryBuilder;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TypeConverter;
import net.weichware.jtable.storage.SqlIdentifiers;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Distinct filter values and NULL availability for a pivot source field. */
public final class PivotDistinctService {

    public record ValueItem(String key, Object value, String displayText) {
    }

    public record Result(List<ValueItem> values, boolean truncated, boolean hasNull, boolean listable) {
        public Result {
            values = List.copyOf(values);
        }
    }

    private PivotDistinctService() {
    }

    public static Result fetch(Workspace workspace, ResolvedSource source, PivotSpec spec, String field,
                               DisplayFormats formats, String search) {
        TableMeta meta = source.meta();
        ColumnMeta column = meta.column(field);
        if (column == null) {
            throw new IllegalArgumentException("Unknown pivot source field \"" + field + "\"");
        }
        Map<String, PivotSpec.FieldFilter> otherFilters = new LinkedHashMap<>(spec.fieldFilters());
        otherFilters.remove(field);
        PivotSpec filterSpec = spec.withFieldFilters(otherFilters);
        DisplayFormats effectiveFormats = formats == null ? DisplayFormats.defaults() : formats;
        return workspace.withConnection(connection -> {
            List<Object> params = new ArrayList<>();
            String where = PivotSqlBuilder.whereClause(filterSpec, meta, effectiveFormats, params);
            boolean hasNull = queryHasNull(connection, source, column, where, params);
            if (!column.isListable()) {
                return new Result(List.of(), false, hasNull, false);
            }
            int limit = GridTuning.FILTER_VALUE_DISPLAY_LIMIT;
            String sourceExpr = PivotSqlBuilder.sourceTableExpression(source);
            String colRef = "s." + SqlIdentifiers.quote(column.name());
            StringBuilder sql = new StringBuilder("SELECT DISTINCT ").append(colRef)
                    .append(" FROM ").append(sourceExpr).append(" s");
            List<Object> queryParams = new ArrayList<>(params);
            String extra = where;
            if (search != null && !search.isEmpty()) {
                String pattern = "%" + SqlQueryBuilder.escapeLike(search.toLowerCase(Locale.ROOT)) + "%";
                String searchTerm = "LOWER(CAST(" + colRef + " AS VARCHAR)) LIKE ? ESCAPE '\\'";
                extra = extra == null ? searchTerm : "(" + extra + ") AND " + searchTerm;
                queryParams.add(pattern);
            }
            if (extra != null) {
                sql.append(" WHERE ").append(extra);
            }
            sql.append(" ORDER BY 1 LIMIT ").append(limit + 1);
            Map<String, ValueItem> values = new LinkedHashMap<>();
            try (PreparedStatement ps = connection.prepareStatement(sql.toString())) {
                bind(ps, queryParams);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Object raw = TypeConverter.normalize(rs.getObject(1));
                        if (raw == null) {
                            continue;
                        }
                        String key = TypeConverter.canonicalKey(raw);
                        if (!values.containsKey(key)) {
                            values.put(key, new ValueItem(key, raw,
                                    TypeConverter.formatForDisplay(raw, column, effectiveFormats)));
                        }
                    }
                }
            } catch (SQLException e) {
                throw new StorageException("Could not load distinct values for " + field + ": "
                        + e.getMessage(), e);
            }
            boolean truncated = values.size() > limit;
            List<ValueItem> limited = new ArrayList<>(values.values());
            if (truncated) {
                limited = limited.subList(0, limit);
            }
            return new Result(limited, truncated, hasNull, true);
        });
    }

    private static boolean queryHasNull(java.sql.Connection connection, ResolvedSource source, ColumnMeta column,
                                        String where, List<Object> baseParams) throws SQLException {
        String sourceExpr = PivotSqlBuilder.sourceTableExpression(source);
        String colRef = "s." + SqlIdentifiers.quote(column.name());
        String extra = where == null ? colRef + " IS NULL" : "(" + where + ") AND " + colRef + " IS NULL";
        String sql = "SELECT 1 FROM " + sourceExpr + " s WHERE " + extra + " LIMIT 1";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            bind(ps, baseParams);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static void bind(PreparedStatement ps, List<Object> params) throws SQLException {
        for (int i = 0; i < params.size(); i++) {
            ps.setObject(i + 1, params.get(i));
        }
    }
}
