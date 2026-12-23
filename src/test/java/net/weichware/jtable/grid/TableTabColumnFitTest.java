package net.weichware.jtable.grid;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.TableDdl;
import net.weichware.jtable.model.TableRef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.SwingUtilities;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class TableTabColumnFitTest {

    @Test
    void fitColumnsSamplesFirstMiddleAndLastRowsAndPersistsWidths(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        AppContext context = AppContext.start(locator);
        try {
            String longText = "W".repeat(60);
            context.workspace().withConnection(c -> {
                TableDdl.createTable(c, new TableDdl.NewTableSpec("wide", List.of(
                        new TableDdl.NewColumn("id", TableDdl.NewColumnType.INTEGER, 0, 0, 0, false, true, true),
                        new TableDdl.NewColumn("first_col", TableDdl.NewColumnType.VARCHAR, 100, 0, 0, true, false, false),
                        new TableDdl.NewColumn("middle_col", TableDdl.NewColumnType.VARCHAR, 100, 0, 0, true, false, false),
                        new TableDdl.NewColumn("last_col", TableDdl.NewColumnType.VARCHAR, 100, 0, 0, true, false, false),
                        new TableDdl.NewColumn("short_col", TableDdl.NewColumnType.VARCHAR, 100, 0, 0, true, false, false))));
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO \"PUBLIC\".\"wide\"(\"first_col\", \"middle_col\", \"last_col\", \"short_col\")"
                                + " VALUES (?, ?, ?, ?)")) {
                    for (int i = 0; i < 5000; i++) {
                        ps.setString(1, i == 0 ? longText : "a");
                        ps.setString(2, i == 2500 ? longText : "b");
                        ps.setString(3, i == 4999 ? longText : "c");
                        ps.setString(4, "x");
                        ps.addBatch();
                        if (i % 1000 == 999) {
                            ps.executeBatch();
                        }
                    }
                    ps.executeBatch();
                }
                return null;
            });
            TableSource source = TableSource.load(context.workspace(), new TableRef("PUBLIC", "wide"));
            AtomicReference<TableTab> tabRef = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> tabRef.set(new TableTab(context, source, DisplayFormats.defaults())));
            TableTab tab = tabRef.get();
            await(() -> tab.model().controller().isReady() && !tab.model().controller().isLoading()
                    && tab.fitColumnsButton().isEnabled());

            SwingUtilities.invokeAndWait(() -> tab.fitColumnsButton().doClick());
            await(() -> tab.displayLayout().display("first_col").width() > 300
                    && tab.displayLayout().display("middle_col").width() > 300
                    && tab.displayLayout().display("last_col").width() > 300);

            ColumnDisplayLayout layout = tab.displayLayout();
            assertThat(layout.display("short_col").width())
                    .isLessThan(layout.display("first_col").width() - 100);
            assertThat(tab.displayLayout().display("short_col").width())
                    .isLessThan(layout.display("first_col").width());
            ColumnDisplayLayout stored = context.workspace().loadColumnLayout(tab.ref(), tab.meta());
            assertThat(stored.display("first_col").width()).isEqualTo(layout.display("first_col").width());
            assertThat(stored.display("middle_col").width()).isEqualTo(layout.display("middle_col").width());
            assertThat(stored.display("last_col").width()).isEqualTo(layout.display("last_col").width());
            assertThat(stored.display("short_col").width()).isEqualTo(layout.display("short_col").width());

            SwingUtilities.invokeAndWait(tab::dispose);
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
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
