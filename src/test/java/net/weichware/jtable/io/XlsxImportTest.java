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
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class XlsxImportTest {

    private static Path workbook(Path dir) throws Exception {
        Path file = dir.resolve("book.xlsx");
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            Sheet first = book.createSheet("First");
            Row h1 = first.createRow(0);
            h1.createCell(0).setCellValue("id");
            h1.createCell(1).setCellValue("name");
            h1.createCell(2).setCellValue("note");
            Row r1 = first.createRow(1);
            r1.createCell(0).setBlank();
            r1.createCell(1).setCellValue("Alice");
            r1.createCell(2).setCellValue("a");
            Row r2 = first.createRow(2);
            r2.createCell(0).setBlank();
            r2.createCell(1).setCellValue("Bob");
            r2.createCell(2).setBlank();

            Sheet second = book.createSheet("Second");
            Row h2 = second.createRow(0);
            h2.createCell(0).setCellValue("code");
            h2.createCell(1).setCellValue("qty");
            Row r3 = second.createRow(1);
            r3.createCell(0).setCellValue("x");
            r3.createCell(1).setCellValue(5);
            try (OutputStream out = Files.newOutputStream(file)) {
                book.write(out);
            }
        }
        return file;
    }

    private static List<CsvColumnConfig> constrainedColumns() {
        return List.of(
                new CsvColumnConfig("id", CsvTypeSpec.parse("INTEGER"), "").withConstraints(false, true, true),
                new CsvColumnConfig("name", CsvTypeSpec.parse("VARCHAR(30)"), "").withConstraints(false, false, false),
                new CsvColumnConfig("note", CsvTypeSpec.parse("VARCHAR(30)"), "").withConstraints(true, false, false));
    }

    @Test
    void settingsStoreKeysHistoryPerFileAndSheetAndPersistsPresets(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        Path file = root.resolve("book.xlsx");
        Path other = root.resolve("other.xlsx");
        XlsxImportSettingsStore.XlsxImportSettings first = new XlsxImportSettingsStore.XlsxImportSettings(
                true, constrainedColumns(), "first_target");
        XlsxImportSettingsStore.XlsxImportSettings second = new XlsxImportSettingsStore.XlsxImportSettings(
                false, List.of(new CsvColumnConfig("code", CsvTypeSpec.parse("VARCHAR(10)"), "")),
                "second_target");
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            assertThat(XlsxImportSettingsStore.listPresets(store)).isEmpty();
            XlsxImportSettingsStore.savePreset(store, "Orders", first);
            XlsxImportSettingsStore.savePreset(store, "orders", second);
            assertThat(XlsxImportSettingsStore.listPresets(store)).extracting(
                    XlsxImportSettingsStore.SavedPreset::name).containsExactly("orders");
            assertThat(XlsxImportSettingsStore.findPreset(store, "ORDERS").orElseThrow().settings())
                    .isEqualTo(second);
            assertThat(XlsxImportSettingsStore.findPreset(store, "missing")).isEmpty();

            XlsxImportSettingsStore.recordApplied(store, file, "First", "Orders", first);
            XlsxImportSettingsStore.recordApplied(store, file, "First", "Orders", first);
            List<XlsxImportSettingsStore.HistoryEntry> firstHistory =
                    XlsxImportSettingsStore.history(store, file, "First");
            assertThat(firstHistory).hasSize(1);
            assertThat(firstHistory.get(0).settings()).isEqualTo(first);
            assertThat(firstHistory.get(0).name()).isEqualTo("Orders");

            XlsxImportSettingsStore.recordApplied(store, file, "Second", "", second);
            assertThat(XlsxImportSettingsStore.history(store, file, "First")).hasSize(1);
            assertThat(XlsxImportSettingsStore.history(store, file, "Second")).hasSize(1);
            assertThat(XlsxImportSettingsStore.history(store, other, "First")).isEmpty();
            // History is keyed by workbook filename and sheet, so moving the file keeps suggestions.
            Path moved = root.resolve("copy").resolve("book.xlsx");
            assertThat(XlsxImportSettingsStore.history(store, moved, "First")).hasSize(1);
        }
        try (SettingsStore reopened = new SettingsStore(locator)) {
            reopened.initialize();
            assertThat(XlsxImportSettingsStore.listPresets(reopened)).hasSize(1);
            assertThat(XlsxImportSettingsStore.history(reopened, file, "First")).hasSize(1);
            assertThat(XlsxImportSettingsStore.history(reopened, file, "Second")).hasSize(1);
        }
    }

    @Test
    void importsXlsxWithNullablePrimaryKeyAndGeneratedIdentity(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        Path file = workbook(root);
        try (SettingsStore store = new SettingsStore(locator);
             Workspace ws = Workspace.createInMemory(locator, store)) {
            store.initialize();
            TabularImportConfig config = new TabularImportConfig(file, ImportFormat.XLSX, 0, true,
                    constrainedColumns(), "PEOPLE");
            TabularImportService.validateConfig(ws, config);
            CsvImportService.ImportResult result = TabularImportService.importTable(ws, config, null, () -> false);
            assertThat(result.rowCount()).isEqualTo(2);
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT id, name, note FROM PEOPLE ORDER BY id")) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getInt(1)).isEqualTo(1);
                    assertThat(rs.getString(2)).isEqualTo("Alice");
                    assertThat(rs.getString(3)).isEqualTo("a");
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getInt(1)).isEqualTo(2);
                    assertThat(rs.getString(2)).isEqualTo("Bob");
                    assertThat(rs.getString(3)).isNull();
                    return null;
                }
            });
            assertThat(ws.loadTable(new TableRef("PUBLIC", "PEOPLE")).columns())
                    .anyMatch(c -> c.name().equalsIgnoreCase("id") && c.primaryKey())
                    .anyMatch(c -> c.name().equalsIgnoreCase("name") && !c.nullable())
                    .anyMatch(c -> c.name().equalsIgnoreCase("note") && c.nullable());
        }
    }

    @Test
    void rejectNonNullViolationRollsBackAndValidatesColumns(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        Path file = workbook(root);
        try (SettingsStore store = new SettingsStore(locator);
             Workspace ws = Workspace.createInMemory(locator, store)) {
            store.initialize();
            List<CsvColumnConfig> invalid = List.of(
                    new CsvColumnConfig("id", CsvTypeSpec.parse("INTEGER"), "").withIdentity(true),
                    new CsvColumnConfig("ID", CsvTypeSpec.parse("INTEGER"), ""));
            assertThatThrownBy(() -> TabularImportService.validateConfig(ws,
                    new TabularImportConfig(file, ImportFormat.XLSX, 0, true, invalid, "DUP")))
                    .isInstanceOf(CsvImportException.class).hasMessageContaining("duplicate");

            // "Alice" cannot be converted to INTEGER, so the table creation must be rolled back.
            List<CsvColumnConfig> forced = List.of(
                    new CsvColumnConfig("id", CsvTypeSpec.parse("INTEGER"), "").withConstraints(false, true, true),
                    new CsvColumnConfig("name", CsvTypeSpec.parse("INTEGER"), "").withConstraints(false, false, false),
                    new CsvColumnConfig("note", CsvTypeSpec.parse("VARCHAR(30)"), "").withConstraints(true, false, false));
            assertThatThrownBy(() -> TabularImportService.importTable(ws,
                    new TabularImportConfig(file, ImportFormat.XLSX, 0, true, forced, "PEOPLE_FAIL"),
                    null, () -> false))
                    .isInstanceOf(CsvImportException.class);
            assertThat(ws.listTables()).extracting(TableRef::name).doesNotContain("PEOPLE_FAIL");
        }
    }
}
