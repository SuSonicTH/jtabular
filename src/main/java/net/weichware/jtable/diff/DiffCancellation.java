package net.weichware.jtable.diff;

import net.weichware.jtable.grid.QueryCancel;

import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * Cancellation handle for long diff JDBC work. Sets a flag and calls
 * {@link Statement#cancel()} on registered statements; it never interrupts H2 query threads.
 */
public final class DiffCancellation {

    private final QueryCancel handle;
    private final BooleanSupplier external;

    public DiffCancellation() {
        this(null);
    }

    public DiffCancellation(BooleanSupplier external) {
        this.external = external;
        this.handle = new QueryCancel(external);
    }

    public boolean isCancelled() {
        return handle.isCancelled();
    }

    public void cancel() {
        handle.cancel();
    }

    /** Throws CancellationException when cancellation was requested (cancels active statements). */
    public void check() {
        if (isCancelled()) {
            if (!handle.isCancelled()) {
                return;
            }
            handle.cancel();
            throw new DiffCancelledException();
        }
    }

    public void register(Statement statement) {
        handle.register(statement);
    }

    public void clear(Statement statement) {
        handle.clear(statement);
    }

    public <T> T run(Statement statement, QueryCancel.SqlOperation<T> operation) throws SQLException {
        return handle.run(statement, operation);
    }

    /** Signals cooperative cancellation; extends CancellationException for conventional catching. */
    public static final class DiffCancelledException extends CancellationException {
        public DiffCancelledException() {
            super("Diff operation cancelled");
        }
    }
}
