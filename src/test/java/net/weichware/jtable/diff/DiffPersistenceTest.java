package net.weichware.jtable.diff;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.model.TableAdminService;
import net.weichware.jtable.model.TableAlterService;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.MetadataSchema;
import net.weichware.jtable.storage.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DiffPersistenceTest {

    private static DiffConfig simpleConfig(TableRef a, TableRef b) {
        return new DiffConfig(DiffSource.table(a), DiffSource.table(b),
                List.of(DiffColumnRule.mapped("ID", "ID").withKey(true),
                        DiffColumnRule.mapped("NAME", "NAME")),
                DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION);
    }

    private static void createTables(Workspace ws) {
        ws.withConnection(c -> {
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TABLE A(ID INT PRIMARY KEY, NAME VARCHAR(20))");
                st.execute("CREATE TABLE B(ID INT PRIMARY KEY, NAME VARCHAR(20))");
                st.execute("CREATE TABLE C(ID INT PRIMARY KEY, NAME VARCHAR(20))");
                st.execute("CREATE TABLE D(ID INT PRIMARY KEY, NAME VARCHAR(20))");
            }
            return null;
        });
    }

    @Test
    void metadataTableCrudRenameDeleteAndMissingTableTolerance(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createTables(ws);
            TableRef a = new TableRef("PUBLIC", "A");
            TableRef b = new TableRef("PUBLIC", "B");
            assertThat(ws.withConnection(MetadataSchema::hasAllTables)).isTrue();
            boolean diffTableExists = ws.withConnection(c -> {
                try (var rs = c.getMetaData().getTables(null, "PUBLIC", "_JTABULAR_DIFF_", new String[]{"BASE TABLE"})) {
                    return rs.next();
                }
            });
            assertThat(diffTableExists).isTrue();

            DiffDefinition def = new DiffDefinition(a, "Compare AB", simpleConfig(a, b));
            DiffDefinitionRepository.save(ws, def);
            assertThat(DiffDefinitionRepository.list(ws, a)).extracting(DiffDefinition::name)
                    .containsExactly("Compare AB");
            assertThat(DiffDefinitionRepository.find(ws, a, "compare ab")).isNotNull();
            assertThat(DiffDefinitionRepository.listByTableA(ws, a)).hasSize(1);
            assertThat(ws.isDirty()).isTrue();

            // Overwrite round trip and normalize.
            DiffDefinition updated = new DiffDefinition(a, "Compare AB", simpleConfig(a, b).withKeyResolution(
                    DiffKeyResolution.PAIR_DUPLICATES_BY_ORDER));
            DiffDefinitionRepository.save(ws, updated);
            assertThat(DiffDefinitionRepository.find(ws, a, "Compare AB").config().keyResolution())
                    .isEqualTo(DiffKeyResolution.PAIR_DUPLICATES_BY_ORDER);

            // Rename collision rejection and successful rename.
            DiffDefinition other = new DiffDefinition(a, "Other", simpleConfig(a, b));
            DiffDefinitionRepository.save(ws, other);
            assertThatThrownBy(() -> DiffDefinitionRepository.rename(ws, a, "Other", "Compare AB"))
                    .isInstanceOf(IllegalArgumentException.class);
            DiffDefinitionRepository.rename(ws, a, "Compare AB", "Renamed");
            assertThat(DiffDefinitionRepository.find(ws, a, "Renamed")).isNotNull();
            assertThat(DiffDefinitionRepository.find(ws, a, "Compare AB")).isNull();

            // Invalid configs rejected by repository validation.
            assertThatThrownBy(() -> DiffDefinitionRepository.save(ws, new DiffDefinition(a, "Bad",
                    new DiffConfig(DiffSource.table(a), DiffSource.table(b), List.of(
                            DiffColumnRule.mapped("ID", "ID").withIgnored(true)),
                            DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION))))
                    .isInstanceOf(IllegalArgumentException.class);

            // List tolerates a workspace from before the diff table existed.
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("DROP TABLE _JTABULAR_DIFF_");
                }
                return null;
            });
            assertThat(DiffDefinitionRepository.list(ws, a)).isEmpty();
            assertThat(DiffDefinitionRepository.find(ws, a, "Renamed")).isNull();
            assertThatThrownBy(() -> DiffDefinitionRepository.rename(ws, a, "Renamed", "X"))
                    .isInstanceOf(IllegalArgumentException.class);
            // Saving against an older workspace recreates the table.
            DiffDefinitionRepository.save(ws, new DiffDefinition(a, "Fresh", simpleConfig(a, b)));
            assertThat(ws.withConnection(MetadataSchema::hasAllTables)).isTrue();
            assertThat(DiffDefinitionRepository.find(ws, a, "Fresh")).isNotNull();
            DiffDefinitionRepository.delete(ws, a, "Fresh");
            assertThat(DiffDefinitionRepository.find(ws, a, "Fresh")).isNull();
        }
    }

    @Test
    void newerConfigVersionIsRejectedExplicitly(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createTables(ws);
            TableRef a = new TableRef("PUBLIC", "A");
            TableRef b = new TableRef("PUBLIC", "B");
            DiffDefinitionRepository.save(ws, new DiffDefinition(a, "Old", simpleConfig(a, b)));
            ws.withConnection(c -> {
                try (var ps = c.prepareStatement("UPDATE _jtabular_diff_ SET config_json = ? WHERE diff_name = 'Old'")) {
                    ps.setString(1, "{\"version\":99,\"sourceA\":{\"schema\":\"PUBLIC\",\"table\":\"A\"},"
                            + "\"sourceB\":{\"schema\":\"PUBLIC\",\"table\":\"B\"},\"rules\":[]}");
                    ps.executeUpdate();
                }
                return null;
            });
            assertThatThrownBy(() -> DiffDefinitionRepository.find(ws, a, "Old"))
                    .hasMessageContaining("newer");
            assertThatThrownBy(() -> DiffDefinitionRepository.list(ws, a))
                    .hasMessageContaining("newer");
        }
    }

    @Test
    void tableRenameUpdatesAnchorsAndConfigReferencesAndDeleteMaintainsDefinitions(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createTables(ws);
            TableRef a = new TableRef("PUBLIC", "A");
            TableRef b = new TableRef("PUBLIC", "B");
            TableRef c = new TableRef("PUBLIC", "C");
            TableRef d = new TableRef("PUBLIC", "D");
            DiffDefinitionRepository.save(ws, new DiffDefinition(a, "AB", simpleConfig(a, b)));
            DiffDefinitionRepository.save(ws, new DiffDefinition(c, "CA", simpleConfig(c, a)));
            TableAlterService.AlterResult renamed = TableAdminService.renameTable(ws, a, "A2");
            assertThat(renamed.newRef().name()).isEqualTo("A2");
            DiffDefinition ab = DiffDefinitionRepository.find(ws, new TableRef("PUBLIC", "A2"), "AB");
            assertThat(ab).isNotNull();
            assertThat(ab.config().sourceA().table().name()).isEqualTo("A2");
            assertThat(ab.config().sourceB().table().name()).isEqualTo("B");
            DiffDefinition ca = DiffDefinitionRepository.find(ws, c, "CA");
            assertThat(ca).isNotNull();
            assertThat(ca.config().sourceB().table().name()).isEqualTo("A2");

            // Delete Table B: definitions referencing B as right side stay with warning.
            TableAdminService.DeleteResult deleteB = TableAdminService.deleteTable(ws, b);
            assertThat(DiffDefinitionRepository.find(ws, new TableRef("PUBLIC", "A2"), "AB")).isNotNull();
            assertThat(deleteB.warnings()).anyMatch(w -> w.contains("AB") && w.contains("Table B"));

            // Delete Table A2: anchored definitions removed with warnings.
            ws.withConnection(cn -> {
                try (Statement st = cn.createStatement()) {
                    st.execute("CREATE TABLE B2(ID INT PRIMARY KEY)");
                }
                return null;
            });
            DiffDefinitionRepository.save(ws, new DiffDefinition(new TableRef("PUBLIC", "A2"), "AB2",
                    simpleConfig(new TableRef("PUBLIC", "A2"), new TableRef("PUBLIC", "B2"))));
            TableAdminService.DeleteResult deleteA = TableAdminService.deleteTable(ws, new TableRef("PUBLIC", "A2"));
            assertThat(DiffDefinitionRepository.find(ws, new TableRef("PUBLIC", "A2"), "AB")).isNull();
            assertThat(DiffDefinitionRepository.find(ws, new TableRef("PUBLIC", "A2"), "AB2")).isNull();
            assertThat(deleteA.warnings()).anyMatch(w -> w.contains("AB2"));
        }
    }

    @Test
    void sqlRecoveryRecreatesEmptyDiffMetadata(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createTables(ws);
            TableRef a = new TableRef("PUBLIC", "A");
            TableRef b = new TableRef("PUBLIC", "B");
            DiffDefinitionRepository.save(ws, new DiffDefinition(a, "Saved", simpleConfig(a, b)));
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("DROP TABLE _JTABULAR_DIFF_");
                }
                return null;
            });
            Workspace.SqlRecovery recovery = ws.recoverAfterSql();
            assertThat(recovery.metadataRecreated()).isTrue();
            assertThat(ws.withConnection(MetadataSchema::hasAllTables)).isTrue();
            assertThat(DiffDefinitionRepository.list(ws, a)).isEmpty();
        }
    }

    @Test
    void globalPresetsValidatePersistReportMalformedAndApplyExplicitly(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createTables(ws);
            DiffPreset preset = DiffPreset.fromRules("My Preset", List.of(
                    DiffColumnRule.mapped("ID", "ID").withKey(true),
                    DiffColumnRule.mapped("NAME", "NAME").withMode(DiffMatchMode.TRIM_CASE_INSENSITIVE)
                            .withBlankEqualsNull(true),
                    DiffColumnRule.mapped("AMOUNT", "AMOUNT").withMode(DiffMatchMode.NUMERIC_TOLERANCE)
                            .withAbsoluteTolerance(new BigDecimal("0.5"))
                            .withRelativeTolerance(new BigDecimal("0.1")),
                    DiffColumnRule.unmatchedA("OnlyA")));
            DiffSettingsStore.savePreset(store, preset);
            assertThat(Files.exists(locator.configDir().resolve("formats/diff/My Preset.json"))).isTrue();
            List<DiffPreset> presets = DiffSettingsStore.listPresets(store);
            assertThat(presets).hasSize(1);
            DiffPreset loaded = presets.get(0);
            assertThat(loaded.name()).isEqualTo("My Preset");
            assertThat(loaded.columns()).hasSize(3); // unmatched not stored
            assertThat(loaded.keyColumns()).containsExactly(new DiffPreset.KeyPair("ID", "ID"));
            assertThat(DiffSettingsStore.findPreset(store, "my preset")).isPresent();

            // Invalid presets rejected on save.
            assertThatThrownBy(() -> DiffSettingsStore.savePreset(store, new DiffPreset("Bad", List.of(
                    DiffColumnRule.mapped("A", "B"),
                    DiffColumnRule.mapped("A", "C")), null))).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> DiffSettingsStore.savePreset(store, new DiffPreset("Bad2", List.of(
                    DiffColumnRule.mapped("A", "B").withMode(DiffMatchMode.EXACT),
                    DiffColumnRule.mapped("C", "B")), null))).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> DiffSettingsStore.savePreset(store, new DiffPreset("Bad3", List.of(
                    new DiffColumnRule("A", "B", true, true, false, DiffMatchMode.EXACT,
                            BigDecimal.ZERO, BigDecimal.ZERO, false, false)), null)))
                    .isInstanceOf(IllegalArgumentException.class);

            // Malformed and newer preset files are reported and skipped.
            Path dir = locator.configDir().resolve("formats/diff");
            Files.writeString(dir.resolve("Broken.json"), "{not-json");
            Files.writeString(dir.resolve("Newer.json"), "{\"schemaVersion\":99,\"name\":\"Newer\"}");
            Files.writeString(dir.resolve("NewerConfig.json"), "{\"schemaVersion\":1,\"format\":\"diff\","
                    + "\"version\":99,\"name\":\"NewerConfig\",\"columns\":[]}");
            List<DiffPreset> afterBad = DiffSettingsStore.listPresets(store);
            assertThat(afterBad).extracting(DiffPreset::name).containsExactly("My Preset");
            assertThat(store.drainReadWarning()).isPresent();

            // Applying a preset resets defaults, applies mapped rules/key pairs, leaves unmatched default important.
            net.weichware.jtable.model.TableMeta metaA = new net.weichware.jtable.model.TableMeta(
                    new TableRef("PUBLIC", "A"), List.of(
                    col("ID", true, 1), col("NAME", false, 0), col("AMOUNT", false, 0), col("OnlyA", false, 0)));
            net.weichware.jtable.model.TableMeta metaB = new net.weichware.jtable.model.TableMeta(
                    new TableRef("PUBLIC", "B"), List.of(
                    col("id", true, 1), col("name", false, 0), col("amount", false, 0), col("OnlyB", false, 0)));
            DiffConfig base = new DiffConfig(DiffSource.table(new TableRef("PUBLIC", "A")),
                    DiffSource.table(new TableRef("PUBLIC", "B")),
                    List.of(DiffColumnRule.mapped("ID", "ID").withKey(true)),
                    DiffKeyResolution.PAIR_DUPLICATES_BY_ORDER, DiffConfig.CURRENT_VERSION);
            DiffSettingsStore.ApplyResult applied = DiffSettingsStore.apply(base, loaded, metaA, metaB);
            assertThat(applied.warnings()).isEmpty();
            assertThat(applied.config().keyResolution()).isEqualTo(DiffKeyResolution.REQUIRE_UNIQUE);
            assertThat(applied.config().rules()).extracting(DiffColumnRule::columnA, DiffColumnRule::columnB)
                    .containsExactly(
                            org.assertj.core.groups.Tuple.tuple("ID", "id"),
                            org.assertj.core.groups.Tuple.tuple("NAME", "name"),
                            org.assertj.core.groups.Tuple.tuple("AMOUNT", "amount"),
                            org.assertj.core.groups.Tuple.tuple("OnlyA", null),
                            org.assertj.core.groups.Tuple.tuple(null, "OnlyB"));
            assertThat(applied.config().rules().get(0).key()).isTrue();
            assertThat(applied.config().rules().get(1).mode()).isEqualTo(DiffMatchMode.TRIM_CASE_INSENSITIVE);
            assertThat(applied.config().rules().get(1).blankEqualsNull()).isTrue();
            assertThat(applied.config().rules().get(2).effectiveAbsoluteTolerance()).isEqualByComparingTo("0.5");
            assertThat(applied.config().rules().get(3).unimportant()).isFalse();
            assertThat(applied.config().rules().get(4).unimportant()).isFalse();

            // Skipped preset pair + skipped key pair warns and leaves all keys unselected.
            DiffPreset missing = new DiffPreset("Missing", List.of(
                    DiffColumnRule.mapped("ID", "id").withKey(true),
                    DiffColumnRule.mapped("GHOST", "ghost").withKey(true)), null);
            DiffSettingsStore.ApplyResult skipped = DiffSettingsStore.apply(base, missing, metaA, metaB);
            assertThat(skipped.warnings()).anyMatch(w -> w.contains("GHOST"));
            assertThat(skipped.warnings()).anyMatch(w -> w.toLowerCase().contains("key"));
            assertThat(skipped.config().rules().stream().noneMatch(DiffColumnRule::key)).isTrue();
            assertThat(skipped.config().keyResolution()).isEqualTo(DiffKeyResolution.REQUIRE_UNIQUE);
        }
    }


    @Test
    void malformedUnrelatedDefinitionDoesNotBlockTableDeleteAndPresetValidationRejectsInconsistency(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createTables(ws);
            TableRef a = new TableRef("PUBLIC", "A");
            TableRef b = new TableRef("PUBLIC", "B");
            TableRef c = new TableRef("PUBLIC", "C");
            DiffDefinitionRepository.save(ws, new DiffDefinition(a, "AB", simpleConfig(a, b)));
            ws.withConnection(cn -> {
                try (var ps = cn.prepareStatement("INSERT INTO _jtabular_diff_ "
                        + "(schema_name, table_name, diff_name, config_json) VALUES (?, ?, ?, ?)")) {
                    ps.setString(1, c.schema());
                    ps.setString(2, c.name());
                    ps.setString(3, "Broken");
                    ps.setString(4, "{not-json");
                    ps.executeUpdate();
                }
                return null;
            });
            TableAdminService.DeleteResult delete = TableAdminService.deleteTable(ws, a);
            assertThat(delete.warnings()).anyMatch(w -> w.contains("AB"));
            // Deleting a table anchored to malformed row still removes it (no config parse needed).
            TableAdminService.DeleteResult deleteC = TableAdminService.deleteTable(ws, c);
            assertThat(deleteC.warnings()).anyMatch(w -> w.contains("Broken"));

            assertThatThrownBy(() -> DiffSettingsStore.validatePreset(new DiffPreset("DupKeys",
                    List.of(DiffColumnRule.mapped("ID", "ID").withKey(true)), List.of(
                    new DiffPreset.KeyPair("ID", "ID"), new DiffPreset.KeyPair("ID", "ID")))))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> DiffSettingsStore.validatePreset(new DiffPreset("Mismatch",
                    List.of(DiffColumnRule.mapped("ID", "ID").withKey(true)), List.of())))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }


    @Test
    void lenientListingSkipsMalformedRowsWhileStrictListingRejectsAndUnmatchedRulesNormalize(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createTables(ws);
            TableRef a = new TableRef("PUBLIC", "A");
            TableRef b = new TableRef("PUBLIC", "B");
            DiffDefinitionRepository.save(ws, new DiffDefinition(a, "Good", simpleConfig(a, b)));
            ws.withConnection(cn -> {
                try (var ps = cn.prepareStatement("INSERT INTO _jtabular_diff_ "
                        + "(schema_name, table_name, diff_name, config_json) VALUES (?, ?, ?, ?)")) {
                    ps.setString(1, a.schema());
                    ps.setString(2, a.name());
                    ps.setString(3, "Broken");
                    ps.setString(4, "{\"version\":99}");
                    ps.executeUpdate();
                }
                return null;
            });
            assertThatThrownBy(() -> DiffDefinitionRepository.list(ws, a)).hasMessageContaining("newer");
            List<String> warnings = new ArrayList<>();
            List<DiffDefinition> lenient = ws.withConnection(c -> {
                try {
                    return DiffDefinitionRepository.listByTableALenient(c, a, warnings::add);
                } catch (java.sql.SQLException e) {
                    throw new RuntimeException(e);
                }
            });
            assertThat(lenient).extracting(DiffDefinition::name).containsExactly("Good");
            assertThat(warnings).hasSize(1);
            DiffSetupController controller = new DiffSetupController(ws, store, (label, cancel, task, progress,
                                                                         ok, err) -> {
                try {
                    ok.accept(task.run(cancel, progress));
                } catch (Throwable e) {
                    err.accept(e);
                }
                return () -> cancel.cancel();
            });
            assertThat(controller.listDefinitions(a)).extracting(DiffDefinition::name).containsExactly("Good");
            controller.close();
            // Repository read normalizes a hand-edited unmatched rule to canonical EXACT/zero.
            ws.withConnection(cn -> {
                try (var ps = cn.prepareStatement("UPDATE _jtabular_diff_ SET config_json = ? "
                        + "WHERE diff_name = 'Good'")) {
                    DiffConfig weird = new DiffConfig(DiffSource.table(a), DiffSource.table(b),
                            List.of(DiffColumnRule.mapped("ID", "ID"),
                                    new DiffColumnRule("NAME", null, false, false, false,
                                            DiffMatchMode.TRIM, BigDecimal.ZERO, BigDecimal.ZERO, true, false)),
                            DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION);
                    ps.setString(1, DiffConfig.Json.toJson(weird));
                    ps.executeUpdate();
                }
                return null;
            });
            DiffDefinition loaded = DiffDefinitionRepository.find(ws, a, "Good");
            DiffColumnRule unmatched = loaded.config().rules().get(1);
            assertThat(unmatched.mode()).isEqualTo(DiffMatchMode.EXACT);
            assertThat(unmatched.blankEqualsNull()).isFalse();
        }
    }

    private static net.weichware.jtable.model.ColumnMeta col(String name, boolean pk, int pkPos) {
        return new net.weichware.jtable.model.ColumnMeta(name, java.sql.Types.VARCHAR, "VARCHAR", 20, 0,
                true, pkPos, null, pk, pkPos, false, false, net.weichware.jtable.model.DataCategory.TEXT);
    }
}
