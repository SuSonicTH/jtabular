package net.weichware.jtable.pivot;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ColumnDisplay;
import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.io.ExportFormat;
import net.weichware.jtable.io.ExportRequest;
import net.weichware.jtable.io.ExportService;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.StyleOperator;
import net.weichware.jtable.model.StyleRule;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JButton;
import javax.swing.JList;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class PivotUiAndMetadataTest {

    private static void createSales(Workspace ws) {
        ws.withConnection(c -> {
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TABLE sales(id INT PRIMARY KEY, region VARCHAR(20), product VARCHAR(20), "
                        + "qty INT, price DECIMAL(10,2))");
                st.execute("INSERT INTO sales VALUES (1,'East','Books',2,10.00)");
                st.execute("INSERT INTO sales VALUES (2,'East','Toys',1,20.00)");
                st.execute("INSERT INTO sales VALUES (3,'West','Books',4,5.00)");
            }
            return null;
        });
    }

    private static PivotSpec spec() {
        return new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                List.of(new PivotSpec.AxisField("REGION", false, null)),
                List.of(new PivotSpec.AxisField("PRODUCT", false, null)),
                List.of(new PivotSpec.Value("sum", "Sum", PivotSpec.Aggregation.SUM, "QTY", "", null,
                                PivotSpec.DisplayMode.VALUE, "", ""),
                        new PivotSpec.Value("pct", "Pct", PivotSpec.Aggregation.SUM, "QTY", "", null,
                                PivotSpec.DisplayMode.PERCENT_GRAND_TOTAL, "", "")),
                List.of(), Map.of());
    }

    private static <T extends Component> List<T> findComponents(Container root, Class<T> type) {
        List<T> found = new ArrayList<>();
        for (Component component : root.getComponents()) {
            if (type.isInstance(component)) {
                found.add(type.cast(component));
            }
            if (component instanceof Container container) {
                found.addAll(findComponents(container, type));
            }
        }
        return found;
    }

    private static JButton findButton(Container root, String text) {
        for (JButton button : findComponents(root, JButton.class)) {
            if (text.equals(button.getText())) {
                return button;
            }
        }
        throw new AssertionError("Button not found: " + text);
    }

    @Test
    void fieldPanelButtonsPlaceFieldsAndDefaultAggregations(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createSales(ws);
            ResolvedSource source = ResolvedSource.resolve(ws, new TableRef("PUBLIC", "SALES"), null);
            AtomicReference<PivotSpec> captured = new AtomicReference<>(PivotSpec.empty());
            AtomicReference<PivotFieldPanel> panelRef = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> panelRef.set(new PivotFieldPanel(ws, source, PivotSpec.empty(),
                    DisplayFormats.defaults(), captured::set)));
            PivotFieldPanel panel = panelRef.get();
            // Source field list is the first JList in traversal order.
            JList<?> sourceList = findComponents(panel, JList.class).get(0);
            SwingUtilities.invokeAndWait(() -> {
                selectListItem(sourceList, "REGION");
                findButton(panel, "Add to Rows").doClick();
            });
            assertThat(captured.get().rows()).extracting(PivotSpec.AxisField::field)
                    .containsExactly("REGION");
            SwingUtilities.invokeAndWait(() -> {
                selectListItem(sourceList, "QTY");
                findButton(panel, "Add to Values").doClick();
            });
            assertThat(captured.get().values()).hasSize(1);
            assertThat(captured.get().values().get(0).aggregation()).isEqualTo(PivotSpec.Aggregation.SUM);
            assertThat(captured.get().values().get(0).column()).isEqualTo("QTY");
            SwingUtilities.invokeAndWait(() -> {
                selectListItem(sourceList, "REGION");
                findButton(panel, "Add to Filters").doClick();
            });
            // Moving a field to another area removes it from the previous area.
            assertThat(captured.get().filters()).containsExactly("REGION");
            assertThat(captured.get().rows()).isEmpty();
            SwingUtilities.invokeAndWait(() -> {
                selectListItem(sourceList, "REGION");
                findButton(panel, "Add to Columns").doClick();
            });
            assertThat(captured.get().filters()).isEmpty();
            assertThat(captured.get().columns()).extracting(PivotSpec.AxisField::field)
                    .containsExactly("REGION");
        }
    }

    private static void selectListItem(JList<?> list, String prefix) {
        for (int i = 0; i < list.getModel().getSize(); i++) {
            Object item = list.getModel().getElementAt(i);
            if (item != null && item.toString().startsWith(prefix)) {
                list.setSelectedIndex(i);
                return;
            }
        }
        throw new AssertionError("List item not found: " + prefix);
    }

    @Test
    void distinctServiceAppliesOtherFiltersSearchAndNull(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createSales(ws);
            ResolvedSource source = ResolvedSource.resolve(ws, new TableRef("PUBLIC", "SALES"), null);
            PivotSpec spec = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(new PivotSpec.AxisField("REGION", false, null)), List.of(),
                    List.of(new PivotSpec.Value("c", "Count", PivotSpec.Aggregation.COUNT_ROWS, "", "", null,
                            PivotSpec.DisplayMode.VALUE, "", "")),
                    List.of("PRODUCT"), Map.of("PRODUCT", new PivotSpec.FieldFilter("PRODUCT", true, false,
                    List.of("Books"), false, null)));
            // Distinct values for REGION are constrained by PRODUCT=Books (East, West).
            PivotDistinctService.Result all = PivotDistinctService.fetch(ws, source, spec, "REGION",
                    DisplayFormats.defaults(), "");
            assertThat(all.values()).extracting(PivotDistinctService.ValueItem::value)
                    .containsExactlyInAnyOrder("East", "West");
            PivotDistinctService.Result search = PivotDistinctService.fetch(ws, source, spec, "REGION",
                    DisplayFormats.defaults(), "ea");
            assertThat(search.values()).extracting(PivotDistinctService.ValueItem::value)
                    .containsExactly("East");
            assertThat(all.hasNull()).isFalse();
            PivotDistinctService.Result prod = PivotDistinctService.fetch(ws, source, spec, "PRODUCT",
                    DisplayFormats.defaults(), "");
            assertThat(prod.values()).extracting(PivotDistinctService.ValueItem::value)
                    .contains("Books", "Toys");
        }
    }

    @Test
    void displayMetadataReconcileAndLifecycleRenameDelete(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createSales(ws);
            TableRef table = new TableRef("PUBLIC", "SALES");
            PivotSpec spec = spec();
            PivotService.SaveResult saved = PivotService.create(ws,
                    new PivotDefinition(table, "P1", null, spec),
                    List.of("row|REGION", "col|1|Qm9va3M|m:sum"));
            assertThat(saved.reconciliation().addedKeys()).contains("row|REGION", "col|1|Qm9va3M|m:sum");

            Map<String, String> settings1 = Map.of(
                    net.weichware.jtable.storage.FileSettings.KEY_LABEL, "Custom Region",
                    net.weichware.jtable.storage.FileSettings.KEY_WIDTH, "222");
            Map<String, Map<String, String>> updates = new java.util.LinkedHashMap<>();
            updates.put("row|REGION", settings1);
            List<StyleRule> rules = List.of(new StyleRule(
                    net.weichware.jtable.model.StyleRuleValidator.SCOPE_PIVOT, "owned", 0,
                    "row|REGION", "EQ", "East", null, 0xFF000000, null, true, null));
            ws.updatePivotColumnSettingsAndStyleRules(table, "P1", updates, rules);
            TableMeta meta = displayMeta(List.of("row|REGION", "col|1|Qm9va3M|m:sum"));
            ColumnDisplayLayout layout = ws.loadPivotColumnLayout(table, "P1", meta);
            ColumnDisplay region = layout.display("row|REGION");
            assertThat(region.label()).isEqualTo("Custom Region");
            assertThat(region.width()).isEqualTo(222);

            // Changing output keys removes stale metadata and adds new keys.
            PivotService.SaveResult updated = PivotService.update(ws,
                    new PivotDefinition(table, "P1", null, spec),
                    List.of("row|REGION", "col|1|Qm9va3M|m:sum"),
                    List.of("row|REGION", "col|1|VG95cw|m:sum"));
            assertThat(updated.reconciliation().removedKeys()).containsExactly("col|1|Qm9va3M|m:sum");
            assertThat(updated.reconciliation().addedKeys()).containsExactly("col|1|VG95cw|m:sum");
            TableMeta meta2 = displayMeta(List.of("row|REGION", "col|1|VG95cw|m:sum"));
            ColumnDisplayLayout layout2 = ws.loadPivotColumnLayout(table, "P1", meta2);
            assertThat(layout2.displays()).extracting(ColumnDisplay::columnName)
                    .containsExactly("row|REGION", "col|1|VG95cw|m:sum");
            ColumnDisplay added = layout2.displays().stream()
                    .filter(d -> d.columnName().equals("col|1|VG95cw|m:sum")).findFirst().orElseThrow();
            assertThat(added.order()).isGreaterThan(0);

            // Renaming the table rekeys pivot rows and metadata.
            TableRef renamed = new TableRef("PUBLIC", "SALES2");
            net.weichware.jtable.model.TableAdminService.renameTable(ws, table, "SALES2");
            assertThat(PivotService.find(ws, renamed, "P1")).isNotNull();
            assertThat(PivotService.find(ws, table, "P1")).isNull();
            ColumnDisplayLayout renamedLayout = ws.loadPivotColumnLayout(renamed, "P1", meta2);
            // Metadata was rekeyed under the new table before the reconcile changed columns.
            assertThat(renamedLayout.display("row|REGION").label()).isEqualTo("Custom Region");

            // Deleting the renamed table removes pivot rows and pivot metadata.
            net.weichware.jtable.model.TableAdminService.deleteTable(ws, renamed);
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     var rs = st.executeQuery("SELECT COUNT(*) FROM _jtabular_pivot_")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isZero();
                }
                try (var ps = c.prepareStatement("SELECT COUNT(*) FROM _jtabular_setting_ WHERE scope = 'PIVOT'")) {
                    try (var rs = ps.executeQuery()) {
                        rs.next();
                        assertThat(rs.getInt(1)).isZero();
                    }
                }
                try (var ps = c.prepareStatement(
                        "SELECT COUNT(*) FROM _jtabular_style_rule_ WHERE owner_scope = 'PIVOT'")) {
                    try (var rs = ps.executeQuery()) {
                        rs.next();
                        assertThat(rs.getInt(1)).isZero();
                    }
                }
                return null;
            });
        }
    }

    private static TableMeta displayMeta(List<String> keys) {
        List<ColumnMeta> columns = new ArrayList<>();
        for (int i = 0; i < keys.size(); i++) {
            columns.add(new ColumnMeta(keys.get(i), java.sql.Types.VARCHAR, "VARCHAR", 100, 0, true,
                    i + 1, null, false, 0, false, false, net.weichware.jtable.model.DataCategory.TEXT));
        }
        return new TableMeta(new TableRef("RESULT", "PIVOT"), columns);
    }

    @Test
    void pivotTabLoadsAsyncAndExportsVisibleLayout(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createSales(ws);
            ResolvedSource source = ResolvedSource.resolve(ws, new TableRef("PUBLIC", "SALES"), null);
            TableRef table = source.table();
            PivotDefinition def = new PivotDefinition(table, "Sales Pivot", null, spec());
            PivotService.create(ws, def,
                    List.of("row|REGION", "col|1|Qm9va3M|m:sum", "col|1|VG95cw|m:sum", "col|0||m:sum"));
            PivotTab[] holder = new PivotTab[1];
            SwingUtilities.invokeAndWait(() -> holder[0] = new PivotTab(null, ws, source, def));
            PivotTab tab = holder[0];
            long deadline = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < deadline && (tab.isLoading() || tab.result().isEmpty())) {
                Thread.sleep(25);
            }
            assertThat(tab.result().isEmpty()).isFalse();
            assertThat(tab.result().rows()).hasSize(3);
            assertThat(tab.visibleColumns()).isNotEmpty();
            PivotExportDialog.PivotExport export = PivotExportDialog.buildExport(tab);
            Path csv = root.resolve("pivot.csv");
            ExportRequest request = new ExportRequest(csv, ExportFormat.CSV, export.source(), true,
                    StandardCharsets.UTF_8, ',', '"', "", true, "Pivot", export.layout(), tab.formats());
            ExportService.export(ws, request, null, () -> false);
            String text = Files.readString(csv, StandardCharsets.UTF_8);
            assertThat(text).contains("REGION");
            assertThat(text).contains("Books / Sum");
            assertThat(text).contains("East");
            assertThat(text).contains("Grand Total");
            // Percent measure formatted with percent pattern.
            assertThat(text).contains("%");
            SwingUtilities.invokeAndWait(tab::dispose);
        }
    }
    private static void waitFor(PivotTab tab, java.util.function.BooleanSupplier condition) throws Exception {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline && !condition.getAsBoolean()) {
            Thread.sleep(25);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }

    @Test
    void ownerEncodingIsolatesPivotNamesWithColonsAndPrefixes(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createSales(ws);
            TableRef table = new TableRef("PUBLIC", "SALES");
            PivotSpec spec = spec();
            PivotService.create(ws, new PivotDefinition(table, "A", null, spec),
                    List.of("row|REGION", "col|1|Qm9va3M|m:sum"));
            PivotService.create(ws, new PivotDefinition(table, "A:B", null, spec),
                    List.of("row|REGION", "col|1|Qm9va3M|m:sum"));
            Map<String, Map<String, String>> keep = Map.of("row|REGION", Map.of(
                    net.weichware.jtable.storage.FileSettings.KEY_LABEL, "Keep Me",
                    net.weichware.jtable.storage.FileSettings.KEY_WIDTH, "333"));
            ws.updatePivotColumnSettingsAndStyleRules(table, "A:B", keep, List.of());
            // Reconciling pivot A (removing its column keys) must not touch A:B settings.
            PivotService.update(ws, new PivotDefinition(table, "A", null, spec),
                    List.of("row|REGION", "col|1|Qm9va3M|m:sum"), List.of("row|REGION"));
            TableMeta meta = displayMeta(List.of("row|REGION"));
            assertThat(ws.loadPivotColumnLayout(table, "A:B", meta).display("row|REGION").label())
                    .isEqualTo("Keep Me");
            PivotService.delete(ws, table, "A");
            assertThat(ws.loadPivotColumnLayout(table, "A:B", meta).display("row|REGION").label())
                    .isEqualTo("Keep Me");
            assertThat(PivotService.find(ws, table, "A:B")).isNotNull();
        }
    }

    @Test
    void pivotTabRefreshReResolvesSavedViewDefinitionAndPersistsValidEditsImmediately(@TempDir Path root)
            throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createSales(ws);
            TableRef table = new TableRef("PUBLIC", "SALES");
            ws.withConnection(c -> {
                try (var ps = c.prepareStatement("INSERT INTO _jtabular_view_ VALUES ('PUBLIC','SALES',"
                        + "'V1',?,'SQL',NULL,FALSE)")) {
                    ps.setString(1, "SELECT region AS \"reg\", qty AS \"units\" FROM sales");
                    ps.executeUpdate();
                }
                return null;
            });
            ResolvedSource source = ResolvedSource.resolve(ws, table, "V1");
            PivotSpec viewSpec = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(new PivotSpec.AxisField("reg", false, null)), List.of(),
                    List.of(new PivotSpec.Value("sum", "Sum units", PivotSpec.Aggregation.SUM, "units", "",
                            null, PivotSpec.DisplayMode.VALUE, "", "")), List.of(), Map.of());
            PivotDefinition def = new PivotDefinition(table, "ViewPivot", "V1", viewSpec);
            PivotService.create(ws, def, List.of("row|reg", "col|0||m:sum"));
            PivotTab[] holder = new PivotTab[1];
            SwingUtilities.invokeAndWait(() -> holder[0] = new PivotTab(null, ws, source, def));
            PivotTab tab = holder[0];
            waitFor(tab, () -> !tab.isLoading() && !tab.result().isEmpty());
            assertThat(tab.result().cell(0, 1).toString()).isEqualTo("3");

            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.executeUpdate("UPDATE _jtabular_view_ SET sql_text = "
                            + "'SELECT region AS \"reg\", qty * 10 AS \"units\" FROM sales' "
                            + "WHERE view_name = 'V1'");
                }
                return null;
            });
            SwingUtilities.invokeAndWait(tab::refresh);
            waitFor(tab, () -> !tab.isLoading() && tab.result().cell(0, 1) != null
                    && tab.result().cell(0, 1).toString().equals("30"));

            // A valid edit made just before closing is synchronously flushed and persisted.
            PivotSpec edited = viewSpec.withLayout(PivotSpec.Layout.COMPACT);
            SwingUtilities.invokeAndWait(() -> {
                tab.handleSpecEdited(edited);
                assertThat(ws.isDirty()).isTrue();
                assertThat(tab.flushPendingSpecSync()).isTrue();
                tab.dispose();
            });
            assertThat(PivotService.find(ws, table, "ViewPivot").spec().layout())
                    .isEqualTo(PivotSpec.Layout.COMPACT);

            // A spec that compiles but fails at query time is not persisted by a flush.
            PivotDefinition good = PivotService.find(ws, table, "ViewPivot");
            PivotSpec badSpec = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(new PivotSpec.AxisField("reg", false, null)), List.of(),
                    List.of(new PivotSpec.Value("bad", "Bad", PivotSpec.Aggregation.COUNT, "",
                            "CAST(reg AS INT)", null, PivotSpec.DisplayMode.VALUE, "", "")),
                    List.of(), Map.of());
            assertThat(PivotValidator.validateSpec(badSpec, source.meta(), DisplayFormats.defaults())).isNull();
            PivotTab[] second = new PivotTab[1];
            SwingUtilities.invokeAndWait(() -> second[0] = new PivotTab(null, ws, source, good));
            PivotTab tab2 = second[0];
            waitFor(tab2, () -> !tab2.isLoading() && !tab2.result().isEmpty());
            SwingUtilities.invokeAndWait(() -> {
                tab2.handleSpecEdited(badSpec);
                assertThat(tab2.flushPendingSpecSync()).isFalse();
                tab2.dispose();
            });
            assertThat(PivotService.find(ws, table, "ViewPivot").spec().values().get(0).id())
                    .isEqualTo("sum");
        }
    }

    @Test
    void refreshWithCollapsedColumnGroupKeepsHiddenColumnMetadataAndRules(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createSales(ws);
            TableRef table = new TableRef("PUBLIC", "SALES");
            PivotSpec spec = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(new PivotSpec.AxisField("REGION", false, null)),
                    List.of(new PivotSpec.AxisField("PRODUCT", false, null),
                            new PivotSpec.AxisField("PRICE", false, null)),
                    List.of(new PivotSpec.Value("sum", "Sum", PivotSpec.Aggregation.SUM, "QTY", "", null,
                            PivotSpec.DisplayMode.VALUE, "", "")), List.of(), Map.of());
            PivotDefinition def = new PivotDefinition(table, "CollapsePivot", null, spec);
            PivotService.create(ws, def, List.of());
            ResolvedSource source = ResolvedSource.resolve(ws, table, null);
            PivotTab[] holder = new PivotTab[1];
            SwingUtilities.invokeAndWait(() -> holder[0] = new PivotTab(null, ws, source, def));
            PivotTab tab = holder[0];
            waitFor(tab, () -> !tab.isLoading() && !tab.result().isEmpty()
                    && !tab.visibleColumns().isEmpty());
            // Pick the first Books leaf measure column and give it a custom label + style rule.
            PivotTab.DisplayColumn booksColumn = tab.visibleColumns().stream()
                    .filter(dc -> dc.column().isMeasure() && dc.headerLabels().stream()
                            .anyMatch(h -> h.contains("Books") && !h.contains("Total")))
                    .findFirst().orElseThrow();
            String hiddenKey = booksColumn.key();
            ws.updatePivotColumnSettingsAndStyleRules(table, "CollapsePivot",
                    Map.of(hiddenKey, Map.of(
                            net.weichware.jtable.storage.FileSettings.KEY_LABEL, "Books Custom")),
                    List.of(new StyleRule("PIVOT", "owned", 0, hiddenKey, "GT", "0", null,
                            0xFF000000, null, true, null)));
            // Simulate a saved pivot loading that metadata.
            waitFor(tab, () -> !tab.isLoading());
            SwingUtilities.invokeAndWait(() -> {
                tab.onWorkspaceSaved();
                tab.viewState().toggleGroup(PivotViewState.groupKey('c', 1, List.of("Books")));
                tab.refresh();
            });
            waitFor(tab, () -> !tab.isLoading() && tab.result().columns().stream()
                    .filter(PivotResult.Column::isMeasure)
                    .noneMatch(c -> c.key().equals(hiddenKey))
                    && tab.visibleColumns().stream().noneMatch(dc -> dc.key().equals(hiddenKey)));
            // Reloading the full (expanded) layout still finds the custom label and rule.
            SwingUtilities.invokeAndWait(() -> {
                tab.viewState().clear();
                tab.refresh();
            });
            waitFor(tab, () -> !tab.isLoading() && tab.result().columns().stream()
                    .filter(PivotResult.Column::isMeasure)
                    .anyMatch(c -> c.key().equals(hiddenKey))
                    && tab.visibleColumns().stream().anyMatch(dc -> dc.key().equals(hiddenKey)));
            assertThat(tab.visibleColumns()).filteredOn(dc -> dc.key().equals(hiddenKey))
                    .singleElement().satisfies(dc -> assertThat(dc.label()).isEqualTo("Books Custom"));
            assertThat(ws.ownStyleRules(net.weichware.jtable.model.StyleRuleValidator.SCOPE_PIVOT,
                    net.weichware.jtable.storage.FileSettings.pivotOwner(table, "CollapsePivot")))
                    .extracting(StyleRule::columnName).contains(hiddenKey);
            SwingUtilities.invokeAndWait(tab::dispose);
        }
    }

    @Test
    void exportUsesOverriddenSingleMeasureLabel(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createSales(ws);
            TableRef table = new TableRef("PUBLIC", "SALES");
            PivotSpec single = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                    List.of(new PivotSpec.AxisField("REGION", false, null)),
                    List.of(new PivotSpec.AxisField("PRODUCT", false, null)),
                    List.of(new PivotSpec.Value("sum", "", PivotSpec.Aggregation.SUM, "QTY", "", null,
                            PivotSpec.DisplayMode.VALUE, "", "")), List.of(), Map.of());
            PivotDefinition def = new PivotDefinition(table, "LabelPivot", null, single);
            PivotService.create(ws, def, List.of("row|REGION", "col|1|Qm9va3M|m:sum",
                    "col|1|VG95cw|m:sum", "col|0||m:sum"));
            Map<String, Map<String, String>> update = Map.of("col|1|Qm9va3M|m:sum",
                    Map.of(net.weichware.jtable.storage.FileSettings.KEY_LABEL, "Revenue"));
            ws.updatePivotColumnSettingsAndStyleRules(table, "LabelPivot", update, List.of());
            ResolvedSource source = ResolvedSource.resolve(ws, table, null);
            PivotTab[] holder = new PivotTab[1];
            SwingUtilities.invokeAndWait(() -> holder[0] = new PivotTab(null, ws, source, def));
            PivotTab tab = holder[0];
            waitFor(tab, () -> !tab.isLoading() && !tab.result().isEmpty());
            PivotExportDialog.PivotExport export = PivotExportDialog.buildExport(tab);
            assertThat(export.source().columns()).extracting(ColumnMeta::name)
                    .containsExactly("REGION", "Revenue", "Toys / Sum of QTY", "Grand Total / Sum of QTY");
            SwingUtilities.invokeAndWait(tab::dispose);
        }
    }

}
