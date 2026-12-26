package net.weichware.jtable.diff;

import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.pivot.ResolvedSource;
import net.weichware.jtable.query.ResultStorage;
import net.weichware.jtable.storage.SqlIdentifiers;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

/**
 * Stages both diff sources once into session-local temporary tables using one workspace
 * session. Keys are recomputed from staged per-rule tokens when a fallback resolution is
 * chosen, without re-reading source tables/views.
 */
public final class DiffEngine {

    private static final AtomicLong SEQUENCE = new AtomicLong();
    private static final int STAGE_BATCH = 1_000;

    private DiffEngine() {
    }

    public static PreparedDiff prepare(Workspace workspace, DiffConfig config,
                                       BooleanSupplier cancelled, LongConsumer rowsProgress) {
        return stage(workspace, config, new DiffCancellation(cancelled), rowsProgress);
    }

    public static PreparedDiff stage(Workspace workspace, DiffConfig config,
                                     DiffCancellation cancellation, LongConsumer rowsProgress) {
        DiffCancellation cancel = cancellation == null ? new DiffCancellation() : cancellation;
        DiffConfig normalized = DiffConfigValidator.normalize(config);
        Workspace.Session session = workspace.openSession();
        PreparedDiff prepared = null;
        try {
            long id = SEQUENCE.incrementAndGet();
            PreparedDiff[] holder = new PreparedDiff[1];
            session.execute(connection -> {
                ResolvedSource sourceA = resolveSource(connection, workspace, normalized.sourceA(), "A");
                ResolvedSource sourceB = resolveSource(connection, workspace, normalized.sourceB(), "B");
                DiffConfig resolvedConfig = resolveRuleColumnNames(normalized, sourceA.meta(), sourceB.meta());
                PreparedDiff p = new PreparedDiff(workspace, session, id, resolvedConfig, sourceA, sourceB);
                holder[0] = p;
                createStagingTable(connection, p.tableA, p, p.sideColumnsA, p.storageAValues);
                createStagingTable(connection, p.tableB, p, p.sideColumnsB, p.storageBValues);
                long[] totalRows = {0};
                streamSide(connection, p, true, sourceA, p.sideColumnsA, p.storageAValues,
                        p.tableA, cancel, rowsProgress, totalRows);
                streamSide(connection, p, false, sourceB, p.sideColumnsB, p.storageBValues,
                        p.tableB, cancel, rowsProgress, totalRows);
                return null;
            });
            prepared = holder[0];
            cancel.check();
            prepared.recomputeKeys(prepared.config(), cancel);
            return prepared;
        } catch (RuntimeException e) {
            if (prepared != null) {
                prepared.close();
            } else {
                session.close();
            }
            if (cancel.isCancelled() && !(e instanceof java.util.concurrent.CancellationException)) {
                throw new DiffCancellation.DiffCancelledException();
            }
            throw e;
        }
    }

    private static ResolvedSource resolveSource(Connection connection, Workspace workspace,
                                                DiffSource source, String side) {
        try {
            return ResolvedSource.resolve(connection, workspace, source.table(), source.viewName());
        } catch (StorageException e) {
            throw new StorageException("Could not resolve diff source " + side + " ("
                    + source.displayName() + "): " + e.getMessage(), e);
        } catch (RuntimeException e) {
            throw new StorageException("Could not resolve diff source " + side + " ("
                    + source.displayName() + "): " + e.getMessage(), e);
        }
    }

    private static DiffConfig resolveRuleColumnNames(DiffConfig config, TableMeta metaA, TableMeta metaB) {
        List<DiffColumnRule> resolved = new ArrayList<>();
        for (DiffColumnRule rule : config.rules()) {
            String columnA = rule.columnA();
            String columnB = rule.columnB();
            if (columnA != null) {
                ColumnMeta actual = DiffColumnMatcher.findIgnoreCase(metaA, columnA);
                if (actual == null) {
                    throw new PreparedDiff.ConfigurationException("Column A \"" + columnA
                            + "\" does not exist in " + config.sourceA().displayName());
                }
                columnA = actual.name();
            }
            if (columnB != null) {
                ColumnMeta actual = DiffColumnMatcher.findIgnoreCase(metaB, columnB);
                if (actual == null) {
                    throw new PreparedDiff.ConfigurationException("Column B \"" + columnB
                            + "\" does not exist in " + config.sourceB().displayName());
                }
                columnB = actual.name();
            }
            resolved.add(new DiffColumnRule(columnA, columnB, rule.ignored(), rule.unimportant(), rule.key(),
                    rule.mode(), rule.effectiveAbsoluteTolerance(), rule.effectiveRelativeTolerance(),
                    rule.blankEqualsNull(), rule.newColumn()));
        }
        return new DiffConfig(config.sourceA(), config.sourceB(), resolved, config.keyResolution(),
                config.version());
    }

    private static void createStagingTable(Connection connection, String tableName, PreparedDiff prepared,
                                           List<ColumnMeta> sideColumns,
                                           List<ResultStorage.StorageColumn> storage) throws SQLException {
        int mappedCount = prepared.mappedRulesByToken.size();
        StringBuilder ddl = new StringBuilder("CREATE LOCAL TEMPORARY TABLE ")
                .append(SqlIdentifiers.quote(tableName)).append(" (")
                .append(SqlIdentifiers.quote("row_id")).append(" BIGINT PRIMARY KEY, ")
                .append(SqlIdentifiers.quote("source_ord")).append(" BIGINT NOT NULL, ")
                .append(SqlIdentifiers.quote("key_norm")).append(" VARCHAR, ")
                .append(SqlIdentifiers.quote("dup_index")).append(" BIGINT DEFAULT 0");
        for (int j = 0; j < mappedCount; j++) {
            ddl.append(", ").append(SqlIdentifiers.quote("s" + j)).append(" VARCHAR");
        }
        for (int i = 0; i < sideColumns.size(); i++) {
            ddl.append(", ").append(SqlIdentifiers.quote("v" + i)).append(' ').append(storage.get(i).h2Type());
        }
        for (int t = 0; t < mappedCount; t++) {
            ddl.append(", ").append(SqlIdentifiers.quote("k_" + t)).append(" VARCHAR");
            ddl.append(", ").append(SqlIdentifiers.quote("ct_" + t)).append(" VARCHAR");
            ddl.append(", ").append(SqlIdentifiers.quote("ds_" + t)).append(" VARCHAR");
        }
        ddl.append(')');
        try (Statement st = connection.createStatement()) {
            st.execute(ddl.toString());
        } catch (SQLException e) {
            throw new StorageException("Could not create diff staging table: " + e.getMessage(), e);
        }
    }

    private static void streamSide(Connection connection, PreparedDiff prepared, boolean sideA,
                                   ResolvedSource source, List<ColumnMeta> sideColumns,
                                   List<ResultStorage.StorageColumn> storage, String tableName,
                                   DiffCancellation cancel, LongConsumer progress, long[] totalRows)
            throws SQLException {
        int mappedCount = prepared.mappedRulesByToken.size();
        int sideValueCount = sideColumns.size();
        StringBuilder insertSql = new StringBuilder("INSERT INTO ").append(SqlIdentifiers.quote(tableName))
                .append(" (").append(SqlIdentifiers.quote("row_id")).append(", ")
                .append(SqlIdentifiers.quote("source_ord")).append(", ")
                .append(SqlIdentifiers.quote("key_norm")).append(", ")
                .append(SqlIdentifiers.quote("dup_index"));
        for (int j = 0; j < mappedCount; j++) {
            insertSql.append(", ").append(SqlIdentifiers.quote("s" + j));
        }
        for (int i = 0; i < sideValueCount; i++) {
            insertSql.append(", ").append(SqlIdentifiers.quote("v" + i));
        }
        for (int t = 0; t < mappedCount; t++) {
            insertSql.append(", ").append(SqlIdentifiers.quote("k_" + t))
                    .append(", ").append(SqlIdentifiers.quote("ct_" + t))
                    .append(", ").append(SqlIdentifiers.quote("ds_" + t));
        }
        insertSql.append(") VALUES (?");
        int totalParams = 4 + mappedCount + sideValueCount + 3 * mappedCount;
        for (int i = 1; i < totalParams; i++) {
            insertSql.append(", ?");
        }
        insertSql.append(')');

        boolean view = source.usesView();
        String querySql;
        if (view) {
            querySql = source.viewSql();
        } else {
            StringBuilder select = new StringBuilder("SELECT ");
            for (int i = 0; i < sideColumns.size(); i++) {
                if (i > 0) {
                    select.append(", ");
                }
                select.append(SqlIdentifiers.quote(sideColumns.get(i).name()));
            }
            select.append(" FROM ").append(SqlIdentifiers.qualified(source.table().schema(),
                    source.table().name()));
            TableMeta meta = source.meta();
            if (meta.hasPrimaryKey()) {
                select.append(" ORDER BY ");
                for (int i = 0; i < meta.primaryKeyColumns().size(); i++) {
                    if (i > 0) {
                        select.append(", ");
                    }
                    select.append(SqlIdentifiers.quote(meta.primaryKeyColumns().get(i).name())).append(" ASC");
                }
            } else {
                select.append(" ORDER BY _ROWID_ ASC");
            }
            querySql = select.toString();
        }
        try (Statement sourceStatement = connection.createStatement();
             PreparedStatement insert = connection.prepareStatement(insertSql.toString())) {
            cancel.register(sourceStatement);
            cancel.register(insert);
            try {
                cancel.check();
                try (ResultSet rs = sourceStatement.executeQuery(querySql)) {
                    int[] columnIndexes = view ? mapViewColumns(rs, sideColumns, source) : sequentialIndexes(sideColumns.size());
                    long rowId = 0;
                    int pending = 0;
                    while (rs.next()) {
                        cancel.check();
                        rowId++;
                        totalRows[0]++;
                        Object[] rawValues = new Object[sideValueCount];
                        for (int i = 0; i < sideValueCount; i++) {
                            rawValues[i] = ResultStorage.readSourceValue(rs, columnIndexes[i], sideColumns.get(i));
                        }
                        insert.setLong(1, rowId);
                        insert.setLong(2, rowId);
                        insert.setNull(3, java.sql.Types.VARCHAR);
                        insert.setLong(4, 0);
                        int parameter = 5;
                        for (int j = 0; j < mappedCount; j++) {
                            insert.setNull(parameter++, java.sql.Types.VARCHAR);
                        }
                        for (int i = 0; i < sideValueCount; i++) {
                            ResultStorage.bindValue(insert, parameter++, rawValues[i], storage.get(i));
                        }
                        String[] keyTokens = new String[mappedCount];
                        String[] comparisonTokens = new String[mappedCount];
                        String[] sortTokens = new String[mappedCount];
                        int[] valueIndexByDisplay = sideA ? prepared.valueIndexByDisplayA : prepared.valueIndexByDisplayB;
                        for (int i = 0; i < prepared.displayRules.size(); i++) {
                            int tokenIndex = prepared.tokenIndexByDisplay[i];
                            if (tokenIndex < 0) {
                                continue;
                            }
                            int valueIndex = valueIndexByDisplay[i];
                            Object raw = rawValues[valueIndex];
                            ColumnMeta column = sideColumns.get(valueIndex);
                            DiffColumnRule rule = prepared.displayRules.get(i);
                            keyTokens[tokenIndex] = DiffValueComparator.keyToken(raw, column, rule);
                            comparisonTokens[tokenIndex] = DiffValueComparator.comparisonToken(raw, column, rule);
                            sortTokens[tokenIndex] = DiffValueComparator.sortToken(raw, column, rule);
                        }
                        for (int t = 0; t < mappedCount; t++) {
                            insert.setString(parameter++, keyTokens[t]);
                            insert.setString(parameter++, comparisonTokens[t]);
                            insert.setString(parameter++, sortTokens[t]);
                        }
                        insert.addBatch();
                        pending++;
                        if (pending >= STAGE_BATCH) {
                            cancel.check();
                            insert.executeBatch();
                            pending = 0;
                            if (progress != null) {
                                progress.accept(totalRows[0]);
                            }
                        }
                    }
                    if (pending > 0) {
                        cancel.check();
                        insert.executeBatch();
                    }
                    if (progress != null) {
                        progress.accept(totalRows[0]);
                    }
                }
            } finally {
                cancel.clear(sourceStatement);
                cancel.clear(insert);
            }
        } catch (SQLException e) {
            if (cancel.isCancelled()) {
                throw new DiffCancellation.DiffCancelledException();
            }
            throw new StorageException("Could not stream diff source: " + e.getMessage(), e);
        }
    }

    private static int[] sequentialIndexes(int count) {
        int[] result = new int[count];
        for (int i = 0; i < count; i++) {
            result[i] = i + 1;
        }
        return result;
    }

    private static int[] mapViewColumns(ResultSet rs, List<ColumnMeta> sideColumns,
                                        ResolvedSource source) throws SQLException {
        ResultSetMetaData meta = rs.getMetaData();
        int count = meta.getColumnCount();
        int[] result = new int[sideColumns.size()];
        for (int i = 0; i < sideColumns.size(); i++) {
            String wanted = sideColumns.get(i).name();
            int found = -1;
            for (int c = 1; c <= count; c++) {
                String label = meta.getColumnLabel(c);
                if (label != null && label.equalsIgnoreCase(wanted)) {
                    found = c;
                    break;
                }
            }
            if (found < 0) {
                for (int c = 1; c <= count; c++) {
                    String name = meta.getColumnName(c);
                    if (name != null && name.equalsIgnoreCase(wanted)) {
                        found = c;
                        break;
                    }
                }
            }
            if (found < 0) {
                throw new StorageException("Saved view \"" + source.viewName() + "\" for "
                        + source.table().displayName() + " does not return column \"" + wanted + "\"");
            }
            result[i] = found;
        }
        return result;
    }
}
