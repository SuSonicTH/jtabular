package net.weichware.jtable.grid;

import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Asynchronous grid data controller: counts rows, selects direct vs materialized strategy,
 * loads chunks in the background with generation checks and an LRU chunk cache. All state
 * reads for rendering are cheap and non-blocking; a missing chunk triggers an async fetch
 * and {@code getValue} returns null until {@link Listener#onChunkLoaded} fires.
 */
public final class GridDataController implements AutoCloseable {

    public interface Listener {
        void onRefreshStarted();

        void onRefreshComplete();

        void onChunkLoaded(int firstRow, int lastRow);

        void onError(String message);
    }

    private static final int MAX_CACHED_CHUNKS = 32;

    private final Workspace workspace;
    private final GridBackend backend;
    private final Listener listener;
    private final Consumer<Runnable> dispatcher;
    private final Object lock = new Object();

    private final AtomicLong tokenSequence = new AtomicLong();
    private final Map<Integer, Object[][]> chunks = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, Object[][]> eldest) {
            return size() > MAX_CACHED_CHUNKS;
        }
    };
    private final Map<Integer, Long> inFlight = new java.util.HashMap<>();
    private final List<Future<?>> chunkFutures = new ArrayList<>();

    private volatile FilterSet filters = FilterSet.empty();
    private volatile List<SortKey> sorts = List.of();
    private volatile long token;
    private volatile int rowCount;
    private volatile boolean loading = true;
    private volatile boolean ready;
    private volatile boolean materialized;
    private volatile String error;
    private volatile long workspaceGeneration;

    private Future<?> refreshFuture;
    private QueryCancel refreshCancel;
    private MaterializationState materializationState;
    private boolean closed;

    private static final class MaterializationState {
        final GridBackend.Materialization materialization;
        int activeFetches;
        boolean retired;
        boolean closed;

        MaterializationState(GridBackend.Materialization materialization) {
            this.materialization = materialization;
        }
    }

    public GridDataController(Workspace workspace, TableMeta meta, Listener listener,
                              Consumer<Runnable> dispatcher) {
        this(workspace, new TableGridBackend(workspace, meta), listener, dispatcher);
    }

    public GridDataController(Workspace workspace, GridBackend backend, Listener listener,
                              Consumer<Runnable> dispatcher) {
        this.workspace = workspace;
        this.backend = backend;
        this.listener = listener;
        this.dispatcher = dispatcher == null ? Runnable::run : dispatcher;
    }

    public long serverRowCount() {
        return rowCount;
    }

    public boolean isLoading() {
        return loading;
    }

    public boolean isReady() {
        return ready;
    }

    public boolean isMaterialized() {
        return materialized;
    }

    public String error() {
        return error;
    }

    /** Marker that changes whenever the view data or sort/filter state is refreshed. */
    long contentToken() {
        synchronized (lock) {
            return token;
        }
    }

    /** True when the controller is still showing the data identified by {@code expectedToken}. */
    boolean isCurrentContent(long expectedToken) {
        synchronized (lock) {
            return isCurrentContentLocked(expectedToken);
        }
    }

    private boolean isCurrentContentLocked(long expectedToken) {
        // Token is invalidated by refreshes (filters/sorts/row changes); unrelated global
        // workspace-generation bumps must not abort column-width sampling on this grid.
        return !closed && expectedToken == token;
    }

    /**
     * Fetches the first, middle and last {@code perRange} rows for content-based column sizing.
     * Must be called on a background thread; uses the current filters/sorts and active
     * materialization when present without touching the cached chunks.
     */
    public Object[][] fetchSampleRows(long expectedToken, int perRange, QueryCancel cancel) {
        if (perRange <= 0) {
            return new Object[0][];
        }
        QueryCancel effectiveCancel = cancel == null ? new QueryCancel() : cancel;
        int capturedRowCount;
        boolean useMaterialized;
        MaterializationState state;
        FilterSet capturedFilters;
        List<SortKey> capturedSorts;
        QueryCancel refreshCancel;
        synchronized (lock) {
            if (!ready || loading || !isCurrentContentLocked(expectedToken)) {
                throw new CancellationException("Grid data changed");
            }
            capturedRowCount = rowCount;
            useMaterialized = materialized;
            state = materializationState;
            capturedFilters = filters;
            capturedSorts = sorts;
            refreshCancel = this.refreshCancel;
        }
        if (capturedRowCount <= 0) {
            return new Object[0][];
        }
        List<ColumnWidthOptimizer.RowRange> ranges =
                ColumnWidthOptimizer.sampleRanges(capturedRowCount, perRange);
        List<Object[]> collected = new ArrayList<>();
        QueryCancel operationCancel = new QueryCancel();
        List<Runnable> unregisterCancel = new ArrayList<>();
        unregisterCancel.add(effectiveCancel.addCancelListener(operationCancel::cancel));
        if (refreshCancel != null) {
            unregisterCancel.add(refreshCancel.addCancelListener(operationCancel::cancel));
        }
        MaterializationState acquired = null;
        try {
            if (useMaterialized) {
                acquired = acquireMaterialization(state, expectedToken);
                if (acquired == null) {
                    throw new CancellationException("Grid data changed");
                }
            }
            for (ColumnWidthOptimizer.RowRange range : ranges) {
                if (samplingCancelled(effectiveCancel, refreshCancel, expectedToken)
                        || operationCancel.isCancelled()) {
                    throw new CancellationException("Column width sampling cancelled");
                }
                Object[][] page = useMaterialized
                        ? backend.fetchMaterialized(acquired.materialization, range.offset(), range.limit(),
                                operationCancel)
                        : backend.fetchDirect(capturedFilters, capturedSorts, range.offset(), range.limit(),
                                capturedRowCount, operationCancel);
                if (page != null) {
                    collected.addAll(List.of(page));
                }
            }
            if (samplingCancelled(effectiveCancel, refreshCancel, expectedToken)
                    || operationCancel.isCancelled()) {
                throw new CancellationException("Column width sampling cancelled");
            }
            return collected.toArray(new Object[0][]);
        } finally {
            for (Runnable unregister : unregisterCancel) {
                unregister.run();
            }
            releaseMaterialization(acquired);
        }
    }

    private boolean samplingCancelled(QueryCancel cancel, QueryCancel refreshCancel, long expectedToken) {
        return cancel.isCancelled() || Thread.currentThread().isInterrupted()
                || (refreshCancel != null && refreshCancel.isCancelled())
                || !isCurrentContent(expectedToken);
    }

    public FilterSet filters() {
        return filters;
    }

    public List<SortKey> sorts() {
        return sorts;
    }

    /** Starts an async refresh for the supplied filters/sorts, cancelling superseded work. */
    public void refresh(FilterSet newFilters, List<SortKey> newSorts) {
        FilterSet effectiveFilters = newFilters == null ? FilterSet.empty() : newFilters;
        List<SortKey> effectiveSorts = newSorts == null ? List.of() : List.copyOf(newSorts);
        long token = tokenSequence.incrementAndGet();
        QueryCancel newCancel = new QueryCancel();
        Future<?> oldRefresh;
        List<Future<?>> oldChunks;
        MaterializationState oldState;
        QueryCancel oldCancel;
        synchronized (lock) {
            if (closed) {
                return;
            }
            oldRefresh = refreshFuture;
            oldChunks = new ArrayList<>(chunkFutures);
            chunkFutures.clear();
            inFlight.clear();
            chunks.clear();
            oldState = materializationState;
            materializationState = null;
            oldCancel = refreshCancel;
            refreshCancel = newCancel;
            materialized = false;
            this.token = token;
            this.filters = effectiveFilters;
            this.sorts = effectiveSorts;
            this.loading = true;
            this.ready = false;
            this.error = null;
            this.rowCount = 0;
            this.workspaceGeneration = workspace.generation();
        }
        if (oldCancel != null) {
            oldCancel.cancel();
        }
        if (oldRefresh != null) {
            oldRefresh.cancel(false);
        }
        for (Future<?> future : oldChunks) {
            future.cancel(false);
        }
        retireMaterialization(oldState);
        dispatch(listener::onRefreshStarted);
        try {
            long currentToken = token;
            Future<?> future = workspace.submitFetch(
                    () -> prepare(currentToken, effectiveFilters, effectiveSorts, newCancel));
            synchronized (lock) {
                if (token == this.token) {
                    refreshFuture = future;
                } else {
                    future.cancel(false);
                }
            }
        } catch (RuntimeException e) {
            fail(token, "Could not start grid refresh: " + messageOf(e));
        }
    }

    private Void prepare(long token, FilterSet filters, List<SortKey> sorts, QueryCancel cancel) {
        GridBackend.Materialization pendingMaterialization = null;
        try {
            while (true) {
                if (cancel.isCancelled() || !isTokenCurrent(token)) {
                    return null;
                }
                long attemptGeneration;
                synchronized (lock) {
                    if (closed || token != this.token) {
                        return null;
                    }
                    attemptGeneration = workspace.generation();
                    workspaceGeneration = attemptGeneration;
                }
                long count = backend.count(filters, cancel);
                if (cancel.isCancelled() || !isTokenCurrent(token)) {
                    return null;
                }
                if (count > Integer.MAX_VALUE) {
                    fail(token, "Row count (" + count + ") exceeds the grid limit (" + Integer.MAX_VALUE
                            + " rows)");
                    return null;
                }
                boolean useMaterialized = count > 0
                        && backend.shouldMaterialize(count, filters, sorts, cancel);
                if (cancel.isCancelled() || !isTokenCurrent(token)) {
                    return null;
                }
                if (useMaterialized) {
                    pendingMaterialization = backend.materialize(filters, sorts, cancel);
                    if (cancel.isCancelled() || !isTokenCurrent(token)) {
                        return null;
                    }
                }
                boolean retry = false;
                synchronized (lock) {
                    if (closed || token != this.token) {
                        return null;
                    }
                    // A data change during count/probe/materialization means the pieces may not
                    // come from one snapshot; discard and retry under the current token.
                    if (!backend.ignoresWorkspaceGeneration()
                            && workspace.generation() != attemptGeneration) {
                        retry = true;
                    } else {
                        materializationState = pendingMaterialization == null ? null
                                : new MaterializationState(pendingMaterialization);
                        pendingMaterialization = null; // ownership transferred to the controller
                        materialized = useMaterialized;
                        rowCount = (int) count;
                        loading = false;
                        ready = true;
                        error = null;
                    }
                }
                if (retry) {
                    if (pendingMaterialization != null) {
                        backend.closeMaterialization(pendingMaterialization);
                        pendingMaterialization = null;
                    }
                    continue;
                }
                dispatch(() -> {
                    if (isTokenCurrent(token)) {
                        listener.onRefreshComplete();
                    }
                });
                return null;
            }
        } catch (CancellationException e) {
            // Superseded refresh; ignored by generation/token check.
        } catch (RuntimeException e) {
            if (!cancel.isCancelled() && isTokenCurrent(token)) {
                fail(token, "Could not load table data: " + messageOf(e));
            }
        } finally {
            if (pendingMaterialization != null) {
                backend.closeMaterialization(pendingMaterialization);
            }
        }
        return null;
    }

    private void fail(long token, String message) {
        synchronized (lock) {
            if (closed || token != this.token) {
                return;
            }
            loading = false;
            ready = true;
            rowCount = 0;
            error = message;
        }
        dispatch(() -> listener.onError(message));
        dispatch(() -> {
            if (isTokenCurrent(token)) {
                listener.onRefreshComplete();
            }
        });
    }

    private boolean isTokenCurrent(long token) {
        synchronized (lock) {
            return !closed && token == this.token;
        }
    }

    private boolean isChunkCurrentLocked(long expectedToken, long expectedGeneration) {
        return !closed && expectedToken == token
                && (backend.ignoresWorkspaceGeneration() || expectedGeneration == workspaceGeneration);
    }

    private boolean isChunkCurrent(long expectedToken, long expectedGeneration) {
        synchronized (lock) {
            return isChunkCurrentLocked(expectedToken, expectedGeneration);
        }
    }

    /**
     * Returns a cached row snapshot or triggers an async chunk fetch and returns null while
     * loading. Never blocks the caller/EDT.
     */
    public Object[] getRow(int row) {
        if (row < 0 || row >= rowCount) {
            return null;
        }
        int chunkIndex = row / GridTuning.CHUNK_SIZE;
        Object[] result = null;
        boolean loaded = false;
        boolean fetchCurrent = false;
        boolean prefetchNext = false;
        synchronized (lock) {
            if (closed || !ready || loading || row >= rowCount) {
                return null;
            }
            Object[][] page = chunks.get(chunkIndex);
            if (page != null) {
                loaded = true;
                int indexInChunk = row % GridTuning.CHUNK_SIZE;
                if (indexInChunk < page.length) {
                    result = page[indexInChunk];
                }
                int nextChunk = chunkIndex + 1;
                if (nextChunk < chunkCount(rowCount)
                        && !chunks.containsKey(nextChunk)
                        && !isInFlight(nextChunk)) {
                    prefetchNext = true;
                }
            } else if (!isInFlight(chunkIndex)) {
                fetchCurrent = true;
            }
        }
        if (fetchCurrent) {
            ensureChunk(chunkIndex);
        } else if (prefetchNext) {
            // Fetch the next page ahead of scrolling (bounded by the 32-chunk LRU).
            ensureChunk(chunkIndex + 1);
        }
        return loaded ? result : null;
    }

    private boolean isInFlight(int chunkIndex) {
        Long existing = inFlight.get(chunkIndex);
        return existing != null && existing == token;
    }

    /** True when the row's chunk is currently cached (no fetch triggered). */
    public boolean isRowLoaded(int row) {
        if (row < 0 || row >= rowCount) {
            return false;
        }
        int chunkIndex = row / GridTuning.CHUNK_SIZE;
        synchronized (lock) {
            Object[][] page = chunks.get(chunkIndex);
            return page != null && row % GridTuning.CHUNK_SIZE < page.length;
        }
    }

    /**
     * Applies a committed non-key cell value to the cached chunk containing the row with the
     * supplied identity, without discarding cached chunks. Returns the updated row index, or
     * -1 when the row is not currently cached.
     */
    public int updateCachedCell(RowIdentity identity, String columnName, Object value) {
        return updateCachedCell(identity, columnName, value, -1);
    }

    /**
     * Applies a committed cell value and advances the controller's acknowledged workspace
     * generation to the exact generation produced by that edit (when supplied), without
     * acknowledging unrelated later changes.
     */
    public int updateCachedCell(RowIdentity identity, String columnName, Object value,
                                long editGeneration) {
        if (identity == null || columnName == null) {
            return -1;
        }
        TableMeta meta = backend.meta();
        int columnIndex = meta.columnIndex(columnName);
        if (columnIndex < 0) {
            return -1;
        }
        String key = identity.stableKey();
        synchronized (lock) {
            if (closed || !ready || loading) {
                return -1;
            }
            for (Map.Entry<Integer, Object[][]> entry : chunks.entrySet()) {
                int chunkIndex = entry.getKey();
                Object[][] page = entry.getValue();
                for (int i = 0; i < page.length; i++) {
                    Object[] row = page[i];
                    try {
                        if (RowIdentity.fromRow(meta, row).stableKey().equals(key)) {
                            row[columnIndex] = value;
                            long acknowledged = editGeneration >= 0
                                    ? editGeneration : workspace.generation();
                            if (acknowledged > workspaceGeneration) {
                                workspaceGeneration = acknowledged;
                            }
                            return chunkIndex * GridTuning.CHUNK_SIZE + i;
                        }
                    } catch (RuntimeException ignored) {
                        // Row identity unavailable for malformed row; keep scanning.
                    }
                }
            }
        }
        return -1;
    }

    /**
     * Returns a cached cell value or triggers an async chunk fetch and returns null while
     * loading. Never blocks the caller/EDT.
     */
    public Object getValue(int row, int column) {
        if (row < 0 || row >= rowCount || column < 0) {
            return null;
        }
        Object[] data = getRow(row);
        return data != null && column < data.length ? data[column] : null;
    }

    /** Triggers an async fetch for a chunk if it is not loaded or already in flight. */
    public void ensureChunk(int chunkIndex) {
        if (chunkIndex < 0) {
            return;
        }
        long capturedToken;
        long capturedGeneration;
        boolean useMaterialized;
        MaterializationState capturedState;
        FilterSet capturedFilters;
        List<SortKey> capturedSorts;
        QueryCancel capturedCancel;
        int capturedRowCount;
        synchronized (lock) {
            if (closed || !ready || loading || chunkIndex >= chunkCount(rowCount)) {
                return;
            }
            if (chunks.containsKey(chunkIndex)) {
                return;
            }
            Long existing = inFlight.get(chunkIndex);
            if (existing != null && existing == token) {
                return;
            }
            inFlight.put(chunkIndex, token);
            capturedToken = token;
            capturedGeneration = workspaceGeneration;
            useMaterialized = materialized;
            capturedState = materializationState;
            capturedFilters = filters;
            capturedSorts = sorts;
            capturedCancel = refreshCancel;
            capturedRowCount = rowCount;
        }
        try {
            Future<?> future = workspace.submitFetch(() -> {
                Object[][] page = null;
                Throwable failure = null;
                MaterializationState acquired = null;
                try {
                    long offset = (long) chunkIndex * GridTuning.CHUNK_SIZE;
                    int limit = Math.min(GridTuning.CHUNK_SIZE, capturedRowCount - (int) offset);
                    if (limit <= 0) {
                        page = new Object[0][];
                    } else if (useMaterialized) {
                        if (capturedState == null) {
                            throw new StorageException("Materialized data is no longer available");
                        }
                        acquired = acquireMaterialization(capturedState, capturedToken);
                        if (acquired == null) {
                            synchronized (lock) {
                                Long marker = inFlight.get(chunkIndex);
                                if (marker != null && marker == capturedToken) {
                                    inFlight.remove(chunkIndex);
                                }
                            }
                            return null;
                        }
                        page = backend.fetchMaterialized(acquired.materialization, offset, limit,
                                capturedCancel);
                    } else {
                        page = backend.fetchDirect(capturedFilters, capturedSorts, offset, limit,
                                capturedRowCount, capturedCancel);
                    }
                } catch (CancellationException e) {
                    failure = e;
                } catch (Throwable e) {
                    failure = e;
                } finally {
                    releaseMaterialization(acquired);
                }
                boolean current;
                boolean staleGeneration;
                synchronized (lock) {
                    Long marker = inFlight.get(chunkIndex);
                    if (marker != null && marker == capturedToken) {
                        inFlight.remove(chunkIndex);
                    }
                    current = isChunkCurrentLocked(capturedToken, capturedGeneration);
                    staleGeneration = !closed && capturedToken == token
                            && !backend.ignoresWorkspaceGeneration()
                            && capturedGeneration != workspaceGeneration;
                    if (current && failure == null && page != null) {
                        chunks.put(chunkIndex, page);
                    }
                }
                if (staleGeneration) {
                    // An in-place edit advanced the generation while this chunk was in flight;
                    // discard the old result and fetch it again against the current cache state.
                    dispatch(() -> ensureChunk(chunkIndex));
                    return null;
                }
                if (!current) {
                    return null;
                }
                if (failure != null) {
                    String message = "Could not load rows: " + messageOf(failure);
                    dispatch(() -> listener.onError(message));
                    return null;
                }
                Object[][] loaded = page;
                int firstRow = chunkIndex * GridTuning.CHUNK_SIZE;
                if (loaded != null && loaded.length > 0) {
                    int lastRow = firstRow + loaded.length - 1;
                    dispatch(() -> {
                        if (isChunkCurrent(capturedToken, capturedGeneration)) {
                            listener.onChunkLoaded(firstRow, lastRow);
                        }
                    });
                }
                return null;
            });
            synchronized (lock) {
                chunkFutures.add(future);
            }
        } catch (RuntimeException e) {
            synchronized (lock) {
                Long marker = inFlight.get(chunkIndex);
                if (marker != null && marker == capturedToken) {
                    inFlight.remove(chunkIndex);
                }
            }
            dispatch(() -> listener.onError("Could not fetch rows: " + messageOf(e)));
        }
    }

    private static int chunkCount(int rows) {
        return (rows + GridTuning.CHUNK_SIZE - 1) / GridTuning.CHUNK_SIZE;
    }

    private MaterializationState acquireMaterialization(MaterializationState state, long capturedToken) {
        synchronized (lock) {
            if (state == null || state.retired || closed || capturedToken != token) {
                return null;
            }
            state.activeFetches++;
            return state;
        }
    }

    private void retireMaterialization(MaterializationState state) {
        if (state == null) {
            return;
        }
        boolean close;
        synchronized (lock) {
            state.retired = true;
            close = !state.closed && state.activeFetches == 0;
            if (close) {
                state.closed = true;
            }
        }
        if (close) {
            backend.closeMaterialization(state.materialization);
        }
    }

    private void releaseMaterialization(MaterializationState state) {
        if (state == null) {
            return;
        }
        boolean close;
        synchronized (lock) {
            if (state.activeFetches > 0) {
                state.activeFetches--;
            }
            close = !state.closed && state.retired && state.activeFetches == 0;
            if (close) {
                state.closed = true;
            }
        }
        if (close) {
            backend.closeMaterialization(state.materialization);
        }
    }

    /** Test helper: refresh and wait until the async count/materialization finishes. */
    public void refreshAndAwait(FilterSet newFilters, List<SortKey> newSorts) {
        refresh(newFilters, newSorts);
        long deadline = System.nanoTime() + 30_000_000_000L;
        while (!ready && !closed && System.nanoTime() < deadline) {
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        if (!ready && !closed) {
            throw new IllegalStateException("Timed out waiting for grid refresh");
        }
    }

    public void close() {
        Future<?> oldRefresh;
        List<Future<?>> oldChunks;
        MaterializationState oldState;
        QueryCancel oldCancel;
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            tokenSequence.incrementAndGet();
            oldRefresh = refreshFuture;
            refreshFuture = null;
            oldCancel = refreshCancel;
            refreshCancel = null;
            oldChunks = new ArrayList<>(chunkFutures);
            chunkFutures.clear();
            inFlight.clear();
            chunks.clear();
            oldState = materializationState;
            materializationState = null;
        }
        if (oldCancel != null) {
            oldCancel.cancel();
        }
        if (oldRefresh != null) {
            oldRefresh.cancel(false);
        }
        for (Future<?> future : oldChunks) {
            future.cancel(false);
        }
        retireMaterialization(oldState);
    }

    public boolean isClosed() {
        synchronized (lock) {
            return closed;
        }
    }

    private void dispatch(Runnable action) {
        try {
            dispatcher.accept(action);
        } catch (RuntimeException e) {
            // Dispatcher (EDT) may be shutting down.
        }
    }

    private static String messageOf(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && (current.getMessage() == null || current.getMessage().isBlank())) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }
}
