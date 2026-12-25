package net.weichware.jtable.model;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.storage.Workspace;
import net.weichware.jtable.views.ViewDefinition;
import net.weichware.jtable.views.ViewService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TableManagementTest {

    private static Workspace workspace(ConfigLocator locator, SettingsStore store) throws Exception {
        store.initialize();
        return Workspace.createInMemory(locator, store);
    }

    private static void execute(Workspace ws, String... sqls) {
        ws.withConnection(c -> {
            try (Statement st = c.createStatement()) {
                for (String sql : sqls) {
                    st.execute(sql);
                }
            }
            return null;
        });
    }

    private static long count(Workspace ws, String table) {
        return ws.withConnection(c -> {
            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM \"" + table + "\"")) {
                rs.next();
                return rs.getLong(1);
            }
        });
    }

    @Test
    void indexServiceCreatesListsValidatesDropsAndPersists(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            execute(ws, "CREATE TABLE t(id INT PRIMARY KEY, a VARCHAR(20), b INT)",
                    "INSERT INTO t VALUES (1, 'x', 10)");
            TableRef ref = new TableRef("PUBLIC", "T");
            long gen = ws.generation();
            IndexInfo created = IndexService.createIndex(ws, ref, new IndexService.CreateSpec("ux_t_a", true,
                    List.of(new IndexInfo.IndexColumn("A", false))));
            assertThat(created.unique()).isTrue();
            assertThat(created.columns()).containsExactly(new IndexInfo.IndexColumn("A", false));
            assertThat(ws.isDirty()).isTrue();
            assertThat(ws.generation()).isGreaterThan(gen);
            IndexInfo normal = IndexService.createIndex(ws, ref, new IndexService.CreateSpec("ix_t_ba", false,
                    List.of(new IndexInfo.IndexColumn("B", true), new IndexInfo.IndexColumn("A", false))));
            assertThat(normal.unique()).isFalse();
            assertThat(normal.columns()).extracting(IndexInfo.IndexColumn::columnName)
                    .containsExactly("B", "A");
            assertThat(normal.columns().get(0).descending()).isTrue();

            List<IndexInfo> listed = IndexService.listIndexes(ws, ref);
            assertThat(listed).extracting(IndexInfo::name).contains("ux_t_a", "ix_t_ba");
            IndexInfo pk = listed.stream().filter(IndexInfo::primaryKey).findFirst().orElseThrow();
            assertThat(pk.generated()).isTrue();
            assertThat(pk.columns()).extracting(IndexInfo.IndexColumn::columnName).containsExactly("ID");

            // Validation failures do not create indexes.
            assertThatThrownBy(() -> IndexService.createIndex(ws, ref, new IndexService.CreateSpec("ux_t_a", false,
                    List.of(new IndexInfo.IndexColumn("A", false)))))
                    .hasMessageContaining("already exists");
            assertThatThrownBy(() -> IndexService.createIndex(ws, ref, new IndexService.CreateSpec("ix_bad", false,
                    List.of(new IndexInfo.IndexColumn("NOPE", false)))))
                    .hasMessageContaining("Unknown column");
            assertThatThrownBy(() -> IndexService.createIndex(ws, ref, new IndexService.CreateSpec("ix_empty", false,
                    List.of()))).hasMessageContaining("at least one column");
            assertThatThrownBy(() -> IndexService.createIndex(ws, ref, new IndexService.CreateSpec("_jtabular_ix",
                    false, List.of(new IndexInfo.IndexColumn("A", false)))))
                    .hasMessageContaining("reserved");
            assertThatThrownBy(() -> IndexService.createIndex(ws, ref, new IndexService.CreateSpec("ix_dupcol",
                    false, List.of(new IndexInfo.IndexColumn("A", false),
                            new IndexInfo.IndexColumn("A", true)))))
                    .hasMessageContaining("more than once");
            assertThatThrownBy(() -> IndexService.dropIndex(ws, ref, "PRIMARY_KEY_" + pk.name().hashCode()))
                    .hasMessageContaining("not found");
            assertThatThrownBy(() -> IndexService.dropIndex(ws, ref, pk.name()))
                    .hasMessageContaining("cannot be dropped");
            IndexService.dropIndex(ws, ref, "ix_t_ba");
            assertThat(IndexService.listIndexes(ws, ref)).extracting(IndexInfo::name)
                    .contains("ux_t_a").doesNotContain("ix_t_ba");
            assertThatThrownBy(() -> IndexService.dropIndex(ws, ref, "ix_t_ba"))
                    .hasMessageContaining("not found");
        }
    }

    @Test
    void alterTableCopySwapUpdatesDataIndexesIdentityDefaultsAndMetadata(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            execute(ws, "CREATE TABLE orig(id INT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, "
                            + "name VARCHAR(20), amount DECIMAL(10,2), obsolete INT, "
                            + "fixed INT DEFAULT 7 NOT NULL)",
                    "INSERT INTO orig(name, amount, obsolete) VALUES ('a', 1.25, 1)",
                    "INSERT INTO orig(name, amount, obsolete) VALUES ('b', 2.50, 2)",
                    "INSERT INTO orig(name, amount, obsolete) VALUES ('c', 3.75, 3)");
            TableRef orig = new TableRef("PUBLIC", "ORIG");
            IndexService.createIndex(ws, orig, new IndexService.CreateSpec("ux_orig_name", true,
                    List.of(new IndexInfo.IndexColumn("NAME", false))));
            IndexService.createIndex(ws, orig, new IndexService.CreateSpec("ix_orig_amt", false,
                    List.of(new IndexInfo.IndexColumn("AMOUNT", true))));
            IndexService.createIndex(ws, orig, new IndexService.CreateSpec("ix_orig_obsolete", false,
                    List.of(new IndexInfo.IndexColumn("OBSOLETE", false))));
            ws.updateColumnSettings(orig, Map.of(
                    "NAME", Map.of("display.label", "Name Label"),
                    "OBSOLETE", Map.of("display.label", "Old")));
            ws.replaceStyleRules("TABLE", "PUBLIC.ORIG", List.of(
                    new StyleRule("TABLE", "PUBLIC.ORIG", 0, "OBSOLETE", "GT", "0", null,
                            -1, null, true, null),
                    new StyleRule("TABLE", "PUBLIC.ORIG", 1, "NAME", "EQ", "'a'", null,
                            -2, null, null, true)));
            ViewService.createView(ws, new ViewDefinition(orig, "v", "SELECT id, name FROM orig",
                    ViewDefinition.MODE_SQL, null, false));
            ws.updateViewColumnSettings(orig, "v", Map.of("NAME", Map.of("display.label", "View Name")));
            ws.replaceStyleRules("VIEW", "PUBLIC.ORIG#v", List.of(
                    new StyleRule("VIEW", "PUBLIC.ORIG#v", 0, "NAME", "EQ", "'a'", null,
                            null, -2, null, true)));

            TableModification spec = new TableModification(orig, "RENAMED_T", List.of(
                    new TableModification.ColumnDef("ID", "ID", "", false, true, true),
                    new TableModification.ColumnDef("NAME", "FULL_NAME", "VARCHAR(60)", true, false, false),
                    new TableModification.ColumnDef("AMOUNT", "AMOUNT", "DECIMAL(12,2)", true, false, false),
                    new TableModification.ColumnDef("FIXED", "FIXED", "INTEGER", false, false, false),
                    new TableModification.ColumnDef(null, "EXTRA", "VARCHAR(10)", true, false, false)));
            assertThat(TableAlterService.validate(ws, spec)).isEmpty();
            TableAlterService.AlterResult result = TableAlterService.alter(ws, spec);
            TableRef renamed = new TableRef("PUBLIC", "RENAMED_T");
            assertThat(result.oldRef()).isEqualTo(orig);
            assertThat(result.newRef()).isEqualTo(renamed);
            assertThat(result.rowCount()).isEqualTo(3);
            assertThat(result.indexes()).extracting(IndexInfo::name)
                    .containsExactlyInAnyOrder("ux_orig_name", "ix_orig_amt");
            assertThat(ws.listTables()).extracting(TableRef::name).containsExactly("RENAMED_T");
            assertThat(result.warnings()).anyMatch(w -> w.contains("v")).anyMatch(w -> w.contains("Dropped"));
            assertThat(result.warnings()).anyMatch(w -> w.contains("ix_orig_obsolete"));
            assertThat(result.indexes()).extracting(IndexInfo::name).doesNotContain("ix_orig_obsolete");
            assertThat(result.indexes()).filteredOn(i -> i.name().equals("ix_orig_amt")).singleElement()
                    .satisfies(i -> assertThat(i.columns())
                            .extracting(IndexInfo.IndexColumn::columnName).containsExactly("AMOUNT"));
            assertThat(result.indexes()).filteredOn(i -> i.name().equals("ux_orig_name")).singleElement()
                    .satisfies(i -> assertThat(i.columns())
                            .extracting(IndexInfo.IndexColumn::columnName).containsExactly("FULL_NAME"));

            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery(
                             "SELECT ID, FULL_NAME, AMOUNT, FIXED, EXTRA FROM RENAMED_T ORDER BY ID")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isEqualTo(1);
                    assertThat(rs.getString(2)).isEqualTo("a");
                    assertThat(rs.getBigDecimal(3)).isEqualByComparingTo("1.25");
                    assertThat(rs.getInt(4)).isEqualTo(7);
                    assertThat(rs.getObject(5)).isNull();
                }
                return null;
            });
            // Identity restarts after max id.
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.executeUpdate("INSERT INTO renamed_t(full_name, amount) VALUES ('d', 4.00)");
                }
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT MAX(id) FROM renamed_t")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isEqualTo(4);
                }
                return null;
            });
            // Indexes preserved on new table.
            assertThat(IndexService.listIndexes(ws, renamed)).extracting(IndexInfo::name)
                    .contains("ux_orig_name", "ix_orig_amt");
            // Table and column display metadata moved/removed; style rules moved/removed.
            assertThat(ws.effectiveSetting(renamed, "FULL_NAME", "display.label")).isEqualTo("Name Label");
            assertThat(ws.effectiveSetting(renamed, "OBSOLETE", "display.label")).isNotEqualTo("Old");
            // (obsolete key was removed; fallback is built-in, not the removed override)
            assertThat(ws.ownStyleRules("TABLE", "PUBLIC.RENAMED_T")).hasSize(1)
                    .allMatch(r -> r.columnName().equals("FULL_NAME"));
            assertThat(ws.ownStyleRules("VIEW", "PUBLIC.RENAMED_T#v")).hasSize(1)
                    .allMatch(r -> r.columnName().equals("NAME"));
            assertThat(ws.findView(renamed, "v")).isNotNull();
            assertThat(ws.findView(orig, "v")).isNull();
            // View column metadata moved to new table prefix.
            String viewLabel = ws.withConnection(c -> net.weichware.jtable.storage.FileSettings.getSetting(c,
                    net.weichware.jtable.storage.FileSettings.SCOPE_COLUMN, "PUBLIC.RENAMED_T#v:NAME",
                    "display.label"));
            assertThat(viewLabel).isEqualTo("View Name");
        }
    }

    @Test
    void alterTableFailureRestoresOriginalAndValidationRejectsBadSpecs(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            execute(ws, "CREATE TABLE bad(id INT PRIMARY KEY, v VARCHAR(20))",
                    "INSERT INTO bad VALUES (1, 'not-a-number')",
                    "CREATE TABLE other(id INT)");
            TableRef bad = new TableRef("PUBLIC", "BAD");
            TableModification badType = new TableModification(bad, "bad", List.of(
                    new TableModification.ColumnDef("ID", "ID", "INTEGER", false, true, false),
                    new TableModification.ColumnDef("V", "V", "INTEGER", true, false, false)));
            assertThat(TableAlterService.validate(ws, badType)).isEmpty();
            assertThatThrownBy(() -> TableAlterService.alter(ws, badType))
                    .isInstanceOf(TableAlterService.AlterException.class)
                    .hasMessageContaining("original table is unchanged")
                    .matches(e -> !((TableAlterService.AlterException) e).partialState());
            // Original table/data intact, temp table cleaned up, other table untouched.
            assertThat(ws.listTables()).extracting(TableRef::name).containsExactly("BAD", "OTHER");
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT v FROM bad WHERE id = 1")) {
                    rs.next();
                    assertThat(rs.getString(1)).isEqualTo("not-a-number");
                }
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery(
                             "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA='PUBLIC' "
                                     + "AND (TABLE_NAME LIKE '\\_JTABULAR\\_ALTER\\_%' ESCAPE '\\' "
                                     + "OR TABLE_NAME LIKE '\\_JTABULAR\\_BACKUP\\_%' ESCAPE '\\')")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isZero();
                }
                return null;
            });

            // Validation matrix.
            assertThat(TableAlterService.validate(ws, new TableModification(bad, "dup", List.of(
                    new TableModification.ColumnDef("ID", "ID", "INTEGER", false, true, false),
                    new TableModification.ColumnDef("V", "ID", "VARCHAR", true, false, false)))))
                    .anyMatch(e -> e.contains("duplicate"));
            assertThat(TableAlterService.validate(ws, new TableModification(bad, "dupCase", List.of(
                    new TableModification.ColumnDef("ID", "ID", "INTEGER", false, true, false),
                    new TableModification.ColumnDef("V", "Value", "VARCHAR", true, false, false),
                    new TableModification.ColumnDef("W", "value", "VARCHAR", true, false, false)))))
                    .anyMatch(e -> e.contains("duplicate"));
            assertThat(TableAlterService.validate(ws, new TableModification(bad, "_jtabular_x", List.of(
                    new TableModification.ColumnDef("ID", "ID", "INTEGER", false, true, false)))))
                    .anyMatch(e -> e.contains("reserved"));
            assertThat(TableAlterService.validate(ws, new TableModification(bad, "OTHER", List.of(
                    new TableModification.ColumnDef("ID", "ID", "INTEGER", false, true, false)))))
                    .anyMatch(e -> e.contains("already exists"));
            assertThat(TableAlterService.validate(ws, new TableModification(bad, "bad", List.of(
                    new TableModification.ColumnDef("ID", "ID", "INTEGER", true, true, false)))))
                    .anyMatch(e -> e.contains("NOT NULL"));
            assertThat(TableAlterService.validate(ws, new TableModification(bad, "bad", List.of(
                    new TableModification.ColumnDef("V", "V", "VARCHAR", false, false, true)))))
                    .anyMatch(e -> e.contains("integer"));
            assertThat(TableAlterService.validate(ws, new TableModification(bad, "bad", List.of(
                    new TableModification.ColumnDef("MISSING", "V", "VARCHAR", true, false, false)))))
                    .anyMatch(e -> e.contains("no longer exists"));
            assertThat(TableAlterService.validate(ws, new TableModification(bad, "bad", List.of(
                    new TableModification.ColumnDef("ID", "ID", "INTEGER(5)", false, true, false)))))
                    .anyMatch(e -> e.contains("does not take parameters"));
            assertThat(TableAlterService.validate(ws, new TableModification(bad, "bad", List.of())))
                    .anyMatch(e -> e.contains("at least one column"));
        }
    }

    @Test
    void alterTableInPlaceModifiesColumnsPreservesGeneratedDefaultsIdentityAndIndexes(@TempDir Path root)
            throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            execute(ws, "CREATE TABLE inp(id INT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, "
                            + "a INT, b VARCHAR(10), g INT GENERATED ALWAYS AS (a * 2), d INT DEFAULT 9 NOT NULL)",
                    "INSERT INTO inp(a, b) VALUES (5, 'old')");
            TableRef ref = new TableRef("PUBLIC", "INP");
            IndexService.createIndex(ws, ref, new IndexService.CreateSpec("ux_inp_a", true,
                    List.of(new IndexInfo.IndexColumn("A", false))));
            TableModification spec = new TableModification(ref, "INP", List.of(
                    new TableModification.ColumnDef("ID", "ID", "", false, true, true),
                    new TableModification.ColumnDef("A", "A", "BIGINT", true, false, false),
                    new TableModification.ColumnDef(null, "NEWCOL", "VARCHAR(5)", true, false, false),
                    new TableModification.ColumnDef("G", "G", "", true, false, false),
                    new TableModification.ColumnDef("D", "D", "INTEGER", false, false, false)));
            TableAlterService.AlterResult result = TableAlterService.alter(ws, spec);
            assertThat(result.rowCount()).isEqualTo(1);
            assertThat(result.newRef()).isEqualTo(ref);
            assertThat(IndexService.listIndexes(ws, ref)).filteredOn(i -> i.name().equals("ux_inp_a"))
                    .singleElement().satisfies(i -> assertThat(i.columns())
                            .extracting(IndexInfo.IndexColumn::columnName).containsExactly("A"));
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT ID, A, NEWCOL, G, D FROM INP")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isEqualTo(1);
                    assertThat(rs.getLong(2)).isEqualTo(5);
                    assertThat(rs.getObject(3)).isNull();
                    assertThat(rs.getInt(4)).isEqualTo(10);
                    assertThat(rs.getInt(5)).isEqualTo(9);
                }
                try (Statement st = c.createStatement()) {
                    st.executeUpdate("INSERT INTO INP(a) VALUES (7)");
                }
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery(
                             "SELECT ID, A, NEWCOL, G, D FROM INP ORDER BY ID DESC LIMIT 1")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isEqualTo(2);
                    assertThat(rs.getInt(4)).isEqualTo(14);
                    assertThat(rs.getInt(5)).isEqualTo(9);
                }
                return null;
            });
            assertThat(TableAlterService.validate(ws, new TableModification(ref, "INP", List.of(
                    new TableModification.ColumnDef("ID", "ID", "INTEGER", false, true, false),
                    new TableModification.ColumnDef("A", "A", "BIGINT", true, false, false),
                    new TableModification.ColumnDef("G", "G", "INTEGER", true, false, false),
                    new TableModification.ColumnDef("D", "D", "INTEGER", false, false, false)))))
                    .isEmpty();
        }
    }

    @Test
    void appContextRunsSchemaTasksOffEdtAndRestoresBusyState(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        net.weichware.jtable.app.AppContext context = net.weichware.jtable.app.AppContext.start(locator);
        try {
            execute(context.workspace(), "CREATE TABLE ctx_t(id INT PRIMARY KEY, v VARCHAR(10))",
                    "INSERT INTO ctx_t VALUES (1, 'x')");
            java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.atomic.AtomicReference<TableAlterService.AlterResult> result =
                    new java.util.concurrent.atomic.AtomicReference<>();
            java.util.concurrent.atomic.AtomicReference<String> error =
                    new java.util.concurrent.atomic.AtomicReference<>();
            context.runSchemaTaskAsync("Modifying…", ws -> IndexService.createIndex(ws,
                            new TableRef("PUBLIC", "CTX_T"), new IndexService.CreateSpec("ix_ctx_v", false,
                                    List.of(new IndexInfo.IndexColumn("V", false)))),
                    created -> {
                        result.set(null);
                        done.countDown();
                    }, failure -> {
                        error.set(failure.message());
                        done.countDown();
                    });
            assertThat(done.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            org.junit.jupiter.api.Assertions.assertNull(error.get());
            org.junit.jupiter.api.Assertions.assertFalse(context.isLifecycleBusy());
            assertThat(context.workspace().isDirty()).isTrue();
            assertThat(IndexService.listIndexes(context.workspace(), new TableRef("PUBLIC", "CTX_T")))
                    .extracting(IndexInfo::name).contains("ix_ctx_v");
            java.util.concurrent.CountDownLatch partialDone = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.atomic.AtomicReference<net.weichware.jtable.app.AppContext.SchemaTaskFailure> partialFailure =
                    new java.util.concurrent.atomic.AtomicReference<>();
            context.runSchemaTaskAsync("Failing…", ws -> {
                throw new TableAlterService.AlterException("partial failure", true, null);
            }, ignored -> partialDone.countDown(), failure -> {
                partialFailure.set(failure);
                partialDone.countDown();
            });
            assertThat(partialDone.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(partialFailure.get()).isNotNull();
            assertThat(partialFailure.get().partialState()).isTrue();
            assertThat(partialFailure.get().message()).contains("partial failure");
            org.junit.jupiter.api.Assertions.assertFalse(context.isLifecycleBusy());
        } finally {
            context.jdbcConnections().close();
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void alterTableConvertsColumnToIdentityAndRejectsMultipleIdentities(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            execute(ws, "CREATE TABLE seq(id INT PRIMARY KEY, v VARCHAR(10))",
                    "INSERT INTO seq VALUES (5, 'five')");
            TableRef ref = new TableRef("PUBLIC", "SEQ");
            TableModification makeIdentity = new TableModification(ref, "SEQ", List.of(
                    new TableModification.ColumnDef("ID", "ID", "", false, true, true),
                    new TableModification.ColumnDef("V", "V", "VARCHAR(10)", true, false, false)));
            TableAlterService.alter(ws, makeIdentity);
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.executeUpdate("INSERT INTO seq(v) VALUES ('six')");
                }
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT MAX(id) FROM seq")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isEqualTo(6);
                }
                return null;
            });
            TableModification twoIdentities = new TableModification(ref, "SEQ", List.of(
                    new TableModification.ColumnDef("ID", "ID", "", false, true, true),
                    new TableModification.ColumnDef("V", "V", "INTEGER", false, false, true)));
            assertThat(TableAlterService.validate(ws, twoIdentities))
                    .anyMatch(e -> e.contains("At most one identity"));
        }
    }

    @Test
    void renameAndModifyPreserveConstraintsExactTypesIdentityModeAndCompositePkOrder(@TempDir Path root)
            throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            execute(ws, "CREATE TABLE parent(id INT PRIMARY KEY)",
                    "INSERT INTO parent VALUES (1)",
                    "CREATE TABLE cons(id INT GENERATED ALWAYS AS IDENTITY, code VARCHAR_IGNORECASE(10), "
                            + "amount REAL, bin BINARY(4), p_id INT, a INT, b INT, "
                            + "CONSTRAINT uq_cons_code UNIQUE(code), "
                            + "CONSTRAINT ck_cons_amount CHECK (amount > 0), "
                            + "CONSTRAINT fk_cons_parent FOREIGN KEY (p_id) REFERENCES parent(id), "
                            + "CONSTRAINT pk_cons PRIMARY KEY (b, a))",
                    "INSERT INTO cons(code, amount, bin, p_id, a, b) VALUES ('AbC', 1.5, X'0102', 1, 10, 20)");
            TableRef cons = new TableRef("PUBLIC", "CONS");
            TableAlterService.AlterResult renamed = TableAdminService.renameTable(ws, cons, "CONS2");
            TableRef cons2 = new TableRef("PUBLIC", "CONS2");
            assertThat(renamed.newRef()).isEqualTo(cons2);
            TableMeta meta = ws.loadTable(cons2);
            assertThat(meta.column("CODE").typeName()).containsIgnoringCase("IGNORECASE");
            assertThat(meta.column("AMOUNT").typeName()).isEqualToIgnoringCase("REAL");
            assertThat(meta.column("BIN").typeName()).containsIgnoringCase("BINARY");
            assertThat(meta.primaryKeyColumns()).extracting(ColumnMeta::name).containsExactly("B", "A");
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery(
                             "SELECT IDENTITY_GENERATION FROM INFORMATION_SCHEMA.COLUMNS "
                                     + "WHERE TABLE_NAME='CONS2' AND COLUMN_NAME='ID'")) {
                    rs.next();
                    assertThat(rs.getString(1)).isEqualTo("ALWAYS");
                }
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM CONS2 WHERE code = 'abc'")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isEqualTo(1);
                }
                return null;
            });

            // Non-pure modify (add a column) preserves constraints/types/identity/PK order.
            List<TableModification.ColumnDef> cols = new ArrayList<>();
            for (ColumnMeta col : meta.columns()) {
                cols.add(new TableModification.ColumnDef(col.name(), col.name(), TableAlterService.sqlType(col),
                        col.nullable(), col.primaryKey(), col.identity(),
                        col.primaryKey() ? col.pkPosition() : 0));
            }
            cols.add(new TableModification.ColumnDef(null, "EXTRA", "VARCHAR(10)", true, false, false));
            TableAlterService.AlterResult modified = TableAlterService.alter(ws,
                    new TableModification(cons2, "CONS2", cols));
            assertThat(modified.warnings()).isEmpty();
            TableMeta after = ws.loadTable(cons2);
            assertThat(after.column("CODE").typeName()).containsIgnoringCase("IGNORECASE");
            assertThat(after.column("AMOUNT").typeName()).isEqualToIgnoringCase("REAL");
            assertThat(after.column("BIN").typeName()).containsIgnoringCase("BINARY");
            assertThat(after.primaryKeyColumns()).extracting(ColumnMeta::name).containsExactly("B", "A");
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery(
                             "SELECT IDENTITY_GENERATION FROM INFORMATION_SCHEMA.COLUMNS "
                                     + "WHERE TABLE_NAME='CONS2' AND COLUMN_NAME='ID'")) {
                    rs.next();
                    assertThat(rs.getString(1)).isEqualTo("ALWAYS");
                }
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM CONS2 WHERE code = 'abc'")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isEqualTo(1);
                }
                return null;
            });
            assertThatThrownBy(() -> execute(ws,
                    "INSERT INTO cons2(code, amount, bin, p_id, a, b) VALUES ('abc', 1, X'03', 1, 1, 2)"))
                    .hasMessageContaining("Unique index or primary key violation");
            assertThatThrownBy(() -> execute(ws,
                    "INSERT INTO cons2(code, amount, bin, p_id, a, b) VALUES ('new', -1, X'03', 1, 1, 2)"))
                    .hasMessageContaining("Check constraint violation");
            assertThatThrownBy(() -> execute(ws,
                    "INSERT INTO cons2(code, amount, bin, p_id, a, b) VALUES ('new', 1, X'03', 99, 1, 2)"))
                    .hasMessageContaining("Referential integrity constraint violation");
            assertThatThrownBy(() -> execute(ws,
                    "INSERT INTO cons2(id, code, amount, bin, p_id, a, b) VALUES (99, 'x', 1, X'03', 1, 1, 2)"))
                    .as("ALWAYS identity must reject explicit values");
        }
    }

    @Test
    void selfReferencingForeignKeyIsPreservedAcrossNonPureModify(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            execute(ws, "CREATE TABLE selfref(id INT PRIMARY KEY, parent_id INT, "
                            + "CONSTRAINT fk_self FOREIGN KEY (parent_id) REFERENCES selfref(id))",
                    "INSERT INTO selfref VALUES (1, NULL)",
                    "INSERT INTO selfref VALUES (2, 1)");
            TableRef ref = new TableRef("PUBLIC", "SELFREF");
            TableMeta meta = ws.loadTable(ref);
            List<TableModification.ColumnDef> cols = new ArrayList<>();
            for (ColumnMeta col : meta.columns()) {
                cols.add(new TableModification.ColumnDef(col.name(), col.name(), TableAlterService.sqlType(col),
                        col.nullable(), col.primaryKey(), col.identity(),
                        col.primaryKey() ? col.pkPosition() : 0));
            }
            cols.add(new TableModification.ColumnDef(null, "EXTRA", "VARCHAR(5)", true, false, false));
            TableAlterService.AlterResult result = TableAlterService.alter(ws,
                    new TableModification(ref, "SELFREF", cols));
            assertThat(result.warnings()).isEmpty();
            execute(ws, "INSERT INTO selfref(id, parent_id) VALUES (3, 2)");
            assertThatThrownBy(() -> execute(ws, "INSERT INTO selfref(id, parent_id) VALUES (4, 99)"))
                    .hasMessageContaining("Referential integrity constraint violation");
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery(
                             "SELECT CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS "
                                     + "WHERE TABLE_NAME='SELFREF' AND CONSTRAINT_TYPE='FOREIGN KEY'")) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getString(1)).isEqualTo("FK_SELF");
                }
                return null;
            });
        }
    }

    @Test
    void foreignKeyReferencesBlockModifyButAllowNativeRename(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            execute(ws, "CREATE TABLE parent2(id INT PRIMARY KEY)",
                    "CREATE TABLE child(cid INT, p_id INT, CONSTRAINT fk_child_parent FOREIGN KEY (p_id) "
                            + "REFERENCES parent2(id))",
                    "INSERT INTO parent2 VALUES (1)",
                    "INSERT INTO child VALUES (1, 1)");
            TableRef parent = new TableRef("PUBLIC", "PARENT2");
            TableMeta meta = ws.loadTable(parent);
            List<TableModification.ColumnDef> identityCols = new ArrayList<>();
            List<TableModification.ColumnDef> cols = new ArrayList<>();
            for (ColumnMeta col : meta.columns()) {
                TableModification.ColumnDef def = new TableModification.ColumnDef(col.name(), col.name(),
                        TableAlterService.sqlType(col), col.nullable(), col.primaryKey(), col.identity());
                identityCols.add(def);
                cols.add(def);
            }
            // Case-only name submission with identical columns is a no-op even with external FKs.
            assertThat(TableAlterService.validate(ws, new TableModification(parent, "parent2", identityCols)))
                    .isEmpty();
            TableAlterService.AlterResult unchanged = TableAlterService.alter(ws,
                    new TableModification(parent, "parent2", identityCols));
            assertThat(unchanged.newRef()).isEqualTo(parent);
            assertThat(unchanged.rowCount()).isEqualTo(1);
            cols.add(new TableModification.ColumnDef(null, "EXTRA", "VARCHAR(5)", true, false, false));
            assertThat(TableAlterService.validate(ws, new TableModification(parent, "PARENT2", cols)))
                    .anyMatch(e -> e.contains("referenced by foreign key"));
            TableAlterService.AlterResult renamed = TableAdminService.renameTable(ws, parent, "PARENT3");
            assertThat(renamed.newRef().name()).isEqualTo("PARENT3");
            execute(ws, "INSERT INTO PARENT3 VALUES (2)", "INSERT INTO child VALUES (2, 2)");
            assertThatThrownBy(() -> execute(ws, "INSERT INTO child VALUES (3, 99)"))
                    .hasMessageContaining("Referential integrity constraint violation");
        }
    }

    @Test
    void incompatibleTypeChangeDropsDefaultWithWarningAndGeneratedReferencesValidate(@TempDir Path root)
            throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            execute(ws, "CREATE TABLE defs(a VARCHAR(10) DEFAULT '1')",
                    "INSERT INTO defs VALUES ('2')");
            TableRef defs = new TableRef("PUBLIC", "DEFS");
            TableAlterService.AlterResult altered = TableAlterService.alter(ws, new TableModification(defs, "DEFS",
                    List.of(new TableModification.ColumnDef("A", "A", "INTEGER", true, false, false))));
            assertThat(altered.warnings()).anyMatch(w -> w.contains("Default") && w.contains("dropped"));
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery(
                             "SELECT COLUMN_DEFAULT FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME='DEFS' "
                                     + "AND COLUMN_NAME='A'")) {
                    rs.next();
                    assertThat(rs.getString(1)).isNull();
                }
                try (Statement st = c.createStatement()) {
                    st.executeUpdate("INSERT INTO defs DEFAULT VALUES");
                }
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM defs WHERE a IS NULL")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isEqualTo(1);
                }
                return null;
            });

            execute(ws, "CREATE TABLE gen(a INT, b INT GENERATED ALWAYS AS (a + 1))",
                    "INSERT INTO gen(a) VALUES (1)");
            TableRef gen = new TableRef("PUBLIC", "GEN");
            TableModification renameRef = new TableModification(gen, "GEN", List.of(
                    new TableModification.ColumnDef("A", "A2", "INTEGER", true, false, false),
                    new TableModification.ColumnDef("B", "B", "INTEGER", true, false, false)));
            assertThat(TableAlterService.validate(ws, renameRef))
                    .anyMatch(e -> e.contains("generated expression references column \"A\""));

            execute(ws, "CREATE TABLE lit(a INT, b VARCHAR GENERATED ALWAYS AS "
                    + "(CASE WHEN 1 > 0 THEN 'A' ELSE 'B' END))", "INSERT INTO lit(a) VALUES (1)");
            TableRef lit = new TableRef("PUBLIC", "LIT");
            TableModification literalRename = new TableModification(lit, "LIT", List.of(
                    new TableModification.ColumnDef("A", "A2", "INTEGER", true, false, false),
                    new TableModification.ColumnDef("B", "B", "VARCHAR", true, false, false)));
            assertThat(TableAlterService.validate(ws, literalRename)).isEmpty();
            TableAlterService.alter(ws, literalRename);
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT A2, B FROM LIT")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isEqualTo(1);
                    assertThat(rs.getString(2)).isEqualTo("A");
                }
                return null;
            });
        }
    }

    @Test
    void replacingAllColumnsHandlesNullableIdentityAndRejectsNotNullWithoutDefault(@TempDir Path root)
            throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            execute(ws, "CREATE TABLE all1(a INT, b INT)",
                    "INSERT INTO all1 VALUES (1, 1)", "INSERT INTO all1 VALUES (2, 2)");
            TableRef all1 = new TableRef("PUBLIC", "ALL1");
            TableAlterService.alter(ws, new TableModification(all1, "ALL1", List.of(
                    new TableModification.ColumnDef(null, "N", "VARCHAR(5)", true, false, false))));
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT COUNT(*), COUNT(N) FROM all1")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isEqualTo(2);
                    assertThat(rs.getInt(2)).isZero();
                }
                return null;
            });
            execute(ws, "CREATE TABLE all2(a INT)", "INSERT INTO all2 VALUES (1)", "INSERT INTO all2 VALUES (2)");
            TableRef all2 = new TableRef("PUBLIC", "ALL2");
            TableAlterService.alter(ws, new TableModification(all2, "ALL2", List.of(
                    new TableModification.ColumnDef(null, "ID", "INTEGER", false, true, true))));
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT ID FROM all2 ORDER BY ID")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isEqualTo(1);
                    rs.next();
                    assertThat(rs.getInt(1)).isEqualTo(2);
                }
                return null;
            });
            execute(ws, "CREATE TABLE all3(a INT)", "INSERT INTO all3 VALUES (1)");
            TableRef all3 = new TableRef("PUBLIC", "ALL3");
            assertThatThrownBy(() -> TableAlterService.alter(ws, new TableModification(all3, "ALL3", List.of(
                    new TableModification.ColumnDef(null, "N", "INTEGER", false, false, false)))))
                    .isInstanceOf(TableAlterService.AlterException.class)
                    .hasMessageContaining("Cannot preserve 1 row(s)");
            assertThat(ws.loadTable(all3).columns()).extracting(ColumnMeta::name).containsExactly("A");
            execute(ws, "CREATE TABLE all4(a INT)", "INSERT INTO all4 VALUES (1)");
            TableRef all4 = new TableRef("PUBLIC", "ALL4");
            assertThatThrownBy(() -> TableAlterService.alter(ws, new TableModification(all4, "ALL4", List.of(
                    new TableModification.ColumnDef(null, "ID", "INTEGER", false, true, true),
                    new TableModification.ColumnDef(null, "N", "INTEGER", false, false, false)))))
                    .isInstanceOf(TableAlterService.AlterException.class)
                    .hasMessageContaining("NOT NULL column(s) [N] have no default");
        }
    }

    @Test
    void renameDeleteUpdateViewsMetadataAndWarn(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            execute(ws, "CREATE TABLE parent(id INT PRIMARY KEY, name VARCHAR(20))",
                    "CREATE TABLE keep_me(id INT PRIMARY KEY)",
                    "INSERT INTO parent VALUES (1, 'p')");
            TableRef parent = new TableRef("PUBLIC", "PARENT");
            TableRef keep = new TableRef("PUBLIC", "KEEP_ME");
            ViewService.createView(ws, new ViewDefinition(parent, "pv", "SELECT id, name FROM parent",
                    ViewDefinition.MODE_SQL, null, false));
            ws.updateColumnSettings(parent, Map.of("NAME", Map.of("display.label", "PN")));
            ws.replaceStyleRules("TABLE", "PUBLIC.PARENT", List.of(
                    new StyleRule("TABLE", "PUBLIC.PARENT", 0, "NAME", "EQ", "'p'", null, -1, null, null, null)));
            ws.updateColumnSettings(keep, Map.of("ID", Map.of("display.label", "KID")));

            TableAlterService.AlterResult renamed = TableAdminService.renameTable(ws, parent, "PARENT2");
            TableRef renamedRef = new TableRef("PUBLIC", "PARENT2");
            assertThat(renamed.newRef()).isEqualTo(renamedRef);
            assertThat(renamed.warnings()).anyMatch(w -> w.contains("pv"));
            assertThat(ws.findView(renamedRef, "pv")).isNotNull();
            assertThat(ws.findView(parent, "pv")).isNull();
            assertThat(ws.effectiveSetting(renamedRef, "NAME", "display.label")).isEqualTo("PN");
            assertThat(ws.ownStyleRules("TABLE", "PUBLIC.PARENT2")).hasSize(1);
            assertThat(ws.ownStyleRules("TABLE", "PUBLIC.PARENT")).isEmpty();
            assertThat(TableAdminService.renameTable(ws, renamedRef, "PARENT").newRef())
                    .isEqualTo(parent); // rename back
            assertThat(ws.findView(parent, "pv")).isNotNull();

            TableAdminService.DeleteResult deleted = TableAdminService.deleteTable(ws, parent);
            assertThat(deleted.removedViews()).containsExactly("pv");
            assertThat(deleted.warnings()).anyMatch(w -> w.contains("pv"));
            assertThat(ws.listTables()).extracting(TableRef::name).containsExactly("KEEP_ME");
            assertThat(ws.findView(parent, "pv")).isNull();
            assertThat(ws.ownStyleRules("TABLE", "PUBLIC.PARENT")).isEmpty();
            assertThat(ws.effectiveSetting(keep, "ID", "display.label")).isEqualTo("KID");
            assertThat(count(ws, "KEEP_ME")).isZero();
            assertThatThrownBy(() -> TableAdminService.deleteTable(ws, parent))
                    .isInstanceOf(TableAdminService.TableAdminException.class)
                    .hasMessageContaining("not found");
        }
    }

    @Test
    void generatedColumnsArePreservedWhenUntouchedAndProtectedFromModification(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspace(locator, store)) {
            execute(ws, "CREATE TABLE g(id INT PRIMARY KEY, a INT, b INT GENERATED ALWAYS AS (a + 1))",
                    "INSERT INTO g(id, a) VALUES (1, 10)");
            TableRef ref = new TableRef("PUBLIC", "G");
            TableAlterService.AlterResult renamed = TableAdminService.renameTable(ws, ref, "G2");
            assertThat(renamed.warnings()).isEmpty();
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT a, b FROM \"G2\"")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isEqualTo(10);
                    assertThat(rs.getInt(2)).isEqualTo(11);
                }
                return null;
            });
            TableRef g2 = new TableRef("PUBLIC", "G2");
            TableModification changeGenerated = new TableModification(g2, "g2", List.of(
                    new TableModification.ColumnDef("ID", "ID", "INTEGER", false, true, false),
                    new TableModification.ColumnDef("A", "A", "INTEGER", true, false, false),
                    new TableModification.ColumnDef("B", "B", "VARCHAR", true, false, false)));
            assertThat(TableAlterService.validate(ws, changeGenerated))
                    .anyMatch(e -> e.contains("generated columns cannot change type"));
            TableModification renameGenerated = new TableModification(g2, "g2", List.of(
                    new TableModification.ColumnDef("ID", "ID", "INTEGER", false, true, false),
                    new TableModification.ColumnDef("A", "A", "INTEGER", true, false, false),
                    new TableModification.ColumnDef("B", "c", "INTEGER", true, false, false)));
            assertThat(TableAlterService.validate(ws, renameGenerated))
                    .anyMatch(e -> e.contains("generated columns cannot be renamed"));
        }
    }
}
