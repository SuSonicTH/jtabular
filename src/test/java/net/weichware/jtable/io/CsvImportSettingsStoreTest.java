package net.weichware.jtable.io;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.SettingsStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CsvImportSettingsStoreTest {

    @Test
    void namedPresetsAndPerFileHistoryPersistInSettingsDb(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        Path file = root.resolve("orders.csv");
        Path other = root.resolve("other.csv");
        CsvImportConfig config = new CsvImportConfig(file, StandardCharsets.ISO_8859_1, ';', '\'', true,
                false, List.of(
                new CsvColumnConfig("id", CsvTypeSpec.parse("INTEGER"), "")
                        .withConstraints(false, true, true),
                new CsvColumnConfig("code", CsvTypeSpec.parse("VARCHAR(40)"), "")
                        .withConstraints(false, true, false),
                new CsvColumnConfig("amount", CsvTypeSpec.parse("DECIMAL(37,11)"), "")
                        .withConstraints(true, false, false),
                new CsvColumnConfig("day", CsvTypeSpec.parse("DATE"), "dd.MM.uuuu")),
                "orders_target", true, List.of("id", "code", "amount", "day"),
                false, true, true, new CsvNumberFormat(',', '.'));

        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            CsvImportSettingsStore.savePreset(store, "Orders", config);
            assertThat(CsvImportSettingsStore.listPresets(store)).extracting(
                    CsvImportSettingsStore.SavedPreset::name).containsExactly("Orders");
            CsvImportSettingsStore.SavedPreset preset =
                    CsvImportSettingsStore.findPreset(store, "orders").orElseThrow();
            assertPresetSettings(preset.settings(), config);

            // Replacing a preset is case-insensitive.
            CsvImportConfig changed = withTarget(config, "orders_target_v2");
            CsvImportSettingsStore.savePreset(store, "orders", changed);
            assertThat(CsvImportSettingsStore.listPresets(store)).extracting(
                    CsvImportSettingsStore.SavedPreset::name).containsExactly("orders");
            assertThat(CsvImportSettingsStore.findPreset(store, "ORDERS").orElseThrow()
                    .settings().targetTableName()).isEqualTo("orders_target_v2");

            // Recording the same applied configuration updates instead of duplicating history.
            CsvImportSettingsStore.recordApplied(store, file, "Orders", config);
            CsvImportSettingsStore.recordApplied(store, file, "Orders", config);
            List<CsvImportSettingsStore.HistoryEntry> history =
                    CsvImportSettingsStore.history(store, file);
            assertThat(history).hasSize(1);
            assertThat(history.get(0).name()).isEqualTo("Orders");
            assertThat(history.get(0).settings()).isEqualTo(config);

            CsvImportSettingsStore.recordApplied(store, file, "", changed);
            history = CsvImportSettingsStore.history(store, file);
            assertThat(history).hasSize(2);
            assertThat(history.get(0).settings().targetTableName()).isEqualTo("orders_target_v2");
            assertThat(CsvImportSettingsStore.history(store, other)).isEmpty();
        }

        try (SettingsStore reopened = new SettingsStore(locator)) {
            reopened.initialize();
            assertThat(CsvImportSettingsStore.listPresets(reopened)).hasSize(1);
            assertThat(CsvImportSettingsStore.history(reopened, file)).hasSize(2);
        }
    }

    private static CsvImportConfig withTarget(CsvImportConfig config, String target) {
        return new CsvImportConfig(config.file(), config.charset(), config.delimiter(), config.quote(),
                config.backslashEscape(), config.hasHeader(), config.columns(), target, config.append(),
                config.targetColumns(), config.trimHeader(), config.trimColumns(), config.uppercaseSnake(),
                config.numberFormat());
    }

    private static void assertPresetSettings(CsvImportConfig actual, CsvImportConfig expected) {
        assertThat(actual.charset()).isEqualTo(expected.charset());
        assertThat(actual.delimiter()).isEqualTo(expected.delimiter());
        assertThat(actual.quote()).isEqualTo(expected.quote());
        assertThat(actual.backslashEscape()).isEqualTo(expected.backslashEscape());
        assertThat(actual.hasHeader()).isEqualTo(expected.hasHeader());
        assertThat(actual.trimHeader()).isEqualTo(expected.trimHeader());
        assertThat(actual.trimColumns()).isEqualTo(expected.trimColumns());
        assertThat(actual.uppercaseSnake()).isEqualTo(expected.uppercaseSnake());
        assertThat(actual.numberFormat()).isEqualTo(expected.numberFormat());
        assertThat(actual.targetTableName()).isEqualTo(expected.targetTableName());
        assertThat(actual.append()).isEqualTo(expected.append());
        assertThat(actual.targetColumns()).isEqualTo(expected.targetColumns());
        assertThat(actual.columns()).isEqualTo(expected.columns());
    }
}
