package net.weichware.jtable.io;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ColumnDisplay;
import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.grid.ColumnFilter;
import net.weichware.jtable.grid.FilterSet;
import net.weichware.jtable.grid.ResultSource;
import net.weichware.jtable.grid.SortDirection;
import net.weichware.jtable.grid.SortKey;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.query.SqlExecutionService;
import net.weichware.jtable.storage.Workspace;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FileFormatsTest {

    private static Workspace workspaceWithData(ConfigLocator locator, SettingsStore store) throws Exception {
        store.initialize();
        Workspace ws = Workspace.createInMemory(locator, store);
        ws.withConnection(c -> {
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TABLE data(id INT PRIMARY KEY, name VARCHAR(50), amount DECIMAL(12,2), "
                        + "active BOOLEAN, d_day DATE, note VARCHAR(100))");
                st.execute("INSERT INTO data VALUES (1, 'Alice', 1234.50, TRUE, DATE '2024-01-02', NULL)");
                st.execute("INSERT INTO data VALUES (2, 'Bob, \"B\"\nX', -3.25, FALSE, DATE '2024-02-03', 'ok')");
                st.execute("INSERT INTO data VALUES (3, 'Céline', 0.00, TRUE, DATE '2024-03-04', '')");
            }
            return null;
        });
        return ws;
    }

    private static TableMeta meta(Workspace ws) {
        return ws.loadTable(new TableRef("PUBLIC", "DATA"));
    }

    private static ExportSource base(Workspace ws) {
        return ExportSource.baseTable(ws, meta(ws), FilterSet.empty(), List.of());
    }

    @Test
    void exportsCsvAndTsvWithRawFormattedValuesEscapingAndNulls(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspaceWithData(locator, store)) {
            Path csv = root.resolve("out.csv");
            AtomicLong progress = new AtomicLong();
            ExportService.ExportResult result = ExportService.export(ws,
                    new ExportRequest(csv, ExportFormat.CSV, base(ws), true, StandardCharsets.UTF_8, ',', '"',
                            "NULL", false, "Export", null, DisplayFormats.defaults()),
                    progress::set, () -> false);
            assertThat(result.rowCount()).isEqualTo(3);
            assertThat(progress.get()).isEqualTo(3);
            String text = Files.readString(csv);
            assertThat(text).startsWith("ID,NAME,AMOUNT,ACTIVE,D_DAY,NOTE\n");
            assertThat(text).contains("1,Alice,1234.50,true,2024-01-02,NULL\n");
            assertThat(text).contains("2,\"Bob, \"\"B\"\"\nX\",-3.25,false,2024-02-03,ok\n");
            assertThat(text).contains("3,Céline,0.00,true,2024-03-04,\"\"\n");

            // Formatted export applies display format overrides and boolean/time display text.
            ColumnDisplayLayout layout = new ColumnDisplayLayout(meta(ws), List.of(
                    new ColumnDisplay("ID", "ID", true, 0, 140, ColumnDisplay.Alignment.RIGHT, ""),
                    new ColumnDisplay("NAME", "NAME", true, 1, 140, ColumnDisplay.Alignment.LEFT, ""),
                    new ColumnDisplay("AMOUNT", "AMOUNT", true, 2, 140, ColumnDisplay.Alignment.RIGHT, "#,##0.00"),
                    new ColumnDisplay("ACTIVE", "ACTIVE", true, 3, 140, ColumnDisplay.Alignment.CENTER, ""),
                    new ColumnDisplay("D_DAY", "D_DAY", true, 4, 140, ColumnDisplay.Alignment.LEFT, "dd.MM.uuuu"),
                    new ColumnDisplay("NOTE", "NOTE", true, 5, 140, ColumnDisplay.Alignment.LEFT, "")));
            DisplayFormats formats = new DisplayFormats(Map.of(
                    "format.boolean.true", "YES", "format.boolean.false", "NO"), Locale.US);
            Path formatted = root.resolve("formatted.tsv");
            ExportService.export(ws, new ExportRequest(formatted, ExportFormat.TSV, base(ws), false,
                    StandardCharsets.UTF_8, '\t', '"', "-", true, "Export", layout, formats), null, () -> false);
            String tsvText = Files.readString(formatted);
            assertThat(tsvText).startsWith("1\tAlice\t1,234.50\tYES\t02.01.2024\t-\n");
            assertThat(tsvText).contains("\tNO\t03.02.2024\tok\n");
            assertThat(tsvText).contains("3\tCéline\t0.00\tYES\t04.03.2024\t\"\"");

            // Filter + sort source affects export order/rows.
            FilterSet filters = FilterSet.empty().with("ID", ColumnFilter.active(
                    Map.of(ColumnFilter.keyOf(1), 1, ColumnFilter.keyOf(3), 3), false));
            ExportSource filtered = ExportSource.baseTable(ws, meta(ws), filters,
                    List.of(new SortKey("ID", SortDirection.DESC)));
            Path filteredFile = root.resolve("filtered.csv");
            ExportService.export(ws, new ExportRequest(filteredFile, ExportFormat.CSV, filtered, true,
                    StandardCharsets.UTF_8, ',', '"', "", false, "Export", null, null), null, () -> false);
            List<String> filteredLines = Files.readAllLines(filteredFile);
            assertThat(filteredLines).hasSize(3);
            assertThat(filteredLines.get(1)).startsWith("3,Céline");
            assertThat(filteredLines.get(2)).startsWith("1,Alice");
        }
    }

    @Test
    void exportsJsonAndNdjsonStreamingAndReimportsRoundTrip(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspaceWithData(locator, store)) {
            Path json = root.resolve("data.json");
            ExportService.export(ws, ExportRequest.of(json, ExportFormat.JSON, base(ws)), null, () -> false);
            String raw = Files.readString(json);
            assertThat(raw).startsWith("[{\"ID\":1,");
            assertThat(raw).contains("\"NOTE\":null");
            assertThat(raw).contains("\"ACTIVE\":true");

            TabularAnalysis analyzed = JsonTableReader.analyze(json, ImportFormat.JSON);
            assertThat(analyzed.headers()).containsExactly("ID", "NAME", "AMOUNT", "ACTIVE", "D_DAY", "NOTE");
            assertThat(analyzed.columns()).extracting(c -> c.type().sql())
                    .containsExactly("BIGINT", "VARCHAR", "DECIMAL(6,2)", "BOOLEAN", "DATE", "VARCHAR");
            TabularImportService.importTable(ws, new TabularImportConfig(json, ImportFormat.JSON, -1, false,
                    analyzed.columns(), "IMPORTED_JSON"), null, () -> false);
            assertThat(ws.listTables()).extracting(TableRef::name).contains("IMPORTED_JSON");
            assertThat(rowCount(ws, "IMPORTED_JSON")).isEqualTo(3);

            Path ndjson = root.resolve("data.ndjson");
            ExportService.export(ws, ExportRequest.of(ndjson, ExportFormat.NDJSON, base(ws)), null, () -> false);
            List<String> lines = Files.readAllLines(ndjson);
            assertThat(lines).hasSize(3);
            assertThat(lines.get(0)).startsWith("{\"ID\":1,");
            TabularAnalysis nd = JsonTableReader.analyze(ndjson, ImportFormat.NDJSON);
            assertThat(nd.format()).isEqualTo(ImportFormat.NDJSON);
            TabularImportService.importTable(ws, new TabularImportConfig(ndjson, ImportFormat.NDJSON, -1, false,
                    nd.columns(), "IMPORTED_ND"), null, () -> false);
            assertThat(rowCount(ws, "IMPORTED_ND")).isEqualTo(3);

            // JSON union keys, missing NULL, nested objects/arrays stored as JSON text, quoted empty string.
            Path mixed = root.resolve("mixed.json");
            Files.writeString(mixed, "[{\"a\":1,\"nested\":{\"x\":true},\"tags\":[1,2]},{\"b\":\"\",\"a\":2}]");
            TabularAnalysis union = JsonTableReader.analyze(mixed, ImportFormat.JSON);
            assertThat(union.headers()).containsExactly("a", "nested", "tags", "b");
            assertThat(union.columns().get(0).type().sql()).isEqualTo("BIGINT");
            assertThat(union.columns().get(1).type().sql()).isEqualTo("VARCHAR");
            TabularImportService.importTable(ws, new TabularImportConfig(mixed, ImportFormat.JSON, -1, false,
                    union.columns(), "MIXED"), null, () -> false);
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT \"a\", \"nested\", \"tags\", \"b\" FROM mixed ORDER BY \"a\"")) {
                    rs.next();
                    assertThat(rs.getLong(1)).isEqualTo(1);
                    assertThat(rs.getString(2)).isEqualTo("{\"x\":true}");
                    assertThat(rs.getString(3)).isEqualTo("[1,2]");
                    assertThat(rs.getString(4)).isNull();
                    rs.next();
                    assertThat(rs.getLong(1)).isEqualTo(2);
                    assertThat(rs.getString(2)).isNull();
                    assertThat(rs.getString(3)).isNull();
                    assertThat(rs.getString(4)).isEqualTo("");
                }
                return null;
            });
        }
    }

    @Test
    void exportsAndImportsXlsxWithSheetPickerStreamingRowsAndDates(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator);
             Workspace ws = Workspace.createInMemory(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE big(id INT PRIMARY KEY, label VARCHAR(30), price DECIMAL(10,2), "
                            + "ok BOOLEAN, d DATE)");
                }
                try (var ps = c.prepareStatement("INSERT INTO big VALUES (?, ?, ?, ?, ?)")) {
                    for (int i = 1; i <= 250; i++) {
                        ps.setInt(1, i);
                        ps.setString(2, "row-" + i);
                        ps.setBigDecimal(3, new java.math.BigDecimal(i).divide(new java.math.BigDecimal("10")));
                        ps.setBoolean(4, i % 2 == 0);
                        ps.setObject(5, java.time.LocalDate.of(2024, 1, 1).plusDays(i % 28));
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                return null;
            });
            Path xlsx = root.resolve("big.xlsx");
            ExportSource bigSource = ExportSource.baseTable(ws, ws.loadTable(new TableRef("PUBLIC", "BIG")),
                    FilterSet.empty(), List.of());
            ExportService.ExportResult result = ExportService.export(ws, new ExportRequest(xlsx,
                    ExportFormat.XLSX, bigSource, true, StandardCharsets.UTF_8, ',', '"', "", false, "Big Sheet",
                    null, null), null, () -> false);
            assertThat(result.rowCount()).isEqualTo(250);
            assertThat(XlsxTableReader.listSheets(xlsx)).containsExactly("Big Sheet");
            TabularAnalysis analysis = XlsxTableReader.analyze(xlsx, ImportFormat.XLSX, 0, null);
            assertThat(analysis.hasHeader()).isTrue();
            assertThat(analysis.headers()).containsExactly("ID", "LABEL", "PRICE", "OK", "D");
            assertThat(analysis.columns()).extracting(c -> c.type().sql())
                    .containsExactly("BIGINT", "VARCHAR", "DECIMAL(3,1)", "BOOLEAN", "DATE");
            TabularImportService.importTable(ws, new TabularImportConfig(xlsx, ImportFormat.XLSX, 0, true,
                    analysis.columns(), "BIG_IMPORT"), null, () -> false);
            assertThat(rowCount(ws, "BIG_IMPORT")).isEqualTo(250);
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT label, d FROM big_import WHERE id = 15")) {
                    rs.next();
                    assertThat(rs.getString(1)).isEqualTo("row-15");
                    assertThat(rs.getObject(2, java.time.LocalDate.class))
                            .isEqualTo(java.time.LocalDate.of(2024, 1, 16));
                }
                return null;
            });

            // Multi-sheet workbook sheet picker and no-header import.
            Path multi = root.resolve("multi.xlsx");
            try (XSSFWorkbook wb = new XSSFWorkbook(); OutputStream out = Files.newOutputStream(multi)) {
                Sheet s0 = wb.createSheet("First");
                s0.createRow(0).createCell(0).setCellValue("ignored");
                Sheet s1 = wb.createSheet("Second");
                Row h = s1.createRow(0);
                h.createCell(0).setCellValue("code");
                h.createCell(1).setCellValue("qty");
                Row r1 = s1.createRow(1);
                r1.createCell(0).setCellValue("A");
                r1.createCell(1).setCellValue(4);
                Row r2 = s1.createRow(2);
                r2.createCell(0).setCellValue("B");
                r2.createCell(1).setCellValue(7);
                wb.write(out);
            }
            assertThat(XlsxTableReader.listSheets(multi)).containsExactly("First", "Second");
            TabularAnalysis second = XlsxTableReader.analyze(multi, ImportFormat.XLSX, 1, null);
            assertThat(second.headers()).containsExactly("code", "qty");
            assertThat(second.columns()).extracting(c -> c.type().sql()).containsExactly("VARCHAR", "BIGINT");
            TabularImportService.importTable(ws, new TabularImportConfig(multi, ImportFormat.XLSX, 1, true,
                    second.columns(), "SECOND"), null, () -> false);
            assertThat(rowCount(ws, "SECOND")).isEqualTo(2);
            TabularAnalysis noHeader = XlsxTableReader.analyze(multi, ImportFormat.XLSX, 1, false);
            assertThat(noHeader.hasHeader()).isFalse();
            assertThat(noHeader.headers()).containsExactly("col_1", "col_2");
        }
    }

    @Test
    void exportsSqlScriptAndImportsWithRollbackAndPartialStatePolicy(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspaceWithData(locator, store)) {
            Path sql = root.resolve("data.sql");
            ExportService.export(ws, ExportRequest.of(sql, ExportFormat.SQL, base(ws)), null, () -> false);
            String script = Files.readString(sql);
            assertThat(script).contains("CREATE TABLE \"DATA\"");
            assertThat(script).doesNotContain("jres_");
            assertThat(script).contains("DATE '2024-01-02'").contains("TRUE").contains("NULL");

            // Import into another workspace.
            ConfigLocator loc2 = TestSupport.locator(root.resolve("ws2"));
            try (SettingsStore store2 = new SettingsStore(loc2);
                 Workspace ws2 = Workspace.createInMemory(loc2, store2)) {
                SettingsStore store2init = store2;
                store2init.initialize();
                SqlImportService.ImportResult ok = SqlImportService.execute(ws2, script, null, () -> false);
                assertThat(ok.success()).isTrue();
                assertThat(ok.executedCount()).isEqualTo(4);
                assertThat(rowCount(ws2, "DATA")).isEqualTo(3);
                assertThat(ws2.isDirty()).isTrue();
            }

            // Failure after DDL+DML: partial state reported, DML rolled back, DDL kept.
            String partialScript = "CREATE TABLE partial_t(id INT PRIMARY KEY);\n"
                    + "INSERT INTO partial_t VALUES (1);\n"
                    + "INSERT INTO partial_t VALUES (1);\n";
            SqlImportService.ImportResult partial = SqlImportService.execute(ws, partialScript, null, () -> false);
            assertThat(partial.success()).isFalse();
            assertThat(partial.partialState()).isTrue();
            assertThat(partial.executedCount()).isEqualTo(2);
            assertThat(partial.failedNumber()).isEqualTo(3);
            assertThat(partial.errorMessage()).isNotBlank();
            assertThat(ws.listTables()).extracting(TableRef::name).contains("PARTIAL_T");
            assertThat(rowCount(ws, "PARTIAL_T")).isZero();

            SqlImportService.ImportResult firstFailed = SqlImportService.execute(ws,
                    "INSERT INTO missing_table VALUES (1)", null, () -> false);
            assertThat(firstFailed.success()).isFalse();
            assertThat(firstFailed.partialState()).isFalse();
            assertThat(firstFailed.executedCount()).isZero();
            assertThat(firstFailed.failedNumber()).isEqualTo(1);

            // Cancellation before executing stops with no partial state.
            AtomicBoolean cancelled = new AtomicBoolean(true);
            SqlImportService.ImportResult cancelledResult = SqlImportService.execute(ws,
                    "CREATE TABLE never_t(id INT)", null, cancelled::get);
            assertThat(cancelledResult.success()).isFalse();
            assertThat(cancelledResult.executedCount()).isZero();
            assertThat(ws.listTables()).extracting(TableRef::name).doesNotContain("NEVER_T");

            // Transaction-control statements are rejected instead of committing partial work.
            SqlImportService.ImportResult txControl = SqlImportService.execute(ws,
                    "CREATE TABLE tx_never(id INT);\nCOMMIT;\nCREATE TABLE tx_after(id INT)", null, () -> false);
            assertThat(txControl.success()).isFalse();
            assertThat(txControl.failedNumber()).isEqualTo(2);
            assertThat(txControl.errorMessage()).contains("Transaction control");
            assertThat(txControl.executedCount()).isEqualTo(1);
            assertThat(ws.listTables()).extracting(TableRef::name)
                    .contains("TX_NEVER").doesNotContain("TX_AFTER");
        }
    }

    @Test
    void exportsLargeExactNumbersToXlsxWithoutDoubleRounding(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator);
             Workspace ws = Workspace.createInMemory(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE precise(v DECIMAL(38,10))");
                    st.execute("INSERT INTO precise VALUES (12345678901234567890.1234567890)");
                }
                return null;
            });
            Path xlsx = root.resolve("precise.xlsx");
            ExportSource source = ExportSource.baseTable(ws, ws.loadTable(new TableRef("PUBLIC", "PRECISE")),
                    FilterSet.empty(), List.of());
            ExportService.export(ws, new ExportRequest(xlsx, ExportFormat.XLSX, source, true,
                    StandardCharsets.UTF_8, ',', '"', "", false, "Precise", null, null), null, () -> false);
            try (XSSFWorkbook wb = new XSSFWorkbook(Files.newInputStream(xlsx))) {
                var cell = wb.getSheetAt(0).getRow(1).getCell(0);
                assertThat(cell.getCellType()).isEqualTo(org.apache.poi.ss.usermodel.CellType.STRING);
                assertThat(cell.getStringCellValue()).isEqualTo("12345678901234567890.1234567890");
            }
        }
    }

    @Test
    void csvAppendMapsColumnsSkipsUnmappedAndRollsBackOnConversionFailure(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspaceWithData(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE people(name VARCHAR(10), age INTEGER, note VARCHAR(20))");
                    st.execute("INSERT INTO people VALUES ('Existing', 99, 'keep')");
                }
                return null;
            });
            Path csv = root.resolve("append.csv");
            Files.writeString(csv, "full_name,age,extra,note\nAnna,30,ignored,\"\"\nBen,,x,hello\n");
            List<CsvColumnConfig> columns = List.of(
                    new CsvColumnConfig("full_name", CsvTypeSpec.parse("VARCHAR"), ""),
                    new CsvColumnConfig("age", CsvTypeSpec.parse("BIGINT"), ""),
                    new CsvColumnConfig("extra", CsvTypeSpec.parse("VARCHAR"), ""),
                    new CsvColumnConfig("note", CsvTypeSpec.parse("VARCHAR"), ""));
            CsvImportConfig config = new CsvImportConfig(csv, StandardCharsets.UTF_8, ',', '"', false, true,
                    columns, "PEOPLE", true, List.of("NAME", "age", "", "note"));
            CsvImportService.ImportResult imported = CsvImportService.importCsv(ws, config, null, () -> false);
            assertThat(imported.rowCount()).isEqualTo(2);
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT name, age, note FROM people ORDER BY name")) {
                    rs.next();
                    assertThat(rs.getString(1)).isEqualTo("Anna");
                    assertThat(rs.getInt(2)).isEqualTo(30);
                    assertThat(rs.getString(3)).isEqualTo("");
                    rs.next();
                    assertThat(rs.getString(1)).isEqualTo("Ben");
                    assertThat(rs.getObject(2)).isNull();
                    assertThat(rs.getString(3)).isEqualTo("hello");
                    rs.next();
                    assertThat(rs.getString(1)).isEqualTo("Existing");
                }
                return null;
            });

            // Invalid row rolls back the whole append; Previous batch remains untouched.
            Path bad = root.resolve("bad.csv");
            Files.writeString(bad, "full_name,age,extra,note\nCid,40,,\"ok\"\nTooLongName12345,41,,x\n");
            CsvImportConfig badConfig = new CsvImportConfig(bad, StandardCharsets.UTF_8, ',', '"', false, true,
                    columns, "PEOPLE", true, List.of("name", "age", "", "note"));
            assertThatThrownBy(() -> CsvImportService.importCsv(ws, badConfig, null, () -> false))
                    .isInstanceOf(CsvImportException.class).hasMessageContaining("Row 2");
            assertThat(rowCount(ws, "PEOPLE")).isEqualTo(3);
        }
    }

    @Test
    void exportCancellationDeletesPartialFileAndMaterializedSourceExports(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspaceWithData(locator, store)) {
            Path cancelledFile = root.resolve("cancelled.csv");
            assertThatThrownBy(() -> ExportService.export(ws, new ExportRequest(cancelledFile, ExportFormat.CSV,
                    base(ws), true, StandardCharsets.UTF_8, ',', '"', "", false, "Export", null, null),
                    null, () -> true)).isInstanceOf(ExportCancelledException.class);
            assertThat(cancelledFile).doesNotExist();

            SqlExecutionService.ExecutionResult exec = SqlExecutionService.execute(ws,
                    "SELECT id, name FROM data WHERE id <= 2", () -> false, null);
            ResultSource result = exec.results().get(0);
            try {
                FilterSet filters = FilterSet.empty().with("ID", ColumnFilter.active(
                        Map.of(ColumnFilter.keyOf(2), 2), false));
                ExportSource source = ExportSource.materialized(result, filters, List.of());
                Path resultFile = root.resolve("result.json");
                ExportService.ExportResult exported = ExportService.export(ws, new ExportRequest(resultFile,
                        ExportFormat.JSON, source, true, StandardCharsets.UTF_8, ',', '"', "", false, "Export",
                        null, null), null, () -> false);
                assertThat(exported.rowCount()).isEqualTo(1);
                assertThat(Files.readString(resultFile)).isEqualTo("[{\"ID\":2,\"NAME\":\"Bob, \\\"B\\\"\\nX\"}]");

                ExportSource selected = ExportSource.selected(
                        ExportSource.materialized(result, FilterSet.empty(), List.of()), new int[]{1});
                ExportService.TextExportResult selectedText = ExportService.exportText(ws,
                        new ExportRequest(null, ExportFormat.JSON, selected, true, StandardCharsets.UTF_8, ',', '"',
                                "", false, "Export", null, null), null, () -> false);
                assertThat(selectedText.rowCount()).isEqualTo(1);
                assertThat(selectedText.text()).isEqualTo("[{\"ID\":2,\"NAME\":\"Bob, \\\"B\\\"\\nX\"}]");
            } finally {
                result.close();
            }
        }
    }


    @Test
    void exportWritesTempFilePreservingExistingTargetAndQuotesEmptyStrings(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspaceWithData(locator, store)) {
            Path existing = root.resolve("existing.csv");
            Files.writeString(existing, "ORIGINAL CONTENT");
            assertThatThrownBy(() -> ExportService.export(ws, new ExportRequest(existing, ExportFormat.CSV,
                    base(ws), true, StandardCharsets.UTF_8, ',', '"', "", false, "Export", null, null),
                    null, () -> true)).isInstanceOf(ExportCancelledException.class);
            assertThat(Files.readString(existing)).isEqualTo("ORIGINAL CONTENT");

            // Empty string is quoted on CSV export and re-imports as '' while NULL stays NULL.
            Path csv = root.resolve("empty.csv");
            ExportService.export(ws, new ExportRequest(csv, ExportFormat.CSV, base(ws), true,
                    StandardCharsets.UTF_8, ',', '"', "", false, "Export", null, null), null, () -> false);
            String text = Files.readString(csv);
            assertThat(text).contains("3,Céline,0.00,true,2024-03-04,\"\"\n");
            assertThat(text).contains("1,Alice,1234.50,true,2024-01-02,\n");
            CsvAnalysis analysis = CsvAnalyzer.analyze(csv);
            CsvImportService.importCsv(ws, new CsvImportConfig(csv, StandardCharsets.UTF_8, ',', '"', false,
                    true, analysis.columns(), "EMPTY_ROUNDTRIP"), null, () -> false);
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT id, note FROM empty_roundtrip ORDER BY id")) {
                    rs.next();
                    assertThat(rs.getObject(2)).isNull();
                    rs.next();
                    assertThat(rs.getString(2)).isEqualTo("ok");
                    rs.next();
                    assertThat(rs.getString(2)).isEqualTo("");
                }
                return null;
            });

            // Formatted SQL export is rejected rather than producing invalid typed INSERTs.
            Path formattedSql = root.resolve("formatted.sql");
            assertThatThrownBy(() -> ExportService.export(ws, new ExportRequest(formattedSql, ExportFormat.SQL,
                    base(ws), true, StandardCharsets.UTF_8, ',', '"', "", true, "Export", null, null),
                    null, () -> false)).isInstanceOf(ExportException.class)
                    .hasMessageContaining("Formatted values");
            assertThat(formattedSql).doesNotExist();

            // JSON/SQL output is forced to UTF-8 even if another charset was requested.
            Path forcedJson = root.resolve("forced.json");
            ExportService.export(ws, new ExportRequest(forcedJson, ExportFormat.JSON, base(ws), true,
                    StandardCharsets.UTF_16, ',', '"', "", false, "Export", null, null), null, () -> false);
            assertThat(JsonTableReader.analyze(forcedJson, ImportFormat.JSON).headers())
                    .containsExactly("ID", "NAME", "AMOUNT", "ACTIVE", "D_DAY", "NOTE");
        }
    }

    @Test
    void exportsH2JsonColumnsAsJsonTextAndSanitizesXlsxSheetNames(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator);
             Workspace ws = Workspace.createInMemory(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE docs(id INT PRIMARY KEY, payload JSON)");
                    st.execute("INSERT INTO docs VALUES (1, JSON '{\"a\":1,\"name\":\"ü\"}')");
                }
                return null;
            });
            ExportSource source = ExportSource.baseTable(ws, ws.loadTable(new TableRef("PUBLIC", "DOCS")),
                    FilterSet.empty(), List.of());
            Path csv = root.resolve("jsoncol.csv");
            ExportService.export(ws, new ExportRequest(csv, ExportFormat.CSV, source, true,
                    StandardCharsets.UTF_8, ',', '"', "", false, "Export", null, null), null, () -> false);
            String text = Files.readString(csv);
            assertThat(text).contains("\"{\"\"a\"\":1,\"\"name\"\":\"\"ü\"\"}\"");
            assertThat(text).doesNotContain("ewAi");
            Path json = root.resolve("jsoncol.json");
            ExportService.export(ws, ExportRequest.of(json, ExportFormat.JSON, source), null, () -> false);
            assertThat(Files.readString(json)).contains("\"PAYLOAD\":\"{\\\"a\\\":1,\\\"name\\\":\\\"ü\\\"}\"");
            assertThat(JsonTableReader.analyze(json, ImportFormat.JSON).columns().get(1).type().sql())
                    .isEqualTo("VARCHAR");

            Path xlsx = root.resolve("sheet.xlsx");
            ExportService.export(ws, new ExportRequest(xlsx, ExportFormat.XLSX, source, true,
                    StandardCharsets.UTF_8, ',', '"', "", false, "Data/\\?*[]:\u0001'", null, null),
                    null, () -> false);
            List<String> sheets = XlsxTableReader.listSheets(xlsx);
            assertThat(sheets).hasSize(1);
            assertThat(sheets.get(0)).doesNotStartWith("'").doesNotEndWith("'")
                    .doesNotContain("/", "\\", "?", "*", "[", "]", ":", "\u0001");
        }
    }

    @Test
    void csvAppendValidatesMappingBigIntAndAutoMapAndDatePatterns(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspaceWithData(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE sink(big BIGINT, d DATE, t TIME, ts TIMESTAMP)");
                }
                return null;
            });
            Path csv = root.resolve("sink.csv");
            Files.writeString(csv, "big,d,t,ts\n5000000000,02.01.2024,10:11,02.01.2024 10:11\n");
            List<CsvColumnConfig> columns = List.of(
                    new CsvColumnConfig("big", CsvTypeSpec.parse("BIGINT"), ""),
                    new CsvColumnConfig("d", CsvTypeSpec.parse("DATE"), "dd.MM.uuuu"),
                    new CsvColumnConfig("t", CsvTypeSpec.parse("TIME"), "HH:mm"),
                    new CsvColumnConfig("ts", CsvTypeSpec.parse("TIMESTAMP"), "dd.MM.uuuu HH:mm"));
            CsvImportConfig config = new CsvImportConfig(csv, StandardCharsets.UTF_8, ',', '"', false, true,
                    columns, "SINK", true, List.of());
            CsvImportService.importCsv(ws, config, null, () -> false);
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT big, d, t, ts FROM sink")) {
                    rs.next();
                    assertThat(rs.getLong(1)).isEqualTo(5_000_000_000L);
                    assertThat(rs.getObject(2, java.time.LocalDate.class))
                            .isEqualTo(java.time.LocalDate.of(2024, 1, 2));
                    assertThat(rs.getObject(3, java.time.LocalTime.class))
                            .isEqualTo(java.time.LocalTime.of(10, 11));
                    assertThat(rs.getObject(4, java.time.LocalDateTime.class))
                            .isEqualTo(java.time.LocalDateTime.of(2024, 1, 2, 10, 11));
                }
                return null;
            });

            // Validation: unknown, duplicate, all-skipped, size mismatch mappings reject before insert.
            List<CsvColumnConfig> two = List.of(new CsvColumnConfig("x", CsvTypeSpec.parse("VARCHAR"), ""),
                    new CsvColumnConfig("y", CsvTypeSpec.parse("VARCHAR"), ""));
            Path tiny = root.resolve("tiny.csv");
            Files.writeString(tiny, "x,y\n1,2\n");
            assertThatThrownBy(() -> CsvImportService.importCsv(ws, new CsvImportConfig(tiny,
                    StandardCharsets.UTF_8, ',', '"', false, true, two, "SINK", true, List.of("NOPE", "")),
                    null, () -> false)).isInstanceOf(CsvImportException.class).hasMessageContaining("unknown target");
            assertThatThrownBy(() -> CsvImportService.importCsv(ws, new CsvImportConfig(tiny,
                    StandardCharsets.UTF_8, ',', '"', false, true, two, "SINK", true, List.of("BIG", "big")),
                    null, () -> false)).isInstanceOf(CsvImportException.class).hasMessageContaining("more than once");
            assertThatThrownBy(() -> CsvImportService.importCsv(ws, new CsvImportConfig(tiny,
                    StandardCharsets.UTF_8, ',', '"', false, true, two, "SINK", true, List.of("", "")),
                    null, () -> false)).isInstanceOf(CsvImportException.class).hasMessageContaining("At least one");
            assertThatThrownBy(() -> CsvImportService.importCsv(ws, new CsvImportConfig(tiny,
                    StandardCharsets.UTF_8, ',', '"', false, true, two, "SINK", true, List.of("BIG")),
                    null, () -> false)).isInstanceOf(CsvImportException.class).hasMessageContaining("match");
            assertThat(rowCount(ws, "SINK")).isEqualTo(1);
        }
    }

    @Test
    void xlsxHandles1904DatesTimeOnlyAndCancellation(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator)) {
            Path xlsx = root.resolve("dates1904.xlsx");
            java.time.LocalDate day = java.time.LocalDate.of(2024, 1, 2);
            try (XSSFWorkbook wb = new XSSFWorkbook(); OutputStream out = Files.newOutputStream(xlsx)) {
                wb.getCTWorkbook().addNewWorkbookPr().setDate1904(true);
                Sheet sheet = wb.createSheet("Dates");
                org.apache.poi.ss.usermodel.CellStyle dateStyle = wb.createCellStyle();
                dateStyle.setDataFormat(wb.createDataFormat().getFormat("yyyy-mm-dd"));
                org.apache.poi.ss.usermodel.CellStyle timeStyle = wb.createCellStyle();
                timeStyle.setDataFormat(wb.createDataFormat().getFormat("hh:mm:ss"));
                Row header = sheet.createRow(0);
                header.createCell(0).setCellValue("d");
                header.createCell(1).setCellValue("t");
                Row row = sheet.createRow(1);
                org.apache.poi.ss.usermodel.Cell dateCell = row.createCell(0);
                dateCell.setCellValue(org.apache.poi.ss.usermodel.DateUtil.getExcelDate(day, true));
                dateCell.setCellStyle(dateStyle);
                org.apache.poi.ss.usermodel.Cell timeCell = row.createCell(1);
                timeCell.setCellValue(0.5);
                timeCell.setCellStyle(timeStyle);
                wb.write(out);
            }
            TabularAnalysis analysis = XlsxTableReader.analyze(xlsx, ImportFormat.XLSX, 0, null);
            assertThat(analysis.previewRows().get(0).get(0).value()).isEqualTo("2024-01-02");
            assertThat(analysis.previewRows().get(0).get(1).value()).isEqualTo("12:00");
            assertThat(analysis.columns()).extracting(c -> c.type().sql())
                    .containsExactly("DATE", "TIME");

            // Cancellation during streaming/analysis surfaces as cancellation, not an empty sheet.
            AtomicBoolean cancel = new AtomicBoolean(true);
            assertThatThrownBy(() -> XlsxTableReader.analyze(xlsx, ImportFormat.XLSX, 0, null, cancel::get))
                    .isInstanceOf(CsvImportCancelledException.class);
            Path corrupt = root.resolve("corrupt.xlsx");
            Files.writeString(corrupt, "not a zip");
            assertThatThrownBy(() -> XlsxTableReader.listSheets(corrupt)).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> XlsxTableReader.analyze(corrupt, ImportFormat.XLSX, 0, null))
                    .isInstanceOf(IOException.class);
        }
    }

    @Test
    void jsonHandlesBomEmptyMalformedTrailingAndMixedRoots(@TempDir Path root) throws Exception {
        Path bom = root.resolve("bom.json");
        Files.write(bom, new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF, '[', '{', '"', 'a', '"', ':',
                '1', '}', ']'});
        TabularAnalysis analysis = JsonTableReader.analyze(bom, ImportFormat.JSON);
        assertThat(analysis.columns().get(0).name()).isEqualTo("a");
        assertThat(analysis.columns().get(0).type().sql()).isEqualTo("BIGINT");

        Path empty = root.resolve("empty.json");
        Files.writeString(empty, "[]");
        assertThatThrownBy(() -> JsonTableReader.analyze(empty, ImportFormat.JSON))
                .isInstanceOf(IOException.class);
        Path blank = root.resolve("blank.json");
        Files.writeString(blank, "  ");
        assertThatThrownBy(() -> JsonTableReader.analyze(blank, ImportFormat.JSON))
                .isInstanceOf(IOException.class);
        Path trailing = root.resolve("trailing.json");
        Files.writeString(trailing, "[{\"a\":1}] garbage");
        assertThatThrownBy(() -> JsonTableReader.analyze(trailing, ImportFormat.JSON))
                .isInstanceOf(IOException.class);
        Path bad = root.resolve("bad.json");
        Files.writeString(bad, "[{\"a\":1}, 5]");
        assertThatThrownBy(() -> JsonTableReader.analyze(bad, ImportFormat.JSON))
                .isInstanceOf(IOException.class);
        Path mixed = root.resolve("mixed.ndjson");
        Files.writeString(mixed, "{\"a\":1}\n\"scalar\"\n");
        assertThatThrownBy(() -> JsonTableReader.scanKeys(mixed))
                .isInstanceOf(IOException.class);
        AtomicBoolean cancel = new AtomicBoolean(true);
        assertThatThrownBy(() -> JsonTableReader.analyze(bom, ImportFormat.JSON, cancel::get))
                .isInstanceOf(CsvImportCancelledException.class);
    }

    @Test
    void nonEmptyNullTextIsQuotedForLiteralStringsAndElapsedTimeSheetFormatsImportAsTime(@TempDir Path root)
            throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator);
             Workspace ws = Workspace.createInMemory(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE nulls(id INT, v VARCHAR(20))");
                    st.execute("INSERT INTO nulls VALUES (1, 'NULL')");
                    st.execute("INSERT INTO nulls VALUES (2, NULL)");
                }
                return null;
            });
            ExportSource source = ExportSource.baseTable(ws, ws.loadTable(new TableRef("PUBLIC", "NULLS")),
                    FilterSet.empty(), List.of());
            Path csv = root.resolve("nulls.csv");
            ExportService.export(ws, new ExportRequest(csv, ExportFormat.CSV, source, true,
                    StandardCharsets.UTF_8, ',', '"', "NULL", false, "Export", null, null), null, () -> false);
            assertThat(Files.readString(csv)).isEqualTo("ID,V\n1,\"NULL\"\n2,NULL\n");

            // Elapsed-time formats like [h]:mm classify as time, not dates.
            Path xlsx = root.resolve("elapsed.xlsx");
            try (XSSFWorkbook wb = new XSSFWorkbook(); OutputStream out = Files.newOutputStream(xlsx)) {
                Sheet sheet = wb.createSheet("T");
                org.apache.poi.ss.usermodel.CellStyle style = wb.createCellStyle();
                style.setDataFormat(wb.createDataFormat().getFormat("[h]:mm"));
                Row header = sheet.createRow(0);
                header.createCell(0).setCellValue("elapsed");
                Row row = sheet.createRow(1);
                org.apache.poi.ss.usermodel.Cell cell = row.createCell(0);
                cell.setCellValue(1.5);
                cell.setCellStyle(style);
                wb.write(out);
            }
            TabularAnalysis elapsed = XlsxTableReader.analyze(xlsx, ImportFormat.XLSX, 0, null);
            assertThat(elapsed.columns()).extracting(c -> c.type().sql()).containsExactly("TIME");
            assertThat(elapsed.previewRows().get(0).get(0).value()).doesNotStartWith("1899");

            // Cancellation during JSON key scan and XLSX streaming aborts import and drops the table.
            Path json = root.resolve("cancel.json");
            Files.writeString(json, "[{\"a\":1},{\"a\":2}]");
            TabularAnalysis ja = JsonTableReader.analyze(json, ImportFormat.JSON);
            assertThatThrownBy(() -> TabularImportService.importTable(ws,
                    new TabularImportConfig(json, ImportFormat.JSON, -1, false, ja.columns(), "CANCELLED_JSON"),
                    null, () -> true)).isInstanceOf(CsvImportCancelledException.class);
            assertThat(ws.listTables()).extracting(TableRef::name).doesNotContain("CANCELLED_JSON");
            TabularAnalysis xa = XlsxTableReader.analyze(xlsx, ImportFormat.XLSX, 0, null);
            assertThatThrownBy(() -> TabularImportService.importTable(ws,
                    new TabularImportConfig(xlsx, ImportFormat.XLSX, 0, true, xa.columns(), "CANCELLED_XLSX"),
                    null, () -> true)).isInstanceOf(CsvImportCancelledException.class);
            assertThat(ws.listTables()).extracting(TableRef::name).doesNotContain("CANCELLED_XLSX");
        }
    }

    @Test
    void sqlImportMarksDirtyOnPartialFailureAndHandlesDestructiveStatements(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator);
             Workspace ws = Workspace.createInMemory(locator, store)) {
            long genBefore = ws.generation();
            SqlImportService.ImportResult partial = SqlImportService.execute(ws,
                    "CREATE TABLE p1(id INT PRIMARY KEY); INSERT INTO p1 VALUES (1); INSERT INTO p1 VALUES (1);",
                    null, () -> false);
            assertThat(partial.success()).isFalse();
            assertThat(partial.partialState()).isTrue();
            assertThat(ws.isDirty()).isTrue();
            assertThat(ws.generation()).isGreaterThan(genBefore);
            assertThat(rowCount(ws, "P1")).isZero();

            // SHUTDOWN succeeds through recovery, retaining data.
            SqlImportService.ImportResult shutdown = SqlImportService.execute(ws,
                    "CREATE TABLE s1(id INT); INSERT INTO s1 VALUES (7); SHUTDOWN;", null, () -> false);
            assertThat(shutdown.success()).isTrue();
            assertThat(shutdown.recovery().reopenedAfterShutdown()).isTrue();
            assertThat(rowCount(ws, "S1")).isEqualTo(1);

            // Dropped internal metadata is recreated/restored.
            SqlImportService.ImportResult metadata = SqlImportService.execute(ws,
                    "DROP TABLE _JTABULAR_SETTINGS_;", null, () -> false);
            assertThat(metadata.success()).isTrue();
            assertThat(metadata.recovery().metadataRecreated()).isTrue();
            ws.withConnection(c -> {
                assertThat(net.weichware.jtable.storage.MetadataSchema.hasAllTables(c)).isTrue();
                return null;
            });

            // DROP ALL OBJECTS DELETE FILES recreates the workspace file.
            SqlImportService.ImportResult recreate = SqlImportService.execute(ws,
                    "DROP ALL OBJECTS DELETE FILES;", null, () -> false);
            assertThat(recreate.success()).isTrue();
            assertThat(recreate.recovery().recreatedWorkspace()).isTrue();
            assertThat(ws.listTables()).isEmpty();
            ws.withConnection(c -> {
                assertThat(net.weichware.jtable.storage.MetadataSchema.hasAllTables(c)).isTrue();
                return null;
            });
        }
    }

    @Test
    void sqlImportCancellationInterruptsActiveStatementAndExplainAnalyzeMarksDirty(@TempDir Path root)
            throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator);
             Workspace ws = Workspace.createInMemory(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE e(id INT)");
                    st.execute("INSERT INTO e VALUES (1)");
                }
                return null;
            });
            long before = ws.generation();
            SqlImportService.ImportResult explain = SqlImportService.execute(ws,
                    "EXPLAIN ANALYZE UPDATE e SET id = 2 WHERE id = 1", null, () -> false);
            assertThat(explain.success()).isTrue();
            assertThat(ws.isDirty()).isTrue();
            assertThat(ws.generation()).isGreaterThan(before);

            AtomicBoolean cancel = new AtomicBoolean(false);
            SqlImportService.ImportResult[] result = new SqlImportService.ImportResult[1];
            Thread worker = new Thread(() -> {
                result[0] = SqlImportService.execute(ws,
                        "SELECT COUNT(*) FROM SYSTEM_RANGE(1, 1000000) a, SYSTEM_RANGE(1, 1000000) b",
                        null, cancel::get);
            }, "jt-sql-import-test");
            long started = System.nanoTime();
            worker.start();
            Thread.sleep(150);
            cancel.set(true);
            worker.join(10_000);
            assertThat(worker.isAlive()).isFalse();
            long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
            assertThat(result[0]).isNotNull();
            assertThat(result[0].success()).isFalse();
            assertThat(result[0].errorMessage()).containsIgnoringCase("cancel");
            assertThat(elapsedMs).isLessThan(8_000L);
        }
    }

    @Test
    void appContextAsyncOperationsRestoreBusyStateAndPartialStateBlocking(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        net.weichware.jtable.app.AppContext context = net.weichware.jtable.app.AppContext.start(locator);
        try {
            Path out = root.resolve("ctx.csv");
            java.util.concurrent.atomic.AtomicReference<String> error = new java.util.concurrent.atomic.AtomicReference<>();
            java.util.concurrent.CountDownLatch exportDone = new java.util.concurrent.CountDownLatch(1);
            context.workspace().withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE t(a INT, b VARCHAR(20))");
                    st.execute("INSERT INTO t VALUES (1, 'x')");
                }
                return null;
            });
            context.exportAsync(ExportRequest.of(out, ExportFormat.CSV,
                    ExportSource.baseTable(context.workspace(),
                            context.workspace().loadTable(new TableRef("PUBLIC", "T")), FilterSet.empty(),
                            List.of())), () -> false, null, exportDone::countDown,
                    e -> { error.set(e); exportDone.countDown(); });
            assertThat(exportDone.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            org.junit.jupiter.api.Assertions.assertNull(error.get());
            org.junit.jupiter.api.Assertions.assertFalse(context.isLifecycleBusy());
            assertThat(Files.readString(out)).startsWith("A,B\n1,x\n");
            assertThat(context.workspace().isDirty()).isFalse();

            // Failed tabular import restores busy state and leaves workspace clean.
            Path badTable = root.resolve("bad_target.json");
            Files.writeString(badTable, "[{\"a\":1}]");
            TabularAnalysis badAnalysis = JsonTableReader.analyze(badTable, ImportFormat.JSON);
            java.util.concurrent.CountDownLatch badDone = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.atomic.AtomicReference<String> badError = new java.util.concurrent.atomic.AtomicReference<>();
            context.importTableAsync(new TabularImportConfig(badTable, ImportFormat.JSON, -1, false,
                    badAnalysis.columns(), "T"), () -> false, null, badDone::countDown,
                    e -> { badError.set(e); badDone.countDown(); });
            assertThat(badDone.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(badError.get()).contains("already exists");
            org.junit.jupiter.api.Assertions.assertFalse(context.isLifecycleBusy());

            // Successful structured import with null progress callback works without an EDT NPE.
            Path goodJson = root.resolve("good.json");
            Files.writeString(goodJson, "[{\"x\":1},{\"x\":2}]");
            TabularAnalysis goodAnalysis = JsonTableReader.analyze(goodJson, ImportFormat.JSON);
            java.util.concurrent.CountDownLatch goodDone = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.atomic.AtomicReference<String> goodError = new java.util.concurrent.atomic.AtomicReference<>();
            context.importTableAsync(new TabularImportConfig(goodJson, ImportFormat.JSON, -1, false,
                    goodAnalysis.columns(), "GOOD_IMPORTED"), () -> false, null, goodDone::countDown,
                    e -> { goodError.set(e); goodDone.countDown(); });
            assertThat(goodDone.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            org.junit.jupiter.api.Assertions.assertNull(goodError.get());
            org.junit.jupiter.api.Assertions.assertFalse(context.isLifecycleBusy());
            assertThat(context.workspace().listTables()).extracting(TableRef::name).contains("GOOD_IMPORTED");

            // Partial SQL failure sets blocking state and dirty workspace; resolving clears blocking.
            java.util.concurrent.CountDownLatch sqlDone = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.atomic.AtomicReference<SqlImportService.ImportResult> sqlResult =
                    new java.util.concurrent.atomic.AtomicReference<>();
            Path script = root.resolve("partial.sql");
            Files.writeString(script, "CREATE TABLE q(id INT PRIMARY KEY); INSERT INTO q VALUES (1); "
                    + "INSERT INTO q VALUES (1);");
            context.importSqlAsync(script, () -> false, null, result -> {
                sqlResult.set(result);
                sqlDone.countDown();
            }, e -> sqlDone.countDown());
            assertThat(sqlDone.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(sqlResult.get()).isNotNull();
            assertThat(sqlResult.get().partialState()).isTrue();
            assertThat(context.isSqlImportPartialStateBlocking()).isTrue();
            assertThat(context.workspace().isDirty()).isTrue();
            org.junit.jupiter.api.Assertions.assertFalse(context.isLifecycleBusy());
            context.resolveSqlImportPartialState();
            assertThat(context.isSqlImportPartialStateBlocking()).isFalse();
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void exportsSelectedRowsAndRendersTextExportsInMemory(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspaceWithData(locator, store)) {
            ExportSource selected = ExportSource.selected(base(ws), new int[]{2, 0, 2});
            ExportService.TextExportResult csv = ExportService.exportText(ws,
                    new ExportRequest(null, ExportFormat.CSV, selected, true, StandardCharsets.UTF_8, ',', '"',
                            "NULL", false, "Export", null, DisplayFormats.defaults()), null, () -> false);
            assertThat(csv.rowCount()).isEqualTo(2);
            assertThat(csv.text()).startsWith("ID,NAME,AMOUNT,ACTIVE,D_DAY,NOTE\n")
                    .contains("1,Alice,1234.50,true,2024-01-02,NULL\n")
                    .contains("3,Céline,0.00,true,2024-03-04,\"\"\n")
                    .doesNotContain("Bob");
            assertThat(csv.text().lines().count()).isEqualTo(3);

            // Selection uses the source's streaming order (here sorted descending by ID).
            ExportSource sorted = ExportSource.selected(ExportSource.baseTable(ws, meta(ws), FilterSet.empty(),
                    List.of(new SortKey("ID", SortDirection.DESC))), new int[]{0, 2});
            ExportService.TextExportResult tsv = ExportService.exportText(ws,
                    new ExportRequest(null, ExportFormat.TSV, sorted, false, StandardCharsets.UTF_8, '\t', '"',
                            "", false, "Export", null, null), null, () -> false);
            assertThat(tsv.text()).isEqualTo("3\tCéline\t0.00\ttrue\t2024-03-04\t\"\"\n"
                    + "1\tAlice\t1234.50\ttrue\t2024-01-02\t\n");

            ExportService.TextExportResult json = ExportService.exportText(ws,
                    new ExportRequest(null, ExportFormat.JSON, selected, true, StandardCharsets.UTF_8, ',', '"',
                            "", false, "Export", null, null), null, () -> false);
            assertThat(json.text()).startsWith("[").contains("\"ID\":1").contains("\"ID\":3")
                    .doesNotContain("\"ID\":2");
            ExportService.TextExportResult ndjson = ExportService.exportText(ws,
                    new ExportRequest(null, ExportFormat.NDJSON, selected, false, StandardCharsets.UTF_8, ',', '"',
                            "", false, "Export", null, null), null, () -> false);
            assertThat(ndjson.text().lines().count()).isEqualTo(2);
            ExportService.TextExportResult sql = ExportService.exportText(ws,
                    new ExportRequest(null, ExportFormat.SQL, selected, true, StandardCharsets.UTF_8, ',', '"',
                            "", false, "Export", null, null), null, () -> false);
            assertThat(sql.text()).contains("CREATE TABLE \"DATA\"").contains("-- jtabular SQL export")
                    .contains("INSERT INTO \"DATA\"").doesNotContain("Bob");

            assertThatThrownBy(() -> ExportService.exportText(ws,
                    new ExportRequest(null, ExportFormat.XLSX, selected, true, StandardCharsets.UTF_8, ',', '"',
                            "", false, "Export", null, null), null, () -> false))
                    .isInstanceOf(ExportException.class).hasMessageContaining("XLSX");

            // An empty selection produces only the optional header.
            ExportService.TextExportResult empty = ExportService.exportText(ws,
                    new ExportRequest(null, ExportFormat.CSV, ExportSource.selected(base(ws), new int[0]), true,
                            StandardCharsets.UTF_8, ',', '"', "", false, "Export", null, null), null, () -> false);
            assertThat(empty.rowCount()).isZero();
            assertThat(empty.text()).isEqualTo("ID,NAME,AMOUNT,ACTIVE,D_DAY,NOTE\n");
        }
    }

    @Test
    void selectedRowsApplyToRawAndCurrentSourcesIndependently(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspaceWithData(locator, store)) {
            FilterSet filters = FilterSet.empty().with("ID", ColumnFilter.active(
                    Map.of(ColumnFilter.keyOf(1), 1, ColumnFilter.keyOf(3), 3), false));
            ExportSource current = ExportSource.baseTable(ws, meta(ws), filters,
                    List.of(new SortKey("ID", SortDirection.DESC)));
            ExportSource raw = base(ws);

            // Display order is 3, 1. Selecting display row 1 identifies record 1, and the raw
            // target emits it in raw order rather than using the display ordinal.
            ExportSource selectedRaw = ExportSource.selected(current, raw, new int[]{1});
            ExportService.TextExportResult result = ExportService.exportText(ws,
                    new ExportRequest(null, ExportFormat.CSV, selectedRaw, false, StandardCharsets.UTF_8,
                            ',', '"', "", false, "Export", null, null), null, () -> false);
            assertThat(result.rowCount()).isEqualTo(1);
            assertThat(result.text()).startsWith("1,Alice,").doesNotContain("Céline").doesNotContain("Bob");

            // Both selected records follow the target's raw order (1 before 3), regardless of
            // their reverse order in the filtered/sorted display source.
            ExportSource both = ExportSource.selected(current, raw, new int[]{0, 1});
            ExportService.TextExportResult rawOrder = ExportService.exportText(ws,
                    new ExportRequest(null, ExportFormat.CSV, both, false, StandardCharsets.UTF_8,
                            ',', '"', "", false, "Export", null, null), null, () -> false);
            assertThat(rawOrder.rowCount()).isEqualTo(2);
            assertThat(rawOrder.text().indexOf("1,Alice")).isLessThan(rawOrder.text().indexOf("3,Céline"));

            // Duplicate rows are matched by value with occurrence counts, not by a set of values.
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE dups(v INT)");
                    st.execute("INSERT INTO dups VALUES (7), (7), (9)");
                    return null;
                }
            });
            ExportSource dupCurrent = ExportSource.baseTable(ws, ws.loadTable(new TableRef("PUBLIC", "DUPS")),
                    FilterSet.empty(), List.of(new SortKey("V", SortDirection.ASC)));
            ExportSource dupRaw = ExportSource.baseTable(ws, ws.loadTable(new TableRef("PUBLIC", "DUPS")),
                    FilterSet.empty(), List.of());
            ExportService.TextExportResult oneDuplicate = ExportService.exportText(ws,
                    new ExportRequest(null, ExportFormat.CSV,
                            ExportSource.selected(dupCurrent, dupRaw, new int[]{0}), false,
                            StandardCharsets.UTF_8, ',', '"', "", false, "Export", null, null),
                    null, () -> false);
            assertThat(oneDuplicate.rowCount()).isEqualTo(1);
            assertThat(oneDuplicate.text()).isEqualTo("7\n");
        }
    }

    @Test
    void delimitedExportsSupportNulDelimiterAndSelectableLineEndings(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspaceWithData(locator, store)) {
            ExportRequest nulRequest = new ExportRequest(null, ExportFormat.CSV, base(ws), true,
                    StandardCharsets.UTF_8, '\0', '"', "NULL", false, "Export", null, null,
                    ExportLineEnding.LF);
            ExportService.TextExportResult nulText = ExportService.exportText(ws, nulRequest, null, () -> false);
            assertThat(nulText.rowCount()).isEqualTo(3);
            assertThat(nulText.text()).startsWith("ID\u0000NAME\u0000AMOUNT\u0000ACTIVE\u0000D_DAY\u0000NOTE\n");
            assertThat(nulText.text()).contains("1\u0000Alice\u00001234.50\u0000true\u00002024-01-02\u0000NULL\n");

            ExportRequest crlfRequest = new ExportRequest(null, ExportFormat.CSV, base(ws), true,
                    StandardCharsets.UTF_8, ',', '"', "NULL", false, "Export", null, null,
                    ExportLineEnding.CRLF);
            ExportService.TextExportResult crlfText = ExportService.exportText(ws, crlfRequest, null, () -> false);
            assertThat(crlfText.text()).contains("ID,NAME,AMOUNT,ACTIVE,D_DAY,NOTE\r\n");
            assertThat(crlfText.text()).contains("1,Alice,1234.50,true,2024-01-02,NULL\r\n");
            // Embedded field newlines keep their original form; only record terminators change.
            assertThat(crlfText.text()).contains("\"Bob, \"\"B\"\"\nX\",-3.25,false,2024-02-03,ok\r\n");
            assertThat(crlfText.text()).endsWith("3,Céline,0.00,true,2024-03-04,\"\"\r\n");

            Path file = root.resolve("windows.csv");
            ExportService.export(ws, new ExportRequest(file, ExportFormat.CSV, base(ws), true,
                    StandardCharsets.UTF_8, ';', '"', "", false, "Export", null, null,
                    ExportLineEnding.CRLF), null, () -> false);
            assertThat(Files.readString(file)).startsWith("ID;NAME;AMOUNT;ACTIVE;D_DAY;NOTE\r\n")
                    .doesNotContain("NOTE\n");
        }
    }

    private static long rowCount(Workspace ws, String table) {
        return ws.withConnection(c -> {
            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM \"" + table + "\"")) {
                rs.next();
                return rs.getLong(1);
            }
        });
    }
}
