package net.weichware.jtable.grid;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.EditCoordinator;
import net.weichware.jtable.model.EditService;
import net.weichware.jtable.model.SchemaIntrospector;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.model.TypeConverter;
import net.weichware.jtable.storage.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GridSqlTest {

    private record Env(Workspace workspace, SettingsStore store, TableMeta meta) implements AutoCloseable {
        @Override
        public void close() {
            workspace.close();
            store.close();
        }
    }

    private static Env env(Path root, String ddl, String seedSql, String table) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        Workspace ws = Workspace.createInMemory(locator, store);
        ws.withConnection(c -> {
            try (Statement st = c.createStatement()) {
                st.execute(ddl);
                if (seedSql != null) {
                    for (String sql : seedSql.split(";")) {
                        if (!sql.isBlank()) {
                            st.execute(sql);
                        }
                    }
                }
            }
            return null;
        });
        TableMeta meta = ws.loadTable(new TableRef("PUBLIC", table));
        return new Env(ws, store, meta);
    }

    @Test
    void sortStateCyclesSingleAndMultiColumnPriorities() {
        SortState state = SortState.empty();
        state = state.click("a", false);
        assertThat(state.keys()).containsExactly(new SortKey("a", SortDirection.ASC));
        state = state.click("a", false);
        assertThat(state.keys()).containsExactly(new SortKey("a", SortDirection.DESC));
        state = state.click("a", false);
        assertThat(state.isEmpty()).isTrue();

        state = state.click("a", false).click("b", true).click("c", true);
        assertThat(state.priorityOf("a")).isEqualTo(1);
        assertThat(state.priorityOf("b")).isEqualTo(2);
        assertThat(state.priorityOf("c")).isEqualTo(3);
        state = state.click("b", true); // asc -> desc
        assertThat(state.directionOf("b")).isEqualTo(SortDirection.DESC);
        state = state.click("b", true); // desc -> removed
        assertThat(state.priorityOf("b")).isZero();
        assertThat(state.keys()).containsExactly(
                new SortKey("a", SortDirection.ASC), new SortKey("c", SortDirection.ASC));
        // plain click replaces multi-sort
        state = state.click("d", false);
        assertThat(state.keys()).containsExactly(new SortKey("d", SortDirection.ASC));
    }

    @Test
    void filterPredicateGeneratesChunkedInNullFalsyAndEmptySelectionSemantics(@TempDir Path root) throws Exception {
        Env env = env(root,
                "CREATE TABLE t(id INT PRIMARY KEY, grp INT, name VARCHAR(30), num DECIMAL(10,2))",
                "INSERT INTO t VALUES (1,1,'a',1.0); INSERT INTO t VALUES (2,2,'b',2.0); "
                        + "INSERT INTO t VALUES (3,2,NULL,NULL)",
                "T");
        try (env) {
            TableMeta meta = env.meta();
            ColumnMeta grp = meta.column("GRP");
            Map<String, Object> values = new LinkedHashMap<>();
            for (int i = 0; i < 1100; i++) {
                values.put(Integer.toString(i), (long) i);
            }
            QuerySql inQuery = SqlQueryBuilder.countSql(meta,
                    FilterSet.empty().with("GRP", ColumnFilter.active(values, true)));
            assertThat(inQuery.params()).hasSize(1100 + 0);
            // 500 params per IN chunk + trailing null -> 3 IN chunks
            assertThat(inQuery.sql()).contains("IN (?, ?,", "OR", "IS NULL");
            int placeholders = inQuery.sql().length() - inQuery.sql().replace("?", "").length();
            assertThat(placeholders).isEqualTo(1100);

            // Execute semantics: NULL separate, BigDecimal numeric equality through typed binding.
            long nullOnly = GridDataService.count(env.workspace(), meta,
                    FilterSet.empty().with("NAME", ColumnFilter.active(Map.of(), true)));
            assertThat(nullOnly).isEqualTo(1);
            long emptyFalse = GridDataService.count(env.workspace(), meta,
                    FilterSet.empty().with("NAME", ColumnFilter.active(Map.of(), false)));
            assertThat(emptyFalse).isZero();
            assertThat(SqlQueryBuilder.countSql(meta,
                    FilterSet.empty().with("NAME", ColumnFilter.active(Map.of(), false))).sql()).contains("FALSE");

            BigDecimal oneZero = new BigDecimal("1.0");
            Map<String, Object> numSel = new LinkedHashMap<>();
            numSel.put(TypeConverter.canonicalKey(oneZero), oneZero);
            long numCount = GridDataService.count(env.workspace(), meta,
                    FilterSet.empty().with("NUM", ColumnFilter.active(numSel, true)));
            assertThat(numCount).isEqualTo(2); // value 1.00 + NULL

            // Other column filter AND own column OR values/NULL.
            long combo = GridDataService.count(env.workspace(), meta,
                    FilterSet.empty()
                            .with("GRP", ColumnFilter.active(Map.of("2", 2L), false))
                            .with("NAME", ColumnFilter.active(Map.of("b", "b"), true)));
            assertThat(combo).isEqualTo(2); // rows 2 and 3
        }
    }

    @Test
    void typedInFilterMatchesDecimalDateAndEscapedSearch(@TempDir Path root) throws Exception {
        Env env = env(root,
                "CREATE TABLE t(id INT PRIMARY KEY, d DATE, tm TIME, ts TIMESTAMP, txt VARCHAR(50), amt DECIMAL(10,2))",
                "INSERT INTO t VALUES (1, DATE '2024-01-02', TIME '10:11:12', TIMESTAMP '2024-01-02 10:11:12', '100% a_b\\c', 1.50);"
                        + "INSERT INTO t VALUES (2, DATE '2024-01-03', TIME '11:00:00', TIMESTAMP '2024-01-03 11:00:00', 'plain', 2.50)",
                "T");
        try (env) {
            TableMeta meta = env.meta();
            Map<String, Object> dateSel = Map.of("2024-01-02", LocalDate.of(2024, 1, 2));
            assertThat(GridDataService.count(env.workspace(), meta,
                    FilterSet.empty().with("D", ColumnFilter.active(dateSel, false)))).isEqualTo(1);
            Map<String, Object> timeSel = Map.of("10:11:12", LocalTime.of(10, 11, 12));
            assertThat(GridDataService.count(env.workspace(), meta,
                    FilterSet.empty().with("TM", ColumnFilter.active(timeSel, false)))).isEqualTo(1);
            Map<String, Object> tsSel = Map.of("2024-01-02T10:11:12", LocalDateTime.of(2024, 1, 2, 10, 11, 12));
            assertThat(GridDataService.count(env.workspace(), meta,
                    FilterSet.empty().with("TS", ColumnFilter.active(tsSel, false)))).isEqualTo(1);

            DistinctValuesService.DistinctValuesResult result = DistinctValuesService.fetch(
                    env.workspace(), meta, "TXT", FilterSet.empty(), "%", DisplayFormats.defaults());
            assertThat(result.values()).extracting(DistinctValuesService.FilterValue::displayText)
                    .containsExactly("100% a_b\\c");
            DistinctValuesService.DistinctValuesResult under = DistinctValuesService.fetch(
                    env.workspace(), meta, "TXT", FilterSet.empty(), "_", DisplayFormats.defaults());
            assertThat(under.values()).hasSize(1);
            DistinctValuesService.DistinctValuesResult slash = DistinctValuesService.fetch(
                    env.workspace(), meta, "TXT", FilterSet.empty(), "\\", DisplayFormats.defaults());
            assertThat(slash.values()).hasSize(1);
        }
    }

    @Test
    void distinctValuesHonorOtherFiltersExcludeOwnFilterAndReportNullAndNonListable(@TempDir Path root)
            throws Exception {
        Env env = env(root,
                "CREATE TABLE t(id INT PRIMARY KEY, grp INT, val VARCHAR(20), bin BLOB, clob CLOB)",
                "INSERT INTO t VALUES (1,1,'x',X'0102','abc'); INSERT INTO t VALUES (2,1,'y',NULL,NULL);"
                        + " INSERT INTO t VALUES (3,2,'x',NULL,NULL); INSERT INTO t VALUES (4,2,NULL,NULL,NULL);"
                        + " INSERT INTO t VALUES (5,1,NULL,NULL,NULL)",
                "T");
        try (env) {
            TableMeta meta = env.meta();
            FilterSet filters = FilterSet.empty()
                    .with("GRP", ColumnFilter.active(Map.of("1", 1L), false))
                    // own filter on VAL must be excluded when listing VAL
                    .with("VAL", ColumnFilter.active(Map.of("shouldNotApply", "x"), false));
            DistinctValuesService.DistinctValuesResult vals = DistinctValuesService.fetch(
                    env.workspace(), meta, "VAL", filters, null, DisplayFormats.defaults());
            assertThat(vals.values()).extracting(DistinctValuesService.FilterValue::displayText)
                    .containsExactly("x", "y");
            assertThat(vals.hasNull()).isTrue();
            assertThat(vals.truncated()).isFalse();

            // Own filter excluded but other filter still applied; search applied on top.
            DistinctValuesService.DistinctValuesResult search = DistinctValuesService.fetch(
                    env.workspace(), meta, "VAL", filters, "Y", DisplayFormats.defaults());
            assertThat(search.values()).extracting(DistinctValuesService.FilterValue::key).containsExactly("y");

            DistinctValuesService.DistinctValuesResult blob = DistinctValuesService.fetch(
                    env.workspace(), meta, "BIN", FilterSet.empty(), null, DisplayFormats.defaults());
            assertThat(blob.listable()).isFalse();
            assertThat(blob.values()).isEmpty();
            assertThat(blob.hasNull()).isTrue();

            ColumnFilter selectedWithHidden = ColumnFilter.active(
                    new LinkedHashMap<>(Map.of("x", "x", "hidden", "hidden")), false);
            assertThat(DistinctValuesService.countSelectedNotInList(selectedWithHidden, vals)).isEqualTo(1);
        }
    }

    @Test
    void distinctValuesTruncateAtThousandPlusProbe(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (Workspace ws = Workspace.createInMemory(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE t(id INT PRIMARY KEY, v INT)");
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO t VALUES (?, ?)")) {
                    for (int i = 0; i < 1005; i++) {
                        ps.setInt(1, i);
                        ps.setInt(2, i);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                return null;
            });
            TableMeta meta = ws.loadTable(new TableRef("PUBLIC", "T"));
            DistinctValuesService.DistinctValuesResult all = DistinctValuesService.fetch(
                    ws, meta, "V", FilterSet.empty(), null, DisplayFormats.defaults());
            assertThat(all.values()).hasSize(1000);
            assertThat(all.truncated()).isTrue();
            FilterPopupState state = new FilterPopupState("V", ColumnFilter.inactive());
            state.setLoadedList(all, "");
            assertThat(state.selectAllEnabled()).isFalse();
            assertThat(state.selectAllVisible()).isFalse();
            assertThat(state.message()).contains("truncated");

            DistinctValuesService.DistinctValuesResult narrowed = DistinctValuesService.fetch(
                    ws, meta, "V", FilterSet.empty(), "100", DisplayFormats.defaults());
            assertThat(narrowed.values()).hasSizeLessThanOrEqualTo(1000);
            assertThat(narrowed.values()).extracting(DistinctValuesService.FilterValue::key).contains("1004");
        } finally {
            store.close();
        }
    }

    @Test
    void filterPopupSelectionCapAndApplyNormalization() {
        FilterPopupState state = new FilterPopupState("c", ColumnFilter.inactive());
        for (int i = 0; i < 5000; i++) {
            assertThat(state.toggleValue(Integer.toString(i), (long) i)).isTrue();
        }
        assertThat(state.toggleValue("5000", 5000L)).isFalse();
        assertThat(state.message()).contains("5,000");
        state.selectNone();
        assertThat(state.selectedCount()).isZero();

        // Complete unfiltered list fully selected plus NULL/no-null normalizes inactive.
        DistinctValuesService.DistinctValuesResult complete = new DistinctValuesService.DistinctValuesResult(
                List.of(new DistinctValuesService.FilterValue("1", 1L, "1"),
                        new DistinctValuesService.FilterValue("2", 2L, "2")), false, true, true);
        FilterPopupState all = new FilterPopupState("c", ColumnFilter.inactive());
        all.setLoadedList(complete, "");
        assertThat(all.selectAllVisible()).isTrue();
        assertThat(all.applyFilter().isActive()).isTrue(); // NULL not selected yet
        all.toggleNull();
        assertThat(all.applyFilter().isActive()).isFalse(); // all values + NULL -> inactive

        // Search active: Select All selects displayed values only and does not normalize to inactive.
        FilterPopupState searched = new FilterPopupState("c", ColumnFilter.inactive());
        searched.setLoadedList(complete, "1");
        assertThat(searched.selectAllVisible()).isTrue();
        assertThat(searched.applyFilter().isActive()).isTrue();

        // Empty selection + NULL unchecked => active FALSE; NULL only => active IS NULL.
        FilterPopupState empty = new FilterPopupState("c", ColumnFilter.inactive());
        empty.setLoadedList(complete, "");
        assertThat(empty.applyFilter().isActive()).isTrue();
        assertThat(empty.applyFilter().selectedValues()).isEmpty();
        assertThat(empty.applyFilter().includeNull()).isFalse();
        empty.toggleNull();
        ColumnFilter nullOnly = empty.applyFilter();
        assertThat(nullOnly.isActive()).isTrue();
        assertThat(nullOnly.includeNull()).isTrue();
        assertThat(nullOnly.selectedValues()).isEmpty();
        assertThat(empty.clearFilter().isActive()).isFalse();
    }

    @Test
    void directPagesSortTiebreakersAndMaterializedKeyPagesWorkOnH2(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (Workspace ws = Workspace.createInMemory(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE t(a INT, b INT, grp INT, name VARCHAR(20), data CLOB, PRIMARY KEY(b, a))");
                    st.execute("CREATE TABLE r(v VARCHAR(20), code INT, doc BLOB)");
                    st.execute("CREATE TABLE pk_dense(id BIGINT PRIMARY KEY, v VARCHAR(20))");
                    st.execute("CREATE TABLE norowid_less(v VARCHAR(20))");
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO t VALUES (?, ?, ?, ?, ?)")) {
                    for (int i = 0; i < 300; i++) {
                        ps.setInt(1, i);
                        ps.setInt(2, i % 3);
                        ps.setInt(3, i % 5);
                        ps.setString(4, "name-" + (i % 7));
                        ps.setString(5, "clob-" + i);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO r VALUES (?, ?, ?)")) {
                    for (int i = 0; i < 600; i++) {
                        ps.setString(1, "v" + i);
                        ps.setInt(2, i % 4);
                        ps.setBytes(3, new byte[]{(byte) i});
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO pk_dense VALUES (?, ?)")) {
                    for (int i = 0; i < 600; i++) {
                        ps.setLong(1, i + 1);
                        ps.setString(2, "pk-" + i);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                return null;
            });
            TableMeta t = ws.loadTable(new TableRef("PUBLIC", "T"));
            // PK order is (b, a) from KEY_SEQ, not metadata listing order.
            assertThat(t.primaryKeyColumns()).extracting(ColumnMeta::name).containsExactly("B", "A");
            // Default order: PK ascending (b, a); tiebreakers appended after user sort.
            List<SqlQueryBuilder.OrderTerm> order = SqlQueryBuilder.effectiveOrder(t,
                    List.of(new SortKey("NAME", SortDirection.DESC)));
            assertThat(order).extracting(SqlQueryBuilder.OrderTerm::columnName).containsExactly("NAME", "B", "A");
            assertThat(order.get(0).direction()).isEqualTo(SortDirection.DESC);

            // Direct page with user sort and hidden PK tiebreakers, CLOB projected as length.
            FilterSet filter = FilterSet.empty().with("GRP", ColumnFilter.active(Map.of("1", 1), false));
            assertThat(GridDataService.count(ws, t, filter)).isEqualTo(60);
            List<SortKey> sorts = List.of(new SortKey("NAME", SortDirection.ASC));
            Object[][] page = GridDataService.fetchDirectPage(ws, t, filter, sorts, 0, 256);
            assertThat(page.length).isEqualTo(60);
            assertThat(page[0][3]).isEqualTo("name-0");
            assertThat(page[0][4]).isInstanceOf(Long.class); // CLOB summary length
            Object[][] deep = GridDataService.fetchDirectPage(ws, t, FilterSet.empty(), List.of(), 256, 256);
            assertThat(deep.length).isEqualTo(44);

            // Materialized path on composite-PK table.
            try (Workspace.Session session = ws.openSession()) {
                String temp = "\"jmat\"";
                GridDataService.materializeKeys(session, t, filter, sorts, "jmat");
                Object[][] matPage = GridDataService.fetchMaterializedPage(session, t, "jmat", 0, 256);
                assertThat(matPage.length).isEqualTo(60);
                for (int i = 0; i < 60; i++) {
                    assertThat(matPage[i]).isEqualTo(page[i]);
                }
                Object[][] matTail = GridDataService.fetchMaterializedPage(session, t, "jmat", 50, 256);
                assertThat(matTail.length).isEqualTo(10);
                // Local temp table lives only in this session and disappears on close.
            }
            // Rowid table without PK: hidden _ROWID_ appended, materialized pages work.
            TableMeta r = ws.loadTable(new TableRef("PUBLIC", "R"));
            assertThat(r.usesRowId()).isTrue();
            assertThat(SqlQueryBuilder.selectPageSql(r, FilterSet.empty(), List.of(), 0, 10).sql())
                    .contains("_ROWID_ AS \"__jtab_rowid\"");
            Object[][] rowidDeep = GridDataService.fetchDirectPage(ws, r, FilterSet.empty(), List.of(), 500, 20);
            assertThat(rowidDeep.length).isEqualTo(20);
            assertThat(rowidDeep[0][0]).isEqualTo("v500");
            TableMeta pkDense = ws.loadTable(new TableRef("PUBLIC", "PK_DENSE"));
            assertThat(pkDense.hasPrimaryKey()).isTrue();
            Object[][] pkDeep = GridDataService.fetchDirectPage(ws, pkDense, FilterSet.empty(), List.of(),
                    500, 20);
            assertThat(pkDeep.length).isEqualTo(20);
            assertThat(pkDeep[0][1]).isEqualTo("pk-500");
            try (Workspace.Session session = ws.openSession()) {
                GridDataService.materializeKeys(session, r, FilterSet.empty(),
                        List.of(new SortKey("CODE", SortDirection.DESC)), "jmat_r");
                Object[][] rowidPage = GridDataService.fetchMaterializedPage(session, r, "jmat_r", 0, 10);
                assertThat(rowidPage.length).isEqualTo(10);
                assertThat(rowidPage[0][3]).isNotNull(); // hidden rowid
                RowIdentity identity = RowIdentity.fromRow(r, rowidPage[0]);
                assertThat(identity.keyColumns()).containsExactly("_ROWID_");
            }
            QueryCancel cancelled = new QueryCancel();
            cancelled.cancel();
            assertThatThrownBy(() -> GridDataService.count(ws, r, FilterSet.empty(), cancelled))
                    .isInstanceOf(CancellationException.class);
            assertThatThrownBy(() -> GridDataService.fetchDirectPage(ws, r, FilterSet.empty(), List.of(),
                    0, 10, 600, cancelled)).isInstanceOf(CancellationException.class);
            try (Workspace.Session session = ws.openSession()) {
                assertThatThrownBy(() -> GridDataService.materializeKeys(session, r, FilterSet.empty(),
                        List.of(new SortKey("CODE", SortDirection.DESC)), "jmat_cancelled", cancelled))
                        .isInstanceOf(CancellationException.class);
            }
            // METHODS check selection threshold semantics.
            assertThat(SqlQueryBuilder.shouldMaterialize(300_000, FilterSet.empty(), List.of())).isFalse();
            assertThat(SqlQueryBuilder.shouldMaterialize(300_000,
                    FilterSet.empty().with("GRP", ColumnFilter.active(Map.of("1", 1), false)), List.of())).isTrue();
            assertThat(SqlQueryBuilder.shouldMaterialize(250_000,
                    FilterSet.empty().with("GRP", ColumnFilter.active(Map.of("1", 1), false)), List.of())).isFalse();
            assertThat(SqlQueryBuilder.shouldMaterialize(300_000, FilterSet.empty(),
                    List.of(new SortKey("NAME", SortDirection.ASC)))).isTrue();
        } finally {
            store.close();
        }
    }

    @Test
    void defaultOrderKeyRangeFastPathDetectionHandlesDenseGapTextAndCompositeKeys(@TempDir Path root)
            throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (Workspace ws = Workspace.createInMemory(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE dense_pk(id BIGINT PRIMARY KEY, v VARCHAR(10))");
                    st.execute("INSERT INTO dense_pk VALUES (1, 'a'); INSERT INTO dense_pk VALUES (2, 'b');"
                            + " INSERT INTO dense_pk VALUES (3, 'c')");
                    st.execute("CREATE TABLE gap_pk(id BIGINT PRIMARY KEY, v VARCHAR(10))");
                    st.execute("INSERT INTO gap_pk VALUES (1, 'a'); INSERT INTO gap_pk VALUES (3, 'b');"
                            + " INSERT INTO gap_pk VALUES (5, 'c')");
                    st.execute("CREATE TABLE text_pk(id VARCHAR(10) PRIMARY KEY, v VARCHAR(10))");
                    st.execute("INSERT INTO text_pk VALUES ('a', 'a'); INSERT INTO text_pk VALUES ('b', 'b')");
                    st.execute("CREATE TABLE composite_pk(a INT, b INT, v VARCHAR(10), PRIMARY KEY(a, b))");
                    st.execute("INSERT INTO composite_pk VALUES (1, 1, 'x')");
                    st.execute("CREATE TABLE rowid_table(v VARCHAR(10))");
                    st.execute("INSERT INTO rowid_table VALUES ('a'); INSERT INTO rowid_table VALUES ('b')");
                }
                return null;
            });
            TableMeta dense = ws.loadTable(new TableRef("PUBLIC", "DENSE_PK"));
            TableMeta gap = ws.loadTable(new TableRef("PUBLIC", "GAP_PK"));
            TableMeta text = ws.loadTable(new TableRef("PUBLIC", "TEXT_PK"));
            TableMeta composite = ws.loadTable(new TableRef("PUBLIC", "COMPOSITE_PK"));
            TableMeta rowid = ws.loadTable(new TableRef("PUBLIC", "ROWID_TABLE"));

            assertThat(SqlQueryBuilder.orderedRangeKeyColumn(dense)).isEqualTo("ID");
            assertThat(SqlQueryBuilder.orderedRangeKeyColumn(gap)).isEqualTo("ID");
            assertThat(SqlQueryBuilder.orderedRangeKeyColumn(text)).isNull();
            assertThat(SqlQueryBuilder.orderedRangeKeyColumn(composite)).isNull();
            assertThat(SqlQueryBuilder.orderedRangeKeyColumn(rowid)).isEqualTo(RowIdentity.ROWID_COLUMN);

            assertThat(GridDataService.isOrderedRangeKeyDense(ws, dense, 3, null)).isTrue();
            assertThat(GridDataService.isOrderedRangeKeyDense(ws, dense, 4, null)).isFalse();
            assertThat(GridDataService.isOrderedRangeKeyDense(ws, gap, 3, null)).isFalse();
            assertThat(GridDataService.isOrderedRangeKeyDense(ws, text, 2, null)).isFalse();
            assertThat(GridDataService.isOrderedRangeKeyDense(ws, composite, 1, null)).isFalse();
            assertThat(GridDataService.isOrderedRangeKeyDense(ws, rowid, 2, null)).isTrue();

            // Materialized default order uses PK ordering and pages by position for non-range keys.
            try (Workspace.Session session = ws.openSession()) {
                GridDataService.materializeKeys(session, text, FilterSet.empty(), List.of(), "jmat_text");
                Object[][] page = GridDataService.fetchMaterializedPage(session, text, "jmat_text", 1, 5);
                assertThat(page.length).isEqualTo(1);
                assertThat(page[0][0]).isEqualTo("b");
            }
        } finally {
            store.close();
        }
    }

    @Test
    void largeDefaultOrderPrimaryKeyWithoutDenseRangeMaterializesKeys(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (Workspace ws = Workspace.createInMemory(locator, store)) {
            int rows = GridTuning.DIRECT_SORT_FILTER_ROW_THRESHOLD + 5;
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE dense_pk(id BIGINT PRIMARY KEY, v VARCHAR(20))");
                    st.execute("INSERT INTO dense_pk SELECT X, 'v' || X FROM SYSTEM_RANGE(1, " + rows + ")");
                    st.execute("CREATE TABLE gap_pk(id BIGINT PRIMARY KEY, v VARCHAR(20))");
                    st.execute("INSERT INTO gap_pk SELECT X * 2, 'v' || X FROM SYSTEM_RANGE(1, " + rows + ")");
                    st.execute("CREATE TABLE text_pk(id VARCHAR(20) PRIMARY KEY, v VARCHAR(20))");
                    st.execute("INSERT INTO text_pk VALUES ('a', 'a'), ('b', 'b')");
                }
                return null;
            });
            TableMeta dense = ws.loadTable(new TableRef("PUBLIC", "DENSE_PK"));
            TableMeta gap = ws.loadTable(new TableRef("PUBLIC", "GAP_PK"));
            TableMeta text = ws.loadTable(new TableRef("PUBLIC", "TEXT_PK"));

            assertThat(new TableGridBackend(ws, dense).shouldMaterialize(rows, FilterSet.empty(), List.of()))
                    .isFalse();
            assertThat(new TableGridBackend(ws, gap).shouldMaterialize(rows, FilterSet.empty(), List.of()))
                    .isTrue();
            // Non-integer PKs cannot use the dense range fast path regardless of row count.
            assertThat(new TableGridBackend(ws, text).shouldMaterialize(300_000, FilterSet.empty(), List.of()))
                    .isTrue();

            AtomicReference<String> error = new AtomicReference<>();
            GridDataController controller = new GridDataController(ws, gap, new GridDataController.Listener() {
                @Override
                public void onRefreshStarted() {
                }

                @Override
                public void onRefreshComplete() {
                }

                @Override
                public void onChunkLoaded(int firstRow, int lastRow) {
                }

                @Override
                public void onError(String message) {
                    error.set(message);
                }
            }, Runnable::run);
            controller.refreshAndAwait(FilterSet.empty(), List.of());
            assertThat(controller.error()).isNull();
            assertThat(error.get()).isNull();
            assertThat(controller.isMaterialized()).isTrue();
            assertThat(controller.serverRowCount()).isEqualTo(rows);
            int deepRow = rows - 3;
            assertThat(awaitRow(controller, deepRow)[1]).isEqualTo("v" + (deepRow + 1));
            controller.close();
        } finally {
            store.close();
        }
    }

    @Test
    void denseRangeFetchUsesSnapshotCountAfterConcurrentMidRangeDelete(@TempDir Path root) throws Exception {
        Env env = env(root,
                "CREATE TABLE t(id INT PRIMARY KEY, v VARCHAR(20))",
                "INSERT INTO t VALUES (1,'a'),(2,'b'),(3,'c'),(4,'d'),(5,'e'),"
                        + "(6,'f'),(7,'g'),(8,'h'),(9,'i'),(10,'j')",
                "T");
        try (env) {
            Workspace ws = env.workspace();
            TableMeta meta = env.meta();
            TableGridBackend backend = new TableGridBackend(ws, meta);
            // Prime the backend's cached dense-key snapshot before the delete.
            Object[][] initial = backend.fetchDirect(FilterSet.empty(), List.of(), 0, 5, 10, null);
            assertThat(initial.length).isEqualTo(5);
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("DELETE FROM t WHERE id = 5");
                }
                return null;
            });
            // Simulate the commit landing before its generation bump: cached snapshot validation
            // must reject the stale bounds/count and still return the shifted offset correctly.
            Object[][] preBumpPage = backend.fetchDirect(FilterSet.empty(), List.of(), 5, 5, 10, null);
            assertThat(preBumpPage.length).isEqualTo(4);
            assertThat(preBumpPage[0][0]).isEqualTo(7);
            assertThat(preBumpPage[3][0]).isEqualTo(10);
            ws.bumpGeneration();
            // Refresh-time count (10) is stale; offset 5 in the 9-row snapshot starts at id 7.
            Object[][] page = GridDataService.fetchDirectPage(ws, meta, FilterSet.empty(), List.of(),
                    5, 5, 10, null);
            assertThat(page.length).isEqualTo(4);
            assertThat(page[0][0]).isEqualTo(7);
            assertThat(page[3][0]).isEqualTo(10);
            // The backend's cached snapshot must be invalidated on the generation change too.
            Object[][] backendPage = backend.fetchDirect(FilterSet.empty(), List.of(), 5, 5, 10, null);
            assertThat(backendPage.length).isEqualTo(4);
            assertThat(backendPage[0][0]).isEqualTo(7);
            assertThat(backendPage[3][0]).isEqualTo(10);
        }
    }

    @Test
    void inPlaceCachedCellUpdateAcknowledgesGenerationForChunksAndSampling(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (Workspace ws = Workspace.createInMemory(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE t(id INT PRIMARY KEY, v VARCHAR(20))");
                    st.execute("INSERT INTO t SELECT X, 'v' || X FROM SYSTEM_RANGE(1, 600)");
                }
                return null;
            });
            TableMeta meta = ws.loadTable(new TableRef("PUBLIC", "T"));
            AtomicInteger chunkLoads = new AtomicInteger();
            AtomicReference<String> error = new AtomicReference<>();
            GridDataController controller = new GridDataController(ws, meta, new GridDataController.Listener() {
                @Override
                public void onRefreshStarted() {
                }

                @Override
                public void onRefreshComplete() {
                }

                @Override
                public void onChunkLoaded(int firstRow, int lastRow) {
                    chunkLoads.incrementAndGet();
                }

                @Override
                public void onError(String message) {
                    error.set(message);
                }
            }, Runnable::run);
            controller.refreshAndAwait(FilterSet.empty(), List.of());
            assertThat(controller.error()).isNull();
            Object[] row0 = awaitRow(controller, 0);
            RowIdentity identity = RowIdentity.fromRow(meta, row0);

            // Unrelated global generation bumps must not invalidate Fit Columns sampling.
            ws.bumpGeneration();
            Object[][] sampleBeforeEdit =
                    controller.fetchSampleRows(controller.contentToken(), 10, new QueryCancel());
            assertThat(sampleBeforeEdit.length).isGreaterThan(0);

            // Simulate a committed in-place edit with its exact edit generation.
            long editGeneration = ws.bumpGeneration();
            assertThat(controller.updateCachedCell(identity, "V", "edited", editGeneration)).isZero();
            int loadsAfterEdit = chunkLoads.get();
            controller.ensureChunk(2);
            long deadline = System.currentTimeMillis() + 10_000;
            while (chunkLoads.get() == loadsAfterEdit && System.currentTimeMillis() < deadline) {
                Thread.sleep(5);
            }
            assertThat(controller.isRowLoaded(2 * GridTuning.CHUNK_SIZE)).isTrue();
            assertThat(chunkLoads.get()).isGreaterThan(loadsAfterEdit);
            assertThat(error.get()).isNull();
            // Sampling (Fit Columns) must remain current immediately after the in-place edit.
            Object[][] sample = controller.fetchSampleRows(controller.contentToken(), 10, new QueryCancel());
            assertThat(sample.length).isGreaterThan(0);
            controller.close();
        } finally {
            store.close();
        }
    }

    @Test
    void refreshRetriesAndCompletesWhenGenerationChangesDuringPrepare(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (Workspace ws = Workspace.createInMemory(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE t(id INT PRIMARY KEY, v VARCHAR(20))");
                    st.execute("INSERT INTO t VALUES (1, 'a'), (2, 'b'), (3, 'c')");
                }
                return null;
            });
            TableMeta meta = ws.loadTable(new TableRef("PUBLIC", "T"));
            TableGridBackend delegate = new TableGridBackend(ws, meta);
            AtomicBoolean bumped = new AtomicBoolean();
            GridBackend backend = new GridBackend() {
                @Override
                public TableMeta meta() {
                    return delegate.meta();
                }

                @Override
                public long count(FilterSet filters, QueryCancel cancel) {
                    long count = delegate.count(filters, cancel);
                    if (bumped.compareAndSet(false, true)) {
                        ws.bumpGeneration();
                    }
                    return count;
                }

                @Override
                public boolean shouldMaterialize(long postFilterCount, FilterSet filters, List<SortKey> sorts) {
                    return delegate.shouldMaterialize(postFilterCount, filters, sorts);
                }

                @Override
                public boolean shouldMaterialize(long postFilterCount, FilterSet filters, List<SortKey> sorts,
                                                 QueryCancel cancel) {
                    return delegate.shouldMaterialize(postFilterCount, filters, sorts, cancel);
                }

                @Override
                public Object[][] fetchDirect(FilterSet filters, List<SortKey> sorts, long offset, int limit,
                                              long expectedRowCount, QueryCancel cancel) {
                    return delegate.fetchDirect(filters, sorts, offset, limit, expectedRowCount, cancel);
                }

                @Override
                public Materialization materialize(FilterSet filters, List<SortKey> sorts, QueryCancel cancel) {
                    return delegate.materialize(filters, sorts, cancel);
                }

                @Override
                public Object[][] fetchMaterialized(Materialization materialization, long offset, int limit) {
                    return delegate.fetchMaterialized(materialization, offset, limit);
                }

                @Override
                public void closeMaterialization(Materialization materialization) {
                    delegate.closeMaterialization(materialization);
                }
            };
            AtomicInteger completions = new AtomicInteger();
            AtomicReference<String> error = new AtomicReference<>();
            GridDataController controller = new GridDataController(ws, backend, new GridDataController.Listener() {
                @Override
                public void onRefreshStarted() {
                }

                @Override
                public void onRefreshComplete() {
                    completions.incrementAndGet();
                }

                @Override
                public void onChunkLoaded(int firstRow, int lastRow) {
                }

                @Override
                public void onError(String message) {
                    error.set(message);
                }
            }, Runnable::run);
            controller.refresh(FilterSet.empty(), List.of());
            long deadline = System.currentTimeMillis() + 10_000;
            while ((!controller.isReady() || controller.isLoading() || completions.get() == 0)
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(5);
            }
            assertThat(controller.isReady()).isTrue();
            assertThat(controller.isLoading()).isFalse();
            assertThat(controller.serverRowCount()).isEqualTo(3);
            assertThat(controller.error()).isNull();
            assertThat(error.get()).isNull();
            assertThat(completions.get()).isEqualTo(1);
            assertThat(bumped.get()).isTrue();
            controller.close();
        } finally {
            store.close();
        }
    }

    @Test
    void editCoordinatorReportsStoredCoercedValue(@TempDir Path root) throws Exception {
        Env env = env(root,
                "CREATE TABLE t(id INT PRIMARY KEY, d DECIMAL(10,2))",
                "INSERT INTO t VALUES (1, 1.23)",
                "T");
        try (env) {
            Workspace ws = env.workspace();
            TableMeta meta = env.meta();
            RowIdentity identity = new RowIdentity(List.of("ID"), List.of(1));
            AtomicReference<Object> updatedValue = new AtomicReference<>();
            AtomicReference<Long> updatedGeneration = new AtomicReference<>();
            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<String> updateError = new AtomicReference<>();
            EditCoordinator coordinator = new EditCoordinator(ws, meta, new EditCoordinator.Listener() {
                @Override
                public void onPendingChanged(int pendingCount) {
                }

                @Override
                public void onPendingCell(RowIdentity id, String columnName, Object pendingValue) {
                }

                @Override
                public void onUpdateFinished(RowIdentity id, String columnName, Object value, boolean wasUpdated,
                                             boolean rowVisible, boolean rowMissing, String errorMessage) {
                    updateError.set(errorMessage);
                    latch.countDown();
                }

                @Override
                public void onDeleteFinished(int requested, int count, String errorMessage) {
                }

                @Override
                public void onInsertFinished(String errorMessage) {
                }

                @Override
                public void onDataChanged() {
                }

                @Override
                public void onCellUpdated(RowIdentity id, String columnName, Object value, boolean wasUpdated,
                                          boolean rowVisible, boolean rowMissing, String errorMessage,
                                          long workspaceGeneration) {
                    updatedValue.set(value);
                    updatedGeneration.set(workspaceGeneration);
                }
            }, Runnable::run, () -> FilterSet.empty());
            long generationBefore = ws.generation();
            assertThat(coordinator.submitUpdate(identity, meta.column("D"), new BigDecimal("1.239"))).isTrue();
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(updateError.get()).isNull();
            assertThat((BigDecimal) updatedValue.get()).isEqualByComparingTo("1.24");
            assertThat(updatedGeneration.get()).isEqualTo(ws.generation()).isGreaterThan(generationBefore);
            assertThat(coordinator.awaitIdle(5000)).isTrue();
            Object stored = ws.withConnection(c -> EditService.fetchCell(c, meta, "D", identity));
            assertThat((BigDecimal) stored).isEqualByComparingTo("1.24");
        }
    }

    @Test
    void materializedPageAndSampleQueriesHonorCancellation(@TempDir Path root) throws Exception {
        Env env = env(root,
                "CREATE TABLE t(id INT PRIMARY KEY, v VARCHAR(20))",
                "INSERT INTO t VALUES (1,'a'),(2,'b'),(3,'c')",
                "T");
        try (env) {
            Workspace ws = env.workspace();
            TableMeta meta = env.meta();
            try (Workspace.Session session = ws.openSession()) {
                GridDataService.materializeKeys(session, meta, FilterSet.empty(),
                        List.of(new SortKey("V", SortDirection.DESC)), "jmat_cancel");
                QueryCancel cancelled = new QueryCancel();
                cancelled.cancel();
                assertThatThrownBy(() -> GridDataService.fetchMaterializedPage(session, meta, "jmat_cancel",
                        0, 10, cancelled)).isInstanceOf(CancellationException.class);
            }
            GridDataController controller = new GridDataController(ws, meta, new GridDataController.Listener() {
                @Override
                public void onRefreshStarted() {
                }

                @Override
                public void onRefreshComplete() {
                }

                @Override
                public void onChunkLoaded(int firstRow, int lastRow) {
                }

                @Override
                public void onError(String message) {
                }
            }, Runnable::run);
            controller.refreshAndAwait(FilterSet.empty(), List.of());
            QueryCancel cancelled = new QueryCancel();
            cancelled.cancel();
            assertThatThrownBy(() -> controller.fetchSampleRows(controller.contentToken(), 10, cancelled))
                    .isInstanceOf(CancellationException.class);
            controller.close();
        }
    }

    @Test
    void denseKeyFastPathHandlesBigintValuesNearMaxValue(@TempDir Path root) throws Exception {
        Env env = env(root,
                "CREATE TABLE pk_high(id BIGINT PRIMARY KEY, v VARCHAR(10))",
                "INSERT INTO pk_high VALUES (9223372036854775805, 'first'); "
                        + "INSERT INTO pk_high VALUES (9223372036854775806, 'second'); "
                        + "INSERT INTO pk_high VALUES (9223372036854775807, 'last')",
                "PK_HIGH");
        try (env) {
            TableMeta meta = env.meta();
            Object[][] all = GridDataService.fetchDirectPage(env.workspace(), meta,
                    FilterSet.empty(), List.of(), 0, 10);
            assertThat(all.length).isEqualTo(3);
            assertThat(all[0][1]).isEqualTo("first");
            assertThat(all[2][1]).isEqualTo("last");
            Object[][] middle = GridDataService.fetchDirectPage(env.workspace(), meta,
                    FilterSet.empty(), List.of(), 1, 1);
            assertThat(middle.length).isEqualTo(1);
            assertThat(middle[0][1]).isEqualTo("second");
            Object[][] tail = GridDataService.fetchDirectPage(env.workspace(), meta,
                    FilterSet.empty(), List.of(), 2, 2);
            assertThat(tail.length).isEqualTo(1);
            assertThat(tail[0][1]).isEqualTo("last");
        }
    }

    @Test
    void gridDataControllerLoadsDirectAndMaterializedChunksAndIgnoresStaleGeneration(@TempDir Path root)
            throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (Workspace ws = Workspace.createInMemory(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE t(id INT PRIMARY KEY, v VARCHAR(30))");
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO t VALUES (?, ?)")) {
                    for (int i = 0; i < 300; i++) {
                        ps.setInt(1, i);
                        ps.setString(2, "v" + i);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                return null;
            });
            TableMeta meta = ws.loadTable(new TableRef("PUBLIC", "T"));
            AtomicReference<String> error = new AtomicReference<>();
            List<String> events = java.util.Collections.synchronizedList(new ArrayList<>());
            GridDataController controller = new GridDataController(ws, meta, new GridDataController.Listener() {
                @Override
                public void onRefreshStarted() {
                    events.add("started");
                }

                @Override
                public void onRefreshComplete() {
                    events.add("complete");
                }

                @Override
                public void onChunkLoaded(int firstRow, int lastRow) {
                    events.add("chunk:" + firstRow + "-" + lastRow);
                }

                @Override
                public void onError(String message) {
                    error.set(message);
                }
            }, Runnable::run);
            controller.refreshAndAwait(FilterSet.empty(), List.of());
            assertThat(controller.error()).isNull();
            assertThat(controller.serverRowCount()).isEqualTo(300);
            assertThat(controller.isMaterialized()).isFalse();
            // First row initially not loaded -> getRow triggers async fetch, poll until loaded.
            Object[] row = awaitRow(controller, 0);
            assertThat(row[0]).isEqualTo(0);
            assertThat(row[1]).isEqualTo("v0");
            RowIdentity rowIdentity = RowIdentity.fromRow(meta, row);
            assertThat(controller.updateCachedCell(rowIdentity, "V", "v0-edited")).isZero();
            assertThat(controller.getRow(0)[1]).isEqualTo("v0-edited");
            assertThat(controller.isLoading()).isFalse();
            Object[] row299 = awaitRow(controller, 299);
            assertThat(row299[0]).isEqualTo(299);
            assertThat(error.get()).isNull();

            // Superseded refresh: cancel previous by starting new sort refresh immediately; final count consistent.
            controller.refresh(FilterSet.empty(), List.of(new SortKey("V", SortDirection.DESC)));
            controller.refresh(FilterSet.empty().with("V", ColumnFilter.active(
                    new LinkedHashMap<>(Map.of("v1", "v1", "v2", "v2")), false)), List.of());
            waitReady(controller);
            assertThat(controller.error()).isNull();
            assertThat(controller.serverRowCount()).isEqualTo(2);
            Object[] filteredRow = awaitRow(controller, 0);
            assertThat(filteredRow[1]).isIn("v1", "v2");
            controller.close();
            assertThat(controller.isClosed()).isTrue();
        } finally {
            store.close();
        }
    }

    @Test
    void rowIdTableCrudThroughCoordinatorUpdatesDirtyAndGeneration(@TempDir Path root) throws Exception {
        Env env = env(root,
                "CREATE TABLE r(v VARCHAR(20), n INT)",
                "INSERT INTO r(v, n) VALUES ('a', 1); INSERT INTO r(v, n) VALUES ('b', 2)",
                "R");
        try (env) {
            Workspace ws = env.workspace();
            TableMeta meta = env.meta();
            assertThat(meta.usesRowId()).isTrue();
            Object[][] page = GridDataService.fetchDirectPage(ws, meta, FilterSet.empty(), List.of(), 0, 10);
            assertThat(page.length).isEqualTo(2);
            RowIdentity identity = RowIdentity.fromRow(meta, page[0]);
            assertThat(identity.keyColumns()).containsExactly("_ROWID_");
            assertThat(identity.keyValues()).hasSize(1);
            assertThat(identity.keyValues().get(0)).isNotNull();

            AtomicInteger dataChanges = new AtomicInteger();
            AtomicReference<CountDownLatch> latchRef = new AtomicReference<>(new CountDownLatch(1));
            AtomicReference<String> updateError = new AtomicReference<>();
            AtomicReference<Boolean> updated = new AtomicReference<>();
            AtomicReference<String> deleteError = new AtomicReference<>();
            AtomicInteger deleted = new AtomicInteger(-1);
            AtomicReference<String> insertError = new AtomicReference<>();
            EditCoordinator coordinator = new EditCoordinator(ws, meta, new EditCoordinator.Listener() {
                @Override
                public void onPendingChanged(int pendingCount) {
                }

                @Override
                public void onPendingCell(RowIdentity id, String columnName, Object pendingValue) {
                }

                @Override
                public void onUpdateFinished(RowIdentity id, String columnName, Object value, boolean wasUpdated,
                                             boolean rowVisible, boolean rowMissing, String errorMessage) {
                    updated.set(wasUpdated);
                    updateError.set(errorMessage);
                    latchRef.get().countDown();
                }

                @Override
                public void onDeleteFinished(int requested, int count, String errorMessage) {
                    deleted.set(count);
                    deleteError.set(errorMessage);
                    latchRef.get().countDown();
                }

                @Override
                public void onInsertFinished(String errorMessage) {
                    insertError.set(errorMessage);
                    latchRef.get().countDown();
                }

                @Override
                public void onDataChanged() {
                    dataChanges.incrementAndGet();
                }
            }, Runnable::run, FilterSet::empty);

            long generation = ws.generation();
            ColumnMeta vColumn = meta.column("V");
            coordinator.submitUpdate(identity, vColumn, "changed");
            assertThat(latchRef.get().await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(coordinator.awaitIdle(2000)).isTrue();
            assertThat(updateError.get()).isNull();
            assertThat(updated.get()).isTrue();
            assertThat(ws.isDirty()).isTrue();
            assertThat(ws.generation()).isGreaterThan(generation);
            long afterUpdate = ws.generation();
            Object updatedValue = ws.withConnection(c -> EditService.fetchCell(c, meta, "V", identity));
            assertThat(updatedValue).isEqualTo("changed");

            latchRef.set(new CountDownLatch(1));
            deleteError.set(null);
            coordinator.submitDelete(List.of(identity));
            assertThat(latchRef.get().await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(coordinator.awaitIdle(2000)).isTrue();
            assertThat(deleteError.get()).isNull();
            assertThat(deleted.get()).isEqualTo(1);
            assertThat(ws.generation()).isGreaterThan(afterUpdate);
            assertThat(GridDataService.count(ws, meta, FilterSet.empty())).isEqualTo(1);

            latchRef.set(new CountDownLatch(1));
            insertError.set(null);
            coordinator.submitInsert(Map.of("V", "new", "N", 3));
            assertThat(latchRef.get().await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(coordinator.awaitIdle(2000)).isTrue();
            assertThat(insertError.get()).isNull();
            assertThat(GridDataService.count(ws, meta, FilterSet.empty())).isEqualTo(2);
            assertThat(dataChanges.get()).isGreaterThanOrEqualTo(3);
        }
    }

    @Test
    void coordinatorKeepsPendingCountUntilUiCallbacksExecute(@TempDir Path root) throws Exception {
        Env env = env(root, "CREATE TABLE t(id INT PRIMARY KEY, v VARCHAR(20))",
                "INSERT INTO t VALUES (1, 'a')", "T");
        try (env) {
            Workspace ws = env.workspace();
            TableMeta meta = env.meta();
            List<Runnable> uiQueue = java.util.Collections.synchronizedList(new ArrayList<>());
            AtomicInteger updateCallbacks = new AtomicInteger();
            AtomicInteger dataChangeCallbacks = new AtomicInteger();
            EditCoordinator coordinator = new EditCoordinator(ws, meta, new EditCoordinator.Listener() {
                @Override
                public void onPendingChanged(int pendingCount) {
                }

                @Override
                public void onPendingCell(RowIdentity identity, String columnName, Object pendingValue) {
                }

                @Override
                public void onUpdateFinished(RowIdentity identity, String columnName, Object value,
                                             boolean updated, boolean rowVisible, boolean rowMissing,
                                             String errorMessage) {
                    updateCallbacks.incrementAndGet();
                }

                @Override
                public void onDeleteFinished(int requested, int deleted, String errorMessage) {
                }

                @Override
                public void onInsertFinished(String errorMessage) {
                }

                @Override
                public void onDataChanged() {
                    dataChangeCallbacks.incrementAndGet();
                }
            }, uiQueue::add, FilterSet::empty);

            RowIdentity identity = new RowIdentity(List.of("ID"), List.of(1));
            assertThat(coordinator.submitUpdate(identity, meta.column("V"), "changed")).isTrue();
            // Wait until the queued finish callback (after pending-changed + pending-cell
            // events) exists, i.e. the background write completed but callbacks were not run.
            long deadline = System.currentTimeMillis() + 5000;
            while (uiQueue.size() < 3 && System.currentTimeMillis() < deadline) {
                Thread.sleep(5);
            }
            assertThat(uiQueue.size()).isGreaterThanOrEqualTo(3);
            assertThat(ws.isDirty()).isTrue();
            assertThat(coordinator.pendingCount()).isEqualTo(1); // UI callbacks not run yet
            assertThat(updateCallbacks.get()).isZero();

            for (Runnable task : new ArrayList<>(uiQueue)) {
                task.run();
            }
            uiQueue.clear();
            assertThat(coordinator.pendingCount()).isZero();
            assertThat(updateCallbacks.get()).isEqualTo(1);
            assertThat(dataChangeCallbacks.get()).isEqualTo(1);
        }
    }

    @Test
    void cancelledCountAndDistinctFetchTasksNeverRunWhenQueued(@TempDir Path root) throws Exception {
        Env env = env(root, "CREATE TABLE t(id INT PRIMARY KEY, v INT)",
                "INSERT INTO t VALUES (1,1)", "T");
        try (env) {
            Workspace ws = env.workspace();
            TableMeta meta = env.meta();
            CountDownLatch blockersStarted = new CountDownLatch(4);
            CountDownLatch release = new CountDownLatch(1);
            for (int i = 0; i < 4; i++) {
                ws.submitFetch(() -> {
                    blockersStarted.countDown();
                    release.await(5, TimeUnit.SECONDS);
                    return null;
                });
            }
            assertThat(blockersStarted.await(5, TimeUnit.SECONDS)).isTrue();
            java.util.concurrent.atomic.AtomicBoolean countRan = new java.util.concurrent.atomic.AtomicBoolean();
            java.util.concurrent.atomic.AtomicBoolean distinctRan = new java.util.concurrent.atomic.AtomicBoolean();
            java.util.concurrent.Future<?> countFuture = ws.submitFetch(() -> {
                countRan.set(true);
                return GridDataService.count(ws, meta, FilterSet.empty());
            });
            java.util.concurrent.Future<?> distinctFuture = ws.submitFetch(() -> {
                distinctRan.set(true);
                return DistinctValuesService.fetch(ws, meta, "V", FilterSet.empty(), null,
                        DisplayFormats.defaults());
            });
            assertThat(countFuture.cancel(true)).isTrue();
            assertThat(distinctFuture.cancel(true)).isTrue();
            release.countDown();
            assertThat(countFuture.isCancelled()).isTrue();
            assertThat(distinctFuture.isCancelled()).isTrue();
            Thread.sleep(100);
            assertThat(countRan).isFalse();
            assertThat(distinctRan).isFalse();
            // Workspace remains usable after cancellations.
            assertThat(GridDataService.count(ws, meta, FilterSet.empty())).isEqualTo(1);
        }
    }

    @Test
    void materializationFailureClosesTemporarySession(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        Workspace ws = Workspace.createInMemory(locator, store);
        try {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE t(id INT PRIMARY KEY, v INT)");
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO t VALUES (?, ?)")) {
                    for (int i = 0; i < 250_001; i++) {
                        ps.setInt(1, i);
                        ps.setInt(2, i);
                        ps.addBatch();
                        if (i % 2000 == 1999) {
                            ps.executeBatch();
                        }
                    }
                    ps.executeBatch();
                }
                return null;
            });
            TableMeta meta = ws.loadTable(new TableRef("PUBLIC", "T"));
            AtomicReference<String> error = new AtomicReference<>();
            GridDataController controller = new GridDataController(ws, meta, new GridDataController.Listener() {
                @Override
                public void onRefreshStarted() {
                }

                @Override
                public void onRefreshComplete() {
                }

                @Override
                public void onChunkLoaded(int firstRow, int lastRow) {
                }

                @Override
                public void onError(String message) {
                    error.set(message);
                }
            }, Runnable::run);
            // Sort on an unknown column forces key-table materialization to fail after the
            // dedicated session was opened (>250k matching rows with a user sort).
            controller.refresh(FilterSet.empty(), List.of(new SortKey("NO_SUCH_COLUMN", SortDirection.ASC)));
            long deadline = System.currentTimeMillis() + 10_000;
            while (controller.isLoading() && System.currentTimeMillis() < deadline) {
                Thread.sleep(5);
            }
            assertThat(controller.error()).isNotNull();
            assertThat(controller.isReady()).isTrue();
            assertThat(ws.activeSessionCount()).isZero();
            controller.close();
        } finally {
            ws.close();
            store.close();
        }
    }

    private static Object[] awaitRow(GridDataController controller, int row) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            Object[] data = controller.getRow(row);
            if (data != null) {
                return data;
            }
            Thread.sleep(5);
        }
        throw new AssertionError("Timed out waiting for row " + row);
    }

    private static void waitReady(GridDataController controller) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while ((!controller.isReady() || controller.isLoading()) && System.currentTimeMillis() < deadline) {
            Thread.sleep(5);
        }
    }

    @Test
    void editCoordinatorHandlesPendingSuccessFailureMissingRowAndDeleteInsert(@TempDir Path root) throws Exception {
        Env env = env(root,
                "CREATE TABLE t(id INT PRIMARY KEY, v VARCHAR(20), n INT NOT NULL)",
                "INSERT INTO t VALUES (1,'a',10); INSERT INTO t VALUES (2,'b',20)",
                "T");
        try (env) {
            Workspace ws = env.workspace();
            TableMeta meta = env.meta();
            AtomicInteger pendingEvents = new AtomicInteger();
            List<String> statuses = java.util.Collections.synchronizedList(new ArrayList<>());
            AtomicReference<CountDownLatch> latchRef = new AtomicReference<>(new CountDownLatch(1));
            AtomicReference<String> updateError = new AtomicReference<>();
            AtomicReference<Boolean> updated = new AtomicReference<>();
            AtomicReference<Boolean> visible = new AtomicReference<>();
            AtomicReference<Boolean> missing = new AtomicReference<>();
            AtomicReference<String> deleteError = new AtomicReference<>();
            AtomicInteger deleteCount = new AtomicInteger(-1);
            AtomicReference<String> insertError = new AtomicReference<>();
            AtomicInteger dataChanges = new AtomicInteger();

            EditCoordinator coordinator = new EditCoordinator(ws, meta, new EditCoordinator.Listener() {
                @Override
                public void onPendingChanged(int pendingCount) {
                    pendingEvents.incrementAndGet();
                }

                @Override
                public void onPendingCell(RowIdentity identity, String columnName, Object pendingValue) {
                    statuses.add("pending:" + columnName + "=" + pendingValue);
                }

                @Override
                public void onUpdateFinished(RowIdentity identity, String columnName, Object value,
                                             boolean wasUpdated, boolean rowVisible, boolean rowMissing,
                                             String errorMessage) {
                    updated.set(wasUpdated);
                    visible.set(rowVisible);
                    missing.set(rowMissing);
                    updateError.set(errorMessage);
                    latchRef.get().countDown();
                }

                @Override
                public void onDeleteFinished(int requested, int deleted, String errorMessage) {
                    deleteCount.set(deleted);
                    deleteError.set(errorMessage);
                    latchRef.get().countDown();
                }

                @Override
                public void onInsertFinished(String errorMessage) {
                    insertError.set(errorMessage);
                    latchRef.get().countDown();
                }

                @Override
                public void onDataChanged() {
                    dataChanges.incrementAndGet();
                }
            }, Runnable::run, () -> FilterSet.empty());

            TableMeta t = meta;
            ColumnMeta vCol = t.column("V");
            ColumnMeta idCol = t.column("ID");
            RowIdentity row1 = new RowIdentity(List.of("ID"), List.of(1));
            // Successful update marks dirty/generation and reports visibility.
            assertThat(coordinator.submitUpdate(row1, vCol, "changed")).isTrue();
            assertThat(latchRef.get().await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(updateError.get()).isNull();
            assertThat(updated.get()).isTrue();
            assertThat(visible.get()).isTrue();
            assertThat(ws.isDirty()).isTrue();
            long gen = ws.generation();
            Object cellValue = ws.withConnection(c -> EditService.fetchCell(c, t, "V", row1));
            assertThat(cellValue).isEqualTo("changed");
            assertThat(coordinator.awaitIdle(2000)).isTrue();
            assertThat(coordinator.pendingCount()).isZero();

            // Null update + row missing (delete row externally first).
            latchRef.set(new CountDownLatch(1));
            updateError.set(null); updated.set(null); visible.set(null); missing.set(null);
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("DELETE FROM t WHERE id = 2");
                }
                return null;
            });
            RowIdentity row2 = new RowIdentity(List.of("ID"), List.of(2));
            coordinator.submitUpdate(row2, vCol, "gone");
            assertThat(latchRef.get().await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(updated.get()).isFalse();
            assertThat(missing.get()).isTrue();
            assertThat(updateError.get()).contains("no longer exists");

            // Failed validation/constraint update reports error and clears pending.
            latchRef.set(new CountDownLatch(1));
            updateError.set(null); updated.set(null); visible.set(null); missing.set(null);
            ColumnMeta nCol = meta.column("N");
            coordinator.submitUpdate(row1, nCol, null); // NOT NULL violation
            assertThat(latchRef.get().await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(updated.get()).isFalse();
            assertThat(updateError.get()).contains("Could not update");

            // Delete selected rows (row 2 already gone -> 1 deleted reported).
            latchRef.set(new CountDownLatch(1));
            deleteError.set(null); deleteCount.set(-1);
            coordinator.submitDelete(List.of(row1, row2));
            assertThat(latchRef.get().await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(deleteError.get()).isNull();
            assertThat(deleteCount.get()).isEqualTo(1);

            // Insert requires required columns supplied (n NOT NULL); insert success and failure.
            latchRef.set(new CountDownLatch(1));
            insertError.set(null);
            coordinator.submitInsert(Map.of("ID", 3, "V", "new", "N", 30));
            assertThat(latchRef.get().await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(insertError.get()).isNull();
            assertThat(GridDataService.count(ws, meta, FilterSet.empty())).isEqualTo(1);
            assertThat(EditService.requiredColumns(meta)).extracting(ColumnMeta::name)
                    .containsExactly("ID", "N");

            latchRef.set(new CountDownLatch(1));
            insertError.set(null);
            coordinator.submitInsert(Map.of("ID", 4)); // missing N -> constraint error
            assertThat(latchRef.get().await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(insertError.get()).contains("Could not add row");
            assertThat(coordinator.awaitIdle(5000)).isTrue();
            assertThat(coordinator.pendingCount()).isZero();
            assertThat(ws.generation()).isGreaterThan(gen);

            // Read-only/unknown column rejected before submit.
            ColumnMeta lob = new ColumnMeta("x", java.sql.Types.BLOB, "BINARY LARGE OBJECT", 0, 0, true, 9,
                    null, false, 0, false, false, DataCategory.LOB);
            assertThat(lob.isEditable()).isFalse();
            assertThat(coordinator.submitUpdate(row1, lob, "x")).isFalse();
        }
    }
}
