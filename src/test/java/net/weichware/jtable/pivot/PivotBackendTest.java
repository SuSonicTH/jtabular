package net.weichware.jtable.pivot;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.grid.QueryCancel;
import net.weichware.jtable.model.StyleOperator;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PivotBackendTest {

    private static Workspace workspace(ConfigLocator locator, SettingsStore store) throws Exception {
        store.initialize();
        Workspace ws = Workspace.createInMemory(locator, store);
        ws.withConnection(c -> {
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TABLE sales(id INT PRIMARY KEY, region VARCHAR(20), city VARCHAR(20), "
                        + "product VARCHAR(20), quarter VARCHAR(4), qty INT, price DECIMAL(10,2), "
                        + "sale_date DATE, active BOOLEAN)");
                st.execute("INSERT INTO sales VALUES (1,'East','Austin','Books','Q1',2,10.00,DATE '2024-01-05',TRUE)");
                st.execute("INSERT INTO sales VALUES (2,'East','Austin','Books','Q2',3,10.00,DATE '2024-04-05',TRUE)");
                st.execute("INSERT INTO sales VALUES (3,'East','Dallas','Toys','Q1',1,20.00,DATE '2024-02-05',FALSE)");
                st.execute("INSERT INTO sales VALUES (4,'West','Reno','Books','Q1',4,5.00,DATE '2024-01-15',TRUE)");
                st.execute("INSERT INTO sales VALUES (5,'West','Reno','Toys','Q2',NULL,7.50,DATE '2024-05-15',TRUE)");
                st.execute("INSERT INTO sales VALUES (6,'West',NULL,'Books','Q2',2,NULL,DATE '2024-06-15',FALSE)");
                st.execute("INSERT INTO sales VALUES (7,'West','Reno','Toys','Q1',1,10.00,DATE '2024-03-15',TRUE)");
            }
            return null;
        });
        return ws;
    }

    private static PivotSpec.Value value(String id, PivotSpec.Aggregation agg, String column) {
        return new PivotSpec.Value(id, "", agg, column, "", null, PivotSpec.DisplayMode.VALUE, "", "");
    }

    private static PivotSpec.AxisField field(String name) {
        return new PivotSpec.AxisField(name, false, null);
    }

    private static PivotResult run(Workspace ws, PivotSpec spec) {
        ResolvedSource source = ResolvedSource.resolve(ws, new TableRef("PUBLIC", "SALES"), null);
        PivotDataset ds = PivotLoader.load(ws, source, spec, ws.displayFormats(), new QueryCancel());
        return PivotEngine.build(ds, source, spec, ws.displayFormats(), new PivotViewState());
    }

    private static Object cell(PivotResult result, String label, String colTitleFragment) {
        for (int r = 0; r < result.rows().size(); r++) {
            if (String.join("|", result.rows().get(r).labelTexts()).equals(label)) {
                for (int c = 0; c < result.columns().size(); c++) {
                    if (result.columns().get(c).title().contains(colTitleFragment)) {
                        return result.cell(r, c);
                    }
                }
            }
        }
        throw new AssertionError("No cell for row " + label + " column " + colTitleFragment);
    }

    private static Object cellByHeaders(PivotResult result, String label, String headerFragment) {
        for (int r = 0; r < result.rows().size(); r++) {
            String rowLabel = result.rows().get(r).labelTexts().isEmpty() ? ""
                    : String.join("|", result.rows().get(r).labelTexts());
            if (rowLabel.equals(label)) {
                for (int c = 0; c < result.columns().size(); c++) {
                    PivotResult.Column column = result.columns().get(c);
                    if (!column.isMeasure()) {
                        continue;
                    }
                    String headers = String.join(" / ", column.headerLabels())
                            .replace(" / ", "/");
                    if (headers.contains(headerFragment.replace(" / ", "/"))) {
                        return result.cell(r, c);
                    }
                }
            }
        }
        throw new AssertionError("No cell for row " + label + " headers " + headerFragment);
    }

    private static void assertDecimal(Object actual, String expected) {
        assertThat(actual).isInstanceOf(Number.class);
        assertThat(new BigDecimal(actual.toString())).isEqualByComparingTo(expected);
    }

    @Test
    void simpleRowColumnPivotWithGrandTotals(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            PivotSpec spec = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(field("REGION")), List.of(field("PRODUCT")),
                    List.of(value("sumqty", PivotSpec.Aggregation.SUM, "QTY")), List.of(), Map.of());
            PivotResult result = run(ws, spec);
            assertThat(result.headerRows()).isEqualTo(1);
            assertThat(result.columns()).extracting(PivotResult.Column::title)
                    .containsExactly("REGION", "Books", "Toys", "Grand Total");
            assertThat(result.rows()).extracting(r -> String.join("|", r.labelTexts()))
                    .containsExactly("East", "West", "Grand Total");
            assertDecimal(result.cell(0, 1), "5");
            assertDecimal(result.cell(0, 2), "1");
            assertDecimal(result.cell(0, 3), "6");
            assertDecimal(result.cell(1, 1), "6");
            assertDecimal(result.cell(1, 2), "1");
            assertDecimal(result.cell(1, 3), "7");
            assertDecimal(result.cell(2, 1), "11");
            assertDecimal(result.cell(2, 2), "2");
            assertDecimal(result.cell(2, 3), "13");
        }
    }

    @Test
    void nestedRowsColumnsSubtotalsAndCollapse(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            PivotSpec spec = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(field("REGION"), field("CITY")),
                    List.of(field("PRODUCT"), field("QUARTER")),
                    List.of(value("sumqty", PivotSpec.Aggregation.SUM, "QTY")), List.of(), Map.of());
            PivotResult result = run(ws, spec);
            assertThat(result.headerRows()).isEqualTo(2);
            assertThat(result.rows()).extracting(r -> String.join("|", r.labelTexts()))
                    .containsExactly(
                            "East|Austin",
                            "East|Dallas",
                            "East Total|",
                            "West|Reno",
                            "West|(blank)",
                            "West Total|",
                            "Grand Total|");
            // Columns: Books Q1, Books Q2, Books subtotal, Toys Q1, Toys Q2, Toys subtotal, Grand Total.
            List<String> headers = result.columns().stream()
                    .filter(PivotResult.Column::isMeasure)
                    .map(c -> String.join("/", c.headerLabels())).toList();
            assertThat(headers).containsExactly(
                    "Books/Q1", "Books/Q2", "Books Total/", "Toys/Q1", "Toys/Q2", "Toys Total/", "/Grand Total");
            // East Austin row: Books Q1=2, Q2=3, Books total=5, Toys=0, grand=5.
            assertDecimal(cellByHeaders(result, "East|Austin", "Books/Q1"), "2");
            assertDecimal(cellByHeaders(result, "East|Austin", "Books/Q2"), "3");
            assertDecimal(cellByHeaders(result, "East|Austin", "Books Total"), "5");
            assertDecimal(cellByHeaders(result, "East|Austin", "Grand Total"), "5");
            assertDecimal(cellByHeaders(result, "East|Dallas", "Toys/Q1"), "1");
            assertDecimal(cellByHeaders(result, "East Total|", "Grand Total"), "6");
            assertDecimal(cellByHeaders(result, "Grand Total|", "Grand Total"), "13");
            assessScopes(result);
            // Row collapse.
            PivotViewState state = new PivotViewState();
            String eastKey = PivotViewState.groupKey('r', 1, List.of("East"));
            state.setCollapsed(eastKey, true);
            PivotDataset ds = PivotLoader.load(ws, ResolvedSource.resolve(ws,
                    new TableRef("PUBLIC", "SALES"), null), spec, ws.displayFormats(), new QueryCancel());
            PivotResult collapsed = PivotEngine.build(ds, ResolvedSource.resolve(ws,
                    new TableRef("PUBLIC", "SALES"), null), spec, ws.displayFormats(), state);
            assertThat(collapsed.rows()).extracting(r -> r.kind() + ":" + String.join("|", r.labelTexts()))
                    .containsExactly(
                            "COLLAPSED:East Total|",
                            "LEAF:West|Reno",
                            "LEAF:West|(blank)",
                            "SUBTOTAL:West Total|",
                            "GRAND:Grand Total|");
            assertThat(collapsed.rows().get(0).toggleKey()).isEqualTo(eastKey);
            // Column collapse for Books product group.
            PivotViewState colState = new PivotViewState();
            String booksKey = PivotViewState.groupKey('c', 1, List.of("Books"));
            colState.setCollapsed(booksKey, true);
            PivotResult colCollapsed = PivotEngine.build(ds, ResolvedSource.resolve(ws,
                    new TableRef("PUBLIC", "SALES"), null), spec, ws.displayFormats(), colState);
            List<String> colHeaders = colCollapsed.columns().stream().filter(PivotResult.Column::isMeasure)
                    .map(c -> String.join("/", c.headerLabels())).toList();
            assertThat(colHeaders).containsExactly(
                    "Books Total/", "Toys/Q1", "Toys/Q2", "Toys Total/", "/Grand Total");
            assertThat(colCollapsed.columnGroups()).anyMatch(g -> g.collapsed()
                    && g.toggleKey().equals(booksKey));
            assertDecimal(cellByHeaders(colCollapsed, "East|Austin", "Books Total"), "5");
        }
    }

    private static void assessScopes(PivotResult result) {
        PivotResult.Column first = result.columns().stream().filter(PivotResult.Column::isMeasure).findFirst()
                .orElseThrow();
        assertThat(first.colScope().values()).containsExactly("Books", "Q1");
        PivotResult.Row eastSubtotal = result.rows().stream()
                .filter(r -> r.kind() == PivotResult.RowKind.SUBTOTAL
                        && String.join("|", r.labelTexts()).startsWith("East Total"))
                .findFirst().orElseThrow();
        assertThat(eastSubtotal.rowScope().depth()).isEqualTo(1);
        assertThat(eastSubtotal.rowScope().values()).containsExactly("East");
    }

    @Test
    void compactLayoutAndSortingByKeyAndMeasure(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            PivotSpec spec = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.COMPACT,
                    List.of(field("REGION")), List.of(field("PRODUCT")),
                    List.of(value("sumqty", PivotSpec.Aggregation.SUM, "QTY")), List.of(), Map.of());
            PivotResult result = run(ws, spec);
            assertThat(result.compact()).isTrue();
            assertThat(result.columns()).extracting(PivotResult.Column::key)
                    .containsExactly("row|compact", "col|1|Qm9va3M|m:sumqty", "col|1|VG95cw|m:sumqty",
                            "col|0||m:sumqty");
            assertThat(result.rows()).extracting(PivotResult.Row::labelTexts)
                    .extracting(l -> l.get(0)).containsExactly("East", "West", "Grand Total");

            PivotSpec desc = spec.withRows(List.of(new PivotSpec.AxisField("REGION", true, null)));
            PivotResult descResult = run(ws, desc);
            assertThat(descResult.rows()).extracting(r -> r.labelTexts().get(0))
                    .containsExactly("West", "East", "Grand Total");

            PivotSpec sorted = spec.withRows(List.of(new PivotSpec.AxisField("REGION", false,
                    new PivotSpec.MeasureSort("sumqty", true))));
            PivotResult sortedResult = run(ws, sorted);
            assertThat(sortedResult.rows()).extracting(r -> r.labelTexts().get(0))
                    .containsExactly("West", "East", "Grand Total");
        }
    }

    @Test
    void aggregationsAndCustomExpression(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            List<PivotSpec.Value> values = List.of(
                    new PivotSpec.Value("cnt", "Count", PivotSpec.Aggregation.COUNT, "QTY", "", null,
                            PivotSpec.DisplayMode.VALUE, "", ""),
                    new PivotSpec.Value("rows", "Rows", PivotSpec.Aggregation.COUNT_ROWS, "", "", null,
                            PivotSpec.DisplayMode.VALUE, "", ""),
                    new PivotSpec.Value("distinct", "Distinct", PivotSpec.Aggregation.COUNT_DISTINCT,
                            "PRODUCT", "", null, PivotSpec.DisplayMode.VALUE, "", ""),
                    new PivotSpec.Value("avg", "Avg", PivotSpec.Aggregation.AVG, "PRICE", "", null,
                            PivotSpec.DisplayMode.VALUE, "", ""),
                    new PivotSpec.Value("min", "Min", PivotSpec.Aggregation.MIN, "QTY", "", null,
                            PivotSpec.DisplayMode.VALUE, "", ""),
                    new PivotSpec.Value("max", "Max", PivotSpec.Aggregation.MAX, "QTY", "", null,
                            PivotSpec.DisplayMode.VALUE, "", ""),
                    new PivotSpec.Value("med", "Median", PivotSpec.Aggregation.MEDIAN, "QTY", "", null,
                            PivotSpec.DisplayMode.VALUE, "", ""),
                    new PivotSpec.Value("pct", "Pct25", PivotSpec.Aggregation.PERCENTILE_CONT, "QTY", "", 25.0,
                            PivotSpec.DisplayMode.VALUE, "", ""),
                    new PivotSpec.Value("sd", "Std", PivotSpec.Aggregation.STDDEV_SAMP, "QTY", "", null,
                            PivotSpec.DisplayMode.VALUE, "", ""),
                    new PivotSpec.Value("expr", "Revenue", PivotSpec.Aggregation.SUM, "QTY", "QTY * PRICE",
                            null, PivotSpec.DisplayMode.VALUE, "", ""));
            PivotSpec spec = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(field("REGION")), List.of(field("PRODUCT")), values, List.of(), Map.of());
            PivotResult result = run(ws, spec);
            // East/Books rows: qty 2,3 price 10,10; East/Toys: qty 1 price 20.
            assertDecimal(cellByHeaders(result, "East", "Grand Total / Count"), "3");
            assertDecimal(cellByHeaders(result, "East", "Grand Total / Rows"), "3");
            assertDecimal(cellByHeaders(result, "East", "Grand Total / Distinct"), "2");
            assertThat(((Number) cellByHeaders(result, "East", "Grand Total / Avg")).doubleValue())
                    .isCloseTo(40.0 / 3.0, org.assertj.core.data.Offset.offset(1e-9));
            assertDecimal(cellByHeaders(result, "East", "Grand Total / Min"), "1");
            assertDecimal(cellByHeaders(result, "East", "Grand Total / Max"), "3");
            assertDecimal(cellByHeaders(result, "East", "Grand Total / Median"), "2");
            assertDecimal(cellByHeaders(result, "East", "Grand Total / Pct25"), "1.5");
            assertDecimal(cellByHeaders(result, "East", "Grand Total / Revenue"), "70");
            assertThat(cellByHeaders(result, "East", "Grand Total / Std")).isNotNull();
        }
    }

    @Test
    void displayModesPercentAndRunningTotals(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            List<PivotSpec.Value> values = List.of(
                    new PivotSpec.Value("sum", "Sum", PivotSpec.Aggregation.SUM, "QTY", "", null,
                            PivotSpec.DisplayMode.VALUE, "", ""),
                    new PivotSpec.Value("grand", "PctGrand", PivotSpec.Aggregation.SUM, "QTY", "", null,
                            PivotSpec.DisplayMode.PERCENT_GRAND_TOTAL, "", ""),
                    new PivotSpec.Value("rowpct", "PctRow", PivotSpec.Aggregation.SUM, "QTY", "", null,
                            PivotSpec.DisplayMode.PERCENT_ROW_TOTAL, "", ""),
                    new PivotSpec.Value("colpct", "PctCol", PivotSpec.Aggregation.SUM, "QTY", "", null,
                            PivotSpec.DisplayMode.PERCENT_COLUMN_TOTAL, "", ""),
                    new PivotSpec.Value("runcol", "RunCols", PivotSpec.Aggregation.SUM, "QTY", "", null,
                            PivotSpec.DisplayMode.RUNNING_COLUMNS, "PRODUCT", ""));
            PivotSpec spec = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(field("REGION")), List.of(field("PRODUCT")), values, List.of(), Map.of());
            PivotResult result = run(ws, spec);
            // East Books=5, Toys=1, total=6; West Books=6, Toys=1, total=7; grand=13.
            assertDecimal(cellByHeaders(result, "East", "PctGrand"), "0.3846153846153846");
            assertDecimal(cellByHeaders(result, "East", "PctRow"), "0.8333333333333333");
            assertDecimal(cellByHeaders(result, "East", "PctCol"), "0.4545454545454545");
            assertDecimal(cellByHeaders(result, "East", "Books / RunCols"), "5");
            assertDecimal(cellByHeaders(result, "East", "Grand Total / RunCols"), "6");
            assertDecimal(cellByHeaders(result, "West", "PctGrand"), "0.4615384615384615");
            assertThat(result.columns().stream().filter(c -> c.value() != null
                    && c.value().id().equals("grand")).findFirst().orElseThrow().numberFormat())
                    .isEqualTo("0.00%");

            // Parent total using city as base field with rows region, city.
            PivotSpec parentSpec = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(field("REGION"), field("CITY")), List.of(field("PRODUCT")),
                    List.of(new PivotSpec.Value("par", "PctParent", PivotSpec.Aggregation.SUM, "QTY", "",
                            null, PivotSpec.DisplayMode.PERCENT_PARENT_TOTAL, "CITY", "")),
                    List.of(), Map.of());
            PivotResult parent = run(ws, parentSpec);
            assertDecimal(cellByHeaders(parent, "East|Austin", "Books"), "1");
            assertThat(cellByHeaders(parent, "East|Austin", "Toys")).isNull();
            PivotSpec regionParentSpec = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(field("REGION"), field("CITY")), List.of(field("PRODUCT")),
                    List.of(new PivotSpec.Value("par", "PctParent", PivotSpec.Aggregation.SUM, "QTY", "",
                            null, PivotSpec.DisplayMode.PERCENT_PARENT_TOTAL, "REGION", "")),
                    List.of(), Map.of());
            PivotResult regionParent = run(ws, regionParentSpec);
            assertDecimal(cellByHeaders(regionParent, "East|Austin", "Books"), "0.4545454545454545");
            assertDecimal(cellByHeaders(regionParent, "West|Reno", "Toys"), "0.5");

            // Running down rows, base region: order East(Austin,Dallas), West(Reno, blank), totals.
            PivotSpec runRowsSpec = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(field("REGION"), field("CITY")), List.of(field("PRODUCT")),
                    List.of(new PivotSpec.Value("runr", "RunRows", PivotSpec.Aggregation.SUM, "QTY", "", null,
                            PivotSpec.DisplayMode.RUNNING_ROWS, "REGION", "")), List.of(), Map.of());
            PivotResult runRows = run(ws, runRowsSpec);
            // For Books: Austin=5, Dallas missing (carries 5), East subtotal=5, Reno adds 4 => 9,
            // blank city adds 2 => 11, West subtotal=11, Grand total raw all rows=11.
            assertDecimal(cellByHeaders(runRows, "East|Austin", "Books"), "5");
            assertDecimal(cellByHeaders(runRows, "East|Dallas", "Books"), "5");
            assertDecimal(cellByHeaders(runRows, "East Total|", "Books"), "5");
            assertDecimal(cellByHeaders(runRows, "West|Reno", "Books"), "9");
            assertDecimal(cellByHeaders(runRows, "West Total|", "Books"), "11");
            assertDecimal(cellByHeaders(runRows, "Grand Total|", "Books"), "11");
        }
    }

    @Test
    void filtersSelectionsConditionsAndExclusions(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            // Report filter: active TRUE. Selection filter on region exclude West -> only East.
            Map<String, PivotSpec.FieldFilter> filters = new LinkedHashMap<>();
            filters.put("ACTIVE", new PivotSpec.FieldFilter("ACTIVE", true, false,
                    List.of("true"), false, null));
            filters.put("REGION", new PivotSpec.FieldFilter("REGION", true, true,
                    List.of("West"), false, null));
            filters.put("QTY", new PivotSpec.FieldFilter("QTY", false, false, List.of(), false,
                    new PivotSpec.Condition(StyleOperator.GE, "2", "")));
            PivotSpec spec = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(field("REGION"), field("PRODUCT")), List.of(), 
                    List.of(value("sum", PivotSpec.Aggregation.SUM, "QTY")), List.of("ACTIVE", "QTY"), filters);
            PivotResult result = run(ws, spec);
            // East active: Austin Books 2 and 3; Dallas Toys inactive filtered out; qty >= 2.
            assertThat(result.rows()).extracting(r -> String.join("|", r.labelTexts()))
                    .containsExactly("East|Books", "East Total|", "Grand Total|");
            assertDecimal(result.cell(0, 2), "5");
            assertDecimal(result.cell(2, 2), "5");

            // Exclude null only on city (includeNull true under exclude).
            Map<String, PivotSpec.FieldFilter> f2 = Map.of("CITY",
                    new PivotSpec.FieldFilter("CITY", true, true, List.of(), true, null));
            PivotSpec spec2 = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(field("CITY")), List.of(field("PRODUCT")),
                    List.of(value("cnt", PivotSpec.Aggregation.COUNT_ROWS, "")), List.of(), f2);
            PivotResult r2 = run(ws, spec2);
            assertThat(r2.rows()).extracting(r -> String.join("|", r.labelTexts()))
                    .containsExactly("Austin", "Dallas", "Reno", "Grand Total");

            // Condition filter contains on product.
            Map<String, PivotSpec.FieldFilter> f3 = Map.of("PRODUCT",
                    new PivotSpec.FieldFilter("PRODUCT", false, false, List.of(), false,
                            new PivotSpec.Condition(StyleOperator.CONTAINS, "oo", "")));
            PivotSpec spec3 = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(field("PRODUCT")), List.of(),
                    List.of(value("sum", PivotSpec.Aggregation.SUM, "QTY")), List.of(), f3);
            PivotResult r3 = run(ws, spec3);
            assertThat(r3.rows()).extracting(r -> r.labelTexts().get(0))
                    .containsExactly("Books", "Grand Total");
            assertDecimal(r3.cell(0, 1), "11");
        }
    }

    @Test
    void validationRejectsBadSpecsAndExpressions(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            ResolvedSource source = ResolvedSource.resolve(ws, new TableRef("PUBLIC", "SALES"), null);
            PivotSpec badExpr = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(field("REGION")), List.of(),
                    List.of(new PivotSpec.Value("v", "", PivotSpec.Aggregation.SUM, "QTY",
                            "qty; DROP TABLE sales", null, PivotSpec.DisplayMode.VALUE, "", "")),
                    List.of(), Map.of());
            PivotValidator.ValidationResult res = PivotValidator.validate(ws,
                    new PivotDefinition(new TableRef("PUBLIC", "SALES"), "P", null, badExpr));
            assertThat(res.valid()).isFalse();
            assertThat(res.errorMessage()).contains("Expression");

            PivotSpec sumText = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(field("REGION")), List.of(),
                    List.of(value("v", PivotSpec.Aggregation.SUM, "REGION")), List.of(), Map.of());
            assertThat(PivotValidator.validateSpec(sumText, source.meta(), DisplayFormats.defaults()))
                    .contains("numeric");

            PivotSpec dupFields = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(field("REGION")), List.of(field("REGION")),
                    List.of(value("v", PivotSpec.Aggregation.SUM, "QTY")), List.of(), Map.of());
            assertThat(PivotValidator.validateSpec(dupFields, source.meta(), DisplayFormats.defaults()))
                    .contains("only appear once");

            PivotSpec missingBase = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(field("REGION")), List.of(),
                    List.of(new PivotSpec.Value("v", "", PivotSpec.Aggregation.SUM, "QTY", "", null,
                            PivotSpec.DisplayMode.RUNNING_COLUMNS, "REGION", "")),
                    List.of(), Map.of());
            assertThat(PivotValidator.validateSpec(missingBase, source.meta(), DisplayFormats.defaults()))
                    .contains("base column field");
        }
    }

    @Test
    void repositoryServicePersistenceRenameDuplicateDelete(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            PivotSpec spec = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(field("REGION")), List.of(field("PRODUCT")),
                    List.of(value("sum", PivotSpec.Aggregation.SUM, "QTY")), List.of(), Map.of());
            TableRef table = new TableRef("PUBLIC", "SALES");
            PivotService.SaveResult saved = PivotService.create(ws,
                    new PivotDefinition(table, "Sales by Product", null, spec),
                    List.of("row:region", "col|1|Qm9va3M|m:sum", "col|1|VG95cw|m:sum", "col|0||m:sum"));
            assertThat(saved.source().meta().column("REGION")).isNotNull();
            assertThat(PivotService.list(ws, table)).extracting(PivotDefinition::name)
                    .containsExactly("Sales by Product");
            assertThat(ws.isDirty()).isTrue();
            assertThatThrownBy(() -> PivotService.create(ws,
                    new PivotDefinition(table, "Sales by Product", null, spec), List.of()))
                    .isInstanceOf(PivotService.PivotException.class).hasMessageContaining("already exists");
            assertThatThrownBy(() -> PivotService.create(ws,
                    new PivotDefinition(table, "Bad", null, spec.withValues(
                            List.of(value("v", PivotSpec.Aggregation.SUM, "REGION")))), List.of()))
                    .isInstanceOf(PivotService.PivotException.class).hasMessageContaining("numeric");
            PivotDefinition renamed = PivotService.rename(ws, table, "Sales by Product", "Renamed");
            assertThat(renamed.name()).isEqualTo("Renamed");
            assertThat(PivotService.find(ws, table, "Renamed")).isNotNull();
            PivotDefinition dup = PivotService.duplicate(ws, table, "Renamed");
            assertThat(dup.name()).isEqualTo("Renamed copy");
            PivotService.delete(ws, table, "Renamed copy");
            PivotService.delete(ws, table, "Renamed");
            assertThat(PivotService.list(ws, table)).isEmpty();
            // Verify metadata row cleaned up.
            ws.withConnection(c -> {
                try (var st = c.createStatement();
                     var rs = st.executeQuery("SELECT COUNT(*) FROM _jtabular_pivot_")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isZero();
                }
                return null;
            });
        }
    }

    @Test
    void pivotFromSavedViewAndDrillDownSql(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            TableRef table = new TableRef("PUBLIC", "SALES");
            String viewSql = "SELECT region AS \"reg\", product AS \"prod\", qty AS \"units\" FROM sales";
            ws.withConnection(c -> {
                try (var ps = c.prepareStatement("INSERT INTO _jtabular_view_ VALUES ('PUBLIC','SALES',"
                        + "'SalesView',?,'SQL',NULL,FALSE)")) {
                    ps.setString(1, viewSql);
                    ps.executeUpdate();
                }
                return null;
            });
            ResolvedSource source = ResolvedSource.resolve(ws, table, "SalesView");
            assertThat(source.usesView()).isTrue();
            assertThat(source.meta().columns()).extracting(cm -> cm.name())
                    .containsExactly("reg", "prod", "units");
            PivotSpec spec = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(field("reg")), List.of(field("prod")),
                    List.of(value("sum", PivotSpec.Aggregation.SUM, "units")), List.of(), Map.of());
            PivotDataset ds = PivotLoader.load(ws, source, spec, ws.displayFormats(), new QueryCancel());
            PivotResult result = PivotEngine.build(ds, source, spec, ws.displayFormats(), new PivotViewState());
            assertDecimal(result.cell(0, 1), "5");
            PivotResult.Row leaf = result.rows().get(0);
            PivotResult.Column col = result.columns().stream().filter(c -> c.isMeasure()).findFirst().orElseThrow();
            PivotSqlBuilder.BuiltSql drill = PivotSqlBuilder.drillSql(source, spec, ws.displayFormats(),
                    leaf.rowScope(), col.colScope());
            ws.withConnection(c -> {
                try (var ps = c.prepareStatement(drill.sql())) {
                    for (int i = 0; i < drill.params().size(); i++) {
                        ps.setObject(i + 1, drill.params().get(i));
                    }
                    try (var rs = ps.executeQuery()) {
                        int count = 0;
                        while (rs.next()) {
                            count++;
                        }
                        assertThat(count).isEqualTo(2); // East/Books rows: Q1 qty2 + Q2 qty3
                    }
                }
                return null;
            });
        }
    }
    @Test
    void minMaxSupportNonNumericValuesAndRejectNumericDisplayModes(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            List<PivotSpec.Value> values = List.of(
                    new PivotSpec.Value("minreg", "MinRegion", PivotSpec.Aggregation.MIN, "REGION", "",
                            null, PivotSpec.DisplayMode.VALUE, "", ""),
                    new PivotSpec.Value("maxdate", "MaxDate", PivotSpec.Aggregation.MAX, "SALE_DATE", "",
                            null, PivotSpec.DisplayMode.VALUE, "", ""),
                    new PivotSpec.Value("minupper", "MinUpper", PivotSpec.Aggregation.MIN, "", "UPPER(REGION)",
                            null, PivotSpec.DisplayMode.VALUE, "", ""),
                    new PivotSpec.Value("maxqty", "MaxQty", PivotSpec.Aggregation.MAX, "QTY", "", null,
                            PivotSpec.DisplayMode.VALUE, "", ""));
            PivotSpec spec = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(field("PRODUCT")), List.of(), values, List.of(), Map.of());
            PivotResult result = run(ws, spec);
            assertThat(cellByHeaders(result, "Books", "MinRegion")).isEqualTo("East");
            assertThat(cellByHeaders(result, "Books", "MinUpper")).isEqualTo("EAST");
            assertThat(cellByHeaders(result, "Books", "MaxDate").toString()).isEqualTo("2024-06-15");
            assertDecimal(cellByHeaders(result, "Books", "MaxQty"), "4");
            assertThat(result.columns().stream().filter(c -> c.value() != null
                    && c.value().id().equals("minreg")).findFirst().orElseThrow().meta().category())
                    .isEqualTo(net.weichware.jtable.model.DataCategory.TEXT);
            assertThat(result.columns().stream().filter(c -> c.value() != null
                    && c.value().id().equals("maxdate")).findFirst().orElseThrow().meta().category())
                    .isEqualTo(net.weichware.jtable.model.DataCategory.DATE);
            assertThat(result.columns().stream().filter(c -> c.value() != null
                    && c.value().id().equals("minupper")).findFirst().orElseThrow().meta().category())
                    .isEqualTo(net.weichware.jtable.model.DataCategory.TEXT);

            PivotSpec percentText = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(field("PRODUCT")), List.of(),
                    List.of(new PivotSpec.Value("bad", "Bad", PivotSpec.Aggregation.MIN, "REGION", "", null,
                            PivotSpec.DisplayMode.PERCENT_GRAND_TOTAL, "", "")), List.of(), Map.of());
            ResolvedSource source = ResolvedSource.resolve(ws, new TableRef("PUBLIC", "SALES"), null);
            assertThat(PivotValidator.validateSpec(percentText, source.meta(), DisplayFormats.defaults()))
                    .contains("requires a numeric value");
        }
    }

    @Test
    void descendingSortKeepsNullMembersLast(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            PivotSpec spec = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(field("REGION"), new PivotSpec.AxisField("CITY", true, null)),
                    List.of(field("PRODUCT")),
                    List.of(value("sum", PivotSpec.Aggregation.SUM, "QTY")), List.of(), Map.of());
            PivotResult result = run(ws, spec);
            // Descending city within West: Reno before NULL (blank stays last).
            assertThat(result.rows()).extracting(r -> String.join("|", r.labelTexts()))
                    .containsSequence("West|Reno", "West|(blank)", "West Total|");
        }
    }

    @Test
    void coalesceInferenceHandlesNullLiteralsAndInvalidExpressions(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            ResolvedSource source = ResolvedSource.resolve(ws, new TableRef("PUBLIC", "SALES"), null);
            PivotSpec percentSpec = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(field("PRODUCT")), List.of(),
                    List.of(new PivotSpec.Value("p", "Pct", PivotSpec.Aggregation.MIN, "",
                            "COALESCE(NULL, QTY)", null, PivotSpec.DisplayMode.PERCENT_GRAND_TOTAL,
                            "", "")), List.of(), Map.of());
            assertThat(PivotValidator.validateSpec(percentSpec, source.meta(), DisplayFormats.defaults()))
                    .isNull();
            PivotResult percentResult = run(ws, percentSpec);
            PivotResult.Column pctCol = percentResult.columns().stream()
                    .filter(PivotResult.Column::isMeasure).findFirst().orElseThrow();
            assertThat(pctCol.meta().category()).isEqualTo(net.weichware.jtable.model.DataCategory.DECIMAL);
            assertThat(percentResult.cell(0, 1)).isNotNull();

            PivotSpec textSpec = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(field("PRODUCT")), List.of(),
                    List.of(new PivotSpec.Value("t", "MinText", PivotSpec.Aggregation.MIN, "",
                            "COALESCE(NULL, REGION)", null, PivotSpec.DisplayMode.VALUE, "", "")),
                    List.of(), Map.of());
            PivotResult textResult = run(ws, textSpec);
            PivotResult.Column textCol = textResult.columns().stream()
                    .filter(PivotResult.Column::isMeasure).findFirst().orElseThrow();
            assertThat(textCol.meta().category()).isEqualTo(net.weichware.jtable.model.DataCategory.TEXT);
            assertThat(textResult.cell(0, 1)).isEqualTo("East");
        }
    }

    @Test
    void uncollapsedColumnKeysEnforcesColumnLimit(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            ResolvedSource source = ResolvedSource.resolve(ws, new TableRef("PUBLIC", "SALES"), null);
            PivotSpec spec = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(), List.of(field("REGION"), field("CITY"), field("PRODUCT")),
                    List.of(value("sum", PivotSpec.Aggregation.SUM, "QTY")), List.of(), Map.of());
            PivotDataset dataset = new PivotDataset(0, 3, 1);
            String[] vals = new String[15];
            for (int i = 0; i < vals.length; i++) {
                vals[i] = "v" + i;
            }
            for (String a : vals) {
                for (String b : vals) {
                    for (String c : vals) {
                        dataset.put(new PivotDataset.GroupKey(0, List.of(), 3, List.of(a, b, c)),
                                new Object[]{BigDecimal.ONE});
                    }
                }
            }
            assertThatThrownBy(() -> PivotEngine.uncollapsedColumnKeys(dataset, source, spec,
                    DisplayFormats.defaults()))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("too many columns");
        }
    }

}
