package net.weichware.jtable.io;

import net.weichware.jtable.query.SqlStatementSplitter;
import net.weichware.jtable.query.TransactionControl;
import net.weichware.jtable.storage.Workspace;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * Executes an imported H2 SQL script statement-by-statement. DML is wrapped in a
 * transaction and rolled back on failure; H2 DDL commits implicitly, so a failure after
 * any statement succeeded can leave partial state in the working copy. The result reports
 * exactly how far execution progressed, whether partial state may exist, and any
 * destructive-SQL workspace recovery. Cancellation interrupts the active JDBC statement.
 */
public final class SqlImportService {

    @FunctionalInterface
    public interface ProgressListener {
        void onProgress(long statementsExecuted);
    }

    public record StatementResult(int number, int offset, String sql, boolean success,
                                  long updateCount, String error) {
    }

    public record ImportResult(List<StatementResult> statements, boolean success, boolean partialState,
                               int executedCount, int failedNumber, int failedOffset,
                               String errorMessage, long elapsedMillis,
                               Workspace.SqlRecovery recovery, boolean recoveryFailed) {
        public ImportResult {
            statements = statements == null ? List.of() : List.copyOf(statements);
            recovery = recovery == null ? Workspace.SqlRecovery.NONE : recovery;
        }

        public ImportResult(List<StatementResult> statements, boolean success, boolean partialState,
                            int executedCount, int failedNumber, int failedOffset,
                            String errorMessage, long elapsedMillis) {
            this(statements, success, partialState, executedCount, failedNumber, failedOffset, errorMessage,
                    elapsedMillis, Workspace.SqlRecovery.NONE, false);
        }
    }

    private static final Set<String> READ_ONLY = Set.of("SELECT", "WITH", "TABLE", "VALUES",
            "EXPLAIN", "SHOW", "DESCRIBE", "HELP");

    private SqlImportService() {
    }

    public static String readScript(java.nio.file.Path file) {
        if (file == null) {
            throw new CsvImportException("No SQL script selected");
        }
        try {
            String text = java.nio.file.Files.readString(file, java.nio.charset.StandardCharsets.UTF_8);
            if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
                text = text.substring(1);
            }
            return text;
        } catch (java.io.IOException e) {
            throw new CsvImportException("Could not read SQL script " + file + ": " + e.getMessage(), e);
        }
    }

    /** Reads only a bounded preview of the script without loading a large file on the caller thread. */
    public static String readScriptPreview(java.nio.file.Path file, int maxBytes) {
        if (file == null) {
            return "";
        }
        int limit = Math.max(1, maxBytes);
        try (java.io.InputStream in = java.nio.file.Files.newInputStream(file)) {
            byte[] bytes = in.readNBytes(limit);
            String text = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
            if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
                text = text.substring(1);
            }
            return text;
        } catch (java.io.IOException e) {
            return "(could not read preview: " + e.getMessage() + ")";
        }
    }

    private static final class ImportAbort extends RuntimeException {
        final boolean cancelled;
        final int number;
        final int offset;
        final String sql;
        final boolean recorded;

        ImportAbort(Throwable cause, boolean cancelled, int number, int offset, String sql, boolean recorded) {
            super(cause == null ? new CsvImportCancelledException() : cause);
            this.cancelled = cancelled;
            this.number = number;
            this.offset = offset;
            this.sql = sql;
            this.recorded = recorded;
        }
    }

    public static ImportResult execute(Workspace workspace, String script, ProgressListener progress,
                                       BooleanSupplier cancelled) {
        long started = System.nanoTime();
        List<SqlStatementSplitter.Statement> parsed;
        try {
            parsed = SqlStatementSplitter.split(script == null ? "" : script);
        } catch (SqlStatementSplitter.SqlSplitException e) {
            return new ImportResult(List.of(), false, false, 0, 1, e.offset(), e.getMessage(),
                    elapsedMillis(started));
        }
        if (parsed.isEmpty()) {
            return new ImportResult(List.of(), true, false, 0, 0, 0, null, elapsedMillis(started));
        }
        if (workspace.isMemory()) {
            try {
                workspace.promoteToFile();
            } catch (RuntimeException e) {
                return new ImportResult(List.of(), false, false, 0, 1, parsed.get(0).offset(),
                        "Could not promote project before SQL import: " + messageOf(e),
                        elapsedMillis(started));
            }
        }
        List<StatementResult> results = new ArrayList<>();
        boolean[] success = {false};
        boolean[] cancelledFlag = {false};
        boolean[] dataChanging = {false};
        int[] executed = {0};
        boolean[] shutdownExecuted = {false};
        boolean[] dropAllFilesExecuted = {false};
        int[] failedNumber = {0};
        int[] failedOffset = {0};
        String[] failureMessage = {null};

        try {
            workspace.withConnection(connection -> {
                boolean autoCommit = connection.getAutoCommit();
                connection.setAutoCommit(false);
                final java.util.concurrent.atomic.AtomicReference<Statement> active =
                        new java.util.concurrent.atomic.AtomicReference<>();
                final AtomicBoolean watcherDone = new AtomicBoolean(false);
                Thread watcher = null;
                if (cancelled != null) {
                    watcher = new Thread(() -> {
                        while (!watcherDone.get() && !Thread.currentThread().isInterrupted()) {
                            if (cancelled.getAsBoolean()) {
                                Statement current = active.get();
                                if (current != null) {
                                    try {
                                        current.cancel();
                                    } catch (SQLException | RuntimeException ignored) {
                                        // statement may already be closed
                                    }
                                }
                            }
                            try {
                                Thread.sleep(25);
                            } catch (InterruptedException e) {
                                return;
                            }
                        }
                    }, "jt-sql-import-cancel");
                    watcher.setDaemon(true);
                    watcher.start();
                }
                try {
                    SqlImportService.StatementHolder last = new SqlImportService.StatementHolder();
                    for (SqlStatementSplitter.Statement statement : parsed) {
                        if (isCancelled(cancelled)) {
                            results.add(new StatementResult(statement.number(), statement.offset(),
                                    statement.sql(), false, -1, "Import cancelled"));
                            cancelledFlag[0] = true;
                            throw new ImportAbort(new CsvImportCancelledException(), true,
                                    statement.number(), statement.offset(), statement.sql(), true);
                        }
                        if (TransactionControl.isRejected(statement.sql())) {
                            String message = "Transaction control statements are not supported in SQL import "
                                    + "(statement " + statement.number() + ", offset " + statement.offset() + ")";
                            results.add(new StatementResult(statement.number(), statement.offset(),
                                    statement.sql(), false, -1, message));
                            throw new ImportAbort(new CsvImportException(message), false,
                                    statement.number(), statement.offset(), statement.sql(), true);
                        }
                        Statement jdbc = null;
                        try {
                            jdbc = connection.createStatement();
                            active.set(jdbc);
                            if (isCancelled(cancelled)) {
                                results.add(new StatementResult(statement.number(), statement.offset(),
                                        statement.sql(), false, -1, "Import cancelled"));
                                cancelledFlag[0] = true;
                                throw new ImportAbort(new CsvImportCancelledException(), true,
                                        statement.number(), statement.offset(), statement.sql(), true);
                            }
                            boolean hasResult = jdbc.execute(statement.sql());
                            long updateCount = -1;
                            if (hasResult) {
                                try (ResultSet ignored = jdbc.getResultSet()) {
                                    // Result sets from an import script are discarded.
                                }
                            } else {
                                try {
                                    updateCount = jdbc.getUpdateCount();
                                } catch (SQLException closedByShutdown) {
                                    if (!isShutdown(statement.sql())) {
                                        throw closedByShutdown;
                                    }
                                }
                            }
                            results.add(new StatementResult(statement.number(), statement.offset(),
                                    statement.sql(), true, updateCount, null));
                            last.set(statement);
                            executed[0]++;
                            if (!isReadOnly(statement.sql())) {
                                dataChanging[0] = true;
                            }
                            if (isShutdown(statement.sql())) {
                                shutdownExecuted[0] = true;
                            }
                            if (isDropAllDeleteFiles(statement.sql())) {
                                dropAllFilesExecuted[0] = true;
                            }
                            if (progress != null) {
                                progress.onProgress(executed[0]);
                            }
                        } catch (SQLException e) {
                            if (cancelledFlag[0] || isCancelled(cancelled)) {
                                results.add(new StatementResult(statement.number(), statement.offset(),
                                        statement.sql(), false, -1, "Import cancelled"));
                                cancelledFlag[0] = true;
                                throw new ImportAbort(new CsvImportCancelledException(), true,
                                        statement.number(), statement.offset(), statement.sql(), true);
                            }
                            results.add(new StatementResult(statement.number(), statement.offset(),
                                    statement.sql(), false, -1, e.getMessage()));
                            throw new ImportAbort(e, false, statement.number(), statement.offset(),
                                    statement.sql(), true);
                        } finally {
                            active.set(null);
                            if (jdbc != null) {
                                try {
                                    jdbc.close();
                                } catch (SQLException ignored) {
                                    // H2 may have closed the connection/statement on SHUTDOWN/DROP ALL
                                }
                            }
                        }
                    }
                    if (isCancelled(cancelled)) {
                        SqlStatementSplitter.Statement lastStatement = parsed.get(parsed.size() - 1);
                        results.add(new StatementResult(lastStatement.number(), lastStatement.offset(),
                                lastStatement.sql(), false, -1, "Import cancelled"));
                        cancelledFlag[0] = true;
                        throw new ImportAbort(new CsvImportCancelledException(), true,
                                lastStatement.number(), lastStatement.offset(), lastStatement.sql(), true);
                    }
                    try {
                        connection.commit();
                    } catch (SQLException commitFailure) {
                        if (!shutdownExecuted[0] && !dropAllFilesExecuted[0]) {
                            SqlStatementSplitter.Statement lastStatement = last.get();
                            if (lastStatement == null) {
                                lastStatement = parsed.get(0);
                            }
                            results.add(new StatementResult(lastStatement.number(), lastStatement.offset(),
                                    lastStatement.sql(), false, -1, commitFailure.getMessage()));
                            throw new ImportAbort(commitFailure, false, lastStatement.number(),
                                    lastStatement.offset(), lastStatement.sql(), true);
                        }
                        // SHUTDOWN / DROP ALL OBJECTS DELETE FILES closed or discarded the DB;
                        // workspace recovery below reopens/recreates it.
                    }
                    success[0] = true;
                } catch (ImportAbort abort) {
                    try {
                        connection.rollback();
                    } catch (SQLException rollbackFailure) {
                        if (!shutdownExecuted[0] && !dropAllFilesExecuted[0]) {
                            abort.addSuppressed(rollbackFailure);
                        }
                    }
                    if (!abort.recorded) {
                        results.add(new StatementResult(abort.number, abort.offset, abort.sql, false, -1,
                                messageOf(abort.getCause())));
                    }
                    throw abort;
                } finally {
                    watcherDone.set(true);
                    if (watcher != null) {
                        watcher.interrupt();
                    }
                    try {
                        connection.setAutoCommit(autoCommit);
                    } catch (SQLException ignored) {
                        // connection may be closed after destructive statements
                    }
                }
                return null;
            });
        } catch (ImportAbort abort) {
            cancelledFlag[0] = cancelledFlag[0] || abort.cancelled;
            failedNumber[0] = abort.number;
            failedOffset[0] = abort.offset;
            if (results.isEmpty() || (results.get(results.size() - 1).success()
                    && results.get(results.size() - 1).number() == abort.number)) {
                // Ensure the failure is represented even if it occurred outside statement execution.
                boolean lastFailed = !results.isEmpty() && !results.get(results.size() - 1).success()
                        && results.get(results.size() - 1).number() == abort.number;
                if (!lastFailed && abort.recorded) {
                    // already recorded by the statement catch
                } else if (!lastFailed) {
                    results.add(new StatementResult(abort.number, abort.offset, abort.sql, false, -1,
                            messageOf(abort.getCause())));
                }
            }
            failureMessage[0] = cancelledFlag[0] ? "Import cancelled"
                    : (abort.getCause() == null ? "Import failed" : messageOf(abort.getCause()));
        } catch (RuntimeException e) {
            failedNumber[0] = results.isEmpty() ? parsed.get(0).number() : results.get(results.size() - 1).number();
            failedOffset[0] = results.isEmpty() ? parsed.get(0).offset() : results.get(results.size() - 1).offset();
            failureMessage[0] = "SQL import failed: " + messageOf(e);
        }

        boolean partialState = executed[0] > 0 && !success[0];
        Workspace.SqlRecovery recovery = Workspace.SqlRecovery.NONE;
        boolean recoveryFailed = false;
        try {
            recovery = workspace.recoverAfterSql(shutdownExecuted[0], dropAllFilesExecuted[0]);
        } catch (RuntimeException e) {
            recoveryFailed = true;
            recovery = new Workspace.SqlRecovery(false, false, false, false, false);
            if (success[0]) {
                success[0] = false;
                partialState = true;
                failedNumber[0] = parsed.size();
                failedOffset[0] = parsed.get(parsed.size() - 1).offset();
                failureMessage[0] = "Workspace recovery failed after SQL import: " + messageOf(e);
            } else {
                failureMessage[0] = (failureMessage[0] == null ? "SQL import failed" : failureMessage[0])
                        + "; workspace recovery failed: " + messageOf(e);
            }
        }
        if (dataChanging[0] && (success[0] || partialState)) {
            workspace.markDirty();
            workspace.bumpGeneration();
        } else if (recovery.changed()) {
            workspace.bumpGeneration();
        }
        if (failureMessage[0] != null && !cancelledFlag[0] && failureMessage[0].equals("Import failed")) {
            failureMessage[0] = results.isEmpty() ? "Import failed"
                    : results.get(results.size() - 1).error();
        }
        return new ImportResult(results, success[0], partialState, executed[0], failedNumber[0],
                failedOffset[0], failureMessage[0], elapsedMillis(started), recovery, recoveryFailed);
    }

    private static final class StatementHolder {
        private SqlStatementSplitter.Statement statement;

        void set(SqlStatementSplitter.Statement value) {
            statement = value;
        }

        SqlStatementSplitter.Statement get() {
            return statement;
        }
    }

    private static boolean isCancelled(BooleanSupplier cancelled) {
        return (cancelled != null && cancelled.getAsBoolean()) || Thread.currentThread().isInterrupted();
    }

    private static boolean isReadOnly(String sql) {
        List<String> tokens = TransactionControl.leadingTokens(sql == null ? "" : sql, 4);
        if (tokens.isEmpty()) {
            return false;
        }
        String keyword = tokens.get(0).toUpperCase(Locale.ROOT);
        if (!READ_ONLY.contains(keyword)) {
            return false;
        }
        if ("EXPLAIN".equals(keyword) && tokens.size() >= 3 && "ANALYZE".equals(tokens.get(1))) {
            return READ_ONLY.contains(tokens.get(2).toUpperCase(Locale.ROOT));
        }
        return true;
    }

    private static boolean isShutdown(String sql) {
        List<String> tokens = TransactionControl.leadingTokens(sql == null ? "" : sql, 1);
        return !tokens.isEmpty() && "SHUTDOWN".equals(tokens.get(0).toUpperCase(Locale.ROOT));
    }

    private static boolean isDropAllDeleteFiles(String sql) {
        List<String> tokens = TransactionControl.leadingTokens(sql == null ? "" : sql, 5);
        return tokens.size() >= 5 && tokens.get(0).equalsIgnoreCase("DROP")
                && tokens.get(1).equalsIgnoreCase("ALL")
                && tokens.get(2).equalsIgnoreCase("OBJECTS")
                && tokens.get(3).equalsIgnoreCase("DELETE")
                && tokens.get(4).equalsIgnoreCase("FILES");
    }

    private static long elapsedMillis(long startNanos) {
        return Math.max(0, (System.nanoTime() - startNanos) / 1_000_000L);
    }

    private static String messageOf(Throwable error) {
        Throwable current = error;
        while (current != null && current.getCause() != null
                && (current.getMessage() == null || current.getMessage().isBlank())) {
            current = current.getCause();
        }
        if (current == null) {
            return "Import failed";
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }
}
