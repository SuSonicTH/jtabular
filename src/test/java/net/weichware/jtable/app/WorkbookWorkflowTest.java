package net.weichware.jtable.app;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ColumnDisplay;
import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.grid.ColumnFilter;
import net.weichware.jtable.grid.FilterSet;
import net.weichware.jtable.grid.ResultSource;
import net.weichware.jtable.io.ExportCancelledException;
import net.weichware.jtable.io.ExportService;
import net.weichware.jtable.io.ExportSource;
import net.weichware.jtable.io.WorkbookExportRequest;
import net.weichware.jtable.io.WorkbookSheet;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.pivot.PivotDefinition;
import net.weichware.jtable.pivot.PivotExportService;
import net.weichware.jtable.pivot.PivotService;
import net.weichware.jtable.pivot.PivotSpec;
import net.weichware.jtable.pivot.PivotTab;
import net.weichware.jtable.pivot.ResolvedSource;
import net.weichware.jtable.query.SqlExecutionService;
import net.weichware.jtable.storage.FileSettings;
import net.weichware.jtable.storage.Workspace;
import net.weichware.jtable.views.ViewDefinition;
import net.weichware.jtable.views.ViewService;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.swing.SwingUtilities;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkbookWorkflowTest {

    private static Workspace workspace(ConfigLocator locator, SettingsStore store) throws Exception {
        store.initialize();
        Workspace ws = Workspace.createInMemory(locator, store);
        ws.withConnection(c -> {
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TABLE sales(id INT PRIMARY KEY, region VARCHAR(20), product VARCHAR(20), qty INT)");
                st.execute("INSERT INTO sales VALUES (1, 'East', 'Books', 2)");
                st.execute("INSERT INTO sales VALUES (2, 'East', 'Toys', 1)");
                st.execute("INSERT INTO sales VALUES (3, 'West', 'Books', 4)");
            }
            return null;
        });
        ViewService.createView(ws, new ViewDefinition(new TableRef("PUBLIC", "SALES"), "V_EAST",
                "SELECT id, region, qty FROM sales WHERE region = 'East'", ViewDefinition.MODE_SQL, null, false));
        PivotSpec spec = new PivotSpec(PivotSpec.CURRENT_VERSION, PivotSpec.Layout.TABULAR,
                List.of(new PivotSpec.AxisField("REGION", false, null)),
                List.of(new PivotSpec.AxisField("PRODUCT", false, null)),
                List.of(new PivotSpec.Value("sum", "Sum", PivotSpec.Aggregation.SUM, "QTY", "", null,
                        PivotSpec.DisplayMode.VALUE, "", "")),
                List.of(), Map.of());
        PivotService.create(ws, new PivotDefinition(new TableRef("PUBLIC", "SALES"), "P1", null, spec),
                List.of());
        ws.updatePivotColumnSettingsAndStyleRules(new TableRef("PUBLIC", "SALES"), "P1",
                Map.of("row|REGION", Map.of(FileSettings.KEY_LABEL, "Area")), List.of());
        return ws;
    }

    private static ExportSource filteredSalesSource(Workspace ws) {
        TableMeta meta = ws.loadTable(new TableRef("PUBLIC", "SALES"));
        FilterSet filters = FilterSet.empty().with("ID", ColumnFilter.active(
                Map.of(ColumnFilter.keyOf(1), 1), false));
        return ExportSource.baseTable(ws, meta, filters, List.of());
    }

    private static WorkbookExportEntry openTableEntry(Workspace ws) {
        TableRef table = new TableRef("PUBLIC", "SALES");
        TableMeta meta = ws.loadTable(table);
        ColumnDisplayLayout layout = new ColumnDisplayLayout(meta, List.of(
                new ColumnDisplay("QTY", "QTY", true, 0, 80, ColumnDisplay.Alignment.RIGHT, ""),
                new ColumnDisplay("ID", "ID", true, 1, 80, ColumnDisplay.Alignment.RIGHT, ""),
                new ColumnDisplay("REGION", "REGION", true, 2, 100, ColumnDisplay.Alignment.LEFT, ""),
                new ColumnDisplay("PRODUCT", "PRODUCT", true, 3, 100, ColumnDisplay.Alignment.LEFT, "")));
        WorkbookSheet captured = new WorkbookSheet("Sales", filteredSalesSource(ws), layout,
                DisplayFormats.defaults());
        return new WorkbookExportEntry(WorkbookExportCatalog.tableKey(table),
                WorkbookExportEntry.Kind.TABLE, "SALES", "Open tab — filtered", "Sales", table,
                null, null, captured);
    }

    private static long dataRowCount(Path xlsx, String sheetName) throws Exception {
        try (XSSFWorkbook workbook = new XSSFWorkbook(Files.newInputStream(xlsx))) {
            Sheet sheet = workbook.getSheet(sheetName);
            assertThat(sheet).as("sheet %s in %s", sheetName, xlsx).isNotNull();
            return sheet.getLastRowNum();
        }
    }

    private static String header(Path xlsx, String sheetName) throws Exception {
        try (XSSFWorkbook workbook = new XSSFWorkbook(Files.newInputStream(xlsx))) {
            Sheet sheet = workbook.getSheet(sheetName);
            assertThat(sheet).as("sheet %s in %s", sheetName, xlsx).isNotNull();
            Row row = sheet.getRow(0);
            List<String> values = new ArrayList<>();
            for (int i = 0; i < row.getLastCellNum(); i++) {
                Cell cell = row.getCell(i);
                values.add(cell == null ? "" : cell.getStringCellValue());
            }
            return String.join(",", values);
        }
    }

    @Test
    void catalogUnifiesOpenAndSavedSourcesAndValidatesSelection(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            TableRef table = new TableRef("PUBLIC", "SALES");
            String viewSql = "SELECT id, region, qty FROM sales WHERE region = 'East' AND id <= 1";
            SqlExecutionService.ExecutionResult exec = SqlExecutionService.execute(ws, viewSql,
                    () -> false, null);
            ResultSource viewResult = exec.results().get(0);
            ResultSource resultTabSource = SqlExecutionService.execute(ws,
                    "SELECT id, qty FROM sales WHERE id = 3", () -> false, null).results().get(0);
            try {
                WorkbookSheet viewCaptured = new WorkbookSheet("V East",
                        ExportSource.materialized(viewResult, FilterSet.empty(), List.of()),
                        ColumnDisplayLayout.defaults(viewResult.meta(), DisplayFormats.defaults()),
                        DisplayFormats.defaults());
                WorkbookExportEntry openView = new WorkbookExportEntry(
                        WorkbookExportCatalog.viewKey(table, "V_EAST"), WorkbookExportEntry.Kind.VIEW,
                        "SALES / V_EAST", "Open tab — filtered", "V East", table, "V_EAST", null,
                        viewCaptured);
                WorkbookExportEntry openPivot = new WorkbookExportEntry(
                        WorkbookExportCatalog.pivotKey(table, "P1"), WorkbookExportEntry.Kind.PIVOT,
                        "Pivot: P1 on SALES", "Open tab", "P1", table, null, "P1", null);
                WorkbookExportEntry openResult = new WorkbookExportEntry("result:1",
                        WorkbookExportEntry.Kind.RESULT, "Result: result", "Open tab", "result",
                        new TableRef("RESULT", "result"), null, null,
                        new WorkbookSheet("result", ExportSource.materialized(resultTabSource,
                                FilterSet.empty(), List.of()),
                                ColumnDisplayLayout.defaults(resultTabSource.meta(),
                                        DisplayFormats.defaults()), DisplayFormats.defaults()));
                WorkbookExportEntry unsavedPivot = new WorkbookExportEntry("pivot-open:1",
                        WorkbookExportEntry.Kind.PIVOT, "Pivot: new pivot on SALES", "Open tab",
                        "SALES Pivot", table, null, null,
                        new WorkbookSheet("SALES Pivot", filteredSalesSource(ws),
                                ColumnDisplayLayout.defaults(ws.loadTable(table),
                                        DisplayFormats.defaults()), DisplayFormats.defaults()));

                List<WorkbookExportEntry> entries = WorkbookExportCatalog.build(ws,
                        List.of(openView, openPivot, openResult, unsavedPivot));
                assertThat(entries).filteredOn(e -> e.kind() == WorkbookExportEntry.Kind.TABLE)
                        .hasSize(1).singleElement()
                        .satisfies(e -> assertThat(e.status()).isEqualTo("Table"));
                assertThat(entries).filteredOn(e -> e.kind() == WorkbookExportEntry.Kind.VIEW)
                        .hasSize(1).singleElement()
                        .satisfies(e -> {
                            assertThat(e.status()).isEqualTo("Open tab — filtered");
                            assertThat(e.openTab()).isTrue();
                        });
                assertThat(entries).filteredOn(e -> e.kind() == WorkbookExportEntry.Kind.PIVOT
                                && e.pivotName() != null)
                        .hasSize(1).singleElement()
                        .satisfies(e -> assertThat(e.status()).isEqualTo("Open tab"));
                assertThat(entries).filteredOn(e -> e.kind() == WorkbookExportEntry.Kind.RESULT)
                        .hasSize(1);
                assertThat(entries).filteredOn(e -> e.kind() == WorkbookExportEntry.Kind.PIVOT
                                && e.pivotName() == null && e.openTab())
                        .hasSize(1);
                assertThat(entries).extracting(WorkbookExportEntry::suggestedSheetName)
                        .doesNotHaveDuplicates();
            } finally {
                viewResult.close();
                resultTabSource.close();
            }

            assertThat(WorkbookExportCatalog.validateSelection(new boolean[0], List.of()))
                    .contains("at least one");
            assertThat(WorkbookExportCatalog.validateSelection(new boolean[]{false, false},
                    List.of("A", "B"))).contains("at least one");
            assertThat(WorkbookExportCatalog.validateSelection(new boolean[]{true, false},
                    List.of(" ", "B"))).contains("required");
            assertThat(WorkbookExportCatalog.validateSelection(new boolean[]{true, true},
                    List.of("Data", "data"))).contains("unique");
            assertThat(WorkbookExportCatalog.validateSelection(new boolean[]{true, true},
                    List.of("Data", "Other"))).isNull();
        }
    }

    @Test
    void resolverUsesOpenCapturedStateAndResolvesUnopenedDefaults(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            TableRef table = new TableRef("PUBLIC", "SALES");
            List<WorkbookExportEntry> defaults = WorkbookExportCatalog.build(ws, List.of());
            WorkbookExportEntry tableEntry = defaults.stream()
                    .filter(e -> e.id().equals(WorkbookExportCatalog.tableKey(table))).findFirst().orElseThrow();
            WorkbookSheet tableSheet = WorkbookExportResolver.resolve(ws, tableEntry, "All Sales", () -> false);
            Path tableFile = root.resolve("table.xlsx");
            ExportService.exportWorkbook(ws, new WorkbookExportRequest(tableFile, List.of(tableSheet),
                    true, false), null, () -> false);
            assertThat(dataRowCount(tableFile, "All Sales")).isEqualTo(3);

            WorkbookExportEntry openTable = openTableEntry(ws);
            WorkbookSheet openSheet = WorkbookExportResolver.resolve(ws, openTable, "Filtered", () -> false);
            Path openFile = root.resolve("open.xlsx");
            ExportService.exportWorkbook(ws, new WorkbookExportRequest(openFile, List.of(openSheet),
                    true, false), null, () -> false);
            assertThat(dataRowCount(openFile, "Filtered")).isEqualTo(1);
            assertThat(header(openFile, "Filtered")).startsWith("QTY,ID,REGION,PRODUCT");

            WorkbookExportEntry viewEntry = defaults.stream()
                    .filter(e -> e.id().equals(WorkbookExportCatalog.viewKey(table, "V_EAST")))
                    .findFirst().orElseThrow();
            ws.updateViewColumnSettings(table, "V_EAST", Map.of(
                    "QTY", Map.of(FileSettings.KEY_ORDER, "0"),
                    "ID", Map.of(FileSettings.KEY_ORDER, "1"),
                    "REGION", Map.of(FileSettings.KEY_ORDER, "2")));
            WorkbookSheet viewSheet = WorkbookExportResolver.resolve(ws, viewEntry, "East", () -> false);
            assertThat(ws.activeSessionCount()).isEqualTo(1);
            Path viewFile = root.resolve("view.xlsx");
            ExportService.exportWorkbook(ws, new WorkbookExportRequest(viewFile, List.of(viewSheet),
                    true, false), null, () -> false);
            assertThat(ws.activeSessionCount()).isZero();
            assertThat(dataRowCount(viewFile, "East")).isEqualTo(2);
            assertThat(header(viewFile, "East")).startsWith("QTY,ID,REGION");

            WorkbookExportEntry pivotEntry = defaults.stream()
                    .filter(e -> e.id().equals(WorkbookExportCatalog.pivotKey(table, "P1")))
                    .findFirst().orElseThrow();
            WorkbookSheet pivotSheet = WorkbookExportResolver.resolve(ws, pivotEntry, "P1 Export", () -> false);
            Path pivotFile = root.resolve("pivot.xlsx");
            ExportService.exportWorkbook(ws, new WorkbookExportRequest(pivotFile, List.of(pivotSheet),
                    true, false), null, () -> false);
            assertThat(header(pivotFile, "P1 Export")).startsWith("Area");
            assertThat(dataRowCount(pivotFile, "P1 Export")).isGreaterThan(0);

            ResultSource resultSource = SqlExecutionService.execute(ws,
                    "SELECT id, qty FROM sales WHERE id <= 2 ORDER BY id", () -> false, null)
                    .results().get(0);
            try {
                WorkbookSheet resultSheet = new WorkbookSheet("Result",
                        ExportSource.materialized(resultSource, FilterSet.empty(), List.of()),
                        ColumnDisplayLayout.defaults(resultSource.meta(), DisplayFormats.defaults()),
                        DisplayFormats.defaults());
                Path resultFile = root.resolve("result.xlsx");
                ExportService.exportWorkbook(ws, new WorkbookExportRequest(resultFile,
                        List.of(resultSheet), true, false), null, () -> false);
                assertThat(resultSource.isClosed()).isFalse();
                assertThat(dataRowCount(resultFile, "Result")).isEqualTo(2);
            } finally {
                resultSource.close();
            }
            assertThat(ws.activeSessionCount()).isZero();
        }
    }

    @Test
    void openViewAndOpenPivotCapturedStateExportsOverrideUnopenedDefaults(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            TableRef table = new TableRef("PUBLIC", "SALES");
            ResultSource openViewResult = SqlExecutionService.execute(ws,
                    "SELECT id, region, qty FROM sales WHERE id = 1", () -> false, null)
                    .results().get(0);
            try {
                TableMeta viewMeta = openViewResult.meta();
                ColumnDisplayLayout viewLayout = new ColumnDisplayLayout(viewMeta, List.of(
                        new ColumnDisplay("REGION", "REGION", true, 0, 100, ColumnDisplay.Alignment.LEFT, ""),
                        new ColumnDisplay("QTY", "QTY", true, 1, 80, ColumnDisplay.Alignment.RIGHT, ""),
                        new ColumnDisplay("ID", "ID", true, 2, 80, ColumnDisplay.Alignment.RIGHT, "")));
                WorkbookSheet viewCaptured = new WorkbookSheet("Open V",
                        ExportSource.materialized(openViewResult, FilterSet.empty(), List.of()),
                        viewLayout, DisplayFormats.defaults());
                WorkbookExportEntry openView = new WorkbookExportEntry(
                        WorkbookExportCatalog.viewKey(table, "V_EAST"), WorkbookExportEntry.Kind.VIEW,
                        "SALES / V_EAST", "Open tab — filtered", "Open V", table, "V_EAST", null,
                        viewCaptured);
                WorkbookSheet resolvedView = WorkbookExportResolver.resolve(ws, openView, "Open V",
                        () -> false);
                Path viewFile = root.resolve("open-view.xlsx");
                ExportService.exportWorkbook(ws, new WorkbookExportRequest(viewFile,
                        List.of(resolvedView), true, false), null, () -> false);
                assertThat(header(viewFile, "Open V")).isEqualTo("REGION,QTY,ID");
                assertThat(dataRowCount(viewFile, "Open V")).isEqualTo(1);
                assertThat(openViewResult.isClosed()).isFalse();
            } finally {
                openViewResult.close();
            }

            ResolvedSource pivotSource = ResolvedSource.resolve(ws, table, null);
            PivotDefinition pivotDef = PivotService.find(ws, table, "P1");
            PivotTab[] holder = new PivotTab[1];
            SwingUtilities.invokeAndWait(() -> holder[0] = new PivotTab(null, ws, pivotSource, pivotDef));
            PivotTab pivotTab = holder[0];
            try {
                long deadline = System.currentTimeMillis() + 5_000;
                while (System.currentTimeMillis() < deadline
                        && (pivotTab.isLoading() || pivotTab.result().isEmpty())) {
                    Thread.sleep(20);
                }
                assertThat(pivotTab.result().isEmpty()).isFalse();
                PivotExportService.PivotExport pivotExport = PivotExportService.forTab(pivotTab);
                WorkbookSheet pivotCaptured = new WorkbookSheet("Open Pivot",
                        pivotExport.source(), pivotExport.layout(), pivotExport.formats());
                WorkbookExportEntry openPivot = new WorkbookExportEntry(
                        WorkbookExportCatalog.pivotKey(table, "P1"), WorkbookExportEntry.Kind.PIVOT,
                        "Pivot: P1 on SALES", "Open tab", "Open Pivot", table, null, "P1",
                        pivotCaptured);
                WorkbookSheet resolvedPivot = WorkbookExportResolver.resolve(ws, openPivot,
                        "Open Pivot", () -> false);
                Path pivotFile = root.resolve("open-pivot.xlsx");
                ExportService.exportWorkbook(ws, new WorkbookExportRequest(pivotFile,
                        List.of(resolvedPivot), true, false), null, () -> false);
                assertThat(header(pivotFile, "Open Pivot")).startsWith("Area");
                assertThat(dataRowCount(pivotFile, "Open Pivot")).isGreaterThan(0);
            } finally {
                SwingUtilities.invokeAndWait(pivotTab::dispose);
            }
        }
    }

    @Test
    void cancellationClosesTemporaryMaterializedViewSessionAndPreservesTarget(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            TableRef table = new TableRef("PUBLIC", "SALES");
            List<WorkbookExportEntry> defaults = WorkbookExportCatalog.build(ws, List.of());
            WorkbookExportEntry viewEntry = defaults.stream()
                    .filter(e -> e.id().equals(WorkbookExportCatalog.viewKey(table, "V_EAST")))
                    .findFirst().orElseThrow();
            WorkbookSheet viewSheet = WorkbookExportResolver.resolve(ws, viewEntry, "East", () -> false);
            assertThat(ws.activeSessionCount()).isEqualTo(1);
            Path target = root.resolve("cancel-view.xlsx");
            Files.writeString(target, "ORIGINAL");
            AtomicBoolean cancelled = new AtomicBoolean();
            assertThatThrownBy(() -> ExportService.exportWorkbook(ws, new WorkbookExportRequest(target,
                    List.of(viewSheet), true, false),
                    (sheetIndex, sheetCount, sheetName, sheetRows, totalRows) -> {
                        if (totalRows >= 1) {
                            cancelled.set(true);
                        }
                    }, cancelled::get)).isInstanceOf(ExportCancelledException.class);
            assertThat(ws.activeSessionCount()).isZero();
            assertThat(Files.readString(target)).isEqualTo("ORIGINAL");
        }
    }

    @Test
    void appContextExportWorkbookAsyncPreservesSessionsAndReportsProgress(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        AppContext context = AppContext.start(locator);
        try {
            context.workspace().withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE t(id INT PRIMARY KEY, label VARCHAR(20))");
                    st.execute("INSERT INTO t VALUES (1, 'one'), (2, 'two')");
                }
                return null;
            });
            ResultSource resultSource = SqlExecutionService.execute(context.workspace(),
                    "SELECT id, label FROM t ORDER BY id", () -> false, null).results().get(0);
            try {
                WorkbookSheet sheet = new WorkbookSheet("T Result",
                        ExportSource.materialized(resultSource, FilterSet.empty(), List.of()),
                        ColumnDisplayLayout.defaults(resultSource.meta(), DisplayFormats.defaults()),
                        DisplayFormats.defaults());
                WorkbookExportEntry entry = new WorkbookExportEntry("result:1",
                        WorkbookExportEntry.Kind.RESULT, "Result: result", "Open tab", "T Result",
                        new TableRef("RESULT", "result"), null, null, sheet);
                Path out = root.resolve("ctx.xlsx");
                CountDownLatch latch = new CountDownLatch(1);
                AtomicReference<ExportService.WorkbookExportResult> success = new AtomicReference<>();
                AtomicReference<String> error = new AtomicReference<>();
                List<String> progress = new ArrayList<>();
                context.exportWorkbookAsync(out, List.of(new WorkbookExportSelection("Sheet One", entry)),
                        true, false, () -> false,
                        (sheetIndex, sheetCount, sheetName, sheetRows, totalRows) ->
                                progress.add(sheetName + ":" + totalRows),
                        result -> {
                            success.set(result);
                            latch.countDown();
                        }, err -> {
                            error.set(err);
                            latch.countDown();
                        });
                assertThat(latch.await(15, TimeUnit.SECONDS)).isTrue();
                await(() -> !context.isLifecycleBusy());
                assertThat(error.get()).isNull();
                assertThat(success.get()).isNotNull();
                assertThat(success.get().sheetCount()).isEqualTo(1);
                assertThat(success.get().rowCount()).isEqualTo(2);
                assertThat(resultSource.isClosed()).isFalse();
                assertThat(dataRowCount(out, "Sheet One")).isEqualTo(2);
                assertThat(progress).anyMatch(p -> p.equals("Sheet One:2"));
            } finally {
                resultSource.close();
            }
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void appContextImportWorkbookAsyncImportsSelectedSheetsAndReportsFailure(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        Path xlsx = root.resolve("multi.xlsx");
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            Sheet first = book.createSheet("First");
            Row h1 = first.createRow(0);
            h1.createCell(0).setCellValue("id");
            h1.createCell(1).setCellValue("name");
            Row r1 = first.createRow(1);
            r1.createCell(0).setCellValue(1);
            r1.createCell(1).setCellValue("Alice");
            Sheet second = book.createSheet("Second");
            Row h2 = second.createRow(0);
            h2.createCell(0).setCellValue("code");
            Row r2 = second.createRow(1);
            r2.createCell(0).setCellValue("x");
            try (var out = Files.newOutputStream(xlsx)) {
                book.write(out);
            }
        }
        net.weichware.jtable.io.TabularAnalysis a0 = net.weichware.jtable.io.XlsxTableReader.analyze(
                xlsx, net.weichware.jtable.io.ImportFormat.XLSX, 0, null);
        net.weichware.jtable.io.TabularAnalysis a1 = net.weichware.jtable.io.XlsxTableReader.analyze(
                xlsx, net.weichware.jtable.io.ImportFormat.XLSX, 1, null);
        List<net.weichware.jtable.io.TabularImportConfig> configs = List.of(
                new net.weichware.jtable.io.TabularImportConfig(xlsx,
                        net.weichware.jtable.io.ImportFormat.XLSX, 0, true, a0.columns(), "ASYNC_FIRST"),
                new net.weichware.jtable.io.TabularImportConfig(xlsx,
                        net.weichware.jtable.io.ImportFormat.XLSX, 1, true, a1.columns(), "ASYNC_SECOND"));
        AppContext context = AppContext.start(locator);
        try {
            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<net.weichware.jtable.io.TabularImportService.WorkbookImportResult> result =
                    new AtomicReference<>();
            AtomicReference<String> error = new AtomicReference<>();
            context.importWorkbookAsync(configs, () -> false,
                    (sheetIndex, sheetCount, tableName, sheetRows, totalRows) -> { },
                    r -> {
                        result.set(r);
                        latch.countDown();
                    }, err -> {
                        error.set(err);
                        latch.countDown();
                    });
            assertThat(latch.await(15, TimeUnit.SECONDS)).isTrue();
            await(() -> !context.isLifecycleBusy());
            assertThat(error.get()).isNull();
            assertThat(result.get()).isNotNull();
            assertThat(result.get().sheetCount()).isEqualTo(2);
            assertThat(result.get().totalRows()).isEqualTo(2);
            assertThat(context.workspace().listTables()).extracting(TableRef::name)
                    .contains("ASYNC_FIRST", "ASYNC_SECOND");
            assertThat(context.workspace().isDirty()).isTrue();

            CountDownLatch failLatch = new CountDownLatch(1);
            AtomicReference<String> failError = new AtomicReference<>();
            List<net.weichware.jtable.io.TabularImportConfig> duplicates = List.of(
                    new net.weichware.jtable.io.TabularImportConfig(xlsx,
                            net.weichware.jtable.io.ImportFormat.XLSX, 0, true, a0.columns(), "DUPLICATE"),
                    new net.weichware.jtable.io.TabularImportConfig(xlsx,
                            net.weichware.jtable.io.ImportFormat.XLSX, 1, true, a1.columns(), "duplicate"));
            context.importWorkbookAsync(duplicates, () -> false, null, r -> failLatch.countDown(),
                    err -> {
                        failError.set(err);
                        failLatch.countDown();
                    });
            assertThat(failLatch.await(15, TimeUnit.SECONDS)).isTrue();
            await(() -> !context.isLifecycleBusy());
            assertThat(failError.get()).contains("Duplicate");
            assertThat(context.workspace().listTables()).extracting(TableRef::name)
                    .doesNotContain("DUPLICATE");
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    private static void await(java.util.function.BooleanSupplier condition) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(5);
        }
        throw new AssertionError("Timed out waiting for condition");
    }
}
