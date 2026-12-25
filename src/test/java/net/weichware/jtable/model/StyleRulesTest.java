package net.weichware.jtable.model;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.config.ColumnDisplay;
import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.DisplayDefaults;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.config.GlobalSettings;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.storage.FileSettings;
import net.weichware.jtable.storage.MetadataSchema;
import net.weichware.jtable.storage.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class StyleRulesTest {

    private static ColumnMeta column(String name, DataCategory category) {
        String type = switch (category) {
            case INTEGER -> "INTEGER";
            case DECIMAL -> "DECIMAL";
            case FLOAT -> "DOUBLE PRECISION";
            case BOOLEAN -> "BOOLEAN";
            case TEXT -> "VARCHAR";
            case DATE -> "DATE";
            case TIME -> "TIME";
            case TIMESTAMP -> "TIMESTAMP";
            case TIMESTAMP_TZ -> "TIMESTAMP WITH TIME ZONE";
            case BINARY -> "VARBINARY";
            case LOB -> "CLOB";
            case JSON -> "JSON";
            case OTHER -> "OTHER";
        };
        int jdbc = switch (category) {
            case INTEGER -> Types.INTEGER;
            case DECIMAL -> Types.DECIMAL;
            case FLOAT -> Types.DOUBLE;
            case BOOLEAN -> Types.BOOLEAN;
            case DATE -> Types.DATE;
            case TIME -> Types.TIME;
            case TIMESTAMP -> Types.TIMESTAMP;
            case TIMESTAMP_TZ -> Types.TIMESTAMP_WITH_TIMEZONE;
            default -> Types.VARCHAR;
        };
        return new ColumnMeta(name, jdbc, type, 30, 2, true, 1, null, false, 0, false, false, category);
    }

    private static StyleRule rule(int ordinal, String column, String op, String l1, String l2,
                                  Integer fg, Integer bg, Boolean bold, Boolean italic) {
        return new StyleRule("TABLE", "T", ordinal, column, op, l1, l2, fg, bg, bold, italic);
    }

    @Test
    void evaluatorComparesTypedValuesAndNullsAndFirstMatchWins() {
        ColumnMeta intCol = column("N", DataCategory.INTEGER);
        ColumnMeta decCol = column("D", DataCategory.DECIMAL);
        ColumnMeta floatCol = column("F", DataCategory.FLOAT);
        ColumnMeta boolCol = column("B", DataCategory.BOOLEAN);
        ColumnMeta textCol = column("S", DataCategory.TEXT);
        ColumnMeta dateCol = column("DAY", DataCategory.DATE);
        ColumnMeta timeCol = column("TIME", DataCategory.TIME);
        ColumnMeta tsCol = column("TS", DataCategory.TIMESTAMP);
        ColumnMeta tzCol = column("TZ", DataCategory.TIMESTAMP_TZ);
        DisplayFormats formats = DisplayFormats.defaults();

        assertThat(StyleRuleEvaluator.matches(rule(0, "N", "EQ", "5", null, 1, null, null, null),
                intCol, 5, formats)).isTrue();
        assertThat(StyleRuleEvaluator.matches(rule(0, "N", "EQ", "5", null, 1, null, null, null),
                intCol, 4L, formats)).isFalse();
        assertThat(StyleRuleEvaluator.matches(rule(0, "N", "NE", "5", null, 1, null, null, null),
                intCol, 4, formats)).isTrue();
        assertThat(StyleRuleEvaluator.matches(rule(0, "N", "GT", "5", null, 1, null, null, null),
                intCol, 6, formats)).isTrue();
        assertThat(StyleRuleEvaluator.matches(rule(0, "N", "GE", "5", null, 1, null, null, null),
                intCol, 5, formats)).isTrue();
        assertThat(StyleRuleEvaluator.matches(rule(0, "N", "LT", "5", null, 1, null, null, null),
                intCol, 4, formats)).isTrue();
        assertThat(StyleRuleEvaluator.matches(rule(0, "N", "LE", "5", null, 1, null, null, null),
                intCol, 5, formats)).isTrue();
        assertThat(StyleRuleEvaluator.matches(rule(0, "N", "BETWEEN", "2", "4", 1, null, null, null),
                intCol, 4, formats)).isTrue();
        assertThat(StyleRuleEvaluator.matches(rule(0, "N", "BETWEEN", "2", "4", 1, null, null, null),
                intCol, 5, formats)).isFalse();

        // BigDecimal equality is scale-insensitive; doubles compare numerically.
        assertThat(StyleRuleEvaluator.matches(rule(0, "D", "EQ", "1.0", null, 1, null, null, null),
                decCol, new BigDecimal("1.00"), formats)).isTrue();
        assertThat(StyleRuleEvaluator.matches(rule(0, "F", "GT", "1.5", null, 1, null, null, null),
                floatCol, 2.25, formats)).isTrue();
        assertThat(StyleRuleEvaluator.matches(rule(0, "B", "EQ", "yes", null, 1, null, null, null),
                boolCol, true, formats)).isTrue();
        assertThat(StyleRuleEvaluator.matches(rule(0, "B", "NE", "false", null, 1, null, null, null),
                boolCol, true, formats)).isTrue();

        // Strings compare as-is, case-sensitively; CONTAINS/STARTS_WITH use displayed string form.
        assertThat(StyleRuleEvaluator.matches(rule(0, "S", "EQ", "Abc", null, 1, null, null, null),
                textCol, "Abc", formats)).isTrue();
        assertThat(StyleRuleEvaluator.matches(rule(0, "S", "EQ", "abc", null, 1, null, null, null),
                textCol, "Abc", formats)).isFalse();
        assertThat(StyleRuleEvaluator.matches(rule(0, "S", "GT", "b", null, 1, null, null, null),
                textCol, "a", formats)).isFalse();
        assertThat(StyleRuleEvaluator.matches(rule(0, "S", "CONTAINS", "bC", null, 1, null, null, null),
                textCol, "aBc", formats)).isFalse();
        assertThat(StyleRuleEvaluator.matches(rule(0, "S", "CONTAINS", "Bc", null, 1, null, null, null),
                textCol, "aBc", formats)).isTrue();
        assertThat(StyleRuleEvaluator.matches(rule(0, "S", "STARTS_WITH", "aB", null, 1, null, null, null),
                textCol, "aBc", formats)).isTrue();

        DisplayFormats customDate = new DisplayFormats(Map.of(
                DisplayDefaults.KEY_DATE_FORMAT, "dd.MM.uuuu"), Locale.US);
        assertThat(StyleRuleEvaluator.matches(rule(0, "DAY", "CONTAINS", "02.01", null, 1, null, null, null),
                dateCol, LocalDate.of(2024, 1, 2), customDate)).isTrue();

        // Temporal typed comparisons.
        assertThat(StyleRuleEvaluator.matches(rule(0, "DAY", "GE", "2024-01-02", null, 1, null, null, null),
                dateCol, LocalDate.of(2024, 1, 2), formats)).isTrue();
        assertThat(StyleRuleEvaluator.matches(rule(0, "DAY", "LT", "2024-01-02", null, 1, null, null, null),
                dateCol, LocalDate.of(2024, 1, 2), formats)).isFalse();
        assertThat(StyleRuleEvaluator.matches(rule(0, "TIME", "EQ", "03:04:05", null, 1, null, null, null),
                timeCol, LocalTime.of(3, 4, 5), formats)).isTrue();
        assertThat(StyleRuleEvaluator.matches(rule(0, "TS", "BETWEEN", "2024-01-02 03:04:05",
                        "2024-01-02 03:04:06", 1, null, null, null),
                tsCol, LocalDateTime.of(2024, 1, 2, 3, 4, 5), formats)).isTrue();
        assertThat(StyleRuleEvaluator.matches(rule(0, "TZ", "EQ", "2024-01-02T03:04:05+02:00", null,
                        1, null, null, null),
                tzCol, OffsetDateTime.parse("2024-01-02T03:04:05+02:00"), formats)).isTrue();

        // NULL only matches IS_NULL, including never matching NE/ordering/text.
        assertThat(StyleRuleEvaluator.matches(rule(0, "N", "IS_NULL", null, null, 1, null, null, null),
                intCol, null, formats)).isTrue();
        assertThat(StyleRuleEvaluator.matches(rule(0, "N", "IS_NULL", null, null, 1, null, null, null),
                intCol, 1, formats)).isFalse();
        for (String op : List.of("EQ", "NE", "GT", "GE", "LT", "LE", "CONTAINS", "STARTS_WITH")) {
            assertThat(StyleRuleEvaluator.matches(rule(0, "S", op, "1", null, 1, null, null, null),
                    textCol, null, formats)).as(op).isFalse();
        }
        assertThat(StyleRuleEvaluator.matches(rule(0, "N", "NE", "5", null, 1, null, null, null),
                intCol, null, formats)).isFalse();
        assertThat(StyleRuleEvaluator.matches(rule(0, "N", "EQ", "bad", null, 1, null, null, null),
                intCol, 5, formats)).isFalse();

        // First matching rule wins; later rules ignored; only non-null fields apply.
        List<StyleRule> rules = List.of(
                rule(0, "S", "STARTS_WITH", "a", null, 0xFFFF0000, null, true, null),
                rule(1, "S", "CONTAINS", "b", null, 0xFF00FF00, 0xFF0000FF, false, true),
                rule(2, "S", "EQ", "abc", null, 0xFF000000, null, null, null));
        StyleRuleEvaluator.Result result = StyleRuleEvaluator.evaluate(rules, textCol, "abc", formats);
        assertThat(result.fgArgb()).isEqualTo(0xFFFF0000);
        assertThat(result.bgArgb()).isNull();
        assertThat(result.bold()).isTrue();
        assertThat(result.italic()).isNull();

        // Rule column can match the effective display label.
        ColumnDisplayLayout layout = new ColumnDisplayLayout(
                new TableMeta(new TableRef("PUBLIC", "T"), List.of(textCol)),
                List.of(new ColumnDisplay("S", "Label S", true, 0, 100, ColumnDisplay.Alignment.DEFAULT, "")));
        List<StyleRule> labelRules = List.of(rule(0, "Label S", "EQ", "abc", null, 7, null, null, null));
        assertThat(StyleRuleEvaluator.evaluate(labelRules, textCol, "Label S", "abc", formats).fgArgb())
                .isEqualTo(7);
        assertThat(StyleRuleEvaluator.evaluate(labelRules, textCol, "abc", formats).fgArgb()).isNull();
    }

    @Test
    void validatorChecksColumnsOperatorsLiteralsLabelsAndNormalizes() {
        TableMeta meta = new TableMeta(new TableRef("PUBLIC", "T"),
                List.of(column("ID", DataCategory.INTEGER), column("NAME", DataCategory.TEXT),
                        column("DAY", DataCategory.DATE)));
        ColumnDisplayLayout layout = new ColumnDisplayLayout(meta, List.of(
                new ColumnDisplay("ID", "Identifier", true, 0, 100, ColumnDisplay.Alignment.DEFAULT, ""),
                new ColumnDisplay("NAME", "Name", true, 1, 100, ColumnDisplay.Alignment.DEFAULT, ""),
                new ColumnDisplay("DAY", "Day", true, 2, 100, ColumnDisplay.Alignment.DEFAULT, "")));
        List<StyleRule> valid = List.of(
                rule(0, "Identifier", "BETWEEN", "1", "5", null, null, null, null),
                rule(1, "NAME", "CONTAINS", "x", null, null, null, null, null),
                rule(2, "DAY", "IS_NULL", null, null, null, null, null, null));
        assertThat(StyleRuleValidator.validate(valid, meta, layout, DisplayFormats.defaults())).isEmpty();
        assertThat(StyleRuleValidator.validate(valid, meta, DisplayFormats.defaults()))
                .anyMatch(e -> e.contains("unknown column"));

        List<StyleRule> invalid = List.of(
                rule(0, "MISSING", "EQ", "1", null, null, null, null, null),
                rule(1, "ID", "NOPE", "1", null, null, null, null, null),
                rule(2, "ID", "EQ", null, null, null, null, null, null),
                rule(3, "ID", "EQ", "abc", null, null, null, null, null),
                rule(4, "DAY", "GT", "2024-02-30", null, null, null, null, null),
                rule(5, "ID", "BETWEEN", "1", null, null, null, null, null),
                rule(6, "ID", "BETWEEN", "1", "bad", null, null, null, null));
        List<String> errors = StyleRuleValidator.validate(invalid, meta, DisplayFormats.defaults());
        assertThat(errors).hasSize(7);
        assertThat(errors.get(0)).contains("unknown column");
        assertThat(errors.get(1)).contains("Unknown style operator");
        assertThat(errors.get(2)).contains("value is required");
        assertThat(errors.get(3)).contains("Expected a number");
        assertThat(errors.get(4)).contains("Expected a date");
        assertThat(errors.get(5)).contains("second value");
        assertThat(errors.get(6)).contains("Expected a number");

        assertThat(StyleRuleValidator.validateUnbound(List.of(
                rule(0, "ANY", "EQ", "text", null, null, null, null, null),
                rule(1, "ANY", "BOGUS", "x", null, null, null, null, null),
                rule(2, "", "EQ", "x", null, null, null, null, null)))).hasSize(2);

        List<StyleRule> normalized = StyleRuleValidator.normalize("VIEW", "owner",
                List.of(rule(9, "ID", "eq", "1", null, 5, 6, true, false)));
        assertThat(normalized).containsExactly(new StyleRule("VIEW", "owner", 0, "ID", "eq", "1", null,
                5, 6, true, false));
        assertThat(StyleRuleValidator.sameRules(
                List.of(rule(0, "ID", "EQ", "1", null, 5, 6, true, false)),
                List.of(rule(4, "ID", "eq", "1", null, 5, 6, true, false)))).isTrue();
        assertThat(StyleRuleValidator.sameRules(
                List.of(rule(0, "ID", "EQ", "1", null, 5, null, true, false)),
                List.of(rule(0, "ID", "EQ", "1", null, 5, 6, true, false)))).isFalse();
    }

    @Test
    void defaultRuleReadFailureFallsBackToEmptyWithStatusWarning(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            java.nio.file.Files.writeString(locator.settingsFile(), "{broken");
            assertThat(GlobalSettings.loadDefaultRules(store)).isEmpty();
            assertThat(store.drainReadWarning()).isPresent()
                    .get().asString().contains("Settings could not be read");
        }
    }

    @Test
    void rulesAreStoredPerOwnerWithListInheritanceAndGlobalSnapshotCopy(@TempDir Path root) {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            StyleRule globalRule = new StyleRule("DEFAULT", "DEFAULT", 0, "name", "CONTAINS", "x",
                    null, 0xFF112233, 0xFF445566, true, false);
            GlobalSettings.writeDefaultRules(store, List.of(globalRule));
            assertThat(GlobalSettings.loadDefaultRules(store)).hasSize(1);
            assertThat(GlobalSettings.loadDefaultRules(store).get(0).fgArgb()).isEqualTo(0xFF112233);

            AppContext context = AppContext.start(locator);
            try {
                assertThat(context.globalDefaultRules()).hasSize(1);
                assertThat(context.workspace().rememberedDefaultRules()).hasSize(1);
                TableRef table = new TableRef("PUBLIC", "T");
                String tableOwner = FileSettings.tableOwner(table);
                String viewOwner = FileSettings.viewOwner(table, "V");

                // No own rules -> inherit DEFAULT list as a whole.
                assertThat(context.workspace().effectiveStyleRules("TABLE", tableOwner))
                        .extracting(StyleRule::columnName).containsExactly("name");
                assertThat(context.workspace().effectiveStyleRules("VIEW", viewOwner))
                        .extracting(StyleRule::columnName).containsExactly("name");

                StyleRule ownTable = new StyleRule("TABLE", tableOwner, 0, "amount", "GT", "10",
                        null, null, 0xFFAA0000, false, true);
                context.workspace().replaceStyleRules("TABLE", tableOwner, List.of(ownTable));
                assertThat(context.workspace().isDirty()).isTrue();
                assertThat(context.workspace().effectiveStyleRules("TABLE", tableOwner))
                        .extracting(StyleRule::columnName).containsExactly("amount");
                // Never concatenated with defaults; view still inherits defaults.
                assertThat(context.workspace().effectiveStyleRules("VIEW", viewOwner))
                        .extracting(StyleRule::columnName).containsExactly("name");

                context.workspace().replaceStyleRules("TABLE", tableOwner, List.of());
                assertThat(context.workspace().effectiveStyleRules("TABLE", tableOwner))
                        .extracting(StyleRule::columnName).containsExactly("name");

                // Global changes only affect new workspaces; copy-global copies display and rules.
                StyleRule changedGlobal = new StyleRule("DEFAULT", "DEFAULT", 0, "other", "IS_NULL", null,
                        null, 1, 2, true, true);
                context.saveGlobalDefaultRules(List.of(changedGlobal));
                assertThat(context.globalDefaultRules()).hasSize(1);
                assertThat(context.workspace().rememberedDefaultRules())
                        .extracting(StyleRule::columnName).containsExactly("name");
                assertThat(context.copyGlobalDefaultsToFile()).isTrue();
                assertThat(context.workspace().rememberedDefaultRules())
                        .extracting(StyleRule::columnName).containsExactly("other");
                assertThat(context.copyGlobalDefaultsToFile()).isFalse();

                context.applyFileDefaultRules(List.of(globalRule));
                assertThat(context.workspace().rememberedDefaultRules())
                        .extracting(StyleRule::columnName).containsExactly("name");

                // Default rules are restored after destructive metadata loss.
                context.workspace().withConnection(connection -> {
                    try (var st = connection.createStatement()) {
                        st.execute("DROP TABLE _jtabular_settings_");
                    }
                    return null;
                });
                context.workspace().recoverAfterSql();
                assertThat(context.workspace().rememberedDefaultRules())
                        .extracting(StyleRule::columnName).containsExactly("name");
                List<StyleRule> restored = context.workspace().withConnection(MetadataSchema::readDefaultRules);
                assertThat(restored).extracting(StyleRule::columnName).containsExactly("name");
            } finally {
                context.workspace().close();
                context.settingsStore().close();
            }
        }
    }
}
