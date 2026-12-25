package net.weichware.jtable.ui;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.io.CsvColumnConfig;
import net.weichware.jtable.io.CsvImportException;
import net.weichware.jtable.io.CsvTypeSpec;
import net.weichware.jtable.io.ImportFormat;
import net.weichware.jtable.io.TabularAnalysis;
import net.weichware.jtable.io.TabularImportConfig;
import net.weichware.jtable.io.TabularImportService;
import net.weichware.jtable.io.XlsxImportSettingsStore;
import net.weichware.jtable.io.XlsxTableReader;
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
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class XlsxImportHistoryTest {

    private static Path workbook(Path dir) throws Exception {
        Path file = dir.resolve("history.xlsx");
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
            h2.createCell(1).setCellValue("qty");
            Row r2 = second.createRow(1);
            r2.createCell(0).setCellValue("x");
            r2.createCell(1).setCellValue(5);
            try (OutputStream out = Files.newOutputStream(file)) {
                book.write(out);
            }
        }
        return file;
    }

    @Test
    void recordsPerSheetHistoryOnlyAfterSuccessfulBatch(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        Path file = workbook(root);
        TabularAnalysis first = XlsxTableReader.analyze(file, ImportFormat.XLSX, 0, null);
        TabularAnalysis second = XlsxTableReader.analyze(file, ImportFormat.XLSX, 1, null);
        try (SettingsStore store = new SettingsStore(locator);
             Workspace ws = Workspace.createInMemory(locator, store)) {
            store.initialize();
            XlsxImportModel model = new XlsxImportModel(file, List.of("First", "Second"), List.of());
            model.applyAnalysis(0, first);
            model.applyAnalysis(1, second);
            model.setSettingsName(0, "PresetA");
            model.setSettingsName(1, "PresetB");
            model.setTargetTableName(0, "hist_first");
            model.setTargetTableName(1, "hist_second");
            assertThat(model.validationError()).isNull();
            List<XlsxImportHistory.Entry> entries = XlsxImportHistory.entriesFor(model);
            assertThat(entries).hasSize(2);
            assertThat(entries.get(0).sheetName()).isEqualTo("First");
            assertThat(entries.get(0).settingsName()).isEqualTo("PresetA");
            assertThat(entries.get(1).settings().targetTableName()).isEqualTo("hist_second");

            List<TabularImportConfig> configs = model.buildConfigs();
            List<CsvColumnConfig> badColumns = List.of(
                    new CsvColumnConfig("code", CsvTypeSpec.parse("INTEGER"), ""),
                    new CsvColumnConfig("qty", CsvTypeSpec.parse("BIGINT"), ""));
            TabularImportConfig badSecond = new TabularImportConfig(file, ImportFormat.XLSX, 1, true,
                    badColumns, "hist_second");
            assertThatThrownBy(() -> TabularImportService.importWorkbook(ws,
                    List.of(configs.get(0), badSecond), null, () -> false))
                    .isInstanceOf(CsvImportException.class);
            assertThat(ws.listTables()).isEmpty();
            // The wizard records history only from its success callback, so a failed batch leaves none.
            assertThat(XlsxImportSettingsStore.history(store, file, "First")).isEmpty();
            assertThat(XlsxImportSettingsStore.history(store, file, "Second")).isEmpty();

            TabularImportService.WorkbookImportResult result = TabularImportService.importWorkbook(ws,
                    configs, null, () -> false);
            assertThat(result.sheetCount()).isEqualTo(2);
            XlsxImportHistory.record(store, file, entries);
            List<XlsxImportSettingsStore.HistoryEntry> firstHistory =
                    XlsxImportSettingsStore.history(store, file, "First");
            List<XlsxImportSettingsStore.HistoryEntry> secondHistory =
                    XlsxImportSettingsStore.history(store, file, "Second");
            assertThat(firstHistory).hasSize(1);
            assertThat(firstHistory.get(0).name()).isEqualTo("PresetA");
            assertThat(firstHistory.get(0).settings().targetTableName()).isEqualTo("hist_first");
            assertThat(firstHistory.get(0).settings().columns()).hasSize(2);
            assertThat(secondHistory).hasSize(1);
            assertThat(secondHistory.get(0).name()).isEqualTo("PresetB");
            assertThat(secondHistory.get(0).settings().targetTableName()).isEqualTo("hist_second");
            assertThat(ws.listTables()).extracting(TableRef::name)
                    .containsExactlyInAnyOrder("hist_first", "hist_second");
        }
    }
}
