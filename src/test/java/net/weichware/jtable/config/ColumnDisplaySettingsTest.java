package net.weichware.jtable.config;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.DisplayFormatValidator;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.model.TypeConverter;
import net.weichware.jtable.storage.FileSettings;
import net.weichware.jtable.storage.MetadataSchema;
import net.weichware.jtable.storage.Workspace;
import net.weichware.jtable.ui.ColumnDisplaySettingsDialog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ColumnDisplaySettingsTest {

    private static Workspace workspaceWithItems(Path root, SettingsStore[] storeOut) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        storeOut[0] = store;
        Workspace workspace = Workspace.createInMemory(locator, store);
        workspace.withConnection(c -> {
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TABLE items(id INT PRIMARY KEY, name VARCHAR(30), amount DECIMAL(10,2), created DATE)");
                st.execute("INSERT INTO items VALUES (1, 'alpha', 12.5, DATE '2024-01-02')");
            }
            return null;
        });
        return workspace;
    }

    @Test
    void formatsAndParsesOverridesWithValidation(@TempDir Path root) throws Exception {
        SettingsStore[] store = new SettingsStore[1];
        Workspace workspace = workspaceWithItems(root, store);
        try {
            TableMeta meta = workspace.loadTable(new TableRef("PUBLIC", "ITEMS"));
            DisplayFormats base = DisplayFormats.defaults();

            assertThat(DisplayFormatValidator.validate(DataCategory.DATE, "uuuu-MM-dd")).isEmpty();
            assertThat(DisplayFormatValidator.validate(DataCategory.DATE, "dd.MM.uuuu")).isEmpty();
            assertThat(DisplayFormatValidator.validate(DataCategory.TIMESTAMP, "dd.MM.uuuu HH:mm:ss")).isEmpty();
            assertThat(DisplayFormatValidator.validate(DataCategory.DECIMAL, "#,##0.00")).isEmpty();
            assertThat(DisplayFormatValidator.validate(DataCategory.INTEGER, "0")).isEmpty();
            assertThat(DisplayFormatValidator.validate(DataCategory.DATE, "not a [valid pattern")).isPresent();
            assertThat(DisplayFormatValidator.validate(DataCategory.DATE, "yyyy-MM-dd HH:mm:ss")).isPresent();
            assertThat(DisplayFormatValidator.validate(DataCategory.DECIMAL, "not-a-number-pattern")).isPresent();
            assertThat(DisplayFormatValidator.validate(DataCategory.DECIMAL, "abc")).isPresent();
            assertThat(DisplayFormatValidator.validate(DataCategory.TEXT, "0.00"))
                    .isPresent().get().asString().contains("numeric and date/time");
            assertThat(DisplayFormatValidator.validate(DataCategory.BOOLEAN, "yes/no")).isPresent();
            assertThat(DisplayFormatValidator.validate(DataCategory.DECIMAL, "  ")).isEmpty();

            ColumnMeta created = meta.column("CREATED");
            DisplayFormats dateOverride = DisplayFormatValidator.applyOverride(base, created, "dd.MM.uuuu");
            assertThat(dateOverride.formatDate(LocalDate.of(2024, 1, 2))).isEqualTo("02.01.2024");
            assertThat(TypeConverter.parseForColumn("02.01.2024", created, dateOverride))
                    .isEqualTo(LocalDate.of(2024, 1, 2));
            ColumnMeta amount = meta.column("AMOUNT");
            DisplayFormats decimalOverride = DisplayFormatValidator.applyOverride(base, amount, "#,##0.00");
            assertThat(decimalOverride.formatDecimal(new BigDecimal("12345.6"))).isEqualTo("12,345.60");
            assertThat((BigDecimal) TypeConverter.parseForColumn("12,345.60", amount, decimalOverride))
                    .isEqualByComparingTo("12345.60");

            assertThat(DisplaySettingsValidator.validate(Map.of(
                    DisplayDefaults.KEY_DATE_FORMAT, "not [valid",
                    DisplayDefaults.KEY_DECIMAL_FORMAT, "abc",
                    DisplayDefaults.KEY_DEFAULT_WIDTH, "10",
                    DisplayDefaults.KEY_DEFAULT_ALIGNMENT, "sideways"))).hasSize(4);
            Map<String, String> valid = new LinkedHashMap<>(DisplayDefaults.BUILT_IN);
            valid.put(DisplayDefaults.KEY_DATE_FORMAT, "dd.MM.uuuu");
            valid.put(DisplayDefaults.KEY_DECIMAL_FORMAT, "#,##0.00");
            valid.put(DisplayDefaults.KEY_DEFAULT_WIDTH, "180");
            valid.put(DisplayDefaults.KEY_DEFAULT_ALIGNMENT, "CENTER");
            assertThat(DisplaySettingsValidator.validate(valid)).isEmpty();
        } finally {
            workspace.close();
            store[0].close();
        }
    }

    @Test
    void columnOverTableOverFilePrecedenceOrderVisibilityAndPersistence(@TempDir Path root) throws Exception {
        SettingsStore[] store = new SettingsStore[1];
        Workspace workspace = workspaceWithItems(root, store);
        try {
            TableRef ref = new TableRef("PUBLIC", "ITEMS");
            TableMeta meta = workspace.loadTable(ref);
            ColumnDisplayLayout defaults = workspace.loadColumnLayout(ref, meta);
            assertThat(defaults.displays()).extracting(ColumnDisplay::columnName)
                    .containsExactly("ID", "NAME", "AMOUNT", "CREATED");
            assertThat(defaults.display("ID").width()).isEqualTo(ColumnDisplay.DEFAULT_WIDTH);
            assertThat(defaults.display("ID").effectiveAlignment(meta.column("ID")))
                    .isEqualTo(ColumnDisplay.Alignment.RIGHT);
            assertThat(defaults.display("NAME").effectiveAlignment(meta.column("NAME")))
                    .isEqualTo(ColumnDisplay.Alignment.LEFT);
            assertThat(defaults.display("CREATED").formatOverride()).isEmpty();

            workspace.applyFileSnapshot(Map.of(DisplayDefaults.KEY_DEFAULT_WIDTH, "170"));
            assertThat(workspace.isDirty()).isTrue();
            ColumnDisplayLayout fileLayout = workspace.loadColumnLayout(ref, meta);
            assertThat(fileLayout.display("ID").width()).isEqualTo(170);

            // Invalid stored column width falls back to the file snapshot default width.
            workspace.withConnection(c -> {
                FileSettings.putSetting(c, FileSettings.SCOPE_COLUMN, FileSettings.columnOwner(ref, "ID"),
                        FileSettings.KEY_WIDTH, "99999");
                return null;
            });
            assertThat(workspace.loadColumnLayout(ref, meta).display("ID").width()).isEqualTo(170);
            workspace.withConnection(c -> {
                FileSettings.deleteSetting(c, FileSettings.SCOPE_COLUMN, FileSettings.columnOwner(ref, "ID"),
                        FileSettings.KEY_WIDTH);
                return null;
            });

            workspace.withConnection(c -> {
                FileSettings.putSetting(c, FileSettings.SCOPE_TABLE, FileSettings.tableOwner(ref),
                        FileSettings.KEY_WIDTH, "185");
                FileSettings.putSetting(c, FileSettings.SCOPE_TABLE, FileSettings.tableOwner(ref),
                        FileSettings.KEY_ALIGNMENT, "LEFT");
                FileSettings.putSetting(c, FileSettings.SCOPE_COLUMN, FileSettings.columnOwner(ref, "ID"),
                        FileSettings.KEY_LABEL, "Item ID");
                FileSettings.putSetting(c, FileSettings.SCOPE_COLUMN, FileSettings.columnOwner(ref, "ID"),
                        FileSettings.KEY_WIDTH, "260");
                FileSettings.putSetting(c, FileSettings.SCOPE_COLUMN, FileSettings.columnOwner(ref, "ID"),
                        FileSettings.KEY_ALIGNMENT, "CENTER");
                FileSettings.putSetting(c, FileSettings.SCOPE_COLUMN, FileSettings.columnOwner(ref, "ID"),
                        FileSettings.KEY_ORDER, "3");
                FileSettings.putSetting(c, FileSettings.SCOPE_COLUMN, FileSettings.columnOwner(ref, "CREATED"),
                        FileSettings.KEY_VISIBLE, "false");
                FileSettings.putSetting(c, FileSettings.SCOPE_COLUMN, FileSettings.columnOwner(ref, "CREATED"),
                        FileSettings.KEY_ORDER, "0");
                FileSettings.putSetting(c, FileSettings.SCOPE_COLUMN, FileSettings.columnOwner(ref, "CREATED"),
                        FileSettings.KEY_FORMAT, "dd.MM.uuuu");
                return null;
            });
            ColumnDisplayLayout layout = workspace.loadColumnLayout(ref, meta);
            assertThat(layout.displays()).extracting(ColumnDisplay::columnName)
                    .containsExactly("CREATED", "NAME", "AMOUNT", "ID");
            assertThat(layout.visibleDisplays()).extracting(ColumnDisplay::columnName)
                    .containsExactly("NAME", "AMOUNT", "ID");
            assertThat(layout.display("CREATED").visible()).isFalse();
            assertThat(layout.display("CREATED").order()).isEqualTo(0);
            assertThat(layout.display("CREATED").formatOverride()).isEqualTo("dd.MM.uuuu");
            assertThat(layout.formatsFor(meta.column("CREATED"), DisplayFormats.defaults())
                    .formatDate(LocalDate.of(2024, 1, 2))).isEqualTo("02.01.2024");
            assertThat(layout.display("ID").label()).isEqualTo("Item ID");
            assertThat(layout.display("ID").width()).isEqualTo(260);
            assertThat(layout.display("ID").alignment()).isEqualTo(ColumnDisplay.Alignment.CENTER);
            assertThat(layout.display("NAME").width()).isEqualTo(185);
            assertThat(layout.display("NAME").alignment()).isEqualTo(ColumnDisplay.Alignment.LEFT);
            assertThat(layout.display("NAME").label()).isEqualTo("NAME");

            // Dialog/model writes persist via workspace metadata and null deletes an override.
            Map<String, Map<String, String>> update = new LinkedHashMap<>();
            update.put("ID", new LinkedHashMap<>(Map.of(
                    FileSettings.KEY_LABEL, "Identifier",
                    FileSettings.KEY_WIDTH, "300",
                    FileSettings.KEY_ORDER, "0")));
            update.put("NAME", new LinkedHashMap<>(Map.of(FileSettings.KEY_FORMAT, "")));
            Map<String, String> deletions = new LinkedHashMap<>();
            deletions.put(FileSettings.KEY_WIDTH, null);
            update.put("AMOUNT", deletions);
            workspace.updateColumnSettings(ref, update);
            assertThat(workspace.isDirty()).isTrue();
            ColumnDisplayLayout afterUpdate = workspace.loadColumnLayout(ref, meta);
            assertThat(afterUpdate.display("ID").label()).isEqualTo("Identifier");
            assertThat(afterUpdate.display("ID").width()).isEqualTo(300);
            assertThat(afterUpdate.display("ID").order()).isEqualTo(0);
            assertThat(afterUpdate.displays()).extracting(ColumnDisplay::columnName)
                    .containsExactly("ID", "CREATED", "NAME", "AMOUNT");
            assertThat(afterUpdate.display("AMOUNT").width()).isEqualTo(185); // falls back to table scope

            // Snapshot copy/global defaults do not disturb existing file snapshot.
            Map<String, String> snapshot = workspace.rememberedSnapshot();
            assertThat(snapshot.get(DisplayDefaults.KEY_DEFAULT_WIDTH)).isEqualTo("170");
            assertThat(workspace.withConnection(MetadataSchema::readFileSettings)
                    .get(DisplayDefaults.KEY_DEFAULT_WIDTH)).isEqualTo("170");
        } finally {
            workspace.close();
            store[0].close();
        }
    }

    @Test
    void globalDefaultsAffectOnlyNewWorkspacesUntilCopiedIntoFile(@TempDir Path root) throws Exception {
        SettingsStore[] store = new SettingsStore[1];
        Workspace existing = workspaceWithItems(root.resolve("a"), store);
        ConfigLocator locator = TestSupport.locator(root.resolve("a"));
        SettingsStore settings = store[0];
        try {
            GlobalSettings.write(settings, Map.of(
                    DisplayDefaults.KEY_NULL_DISPLAY, "<GLOBAL>",
                    DisplayDefaults.KEY_DECIMAL_FORMAT, "#,##0.000",
                    DisplayDefaults.KEY_DEFAULT_WIDTH, "175"));
            // Existing workspace retains its original creation snapshot.
            assertThat(existing.rememberedSnapshot().get(DisplayDefaults.KEY_NULL_DISPLAY)).isEmpty();
            assertThat(existing.displayFormats().nullDisplay()).isEmpty();
            assertThat(existing.loadColumnLayout(new TableRef("PUBLIC", "ITEMS"),
                    existing.loadTable(new TableRef("PUBLIC", "ITEMS"))).display("ID").width()).isEqualTo(140);

            // New workspace snapshots current global defaults.
            try (Workspace fresh = Workspace.createInMemory(locator, settings)) {
                assertThat(fresh.rememberedSnapshot().get(DisplayDefaults.KEY_NULL_DISPLAY)).isEqualTo("<GLOBAL>");
                assertThat(fresh.rememberedSnapshot().get(DisplayDefaults.KEY_DECIMAL_FORMAT))
                        .isEqualTo("#,##0.000");
                assertThat(fresh.displayFormats().nullDisplay()).isEqualTo("<GLOBAL>");
            }

            // Explicit file snapshot update changes only this file and marks it dirty.
            existing.applyFileSnapshot(Map.of(
                    DisplayDefaults.KEY_NULL_DISPLAY, "<FILE>",
                    DisplayDefaults.KEY_DECIMAL_FORMAT, "#,##0.00"));
            assertThat(existing.rememberedSnapshot().get(DisplayDefaults.KEY_NULL_DISPLAY)).isEqualTo("<FILE>");
            assertThat(existing.displayFormats().nullDisplay()).isEqualTo("<FILE>");
            assertThat(GlobalSettings.load(settings).get(DisplayDefaults.KEY_NULL_DISPLAY))
                    .isEqualTo("<GLOBAL>");
        } finally {
            existing.close();
            settings.close();
        }
    }

    @Test
    void defaultLayoutForResultsUsesFileSnapshotWidthAndAlignment(@TempDir Path root) throws Exception {
        SettingsStore[] store = new SettingsStore[1];
        Workspace workspace = workspaceWithItems(root, store);
        try {
            TableMeta meta = workspace.loadTable(new TableRef("PUBLIC", "ITEMS"));
            DisplayFormats formats = new DisplayFormats(Map.of(
                    DisplayDefaults.KEY_DEFAULT_WIDTH, "215",
                    DisplayDefaults.KEY_DEFAULT_ALIGNMENT, "CENTER"), java.util.Locale.US);
            ColumnDisplayLayout layout = ColumnDisplayLayout.defaults(meta, formats);
            for (ColumnDisplay display : layout.displays()) {
                assertThat(display.width()).isEqualTo(215);
                assertThat(display.alignment()).isEqualTo(ColumnDisplay.Alignment.CENTER);
                assertThat(display.effectiveAlignment(meta.column(display.columnName())))
                        .isEqualTo(ColumnDisplay.Alignment.CENTER);
            }
            // Invalid snapshot width falls back to the built-in default.
            DisplayFormats invalid = new DisplayFormats(Map.of(
                    DisplayDefaults.KEY_DEFAULT_WIDTH, "99999",
                    DisplayDefaults.KEY_DEFAULT_ALIGNMENT, "sideways"), java.util.Locale.US);
            assertThat(ColumnDisplayLayout.defaults(meta, invalid).display("ID").width())
                    .isEqualTo(ColumnDisplay.DEFAULT_WIDTH);
            assertThat(ColumnDisplayLayout.defaults(meta, invalid).display("ID").alignment())
                    .isEqualTo(ColumnDisplay.Alignment.DEFAULT);
        } finally {
            workspace.close();
            store[0].close();
        }
    }

    @Test
    void columnDisplayDialogModelValidatesInputsAndPreservesRawText(@TempDir Path root) throws Exception {
        SettingsStore[] store = new SettingsStore[1];
        Workspace workspace = workspaceWithItems(root, store);
        try {
            TableMeta meta = workspace.loadTable(new TableRef("PUBLIC", "ITEMS"));
            ColumnDisplayLayout layout = workspace.loadColumnLayout(new TableRef("PUBLIC", "ITEMS"), meta);
            ColumnDisplaySettingsDialog.ColumnModel model = new ColumnDisplaySettingsDialog.ColumnModel(meta, layout);
            assertThat(model.getRowCount()).isEqualTo(4);
            model.setValueAt("99999", 0, ColumnDisplaySettingsDialog.ColumnModel.COL_WIDTH);
            model.setValueAt("-1", 0, ColumnDisplaySettingsDialog.ColumnModel.COL_ORDER);
            model.setValueAt("not a [pattern", 3, ColumnDisplaySettingsDialog.ColumnModel.COL_FORMAT);
            assertThat(model.getValueAt(0, ColumnDisplaySettingsDialog.ColumnModel.COL_WIDTH)).isEqualTo("99999");
            assertThat(model.validationErrors()).hasSize(3)
                    .anyMatch(e -> e.contains("width"))
                    .anyMatch(e -> e.contains("order"))
                    .anyMatch(e -> e.contains("pattern"));
            model.setValueAt("240", 0, ColumnDisplaySettingsDialog.ColumnModel.COL_WIDTH);
            model.setValueAt("2", 0, ColumnDisplaySettingsDialog.ColumnModel.COL_ORDER);
            model.setValueAt("dd.MM.uuuu", 3, ColumnDisplaySettingsDialog.ColumnModel.COL_FORMAT);
            model.setValueAt("Label", 0, ColumnDisplaySettingsDialog.ColumnModel.COL_LABEL);
            model.setValueAt(false, 0, ColumnDisplaySettingsDialog.ColumnModel.COL_VISIBLE);
            model.setValueAt(ColumnDisplay.Alignment.CENTER, 0,
                    ColumnDisplaySettingsDialog.ColumnModel.COL_ALIGNMENT);
            assertThat(model.validationErrors()).isEmpty();
            List<ColumnDisplay> displays = model.toDisplays();
            assertThat(displays.get(0).width()).isEqualTo(240);
            assertThat(displays.get(0).order()).isEqualTo(2);
            assertThat(displays.get(0).label()).isEqualTo("Label");
            assertThat(displays.get(0).visible()).isFalse();
            assertThat(displays.get(0).alignment()).isEqualTo(ColumnDisplay.Alignment.CENTER);
            assertThat(displays.get(3).formatOverride()).isEqualTo("dd.MM.uuuu");
        } finally {
            workspace.close();
            store[0].close();
        }
    }
}
