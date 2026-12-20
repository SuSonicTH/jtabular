package net.weichware.jtable.grid;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.io.ExportFormat;
import net.weichware.jtable.io.ExportRequest;
import net.weichware.jtable.io.ExportService;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.query.SqlExecutionService;
import net.weichware.jtable.views.ViewDefinition;
import net.weichware.jtable.views.ViewService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.SwingUtilities;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TableTabM4Test {

    private static AppContext contextWithTable(Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        AppContext context = AppContext.start(locator);
        context.workspace().withConnection(c -> {
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TABLE t(id INT PRIMARY KEY, a VARCHAR(20), b INT)");
                st.execute("INSERT INTO t VALUES (1, 'c', 10)");
                st.execute("INSERT INTO t VALUES (2, 'a', 20)");
                st.execute("INSERT INTO t VALUES (3, 'b', 30)");
            }
            return null;
        });
        return context;
    }

    private static void await(java.util.function.BooleanSupplier condition) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("Condition not met in time");
    }

    @Test
    void baseTableExportSourceSupportsRawAndCurrentSortWithLayoutOrderAndHiddenColumns(@TempDir Path root)
            throws Exception {
        AppContext context = contextWithTable(root);
        try {
            TableRef ref = new TableRef("PUBLIC", "T");
            context.workspace().updateColumnSettings(ref, Map.of(
                    "B", Map.of("display.visible", "false", "display.order", "2"),
                    "A", Map.of("display.order", "0"),
                    "ID", Map.of("display.order", "1")));
            TableSource source = TableSource.load(context.workspace(), ref);
            AtomicReference<TableTab> holder = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> holder.set(new TableTab(context, source,
                    DisplayFormats.defaults(), context.workspace().loadColumnLayout(ref, source.meta()))));
            TableTab tab = holder.get();
            await(() -> tab.model().controller().isReady() && !tab.model().controller().isLoading());
            assertThat(tab.canExport()).isTrue();
            assertThat(tab.exportSource(false)).isNotNull();

            // Raw export uses default PK order and includes hidden columns in display order.
            Path raw = root.resolve("raw.csv");
            ExportService.export(context.workspace(), new ExportRequest(raw, ExportFormat.CSV,
                    tab.exportSource(false), true, StandardCharsets.UTF_8, ',', '"', "", false, "Export",
                    tab.displayLayout(), tab.formats()), null, () -> false);
            assertThat(Files.readString(raw)).isEqualTo("A,ID,B\nc,1,10\na,2,20\nb,3,30\n");

            // Click header cell for column A to apply descending sort; current source honors it.
            SwingUtilities.invokeAndWait(() -> {
                int viewCol = tab.table().getColumnModel().getColumnIndex("A");
                tab.table().moveColumn(viewCol, 0);
                var header = tab.table().getTableHeader();
                Rectangle rect = header.getHeaderRect(0);
                MouseEvent event = new MouseEvent(header, MouseEvent.MOUSE_CLICKED,
                        System.currentTimeMillis(), java.awt.event.InputEvent.BUTTON1_MASK,
                        rect.x + 10, Math.max(5, header.getHeight() / 2),
                        1, false, MouseEvent.BUTTON1);
                for (int click = 0; click < 2; click++) {
                    for (var listener : header.getMouseListeners()) {
                        listener.mouseClicked(event);
                    }
                }
            });
            await(() -> !tab.sortState().isEmpty() && tab.sortState().directionOf("A") == SortDirection.DESC);
            Path sorted = root.resolve("sorted.csv");
            ExportService.export(context.workspace(), new ExportRequest(sorted, ExportFormat.CSV,
                    tab.exportSource(true), true, StandardCharsets.UTF_8, ',', '"', "", false, "Export",
                    tab.displayLayout(), tab.formats()), null, () -> false);
            String sortedText = Files.readString(sorted);
            String[] lines = sortedText.split("\n");
            assertThat(lines).hasSize(4);
            assertThat(lines[1]).startsWith("c,1,10");
            assertThat(lines[2]).startsWith("b,3,30");
            assertThat(lines[3]).startsWith("a,2,20");

            tab.markBrokenAfterSql("table dropped");
            assertThat(tab.canExport()).isFalse();
            assertThatThrownBy(() -> tab.exportSource(true)).isInstanceOf(IllegalStateException.class);
            SwingUtilities.invokeAndWait(tab::dispose);
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void viewAndResultTabsExportMaterializedDataAndBrokenState(@TempDir Path root) throws Exception {
        AppContext context = contextWithTable(root);
        try {
            TableRef ref = new TableRef("PUBLIC", "T");
            ViewDefinition view = new ViewDefinition(ref, "v", "SELECT id, a FROM t WHERE id > 1 ORDER BY id DESC",
                    ViewDefinition.MODE_SQL, null, true);
            ViewService.createView(context.workspace(), view);
            TableSource source = TableSource.load(context.workspace(), ref);
            AtomicReference<TableTab> viewHolder = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> viewHolder.set(new TableTab(context, source,
                    DisplayFormats.defaults(), context.workspace().loadColumnLayout(ref, source.meta()),
                    context.workspace().listViews(ref), null)));
            TableTab viewTab = viewHolder.get();
            await(() -> viewTab.canExport() && viewTab.viewSource() != null
                    && !viewTab.isViewLoading());
            Path viewCsv = root.resolve("view.csv");
            ExportService.export(context.workspace(), new ExportRequest(viewCsv, ExportFormat.CSV,
                    viewTab.exportSource(true), true, StandardCharsets.UTF_8, ',', '"', "", false, "Export",
                    viewTab.displayLayout(), viewTab.formats()), null, () -> false);
            assertThat(Files.readString(viewCsv)).isEqualTo("ID,A\n3,b\n2,a\n");
            SwingUtilities.invokeAndWait(viewTab::dispose);

            SqlExecutionService.ExecutionResult exec = SqlExecutionService.execute(context.workspace(),
                    "SELECT id, a FROM t WHERE id >= 2 ORDER BY id", () -> false, null);
            ResultSource result = exec.results().get(0);
            try {
                AtomicReference<TableTab> resultHolder = new AtomicReference<>();
                SwingUtilities.invokeAndWait(() -> resultHolder.set(new TableTab(context, result,
                        DisplayFormats.defaults())));
                TableTab resultTab = resultHolder.get();
                assertThat(resultTab.isResultTab()).isTrue();
                await(() -> resultTab.model().controller().isReady() && !resultTab.model().controller().isLoading());
                assertThat(resultTab.canExport()).isTrue();
                Path resultCsv = root.resolve("result.csv");
                ExportService.export(context.workspace(), new ExportRequest(resultCsv, ExportFormat.CSV,
                        resultTab.exportSource(false), true, StandardCharsets.UTF_8, ',', '"', "", false,
                        "Export", resultTab.displayLayout(), resultTab.formats()), null, () -> false);
                assertThat(Files.readString(resultCsv)).isEqualTo("ID,A\n2,a\n3,b\n");
                SwingUtilities.invokeAndWait(resultTab::dispose);
            } finally {
                result.close();
            }
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }
}
