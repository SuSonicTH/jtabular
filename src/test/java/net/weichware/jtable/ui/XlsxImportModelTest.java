package net.weichware.jtable.ui;

import net.weichware.jtable.io.CsvColumnConfig;
import net.weichware.jtable.io.CsvField;
import net.weichware.jtable.io.CsvTypeSpec;
import net.weichware.jtable.io.ImportFormat;
import net.weichware.jtable.io.TabularAnalysis;
import net.weichware.jtable.io.TabularImportConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class XlsxImportModelTest {

    private static Path workbookFile(Path root) throws Exception {
        Path file = root.resolve("book.xlsx");
        if (!Files.exists(file)) {
            Files.write(file, new byte[]{1, 2, 3});
        }
        return file;
    }

    private static TabularAnalysis analysis(Path file, int sheetIndex, String sheetName, String... columnNames) {
        List<CsvColumnConfig> columns = new java.util.ArrayList<>();
        for (String name : columnNames) {
            columns.add(new CsvColumnConfig(name, CsvTypeSpec.parse("VARCHAR"), ""));
        }
        List<List<CsvField>> preview = List.of(List.of(new CsvField("a", false)));
        return new TabularAnalysis(file, ImportFormat.XLSX, StandardCharsets.UTF_8, true,
                List.of(columnNames), List.of(columnNames), columns, preview,
                List.of("First", "Second"), sheetIndex);
    }

    @Test
    void defaultTargetsAreSanitizedUniqueAgainstExistingAndOtherSelectedSheets(@TempDir Path root) throws Exception {
        Path file = workbookFile(root);
        XlsxImportModel model = new XlsxImportModel(file, List.of("First", "Second"),
                List.of("BOOK_FIRST", "Existing"));
        assertThat(model.sheet(0).targetTableName()).isEqualTo("book_First_2");
        assertThat(model.sheet(1).targetTableName()).isEqualTo("book_Second");

        XlsxImportModel duplicates = new XlsxImportModel(file, List.of("Data", "data"), List.of());
        assertThat(duplicates.sheet(0).targetTableName()).isEqualTo("book_Data");
        assertThat(duplicates.sheet(1).targetTableName()).isEqualTo("book_data_2");

        // Unchecking the first selected sheet frees its default target for the other selected sheet.
        duplicates.setSelected(0, false);
        assertThat(duplicates.sheet(1).targetTableName()).isEqualTo("book_data");
        duplicates.setSelected(0, true);
        assertThat(duplicates.sheet(0).targetTableName()).isEqualTo("book_Data");
        assertThat(duplicates.sheet(1).targetTableName()).isEqualTo("book_data_2");
    }

    @Test
    void perSheetStateIsPreservedAcrossSwitchesAndBuildsConfigs(@TempDir Path root) throws Exception {
        Path file = workbookFile(root);
        XlsxImportModel model = new XlsxImportModel(file, List.of("First", "Second"), List.of());
        model.applyAnalysis(0, analysis(file, 0, "First", "id", "name"));
        model.applyAnalysis(1, analysis(file, 1, "Second", "code", "qty"));
        model.updateColumns(0, List.of(
                new CsvColumnConfig("id", CsvTypeSpec.parse("BIGINT"), "").withPrimaryKey(true),
                new CsvColumnConfig("customer", CsvTypeSpec.parse("VARCHAR"), "")));
        model.setHasHeader(0, false);
        model.setTargetTableName(0, "custom_first");
        model.setSettingsName(0, "Preset A");
        model.setTargetTableName(1, "custom_second");
        model.setCurrentIndex(1);
        model.updateColumns(1, List.of(
                new CsvColumnConfig("code", CsvTypeSpec.parse("VARCHAR"), ""),
                new CsvColumnConfig("quantity", CsvTypeSpec.parse("INTEGER"), "")));
        model.setCurrentIndex(0);
        assertThat(model.currentSheet().sheetName()).isEqualTo("First");
        assertThat(model.sheet(0).columns()).extracting(CsvColumnConfig::name)
                .containsExactly("id", "customer");
        assertThat(model.sheet(0).hasHeader()).isFalse();
        assertThat(model.sheet(0).targetTableName()).isEqualTo("custom_first");
        assertThat(model.sheet(0).settingsName()).isEqualTo("Preset A");
        assertThat(model.sheet(1).columns()).extracting(CsvColumnConfig::name)
                .containsExactly("code", "quantity");
        assertThat(model.sheet(1).hasHeader()).isTrue();
        assertThat(model.sheet(1).targetTableName()).isEqualTo("custom_second");

        assertThat(model.validationError()).isNull();
        List<TabularImportConfig> configs = model.buildConfigs();
        assertThat(configs).hasSize(2);
        assertThat(configs.get(0).sheetIndex()).isEqualTo(0);
        assertThat(configs.get(0).hasHeader()).isFalse();
        assertThat(configs.get(0).targetTableName()).isEqualTo("custom_first");
        assertThat(configs.get(1).sheetIndex()).isEqualTo(1);
        assertThat(configs.get(1).columns()).extracting(CsvColumnConfig::name)
                .containsExactly("code", "quantity");
    }

    @Test
    void validationReportsPerSheetErrorsTargetsAndInvalidSheets(@TempDir Path root) throws Exception {
        Path file = workbookFile(root);
        XlsxImportModel model = new XlsxImportModel(file, List.of("First", "Empty"), List.of("EXISTING"));
        assertThat(model.validationError()).contains("First").contains("not been analyzed");

        model.applyAnalysis(0, analysis(file, 0, "First", "id"));
        model.applyAnalysis(1, analysis(file, 1, "Empty", "x"));
        assertThat(model.validationError()).isNull();

        // Duplicate target names case-insensitively.
        model.setTargetTableName(0, "Same");
        model.setTargetTableName(1, "SAME");
        assertThat(model.validationError()).contains("Duplicate target table name").contains("SAME");

        // Existing PUBLIC table (case-insensitive).
        model.setTargetTableName(1, "existing");
        assertThat(model.validationError()).contains("already exists").contains("existing");

        // Reserved / blank targets.
        model.setTargetTableName(1, "_jtabular_meta");
        assertThat(model.validationError()).contains("reserved");
        model.setTargetTableName(1, "   ");
        assertThat(model.validationError()).contains("target table name is required");
        model.setTargetTableName(1, "valid_two");
        assertThat(model.validationError()).isNull();

        // Invalid column list (duplicate column names).
        model.updateColumns(0, List.of(
                new CsvColumnConfig("id", CsvTypeSpec.parse("BIGINT"), ""),
                new CsvColumnConfig("ID", CsvTypeSpec.parse("BIGINT"), "")));
        assertThat(model.validationError()).contains("First").contains("duplicate column");
        model.updateColumns(0, List.of(new CsvColumnConfig("id", CsvTypeSpec.parse("BIGINT"), "")));
        assertThat(model.validationError()).isNull();

        // Analysis error is reported for the sheet and the sheet can be unchecked.
        model.applyAnalysis(1, null);
        model.markAnalysisError(1, "XLSX sheet is empty: " + file);
        assertThat(model.validationError()).contains("Empty").contains("empty");
        assertThat(model.sheet(1).analysis()).isNull();
        assertThat(model.sheet(1).columns()).isEmpty();
        model.setSelected(1, false);
        assertThat(model.validationError()).isNull();
        assertThat(model.sheet(1).statusText()).contains("empty");

        // Empty selection rejected.
        model.setSelected(0, false);
        assertThat(model.validationError()).contains("Select at least one sheet");
    }
}
