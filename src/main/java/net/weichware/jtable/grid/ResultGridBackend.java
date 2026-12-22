package net.weichware.jtable.grid;

import net.weichware.jtable.model.TableMeta;

import java.util.List;

/** Grid backend for read-only materialized SQL result sources. */
public final class ResultGridBackend implements GridBackend {

    private final ResultSource source;

    public ResultGridBackend(ResultSource source) {
        this.source = source;
    }

    @Override
    public TableMeta meta() {
        return source.meta();
    }

    @Override
    public long count(FilterSet filters, QueryCancel cancel) {
        return source.count(filters, cancel);
    }

    @Override
    public boolean shouldMaterialize(long postFilterCount, FilterSet filters, List<SortKey> sorts) {
        return false;
    }

    @Override
    public Object[][] fetchDirect(FilterSet filters, List<SortKey> sorts, long offset, int limit,
                                  long expectedRowCount, QueryCancel cancel) {
        return source.fetchPage(filters, sorts, offset, limit, cancel);
    }

    @Override
    public Materialization materialize(FilterSet filters, List<SortKey> sorts, QueryCancel cancel) {
        return null;
    }

    @Override
    public Object[][] fetchMaterialized(Materialization materialization, long offset, int limit) {
        throw new IllegalStateException("Result sources are already materialized");
    }

    @Override
    public void closeMaterialization(Materialization materialization) {
        // The ResultSource owns the session; nothing to close per controller refresh.
    }

    @Override
    public boolean ignoresWorkspaceGeneration() {
        return true;
    }
}
