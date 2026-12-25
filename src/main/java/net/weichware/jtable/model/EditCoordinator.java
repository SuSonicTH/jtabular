package net.weichware.jtable.model;

import net.weichware.jtable.grid.FilterSet;
import net.weichware.jtable.grid.RowIdentity;
import net.weichware.jtable.storage.Workspace;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Asynchronous edit protocol: marks pending edits, serializes writes on the workspace's
 * single LongOp executor, marks dirty/bumps generation on success, and dispatches result
 * callbacks to the UI (EDT in production, immediate in tests).
 */
public final class EditCoordinator {

    public interface Listener {
        void onPendingChanged(int pendingCount);

        void onPendingCell(RowIdentity identity, String columnName, Object pendingValue);

        void onUpdateFinished(RowIdentity identity, String columnName, Object value, boolean updated,
                              boolean rowVisible, boolean rowMissing, String errorMessage);

        void onDeleteFinished(int requested, int deleted, String errorMessage);

        void onInsertFinished(String errorMessage);

        void onDataChanged();

        /**
         * Called after a cell update completes. The default refreshes the grid; owners may
         * apply the committed value in place when the edit cannot change ordering/filtering.
         */
        default void onCellUpdated(RowIdentity identity, String columnName, Object value, boolean updated,
                                   boolean rowVisible, boolean rowMissing, String errorMessage) {
            onDataChanged();
        }

        /**
         * Overload carrying the exact workspace generation produced by this edit, or {@code -1}
         * when no data changed. Defaults to the legacy callback for existing listeners.
         */
        default void onCellUpdated(RowIdentity identity, String columnName, Object value, boolean updated,
                                   boolean rowVisible, boolean rowMissing, String errorMessage,
                                   long workspaceGeneration) {
            onCellUpdated(identity, columnName, value, updated, rowVisible, rowMissing, errorMessage);
        }
    }

    private final Workspace workspace;
    private final TableMeta meta;
    private final Listener listener;
    private final Consumer<Runnable> dispatcher;
    private final Supplier<FilterSet> currentFilters;
    private final Object pendingLock = new Object();
    private final Set<String> pendingCells = new HashSet<>();
    private int pendingCount;

    public EditCoordinator(Workspace workspace, TableMeta meta, Listener listener,
                           Consumer<Runnable> dispatcher, Supplier<FilterSet> currentFilters) {
        this.workspace = workspace;
        this.meta = meta;
        this.listener = listener;
        this.dispatcher = dispatcher == null ? Runnable::run : dispatcher;
        this.currentFilters = currentFilters == null ? FilterSet::empty : currentFilters;
    }

    public int pendingCount() {
        synchronized (pendingLock) {
            return pendingCount;
        }
    }

    public boolean isCellPending(RowIdentity identity, String columnName) {
        synchronized (pendingLock) {
            return pendingCells.contains(cellKey(identity, columnName));
        }
    }

    /** Submits a typed cell update. Returns false if the column is read-only or already pending. */
    public boolean submitUpdate(RowIdentity identity, ColumnMeta column, Object typedValue) {
        ColumnMeta actual = meta.column(column.name());
        String key = cellKey(identity, column.name());
        if (actual == null || !actual.isEditable()) {
            dispatch(() -> listener.onUpdateFinished(identity, column.name(), typedValue, false, false, false,
                    "Column \"" + column.name() + "\" is read-only"));
            return false;
        }
        if (!beginUpdate(key)) {
            dispatch(() -> listener.onUpdateFinished(identity, column.name(), typedValue, false, false, false,
                    "This cell already has a pending edit"));
            return false;
        }
        dispatch(() -> listener.onPendingCell(identity, column.name(), typedValue));
        FilterSet filters = currentFilters.get();
        try {
            workspace.submitLong(() -> {
                String error = null;
                boolean updated = false;
                boolean visible = false;
                boolean rowMissing = false;
                Object committedValue = typedValue;
                long editGeneration = -1;
                try {
                    EditService.UpdateOutcome outcome = workspace.withConnection(connection ->
                            EditService.update(connection, meta, actual, typedValue, identity, filters));
                    updated = outcome.updated();
                    visible = outcome.rowVisibleAfterUpdate();
                    if (updated) {
                        committedValue = outcome.storedValue();
                        workspace.markDirty();
                        editGeneration = workspace.bumpGeneration();
                    } else {
                        rowMissing = true;
                        error = "Row no longer exists; refreshing";
                    }
                } catch (RuntimeException e) {
                    error = "Could not update \"" + actual.name() + "\": " + messageOf(e);
                }
                final boolean wasUpdated = updated;
                final boolean visibleAfter = visible;
                final boolean missing = rowMissing;
                final String failure = error;
                final Object callbackValue = committedValue;
                final long callbackGeneration = editGeneration;
                dispatch(() -> {
                    try {
                        listener.onUpdateFinished(identity, actual.name(), callbackValue, wasUpdated, visibleAfter,
                                missing, failure);
                        listener.onCellUpdated(identity, actual.name(), callbackValue, wasUpdated, visibleAfter,
                                missing, failure, callbackGeneration);
                    } finally {
                        endUpdate(key);
                    }
                });
                return null;
            });
        } catch (RejectedExecutionException | net.weichware.jtable.storage.StorageException e) {
            endUpdate(key);
            String error = "Could not start update: " + messageOf(e);
            dispatch(() -> {
                listener.onUpdateFinished(identity, column.name(), typedValue, false, false, false, error);
                listener.onCellUpdated(identity, column.name(), typedValue, false, false, false, error, -1);
            });
            return false;
        }
        return true;
    }

    /** Submits deletion of the selected row identities (no confirmation). */
    public boolean submitDelete(List<RowIdentity> identities) {
        List<RowIdentity> rows = identities == null ? List.of() : List.copyOf(identities);
        if (rows.isEmpty()) {
            dispatch(() -> listener.onDeleteFinished(0, 0, "No rows selected"));
            return false;
        }
        beginOperation();
        try {
            workspace.submitLong(() -> {
                int deleted = 0;
                String error = null;
                try {
                    deleted = workspace.withConnection(connection ->
                            deleteInTransaction(connection, rows));
                    if (deleted > 0) {
                        workspace.markDirty();
                        workspace.bumpGeneration();
                    }
                } catch (RuntimeException e) {
                    error = "Could not delete rows: " + messageOf(e);
                }
                final int deletedCount = deleted;
                final String failure = error;
                dispatch(() -> {
                    try {
                        if (failure == null && deletedCount == 0 && rows.size() > 0) {
                            listener.onDeleteFinished(rows.size(), 0, "Selected rows no longer exist; refreshing");
                        } else {
                            listener.onDeleteFinished(rows.size(), deletedCount, failure);
                        }
                        listener.onDataChanged();
                    } finally {
                        endOperation();
                    }
                });
                return null;
            });
        } catch (RejectedExecutionException | net.weichware.jtable.storage.StorageException e) {
            endOperation();
            String error = "Could not start delete: " + messageOf(e);
            dispatch(() -> listener.onDeleteFinished(rows.size(), 0, error));
            return false;
        }
        return true;
    }

    private int deleteInTransaction(Connection connection, List<RowIdentity> rows) throws SQLException {
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            int deleted = 0;
            for (RowIdentity identity : rows) {
                deleted += EditService.delete(connection, meta, identity);
            }
            connection.commit();
            return deleted;
        } catch (SQLException | RuntimeException e) {
            try {
                connection.rollback();
            } catch (SQLException rollbackFailure) {
                e.addSuppressed(rollbackFailure);
            }
            throw e;
        } finally {
            try {
                connection.setAutoCommit(autoCommit);
            } catch (SQLException ignored) {
                // best effort
            }
        }
    }

    /** Submits an insert built from default values / required-values dialog values. */
    public boolean submitInsert(Map<String, Object> values) {
        beginOperation();
        try {
            workspace.submitLong(() -> {
                String error = null;
                try {
                    workspace.withConnection(connection -> EditService.insert(connection, meta, values));
                    workspace.markDirty();
                    workspace.bumpGeneration();
                } catch (RuntimeException e) {
                    error = "Could not add row: " + messageOf(e);
                }
                final String failure = error;
                dispatch(() -> {
                    try {
                        listener.onInsertFinished(failure);
                        if (failure == null) {
                            listener.onDataChanged();
                        }
                    } finally {
                        endOperation();
                    }
                });
                return null;
            });
        } catch (RejectedExecutionException | net.weichware.jtable.storage.StorageException e) {
            endOperation();
            dispatch(() -> listener.onInsertFinished("Could not start insert: " + messageOf(e)));
            return false;
        }
        return true;
    }

    /** Waits until all submitted edit operations have finished (tests/lifecycle helper). */
    public boolean awaitIdle(long timeoutMillis) {
        long deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
        while (pendingCount() > 0 && System.nanoTime() < deadline) {
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return pendingCount() == 0;
            }
        }
        return pendingCount() == 0;
    }

    private boolean beginUpdate(String key) {
        int count;
        synchronized (pendingLock) {
            if (pendingCells.contains(key)) {
                return false;
            }
            pendingCells.add(key);
            pendingCount++;
            count = pendingCount;
        }
        int finalCount = count;
        dispatch(() -> listener.onPendingChanged(finalCount));
        return true;
    }

    private void endUpdate(String key) {
        int count;
        synchronized (pendingLock) {
            pendingCells.remove(key);
            if (pendingCount > 0) {
                pendingCount--;
            }
            count = pendingCount;
        }
        int finalCount = count;
        dispatch(() -> listener.onPendingChanged(finalCount));
    }

    private void beginOperation() {
        int count;
        synchronized (pendingLock) {
            pendingCount++;
            count = pendingCount;
        }
        int finalCount = count;
        dispatch(() -> listener.onPendingChanged(finalCount));
    }

    private void endOperation() {
        int count;
        synchronized (pendingLock) {
            if (pendingCount > 0) {
                pendingCount--;
            }
            count = pendingCount;
        }
        int finalCount = count;
        dispatch(() -> listener.onPendingChanged(finalCount));
    }

    private static String cellKey(RowIdentity identity, String column) {
        return identity.stableKey() + "\u001d" + column;
    }

    private void dispatch(Runnable runnable) {
        dispatcher.accept(runnable);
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
