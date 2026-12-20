package net.weichware.jtable.views;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.grid.DistinctValuesService;
import net.weichware.jtable.grid.FilterSet;
import net.weichware.jtable.grid.GridBackend;
import net.weichware.jtable.grid.ResultSource;
import net.weichware.jtable.grid.SortKey;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;

import java.util.List;

/**
 * Read-only materialized view source. The saved view SQL is executed once into a
 * session-local temporary result table; header filters/sorts operate over that
 * materialization just like SQL result tabs.
 */
public final class ViewSource implements AutoCloseable {

    private final TableRef table;
    private final ViewDefinition definition;
    private final ResultSource materialized;

    public ViewSource(TableRef table, ViewDefinition definition, ResultSource materialized) {
        this.table = table;
        this.definition = definition;
        this.materialized = materialized;
    }

    public TableRef table() {
        return table;
    }

    public ViewDefinition definition() {
        return definition;
    }

    public ResultSource materialized() {
        return materialized;
    }

    public TableMeta meta() {
        return materialized.meta();
    }

    public long rowCount() {
        return materialized.rowCount();
    }

    public GridBackend backend() {
        return materialized.backend();
    }

    public long count(FilterSet filters) {
        return materialized.count(filters);
    }

    public Object[][] fetchPage(FilterSet filters, List<SortKey> sorts, long offset, int limit) {
        return materialized.fetchPage(filters, sorts, offset, limit);
    }

    public DistinctValuesService.DistinctValuesResult fetchDistinctValues(
            String columnName, FilterSet filters, String search, DisplayFormats formats) {
        return materialized.fetchDistinctValues(columnName, filters, search, formats);
    }

    public boolean isClosed() {
        return materialized.isClosed();
    }

    @Override
    public void close() {
        materialized.close();
    }
}
