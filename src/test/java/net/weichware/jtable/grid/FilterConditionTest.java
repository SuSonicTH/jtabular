package net.weichware.jtable.grid;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.query.SqlExecutionService;
import net.weichware.jtable.storage.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FilterConditionTest {

    private record Env(Workspace workspace, SettingsStore store, TableMeta meta) implements AutoCloseable {
        @Override
        public void close() {
            workspace.close();
            store.close();
        }
    }

    private static Env env(Path root, String ddl, String seed) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        Workspace ws = Workspace.createInMemory(locator, store);
        ws.withConnection(connection -> {
            try (Statement st = connection.createStatement()) {
                st.execute(ddl);
                if (seed != null) {
                    for (String sql : seed.split(";")) {
                        if (!sql.isBlank()) {
                            st.execute(sql);
                        }
                    }
                }
            }
            return null;
        });
        return new Env(ws, store, ws.loadTable(new TableRef("PUBLIC", "T")));
    }

    private static FilterCondition parse(String input, ColumnMeta column) {
        return FilterCondition.parse(input, column, DisplayFormats.defaults());
    }

    @Test
    void parsesContainsWildcardEscapesAndInversion(@TempDir Path root) throws Exception {
        try (Env env = env(root, "CREATE TABLE t(id INT, name VARCHAR(40))", null)) {
            ColumnMeta name = env.meta().column("NAME");
            assertThat(parse("", name)).isNull();
            assertThat(parse("Al", name)).isEqualTo(new FilterCondition.Pattern("Al", "%al%", false));
            assertThat(parse("A?c*", name)).isEqualTo(new FilterCondition.Pattern("A?c*", "a_c%", false));
            assertThat(parse("*a*", name)).isEqualTo(new FilterCondition.Pattern("*a*", "%a%", false));
            assertThat(parse("!foo", name)).isEqualTo(new FilterCondition.Pattern("!foo", "%foo%", true));
            assertThat(parse("\\!foo", name)).isEqualTo(new FilterCondition.Pattern("\\!foo", "%!foo%", false));
            assertThat(parse("\\*", name)).isEqualTo(new FilterCondition.Pattern("\\*", "%*%", false));
            assertThat(parse("10%_x", name)).isEqualTo(new FilterCondition.Pattern("10%_x", "%10\\%\\_x%", false));
            assertThat(parse("!!foo", name)).isEqualTo(new FilterCondition.Pattern("!!foo", "%!foo%", true));
            assertThat(parse("a\\b", name)).isEqualTo(new FilterCondition.Pattern("a\\b", "%a\\\\b%", false));
            assertThat(parse("C:\\temp", name)).isEqualTo(new FilterCondition.Pattern("C:\\temp", "%c:\\\\temp%", false));
            assertThat(parse(" ", name)).isEqualTo(new FilterCondition.Pattern(" ", "% %", false));
            // On text columns != is not comparison syntax and keeps its previous contains-search meaning.
            assertThat(parse("!=foo", name)).isEqualTo(new FilterCondition.Pattern("!=foo", "%!=foo%", false));
            assertThatThrownBy(() -> parse("!>5", name)).hasMessageContaining("cannot be combined");
            assertThatThrownBy(() -> parse("!", name)).hasMessageContaining("after !");
            // Other comparison characters remain ordinary text search characters.
            assertThat(parse(">foo", name)).isInstanceOf(FilterCondition.Pattern.class);
        }
    }

    @Test
    void parsesTypedComparisonsAndRejectsInvalidOperands(@TempDir Path root) throws Exception {
        String ddl = "CREATE TABLE t(id INT, n INT, price DECIMAL(12,2), d DATE, tm TIME, ts TIMESTAMP)";
        try (Env env = env(root, ddl, null)) {
            ColumnMeta n = env.meta().column("N");
            ColumnMeta price = env.meta().column("PRICE");
            ColumnMeta d = env.meta().column("D");
            ColumnMeta tm = env.meta().column("TM");
            ColumnMeta ts = env.meta().column("TS");
            assertThat(parse(">= 10", n)).isEqualTo(new FilterCondition.Comparison(
                    ">= 10", FilterCondition.ComparisonOperator.GREATER_OR_EQUAL, 10L));
            assertThat(parse("< -2", n)).isEqualTo(new FilterCondition.Comparison(
                    "< -2", FilterCondition.ComparisonOperator.LESS, -2L));
            assertThat(parse("!=2.50", price)).isEqualTo(new FilterCondition.Comparison(
                    "!=2.50", FilterCondition.ComparisonOperator.NOT_EQUAL, new BigDecimal("2.50")));
            assertThat(parse(">2024-02-01", d)).isEqualTo(new FilterCondition.Comparison(
                    ">2024-02-01", FilterCondition.ComparisonOperator.GREATER, LocalDate.of(2024, 2, 1)));
            assertThat(parse("<=09:30", tm)).isEqualTo(new FilterCondition.Comparison(
                    "<=09:30", FilterCondition.ComparisonOperator.LESS_OR_EQUAL, LocalTime.of(9, 30)));
            assertThat(parse(">=2024-01-01 09:00", ts)).isInstanceOf(FilterCondition.Comparison.class);
            assertThat(parse("!10*", n)).isEqualTo(new FilterCondition.Pattern("!10*", "10%", true));
            assertThatThrownBy(() -> parse(">abc", n)).hasMessageContaining("Invalid value");
            assertThatThrownBy(() -> parse(">", n)).hasMessageContaining("Enter a value");
            assertThatThrownBy(() -> parse("<2024-13-40", d)).hasMessageContaining("Invalid value");
            assertThatThrownBy(() -> parse("!>=5", n)).hasMessageContaining("cannot be combined");
        }
    }

    @Test
    void appliesPatternsComparisonsNullAndOtherFiltersToRows(@TempDir Path root) throws Exception {
        String ddl = "CREATE TABLE t(id INT, name VARCHAR(40), n INT, d DATE)";
        String seed = "INSERT INTO t VALUES (1,'Alpha',10,DATE '2024-01-01');"
                + "INSERT INTO t VALUES (2,'beta',2,DATE '2024-02-01');"
                + "INSERT INTO t VALUES (3,'alphabet',20,DATE '2024-03-01');"
                + "INSERT INTO t VALUES (4,NULL,NULL,NULL)";
        try (Env env = env(root, ddl, seed)) {
            TableMeta meta = env.meta();
            String pattern = count(env, "NAME", parse("al*", meta.column("NAME")), false);
            assertThat(pattern).isEqualTo("2");
            assertThat(count(env, "NAME", parse("al*", meta.column("NAME")), true)).isEqualTo("3");
            assertThat(count(env, "NAME", parse("!al*", meta.column("NAME")), false)).isEqualTo("1");
            assertThat(count(env, "NAME", parse("!al*", meta.column("NAME")), true)).isEqualTo("2");
            assertThat(count(env, "N", parse(">5", meta.column("N")), false)).isEqualTo("2");
            assertThat(count(env, "N", parse("<=10", meta.column("N")), false)).isEqualTo("2");
            assertThat(count(env, "N", parse("!=10", meta.column("N")), false)).isEqualTo("2");
            assertThat(count(env, "N", parse("!=10", meta.column("N")), true)).isEqualTo("3");
            assertThat(count(env, "D", parse(">=2024-02-01", meta.column("D")), false)).isEqualTo("2");
            assertThat(count(env, "D", parse(">2024-12-31", meta.column("D")), false)).isEqualTo("0");

            FilterSet combined = FilterSet.empty()
                    .with("NAME", ColumnFilter.activeCondition(parse("al*", meta.column("NAME")), false))
                    .with("N", ColumnFilter.activeCondition(parse(">5", meta.column("N")), false));
            assertThat(GridDataService.count(env.workspace(), meta, combined)).isEqualTo(2);
        }
    }

    private static String count(Env env, String column, FilterCondition condition, boolean includeNull) {
        FilterSet filters = FilterSet.empty().with(column, ColumnFilter.activeCondition(condition, includeNull));
        return Long.toString(GridDataService.count(env.workspace(), env.meta(), filters));
    }

    @Test
    void listSearchAgreesWithAppliedConditionAndCapDoesNotLimitRows(@TempDir Path root) throws Exception {
        StringBuilder seed = new StringBuilder();
        for (int i = 0; i < 1105; i++) {
            seed.append("INSERT INTO t VALUES (").append(i).append(",'item")
                    .append(String.format("%04d", i)).append("',").append(i).append(");");
        }
        try (Env env = env(root, "CREATE TABLE t(id INT, name VARCHAR(40), n INT)", seed.toString())) {
            TableMeta meta = env.meta();
            DistinctValuesService.DistinctValuesResult listed = DistinctValuesService.fetch(
                    env.workspace(), meta, "NAME", FilterSet.empty(), "item*",
                    DisplayFormats.defaults());
            assertThat(listed.values()).hasSize(1000);
            assertThat(listed.truncated()).isTrue();
            FilterCondition pattern = parse("item*", meta.column("NAME"));
            assertThat(GridDataService.count(env.workspace(), meta,
                    FilterSet.empty().with("NAME", ColumnFilter.activeCondition(pattern, false)))).isEqualTo(1105);
            FilterCondition comparison = parse(">=1000", meta.column("N"));
            assertThat(GridDataService.count(env.workspace(), meta,
                    FilterSet.empty().with("N", ColumnFilter.activeCondition(comparison, false)))).isEqualTo(105);

            DistinctValuesService.DistinctValuesResult inverted = DistinctValuesService.fetch(
                    env.workspace(), meta, "NAME", FilterSet.empty(), "!item000*",
                    DisplayFormats.defaults());
            assertThat(inverted.truncated()).isTrue();
            assertThat(inverted.values()).extracting(DistinctValuesService.FilterValue::displayText)
                    .noneMatch(value -> value.startsWith("item000"));
        }
    }

    @Test
    void resultGridUsesTheSamePatternAndComparisonSemantics(@TempDir Path root) throws Exception {
        try (Env env = env(root, "CREATE TABLE t(id INT, name VARCHAR(20), n INT)",
                "INSERT INTO t VALUES (1,'alpha',10); INSERT INTO t VALUES (2,'beta',20);"
                        + " INSERT INTO t VALUES (3,NULL,NULL)")) {
            SqlExecutionService.ExecutionResult execution = SqlExecutionService.execute(env.workspace(),
                    "SELECT id, name, n FROM t", null, null);
            ResultSource source = execution.outcomes().get(0).result();
            try {
                TableMeta meta = source.meta();
                FilterCondition pattern = parse("a*", meta.column("NAME"));
                assertThat(source.count(FilterSet.empty().with("NAME",
                        ColumnFilter.activeCondition(pattern, false)))).isEqualTo(1);
                assertThat(source.fetchDistinctValues("NAME", FilterSet.empty(), "!a*",
                        DisplayFormats.defaults()).values())
                        .extracting(DistinctValuesService.FilterValue::displayText)
                        .containsExactly("beta");
                FilterCondition comparison = parse(">10", meta.column("N"));
                assertThat(source.count(FilterSet.empty().with("N",
                        ColumnFilter.activeCondition(comparison, false)))).isEqualTo(1);
                Object[][] page = source.fetchPage(FilterSet.empty().with("NAME",
                        ColumnFilter.activeCondition(pattern, false)), List.of(), 0, 10);
                assertThat(page).hasDimensions(1, 3);
                assertThat(page[0][1]).isEqualTo("alpha");
            } finally {
                source.close();
            }
        }
    }

    @Test
    void popupStateAppliesConditionOnlyWithoutCheckedValues(@TempDir Path root) throws Exception {
        try (Env env = env(root, "CREATE TABLE t(id INT, name VARCHAR(20))", null)) {
            ColumnMeta name = env.meta().column("NAME");
            FilterCondition condition = parse("a*", name);
            FilterPopupState state = new FilterPopupState("NAME", ColumnFilter.inactive());
            state.setCondition(condition);
            assertThat(state.usesCondition()).isTrue();
            assertThat(state.applyFilter()).isEqualTo(ColumnFilter.activeCondition(condition, false));
            state.setNullSelected(true);
            assertThat(state.applyFilter()).isEqualTo(ColumnFilter.activeCondition(condition, true));
            state.toggleValue("beta", "beta");
            assertThat(state.usesCondition()).isFalse();
            assertThat(state.applyFilter()).isEqualTo(ColumnFilter.active(java.util.Map.of("beta", "beta"), true));
            state.selectNone();
            assertThat(state.usesCondition()).isTrue();
            state.setNullSelected(true);
            state.setInvalidCondition("bad");
            assertThat(state.isConditionValid()).isFalse();
            assertThat(state.applyFilter().includeNull()).isTrue();
            assertThat(state.applyFilter().hasCondition()).isFalse();
            FilterPopupState restored = new FilterPopupState("NAME", ColumnFilter.activeCondition(condition, true));
            assertThat(restored.condition()).isEqualTo(condition);
            assertThat(restored.conditionExpression()).isEqualTo("a*");
            assertThat(restored.isNullSelected()).isTrue();
        }
    }
}
