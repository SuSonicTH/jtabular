package net.weichware.jtable.grid;

import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.CancellationException;

/**
 * Cooperative cancellation handle for a running JDBC statement. H2 does not tolerate
 * interrupting a thread while a query is active, so long grid queries are cancelled through
 * {@link Statement#cancel()} instead.
 */
public final class QueryCancel {

    private volatile boolean cancelled;
    private volatile Statement activeStatement;

    public void cancel() {
        cancelled = true;
        Statement statement = activeStatement;
        if (statement != null) {
            cancelStatement(statement);
        }
    }

    public boolean isCancelled() {
        return cancelled;
    }

    public void register(Statement statement) {
        activeStatement = statement;
        if (cancelled) {
            cancelStatement(statement);
        }
    }

    public void clear(Statement statement) {
        if (activeStatement == statement) {
            activeStatement = null;
        }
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
            if (cancelled) {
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
