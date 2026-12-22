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
        return postFilterCount > 0 && SqlQueryBuilder.shouldMaterialize(postFilterCount, filters, sorts);
    }

    @Override
    public Object[][] fetchDirect(FilterSet filters, List<SortKey> sorts, long offset, int limit,
                                  long expectedRowCount, QueryCancel cancel) {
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
    public void closeMaterialization(Materialization materialization) {
        if (materialization != null && materialization.session() != null) {
            materialization.session().close();
        }
    }
}
