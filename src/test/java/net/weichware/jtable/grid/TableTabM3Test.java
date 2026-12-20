package net.weichware.jtable.grid;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.config.ColumnDisplay;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.StyleRule;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.FileSettings;
import net.weichware.jtable.views.ViewDefinition;
import net.weichware.jtable.views.ViewService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.table.TableCellRenderer;
import java.awt.Component;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class TableTabM3Test {

    private static AppContext contextWithTables(Path root, String... sql) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        AppContext context = AppContext.start(locator);
        context.workspace().withConnection(c -> {
            try (Statement st = c.createStatement()) {
                for (String statement : sql) {
                    st.execute(statement);
                }
            }
            return null;
        });
        return context;
    }

    @Test
    void defaultViewSelectionReadOnlySwitchingDisplaySettingsAndStyles(@TempDir Path root) throws Exception {
        AppContext context = contextWithTables(root,
                "CREATE TABLE items(id INT PRIMARY KEY, name VARCHAR(30), amount DECIMAL(10,2), cat_id INT)",
                "INSERT INTO items VALUES (1, 'alpha', 10.5, 1)",
                "INSERT INTO items VALUES (2, 'beta', 200.00, 2)",
                "CREATE TABLE cats(id INT PRIMARY KEY, label VARCHAR(30))",
                "INSERT INTO cats VALUES (1, 'A')",
                "INSERT INTO cats VALUES (2, 'B')");
        try {
            TableRef ref = new TableRef("PUBLIC", "ITEMS");
            ViewService.createView(context.workspace(), new ViewDefinition(ref, "joined",
                    "SELECT i.id AS id, i.name AS name, c.label AS category, i.amount AS amount "
                            + "FROM items i LEFT JOIN cats c ON i.cat_id = c.id ORDER BY i.id",
                    ViewDefinition.MODE_SQL, null, true));
            ViewService.createView(context.workspace(), new ViewDefinition(ref, "names",
                    "SELECT id, name FROM items ORDER BY id DESC",
                    ViewDefinition.MODE_SQL, null, false));
            TableSource source = TableSource.load(context.workspace(), ref);
            List<ViewDefinition> views = context.workspace().listViews(ref);
            AtomicReference<TableTab> tabRef = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> tabRef.set(new TableTab(context, source,
                    context.workspace().displayFormats(), context.workspace().loadColumnLayout(ref, source.meta()),
                    views, null)));
            TableTab tab = tabRef.get();
            await(() -> tab.currentView() != null && !tab.isViewLoading()
                    && tab.model().controller().isReady() && !tab.model().controller().isLoading()
                    && tab.model().getValueAt(0, 0) != null && tab.model().getValueAt(1, 2) != null);
            assertThat(tab.selectedViewName()).isEqualTo("joined");
            assertThat(tab.currentView().name()).isEqualTo("joined");
            assertThat(tab.viewNames()).containsExactly("joined", "names");
            SwingUtilities.invokeAndWait(() -> {
                JComboBox<?> picker = tab.viewPicker();
                assertThat(picker.getItemCount()).isEqualTo(3);
                assertThat(picker.getItemAt(0).toString()).isEqualTo("Table");
                assertThat(picker.getItemAt(1).toString()).isEqualTo("joined");
                assertThat(picker.getItemAt(2).toString()).isEqualTo("names");
                assertThat(tab.isEditableSource()).isFalse();
                assertThat(tab.addButton().isEnabled()).isFalse();
                assertThat(tab.deleteButton().isEnabled()).isFalse();
                assertThat(tab.isDisplaySettingsEditable()).isTrue();
                assertThat(tab.model().isCellEditable(0, 0)).isFalse();
                assertThat(tab.model().getValueAt(0, 2)).isEqualTo("A");
                assertThat(tab.model().getValueAt(1, 2)).isEqualTo("B");
                tab.table().changeSelection(0, 2, false, false);
                assertThat(tab.selectedColumnInfo()).contains("View: joined").contains("read-only view");
            });
            assertThat(context.workspace().activeSessionCount()).isEqualTo(1);

            // View display settings write view-scoped metadata; interactive resize persists too.
            List<String> errors = tab.saveDisplaySettings(List.of(
                    new ColumnDisplay("ID", "Identifier", true, 0, 90, ColumnDisplay.Alignment.RIGHT, ""),
                    new ColumnDisplay("NAME", "Name", true, 1, 160, ColumnDisplay.Alignment.LEFT, ""),
                    new ColumnDisplay("CATEGORY", "Category", true, 2, 140, ColumnDisplay.Alignment.LEFT, ""),
                    new ColumnDisplay("AMOUNT", "Amount", true, 3, 120, ColumnDisplay.Alignment.RIGHT,
                            "#,##0.00")));
            assertThat(errors).isEmpty();
            var viewLayout = context.workspace().loadViewColumnLayout(ref, "joined", tab.meta());
            assertThat(viewLayout.display("ID").label()).isEqualTo("Identifier");
            assertThat(viewLayout.display("ID").width()).isEqualTo(90);
            SwingUtilities.invokeAndWait(() -> {
                assertThat(tab.displayLayout().display("ID").label()).isEqualTo("Identifier");
                assertThat(tab.table().getColumnModel().getColumn(0).getHeaderValue()).isEqualTo("Identifier");
                assertThat(tab.table().getColumnModel().getColumn(0).getWidth()).isEqualTo(90);
                tab.table().getColumnModel().getColumn(0).setWidth(135);
            });
            assertThat(tab.flushColumnPersistence()).isTrue();
            assertThat(context.workspace().loadViewColumnLayout(ref, "joined", tab.meta())
                    .display("ID").width()).isEqualTo(135);

            // View owner style rules render on the grid; empty owner inherits DEFAULT rules as a whole.
            List<String> styleErrors = tab.saveStyleRules(List.of(
                    new StyleRule("VIEW", FileSettings.viewOwner(ref, "joined"), 0, "CATEGORY", "EQ", "A",
                            null, null, 0xFFFF0000, true, false)));
            assertThat(styleErrors).isEmpty();
            SwingUtilities.invokeAndWait(() -> {
                TableCellRenderer renderer = tab.table().getCellRenderer(0, 2);
                Component rendered = renderer.getTableCellRendererComponent(tab.table(), null, false, false, 0, 2);
                assertThat(((JLabel) rendered).getText()).isEqualTo("A");
                assertThat(((JLabel) rendered).getBackground().getRGB()).isEqualTo(0xFFFF0000);
                assertThat(((JLabel) rendered).getFont().isBold()).isTrue();
            });
            tab.saveStyleRules(List.of());
            context.workspace().replaceStyleRules("DEFAULT", "DEFAULT", List.of(
                    new StyleRule("DEFAULT", "DEFAULT", 0, "NAME", "CONTAINS", "beta", null,
                            null, 0xFF00FF00, false, true)));
            SwingUtilities.invokeAndWait(() -> tab.onWorkspaceSaved(context.displayFormats(), null));
            await(() -> tab.currentView() != null && !tab.isViewLoading()
                    && tab.model().controller().isReady() && !tab.model().controller().isLoading()
                    && tab.model().getValueAt(1, 1) != null && tab.styleRules().size() == 1);
            SwingUtilities.invokeAndWait(() -> {
                TableCellRenderer renderer = tab.table().getCellRenderer(1, 1);
                Component rendered = renderer.getTableCellRendererComponent(tab.table(), null, false, false, 1, 1);
                assertThat(((JLabel) rendered).getText()).isEqualTo("beta");
                assertThat(((JLabel) rendered).getBackground().getRGB()).isEqualTo(0xFF00FF00);
                assertThat(((JLabel) rendered).getFont().isItalic()).isTrue();
            });

            // Sort state is cleared when switching views; switching back to Table restores editability.
            SwingUtilities.invokeAndWait(() -> {
                tab.table().setSize(900, 400);
                tab.table().getTableHeader().setSize(900, 30);
                var header = tab.table().getTableHeader();
                header.dispatchEvent(new MouseEvent(header, MouseEvent.MOUSE_CLICKED,
                        System.currentTimeMillis(), 0, 10, 8, 1, false, MouseEvent.BUTTON1));
            });
            assertThat(tab.sortState().isEmpty()).isFalse();
            assertThat(tab.selectView("names")).isTrue();
            await(() -> tab.currentView() != null && tab.currentView().name().equals("names")
                    && !tab.isViewLoading() && tab.model().controller().isReady()
                    && !tab.model().controller().isLoading()
                    && tab.model().getValueAt(0, 0) != null);
            assertThat(tab.sortState().isEmpty()).isTrue();
            assertThat(tab.filters().isEmpty()).isTrue();
            assertThat(tab.meta().columns()).extracting(c -> c.name()).containsExactly("ID", "NAME");
            assertThat(tab.model().getValueAt(0, 0)).isEqualTo(2);
            assertThat(context.workspace().activeSessionCount()).isEqualTo(1);
            SwingUtilities.invokeAndWait(() -> {
                assertThat(tab.selectedViewName()).isEqualTo("names");
                assertThat(tab.viewPicker().getSelectedItem().toString()).isEqualTo("names");
            });

            assertThat(tab.selectView("Table")).isTrue();
            await(() -> tab.currentView() == null && !tab.isViewLoading()
                    && tab.model().controller().isReady() && !tab.model().controller().isLoading());
            assertThat(tab.selectedViewName()).isEqualTo("Table");
            assertThat(tab.isEditableSource()).isTrue();
            assertThat(tab.isDisplaySettingsEditable()).isTrue();
            assertThat(tab.meta().columns()).extracting(c -> c.name())
                    .containsExactly("ID", "NAME", "AMOUNT", "CAT_ID");
            assertThat(context.workspace().activeSessionCount()).isZero();
            SwingUtilities.invokeAndWait(() -> {
                assertThat(tab.addButton().isEnabled()).isTrue();
                assertThat(tab.selectedColumnInfo()).contains("ITEMS").doesNotContain("read-only view");
            });
            SwingUtilities.invokeAndWait(tab::dispose);
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void brokenDefaultViewFallsBackToTableAndBrokenSelectedViewShowsErrorPanel(@TempDir Path root) throws Exception {
        AppContext context = contextWithTables(root,
                "CREATE TABLE t(id INT PRIMARY KEY, v VARCHAR(20))",
                "INSERT INTO t VALUES (1, 'a')",
                "CREATE TABLE lookup(id INT PRIMARY KEY, label VARCHAR(20))",
                "INSERT INTO lookup VALUES (1, 'L')");
        try {
            TableRef ref = new TableRef("PUBLIC", "T");
            ViewService.createView(context.workspace(), new ViewDefinition(ref, "bad_default",
                    "SELECT t.id AS id, l.label AS label FROM t LEFT JOIN lookup l ON t.id = l.id",
                    ViewDefinition.MODE_SQL, null, true));
            ViewService.createView(context.workspace(), new ViewDefinition(ref, "good",
                    "SELECT id, v FROM t ORDER BY id", ViewDefinition.MODE_SQL, null, false));
            context.workspace().withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("DROP TABLE lookup");
                }
                return null;
            });
            TableSource source = TableSource.load(context.workspace(), ref);
            List<ViewDefinition> views = context.workspace().listViews(ref);
            AtomicReference<TableTab> tabRef = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> tabRef.set(new TableTab(context, source,
                    context.workspace().displayFormats(), context.workspace().loadColumnLayout(ref, source.meta()),
                    views, null)));
            TableTab tab = tabRef.get();
            await(() -> tab.currentView() == null && !tab.isViewLoading()
                    && tab.model().controller().isReady() && !tab.model().controller().isLoading());
            SwingUtilities.invokeAndWait(() -> {
                assertThat(tab.selectedViewName()).isEqualTo("Table");
                assertThat(tab.isBroken()).isFalse();
                assertThat(tab.isEditableSource()).isTrue();
                assertThat(tab.addButton().isEnabled()).isTrue();
            });

            // Explicitly selecting the broken view shows the error panel with Edit view/Close Tab.
            assertThat(tab.selectView("bad_default")).isTrue();
            await(() -> tab.isViewBroken() && !tab.isViewLoading());
            assertThat(tab.isBroken()).isTrue();
            assertThat(tab.viewErrorMessage()).containsIgnoringCase("lookup");
            assertThat(tab.isDisplaySettingsEditable()).isFalse();
            SwingUtilities.invokeAndWait(() -> {
                assertThat(findButton(tab.component(), "Edit view…")).isNotNull();
                assertThat(findButton(tab.component(), "Close Tab")).isNotNull();
                assertThat(tab.addButton().isEnabled()).isFalse();
                assertThat(tab.selectedColumnInfo()).contains("Unavailable");
            });

            // Fixing the view definition and refreshing retries the materialization.
            ViewService.updateView(context.workspace(), new ViewDefinition(ref, "bad_default",
                    "SELECT id, v AS label FROM t ORDER BY id", ViewDefinition.MODE_SQL, null, true), null);
            SwingUtilities.invokeAndWait(tab::refreshViewsAfterMetadataChange);
            await(() -> tab.currentView() != null && tab.currentView().name().equals("bad_default")
                    && !tab.isViewLoading() && !tab.isViewBroken()
                    && tab.model().controller().isReady() && !tab.model().controller().isLoading()
                    && tab.model().getValueAt(0, 1) != null);
            assertThat(tab.meta().columns()).extracting(c -> c.name()).containsExactly("ID", "LABEL");
            assertThat(tab.model().getValueAt(0, 1)).isEqualTo("a");

            // Selecting the good view works; then table drop via SQL marks the active view broken.
            assertThat(tab.selectView("good")).isTrue();
            await(() -> tab.currentView() != null && tab.currentView().name().equals("good")
                    && !tab.isViewLoading() && !tab.isViewBroken()
                    && tab.model().controller().isReady() && !tab.model().controller().isLoading());
            context.workspace().withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("DROP TABLE t");
                }
                return null;
            });
            SwingUtilities.invokeAndWait(() -> tab.reloadAfterSql(null, null, context.displayFormats(),
                    context.workspace().listViews(ref), true, "Table T no longer exists"));
            assertThat(tab.isViewBroken()).isTrue();
            assertThat(tab.isBroken()).isTrue();
            SwingUtilities.invokeAndWait(() -> {
                assertThat(findButton(tab.component(), "Edit view…")).isNotNull();
                assertThat(findButton(tab.component(), "Close Tab")).isNotNull();
            });
            // Selecting Table while the base table is gone shows the base broken state with Close Tab.
            assertThat(tab.selectView("Table")).isTrue();
            await(() -> !tab.isViewLoading() && tab.isBroken() && tab.currentView() == null);
            SwingUtilities.invokeAndWait(() -> assertThat(findButton(tab.component(), "Close Tab")).isNotNull());
            SwingUtilities.invokeAndWait(tab::dispose);
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void viewDisplayMetadataReconcilesAfterSqlColumnChanges(@TempDir Path root) throws Exception {
        AppContext context = contextWithTables(root,
                "CREATE TABLE t(id INT PRIMARY KEY, name VARCHAR(20))",
                "INSERT INTO t VALUES (1, 'a')");
        try {
            TableRef ref = new TableRef("PUBLIC", "T");
            ViewService.createView(context.workspace(), new ViewDefinition(ref, "v",
                    "SELECT * FROM t ORDER BY id", ViewDefinition.MODE_SQL, null, false));
            context.workspace().updateViewColumnSettings(ref, "v", java.util.Map.of(
                    "ID", java.util.Map.of(FileSettings.KEY_LABEL, "IdLabel", FileSettings.KEY_ORDER, "0"),
                    "NAME", java.util.Map.of(FileSettings.KEY_LABEL, "NameLabel", FileSettings.KEY_ORDER, "1")));
            context.workspace().replaceStyleRules("VIEW", FileSettings.viewOwner(ref, "v"), List.of(
                    new StyleRule("VIEW", FileSettings.viewOwner(ref, "v"), 0, "NAME", "EQ", "a",
                            null, 5, null, null, null)));
            TableSource source = TableSource.load(context.workspace(), ref);
            List<ViewDefinition> views = context.workspace().listViews(ref);
            AtomicReference<TableTab> tabRef = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> tabRef.set(new TableTab(context, source,
                    context.workspace().displayFormats(), context.workspace().loadColumnLayout(ref, source.meta()),
                    views, "v")));
            TableTab tab = tabRef.get();
            await(() -> tab.currentView() != null && tab.currentView().name().equals("v")
                    && !tab.isViewLoading() && tab.model().controller().isReady()
                    && !tab.model().controller().isLoading()
                    && tab.model().getValueAt(0, 0) != null);
            assertThat(tab.meta().columns()).extracting(c -> c.name()).containsExactly("ID", "NAME");

            // SQL adds a column to the base table; SELECT * view output grows and metadata appends it.
            context.workspace().withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("ALTER TABLE t ADD COLUMN extra INT DEFAULT 5");
                }
                return null;
            });
            context.workspace().markDirty();
            context.workspace().bumpGeneration();
            TableSource reloaded = TableSource.load(context.workspace(), ref);
            List<ViewDefinition> refreshedViews = context.workspace().listViews(ref);
            SwingUtilities.invokeAndWait(() -> tab.reloadAfterSql(reloaded,
                    context.workspace().loadColumnLayout(ref, reloaded.meta()),
                    context.workspace().displayFormats(), refreshedViews, false, null));
            await(() -> tab.currentView() != null && tab.currentView().name().equals("v")
                    && !tab.isViewLoading() && !tab.isViewBroken()
                    && tab.model().controller().isReady() && !tab.model().controller().isLoading()
                    && tab.meta().columns().size() == 3);
            assertThat(tab.meta().columns()).extracting(c -> c.name()).containsExactly("ID", "NAME", "EXTRA");
            var layout = context.workspace().loadViewColumnLayout(ref, "v", tab.meta());
            assertThat(layout.display("ID").label()).isEqualTo("IdLabel");
            assertThat(layout.display("NAME").label()).isEqualTo("NameLabel");
            assertThat(layout.display("EXTRA").order()).isGreaterThan(layout.display("NAME").order());
            assertThat(context.workspace().ownStyleRules("VIEW", FileSettings.viewOwner(ref, "v"))).hasSize(1);
            SwingUtilities.invokeAndWait(() -> {
                assertThat(tab.displayLayout().display("ID").label()).isEqualTo("IdLabel");
                assertThat(tab.table().getColumnCount()).isEqualTo(3);
            });
            SwingUtilities.invokeAndWait(tab::dispose);
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void closedTabViewMetadataReconcilesOnNextOpen(@TempDir Path root) throws Exception {
        AppContext context = contextWithTables(root,
                "CREATE TABLE t(id INT PRIMARY KEY, name VARCHAR(20))",
                "INSERT INTO t VALUES (1, 'a')");
        try {
            TableRef ref = new TableRef("PUBLIC", "T");
            ViewService.createView(context.workspace(), new ViewDefinition(ref, "v",
                    "SELECT * FROM t ORDER BY id", ViewDefinition.MODE_SQL, null, false));
            context.workspace().updateViewColumnSettings(ref, "v", java.util.Map.of(
                    "ID", java.util.Map.of(FileSettings.KEY_LABEL, "IdLabel", FileSettings.KEY_ORDER, "0"),
                    "NAME", java.util.Map.of(FileSettings.KEY_LABEL, "NameLabel", FileSettings.KEY_ORDER, "1")));
            context.workspace().replaceStyleRules("VIEW", FileSettings.viewOwner(ref, "v"), List.of(
                    new StyleRule("VIEW", FileSettings.viewOwner(ref, "v"), 0, "NAME", "EQ", "a",
                            null, 5, null, null, null)));
            // Base table changes while no view tab is open: new EXTRA column, dropped NAME column.
            context.workspace().withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("ALTER TABLE t ADD COLUMN extra INT DEFAULT 7");
                    st.execute("ALTER TABLE t DROP COLUMN name");
                }
                return null;
            });
            context.workspace().markDirty();
            context.workspace().bumpGeneration();
            TableSource source = TableSource.load(context.workspace(), ref);
            List<ViewDefinition> views = context.workspace().listViews(ref);
            AtomicReference<TableTab> tabRef = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> tabRef.set(new TableTab(context, source,
                    context.workspace().displayFormats(), context.workspace().loadColumnLayout(ref, source.meta()),
                    views, "v")));
            TableTab tab = tabRef.get();
            await(() -> tab.currentView() != null && tab.currentView().name().equals("v")
                    && !tab.isViewLoading() && !tab.isViewBroken()
                    && tab.model().controller().isReady() && !tab.model().controller().isLoading()
                    && tab.meta().columns().size() == 2);
            assertThat(tab.meta().columns()).extracting(c -> c.name()).containsExactly("ID", "EXTRA");
            var layout = context.workspace().loadViewColumnLayout(ref, "v", tab.meta());
            assertThat(layout.display("ID").label()).isEqualTo("IdLabel");
            assertThat(layout.display("EXTRA").order()).isGreaterThan(layout.display("ID").order());
            String staleNameLabel = context.workspace().withConnection(connection -> FileSettings.getSetting(connection,
                    FileSettings.SCOPE_COLUMN, FileSettings.viewColumnOwner(ref, "v", "NAME"),
                    FileSettings.KEY_LABEL));
            assertThat(staleNameLabel).isNull();
            assertThat(context.workspace().ownStyleRules("VIEW", FileSettings.viewOwner(ref, "v"))).isEmpty();
            SwingUtilities.invokeAndWait(tab::dispose);
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void displayAndStyleValidationIsAtomicAndValidCombinedSavePersists(@TempDir Path root) throws Exception {
        AppContext context = contextWithTables(root,
                "CREATE TABLE d(id INT PRIMARY KEY, dt DATE)",
                "INSERT INTO d VALUES (1, DATE '2024-01-02')");
        try {
            TableRef ref = new TableRef("PUBLIC", "D");
            TableSource source = TableSource.load(context.workspace(), ref);
            AtomicReference<TableTab> tabRef = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> tabRef.set(new TableTab(context, source,
                    context.workspace().displayFormats(), context.workspace().loadColumnLayout(ref, source.meta()))));
            TableTab tab = tabRef.get();
            await(() -> tab.model().controller().isReady() && !tab.model().controller().isLoading());
            List<ColumnDisplay> initialDisplays = List.of(
                    new ColumnDisplay("ID", "ID", true, 0, 100, ColumnDisplay.Alignment.RIGHT, ""),
                    new ColumnDisplay("DT", "Day", true, 1, 120, ColumnDisplay.Alignment.LEFT, "dd.MM.uuuu"));
            assertThat(tab.saveDisplaySettings(initialDisplays)).isEmpty();
            List<StyleRule> oldPatternRule = List.of(new StyleRule("TABLE", FileSettings.tableOwner(ref), 0,
                    "DT", "EQ", "02.01.2024", null, null, 1, null, null));
            // New layout format makes the old literal invalid: nothing may be written.
            List<ColumnDisplay> changedDisplays = List.of(
                    new ColumnDisplay("ID", "Identifier", true, 0, 130, ColumnDisplay.Alignment.RIGHT, ""),
                    new ColumnDisplay("DT", "Day", true, 1, 120, ColumnDisplay.Alignment.LEFT, "uuuu/MM/dd"));
            List<String> errors = tab.saveDisplayAndStyleSettings(changedDisplays, oldPatternRule);
            assertThat(errors).anyMatch(e -> e.contains("DT"));
            var storedAfterFailure = context.workspace().loadColumnLayout(ref, tab.meta());
            assertThat(storedAfterFailure.display("ID").label()).isEqualTo("ID");
            assertThat(storedAfterFailure.display("ID").width()).isEqualTo(100);
            assertThat(storedAfterFailure.display("DT").formatOverride()).isEqualTo("dd.MM.uuuu");
            assertThat(tab.displayLayout().display("DT").formatOverride()).isEqualTo("dd.MM.uuuu");
            assertThat(context.workspace().ownStyleRules("TABLE", FileSettings.tableOwner(ref))).isEmpty();

            List<StyleRule> newPatternRule = List.of(new StyleRule("TABLE", FileSettings.tableOwner(ref), 0,
                    "DT", "EQ", "2024/01/02", null, null, 1, null, null));
            assertThat(tab.saveDisplayAndStyleSettings(changedDisplays, newPatternRule)).isEmpty();
            var storedAfterSuccess = context.workspace().loadColumnLayout(ref, tab.meta());
            assertThat(storedAfterSuccess.display("ID").label()).isEqualTo("Identifier");
            assertThat(storedAfterSuccess.display("DT").formatOverride()).isEqualTo("uuuu/MM/dd");
            assertThat(tab.styleRules()).hasSize(1);
            assertThat(context.workspace().ownStyleRules("TABLE", FileSettings.tableOwner(ref))).hasSize(1);
            SwingUtilities.invokeAndWait(tab::dispose);
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void cancelledViewLoadRecoversAndDoesNotStayStuck(@TempDir Path root) throws Exception {
        AppContext context = contextWithTables(root,
                "CREATE TABLE t(id INT PRIMARY KEY, v VARCHAR(20))",
                "INSERT INTO t VALUES (1, 'a')");
        try {
            TableRef ref = new TableRef("PUBLIC", "T");
            ViewService.createView(context.workspace(), new ViewDefinition(ref, "big",
                    "SELECT X AS id, 'v' || X AS v FROM SYSTEM_RANGE(1, 120000) ORDER BY X",
                    ViewDefinition.MODE_SQL, null, true));
            TableSource source = TableSource.load(context.workspace(), ref);
            List<ViewDefinition> views = context.workspace().listViews(ref);
            AtomicReference<TableTab> tabRef = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> tabRef.set(new TableTab(context, source,
                    context.workspace().displayFormats(), context.workspace().loadColumnLayout(ref, source.meta()),
                    views, null)));
            TableTab tab = tabRef.get();
            // Cancel in-flight view fetch and run the post-lifecycle refresh path.
            context.workspace().cancelFetches();
            SwingUtilities.invokeAndWait(() -> tab.onWorkspaceSaved(context.displayFormats(), null));
            await(() -> tab.currentView() != null && tab.currentView().name().equals("big")
                    && !tab.isViewLoading() && !tab.isViewBroken()
                    && tab.model().controller().isReady() && !tab.model().controller().isLoading()
                    && tab.model().getValueAt(0, 0) != null);
            assertThat(tab.model().getRowCount()).isEqualTo(120000);
            assertThat(tab.model().getValueAt(0, 0)).isEqualTo(1L);
            SwingUtilities.invokeAndWait(tab::dispose);
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    private static JButton findButton(Component component, String text) {
        if (component instanceof JButton button && text.equals(button.getText())) {
            return button;
        }
        if (component instanceof java.awt.Container container) {
            for (Component child : container.getComponents()) {
                JButton found = findButton(child, text);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static void await(Check check) throws Exception {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            AtomicReference<Boolean> ok = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> ok.set(check.ok()));
            if (Boolean.TRUE.equals(ok.get())) {
                return;
            }
            Thread.sleep(5);
        }
        throw new AssertionError("Timed out waiting for condition");
    }

    @FunctionalInterface
    private interface Check {
        boolean ok();
    }
}
