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
    private GridBackend.Materialization materialization;
    private boolean closed;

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
        Future<?> oldRefresh;
        List<Future<?>> oldChunks;
        GridBackend.Materialization oldMaterialization;
        synchronized (lock) {
            if (closed) {
                return;
            }
            oldRefresh = refreshFuture;
            oldChunks = new ArrayList<>(chunkFutures);
            chunkFutures.clear();
            inFlight.clear();
            chunks.clear();
            oldMaterialization = materialization;
            materialization = null;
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
        if (oldRefresh != null) {
            oldRefresh.cancel(true);
        }
        for (Future<?> future : oldChunks) {
            future.cancel(true);
        }
        backend.closeMaterialization(oldMaterialization);
        dispatch(listener::onRefreshStarted);
        try {
            long currentToken = token;
            Future<?> future = workspace.submitFetch(
                    () -> prepare(currentToken, effectiveFilters, effectiveSorts));
            synchronized (lock) {
                if (token == this.token) {
                    refreshFuture = future;
                } else {
                    future.cancel(true);
                }
            }
        } catch (RuntimeException e) {
            fail(token, "Could not start grid refresh: " + messageOf(e));
        }
    }

    private Void prepare(long token, FilterSet filters, List<SortKey> sorts) {
        GridBackend.Materialization newMaterialization = null;
        try {
            long count = backend.count(filters);
            if (!isCurrent(token)) {
                return null;
            }
            if (count > Integer.MAX_VALUE) {
                fail(token, "Row count (" + count + ") exceeds the grid limit (" + Integer.MAX_VALUE
                        + " rows)");
                return null;
            }
            boolean useMaterialized = count > 0 && backend.shouldMaterialize(count, filters, sorts);
            if (useMaterialized) {
                newMaterialization = backend.materialize(filters, sorts);
                if (!isCurrent(token)) {
                    return null;
                }
            }
            synchronized (lock) {
                if (closed || token != this.token) {
                    return null;
                }
                materialization = newMaterialization;
                newMaterialization = null; // ownership transferred to the controller
                materialized = useMaterialized;
                rowCount = (int) count;
                loading = false;
                ready = true;
                error = null;
            }
            dispatch(() -> {
                if (isCurrent(token)) {
                    listener.onRefreshComplete();
                }
            });
        } catch (CancellationException e) {
            // Superseded refresh; ignored by generation check.
        } catch (RuntimeException e) {
            if (isCurrent(token)) {
                fail(token, "Could not load table data: " + messageOf(e));
            }
        } finally {
            if (newMaterialization != null) {
                backend.closeMaterialization(newMaterialization);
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
            if (isCurrent(token)) {
                listener.onRefreshComplete();
            }
        });
    }

    private boolean isCurrent(long token) {
        synchronized (lock) {
            return !closed && token == this.token
                    && (backend.ignoresWorkspaceGeneration() || workspace.generation() == workspaceGeneration);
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
        boolean useMaterialized;
        GridBackend.Materialization capturedMaterialization;
        FilterSet capturedFilters;
        List<SortKey> capturedSorts;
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
            useMaterialized = materialized;
            capturedMaterialization = materialization;
            capturedFilters = filters;
            capturedSorts = sorts;
            capturedRowCount = rowCount;
        }
        try {
            Future<?> future = workspace.submitFetch(() -> {
                Object[][] page = null;
                Throwable failure = null;
                try {
                    long offset = (long) chunkIndex * GridTuning.CHUNK_SIZE;
                    int limit = Math.min(GridTuning.CHUNK_SIZE, capturedRowCount - (int) offset);
                    if (limit <= 0) {
                        page = new Object[0][];
                    } else if (useMaterialized) {
                        if (capturedMaterialization == null) {
                            throw new StorageException("Materialized data is no longer available");
                        }
                        page = backend.fetchMaterialized(capturedMaterialization, offset, limit);
                    } else {
                        page = backend.fetchDirect(capturedFilters, capturedSorts, offset, limit);
                    }
                } catch (CancellationException e) {
                    failure = e;
                } catch (Throwable e) {
                    failure = e;
                }
                boolean current;
                synchronized (lock) {
                    Long marker = inFlight.get(chunkIndex);
                    if (marker != null && marker == capturedToken) {
                        inFlight.remove(chunkIndex);
                    }
                    current = !closed && capturedToken == token;
                    if (current && failure == null && page != null) {
                        chunks.put(chunkIndex, page);
                    }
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
                        if (isCurrent(capturedToken)) {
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
        GridBackend.Materialization oldMaterialization;
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            tokenSequence.incrementAndGet();
            oldRefresh = refreshFuture;
            refreshFuture = null;
            oldChunks = new ArrayList<>(chunkFutures);
            chunkFutures.clear();
            inFlight.clear();
            chunks.clear();
            oldMaterialization = materialization;
            materialization = null;
        }
        if (oldRefresh != null) {
            oldRefresh.cancel(true);
        }
        for (Future<?> future : oldChunks) {
            future.cancel(true);
        }
        backend.closeMaterialization(oldMaterialization);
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
