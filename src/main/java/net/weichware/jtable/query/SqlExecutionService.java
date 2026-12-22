package net.weichware.jtable.query;

import net.weichware.jtable.grid.ResultSource;
import net.weichware.jtable.query.SqlStatementSplitter.SqlSplitException;
import net.weichware.jtable.query.SqlStatementSplitter.Statement;
import net.weichware.jtable.storage.Workspace;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

/**
 * Executes SQL console scripts statement-by-statement on the workspace long-op executor:
 * auto-commit per statement, transaction-control rejection, stop-on-first-error, result
 * materialization into read-only {@link ResultSource}s, history-safe/error reporting and
 * destructive-SQL workspace recovery.
 */
public final class SqlExecutionService {

    public enum OutcomeKind {
        RESULT, UPDATE, OK, ERROR, CANCELLED
    }

    public record StatementOutcome(int statementNumber, int offset, String sql, OutcomeKind kind,
                                   long updateCount, ResultSource result, long resultRows,
                                   long elapsedMillis, String errorMessage) {
        public boolean failed() {
            return kind == OutcomeKind.ERROR || kind == OutcomeKind.CANCELLED;
        }
    }

    public record ExecutionResult(List<StatementOutcome> outcomes, long totalMillis,
                                  Workspace.SqlRecovery recovery, boolean success, String errorMessage,
                                  int failedStatementNumber, int failedOffset, boolean recoveryFailed) {
        public ExecutionResult(List<StatementOutcome> outcomes, long totalMillis,
                               Workspace.SqlRecovery recovery, boolean success, String errorMessage,
                               int failedStatementNumber, int failedOffset) {
            this(outcomes, totalMillis, recovery, success, errorMessage, failedStatementNumber, failedOffset, false);
        }

        public boolean empty() {
            return outcomes.isEmpty();
        }

        public List<ResultSource> results() {
            List<ResultSource> results = new ArrayList<>();
            for (StatementOutcome outcome : outcomes) {
                if (outcome.kind() == OutcomeKind.RESULT && outcome.result() != null) {
                    results.add(outcome.result());
                }
            }
            return List.copyOf(results);
        }
    }

    private static final Set<String> READ_ONLY_KEYWORDS = Set.of(
            "SELECT", "WITH", "TABLE", "VALUES", "EXPLAIN", "SHOW", "DESCRIBE", "HELP");
    private static final Set<String> DDL_OR_ADMIN_KEYWORDS = Set.of(
            "CREATE", "ALTER", "DROP", "TRUNCATE", "COMMENT", "GRANT", "REVOKE", "SCRIPT",
            "RUNSCRIPT", "SHUTDOWN", "CHECKPOINT", "ANALYZE", "SET");

    private SqlExecutionService() {
    }

    public static ExecutionResult execute(Workspace workspace, String script, BooleanSupplier cancelled,
                                          LongConsumer rowsProgress) {
        long started = System.nanoTime();
        List<Statement> statements;
        try {
            statements = SqlStatementSplitter.split(script);
        } catch (SqlSplitException e) {
            StatementOutcome outcome = new StatementOutcome(1, e.offset(), "", OutcomeKind.ERROR, -1,
                    null, 0, 0, e.getMessage());
            return new ExecutionResult(List.of(outcome), elapsedMillis(started), Workspace.SqlRecovery.NONE,
                    false, e.getMessage(), 1, e.offset(), false);
        }
        if (statements.isEmpty()) {
            return new ExecutionResult(List.of(), elapsedMillis(started), Workspace.SqlRecovery.NONE,
                    true, null, 0, 0, false);
        }

        List<StatementOutcome> outcomes = new ArrayList<>();
        Workspace.SqlRecovery recovery = Workspace.SqlRecovery.NONE;
        String failureMessage = null;
        int failedNumber = 0;
        int failedOffset = 0;
        boolean recoveryFailed = false;

        for (Statement statement : statements) {
            if (cancelled != null && cancelled.getAsBoolean()) {
                StatementOutcome outcome = new StatementOutcome(statement.number(), statement.offset(),
                        statement.sql(), OutcomeKind.CANCELLED, -1, null, 0, 0, "Execution cancelled");
                outcomes.add(outcome);
                failureMessage = outcome.errorMessage();
                failedNumber = statement.number();
                failedOffset = statement.offset();
                break;
            }
            if (TransactionControl.isRejected(statement.sql())) {
                String message = TransactionControl.rejectionMessage(statement.number(), statement.offset(),
                        statement.sql());
                StatementOutcome outcome = new StatementOutcome(statement.number(), statement.offset(),
                        statement.sql(), OutcomeKind.ERROR, -1, null, 0, 0, message);
                outcomes.add(outcome);
                failureMessage = message;
                failedNumber = statement.number();
                failedOffset = statement.offset();
                break;
            }

            boolean promotedForStatement = false;
            if (isShutdown(statement.sql()) && workspace.isMemory()) {
                // H2 SHUTDOWN destroys an in-memory DB; promote first so the data can be retained
                // and recovered into a file workspace.
                try {
                    workspace.promoteToFile();
                    promotedForStatement = true;
                } catch (RuntimeException e) {
                    String message = "Could not preserve in-memory workspace before SHUTDOWN (statement "
                            + statement.number() + ", offset " + statement.offset() + "): " + messageOf(e);
                    StatementOutcome failed = new StatementOutcome(statement.number(), statement.offset(),
                            statement.sql(), OutcomeKind.ERROR, -1, null, 0, 0, message);
                    outcomes.add(failed);
                    failureMessage = message;
                    failedNumber = statement.number();
                    failedOffset = statement.offset();
                    break;
                }
            }

            long statementStarted = System.nanoTime();
            StatementOutcome outcome = runStatement(workspace, statement, cancelled, rowsProgress);
            outcome = withElapsed(outcome, elapsedMillis(statementStarted));
            outcomes.add(outcome);

            boolean statementSucceeded = !outcome.failed();
            if (statementSucceeded) {
                if (isDataChanging(statement.sql(), outcome.kind())) {
                    workspace.markDirty();
                    workspace.bumpGeneration();
                }
            }
            try {
                Workspace.SqlRecovery statementRecovery = workspace.recoverAfterSql(
                        statementSucceeded && isShutdown(statement.sql()),
                        statementSucceeded && isDropAllDeleteFiles(statement.sql()));
                if (promotedForStatement) {
                    statementRecovery = statementRecovery.merge(
                            new Workspace.SqlRecovery(false, false, false, false, true));
                }
                if (statementRecovery.changed()) {
                    recovery = recovery.merge(statementRecovery);
                    boolean recoveredState = statementRecovery.reopenedAfterShutdown()
                            || statementRecovery.recreatedWorkspace()
                            || statementRecovery.metadataRecreated()
                            || statementRecovery.viewsLost();
                    if (outcome.failed() && recoveredState) {
                        workspace.markDirty();
                    }
                }
            } catch (RuntimeException e) {
                String message = "Workspace recovery failed after statement " + statement.number()
                        + " (offset " + statement.offset() + "): " + messageOf(e);
                StatementOutcome recoveryFailure = new StatementOutcome(statement.number(), statement.offset(),
                        statement.sql(), OutcomeKind.ERROR, -1, null, 0, outcome.elapsedMillis(), message);
                if (outcome.failed()) {
                    outcomes.set(outcomes.size() - 1, mergeFailure(outcome, message));
                } else {
                    outcomes.add(recoveryFailure);
                }
                failureMessage = message;
                failedNumber = statement.number();
                failedOffset = statement.offset();
                recoveryFailed = true;
                break;
            }

            if (outcome.failed()) {
                failureMessage = outcome.errorMessage();
                failedNumber = statement.number();
                failedOffset = statement.offset();
                break;
            }
        }

        boolean success = failureMessage == null;
        return new ExecutionResult(List.copyOf(outcomes), elapsedMillis(started), recovery, success,
                failureMessage, success ? 0 : failedNumber, success ? 0 : failedOffset, recoveryFailed);
    }

    private static StatementOutcome mergeFailure(StatementOutcome outcome, String message) {
        return new StatementOutcome(outcome.statementNumber(), outcome.offset(), outcome.sql(), OutcomeKind.ERROR,
                -1, outcome.result(), outcome.resultRows(), outcome.elapsedMillis(),
                outcome.errorMessage() == null ? message : outcome.errorMessage() + "; " + message);
    }

    private static StatementOutcome withElapsed(StatementOutcome outcome, long elapsedMillis) {
        return new StatementOutcome(outcome.statementNumber(), outcome.offset(), outcome.sql(), outcome.kind(),
                outcome.updateCount(), outcome.result(), outcome.resultRows(), elapsedMillis,
                outcome.errorMessage());
    }

    private static StatementOutcome runStatement(Workspace workspace, Statement statement,
                                                 BooleanSupplier cancelled, LongConsumer rowsProgress) {
        try {
            return workspace.withConnection(connection -> executeOnConnection(workspace, connection, statement,
                    cancelled, rowsProgress));
        } catch (ResultMaterializer.CancelledException e) {
            return cancelledOutcome(statement);
        } catch (RuntimeException e) {
            if (cancelled != null && cancelled.getAsBoolean()) {
                return cancelledOutcome(statement);
            }
            return new StatementOutcome(statement.number(), statement.offset(), statement.sql(),
                    OutcomeKind.ERROR, -1, null, 0, 0, messageOf(e));
        }
    }

    private static StatementOutcome cancelledOutcome(Statement statement) {
        return new StatementOutcome(statement.number(), statement.offset(), statement.sql(),
                OutcomeKind.CANCELLED, -1, null, 0, 0, "Execution cancelled");
    }

    private static StatementOutcome executeOnConnection(Workspace workspace, Connection connection,
                                                         Statement statement, BooleanSupplier cancelled,
                                                         LongConsumer rowsProgress) {
        String title = "Result " + statement.number();
        String keyword = firstKeyword(statement.sql());
        java.sql.Statement jdbc = null;
        java.util.concurrent.atomic.AtomicBoolean finished = new java.util.concurrent.atomic.AtomicBoolean();
        Thread cancelWatcher = null;
        try {
            jdbc = connection.createStatement();
            final java.sql.Statement statementRef = jdbc;
            if (cancelled != null) {
                cancelWatcher = new Thread(() -> {
                    while (!finished.get() && !Thread.currentThread().isInterrupted()) {
                        if (cancelled.getAsBoolean()) {
                            try {
                                statementRef.cancel();
                            } catch (SQLException | RuntimeException ignored) {
                                // Statement may already be closed.
                            }
                            return;
                        }
                        try {
                            Thread.sleep(25);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                }, "jt-sql-cancel");
                cancelWatcher.setDaemon(true);
                cancelWatcher.start();
            }
            if (cancelled != null && cancelled.getAsBoolean()) {
                return cancelledOutcome(statement);
            }
            boolean hasResult = jdbc.execute(statement.sql());
            if (hasResult) {
                try (ResultSet rs = jdbc.getResultSet()) {
                    ResultSource source = ResultMaterializer.materialize(workspace, rs, title, null,
                            statement.sql(), cancelled, rowsProgress);
                    return new StatementOutcome(statement.number(), statement.offset(), statement.sql(),
                            OutcomeKind.RESULT, -1, source, source.rowCount(), 0, null);
                }
            }
            long updateCount = -1;
            try {
                updateCount = jdbc.getUpdateCount();
            } catch (SQLException closedByShutdown) {
                if (!"SHUTDOWN".equals(keyword)) {
                    throw closedByShutdown;
                }
            }
            OutcomeKind kind = DDL_OR_ADMIN_KEYWORDS.contains(keyword) || updateCount < 0
                    ? OutcomeKind.OK : OutcomeKind.UPDATE;
            return new StatementOutcome(statement.number(), statement.offset(), statement.sql(), kind,
                    updateCount, null, 0, 0, null);
        } catch (SQLException e) {
            if (cancelled != null && cancelled.getAsBoolean()) {
                return cancelledOutcome(statement);
            }
            return new StatementOutcome(statement.number(), statement.offset(), statement.sql(),
                    OutcomeKind.ERROR, -1, null, 0, 0, e.getMessage());
        } finally {
            finished.set(true);
            if (cancelWatcher != null) {
                cancelWatcher.interrupt();
            }
            if (jdbc != null) {
                try {
                    jdbc.close();
                } catch (SQLException ignored) {
                    // H2 SHUTDOWN/DROP ALL may close the connection before statement close.
                }
            }
        }
    }

    /** SELECT/WITH result statements are metadata-neutral and do not mark the project dirty. */
    public static boolean isDataChanging(String sql, OutcomeKind kind) {
        if (kind != OutcomeKind.RESULT) {
            return true;
        }
        String keyword = firstKeyword(sql);
        if (!READ_ONLY_KEYWORDS.contains(keyword)) {
            return true;
        }
        if ("EXPLAIN".equals(keyword)) {
            List<String> tokens = TransactionControl.leadingTokens(sql == null ? "" : sql, 4);
            if (tokens.size() >= 3 && "ANALYZE".equals(tokens.get(1))) {
                String analyzed = tokens.get(2);
                // EXPLAIN ANALYZE UPDATE/DELETE/INSERT actually executes the statement.
                return !READ_ONLY_KEYWORDS.contains(analyzed);
            }
        }
        return false;
    }

    private static boolean isShutdown(String sql) {
        return "SHUTDOWN".equals(firstKeyword(sql));
    }

    private static boolean isDropAllDeleteFiles(String sql) {
        if (sql == null || !"DROP".equals(firstKeyword(sql))) {
            return false;
        }
        List<String> tokens = TransactionControl.leadingTokens(sql, 6);
        return tokens.equals(List.of("DROP", "ALL", "OBJECTS", "DELETE", "FILES"));
    }

    static String firstKeyword(String sql) {
        List<String> tokens = TransactionControl.leadingTokens(sql == null ? "" : sql, 1);
        return tokens.isEmpty() ? "" : tokens.get(0).toUpperCase(Locale.ROOT);
    }

    private static long elapsedMillis(long startNanos) {
        return Math.max(0, (System.nanoTime() - startNanos) / 1_000_000L);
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
