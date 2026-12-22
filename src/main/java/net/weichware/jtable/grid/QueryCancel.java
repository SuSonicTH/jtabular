package net.weichware.jtable.grid;

import java.sql.SQLException;
import java.sql.Statement;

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

    private static void cancelStatement(Statement statement) {
        try {
            statement.cancel();
        } catch (SQLException | RuntimeException ignored) {
            // Statement may already have finished or been closed.
        }
    }
}
