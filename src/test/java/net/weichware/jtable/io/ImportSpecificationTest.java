package net.weichware.jtable.io;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.SettingsStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ImportSpecificationTest {

    private static CsvImportConfig csv(Path file, String target) {
        return new CsvImportConfig(file, StandardCharsets.UTF_8, ';', '"', false, true,
                List.of(new CsvColumnConfig("id", CsvTypeSpec.parse("INTEGER"), "")),
                target, false, List.of("id"), true, false, false, new CsvNumberFormat('.', ','));
    }

    @Test
    void savesOneJsonFilePerSpecificationWithPatternsAndSeparateHistory(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        Path input = root.resolve("Bank_2026-01.csv");
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            CsvImportSettingsStore.savePreset(store, "Bank export",
                    List.of("bank_????-??.csv", "*_export.csv"), csv(input, "bank"));
            Path spec = locator.configDir().resolve("formats/csv/Bank export.json");
            assertThat(spec).exists();
            assertThat(Files.readString(spec))
                    .contains("\"schemaVersion\" : 1")
                    .contains("\"format\" : \"csv\"")
                    .contains("\"name\" : \"Bank export\"")
                    .contains("\"filePatterns\"")
                    .contains("\"bank_????-??.csv\"")
                    .contains("\"settings\"");
            assertThat(locator.configDir().resolve("settings.db.mv.db")).doesNotExist();

            CsvImportConfig second = csv(input, "bank_v2");
            CsvImportSettingsStore.savePreset(store, "Monthly", List.of("bank_*.csv"), second);
            assertThat(CsvImportSettingsStore.listPresets(store))
                    .extracting(CsvImportSettingsStore.SavedPreset::name)
                    .containsExactly("Bank export", "Monthly");

            CsvImportSettingsStore.recordApplied(store, input, "Bank export", csv(input, "bank"));
            assertThat(locator.configDir().resolve("state/import-history/csv")).isDirectory();
            assertThat(locator.configDir().resolve("settings.json").toString())
                    .doesNotContain("recordApplied");
            assertThat(Files.readString(locator.configDir().resolve("settings.json")))
                    .doesNotContain("Bank export", "bank_2026");
        }
    }

    @Test
    void suggestsHistoryThenPatternMatchesRankedDeduplicatedAndNeverApplies(@TempDir Path root) {
        ConfigLocator locator = TestSupport.locator(root);
        Path input = root.resolve("BANK_2026-01.CSV");
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            CsvImportSettingsStore.savePreset(store, "Generic", List.of("*.csv"), csv(input, "generic"));
            CsvImportSettingsStore.savePreset(store, "Monthly", List.of("bank_????-??.csv"),
                    csv(input, "monthly"));
            CsvImportSettingsStore.savePreset(store, "Exact", List.of("bank_2026-01.csv"),
                    csv(input, "exact"));
            CsvImportSettingsStore.savePreset(store, "Empty", List.of(), csv(input, "empty"));
            CsvImportSettingsStore.savePreset(store, "Other", List.of("sales_*.xlsx"),
                    csv(input, "other"));
            CsvImportSettingsStore.recordApplied(store, input, "Monthly", csv(input, "monthly"));

            List<CsvImportSettingsStore.Suggestion> suggestions =
                    CsvImportSettingsStore.suggestions(store, input);
            assertThat(suggestions).extracting(CsvImportSettingsStore.Suggestion::name)
                    .containsExactly("Monthly", "Exact", "Generic");
            assertThat(suggestions.get(0).fromHistory()).isTrue();
            assertThat(suggestions.get(0).matchedPatterns()).containsExactly("bank_????-??.csv");
            assertThat(suggestions.get(1).fromHistory()).isFalse();
            assertThat(suggestions.get(1).matchedPatterns()).containsExactly("bank_2026-01.csv");
            // Listing suggestions is side-effect free.
            assertThat(CsvImportSettingsStore.history(store, input)).hasSize(1);
        }
    }

    @Test
    void updatedPresetWithAnOldHistoryEntryIsStillProposed(@TempDir Path root) {
        ConfigLocator locator = TestSupport.locator(root);
        Path input = root.resolve("bank_2026-01.csv");
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            CsvImportSettingsStore.recordApplied(store, input, "Monthly", csv(input, "old"));
            CsvImportSettingsStore.savePreset(store, "Monthly", List.of("bank_*.csv"), csv(input, "new"));
            List<CsvImportSettingsStore.Suggestion> suggestions =
                    CsvImportSettingsStore.suggestions(store, input);
            assertThat(suggestions).hasSize(2);
            assertThat(suggestions.get(0).fromHistory()).isTrue();
            assertThat(suggestions.get(0).settings().targetTableName()).isEqualTo("old");
            assertThat(suggestions.get(0).matchedPatterns()).isEmpty();
            assertThat(suggestions.get(1).fromHistory()).isFalse();
            assertThat(suggestions.get(1).settings().targetTableName()).isEqualTo("new");
            assertThat(suggestions.get(1).matchedPatterns()).containsExactly("bank_*.csv");
        }
    }

    @Test
    void backupOnlyImportSpecIsListedAndDeleteRemovesBothCopies(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        Path input = root.resolve("bank.csv");
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            CsvImportSettingsStore.savePreset(store, "Bank", List.of("bank*.csv"), csv(input, "bank"));
            Path spec = locator.configDir().resolve("formats/csv/Bank.json");
            Path backup = spec.resolveSibling("Bank.json.bak");
            Files.move(spec, backup);
            assertThat(CsvImportSettingsStore.listPresets(store))
                    .extracting(CsvImportSettingsStore.SavedPreset::name).containsExactly("Bank");
            assertThat(CsvImportSettingsStore.suggestions(store, input))
                    .extracting(CsvImportSettingsStore.Suggestion::name).containsExactly("Bank");

            Files.copy(backup, spec);
            assertThat(CsvImportSettingsStore.listPresets(store)).hasSize(1);
            CsvImportSettingsStore.deletePreset(store, "Bank");
            assertThat(spec).doesNotExist();
            assertThat(backup).doesNotExist();
            assertThat(CsvImportSettingsStore.listPresets(store)).isEmpty();
        }
    }

    @Test
    void xlsxUsesTheSameLayoutAndMatchesWorkbookFilenameIndependentOfSheet(@TempDir Path root) {
        ConfigLocator locator = TestSupport.locator(root);
        Path input = root.resolve("Monthly Report.xlsx");
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            var settings = new XlsxImportSettingsStore.XlsxImportSettings(true,
                    List.of(new CsvColumnConfig("id", CsvTypeSpec.parse("INTEGER"), "")), "monthly");
            XlsxImportSettingsStore.savePreset(store, "Monthly", List.of("monthly*.xlsx", "*.xlsx"), settings);
            assertThat(locator.configDir().resolve("formats/xlsx/Monthly.json")).exists();
            XlsxImportSettingsStore.recordApplied(store, input, "Sheet1", "Monthly", settings);
            assertThat(XlsxImportSettingsStore.history(store, input, "Sheet2")).isEmpty();
            assertThat(XlsxImportSettingsStore.suggestions(store, input, "Sheet2"))
                    .extracting(XlsxImportSettingsStore.Suggestion::name).containsExactly("Monthly");
            assertThat(XlsxImportSettingsStore.suggestions(store, root.resolve("Other.csv"), "Sheet1")).isEmpty();
        }
    }

    @Test
    void rejectsUnsafeSettingNamesAndInvalidPatterns() {
        assertThat(ImportSettingNames.validate("  Bank export  ")).isEqualTo("Bank export");
        for (String invalid : List.of("", " ", "CON", "nul.txt", "a/b", "a\\b", "bad:name", "trailing.", ".hidden", "star*")) {
            assertThatThrownBy(() -> ImportSettingNames.validate(invalid)).as(invalid)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> ImportSettingNames.validate("x".repeat(201)))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(FilenamePatterns.normalize(Arrays.asList(" *.csv ", "*.csv", "bank_??.csv")))
                .containsExactly("*.csv", "bank_??.csv");
        for (String invalid : List.of("", "dir/*.csv", "dir\\*.csv", "bad\npattern")) {
            assertThatThrownBy(() -> FilenamePatterns.normalize(List.of(invalid))).as(invalid)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> FilenamePatterns.normalize(
                java.util.stream.IntStream.range(0, 33).mapToObj(i -> "p" + i).toList()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void globMatchesWholeFilenameCaseInsensitivelyAndTreatsOtherCharactersLiterally() {
        assertThat(FilenamePatterns.matches("*.csv", "Data.CSV")).isTrue();
        assertThat(FilenamePatterns.matches("bank_??.csv", "BANK_01.csv")).isTrue();
        assertThat(FilenamePatterns.matches("bank_??.csv", "bank_1.csv")).isFalse();
        assertThat(FilenamePatterns.matches("*.csv", "nested/data.csv")).isFalse();
        assertThat(FilenamePatterns.matches("[abc].csv", "[abc].csv")).isTrue();
        assertThat(FilenamePatterns.matches("a*b*c", "a-very-long--b--c")).isTrue();
        assertThat(FilenamePatterns.matches("a*b*c", "a-very-long--b--d")).isFalse();
        assertThat(FilenamePatterns.specificity("bank.csv")).isGreaterThan(FilenamePatterns.specificity("bank*.csv"));
        assertThat(FilenamePatterns.specificity("bank*.csv")).isGreaterThan(FilenamePatterns.specificity("*.csv"));
    }

    @Test
    void invalidOnDiskPatternDoesNotBroadenMatchingOrHideValidSiblings(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            Path directory = locator.configDir().resolve("formats/csv");
            Files.createDirectories(directory);
            Files.writeString(directory.resolve("bad.json"), """
                    {"schemaVersion":1,"format":"csv","name":"Bad","filePatterns":["../*"],
                     "settings":{"charset":"UTF-8","delimiter":";","quote":"\\"","columns":[]}}
                    """);
            Files.writeString(directory.resolve("broken.json"), "{not json");
            assertThatThrownBy(() -> CsvImportSettingsStore.savePreset(store, "broken", List.of("*.csv"),
                    csv(root.resolve("a.csv"), "broken")))
                    .isInstanceOf(SettingsStore.SettingsException.class)
                    .hasMessageContaining("Cannot overwrite");
            assertThat(Files.readString(directory.resolve("broken.json"))).isEqualTo("{not json");
            assertThat(CsvImportSettingsStore.listPresets(store)).isEmpty();
            assertThat(store.drainReadWarning()).isPresent();

            ImportSpecificationProbe.writeSpec(directory.resolve("Good.json"), "Good", List.of("*.csv"));
            CsvImportSettingsStore.savePreset(store, "Good", List.of("*.csv"),
                    csv(root.resolve("a.csv"), "good"));
            assertThat(CsvImportSettingsStore.listPresets(store))
                    .extracting(CsvImportSettingsStore.SavedPreset::name).containsExactly("Good");
            assertThat(CsvImportSettingsStore.suggestions(store, root.resolve("a.csv")))
                    .extracting(CsvImportSettingsStore.Suggestion::name).containsExactly("Good");
        }
    }

    /** Tiny helper to prove one malformed file does not prevent loading valid siblings. */
    private static final class ImportSpecificationProbe {
        static void writeSpec(Path target, String name, List<String> patterns) throws Exception {
            StringBuilder array = new StringBuilder();
            for (String pattern : patterns) {
                if (!array.isEmpty()) {
                    array.append(',');
                }
                array.append('"').append(pattern).append('"');
            }
            Files.writeString(target, "{\"schemaVersion\":1,\"format\":\"csv\",\"name\":\"" + name
                    + "\",\"filePatterns\":[" + array + "],\"settings\":{\"charset\":\"UTF-8\","
                    + "\"delimiter\":\";\",\"quote\":\"\\\"\",\"columns\":[]}}");
        }
    }
}
