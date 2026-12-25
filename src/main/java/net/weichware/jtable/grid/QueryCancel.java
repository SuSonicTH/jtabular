package net.weichware.jtable.grid;

import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Cooperative cancellation handle for a running JDBC statement. H2 does not tolerate
 * interrupting a thread while a query is active, so long grid queries are cancelled through
 * {@link Statement#cancel()} instead.
 */
public final class QueryCancel {

    private volatile boolean cancelled;
    private final java.util.function.BooleanSupplier external;
    private final Set<Statement> activeStatements = ConcurrentHashMap.newKeySet();
    private final Object listenerLock = new Object();
    private final Set<Runnable> cancelListeners = new java.util.LinkedHashSet<>();

    public QueryCancel() {
        this(null);
    }

    /** Creates a cancel handle that also observes an external cancellation flag. */
    public QueryCancel(java.util.function.BooleanSupplier external) {
        this.external = external;
    }

    public void cancel() {
        List<Runnable> listeners;
        synchronized (listenerLock) {
            cancelled = true;
            listeners = new ArrayList<>(cancelListeners);
            cancelListeners.clear();
        }
        for (Statement statement : activeStatements) {
            cancelStatement(statement);
        }
        for (Runnable listener : listeners) {
            invokeCancelListener(listener);
        }
    }

    /** Registers a best-effort callback run on cancellation; returns an unregister handle. */
    Runnable addCancelListener(Runnable listener) {
        if (listener == null) {
            return () -> {
            };
        }
        boolean alreadyCancelled;
        synchronized (listenerLock) {
            alreadyCancelled = cancelled;
            if (!alreadyCancelled) {
                cancelListeners.add(listener);
            }
        }
        if (alreadyCancelled) {
            invokeCancelListener(listener);
            return () -> {
            };
        }
        return () -> {
            synchronized (listenerLock) {
                cancelListeners.remove(listener);
            }
        };
    }

    private static void invokeCancelListener(Runnable listener) {
        try {
            listener.run();
        } catch (RuntimeException ignored) {
            // Cancellation notification is best effort.
        }
    }

    public boolean isCancelled() {
        return cancelled || (external != null && external.getAsBoolean());
    }

    public void register(Statement statement) {
        activeStatements.add(statement);
        if (cancelled) {
            cancelStatement(statement);
        }
    }

    public void clear(Statement statement) {
        activeStatements.remove(statement);
    }

    @FunctionalInterface
    public interface SqlOperation<T> {
        T run() throws SQLException;
    }

    /**
     * Registers the statement and runs one JDBC operation only if cancellation has not
     * already been requested. Re-checking immediately before the call closes the gap where a
     * cancel could arrive after registration but before execution starts.
     */
    public <T> T run(Statement statement, SqlOperation<T> operation) throws SQLException {
        register(statement);
        try {
            if (isCancelled()) {
                cancelStatement(statement);
                throw new CancellationException("Materialization cancelled");
            }
            return operation.run();
        } finally {
            clear(statement);
        }
    }

    private static void cancelStatement(Statement statement) {
        try {
            statement.cancel();
        } catch (SQLException | RuntimeException ignored) {
            // Statement may already have finished or been closed.
        }
    }
}
