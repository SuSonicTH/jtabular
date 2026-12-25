package net.weichware.jtable.grid;

import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.storage.Workspace;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/** Grid backend for editable base tables using the M1 direct/key-materialization SQL paths. */
public final class TableGridBackend implements GridBackend {

    private static final AtomicLong TEMP_SEQ = new AtomicLong();

    private final Workspace workspace;
    private final TableMeta meta;
    private volatile DenseKeyState denseKeyState;

    private record DenseKeyState(long generation, long rowCount,
                                 GridDataService.DenseKeySnapshot snapshot) {
    }

    public TableGridBackend(Workspace workspace, TableMeta meta) {
        this.workspace = workspace;
        this.meta = meta;
    }

    @Override
    public TableMeta meta() {
        return meta;
    }

    @Override
    public long count(FilterSet filters, QueryCancel cancel) {
        return GridDataService.count(workspace, meta, filters, cancel);
    }

    @Override
    public boolean shouldMaterialize(long postFilterCount, FilterSet filters, List<SortKey> sorts) {
        return shouldMaterialize(postFilterCount, filters, sorts, new QueryCancel());
    }

    @Override
    public boolean shouldMaterialize(long postFilterCount, FilterSet filters, List<SortKey> sorts,
                                     QueryCancel cancel) {
        if (postFilterCount <= 0) {
            return false;
        }
        if (SqlQueryBuilder.shouldMaterialize(postFilterCount, filters, sorts)) {
            return true;
        }
        boolean defaultOrder = (filters == null || filters.isEmpty())
                && (sorts == null || sorts.isEmpty());
        if (!defaultOrder || postFilterCount <= GridTuning.DIRECT_SORT_FILTER_ROW_THRESHOLD) {
            return false;
        }
        // Default ordering without a dense integer key (or rowid) would otherwise page with
        // OFFSET from row 0 on every chunk, which is O(offset) per chunk while scrolling.
        if (SqlQueryBuilder.orderedRangeKeyColumn(meta) == null) {
            return true;
        }
        DenseKeyState state = denseKeyState(postFilterCount, cancel);
        return state.snapshot() == null;
    }

    private DenseKeyState denseKeyState(long expectedRowCount, QueryCancel cancel) {
        long generation = workspace.generation();
        DenseKeyState cached = denseKeyState;
        if (cached != null && cached.generation() == generation && cached.rowCount() == expectedRowCount
                && (cached.snapshot() == null || cached.snapshot().count() == expectedRowCount)) {
            return cached;
        }
        GridDataService.DenseKeySnapshot loaded =
                GridDataService.loadDenseKeySnapshot(workspace, meta, expectedRowCount, cancel);
        DenseKeyState state = new DenseKeyState(generation, expectedRowCount, loaded);
        denseKeyState = state;
        return state;
    }

    private void invalidateDenseKeyState() {
        denseKeyState = null;
    }

    @Override
    public Object[][] fetchDirect(FilterSet filters, List<SortKey> sorts, long offset, int limit,
                                  long expectedRowCount, QueryCancel cancel) {
        boolean defaultOrder = (filters == null || filters.isEmpty())
                && (sorts == null || sorts.isEmpty());
        if (defaultOrder && offset >= 0 && limit > 0) {
            DenseKeyState state = denseKeyState(expectedRowCount, cancel);
            if (state.snapshot() != null) {
                Object[][] page = GridDataService.fetchOrderedRangePage(workspace, meta, state.snapshot(),
                        offset, limit, cancel);
                if (page != null) {
                    return page;
                }
                invalidateDenseKeyState();
                state = denseKeyState(expectedRowCount, cancel);
                if (state.snapshot() != null) {
                    page = GridDataService.fetchOrderedRangePage(workspace, meta, state.snapshot(),
                            offset, limit, cancel);
                    if (page != null) {
                        return page;
                    }
                }
            }
            if (state.snapshot() == null) {
                // Verified non-dense for this generation: avoid re-running the dense-key probe
                // and page directly with OFFSET.
                return GridDataService.fetchDirectOffsetPage(workspace, meta, filters, sorts,
                        offset, limit, cancel);
            }
        }
        return GridDataService.fetchDirectPage(workspace, meta, filters, sorts, offset, limit,
                expectedRowCount, cancel);
    }

    @Override
    public Materialization materialize(FilterSet filters, List<SortKey> sorts, QueryCancel cancel) {
        Workspace.Session session = workspace.openSession();
        try {
            String temp = "jmat_" + TEMP_SEQ.incrementAndGet();
            GridDataService.materializeKeys(session, meta, filters, sorts, temp, cancel);
            return new Materialization(session, temp);
        } catch (RuntimeException e) {
            session.close();
            throw e;
        }
    }

    @Override
    public Object[][] fetchMaterialized(Materialization materialization, long offset, int limit) {
        return GridDataService.fetchMaterializedPage(materialization.session(), meta,
                materialization.tempTableName(), offset, limit);
    }

    @Override
    public Object[][] fetchMaterialized(Materialization materialization, long offset, int limit,
                                        QueryCancel cancel) {
        return GridDataService.fetchMaterializedPage(materialization.session(), meta,
                materialization.tempTableName(), offset, limit, cancel);
    }

    @Override
    public void closeMaterialization(Materialization materialization) {
        if (materialization != null && materialization.session() != null) {
            materialization.session().close();
        }
    }
}
