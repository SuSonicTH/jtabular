package net.weichware.jtable.grid;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.config.ColumnDisplay;
import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.DisplayDefaults;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.query.SqlExecutionService;
import net.weichware.jtable.views.ViewDefinition;
import net.weichware.jtable.views.ViewService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.table.TableCellRenderer;
import javax.swing.table.TableColumn;
import java.awt.Component;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TableTabM2Test {

    private static AppContext contextWithItems(Path root, String ddl, String inserts) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        AppContext context = AppContext.start(locator);
        context.workspace().withConnection(c -> {
            try (Statement st = c.createStatement()) {
                st.execute(ddl);
                if (inserts != null) {
                    for (String sql : inserts.split(";")) {
                        if (!sql.isBlank()) {
                            st.execute(sql);
                        }
                    }
                }
            }
            return null;
        });
        return context;
    }

    @Test
    void displaySettingsApplyValidateAndPersistResizeAndReorder(@TempDir Path root) throws Exception {
        AppContext context = contextWithItems(root,
                "CREATE TABLE items(id INT PRIMARY KEY, v VARCHAR(30), amount DECIMAL(10,2), d DATE)",
                "INSERT INTO items VALUES (1, 'alpha', 12.5, DATE '2024-01-02');"
                        + "INSERT INTO items VALUES (2, 'beta', 3, DATE '2024-02-03')");
        try {
            TableRef ref = new TableRef("PUBLIC", "ITEMS");
            TableSource source = TableSource.load(context.workspace(), ref);
            AtomicReference<TableTab> tabRef = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> tabRef.set(new TableTab(context, source,
                    DisplayFormats.defaults(), context.workspace().loadColumnLayout(ref, source.meta()))));
            TableTab tab = tabRef.get();
            await(() -> tab.model().controller().isReady() && !tab.model().controller().isLoading()
                    && tab.model().getValueAt(0, 0) != null);
            assertThat(tab.isDisplaySettingsEditable()).isTrue();

            // Invalid settings are rejected before touching metadata/dirty state.
            assertThat(context.workspace().isDirty()).isFalse();
            List<String> invalid = tab.saveDisplaySettings(List.of(
                    new ColumnDisplay("ID", "Identifier", true, 0, 5, ColumnDisplay.Alignment.CENTER, ""),
                    new ColumnDisplay("V", "Value", true, 1, 160, ColumnDisplay.Alignment.LEFT, ""),
                    new ColumnDisplay("AMOUNT", "Amount", true, 2, 160, ColumnDisplay.Alignment.RIGHT, "abc"),
                    new ColumnDisplay("D", "Date", true, 3, 160, ColumnDisplay.Alignment.LEFT, "dd.MM.uuuu")));
            assertThat(invalid).anyMatch(e -> e.contains("width"))
                    .anyMatch(e -> e.contains("pattern"));
            assertThat(context.workspace().isDirty()).isFalse();

            List<String> valid = tab.saveDisplaySettings(List.of(
                    new ColumnDisplay("ID", "Identifier", true, 3, 90, ColumnDisplay.Alignment.CENTER, ""),
                    new ColumnDisplay("V", "Value", true, 0, 170, ColumnDisplay.Alignment.LEFT, ""),
                    new ColumnDisplay("AMOUNT", "Amount", true, 1, 150, ColumnDisplay.Alignment.RIGHT, "#,##0.00"),
                    new ColumnDisplay("D", "Date", false, 2, 140, ColumnDisplay.Alignment.LEFT, "dd.MM.uuuu")));
            assertThat(valid).isEmpty();
            assertThat(context.workspace().isDirty()).isTrue();

            SwingUtilities.invokeAndWait(() -> {
                assertThat(tab.table().getColumnCount()).isEqualTo(3);
                assertThat(tab.table().getColumnModel().getColumn(0).getHeaderValue()).isEqualTo("Value");
                assertThat(tab.table().getColumnModel().getColumn(1).getHeaderValue()).isEqualTo("Amount");
                assertThat(tab.table().getColumnModel().getColumn(2).getHeaderValue()).isEqualTo("Identifier");
                assertThat(tab.table().getColumnModel().getColumn(0).getWidth()).isEqualTo(170);
                assertThat(tab.table().getColumnModel().getColumn(1).getWidth()).isEqualTo(150);
                assertThat(tab.table().convertColumnIndexToModel(2)).isEqualTo(0);
                // Grid renderer uses the column's effective format override.
                TableCellRenderer renderer = tab.table().getCellRenderer(0, 1);
                Component rendered = renderer.getTableCellRendererComponent(tab.table(), null, false, false, 0, 1);
                assertThat(((JLabel) rendered).getText()).isEqualTo("12.50");
                // Hidden/unselected properties describe effective display settings.
                tab.table().changeSelection(0, 0, false, false);
                assertThat(tab.selectedColumnInfo()).contains("Value").contains("Width: 170 px")
                        .contains("Order: 0").contains("Alignment: Left").contains("Format: default");
                tab.table().changeSelection(0, 1, false, false);
                assertThat(tab.selectedColumnInfo()).contains("Amount").contains("Alignment: Right")
                        .contains("Format: #,##0.00");
            });

            // Interactive resize queues a debounced metadata update and marks dirty.
            int valueViewCol = 0;
            SwingUtilities.invokeAndWait(() -> tab.table().getColumnModel().getColumn(valueViewCol).setWidth(222));
            tab.flushColumnPersistence();
            ColumnDisplayLayout afterResize = context.workspace().loadColumnLayout(ref, tab.meta());
            assertThat(afterResize.display("V").width()).isEqualTo(222);
            assertThat(afterResize.display("V").label()).isEqualTo("Value");

            // Interactive drag-reorder persists display.order for all columns.
            SwingUtilities.invokeAndWait(() -> tab.table().moveColumn(0, 2));
            tab.flushColumnPersistence();
            ColumnDisplayLayout afterMove = context.workspace().loadColumnLayout(ref, tab.meta());
            assertThat(afterMove.visibleDisplays()).extracting(ColumnDisplay::columnName)
                    .containsExactly("AMOUNT", "ID", "V");
            assertThat(afterMove.display("AMOUNT").order()).isLessThan(afterMove.display("V").order());
            assertThat(tab.selectedColumnInfo()).isNotNull();
            SwingUtilities.invokeAndWait(tab::dispose);
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void copySelectedCellsAsTsvEscapesEmbeddedTabsNewlinesAndQuotes(@TempDir Path root) throws Exception {
        AppContext context = contextWithItems(root,
                "CREATE TABLE copy_t(a VARCHAR(40), b VARCHAR(40))", null);
        try {
            context.workspace().withConnection(c -> {
                try (var ps = c.prepareStatement("INSERT INTO copy_t VALUES (?, ?)")) {
                    ps.setString(1, "plain");
                    ps.setString(2, "x\ty");
                    ps.executeUpdate();
                    ps.setString(1, "line1\nline2");
                    ps.setString(2, "quote\"q");
                    ps.executeUpdate();
                }
                return null;
            });
            TableSource source = TableSource.load(context.workspace(), new TableRef("PUBLIC", "COPY_T"));
            AtomicReference<TableTab> tabRef = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> tabRef.set(new TableTab(context, source, DisplayFormats.defaults())));
            TableTab tab = tabRef.get();
            await(() -> tab.model().controller().isReady() && !tab.model().controller().isLoading()
                    && tab.model().getValueAt(1, 1) != null);
            SwingUtilities.invokeAndWait(() -> {
                tab.table().setRowSelectionInterval(0, 1);
                tab.table().setColumnSelectionInterval(0, 1);
            });
            String tsv = tab.selectedCellsTsv();
            assertThat(tsv).isEqualTo("plain\t\"x\ty\"\n\"line1\nline2\"\t\"quote\"\"q\"");
            SwingUtilities.invokeAndWait(tab::dispose);
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void resultTabIsReadOnlyFilterableAndClosesSessionOnDispose(@TempDir Path root) throws Exception {
        AppContext context = contextWithItems(root,
                "CREATE TABLE rt(id INT PRIMARY KEY, name VARCHAR(20))",
                "INSERT INTO rt VALUES (1, 'alpha'); INSERT INTO rt VALUES (2, 'beta')");
        try {
            SqlExecutionService.ExecutionResult exec = SqlExecutionService.execute(context.workspace(),
                    "SELECT id, name FROM rt ORDER BY id", null, null);
            ResultSource resultSource = exec.results().get(0);
            AtomicReference<TableTab> tabRef = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> tabRef.set(new TableTab(context, resultSource,
                    context.workspace().displayFormats())));
            TableTab tab = tabRef.get();
            await(() -> tab.model().controller().isReady() && !tab.model().controller().isLoading()
                    && tab.model().getValueAt(0, 0) != null && tab.model().getValueAt(1, 1) != null);
            assertThat(tab.isResultTab()).isTrue();
            assertThat(tab.isDisplaySettingsEditable()).isFalse();
            assertThat(tab.addButton().isEnabled()).isFalse();
            assertThat(tab.deleteButton().isEnabled()).isFalse();
            assertThat(context.workspace().activeSessionCount()).isEqualTo(1);
            SwingUtilities.invokeAndWait(() -> {
                assertThat(tab.model().getRowCount()).isEqualTo(2);
                assertThat(tab.model().getValueAt(0, 0)).isEqualTo(1);
                assertThat(tab.model().getValueAt(1, 1)).isEqualTo("beta");
                assertThat(tab.model().isCellEditable(0, 0)).isFalse();
                tab.table().changeSelection(0, 0, false, false);
                assertThat(tab.selectedColumnInfo()).contains("Result:").contains("read-only");
                tab.table().setRowSelectionInterval(1, 1);
                tab.table().setColumnSelectionInterval(0, 1);
                assertThat(tab.selectedCellsTsv()).isEqualTo("2\tbeta");
            });
            SwingUtilities.invokeAndWait(tab::dispose);
            assertThat(resultSource.isClosed()).isTrue();
            assertThat(context.workspace().activeSessionCount()).isZero();
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void resultTabSavesCurrentSelectAsNamedReadOnlyView(@TempDir Path root) throws Exception {
        AppContext context = contextWithItems(root,
                "CREATE TABLE rt(id INT PRIMARY KEY, name VARCHAR(20))",
                "INSERT INTO rt VALUES (1, 'alpha'); INSERT INTO rt VALUES (2, 'beta')");
        try {
            String selectSql = "SELECT id, name AS label FROM rt WHERE id = 2 ORDER BY id";
            SqlExecutionService.ExecutionResult exec = SqlExecutionService.execute(context.workspace(),
                    selectSql, null, null);
            ResultSource resultSource = exec.results().get(0);
            try {
                assertThat(resultSource.sqlText()).isEqualTo(selectSql);
                AtomicReference<TableTab> tabRef = new AtomicReference<>();
                SwingUtilities.invokeAndWait(() -> tabRef.set(new TableTab(context, resultSource,
                        context.workspace().displayFormats())));
                TableTab tab = tabRef.get();
                await(() -> tab.model().controller().isReady() && !tab.model().controller().isLoading());
                SwingUtilities.invokeAndWait(() -> {
                    assertThat(tab.saveAsViewButton().isVisible()).isTrue();
                    assertThat(tab.saveAsViewButton().isEnabled()).isTrue();
                    assertThat(tab.viewsButton().isVisible()).isFalse();
                });

                TableRef base = new TableRef("PUBLIC", "RT");
                ViewService.SaveResult saved = tab.saveResultAsView(base, "  Beta only  ");
                assertThat(saved.view().table()).isEqualTo(base);
                assertThat(saved.view().name()).isEqualTo("Beta only");
                assertThat(saved.view().sqlText()).isEqualTo(selectSql);
                assertThat(saved.view().sourceMode()).isEqualTo(ViewDefinition.MODE_SQL);
                assertThat(saved.view().isDefault()).isFalse();
                assertThat(context.workspace().findView(base, "Beta only")).isEqualTo(saved.view());
                assertThat(context.workspace().isDirty()).isTrue();
                assertThatThrownBy(() -> tab.saveResultAsView(base, "Beta only"))
                        .isInstanceOf(ViewService.ViewException.class)
                        .hasMessageContaining("already exists");
                assertThatThrownBy(() -> tab.saveResultAsView(base, " "))
                        .isInstanceOf(ViewService.ViewException.class)
                        .hasMessageContaining("required");

                SwingUtilities.invokeAndWait(tab::dispose);
                assertThat(resultSource.isClosed()).isTrue();
            } finally {
                resultSource.close();
            }

            TableSource baseSource = TableSource.load(context.workspace(), new TableRef("PUBLIC", "RT"));
            AtomicReference<TableTab> baseTabRef = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> baseTabRef.set(new TableTab(context, baseSource,
                    DisplayFormats.defaults(), context.workspace().loadColumnLayout(baseSource.ref(),
                    baseSource.meta()))));
            TableTab baseTab = baseTabRef.get();
            await(() -> baseTab.model().controller().isReady() && !baseTab.model().controller().isLoading());
            SwingUtilities.invokeAndWait(() -> {
                assertThat(baseTab.saveAsViewButton().isVisible()).isFalse();
                assertThat(baseTab.viewNames()).contains("Beta only");
                baseTab.dispose();
            });
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void reloadAfterSqlPreservesCompatibleFiltersOrMarksBrokenWhenTableDropped(@TempDir Path root) throws Exception {
        AppContext context = contextWithItems(root,
                "CREATE TABLE reload_t(id INT PRIMARY KEY, v VARCHAR(20))",
                "INSERT INTO reload_t VALUES (1, 'a'); INSERT INTO reload_t VALUES (2, 'b')");
        try {
            TableRef ref = new TableRef("PUBLIC", "RELOAD_T");
            TableSource source = TableSource.load(context.workspace(), ref);
            AtomicReference<TableTab> tabRef = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> tabRef.set(new TableTab(context, source,
                    DisplayFormats.defaults(), context.workspace().loadColumnLayout(ref, source.meta()))));
            TableTab tab = tabRef.get();
            await(() -> tab.model().controller().isReady() && !tab.model().controller().isLoading());

            // SQL changes schema/data: reload after SQL with a new source/layout.
            context.workspace().withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("ALTER TABLE reload_t ADD COLUMN extra INT DEFAULT 7");
                    st.execute("INSERT INTO reload_t(id, v) VALUES (3, 'c')");
                }
                return null;
            });
            context.workspace().markDirty();
            TableSource reloaded = TableSource.load(context.workspace(), ref);
            SwingUtilities.invokeAndWait(() -> tab.reloadAfterSql(reloaded,
                    context.workspace().loadColumnLayout(ref, reloaded.meta()),
                    context.workspace().displayFormats()));
            await(() -> tab.model().controller().isReady() && !tab.model().controller().isLoading()
                    && tab.model().getRowCount() == 3);
            SwingUtilities.invokeAndWait(() -> {
                assertThat(tab.table().getColumnCount()).isEqualTo(3);
                assertThat(tab.meta().column("EXTRA")).isNotNull();
            });

            // Dropping the table marks the tab broken instead of crashing.
            context.workspace().withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("DROP TABLE reload_t");
                }
                return null;
            });
            SwingUtilities.invokeAndWait(() -> {
                tab.markBrokenAfterSql("Table RELOAD_T was dropped");
                assertThat(tab.isBroken()).isTrue();
                assertThat(tab.selectedColumnInfo()).contains("Unavailable").contains("dropped");
                assertThat(tab.addButton().isEnabled()).isFalse();
                assertThat(tab.isDisplaySettingsEditable()).isFalse();
                javax.swing.JButton close = findButton(tab.component(), "Close Tab");
                assertThat(close).isNotNull();
                assertThat(close.isEnabled()).isTrue();
                assertThat(tab.table().getTableHeader().getResizingAllowed()).isFalse();
                assertThat(tab.table().getTableHeader().getReorderingAllowed()).isFalse();
            });

            // Recreating the table reloads the broken tab and re-enables header interaction.
            context.workspace().withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE reload_t(id INT PRIMARY KEY, v VARCHAR(20))");
                    st.execute("INSERT INTO reload_t VALUES (1, 'recreated')");
                }
                return null;
            });
            TableSource recreated = TableSource.load(context.workspace(), ref);
            SwingUtilities.invokeAndWait(() -> {
                tab.reloadAfterSql(recreated, context.workspace().loadColumnLayout(ref, recreated.meta()),
                        context.workspace().displayFormats());
                assertThat(tab.isBroken()).isFalse();
                assertThat(tab.table().getTableHeader().getResizingAllowed()).isTrue();
                assertThat(tab.table().getTableHeader().getReorderingAllowed()).isTrue();
            });
            await(() -> tab.model().controller().isReady() && !tab.model().controller().isLoading()
                    && tab.model().getRowCount() == 1);
            SwingUtilities.invokeAndWait(tab::dispose);
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void pendingColumnResizeMarksDirtyImmediatelyFlushesBeforeReloadAndClampsWidth(@TempDir Path root) throws Exception {
        AppContext context = contextWithItems(root,
                "CREATE TABLE dims(id INT PRIMARY KEY, v VARCHAR(20))",
                "INSERT INTO dims VALUES (1, 'x')");
        try {
            TableRef ref = new TableRef("PUBLIC", "DIMS");
            TableSource source = TableSource.load(context.workspace(), ref);
            AtomicReference<TableTab> tabRef = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> tabRef.set(new TableTab(context, source,
                    DisplayFormats.defaults(), context.workspace().loadColumnLayout(ref, source.meta()))));
            TableTab tab = tabRef.get();
            await(() -> tab.model().controller().isReady() && !tab.model().controller().isLoading());
            assertThat(context.workspace().isDirty()).isFalse();
            SwingUtilities.invokeAndWait(() -> tab.table().getColumnModel().getColumn(0).setWidth(205));
            assertThat(context.workspace().isDirty()).isTrue();
            assertThat(tab.hasPendingColumnSettings()).isTrue();

            // onWorkspaceSaved flushes pending resize metadata before reloading from the DB.
            SwingUtilities.invokeAndWait(() -> tab.onWorkspaceSaved(DisplayFormats.defaults(), null));
            assertThat(tab.hasPendingColumnSettings()).isFalse();
            assertThat(context.workspace().loadColumnLayout(ref, tab.meta()).display("ID").width())
                    .isEqualTo(205);
            assertThat(tab.displayLayout().display("ID").width()).isEqualTo(205);

            // reloadAfterSql flushes pending settings and re-reads the layout instead of using
            // the stale layout captured before the flush.
            ColumnDisplayLayout staleLayout = context.workspace().loadColumnLayout(ref, tab.meta());
            SwingUtilities.invokeAndWait(() -> tab.table().getColumnModel().getColumn(0).setWidth(230));
            TableSource refreshedSource = TableSource.load(context.workspace(), ref);
            SwingUtilities.invokeAndWait(() -> tab.reloadAfterSql(refreshedSource, staleLayout,
                    DisplayFormats.defaults()));
            assertThat(tab.displayLayout().display("ID").width()).isEqualTo(230);
            assertThat(context.workspace().loadColumnLayout(ref, tab.meta()).display("ID").width())
                    .isEqualTo(230);

            // Dragging beyond the configured maximum clamps before queueing/persisting.
            SwingUtilities.invokeAndWait(() -> tab.table().getColumnModel().getColumn(0).setWidth(9000));
            assertThat(tab.flushColumnPersistence()).isTrue();
            int persisted = context.workspace().loadColumnLayout(ref, tab.meta()).display("ID").width();
            assertThat(persisted).isBetween(ColumnDisplay.MIN_WIDTH, ColumnDisplay.MAX_WIDTH);
            assertThat(tab.displayLayout().display("ID").width()).isEqualTo(persisted);
            SwingUtilities.invokeAndWait(tab::dispose);
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void resultTabUsesSnapshotDefaultsAndRefreshesWhenFormatsChange(@TempDir Path root) throws Exception {
        AppContext context = contextWithItems(root,
                "CREATE TABLE rt(id INT PRIMARY KEY, v VARCHAR(20))",
                "INSERT INTO rt VALUES (1, 'x')");
        try {
            SqlExecutionService.ExecutionResult exec = SqlExecutionService.execute(context.workspace(),
                    "SELECT id, v FROM rt", null, null);
            ResultSource resultSource = exec.results().get(0);
            DisplayFormats formats = new DisplayFormats(Map.of(
                    DisplayDefaults.KEY_DEFAULT_WIDTH, "215",
                    DisplayDefaults.KEY_DEFAULT_ALIGNMENT, "CENTER"), Locale.US);
            AtomicReference<TableTab> tabRef = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> tabRef.set(new TableTab(context, resultSource, formats)));
            TableTab tab = tabRef.get();
            await(() -> tab.model().controller().isReady() && !tab.model().controller().isLoading()
                    && tab.model().getValueAt(0, 0) != null);
            SwingUtilities.invokeAndWait(() -> {
                assertThat(tab.table().getColumnModel().getColumn(0).getWidth()).isEqualTo(215);
                tab.table().changeSelection(0, 0, false, false);
                assertThat(tab.selectedColumnInfo()).contains("Width: 215 px").contains("Alignment: Center");
                DisplayFormats changed = new DisplayFormats(Map.of(
                        DisplayDefaults.KEY_DEFAULT_WIDTH, "190",
                        DisplayDefaults.KEY_DEFAULT_ALIGNMENT, "LEFT"), Locale.US);
                tab.onWorkspaceSaved(changed, null);
                assertThat(tab.table().getColumnModel().getColumn(0).getWidth()).isEqualTo(190);
                tab.table().changeSelection(0, 0, false, false);
                assertThat(tab.selectedColumnInfo()).contains("Width: 190 px").contains("Alignment: Left");
            });
            SwingUtilities.invokeAndWait(tab::dispose);
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void copyingUnloadedRowsIsRefusedInsteadOfSubstitutingBlankNullDisplays(@TempDir Path root) throws Exception {
        AppContext context = contextWithItems(root,
                "CREATE TABLE big_t(id INT PRIMARY KEY, v VARCHAR(20))", null);
        try {
            context.workspace().withConnection(c -> {
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO big_t VALUES (?, ?)")) {
                    for (int i = 0; i < 600; i++) {
                        ps.setInt(1, i);
                        ps.setString(2, "v" + i);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                return null;
            });
            TableSource source = TableSource.load(context.workspace(), new TableRef("PUBLIC", "BIG_T"));
            AtomicReference<TableTab> tabRef = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> tabRef.set(new TableTab(context, source, DisplayFormats.defaults())));
            TableTab tab = tabRef.get();
            await(() -> tab.model().controller().isReady() && !tab.model().controller().isLoading());
            SwingUtilities.invokeAndWait(() -> {
                tab.table().setRowSelectionInterval(0, 599);
                assertThatThrownBy(tab::selectedCellsTsv)
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("not loaded");
                tab.copySelectedCells();
            });
            // Once the selected row's chunk loads, copying that row works normally.
            await(() -> {
                tab.model().getValueAt(0, 0);
                return tab.model().isRowLoaded(0);
            });
            SwingUtilities.invokeAndWait(() -> {
                tab.table().setRowSelectionInterval(0, 0);
                tab.table().setColumnSelectionInterval(0, 1);
                assertThat(tab.selectedCellsTsv()).isEqualTo("0\tv0");
            });
            SwingUtilities.invokeAndWait(tab::dispose);
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    private static javax.swing.JButton findButton(java.awt.Component component, String text) {
        if (component instanceof javax.swing.JButton button && text.equals(button.getText())) {
            return button;
        }
        if (component instanceof java.awt.Container container) {
            for (java.awt.Component child : container.getComponents()) {
                javax.swing.JButton found = findButton(child, text);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static void await(Check check) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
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
