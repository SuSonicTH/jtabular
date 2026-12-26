package net.weichware.jtable.diff;

import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.pivot.ResolvedSource;
import net.weichware.jtable.query.ResultStorage;
import net.weichware.jtable.storage.SqlIdentifiers;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Staged comparison sources in one workspace session. The setup controller owns a prepared
 * diff across the key-fallback prompt; a successful {@link #complete} transfers ownership to
 * a {@link DiffResultSession}. Closing is idempotent.
 */
public final class PreparedDiff implements AutoCloseable {

    private static final int BATCH = 1_000;

    final Workspace workspace;
    final Workspace.Session session;
    final long id;
    final ResolvedSource sourceA;
    final ResolvedSource sourceB;
    final TableMeta metaA;
    final TableMeta metaB;
    final String tableA;
    final String tableB;
    final String resultTable;
    final List<DiffColumnRule> displayRules;
    final List<DiffDisplayColumn> displayColumns;
    final int[] tokenIndexByDisplay;
    final List<DiffColumnRule> mappedRulesByToken; // indexed by token index
    final List<ColumnMeta> sideColumnsA;
    final List<ColumnMeta> sideColumnsB;
    final int[] valueIndexByDisplayA;
    final int[] valueIndexByDisplayB;
    final List<ResultStorage.StorageColumn> storageAValues;
    final List<ResultStorage.StorageColumn> storageBValues;
    final List<ResultStorage.StorageColumn> resultLeftStorage;
    final List<ResultStorage.StorageColumn> resultRightStorage;
    final List<String> sortColumnNames;
    final long workspaceGeneration;

    private DiffConfig currentConfig;
    private List<DiffColumnRule> effectiveKeyRules = List.of();
    private DiffKeyProblem keyProblem;
    private boolean consumed;
    private boolean closed;

    PreparedDiff(Workspace workspace, Workspace.Session session, long id, DiffConfig config,
                 ResolvedSource sourceA, ResolvedSource sourceB) {
        this.workspace = workspace;
        this.session = session;
        this.id = id;
        this.currentConfig = config;
        this.sourceA = sourceA;
        this.sourceB = sourceB;
        this.metaA = sourceA.meta();
        this.metaB = sourceB.meta();
        this.tableA = "difa_" + id;
        this.tableB = "difb_" + id;
        this.resultTable = "difr_" + id;
        this.workspaceGeneration = workspace.generation();
        this.displayRules = config.displayRules();
        int dCount = displayRules.size();
        tokenIndexByDisplay = new int[dCount];
        java.util.Arrays.fill(tokenIndexByDisplay, -1);
        List<DiffColumnRule> mapped = new ArrayList<>();
        List<ColumnMeta> colsA = new ArrayList<>();
        List<ColumnMeta> colsB = new ArrayList<>();
        valueIndexByDisplayA = new int[dCount];
        valueIndexByDisplayB = new int[dCount];
        java.util.Arrays.fill(valueIndexByDisplayA, -1);
        java.util.Arrays.fill(valueIndexByDisplayB, -1);
        List<DiffDisplayColumn> display = new ArrayList<>(dCount);
        resultLeftStorage = new ArrayList<>(dCount);
        resultRightStorage = new ArrayList<>(dCount);
        for (int i = 0; i < dCount; i++) {
            DiffColumnRule rule = displayRules.get(i);
            ColumnMeta left = rule.columnA() == null ? null : metaA.column(rule.columnA());
            ColumnMeta right = rule.columnB() == null ? null : metaB.column(rule.columnB());
            if (rule.columnA() != null && left == null) {
                throw new ConfigurationException("Column A \"" + rule.columnA() + "\" does not exist in "
                        + sourceA.displayName());
            }
            if (rule.columnB() != null && right == null) {
                throw new ConfigurationException("Column B \"" + rule.columnB() + "\" does not exist in "
                        + sourceB.displayName());
            }
            display.add(new DiffDisplayColumn(rule, left, right));
            if (left != null) {
                valueIndexByDisplayA[i] = colsA.size();
                colsA.add(left);
            }
            if (right != null) {
                valueIndexByDisplayB[i] = colsB.size();
                colsB.add(right);
            }
            if (rule.mapped()) {
                tokenIndexByDisplay[i] = mapped.size();
                mapped.add(rule);
            }
            resultLeftStorage.add(left != null ? ResultStorage.forColumn(left)
                    : new ResultStorage.StorageColumn("VARCHAR", ResultStorage.ValueKind.OBJECT));
            resultRightStorage.add(right != null ? ResultStorage.forColumn(right)
                    : new ResultStorage.StorageColumn("VARCHAR", ResultStorage.ValueKind.OBJECT));
        }
        this.displayColumns = List.copyOf(display);
        this.mappedRulesByToken = List.copyOf(mapped);
        this.sideColumnsA = List.copyOf(colsA);
        this.sideColumnsB = List.copyOf(colsB);
        this.storageAValues = colsA.stream().map(ResultStorage::forColumn).toList();
        this.storageBValues = colsB.stream().map(ResultStorage::forColumn).toList();
        List<String> sorts = new ArrayList<>();
        for (int i = 0; i < mapped.size(); i++) {
            sorts.add("s" + i);
        }
        // Key sort components are stored per mapped rule; the active key order prefixes them.
        this.sortColumnNames = List.copyOf(sorts);
    }

    public static final class ConfigurationException extends IllegalArgumentException {
        public ConfigurationException(String message) {
            super(message);
        }
    }

    public DiffConfig config() {
        return currentConfig;
    }

    public DiffKeyProblem keyProblem() {
        return keyProblem;
    }

    public ResolvedSource sourceA() {
        return sourceA;
    }

    public ResolvedSource sourceB() {
        return sourceB;
    }

    public List<DiffDisplayColumn> displayColumns() {
        return displayColumns;
    }

    public List<DiffColumnRule> effectiveKeyRules() {
        return effectiveKeyRules;
    }

    public synchronized boolean isClosed() {
        return closed;
    }

    /** Recomputes normalized key layout and validation for a fallback resolution/config. */
    public DiffKeyProblem recomputeKeys(DiffConfig candidate, DiffCancellation cancellation) {
        if (consumed || closed) {
            throw new IllegalStateException("Prepared diff is no longer usable");
        }
        DiffCancellation cancel = cancellation == null ? new DiffCancellation() : cancellation;
        DiffConfig validated = DiffConfigValidator.normalize(candidate);
        if (!sameRules(validated, currentConfig)) {
            throw new IllegalArgumentException("Prepared diff rules cannot change; start a new comparison");
        }
        // Preserve canonical source/rule names from staged config.
        DiffConfig next = new DiffConfig(currentConfig.sourceA(), currentConfig.sourceB(),
                currentConfig.rules(), validated.keyResolution(), currentConfig.version());
        List<DiffColumnRule> keyRules = next.effectiveKeyRules();
        List<Integer> keyTokenColumns = new ArrayList<>();
        for (DiffColumnRule keyRule : keyRules) {
            int displayIndex = findDisplayIndex(keyRule);
            int tokenColumn = displayIndex < 0 ? -1 : tokenIndexByDisplay[displayIndex];
            if (tokenColumn < 0) {
                throw new ConfigurationException("Key column must be a mapped column");
            }
            keyTokenColumns.add(tokenColumn);
        }
        this.currentConfig = next;
        this.effectiveKeyRules = keyRules;
        if (keyRules.isEmpty()) {
            this.keyProblem = new DiffKeyProblem(DiffKeyProblem.Kind.MISSING_KEY, keyNames(keyRules),
                    0, 0, 0, 0, List.of(), "No key columns are selected");
            return keyProblem;
        }
        int mappedCount = mappedRulesByToken.size();
        try {
            cancel.check();
            session.execute(connection -> {
                updateKeys(connection, tableA, keyTokenColumns, mappedCount, cancel);
                updateKeys(connection, tableB, keyTokenColumns, mappedCount, cancel);
                return null;
            });
            if (next.keyResolution() == DiffKeyResolution.REQUIRE_UNIQUE) {
                this.keyProblem = findDuplicateProblem(cancel, keyRules);
            } else {
                this.keyProblem = null;
            }
        } catch (RuntimeException e) {
            if (cancel.isCancelled() && !(e instanceof java.util.concurrent.CancellationException)) {
                throw new DiffCancellation.DiffCancelledException();
            }
            throw e;
        }
        return keyProblem;
    }

    private static boolean sameRules(DiffConfig a, DiffConfig b) {
        if (a.rules().size() != b.rules().size()) {
            return false;
        }
        for (int i = 0; i < a.rules().size(); i++) {
            DiffColumnRule left = a.rules().get(i);
            DiffColumnRule right = b.rules().get(i);
            if (!left.sameStructure(right)) {
                return false;
            }
        }
        return true;
    }

    private int findDisplayIndex(DiffColumnRule keyRule) {
        for (int i = 0; i < displayRules.size(); i++) {
            DiffColumnRule display = displayRules.get(i);
            if (display.sameStructure(keyRule)
                    || (java.util.Objects.equals(display.columnA(), keyRule.columnA())
                    && java.util.Objects.equals(display.columnB(), keyRule.columnB()))) {
                return i;
            }
        }
        return -1;
    }

    private List<String> keyNames(List<DiffColumnRule> keyRules) {
        List<String> names = new ArrayList<>();
        for (DiffColumnRule rule : keyRules) {
            if (rule.columnA() != null && rule.columnB() != null) {
                names.add(rule.columnA());
            } else if (rule.columnA() != null) {
                names.add(rule.columnA());
            } else if (rule.columnB() != null) {
                names.add(rule.columnB());
            }
        }
        return names;
    }

    private void updateKeys(Connection connection, String table, List<Integer> keyTokenColumns,
                            int mappedCount, DiffCancellation cancel) throws SQLException {
        String quoted = SqlIdentifiers.quote(table);
        StringBuilder select = new StringBuilder("SELECT ").append(SqlIdentifiers.quote("row_id"));
        for (int t = 0; t < mappedCount; t++) {
            select.append(", ").append(SqlIdentifiers.quote("k_" + t));
        }
        select.append(" FROM ").append(quoted).append(" ORDER BY ").append(SqlIdentifiers.quote("row_id"));
        StringBuilder updateSql = new StringBuilder("UPDATE ").append(quoted)
                .append(" SET ").append(SqlIdentifiers.quote("key_norm")).append(" = ?");
        for (int j = 0; j < mappedCount; j++) {
            updateSql.append(", ").append(SqlIdentifiers.quote("s" + j)).append(" = ?");
        }
        updateSql.append(" WHERE ").append(SqlIdentifiers.quote("row_id")).append(" = ?");
        List<Long> ids = new ArrayList<>();
        List<String> newKeys = new ArrayList<>();
        List<List<String>> sorts = new ArrayList<>();
        try (Statement selectStatement = connection.createStatement()) {
            cancel.register(selectStatement);
            try {
                cancel.check();
                try (ResultSet rs = selectStatement.executeQuery(select.toString())) {
                    while (rs.next()) {
                        cancel.check();
                        long rowId = rs.getLong(1);
                        List<String> components = new ArrayList<>(keyTokenColumns.size());
                        String[] allTokens = new String[mappedCount];
                        for (int t = 0; t < mappedCount; t++) {
                            allTokens[t] = rs.getString(t + 2);
                        }
                        for (int keyCol : keyTokenColumns) {
                            components.add(allTokens[keyCol]);
                        }
                        List<String> sortValues = new ArrayList<>(mappedCount);
                        for (int j = 0; j < mappedCount; j++) {
                            String token = j < components.size() ? components.get(j) : null;
                            sortValues.add(DiffKeyCodec.sortComponent(token));
                        }
                        ids.add(rowId);
                        newKeys.add(DiffKeyCodec.encode(components));
                        sorts.add(sortValues);
                    }
                }
            } finally {
                cancel.clear(selectStatement);
            }
        }
        try (PreparedStatement ps = connection.prepareStatement(updateSql.toString())) {
            cancel.register(ps);
            try {
                int pending = 0;
                for (int i = 0; i < ids.size(); i++) {
                    cancel.check();
                    ps.setString(1, newKeys.get(i));
                    List<String> sortValues = sorts.get(i);
                    for (int j = 0; j < mappedCount; j++) {
                        ps.setString(j + 2, sortValues.get(j));
                    }
                    ps.setLong(mappedCount + 2, ids.get(i));
                    ps.addBatch();
                    pending++;
                    if (pending >= BATCH) {
                        cancel.check();
                        ps.executeBatch();
                        pending = 0;
                    }
                }
                if (pending > 0) {
                    cancel.check();
                    ps.executeBatch();
                }
            } finally {
                cancel.clear(ps);
            }
        }
    }

    private DiffKeyProblem findDuplicateProblem(DiffCancellation cancel, List<DiffColumnRule> keyRules) {
        return session.execute(connection -> {
            List<String> samples = new ArrayList<>();
            int rowsA = 0;
            int groupsA = 0;
            int rowsB = 0;
            int groupsB = 0;
            int[] countsA = duplicateStats(connection, tableA, cancel, samples);
            rowsA = countsA[0];
            groupsA = countsA[1];
            int[] countsB = duplicateStats(connection, tableB, cancel, samples);
            rowsB = countsB[0];
            groupsB = countsB[1];
            if (groupsA == 0 && groupsB == 0) {
                return null;
            }
            List<List<String>> sampleKeys = new ArrayList<>();
            for (String encoded : samples) {
                List<String> decoded = new ArrayList<>();
                for (String token : DiffKeyCodec.decode(encoded)) {
                    decoded.add(DiffKeyCodec.readableComponent(token));
                }
                sampleKeys.add(List.copyOf(decoded));
            }
            return new DiffKeyProblem(DiffKeyProblem.Kind.DUPLICATE_KEY, keyNames(keyRules),
                    rowsA, groupsA, rowsB, groupsB, sampleKeys,
                    "Key values are not unique on " + (groupsA > 0 && groupsB > 0 ? "both sides"
                            : groupsA > 0 ? "Table A" : "Table B"));
        });
    }

    private int[] duplicateStats(Connection connection, String table, DiffCancellation cancel,
                                 List<String> samples) throws SQLException {
        String sql = "SELECT " + SqlIdentifiers.quote("key_norm") + ", COUNT(*) FROM "
                + SqlIdentifiers.quote(table) + " GROUP BY " + SqlIdentifiers.quote("key_norm")
                + " HAVING COUNT(*) > 1 ORDER BY " + SqlIdentifiers.quote("key_norm");
        int rows = 0;
        int groups = 0;
        try (Statement st = connection.createStatement()) {
            cancel.register(st);
            try {
                cancel.check();
                try (ResultSet rs = st.executeQuery(sql)) {
                    while (rs.next()) {
                        cancel.check();
                        groups++;
                        rows += rs.getInt(2);
                        if (samples.size() < 5) {
                            samples.add(rs.getString(1));
                        }
                    }
                }
            } finally {
                cancel.clear(st);
            }
        }
        return new int[]{rows, groups};
    }

    /** Assigns duplicate pair indexes and builds the filtered result session. */
    public DiffResultSession complete(DiffCancellation cancellation, java.util.function.LongConsumer progress) {
        if (consumed || closed) {
            throw new IllegalStateException("Prepared diff is no longer usable");
        }
        if (keyProblem != null) {
            throw new IllegalStateException("Resolve the key problem before completing the comparison");
        }
        DiffCancellation cancel = cancellation == null ? new DiffCancellation() : cancellation;
        int[] summaryCounts = new int[5]; // equal, added, removed, changed, minor
        long[] rowSeq = {0};
        try {
        if (currentConfig.keyResolution() == DiffKeyResolution.REQUIRE_UNIQUE) {
            session.execute(connection -> {
                resetDupIndex(connection, tableA, cancel);
                resetDupIndex(connection, tableB, cancel);
                return null;
            });
        } else {
            session.execute(connection -> {
                assignDupIndex(connection, tableA, cancel);
                assignDupIndex(connection, tableB, cancel);
                return null;
            });
        }
        int dCount = displayRules.size();
        int mappedCount = mappedRulesByToken.size();
        int va = sideColumnsA.size();
        int vb = sideColumnsB.size();
        session.execute(connection -> {
            createResultTable(connection);
            String sql = buildUnionSql(va, vb, mappedCount);
            String insertSql = buildResultInsertSql(dCount);
            try (Statement query = connection.createStatement();
                 PreparedStatement insert = connection.prepareStatement(insertSql)) {
                cancel.register(query);
                cancel.register(insert);
                try {
                    cancel.check();
                    try (ResultSet rs = query.executeQuery(sql)) {
                        int pending = 0;
                        int totalColumns = rs.getMetaData().getColumnCount();
                        while (rs.next()) {
                            cancel.check();
                            rowSeq[0]++;
                            long seq = rowSeq[0];
                            int stateRank = rs.getInt(3);
                            boolean hasA = rs.getObject(1) != null;
                            boolean hasB = rs.getObject(2) != null;
                            int valueOffset = 6; // 1..5 fixed then sort columns
                            int sortCount = mappedCount;
                            int aValueOffset = valueOffset + sortCount;
                            int bValueOffset = aValueOffset + va;
                            int tokenOffset = bValueOffset + vb;
                            Object[] rawA = new Object[va];
                            for (int i = 0; i < va; i++) {
                                rawA[i] = ResultStorage.readValue(rs, aValueOffset + i, storageAValues.get(i));
                            }
                            Object[] rawB = new Object[vb];
                            for (int i = 0; i < vb; i++) {
                                rawB[i] = ResultStorage.readValue(rs, bValueOffset + i, storageBValues.get(i));
                            }
                            String[] act = new String[mappedCount];
                            String[] bct = new String[mappedCount];
                            for (int t = 0; t < mappedCount; t++) {
                                act[t] = rs.getString(tokenOffset + 2 * t);
                                bct[t] = rs.getString(tokenOffset + 2 * t + 1);
                            }
                            DiffRowState state;
                            StringBuilder diffFlags = new StringBuilder(dCount);
                            StringBuilder leftPresent = new StringBuilder(dCount);
                            StringBuilder rightPresent = new StringBuilder(dCount);
                            Object[] leftValues = new Object[dCount];
                            Object[] rightValues = new Object[dCount];
                            boolean anyDiff = false;
                            boolean importantDiff = false;
                            if (stateRank == 0) {
                                for (int i = 0; i < dCount; i++) {
                                    DiffColumnRule rule = displayRules.get(i);
                                    boolean differs;
                                    if (rule.mapped()) {
                                        int tokenIndex = tokenIndexByDisplay[i];
                                        differs = !DiffValueComparator.tokensEqual(act[tokenIndex], bct[tokenIndex], rule);
                                    } else {
                                        differs = true;
                                    }
                                    if (differs) {
                                        anyDiff = true;
                                        if (rule.important()) {
                                            importantDiff = true;
                                        }
                                    }
                                    diffFlags.append(differs ? '1' : '0');
                                }
                                state = importantDiff ? DiffRowState.CHANGED : DiffRowState.EQUAL;
                                if (state == DiffRowState.EQUAL) {
                                    summaryCounts[0]++;
                                    if (anyDiff) {
                                        summaryCounts[4]++;
                                    }
                                } else {
                                    summaryCounts[3]++;
                                }
                            } else if (stateRank == 1) {
                                state = DiffRowState.REMOVED;
                                summaryCounts[2]++;
                                for (int i = 0; i < dCount; i++) {
                                    diffFlags.append('0');
                                }
                            } else {
                                state = DiffRowState.ADDED;
                                summaryCounts[1]++;
                                for (int i = 0; i < dCount; i++) {
                                    diffFlags.append('0');
                                }
                            }
                            for (int i = 0; i < dCount; i++) {
                                DiffColumnRule rule = displayRules.get(i);
                                boolean leftCol = rule.columnA() != null;
                                boolean rightCol = rule.columnB() != null;
                                leftPresent.append(leftCol ? '1' : '0');
                                rightPresent.append(rightCol ? '1' : '0');
                                if (state != DiffRowState.ADDED && leftCol) {
                                    int readIndex = i;
                                    int valueIndex = valueIndexByDisplayA[readIndex];
                                    leftValues[i] = valueIndex >= 0 ? rawA[valueIndex] : null;
                                }
                                if (state != DiffRowState.REMOVED && rightCol) {
                                    int readIndex = i;
                                    int valueIndex = valueIndexByDisplayB[readIndex];
                                    rightValues[i] = valueIndex >= 0 ? rawB[valueIndex] : null;
                                }
                            }
                            insert.setLong(1, seq);
                            insert.setString(2, state.name());
                            insert.setString(3, diffFlags.toString());
                            insert.setString(4, leftPresent.toString());
                            insert.setString(5, rightPresent.toString());
                            int param = 6;
                            for (int i = 0; i < dCount; i++) {
                                ResultStorage.bindValue(insert, param++, leftValues[i], resultLeftStorage.get(i));
                                ResultStorage.bindValue(insert, param++, rightValues[i], resultRightStorage.get(i));
                            }
                            insert.addBatch();
                            pending++;
                            if (pending >= BATCH) {
                                cancel.check();
                                insert.executeBatch();
                                if (progress != null) {
                                    progress.accept(rowSeq[0]);
                                }
                                pending = 0;
                            }
                        }
                        if (pending > 0) {
                            cancel.check();
                            insert.executeBatch();
                        }
                        if (progress != null) {
                            progress.accept(rowSeq[0]);
                        }
                    }
                } finally {
                    cancel.clear(query);
                    cancel.clear(insert);
                }
            }
            try (Statement index = connection.createStatement()) {
                index.executeUpdate("CREATE INDEX " + SqlIdentifiers.quote("difidx_" + id + "_state")
                        + " ON " + SqlIdentifiers.quote(resultTable) + " ("
                        + SqlIdentifiers.quote("row_state") + ")");
            } catch (SQLException ignored) {
                // Index is an optimization; result correctness does not depend on it.
            }
            return null;
        });
        } catch (RuntimeException e) {
            if (cancel.isCancelled() && !(e instanceof java.util.concurrent.CancellationException)) {
                throw new DiffCancellation.DiffCancelledException();
            }
            throw e;
        }
        DiffSummary summary = new DiffSummary(summaryCounts[0], summaryCounts[1], summaryCounts[2],
                summaryCounts[3], rowSeq[0], summaryCounts[4]);
        DiffResultSession result = new DiffResultSession(session, resultTable,
                displayColumns, resultLeftStorage, resultRightStorage, currentConfig, summary,
                workspaceGeneration);
        consumed = true;
        return result;
    }

    private void resetDupIndex(Connection connection, String table, DiffCancellation cancel)
            throws SQLException {
        String sql = "UPDATE " + SqlIdentifiers.quote(table) + " SET "
                + SqlIdentifiers.quote("dup_index") + " = 0";
        try (Statement st = connection.createStatement()) {
            cancel.register(st);
            try {
                cancel.check();
                cancel.run(st, () -> st.executeUpdate(sql));
            } finally {
                cancel.clear(st);
            }
        }
    }

    private void assignDupIndex(Connection connection, String table, DiffCancellation cancel)
            throws SQLException {
        List<Integer> dupSortTokenColumns = new ArrayList<>();
        for (int i = 0; i < displayRules.size(); i++) {
            DiffColumnRule rule = displayRules.get(i);
            if (!rule.mapped()) {
                continue;
            }
            if (isEffectiveKey(rule)) {
                continue;
            }
            dupSortTokenColumns.add(tokenIndexByDisplay[i]);
        }
        String quoted = SqlIdentifiers.quote(table);
        StringBuilder select = new StringBuilder("SELECT ").append(SqlIdentifiers.quote("row_id"))
                .append(", ").append(SqlIdentifiers.quote("key_norm"))
                .append(", ").append(SqlIdentifiers.quote("source_ord"));
        for (int tokenCol : dupSortTokenColumns) {
            select.append(", ").append(SqlIdentifiers.quote("ds_" + tokenCol));
        }
        select.append(" FROM ").append(quoted).append(" ORDER BY ")
                .append(SqlIdentifiers.quote("key_norm")).append(", ")
                .append(SqlIdentifiers.quote("source_ord"));
        Map<String, List<DupRow>> groups = new LinkedHashMap<>();
        try (Statement st = connection.createStatement()) {
            cancel.register(st);
            try {
                cancel.check();
                try (ResultSet rs = st.executeQuery(select.toString())) {
                    while (rs.next()) {
                        cancel.check();
                        String key = rs.getString(2);
                        long sourceOrd = rs.getLong(3);
                        String[] tokens = new String[dupSortTokenColumns.size()];
                        for (int i = 0; i < tokens.length; i++) {
                            tokens[i] = rs.getString(4 + i);
                        }
                        groups.computeIfAbsent(key == null ? "" : key, k -> new ArrayList<>())
                                .add(new DupRow(rs.getLong(1), sourceOrd, tokens));
                    }
                }
            } finally {
                cancel.clear(st);
            }
        }
        String updateSql = "UPDATE " + quoted + " SET " + SqlIdentifiers.quote("dup_index")
                + " = ? WHERE " + SqlIdentifiers.quote("row_id") + " = ?";
        try (PreparedStatement ps = connection.prepareStatement(updateSql)) {
            cancel.register(ps);
            try {
                int pending = 0;
                for (List<DupRow> rows : groups.values()) {
                    rows.sort((left, right) -> {
                        for (int i = 0; i < left.tokens.length; i++) {
                            int cmp = compareTokenStrings(left.tokens[i], right.tokens[i]);
                            if (cmp != 0) {
                                return cmp;
                            }
                        }
                        return Long.compare(left.sourceOrd, right.sourceOrd);
                    });
                    for (int i = 0; i < rows.size(); i++) {
                        ps.setLong(1, i);
                        ps.setLong(2, rows.get(i).rowId);
                        ps.addBatch();
                        pending++;
                        if (pending >= BATCH) {
                            cancel.check();
                            ps.executeBatch();
                            pending = 0;
                        }
                    }
                }
                if (pending > 0) {
                    cancel.check();
                    ps.executeBatch();
                }
            } finally {
                cancel.clear(ps);
            }
        }
    }

    private record DupRow(long rowId, long sourceOrd, String[] tokens) {
    }

    private boolean isEffectiveKey(DiffColumnRule rule) {
        for (DiffColumnRule key : effectiveKeyRules) {
            if (key.sameStructure(rule)
                    || (java.util.Objects.equals(key.columnA(), rule.columnA())
                    && java.util.Objects.equals(key.columnB(), rule.columnB()))) {
                return true;
            }
        }
        return false;
    }

    static int compareTokenStrings(String left, String right) {
        if (left == null && right == null) {
            return 0;
        }
        if (left == null) {
            return -1;
        }
        if (right == null) {
            return 1;
        }
        byte[] lb = left.getBytes(StandardCharsets.UTF_8);
        byte[] rb = right.getBytes(StandardCharsets.UTF_8);
        int n = Math.min(lb.length, rb.length);
        for (int i = 0; i < n; i++) {
            int a = lb[i] & 0xff;
            int b = rb[i] & 0xff;
            if (a != b) {
                return Integer.compare(a, b);
            }
        }
        return Integer.compare(lb.length, rb.length);
    }

    private void createResultTable(Connection connection) throws SQLException {
        StringBuilder ddl = new StringBuilder("CREATE LOCAL TEMPORARY TABLE ")
                .append(SqlIdentifiers.quote(resultTable)).append(" (")
                .append(SqlIdentifiers.quote("row_seq")).append(" BIGINT PRIMARY KEY, ")
                .append(SqlIdentifiers.quote("row_state")).append(" VARCHAR NOT NULL, ")
                .append(SqlIdentifiers.quote("diff_flags")).append(" VARCHAR NOT NULL, ")
                .append(SqlIdentifiers.quote("left_present")).append(" VARCHAR NOT NULL, ")
                .append(SqlIdentifiers.quote("right_present")).append(" VARCHAR NOT NULL");
        for (int i = 0; i < displayRules.size(); i++) {
            ddl.append(", ").append(SqlIdentifiers.quote("l" + i)).append(' ')
                    .append(resultLeftStorage.get(i).h2Type());
            ddl.append(", ").append(SqlIdentifiers.quote("r" + i)).append(' ')
                    .append(resultRightStorage.get(i).h2Type());
        }
        ddl.append(')');
        try (Statement st = connection.createStatement()) {
            st.execute(ddl.toString());
        } catch (SQLException e) {
            throw new StorageException("Could not create diff result table: " + e.getMessage(), e);
        }
    }

    private String buildResultInsertSql(int dCount) {
        StringBuilder columns = new StringBuilder();
        StringBuilder values = new StringBuilder();
        String[] fixed = {"row_seq", "row_state", "diff_flags", "left_present", "right_present"};
        for (int i = 0; i < fixed.length; i++) {
            if (i > 0) {
                columns.append(", ");
                values.append(", ");
            }
            columns.append(SqlIdentifiers.quote(fixed[i]));
            values.append('?');
        }
        for (int i = 0; i < dCount; i++) {
            columns.append(", ").append(SqlIdentifiers.quote("l" + i))
                    .append(", ").append(SqlIdentifiers.quote("r" + i));
            values.append(", ?, ?");
        }
        return "INSERT INTO " + SqlIdentifiers.quote(resultTable) + " (" + columns + ") VALUES (" + values + ")";
    }

    private String buildUnionSql(int va, int vb, int mappedCount) {
        String qa = SqlIdentifiers.quote(tableA);
        String qb = SqlIdentifiers.quote(tableB);
        StringBuilder matched = new StringBuilder();
        matched.append("SELECT a.").append(SqlIdentifiers.quote("row_id")).append(" AS a_id, b.")
                .append(SqlIdentifiers.quote("row_id")).append(" AS b_id, 0 AS state_rank, a.")
                .append(SqlIdentifiers.quote("dup_index")).append(" AS dup_index, a.")
                .append(SqlIdentifiers.quote("source_ord")).append(" AS source_ord");
        StringBuilder removed = new StringBuilder();
        removed.append("SELECT a.").append(SqlIdentifiers.quote("row_id"))
                .append(" AS a_id, CAST(NULL AS BIGINT) AS b_id, 1 AS state_rank, a.")
                .append(SqlIdentifiers.quote("dup_index")).append(" AS dup_index, a.")
                .append(SqlIdentifiers.quote("source_ord")).append(" AS source_ord");
        StringBuilder added = new StringBuilder();
        added.append("SELECT CAST(NULL AS BIGINT) AS a_id, b.")
                .append(SqlIdentifiers.quote("row_id"))
                .append(" AS b_id, 2 AS state_rank, b.")
                .append(SqlIdentifiers.quote("dup_index")).append(" AS dup_index, b.")
                .append(SqlIdentifiers.quote("source_ord")).append(" AS source_ord");
        for (int i = 0; i < mappedCount; i++) {
            String alias = "s" + i;
            matched.append(", a.").append(SqlIdentifiers.quote(alias)).append(" AS ")
                    .append(SqlIdentifiers.quote(alias));
            removed.append(", a.").append(SqlIdentifiers.quote(alias)).append(" AS ")
                    .append(SqlIdentifiers.quote(alias));
            added.append(", b.").append(SqlIdentifiers.quote(alias)).append(" AS ")
                    .append(SqlIdentifiers.quote(alias));
        }
        for (int i = 0; i < va; i++) {
            String alias = "av" + i;
            matched.append(", a.").append(SqlIdentifiers.quote("v" + i)).append(" AS ")
                    .append(SqlIdentifiers.quote(alias));
            removed.append(", a.").append(SqlIdentifiers.quote("v" + i)).append(" AS ")
                    .append(SqlIdentifiers.quote(alias));
            added.append(", CAST(NULL AS ").append(storageAValues.get(i).h2Type()).append(") AS ")
                    .append(SqlIdentifiers.quote(alias));
        }
        for (int i = 0; i < vb; i++) {
            String alias = "bv" + i;
            matched.append(", b.").append(SqlIdentifiers.quote("v" + i)).append(" AS ")
                    .append(SqlIdentifiers.quote(alias));
            removed.append(", CAST(NULL AS ").append(storageBValues.get(i).h2Type()).append(") AS ")
                    .append(SqlIdentifiers.quote(alias));
            added.append(", b.").append(SqlIdentifiers.quote("v" + i)).append(" AS ")
                    .append(SqlIdentifiers.quote(alias));
        }
        for (int t = 0; t < mappedCount; t++) {
            String act = "act" + t;
            String bct = "bct" + t;
            matched.append(", a.").append(SqlIdentifiers.quote("ct_" + t)).append(" AS ")
                    .append(SqlIdentifiers.quote(act));
            matched.append(", b.").append(SqlIdentifiers.quote("ct_" + t)).append(" AS ")
                    .append(SqlIdentifiers.quote(bct));
            removed.append(", a.").append(SqlIdentifiers.quote("ct_" + t)).append(" AS ")
                    .append(SqlIdentifiers.quote(act));
            removed.append(", CAST(NULL AS VARCHAR) AS ").append(SqlIdentifiers.quote(bct));
            added.append(", CAST(NULL AS VARCHAR) AS ").append(SqlIdentifiers.quote(act));
            added.append(", b.").append(SqlIdentifiers.quote("ct_" + t)).append(" AS ")
                    .append(SqlIdentifiers.quote(bct));
        }
        String joinCondition = " ON a." + SqlIdentifiers.quote("key_norm") + " = b."
                + SqlIdentifiers.quote("key_norm") + " AND a." + SqlIdentifiers.quote("dup_index")
                + " = b." + SqlIdentifiers.quote("dup_index");
        StringBuilder sql = new StringBuilder("SELECT * FROM (\n");
        sql.append(matched).append("\nFROM ").append(qa).append(" a INNER JOIN ").append(qb)
                .append(" b").append(joinCondition);
        sql.append("\nUNION ALL\n");
        sql.append(removed).append("\nFROM ").append(qa).append(" a LEFT JOIN ").append(qb)
                .append(" b").append(joinCondition).append(" WHERE b.")
                .append(SqlIdentifiers.quote("row_id")).append(" IS NULL");
        sql.append("\nUNION ALL\n");
        sql.append(added).append("\nFROM ").append(qb).append(" b LEFT JOIN ").append(qa)
                .append(" a").append(joinCondition).append(" WHERE a.")
                .append(SqlIdentifiers.quote("row_id")).append(" IS NULL");
        sql.append("\n) m ORDER BY ");
        int keyCount = effectiveKeyRules.size();
        for (int i = 0; i < keyCount; i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(SqlIdentifiers.quote("s" + i));
        }
        sql.append(", state_rank, dup_index, source_ord");
        return sql.toString();
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            if (consumed) {
                return;
            }
        }
        session.close();
    }

    /** Marks closed for results without closing when consumed; used by engine failure paths. */
    void closeOnFailure() {
        close();
    }
}
