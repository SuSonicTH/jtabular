package net.weichware.jtable.diff;

import net.weichware.jtable.grid.QueryCancel;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.query.ResultStorage;
import net.weichware.jtable.storage.SqlIdentifiers;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Read-only comparison result backed by one workspace session and session-local temporary
 * tables. Supports summary, filtered counts and ordered paging. Disposal cancels active
 * statements and closes the session off the EDT.
 */
public final class DiffResultSession {

    private final Workspace.Session session;
    private final String resultTable;
    private final List<DiffDisplayColumn> displayColumns;
    private final List<ResultStorage.StorageColumn> leftStorage;
    private final List<ResultStorage.StorageColumn> rightStorage;
    private final DiffConfig config;
    private final DiffSummary summary;
    private final long workspaceGeneration;
    private final AtomicInteger activeOperations = new AtomicInteger();
    private final Object closeLock = new Object();
    private volatile boolean closeRequested;
    private volatile boolean sessionClosed;
    private final List<DiffCancellation> activeCancellations = new java.util.concurrent.CopyOnWriteArrayList<>();

    public DiffResultSession(Workspace.Session session, String resultTable,
                             List<DiffDisplayColumn> displayColumns,
                             List<ResultStorage.StorageColumn> leftStorage,
                             List<ResultStorage.StorageColumn> rightStorage,
                             DiffConfig config, DiffSummary summary, long workspaceGeneration) {
        this.session = session;
        this.resultTable = resultTable;
        this.displayColumns = List.copyOf(displayColumns);
        this.leftStorage = List.copyOf(leftStorage);
        this.rightStorage = List.copyOf(rightStorage);
        this.config = config;
        this.summary = summary;
        this.workspaceGeneration = workspaceGeneration;
    }

    public DiffConfig config() {
        return config;
    }

    public List<DiffDisplayColumn> displayColumns() {
        return displayColumns;
    }

    public DiffSummary summary() {
        return summary;
    }

    public long workspaceGeneration() {
        return workspaceGeneration;
    }

    public boolean isCloseRequested() {
        return closeRequested;
    }

    public boolean isClosed() {
        return sessionClosed || session.isClosed();
    }

    public long count(DiffFilter filter) {
        return count(filter, new DiffCancellation());
    }

    public long count(DiffFilter filter, DiffCancellation cancellation) {
        DiffCancellation cancel = cancellation == null ? new DiffCancellation() : cancellation;
        beginOperation(cancel);
        try {
            return session.execute(connection -> {
                ensureOpen(cancel);
                try (PreparedStatement ps = connection.prepareStatement(
                        "SELECT COUNT(*) FROM " + SqlIdentifiers.quote(resultTable) + whereClause(filter))) {
                    return cancel.run(ps, () -> {
                        try (ResultSet rs = ps.executeQuery()) {
                            rs.next();
                            return rs.getLong(1);
                        }
                    });
                } catch (SQLException e) {
                    if (cancel.isCancelled() || closeRequested) {
                        throw new CancellationException("Diff count cancelled");
                    }
                    throw new StorageException("Could not count diff rows: " + e.getMessage(), e);
                }
            });
        } finally {
            endOperation(cancel);
        }
    }

    public DiffPage fetch(DiffFilter filter, long offset, int limit) {
        return fetch(filter, offset, limit, new DiffCancellation());
    }

    public DiffPage fetch(DiffFilter filter, long offset, int limit, DiffCancellation cancellation) {
        DiffFilter effectiveFilter = filter == null ? DiffFilter.ALL : filter;
        DiffCancellation cancel = cancellation == null ? new DiffCancellation() : cancellation;
        long safeOffset = Math.max(0, offset);
        int safeLimit = Math.max(0, limit);
        beginOperation(cancel);
        try {
            List<DiffRow> rows = session.execute(connection -> {
                ensureOpen(cancel);
                List<DiffRow> result = new ArrayList<>(Math.min(safeLimit, 512));
                if (safeLimit == 0) {
                    return result;
                }
                String sql = "SELECT row_seq, row_state, diff_flags, left_present, right_present, "
                        + valueColumnList() + " FROM " + SqlIdentifiers.quote(resultTable)
                        + whereClause(effectiveFilter) + " ORDER BY row_seq LIMIT ? OFFSET ?";
                try (PreparedStatement ps = connection.prepareStatement(sql)) {
                    ps.setInt(1, safeLimit);
                    ps.setLong(2, safeOffset);
                    return cancel.run(ps, () -> {
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                result.add(readRow(rs));
                            }
                            return result;
                        }
                    });
                } catch (SQLException e) {
                    if (cancel.isCancelled() || closeRequested) {
                        throw new CancellationException("Diff fetch cancelled");
                    }
                    throw new StorageException("Could not fetch diff rows: " + e.getMessage(), e);
                }
            });
            long total = count(effectiveFilter, cancel);
            return new DiffPage(rows, safeOffset, total, effectiveFilter);
        } finally {
            endOperation(cancel);
        }
    }

    public DiffPage fetchPage(DiffFilter filter, long offset, int limit) {
        return fetch(filter, offset, limit);
    }

    public DiffPage fetchPage(DiffFilter filter, long offset, int limit, DiffCancellation cancellation) {
        return fetch(filter, offset, limit, cancellation);
    }

    private void ensureOpen(DiffCancellation cancel) {
        if (cancel.isCancelled() || closeRequested) {
            cancel.cancel();
            throw new CancellationException("Diff session is closing or cancelled");
        }
    }

    private String valueColumnList() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < displayColumns.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(SqlIdentifiers.quote("l" + i)).append(", ").append(SqlIdentifiers.quote("r" + i));
        }
        return sb.toString();
    }

    private DiffRow readRow(ResultSet rs) throws SQLException {
        long rowSeq = rs.getLong(1);
        DiffRowState state = DiffRowState.valueOf(rs.getString(2));
        String diffFlags = rs.getString(3);
        String leftPresent = rs.getString(4);
        String rightPresent = rs.getString(5);
        int offset = 6;
        List<DiffCell> cells = new ArrayList<>(displayColumns.size());
        for (int i = 0; i < displayColumns.size(); i++) {
            Object left = ResultStorage.readValue(rs, offset, leftStorage.get(i));
            Object right = ResultStorage.readValue(rs, offset + 1, rightStorage.get(i));
            offset += 2;
            boolean colLeft = leftPresent != null && i < leftPresent.length() && leftPresent.charAt(i) == '1';
            boolean colRight = rightPresent != null && i < rightPresent.length() && rightPresent.charAt(i) == '1';
            boolean rowLeft = state != DiffRowState.ADDED;
            boolean rowRight = state != DiffRowState.REMOVED;
            boolean lp = rowLeft && colLeft;
            boolean rp = rowRight && colRight;
            boolean different = diffFlags != null && i < diffFlags.length() && diffFlags.charAt(i) == '1';
            cells.add(new DiffCell(lp ? left : null, rp ? right : null, lp, rp, different));
        }
        return new DiffRow(rowSeq, state, cells);
    }

    private static String whereClause(DiffFilter filter) {
        if (filter == null || filter == DiffFilter.ALL) {
            return "";
        }
        return switch (filter) {
            case ADDED -> " WHERE row_state = 'ADDED'";
            case REMOVED -> " WHERE row_state = 'REMOVED'";
            case CHANGED -> " WHERE row_state = 'CHANGED'";
            case NON_MATCHING -> " WHERE row_state IN ('ADDED', 'REMOVED')";
            case ALL -> "";
        };
    }

    private void beginOperation(DiffCancellation cancel) {
        synchronized (closeLock) {
            if (closeRequested) {
                throw new CancellationException("Diff session is closed");
            }
            activeOperations.incrementAndGet();
            activeCancellations.add(cancel);
        }
    }

    private void endOperation(DiffCancellation cancel) {
        activeCancellations.remove(cancel);
        boolean shouldClose;
        synchronized (closeLock) {
            int remaining = activeOperations.decrementAndGet();
            shouldClose = closeRequested && remaining == 0;
        }
        if (shouldClose) {
            closeSessionNow();
        }
    }

    /** Requests disposal: cancels active statements and closes off-EDT when no query is active. */
    public void dispose() {
        boolean shouldClose;
        synchronized (closeLock) {
            closeRequested = true;
            shouldClose = activeOperations.get() == 0;
        }
        for (DiffCancellation cancel : activeCancellations) {
            cancel.cancel();
        }
        if (shouldClose) {
            Thread closer = new Thread(this::closeSessionNow, "jt-diff-close");
            closer.setDaemon(true);
            closer.start();
        }
    }

    public void close() {
        dispose();
    }

    private void closeSessionNow() {
        synchronized (closeLock) {
            if (sessionClosed) {
                return;
            }
            if (activeOperations.get() > 0) {
                return;
            }
            sessionClosed = true;
        }
        session.close();
    }
}
