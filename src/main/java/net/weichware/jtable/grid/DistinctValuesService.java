package net.weichware.jtable.grid;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TypeConverter;
import net.weichware.jtable.storage.Workspace;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Fetches distinct filter values (excluding the target column's own filter) and NULL availability. */
public final class DistinctValuesService {

    public record FilterValue(String key, Object value, String displayText) {
    }

    public record DistinctValuesResult(List<FilterValue> values, boolean truncated, boolean hasNull,
                                       boolean listable) {
        public DistinctValuesResult {
            values = List.copyOf(values);
        }

        public boolean containsKey(String key) {
            for (FilterValue value : values) {
                if (value.key().equals(key)) {
                    return true;
                }
            }
            return false;
        }
    }

    private DistinctValuesService() {
    }

    public static DistinctValuesResult fetch(Workspace workspace, TableMeta meta, String columnName,
                                             FilterSet filters, String search, DisplayFormats formats) {
        ColumnMeta column = meta.column(columnName);
        if (column == null) {
            throw new IllegalArgumentException("Unknown column \"" + columnName + "\"");
        }
        FilterSet otherFilters = filters == null ? FilterSet.empty() : filters.excluding(columnName);
        DisplayFormats effectiveFormats = formats == null ? DisplayFormats.defaults() : formats;
        return workspace.withConnection(connection -> {
            boolean hasNull = queryHasNull(connection, meta, columnName, otherFilters);
            if (!column.isListable()) {
                return new DistinctValuesResult(List.of(), false, hasNull, false);
            }
            int limit = GridTuning.FILTER_VALUE_DISPLAY_LIMIT;
            FilterCondition condition = FilterCondition.parse(search, column, effectiveFormats);
            QuerySql query = SqlQueryBuilder.distinctValuesSql(meta, columnName, otherFilters, condition, limit + 1);
            Map<String, FilterValue> values = new LinkedHashMap<>();
            try (PreparedStatement ps = connection.prepareStatement(query.sql())) {
                bind(ps, query.params());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Object raw = TypeConverter.normalize(rs.getObject(1));
                        if (raw == null) {
                            continue; // NULL has its own entry
                        }
                        String key = TypeConverter.canonicalKey(raw);
                        if (!values.containsKey(key)) {
                            values.put(key, new FilterValue(key, raw,
                                    TypeConverter.formatForDisplay(raw, column, effectiveFormats)));
                        }
                    }
                }
            } catch (SQLException e) {
                throw new net.weichware.jtable.storage.StorageException(
                        "Could not load distinct values for " + columnName + ": " + e.getMessage(), e);
            }
            boolean truncated = values.size() > limit;
            List<FilterValue> limited = new ArrayList<>(values.values());
            if (truncated) {
                limited = limited.subList(0, limit);
            }
            return new DistinctValuesResult(limited, truncated, hasNull, true);
        });
    }

    /** Number of stored selected values that are not present in the currently loaded list. */
    public static int countSelectedNotInList(ColumnFilter filter, DistinctValuesResult result) {
        if (filter == null || !filter.isActive() || result == null) {
            return 0;
        }
        int hidden = 0;
        for (String key : filter.selectedValues().keySet()) {
            if (!result.containsKey(key)) {
                hidden++;
            }
        }
        return hidden;
    }

    private static boolean queryHasNull(java.sql.Connection connection, TableMeta meta, String columnName,
                                        FilterSet otherFilters) throws SQLException {
        QuerySql sql = SqlQueryBuilder.nullExistsSql(meta, columnName, otherFilters);
        try (PreparedStatement ps = connection.prepareStatement(sql.sql())) {
            bind(ps, sql.params());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    static void bind(PreparedStatement ps, List<Object> params) throws SQLException {
        for (int i = 0; i < params.size(); i++) {
            ps.setObject(i + 1, params.get(i));
        }
    }

    public static String lowerForSearch(String search) {
        return search == null ? "" : search.toLowerCase(Locale.ROOT);
    }
}
