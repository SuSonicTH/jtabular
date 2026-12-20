package net.weichware.jtable.config;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.model.StyleRule;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.FileSettings;
import net.weichware.jtable.storage.MetadataSchema;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConfigAndMetadataTest {

    @Test
    void settingsStoreSupportsUiBestEffortAndReadFallbackHelpers(@TempDir Path root) {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            assertThat(store.getUiWithFallback("theme", "light")).contains("light");
            assertThat(store.putUiBestEffort("theme", "dark")).isTrue();
            assertThat(store.getUiWithFallback("theme", "light")).contains("dark");

            store.put(SettingsStore.SCOPE_GLOBAL, SettingsStore.OWNER_DEFAULT,
                    DisplayDefaults.KEY_DECIMAL_FORMAT, "#,##0.00");
            GlobalSettings global = GlobalSettings.load(store);
            assertThat(global.get(DisplayDefaults.KEY_DECIMAL_FORMAT)).isEqualTo("#,##0.00");
            assertThat(global.get(DisplayDefaults.KEY_NULL_DISPLAY)).isEqualTo("");
            assertThat(global.get("unknown.key")).isNull();
            assertThat(GlobalSettings.loadDefaultRules(store)).isEmpty();
        }
    }

    @Test
    void recentFilesStorePrunesMissingAndDeduplicatesAndCaps(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            Path a = Files.writeString(root.resolve("a.jtab.mv.db"), "a").toAbsolutePath().normalize();
            Path b = Files.writeString(root.resolve("b.jtab.mv.db"), "b").toAbsolutePath().normalize();
            Path missing = root.resolve("missing.jtab.mv.db").toAbsolutePath().normalize();
            List<Path> current = new ArrayList<>();
            current.add(a);
            RecentFiles.add(store, missing, current);
            current = new ArrayList<>(RecentFiles.load(store));
            assertThat(current).containsExactly(a); // missing pruned on load
            RecentFiles.add(store, b, current);
            current = new ArrayList<>(RecentFiles.load(store));
            assertThat(current).containsExactly(b, a);
            RecentFiles.add(store, a, current);
            current = new ArrayList<>(RecentFiles.load(store));
            assertThat(current).containsExactly(a, b); // most recent first, no duplicate

            for (int i = 0; i < 15; i++) {
                Path p = Files.writeString(root.resolve("r" + i + ".jtab.mv.db"), "x");
                RecentFiles.add(store, p, current);
                current = new ArrayList<>(RecentFiles.load(store));
            }
            assertThat(current).hasSize(RecentFiles.MAX_ENTRIES);
        }
    }

    @Test
    void displayFormatsRenderWithInvalidPatternsSafely() {
        DisplayFormats defaults = DisplayFormats.defaults();
        assertThat(defaults.nullDisplay()).isEmpty();
        assertThat(defaults.formatDate(java.time.LocalDate.of(2024, 1, 2))).isEqualTo("2024-01-02");
        assertThat(defaults.formatTime(java.time.LocalTime.of(3, 4, 5))).isEqualTo("03:04:05");
        assertThat(defaults.formatTimestamp(java.time.LocalDateTime.of(2024, 1, 2, 3, 4, 5)))
                .isEqualTo("2024-01-02 03:04:05");
        assertThat(defaults.formatTimestampTz(java.time.OffsetDateTime.parse("2024-01-02T03:04:05+02:00")))
                .isEqualTo("2024-01-02 03:04:05+02:00");
        assertThat(defaults.formatDecimal(new java.math.BigDecimal("12345.5"))).isEqualTo("12,345.5");

        DisplayFormats invalid = new DisplayFormats(Map.of(
                DisplayDefaults.KEY_DATE_FORMAT, "not a [valid pattern",
                DisplayDefaults.KEY_DECIMAL_FORMAT, "not-a-number-pattern",
                DisplayDefaults.KEY_NULL_DISPLAY, "<none>"), java.util.Locale.US);
        assertThat(invalid.formatDate(java.time.LocalDate.of(2024, 1, 2))).isEqualTo("2024-01-02");
        assertThat(invalid.formatDecimal(new java.math.BigDecimal("10.5"))).isEqualTo("10.5");
        assertThat(invalid.nullDisplay()).isEqualTo("<none>");
    }

    @Test
    void metadataSchemaCreatesAllInternalTablesSnapshotsDefaultsAndStyleRules(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            try (Workspace ws = Workspace.createInMemory(locator, store)) {
                ws.withConnection(c -> {
                    for (String table : List.of("_JTABULAR_META_", "_JTABULAR_SETTING_", "_JTABULAR_VIEW_",
                            "_JTABULAR_STYLE_RULE_")) {
                        try (var rs = c.getMetaData().getTables(null, "PUBLIC", table, new String[]{"BASE TABLE"})) {
                            assertThat(rs.next()).as(table).isTrue();
                        }
                    }
                    // view metadata columns defined from M1 schema (behavior M3)
                    try (var rs = c.getMetaData().getColumns(null, "PUBLIC", "_JTABULAR_VIEW_", "%")) {
                        List<String> names = new ArrayList<>();
                        while (rs.next()) {
                            names.add(rs.getString("COLUMN_NAME"));
                        }
                        assertThat(names).contains("SCHEMA_NAME", "TABLE_NAME", "VIEW_NAME", "SQL_TEXT",
                                "SOURCE_MODE", "BUILDER_JSON", "IS_DEFAULT");
                    }
                    // style rules snapshot from supplied default rules (M3 UI evaluates them)
                    c.setAutoCommit(false);
                    try (var ps = c.prepareStatement(
                            "INSERT INTO _jtabular_style_rule_ (owner_scope, owner_id, ordinal, column_name, "
                                    + "operator, literal1, fg_argb, bold) VALUES ('DEFAULT','DEFAULT',1,'x','EQ','1',255,TRUE)")) {
                        ps.executeUpdate();
                    }
                    c.commit();
                    c.setAutoCommit(true);
                    List<StyleRule> rules = MetadataSchema.readDefaultRules(c);
                    assertThat(rules).hasSize(1);
                    assertThat(rules.get(0).columnName()).isEqualTo("x");
                    assertThat(rules.get(0).fgArgb()).isEqualTo(255);
                    assertThat(rules.get(0).bold()).isTrue();
                    return null;
                });
            }
        }
    }

    @Test
    void metadataSchemaSnapshotFromRulesAndFormatMigrationRejectsNewer(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            try (var c = java.sql.DriverManager.getConnection(
                    net.weichware.jtable.storage.H2Urls.memoryUrl("meta_test_" + System.nanoTime()), "sa", "")) {
                StyleRule rule = new StyleRule("DEFAULT", "DEFAULT", 1, "amount", "GT", "100", null, null, 0xFFAA0000,
                        true, false);
                MetadataSchema.InitResult first = MetadataSchema.initialize(c,
                        Map.of(DisplayDefaults.KEY_NULL_DISPLAY, "N/A"), List.of(rule));
                assertThat(first.newlyInitialized()).isTrue();
                assertThat(first.migrated()).isFalse();
                assertThat(MetadataSchema.readFileSettings(c).get(DisplayDefaults.KEY_NULL_DISPLAY)).isEqualTo("N/A");
                assertThat(MetadataSchema.readDefaultRules(c)).hasSize(1);
                assertThat(MetadataSchema.readDefaultRules(c).get(0).bgArgb()).isEqualTo(0xFFAA0000);

                // Re-initializing an existing v1 file does not overwrite its snapshot.
                MetadataSchema.InitResult second = MetadataSchema.initialize(c,
                        Map.of(DisplayDefaults.KEY_NULL_DISPLAY, "CHANGED"), List.of());
                assertThat(second.newlyInitialized()).isFalse();
                assertThat(MetadataSchema.readFileSettings(c).get(DisplayDefaults.KEY_NULL_DISPLAY)).isEqualTo("N/A");
                assertThat(MetadataSchema.readDefaultRules(c)).hasSize(1);

                MetadataSchema.putMeta(c, "format_version", "99");
                assertThatThrownBy(() -> MetadataSchema.initialize(c, Map.of(), List.of()))
                        .isInstanceOf(StorageException.class)
                        .hasMessageContaining("newer jtabular");
            }
            try (var c = java.sql.DriverManager.getConnection(
                    net.weichware.jtable.storage.H2Urls.memoryUrl("meta_mig_" + System.nanoTime()), "sa", "")) {
                MetadataSchema.initialize(c, Map.of(), List.of());
                MetadataSchema.putMeta(c, "format_version", "0");
                MetadataSchema.InitResult migrated = MetadataSchema.initialize(c, Map.of(), List.of());
                assertThat(migrated.migrated()).isTrue();
                assertThat(MetadataSchema.getMeta(c, "format_version")).isEqualTo("1");
            }
        }
    }

    @Test
    void fileSettingsResolvePrecedenceColumnOverTableOverFileAndBuiltin(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            try (Workspace ws = Workspace.createInMemory(locator, store)) {
                TableRef table = new TableRef("PUBLIC", "T");
                ws.withConnection(c -> {
                    assertThat(FileSettings.resolve(c, table, "col", DisplayDefaults.KEY_DATE_FORMAT))
                            .isEqualTo(DisplayDefaults.BUILT_IN.get(DisplayDefaults.KEY_DATE_FORMAT));
                    FileSettings.putSetting(c, MetadataSchema.SCOPE_FILE, MetadataSchema.FILE_OWNER,
                            DisplayDefaults.KEY_DATE_FORMAT, "yyyy/MM/dd");
                    assertThat(FileSettings.resolve(c, table, "col", DisplayDefaults.KEY_DATE_FORMAT))
                            .isEqualTo("yyyy/MM/dd");
                    FileSettings.putSetting(c, FileSettings.SCOPE_TABLE, FileSettings.tableOwner(table),
                            DisplayDefaults.KEY_DATE_FORMAT, "dd.MM.yyyy");
                    assertThat(FileSettings.resolve(c, table, "col", DisplayDefaults.KEY_DATE_FORMAT))
                            .isEqualTo("dd.MM.yyyy");
                    assertThat(FileSettings.resolve(c, table, null, DisplayDefaults.KEY_DATE_FORMAT))
                            .isEqualTo("dd.MM.yyyy");
                    FileSettings.putSetting(c, FileSettings.SCOPE_COLUMN, FileSettings.columnOwner(table, "col"),
                            DisplayDefaults.KEY_DATE_FORMAT, "MM-dd-yyyy");
                    assertThat(FileSettings.resolve(c, table, "col", DisplayDefaults.KEY_DATE_FORMAT))
                            .isEqualTo("MM-dd-yyyy");
                    assertThat(FileSettings.resolve(c, table, "other", DisplayDefaults.KEY_DATE_FORMAT))
                            .isEqualTo("dd.MM.yyyy");
                    assertThat(FileSettings.loadFormats(c).get(DisplayDefaults.KEY_DATE_FORMAT))
                            .isEqualTo("yyyy/MM/dd");
                    return null;
                });
            }
        }
    }
}
