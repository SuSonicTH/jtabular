package net.weichware.jtable.io;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.Workspace;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkbookImportTest {

    private static Path workbook(Path dir) throws Exception {
        Path file = dir.resolve("book.xlsx");
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            Sheet first = book.createSheet("First");
            Row h1 = first.createRow(0);
            h1.createCell(0).setCellValue("id");
            h1.createCell(1).setCellValue("name");
            Row r1 = first.createRow(1);
            r1.createCell(0).setCellValue(1);
            r1.createCell(1).setCellValue("Alice");
            Row r2 = first.createRow(2);
            r2.createCell(0).setCellValue(2);
            r2.createCell(1).setCellValue("Bob");

            Sheet second = book.createSheet("Second");
            Row h2 = second.createRow(0);
            h2.createCell(0).setCellValue("code");
            h2.createCell(1).setCellValue("qty");
            Row r3 = second.createRow(1);
            r3.createCell(0).setCellValue("x");
            r3.createCell(1).setCellValue(5);
            Row r4 = second.createRow(2);
            r4.createCell(0).setCellValue("y");
            r4.createCell(1).setCellValue(7);
            try (OutputStream out = Files.newOutputStream(file)) {
                book.write(out);
            }
        }
        return file;
    }

    private static TabularImportConfig config(Path file, int sheetIndex, String target) throws Exception {
        TabularAnalysis analysis = XlsxTableReader.analyze(file, ImportFormat.XLSX, sheetIndex, null);
        return new TabularImportConfig(file, ImportFormat.XLSX, sheetIndex, true, analysis.columns(), target);
    }

    private static long rowCount(Workspace ws, String table) {
        long[] count = {0};
        ws.withConnection(c -> {
            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM \"" + table + "\"")) {
                rs.next();
                count[0] = rs.getLong(1);
            }
            return null;
        });
        return count[0];
    }

    @Test
    void importsMultipleSheetsWithTablesColumnsRowsAndProgress(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        Path file = workbook(root);
        try (SettingsStore store = new SettingsStore(locator);
             Workspace ws = Workspace.createInMemory(locator, store)) {
            store.initialize();
            List<TabularImportConfig> configs = List.of(
                    config(file, 0, "FIRST_IMPORT"),
                    config(file, 1, "SECOND_IMPORT"));
            List<String> progress = new ArrayList<>();
            TabularImportService.WorkbookImportResult result = TabularImportService.importWorkbook(ws,
                    configs, (sheetIndex, sheetCount, tableName, sheetRows, totalRows) ->
                    progress.add(sheetIndex + "/" + sheetCount + ":" + tableName + ":" + totalRows),
                    () -> false);
            assertThat(result.sheetCount()).isEqualTo(2);
            assertThat(result.totalRows()).isEqualTo(4);
            assertThat(result.sheets()).extracting(CsvImportService.ImportResult::tableName)
                    .containsExactly("FIRST_IMPORT", "SECOND_IMPORT");
            assertThat(result.sheets()).extracting(CsvImportService.ImportResult::rowCount)
                    .containsExactly(2L, 2L);
            assertThat(rowCount(ws, "FIRST_IMPORT")).isEqualTo(2);
            assertThat(rowCount(ws, "SECOND_IMPORT")).isEqualTo(2);
            assertThat(ws.listTables()).extracting(TableRef::name)
                    .contains("FIRST_IMPORT", "SECOND_IMPORT");
            assertThat(ws.isDirty()).isTrue();
            assertThat(progress).anyMatch(p -> p.startsWith("0/2:FIRST_IMPORT:"))
                    .anyMatch(p -> p.startsWith("1/2:SECOND_IMPORT:"));
            assertThat(progress.get(progress.size() - 1)).endsWith(":4");
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT ID, NAME FROM SECOND_IMPORT "
                             + "JOIN FIRST_IMPORT ON 1=0 WHERE 1=0")) {
                    assertThat(rs.next()).isFalse();
                }
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT CODE, QTY FROM SECOND_IMPORT ORDER BY CODE")) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getString(1)).isEqualTo("x");
                    assertThat(rs.getInt(2)).isEqualTo(5);
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getString(1)).isEqualTo("y");
                    assertThat(rs.getInt(2)).isEqualTo(7);
                }
                return null;
            });
        }
    }

    @Test
    void rejectsDuplicateTargetNamesDifferingOnlyByCaseBeforeCreation(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        Path file = workbook(root);
        try (SettingsStore store = new SettingsStore(locator);
             Workspace ws = Workspace.createInMemory(locator, store)) {
            store.initialize();
            List<TabularImportConfig> configs = List.of(
                    config(file, 0, "Same_Target"),
                    config(file, 1, "SAME_TARGET"));
            assertThatThrownBy(() -> TabularImportService.importWorkbook(ws, configs, null, () -> false))
                    .isInstanceOf(CsvImportException.class).hasMessageContaining("Duplicate")
                    .hasMessageContaining("SAME_TARGET");
            assertThat(ws.listTables()).isEmpty();
            assertThat(ws.isMemory()).isTrue();
            assertThat(ws.isDirty()).isFalse();
        }
    }

    @Test
    void laterSheetFailureDropsAllCreatedTablesAndKeepsExistingTables(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        Path file = workbook(root);
        try (SettingsStore store = new SettingsStore(locator);
             Workspace ws = Workspace.createInMemory(locator, store)) {
            store.initialize();
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE KEEP_ME(id INT)");
                    st.execute("INSERT INTO KEEP_ME VALUES (42)");
                }
                return null;
            });
            TabularAnalysis second = XlsxTableReader.analyze(file, ImportFormat.XLSX, 1, null);
            List<CsvColumnConfig> forced = new ArrayList<>();
            forced.add(new CsvColumnConfig("code", CsvTypeSpec.parse("INTEGER"), ""));
            forced.add(second.columns().get(1));
            List<TabularImportConfig> configs = List.of(
                    config(file, 0, "BATCH_OK"),
                    new TabularImportConfig(file, ImportFormat.XLSX, 1, true, forced, "BATCH_BAD"));
            assertThatThrownBy(() -> TabularImportService.importWorkbook(ws, configs, null, () -> false))
                    .isInstanceOf(CsvImportException.class)
                    .hasMessageContaining("Sheet \"Second\"")
                    .hasMessageContaining("BATCH_BAD");
            assertThat(ws.listTables()).extracting(TableRef::name).containsExactly("KEEP_ME");
            assertThat(rowCount(ws, "KEEP_ME")).isEqualTo(1);
            assertThat(ws.isDirty()).isFalse();
        }
    }

    @Test
    void cancellationAfterFirstSheetCleansAllCreatedTables(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        Path file = workbook(root);
        try (SettingsStore store = new SettingsStore(locator);
             Workspace ws = Workspace.createInMemory(locator, store)) {
            store.initialize();
            List<TabularImportConfig> configs = List.of(
                    config(file, 0, "CANCEL_FIRST"),
                    config(file, 1, "CANCEL_SECOND"));
            AtomicBoolean cancelled = new AtomicBoolean();
            assertThatThrownBy(() -> TabularImportService.importWorkbook(ws, configs,
                    (sheetIndex, sheetCount, tableName, sheetRows, totalRows) -> {
                        if (sheetIndex == 1) {
                            cancelled.set(true);
                        }
                    }, cancelled::get))
                    .isInstanceOf(CsvImportCancelledException.class);
            assertThat(ws.listTables()).extracting(TableRef::name)
                    .doesNotContain("CANCEL_FIRST", "CANCEL_SECOND");
            assertThat(ws.isDirty()).isFalse();
        }
    }

    @Test
    void emptyConfigListIsRejected(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator);
             Workspace ws = Workspace.createInMemory(locator, store)) {
            store.initialize();
            assertThatThrownBy(() -> TabularImportService.importWorkbook(ws, List.of(), null, () -> false))
                    .isInstanceOf(CsvImportException.class).hasMessageContaining("At least one sheet");
        }
    }
}
