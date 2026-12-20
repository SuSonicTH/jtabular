package net.weichware.jtable.grid;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.TableDdl;
import net.weichware.jtable.model.TableRef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.SwingUtilities;
import java.nio.file.Path;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class TableTabTest {

    @Test
    void tableTabWiresToolbarAsyncAddEditDeleteAndDisposes(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        AppContext context = AppContext.start(locator);
        try {
            context.workspace().withConnection(c -> {
                TableDdl.createTable(c, new TableDdl.NewTableSpec("notes", List.of(
                        new TableDdl.NewColumn("id", TableDdl.NewColumnType.INTEGER, 0, 0, 0, false, true, true),
                        new TableDdl.NewColumn("v", TableDdl.NewColumnType.VARCHAR, 30, 0, 0, true, false, false))));
                try (Statement st = c.createStatement()) {
                    st.execute("INSERT INTO \"PUBLIC\".\"notes\"(\"v\") VALUES ('first')");
                }
                return null;
            });
            TableSource source = TableSource.load(context.workspace(), new TableRef("PUBLIC", "notes"));
            AtomicReference<TableTab> tabRef = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> {
                TableTab tab = new TableTab(context, source, DisplayFormats.defaults());
                tabRef.set(tab);
            });
            TableTab tab = tabRef.get();
            await(() -> tab.model().controller().isReady() && !tab.model().controller().isLoading()
                    && tab.addButton().isEnabled());
            assertThat(tab.model().getRowCount()).isEqualTo(1);
            assertThat(tab.addButton().isEnabled()).isTrue();
            Object initial = awaitValue(tab, 0, 1, "first");
            assertThat(initial).isEqualTo("first");
            SwingUtilities.invokeAndWait(() -> tab.table().changeSelection(0, 1, false, false));
            assertThat(tab.selectedColumnInfo()).contains("notes").contains("CHARACTER VARYING(30)");

            // Commit a cell edit through the model's cell committer (same path as JTable editingStopped).
            SwingUtilities.invokeAndWait(() -> tab.model().setValueAt("edited", 0, 1));
            Object edited = awaitValue(tab, 0, 1, "edited");
            assertThat(edited).isEqualTo("edited");
            await(() -> tab.pendingOperations() == 0 && tab.model().pendingCount() == 0);
            await(() -> tab.model().controller().isReady() && !tab.model().controller().isLoading());
            assertThat(context.workspace().isDirty()).isTrue();

            // Add Row uses DEFAULT VALUES when all columns have identity/default/nullable.
            SwingUtilities.invokeAndWait(() -> tab.addButton().doClick());
            await(() -> tab.model().controller().isReady() && !tab.model().controller().isLoading()
                    && tab.model().controller().serverRowCount() == 2 && tab.pendingOperations() == 0);
            assertThat(tab.model().getRowCount()).isEqualTo(2);

            // Delete the first selected row (no confirmation).
            awaitValue(tab, 0, 1, "edited");
            SwingUtilities.invokeAndWait(() -> {
                tab.table().setRowSelectionInterval(0, 0);
                tab.deleteButton().doClick();
            });
            await(() -> tab.model().controller().isReady() && !tab.model().controller().isLoading()
                    && tab.model().controller().serverRowCount() == 1 && tab.pendingOperations() == 0);
            assertThat(tab.model().getRowCount()).isEqualTo(1);

            // Cleanup tab cancels controller.
            SwingUtilities.invokeAndWait(tab::dispose);
            assertThat(tab.model().controller().isClosed()).isTrue();
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void deletingSelectionWithUnloadedRowsAbortsInsteadOfPartialDelete(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        AppContext context = AppContext.start(locator);
        try {
            context.workspace().withConnection(c -> {
                TableDdl.createTable(c, new TableDdl.NewTableSpec("big", List.of(
                        new TableDdl.NewColumn("id", TableDdl.NewColumnType.INTEGER, 0, 0, 0, false, true, true),
                        new TableDdl.NewColumn("v", TableDdl.NewColumnType.VARCHAR, 30, 0, 0, true, false, false))));
                try (var ps = c.prepareStatement("INSERT INTO \"PUBLIC\".\"big\"(\"v\") VALUES (?)")) {
                    for (int i = 0; i < 600; i++) {
                        ps.setString(1, "v" + i);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                return null;
            });
            TableSource source = TableSource.load(context.workspace(), new TableRef("PUBLIC", "big"));
            AtomicReference<TableTab> tabRef = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> tabRef.set(new TableTab(context, source, DisplayFormats.defaults())));
            TableTab tab = tabRef.get();
            await(() -> tab.model().controller().isReady() && !tab.model().controller().isLoading());
            assertThat(tab.model().getRowCount()).isEqualTo(600);

            // No chunk has been fetched yet: selection spans only unloaded rows.
            SwingUtilities.invokeAndWait(() -> {
                tab.table().setRowSelectionInterval(0, 599);
                assertThat(tab.deleteButton().isEnabled()).isTrue();
                tab.deleteButton().doClick();
            });
            Thread.sleep(150);
            assertThat(tab.pendingOperations()).isZero();
            assertThat(context.workspace().isDirty()).isFalse();
            assertThat(tab.model().controller().isReady()).isTrue();
            assertThat(tab.model().controller().serverRowCount()).isEqualTo(600);
            int finalCount = context.workspace().withConnection(c -> {
                try (var st = c.createStatement();
                     var rs = st.executeQuery("SELECT COUNT(*) FROM \"PUBLIC\".\"big\"")) {
                    rs.next();
                    return rs.getInt(1);
                }
            });
            assertThat(finalCount).isEqualTo(600);
            SwingUtilities.invokeAndWait(tab::dispose);
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void stoppingActiveCellEditorSynchronouslyMarksCoordinatorPending(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        AppContext context = AppContext.start(locator);
        try {
            context.workspace().withConnection(c -> {
                TableDdl.createTable(c, new TableDdl.NewTableSpec("notes", List.of(
                        new TableDdl.NewColumn("id", TableDdl.NewColumnType.INTEGER, 0, 0, 0, false, true, true),
                        new TableDdl.NewColumn("v", TableDdl.NewColumnType.VARCHAR, 30, 0, 0, true, false, false))));
                try (Statement st = c.createStatement()) {
                    st.execute("INSERT INTO \"PUBLIC\".\"notes\"(\"v\") VALUES ('first')");
                }
                return null;
            });
            TableSource source = TableSource.load(context.workspace(), new TableRef("PUBLIC", "notes"));
            AtomicReference<TableTab> tabRef = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> tabRef.set(new TableTab(context, source, DisplayFormats.defaults())));
            TableTab tab = tabRef.get();
            await(() -> tab.model().controller().isReady() && !tab.model().controller().isLoading());
            awaitValue(tab, 0, 1, "first");
            java.util.concurrent.atomic.AtomicBoolean pendingImmediately = new java.util.concurrent.atomic.AtomicBoolean();
            SwingUtilities.invokeAndWait(() -> {
                tab.table().changeSelection(0, 1, false, false);
                assertThat(tab.table().editCellAt(0, 1)).isTrue();
                javax.swing.JTextField editor = (javax.swing.JTextField) tab.table().getEditorComponent();
                editor.setText("typed");
                assertThat(tab.table().getCellEditor().stopCellEditing()).isTrue();
                pendingImmediately.set(tab.hasPendingEdits() && tab.coordinatorPendingCount() > 0);
            });
            assertThat(pendingImmediately).isTrue();
            await(() -> !tab.hasPendingEdits());
            await(() -> context.workspace().isDirty());
            awaitValue(tab, 0, 1, "typed");
            SwingUtilities.invokeAndWait(tab::dispose);
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    private static Object awaitValue(TableTab tab, int row, int col, Object expected) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        Object value = null;
        while (System.currentTimeMillis() < deadline) {
            AtomicReference<Object> ref = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> ref.set(tab.model().getValueAt(row, col)));
            value = ref.get();
            if (expected.equals(value)) {
                return value;
            }
            Thread.sleep(5);
        }
        throw new AssertionError("Timed out waiting for value " + expected + ", last=" + value);
    }

    private static void await(Check check) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            if (check.ok()) {
                return;
            }
            Thread.sleep(5);
        }
        throw new AssertionError("Timed out waiting for condition");
    }

    @FunctionalInterface
    private interface Check {
        boolean ok() throws Exception;
    }
}
