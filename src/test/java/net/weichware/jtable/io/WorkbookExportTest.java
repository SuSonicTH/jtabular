package net.weichware.jtable.io;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ColumnDisplay;
import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.grid.FilterSet;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.Workspace;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkbookExportTest {

    private static Workspace workspace(ConfigLocator locator, SettingsStore store) throws Exception {
        store.initialize();
        Workspace ws = Workspace.createInMemory(locator, store);
        ws.withConnection(c -> {
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TABLE orders(id INT PRIMARY KEY, customer VARCHAR(40), amount DECIMAL(10,2))");
                st.execute("INSERT INTO orders VALUES (1, 'Alice', 1234.50)");
                st.execute("INSERT INTO orders VALUES (2, 'Bob', -3.25)");
                st.execute("CREATE TABLE tags(code VARCHAR(10), label VARCHAR(20), active BOOLEAN)");
                st.execute("INSERT INTO tags VALUES ('a', 'Alpha', TRUE)");
            }
            return null;
        });
        return ws;
    }

    private static ColumnDisplayLayout ordersLayout(Workspace ws) {
        var meta = ws.loadTable(new TableRef("PUBLIC", "ORDERS"));
        return new ColumnDisplayLayout(meta, List.of(
                new ColumnDisplay("ID", "ID", true, 2, 80, ColumnDisplay.Alignment.RIGHT, ""),
                new ColumnDisplay("CUSTOMER", "CUSTOMER", true, 1, 140, ColumnDisplay.Alignment.LEFT, ""),
                new ColumnDisplay("AMOUNT", "AMOUNT", true, 0, 120, ColumnDisplay.Alignment.RIGHT, "#,##0.00")));
    }

    private static WorkbookSheet tableSheet(Workspace ws, String name, String table, ColumnDisplayLayout layout) {
        var meta = ws.loadTable(new TableRef("PUBLIC", table));
        ExportSource source = ExportSource.baseTable(ws, meta, FilterSet.empty(), List.of());
        return new WorkbookSheet(name, source, layout,
                new DisplayFormats(Map.of(), Locale.US));
    }

    @Test
    void exportsMultipleSheetsWithNamesRowsHeadersLayoutsAndFormattedValues(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            ColumnDisplayLayout orders = ordersLayout(ws);
            ColumnDisplayLayout tagsLayout = ws.loadColumnLayout(new TableRef("PUBLIC", "TAGS"),
                    ws.loadTable(new TableRef("PUBLIC", "TAGS")));
            Path target = root.resolve("book.xlsx");
            List<String> progress = new ArrayList<>();
            List<long[]> totalRowsSeen = new ArrayList<>();
            ExportService.WorkbookExportResult result = ExportService.exportWorkbook(ws,
                    new WorkbookExportRequest(target, List.of(
                            tableSheet(ws, "Orders", "ORDERS", orders),
                            tableSheet(ws, "Tags", "TAGS", tagsLayout)), true, true),
                    (sheetIndex, sheetCount, sheetName, sheetRows, totalRows) -> {
                        progress.add(sheetIndex + ":" + sheetName + ":" + totalRows);
                        totalRowsSeen.add(new long[]{sheetRows, totalRows});
                    }, () -> false);
            assertThat(result.sheetCount()).isEqualTo(2);
            assertThat(result.rowCount()).isEqualTo(3);
            assertThat(result.sheets()).extracting(ExportService.WorkbookSheetResult::sheetName)
                    .containsExactly("Orders", "Tags");
            assertThat(progress).anyMatch(p -> p.startsWith("0:Orders:"))
                    .anyMatch(p -> p.contains("1:Tags:3"));
            assertThat(totalRowsSeen.get(totalRowsSeen.size() - 1)).containsExactly(1, 3);

            try (XSSFWorkbook workbook = new XSSFWorkbook(Files.newInputStream(target))) {
                assertThat(workbook.getNumberOfSheets()).isEqualTo(2);
                Sheet ordersSheet = workbook.getSheet("Orders");
                assertThat(ordersSheet.getRow(0).getCell(0).getStringCellValue()).isEqualTo("AMOUNT");
                assertThat(ordersSheet.getRow(0).getCell(1).getStringCellValue()).isEqualTo("CUSTOMER");
                assertThat(ordersSheet.getRow(0).getCell(2).getStringCellValue()).isEqualTo("ID");
                assertThat(ordersSheet.getRow(1).getCell(0).getStringCellValue()).isEqualTo("1,234.50");
                assertThat(ordersSheet.getRow(2).getCell(0).getStringCellValue()).isEqualTo("-3.25");
                assertThat(ordersSheet.getLastRowNum()).isEqualTo(2);
                Sheet tagsSheet = workbook.getSheet("Tags");
                assertThat(tagsSheet.getRow(0).getCell(0).getStringCellValue()).isEqualTo("CODE");
                assertThat(tagsSheet.getRow(1).getCell(2).getStringCellValue()).isEqualTo("true");
            }

            // Raw values: numbers stay numeric, no header when disabled, layout order preserved.
            Path raw = root.resolve("raw.xlsx");
            ExportService.exportWorkbook(ws, new WorkbookExportRequest(raw, List.of(
                    tableSheet(ws, "Orders Raw", "ORDERS", orders)), false, false), null, () -> false);
            try (XSSFWorkbook workbook = new XSSFWorkbook(Files.newInputStream(raw))) {
                Sheet sheet = workbook.getSheet("Orders Raw");
                assertThat(sheet.getRow(0).getCell(0).getCellType()).isEqualTo(CellType.NUMERIC);
                assertThat(sheet.getRow(0).getCell(0).getNumericCellValue()).isEqualTo(1234.5);
                assertThat(sheet.getRow(0).getCell(1).getStringCellValue()).isEqualTo("Alice");
                assertThat(sheet.getRow(0).getCell(2).getNumericCellValue()).isEqualTo(1.0);
            }
        }
    }

    @Test
    void sanitizesAndDeduplicatesSheetNamesCaseInsensitively(@TempDir Path root) throws Exception {
        assertThat(WorkbookSheetNames.sanitize("  'Bad/\\?*[]:Name'  ")).isEqualTo("Bad_______Name");
        assertThat(WorkbookSheetNames.sanitize("x".repeat(40))).hasSize(31);
        assertThat(WorkbookSheetNames.sanitize("   ")).isEqualTo("Export");
        List<String> names = WorkbookSheetNames.sanitizeAndDeduplicate(List.of(
                "Data", "data", "DATA", "A".repeat(40), "A".repeat(40) + "b"));
        assertThat(names).allMatch(n -> n.length() <= 31);
        assertThat(names.stream().map(n -> n.toLowerCase(Locale.ROOT)).distinct()).hasSize(names.size());
        assertThat(names.get(0)).isEqualTo("Data");
        assertThat(names.get(1)).isEqualTo("data (2)");
        assertThat(names.get(2)).isEqualTo("DATA (3)");

        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            ColumnDisplayLayout layout = ordersLayout(ws);
            Path target = root.resolve("sanitized.xlsx");
            ExportService.exportWorkbook(ws, WorkbookExportRequest.of(target, List.of(
                    tableSheet(ws, "A/B", "ORDERS", layout),
                    tableSheet(ws, "A?B", "ORDERS", layout))), null, () -> false);
            assertThat(XlsxTableReader.listSheets(target)).containsExactly("A_B", "A_B (2)");
        }
    }

    @Test
    void rejectsEmptyWorkbookAndBlankSheetNames(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            Path target = root.resolve("bad.xlsx");
            assertThatThrownBy(() -> ExportService.exportWorkbook(ws,
                    new WorkbookExportRequest(target, List.of(), true, false), null, () -> false))
                    .isInstanceOf(ExportException.class).hasMessageContaining("At least one sheet");
            ColumnDisplayLayout layout = ordersLayout(ws);
            assertThatThrownBy(() -> ExportService.exportWorkbook(ws,
                    new WorkbookExportRequest(target, List.of(tableSheet(ws, "  ", "ORDERS", layout)),
                            true, false), null, () -> false))
                    .isInstanceOf(ExportException.class).hasMessageContaining("Sheet name is required");
            assertThatThrownBy(() -> ExportService.exportWorkbook(ws,
                    new WorkbookExportRequest(target, List.of(
                            tableSheet(ws, "Data", "ORDERS", layout),
                            tableSheet(ws, "Data", "TAGS", layout)), true, false), null, () -> false))
                    .isInstanceOf(ExportException.class).hasMessageContaining("Duplicate sheet name");
            assertThat(target).doesNotExist();
        }
    }

    @Test
    void laterSheetFailurePreservesTargetAndDeletesTempFiles(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            Path target = root.resolve("existing.xlsx");
            Files.writeString(target, "ORIGINAL");
            ColumnDisplayLayout layout = ordersLayout(ws);
            ExportSource failing = new ExportSource() {
                @Override
                public List<ColumnMeta> columns() {
                    return ws.loadTable(new TableRef("PUBLIC", "ORDERS")).columns();
                }

                @Override
                public String suggestedTableName() {
                    return "FAIL";
                }

                @Override
                public void stream(Workspace workspace, BooleanSupplier cancelled, RowConsumer consumer)
                        throws Exception {
                    throw new IllegalStateException("boom on later sheet");
                }
            };
            assertThatThrownBy(() -> ExportService.exportWorkbook(ws,
                    new WorkbookExportRequest(target, List.of(
                            tableSheet(ws, "First", "ORDERS", layout),
                            new WorkbookSheet("Second", failing, layout, DisplayFormats.defaults())),
                            true, false), null, () -> false))
                    .isInstanceOf(ExportException.class).hasMessageContaining("boom on later sheet");
            assertThat(Files.readString(target)).isEqualTo("ORIGINAL");
            try (var listing = Files.list(root)) {
                assertThat(listing.map(p -> p.getFileName().toString()))
                        .noneMatch(name -> name.contains(".tmp-") || name.contains(".bak-"));
            }
        }
    }

    @Test
    void cancellationMidWorkbookCleansTempAndClosesAllSources(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            Path target = root.resolve("cancel.xlsx");
            Files.writeString(target, "ORIGINAL TARGET");
            AtomicBoolean cancelled = new AtomicBoolean();
            AtomicBoolean firstClosed = new AtomicBoolean();
            AtomicBoolean secondClosed = new AtomicBoolean();
            ColumnDisplayLayout layout = ordersLayout(ws);
            ExportSource first = new TrackingSource(
                    ws.loadTable(new TableRef("PUBLIC", "ORDERS")).columns(), "FIRST", firstClosed);
            ExportSource second = new TrackingSource(
                    ws.loadTable(new TableRef("PUBLIC", "ORDERS")).columns(), "SECOND", secondClosed);
            assertThatThrownBy(() -> ExportService.exportWorkbook(ws,
                    new WorkbookExportRequest(target, List.of(
                            new WorkbookSheet("First", first, layout, DisplayFormats.defaults()),
                            new WorkbookSheet("Second", second, layout, DisplayFormats.defaults())),
                            true, false),
                    (sheetIndex, sheetCount, sheetName, sheetRows, totalRows) -> {
                        if (totalRows >= 1) {
                            cancelled.set(true);
                        }
                    }, cancelled::get)).isInstanceOf(ExportCancelledException.class);
            assertThat(firstClosed).isTrue();
            assertThat(secondClosed).isTrue();
            assertThat(Files.readString(target)).isEqualTo("ORIGINAL TARGET");
            try (var listing = Files.list(root)) {
                assertThat(listing.map(p -> p.getFileName().toString()))
                        .noneMatch(name -> name.contains(".tmp-"));
            }
        }
    }

    private static final class TrackingSource implements ExportSource {
        private final List<ColumnMeta> columns;
        private final String name;
        private final AtomicBoolean closed;

        TrackingSource(List<ColumnMeta> columns, String name, AtomicBoolean closed) {
            this.columns = columns;
            this.name = name;
            this.closed = closed;
        }

        @Override
        public List<ColumnMeta> columns() {
            return columns;
        }

        @Override
        public String suggestedTableName() {
            return name;
        }

        @Override
        public void stream(Workspace workspace, BooleanSupplier cancelled, RowConsumer consumer)
                throws Exception {
            for (int i = 0; i < 2; i++) {
                Object[] row = new Object[columns.size()];
                for (int c = 0; c < row.length; c++) {
                    row[c] = c == 0 ? i + 1 : (c == 1 ? name : new BigDecimal("1.5"));
                }
                consumer.accept(row);
            }
        }

        @Override
        public void close() {
            closed.set(true);
        }
    }
}
