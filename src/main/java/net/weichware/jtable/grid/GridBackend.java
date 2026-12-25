package net.weichware.jtable.grid;

import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.storage.Workspace;

import java.util.List;

/**
 * Source-specific backend for {@link GridDataController}: editable base tables use direct
 * SQL or session-local key materialization; read-only SQL results query their session-local
 * materialized table directly.
 */
public interface GridBackend {

    /** Owned session-local materialization (closed by the controller on refresh/close). */
    record Materialization(Workspace.Session session, String tempTableName) {
    }

    TableMeta meta();

    long count(FilterSet filters, QueryCancel cancel);

    boolean shouldMaterialize(long postFilterCount, FilterSet filters, List<SortKey> sorts);

    /**
     * Refreshed materialization decision with cooperative cancellation for probes needed to
     * choose between the dense default-order range path and materialized keys.
     */
    default boolean shouldMaterialize(long postFilterCount, FilterSet filters, List<SortKey> sorts,
                                      QueryCancel cancel) {
        return shouldMaterialize(postFilterCount, filters, sorts);
    }

    Object[][] fetchDirect(FilterSet filters, List<SortKey> sorts, long offset, int limit,
                           long expectedRowCount, QueryCancel cancel);

    Materialization materialize(FilterSet filters, List<SortKey> sorts, QueryCancel cancel);

    Object[][] fetchMaterialized(Materialization materialization, long offset, int limit);

    default Object[][] fetchMaterialized(Materialization materialization, long offset, int limit,
                                         QueryCancel cancel) {
        return fetchMaterialized(materialization, offset, limit);
    }

    void closeMaterialization(Materialization materialization);

    /**
     * True for sources backed by an independent session-local materialization (SQL results)
     * whose cached chunks remain valid when workspace data generation changes.
     */
    default boolean ignoresWorkspaceGeneration() {
        return false;
    }
}
