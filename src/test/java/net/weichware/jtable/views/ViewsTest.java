package net.weichware.jtable.views;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ColumnDisplay;
import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.grid.FilterSet;
import net.weichware.jtable.grid.GridBackend;
import net.weichware.jtable.grid.GridDataController;
import net.weichware.jtable.grid.SortDirection;
import net.weichware.jtable.grid.SortKey;
import net.weichware.jtable.grid.ColumnFilter;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.StyleOperator;
import net.weichware.jtable.model.StyleRule;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.query.ResultMaterializer;
import net.weichware.jtable.storage.FileSettings;
import net.weichware.jtable.storage.MetadataSchema;
import net.weichware.jtable.storage.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ViewsTest {

    private static Workspace workspaceWithTables(ConfigLocator locator, SettingsStore store) throws Exception {
        store.initialize();
        Workspace workspace = Workspace.createInMemory(locator, store);
        workspace.withConnection(c -> {
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TABLE employees(id INT PRIMARY KEY, name VARCHAR(30), manager_id INT, "
                        + "salary DECIMAL(10,2), hired DATE, active BOOLEAN)");
                st.execute("INSERT INTO employees VALUES (1, 'Ada', NULL, 100.50, DATE '2020-01-02', TRUE)");
                st.execute("INSERT INTO employees VALUES (2, 'Bob', 1, 80.25, DATE '2021-03-04', TRUE)");
                st.execute("INSERT INTO employees VALUES (3, 'Cid', 1, 90.00, DATE '2022-05-06', FALSE)");
                st.execute("CREATE TABLE departments(id INT PRIMARY KEY, label VARCHAR(30))");
                st.execute("INSERT INTO departments VALUES (10, 'Engineering')");
                st.execute("INSERT INTO departments VALUES (20, 'Sales')");
            }
            return null;
        });
        return workspace;
    }

    private static TableMeta metaFor(String... names) {
        List<ColumnMeta> columns = new ArrayList<>();
        for (int i = 0; i < names.length; i++) {
            columns.add(new ColumnMeta(names[i], java.sql.Types.VARCHAR, "VARCHAR", 255, 0, true, i + 1,
                    null, false, 0, false, false, DataCategory.TEXT));
        }
        return new TableMeta(new TableRef("RESULT", "VIEW"), columns);
    }

    @Test
    void validatorAcceptsSelectsAndRejectsInvalidInput(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspaceWithTables(locator, store)) {
            ws.withConnection(c -> {
                assertThat(ViewValidator.validate(c, null).valid()).isFalse();
                assertThat(ViewValidator.validate(c, "  ").errorMessage()).contains("empty");
                assertThat(ViewValidator.validate(c, "SELECT 1 AS a; SELECT 2 AS b").valid()).isFalse();
                assertThat(ViewValidator.validate(c, "UPDATE employees SET name = 'x'").errorMessage())
                        .contains("SELECT or WITH");
                assertThat(ViewValidator.validate(c, "SELECT * FROM missing_table").valid()).isFalse();

                ViewValidator.ValidationResult comment = ViewValidator.validate(c,
                        "-- leading comment\n/* block */ SELECT id AS id FROM employees ORDER BY id");
                assertThat(comment.valid()).isTrue();
                assertThat(comment.labels()).containsExactly("ID");
                ViewValidator.ValidationResult with = ViewValidator.validate(c,
                        "WITH x AS (SELECT id FROM employees) SELECT DISTINCT id FROM x ORDER BY id;");
                assertThat(with.valid()).isTrue();
                assertThat(with.labels()).containsExactly("ID");

                assertThat(ViewValidator.validate(c, "SELECT id FROM employees WHERE id = ?").errorMessage())
                        .contains("?");
                assertThat(ViewValidator.validate(c,
                        "SELECT '?' AS \"q?\" FROM employees -- ?\n").valid()).isTrue();
                assertThat(ViewValidator.validate(c, "SELECT $$?$$ AS q FROM employees").valid()).isTrue();

                ViewValidator.ValidationResult duplicate = ViewValidator.validate(c,
                        "SELECT id AS x, id AS x FROM employees");
                assertThat(duplicate.valid()).isFalse();
                assertThat(duplicate.errorMessage().toLowerCase()).contains("alias columns uniquely");

                ViewValidator.ValidationResult typed = ViewValidator.validate(c,
                        "SELECT 1 AS \"Id\", 'a' AS \"Name\", DATE '2024-01-02' AS \"Day\", "
                                + "CAST(1.25 AS DECIMAL(5,2)) AS \"Amount\" FROM employees LIMIT 1");
                assertThat(typed.valid()).isTrue();
                assertThat(typed.labels()).containsExactly("Id", "Name", "Day", "Amount");
                assertThat(typed.meta().column("Id").category()).isEqualTo(DataCategory.INTEGER);
                assertThat(typed.meta().column("Day").category()).isEqualTo(DataCategory.DATE);
                assertThat(typed.meta().column("Amount").category()).isEqualTo(DataCategory.DECIMAL);

                ViewValidator.PreviewResult preview = ViewValidator.preview(c,
                        "SELECT id AS id, name AS name FROM employees ORDER BY id", 2);
                assertThat(preview.valid()).isTrue();
                assertThat(preview.rows().length).isEqualTo(2);
                assertThat(preview.rows()[0][0]).isEqualTo(1);
                assertThat(preview.rows()[0][1]).isEqualTo("Ada");
                return null;
            });
        }
    }

    @Test
    void builderGeneratesExecutableJoinsAliasesAndTypedLiteralsAndValidates(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspaceWithTables(locator, store)) {
            TableRef employees = new TableRef("PUBLIC", "EMPLOYEES");
            TableRef departments = new TableRef("PUBLIC", "DEPARTMENTS");
            ViewBuilderSpec selfJoin = new ViewBuilderSpec("t1",
                    List.of(new ViewBuilderSpec.Join(ViewBuilderSpec.JoinType.LEFT, "PUBLIC", "EMPLOYEES", "t2",
                            List.of(new ViewBuilderSpec.Condition("t1", "MANAGER_ID", "t2", "ID")))),
                    List.of(new ViewBuilderSpec.Column("t1", "ID", "id"),
                            new ViewBuilderSpec.Column("t1", "NAME", "name"),
                            new ViewBuilderSpec.Column("t2", "NAME", "manager"),
                            new ViewBuilderSpec.Column("t1", "SALARY", "salary")),
                    List.of(new ViewBuilderSpec.Filter("t1", "SALARY", "GE", "80", null,
                                    DataCategory.DECIMAL),
                            new ViewBuilderSpec.Filter("t1", "NAME", "STARTS_WITH", "A", null,
                                    DataCategory.TEXT),
                            new ViewBuilderSpec.Filter("t2", "NAME", "IS_NULL", null, null,
                                    DataCategory.TEXT)));
            String sql = ViewBuilderSql.generateSql(employees, selfJoin);
            assertThat(sql).contains("\"PUBLIC\".\"EMPLOYEES\" \"t1\"");
            assertThat(sql).contains("LEFT JOIN \"PUBLIC\".\"EMPLOYEES\" \"t2\" ON \"t1\".\"MANAGER_ID\" = \"t2\".\"ID\"");
            assertThat(sql).contains("WHERE \"t1\".\"SALARY\" >= 80");
            assertThat(sql).contains("CAST(\"t1\".\"NAME\" AS VARCHAR) LIKE 'A%' ESCAPE '\\'");
            assertThat(sql).contains("\"t2\".\"NAME\" IS NULL");
            ViewValidator.ValidationResult result = ViewValidator.validate(ws, sql);
            assertThat(result.valid()).as(sql + " -> " + result.errorMessage()).isTrue();
            ViewValidator.PreviewResult preview = ViewValidator.preview(ws, sql, 10);
            assertThat(preview.valid()).isTrue();
            assertThat(preview.rows().length).isEqualTo(1);
            assertThat(preview.rows()[0][0]).isEqualTo(1);
            assertThat(preview.rows()[0][1]).isEqualTo("Ada");
            assertThat(preview.rows()[0][2]).isNull();
            assertThat(preview.rows()[0][3].toString()).isEqualTo("100.50");

            // Cross join and all outer join types execute in H2.
            for (ViewBuilderSpec.JoinType type : List.of(ViewBuilderSpec.JoinType.INNER,
                    ViewBuilderSpec.JoinType.LEFT, ViewBuilderSpec.JoinType.RIGHT,
                    ViewBuilderSpec.JoinType.FULL, ViewBuilderSpec.JoinType.CROSS)) {
                List<ViewBuilderSpec.Condition> conditions = type == ViewBuilderSpec.JoinType.CROSS
                        ? List.of()
                        : List.of(new ViewBuilderSpec.Condition("t1", "ID", "t2", "ID"));
                ViewBuilderSpec joinSpec = new ViewBuilderSpec("t1",
                        List.of(new ViewBuilderSpec.Join(type, "PUBLIC", "DEPARTMENTS", "t2", conditions)),
                        List.of(new ViewBuilderSpec.Column("t1", "ID", "id"),
                                new ViewBuilderSpec.Column("t2", "ID", "dept_id")),
                        List.of());
                String joinSql = ViewBuilderSql.generateSql(employees, joinSpec);
                if (type != ViewBuilderSpec.JoinType.FULL) {
                    assertThat(joinSql).contains(type.name() + " JOIN \"PUBLIC\".\"DEPARTMENTS\" \"t2\"");
                } else {
                    assertThat(joinSql).contains("LEFT JOIN").contains("RIGHT JOIN").contains("UNION ALL");
                }
                ViewValidator.ValidationResult joinResult = ViewValidator.validate(ws, joinSql);
                assertThat(joinResult.valid()).as(joinSql + " -> " + joinResult.errorMessage()).isTrue();
                if (type == ViewBuilderSpec.JoinType.FULL) {
                    ViewValidator.PreviewResult fullPreview = ViewValidator.preview(ws, joinSql, 20);
                    assertThat(fullPreview.valid()).as(joinSql + " -> " + fullPreview.errorMessage()).isTrue();
                    // 3 employees (ids 1..3) and 2 departments (ids 10,20) have no matching id: 3 + 2 rows.
                    assertThat(fullPreview.rows().length).isEqualTo(5);
                }
            }
            // FULL join with matches does not duplicate matched rows.
            ViewBuilderSpec fullMatched = new ViewBuilderSpec("t1",
                    List.of(new ViewBuilderSpec.Join(ViewBuilderSpec.JoinType.FULL, "PUBLIC", "EMPLOYEES", "t2",
                            List.of(new ViewBuilderSpec.Condition("t1", "ID", "t2", "ID")))),
                    List.of(new ViewBuilderSpec.Column("t1", "ID", "id"),
                            new ViewBuilderSpec.Column("t2", "NAME", "other_name")),
                    List.of());
            String fullMatchedSql = ViewBuilderSql.generateSql(employees, fullMatched);
            ViewValidator.PreviewResult fullMatchedPreview = ViewValidator.preview(ws, fullMatchedSql, 20);
            assertThat(fullMatchedPreview.valid()).as(fullMatchedPreview.errorMessage()).isTrue();
            assertThat(fullMatchedPreview.rows().length).isEqualTo(3);

            // Typed literals with escaping, BETWEEN, CONTAINS, boolean, temporal types.
            String escaped = ViewBuilderSql.literalSql(DataCategory.TEXT, "O'Brien");
            assertThat(escaped).isEqualTo("'O''Brien'");
            assertThat(ViewBuilderSql.literalSql(DataCategory.INTEGER, "42")).isEqualTo("42");
            assertThat(ViewBuilderSql.literalSql(DataCategory.DECIMAL, "12.50")).isEqualTo("12.50");
            assertThat(ViewBuilderSql.literalSql(DataCategory.BOOLEAN, "yes")).isEqualTo("TRUE");
            assertThat(ViewBuilderSql.literalSql(DataCategory.DATE, "2024-01-02"))
                    .isEqualTo("DATE '2024-01-02'");
            assertThat(ViewBuilderSql.literalSql(DataCategory.TIME, "03:04:05"))
                    .isEqualTo("TIME '03:04:05'");
            assertThat(ViewBuilderSql.literalSql(DataCategory.TIMESTAMP, "2024-01-02 03:04:05"))
                    .isEqualTo("TIMESTAMP '2024-01-02 03:04:05'");
            assertThat(ViewBuilderSql.literalSql(DataCategory.TIMESTAMP_TZ, "2024-01-02T03:04:05+02:00"))
                    .isEqualTo("TIMESTAMP WITH TIME ZONE '2024-01-02 03:04:05+02:00'");
            assertThat(ViewBuilderSql.generateSql(employees, new ViewBuilderSpec("t1", List.of(),
                    List.of(new ViewBuilderSpec.Column("t1", "NAME", "name")),
                    List.of(new ViewBuilderSpec.Filter("t1", "NAME", "CONTAINS", "5%_", null,
                                    DataCategory.TEXT),
                            new ViewBuilderSpec.Filter("t1", "ID", "BETWEEN", "1", "2", DataCategory.INTEGER)))))
                    .contains("LIKE '%5\\%\\_%' ESCAPE '\\'")
                    .contains("\"t1\".\"ID\" BETWEEN 1 AND 2");

            // Structural validation failures.
            ViewBuilderSpec bad = new ViewBuilderSpec("t1",
                    List.of(new ViewBuilderSpec.Join(ViewBuilderSpec.JoinType.INNER, "PUBLIC", "DEPARTMENTS", "t1",
                            List.of()),
                            new ViewBuilderSpec.Join(ViewBuilderSpec.JoinType.CROSS, "PUBLIC", "DEPARTMENTS", "t3",
                                    List.of(new ViewBuilderSpec.Condition("t1", "ID", "t3", "ID")))),
                    List.of(new ViewBuilderSpec.Column("t1", "ID", "dup"),
                            new ViewBuilderSpec.Column("t1", "NAME", "dup"),
                            new ViewBuilderSpec.Column("t1", "SALARY", " ")),
                    List.of(new ViewBuilderSpec.Filter("nope", "ID", "EQ", "1", null, DataCategory.INTEGER),
                            new ViewBuilderSpec.Filter("t1", "NAME", "BOGUS", "x", null, DataCategory.TEXT),
                            new ViewBuilderSpec.Filter("t1", "SALARY", "BETWEEN", "1", null, DataCategory.DECIMAL),
                            new ViewBuilderSpec.Filter("t1", "ID", "EQ", "notnum", null, DataCategory.INTEGER)));
            List<String> errors = ViewBuilderSql.validate(employees, bad);
            assertThat(errors).anyMatch(e -> e.contains("duplicate alias"))
                    .anyMatch(e -> e.contains("requires at least one condition"))
                    .anyMatch(e -> e.contains("CROSS join must not have conditions"))
                    .anyMatch(e -> e.contains("duplicate output alias"))
                    .anyMatch(e -> e.contains("output alias is required"))
                    .anyMatch(e -> e.contains("unknown table alias"))
                    .anyMatch(e -> e.contains("Unknown style operator"))
                    .anyMatch(e -> e.contains("second value is required"))
                    .anyMatch(e -> e.contains("Invalid INTEGER literal"));
            assertThatThrownBy(() -> ViewBuilderSql.generateSql(employees, bad))
                    .isInstanceOf(IllegalArgumentException.class);

            // JSON round-trip and malformed JSON.
            String json = ViewBuilderSql.toJson(selfJoin);
            assertThat(ViewBuilderSql.fromJson(json)).isEqualTo(selfJoin);
            assertThatThrownBy(() -> ViewBuilderSql.fromJson("{not json"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Invalid builder metadata");
        }
    }

    @Test
    void repositoryAndServiceManageDefaultsDuplicatesMetadataAndPersistence(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator)) {
            Path target = root.resolve("project.jtab.mv.db");
            try (Workspace ws = workspaceWithTables(locator, store)) {
                TableRef table = new TableRef("PUBLIC", "EMPLOYEES");
                ViewService.SaveResult first = ViewService.createView(ws,
                        new ViewDefinition(table, "All Employees", "SELECT id, name FROM employees ORDER BY id",
                                ViewDefinition.MODE_SQL, null, true));
                assertThat(first.view().isDefault()).isTrue();
                assertThat(ws.isDirty()).isTrue();
                assertThatThrownBy(() -> ViewService.createView(ws,
                        new ViewDefinition(table, "All Employees", "SELECT id FROM employees",
                                ViewDefinition.MODE_SQL, null, false)))
                        .isInstanceOf(ViewService.ViewException.class)
                        .hasMessageContaining("already exists");
                assertThatThrownBy(() -> ViewService.createView(ws,
                        new ViewDefinition(table, " ", "SELECT id FROM employees",
                                ViewDefinition.MODE_SQL, null, false)))
                        .isInstanceOf(ViewService.ViewException.class);
                assertThatThrownBy(() -> ViewService.createView(ws,
                        new ViewDefinition(table, "_jtabular_bad", "SELECT id FROM employees",
                                ViewDefinition.MODE_SQL, null, false)))
                        .isInstanceOf(ViewService.ViewException.class)
                        .hasMessageContaining("reserved");
                assertThatThrownBy(() -> ViewService.createView(ws,
                        new ViewDefinition(table, "Table", "SELECT id FROM employees",
                                ViewDefinition.MODE_SQL, null, false)))
                        .isInstanceOf(ViewService.ViewException.class)
                        .hasMessageContaining("reserved");
                assertThatThrownBy(() -> ViewService.createView(ws,
                        new ViewDefinition(table, "badSql", "DELETE FROM employees",
                                ViewDefinition.MODE_SQL, null, false)))
                        .isInstanceOf(ViewService.ViewException.class);
                assertThat(ws.listViews(table)).extracting(ViewDefinition::name).containsExactly("All Employees");

                ViewBuilderSpec spec = new ViewBuilderSpec("t1", List.of(),
                        List.of(new ViewBuilderSpec.Column("t1", "ID", "id"),
                                new ViewBuilderSpec.Column("t1", "NAME", "name")),
                        List.of(new ViewBuilderSpec.Filter("t1", "ACTIVE", "EQ", "true", null,
                                DataCategory.BOOLEAN)));
                ViewService.SaveResult built = ViewService.createView(ws,
                        new ViewDefinition(table, "Active", null, ViewDefinition.MODE_BUILDER,
                                ViewBuilderSql.toJson(spec), true));
                assertThat(built.view().sqlText()).contains("WHERE \"t1\".\"ACTIVE\" = TRUE");
                assertThat(built.view().builderJson()).isNotBlank();
                assertThat(ws.findView(table, "All Employees").isDefault()).isFalse();
                assertThat(ws.findView(table, "Active").isDefault()).isTrue();

                // Setting/clearing default and deleting a default.
                ViewService.setDefaultView(ws, table, "All Employees");
                assertThat(ws.findView(table, "All Employees").isDefault()).isTrue();
                assertThat(ws.findView(table, "Active").isDefault()).isFalse();
                ViewService.clearDefaultView(ws, table);
                assertThat(ws.listViews(table)).noneMatch(ViewDefinition::isDefault);

                // View-specific display settings and style metadata.
                ws.updateViewColumnSettings(table, "Active", java.util.Map.of(
                        "id", java.util.Map.of(FileSettings.KEY_LABEL, "Identifier",
                                FileSettings.KEY_WIDTH, "210", FileSettings.KEY_ORDER, "1"),
                        "name", java.util.Map.of(FileSettings.KEY_ORDER, "0")));
                TableMeta activeMeta = metaFor("id", "name");
                ColumnDisplayLayout layout = ws.loadViewColumnLayout(table, "Active", activeMeta);
                assertThat(layout.visibleDisplays()).extracting(ColumnDisplay::columnName)
                        .containsExactly("name", "id");
                assertThat(layout.display("id").label()).isEqualTo("Identifier");
                assertThat(layout.display("id").width()).isEqualTo(210);
                ws.replaceStyleRules("VIEW", FileSettings.viewOwner(table, "Active"),
                        List.of(new StyleRule("VIEW", FileSettings.viewOwner(table, "Active"), 0, "name",
                                "EQ", "Bob", null, 0xFFFF0000, null, true, false)));

                ViewDefinition copy = ViewService.duplicateView(ws, table, "Active");
                assertThat(copy.name()).isEqualTo("Active copy");
                assertThat(copy.isDefault()).isFalse();
                assertThat(ViewService.duplicateView(ws, table, "Active").name()).isEqualTo("Active copy 2");
                assertThat(ws.loadViewColumnLayout(table, "Active copy", activeMeta)
                        .display("id").label()).isEqualTo("Identifier");
                assertThat(ws.ownStyleRules("VIEW", FileSettings.viewOwner(table, "Active copy"))).hasSize(1);

                ViewService.deleteView(ws, table, "Active");
                assertThat(ws.findView(table, "Active")).isNull();
                assertThat(ws.ownStyleRules("VIEW", FileSettings.viewOwner(table, "Active"))).isEmpty();
                String deletedIdLabel = ws.withConnection(connection -> FileSettings.getSetting(connection,
                        FileSettings.SCOPE_COLUMN, FileSettings.viewColumnOwner(table, "Active", "ID"),
                        FileSettings.KEY_LABEL));
                String deletedNameOrder = ws.withConnection(connection -> FileSettings.getSetting(connection,
                        FileSettings.SCOPE_COLUMN, FileSettings.viewColumnOwner(table, "Active", "NAME"),
                        FileSettings.KEY_ORDER));
                assertThat(deletedIdLabel).isNull();
                assertThat(deletedNameOrder).isNull();
                assertThat(ws.loadViewColumnLayout(table, "Active copy", activeMeta)
                        .display("name").label()).isEqualTo("name");

                // Default selection persists across Save/reopen with builder metadata and rules.
                ViewService.setDefaultView(ws, table, "Active copy");
                ws.replaceStyleRules("DEFAULT", "DEFAULT",
                        List.of(new StyleRule("DEFAULT", "DEFAULT", 0, "name", "CONTAINS", "o", null,
                                0xFF00AA00, null, false, true)));
                ws.saveAs(target);
            }
            try (Workspace reopened = Workspace.open(locator, store, target)) {
                TableRef table = new TableRef("PUBLIC", "EMPLOYEES");
                List<ViewDefinition> views = reopened.listViews(table);
                assertThat(views).extracting(ViewDefinition::name)
                        .containsExactly("Active copy", "Active copy 2", "All Employees");
                assertThat(reopened.findView(table, "Active copy").isDefault()).isTrue();
                assertThat(reopened.findView(table, "Active copy").builderJson()).isNotBlank();
                assertThat(reopened.rememberedDefaultRules()).hasSize(1);
                assertThat(reopened.loadViewColumnLayout(table, "Active copy", metaFor("id", "name"))
                        .display("id").label()).isEqualTo("Identifier");
            }
        }
    }

    @Test
    void viewSourceMaterializesOnceFiltersSortsDistinctsAndCancels(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspaceWithTables(locator, store)) {
            TableRef table = new TableRef("PUBLIC", "EMPLOYEES");
            ViewDefinition definition = new ViewDefinition(table, "EmpView",
                    "SELECT id, name, salary, active FROM employees ORDER BY id DESC",
                    ViewDefinition.MODE_SQL, null, false);
            ViewSource source = ViewMaterializer.materialize(ws, table, definition, () -> false, null);
            try {
                assertThat(source.meta().columns()).extracting(ColumnMeta::name)
                        .containsExactlyInAnyOrder("ID", "NAME", "SALARY", "ACTIVE");
                assertThat(source.rowCount()).isEqualTo(3);
                assertThat(ws.activeSessionCount()).isEqualTo(1);
                Object[][] page = source.fetchPage(FilterSet.empty(), List.of(), 0, 10);
                assertThat(page.length).isEqualTo(3);
                // Materialized order preserves inner ORDER BY (id DESC).
                assertThat(page[0][0]).isEqualTo(3);
                assertThat(page[2][0]).isEqualTo(1);

                ColumnFilter filter = ColumnFilter.active(java.util.Map.of("true", Boolean.TRUE), false);
                FilterSet filters = FilterSet.empty().with("ACTIVE", filter);
                assertThat(source.count(filters)).isEqualTo(2);
                Object[][] sorted = source.fetchPage(FilterSet.empty(),
                        List.of(new SortKey("NAME", SortDirection.ASC)), 0, 10);
                assertThat(sorted[0][1]).isEqualTo("Ada");
                assertThat(sorted[2][1]).isEqualTo("Cid");
                var distinct = source.fetchDistinctValues("NAME", FilterSet.empty(), "b", DisplayFormats.defaults());
                assertThat(distinct.values()).extracting(v -> v.value()).containsExactly("Bob");

                GridBackend backend = source.backend();
                AtomicReference<Integer> chunkRows = new AtomicReference<>();
                GridDataController controller = new GridDataController(ws, backend,
                        new GridDataController.Listener() {
                            @Override
                            public void onRefreshStarted() {
                            }

                            @Override
                            public void onRefreshComplete() {
                            }

                            @Override
                            public void onChunkLoaded(int firstRow, int lastRow) {
                                chunkRows.set(lastRow - firstRow + 1);
                            }

                            @Override
                            public void onError(String message) {
                            }
                        }, Runnable::run);
                controller.refreshAndAwait(FilterSet.empty(), List.of());
                assertThat(controller.isReady()).isTrue();
                assertThat(controller.serverRowCount()).isEqualTo(3);
                long deadline = System.currentTimeMillis() + 10_000;
                while (controller.getRow(0) == null && System.currentTimeMillis() < deadline) {
                    Thread.sleep(5);
                }
                assertThat(controller.getRow(0)).isNotNull();
                assertThat(controller.getRow(0)[0]).isEqualTo(3);
                controller.close();
            } finally {
                source.close();
            }
            assertThat(source.isClosed()).isTrue();
            assertThat(ws.activeSessionCount()).isZero();

            // Cancellation closes the dedicated session and leaves no active session behind.
            ViewSource cancelledSource = null;
            try {
                cancelledSource = ViewMaterializer.materialize(ws, table, definition, () -> true, null);
            } catch (ResultMaterializer.CancelledException e) {
                // expected
            }
            assertThat(cancelledSource).isNull();
            assertThat(ws.activeSessionCount()).isZero();
        }
    }

    @Test
    void viewColumnMetadataReconciliationDropsMissingAndAppendsNew(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspaceWithTables(locator, store)) {
            TableRef table = new TableRef("PUBLIC", "EMPLOYEES");
            ws.updateViewColumnSettings(table, "V", java.util.Map.of(
                    "ID", java.util.Map.of(FileSettings.KEY_LABEL, "Identifier",
                            FileSettings.KEY_ORDER, "0", FileSettings.KEY_WIDTH, "180"),
                    "NAME", java.util.Map.of(FileSettings.KEY_LABEL, "Name",
                            FileSettings.KEY_ORDER, "1"),
                    "SALARY", java.util.Map.of(FileSettings.KEY_ORDER, "5")));
            ws.replaceStyleRules("VIEW", FileSettings.viewOwner(table, "V"),
                    List.of(new StyleRule("VIEW", FileSettings.viewOwner(table, "V"), 0, "NAME",
                                    "EQ", "Bob", null, 1, null, true, null),
                            new StyleRule("VIEW", FileSettings.viewOwner(table, "V"), 1, "ID",
                                    "GT", "0", null, 2, null, null, true)));

            ViewMetadata.ReconcileResult first = ws.withConnection(connection -> {
                connection.setAutoCommit(false);
                try {
                    ViewMetadata.ReconcileResult result = ViewMetadata.reconcile(connection, table, "V",
                            List.of("ID", "NAME", "SALARY"), List.of("ID", "SALARY", "NOTE"));
                    connection.commit();
                    return result;
                } catch (Exception e) {
                    connection.rollback();
                    throw e;
                }
            });
            assertThat(first.changed()).isTrue();
            assertThat(first.removedLabels()).containsExactly("NAME");
            assertThat(first.addedLabels()).containsExactly("NOTE");
            assertThat(first.removedRuleColumns()).containsExactly("NAME");
            assertThat(first.warningMessage()).contains("NAME").contains("NOTE");

            ColumnDisplayLayout layout = ws.loadViewColumnLayout(table, "V",
                    metaFor("ID", "SALARY", "NOTE"));
            // Remaining stored order 5 (SALARY) is last among existing; NOTE is appended after it.
            assertThat(layout.display("SALARY").order()).isEqualTo(5);
            assertThat(layout.display("NOTE").order()).isGreaterThan(5);
            assertThat(layout.visibleDisplays()).extracting(ColumnDisplay::columnName)
                    .containsExactly("ID", "SALARY", "NOTE");
            assertThat(layout.display("ID").label()).isEqualTo("Identifier");
            String removedLabel = ws.withConnection(connection -> FileSettings.getSetting(connection,
                    FileSettings.SCOPE_COLUMN, FileSettings.viewColumnOwner(table, "V", "NAME"),
                    FileSettings.KEY_LABEL));
            assertThat(removedLabel).isNull();
            assertThat(ws.ownStyleRules("VIEW", FileSettings.viewOwner(table, "V")))
                    .extracting(StyleRule::columnName).containsExactly("ID");

            // Applying the same reconciliation again (stale old label list) is a no-op.
            ViewMetadata.ReconcileResult second = ws.withConnection(connection -> {
                connection.setAutoCommit(false);
                try {
                    ViewMetadata.ReconcileResult result = ViewMetadata.reconcile(connection, table, "V",
                            List.of("ID", "NAME", "SALARY"), List.of("ID", "SALARY", "NOTE"));
                    connection.commit();
                    return result;
                } catch (Exception e) {
                    connection.rollback();
                    throw e;
                }
            });
            assertThat(second.changed()).isFalse();
            assertThat(second.removedLabels()).isEmpty();
            assertThat(second.addedLabels()).isEmpty();

            // Editing SQL through ViewService reconciles automatically.
            ViewService.createView(ws, new ViewDefinition(table, "EditMe",
                    "SELECT id, name FROM employees", ViewDefinition.MODE_SQL, null, false));
            ws.updateViewColumnSettings(table, "EditMe", java.util.Map.of(
                    "ID", java.util.Map.of(FileSettings.KEY_LABEL, "Id label"),
                    "NAME", java.util.Map.of(FileSettings.KEY_LABEL, "Name label")));
            ViewService.SaveResult saved = ViewService.updateView(ws, new ViewDefinition(table, "EditMe",
                    "SELECT id, salary FROM employees", ViewDefinition.MODE_SQL, null, false), null);
            assertThat(saved.reconciliation().removedLabels()).contains("NAME");
            assertThat(saved.reconciliation().addedLabels()).contains("SALARY");
            ColumnDisplayLayout edited = ws.loadViewColumnLayout(table, "EditMe", metaFor("ID", "SALARY"));
            assertThat(edited.display("ID").label()).isEqualTo("Id label");
            assertThat(edited.display("SALARY").order()).isGreaterThan(edited.display("ID").order());
        }
    }

    @Test
    void viewMaterializationCancellationMidStreamAndMultiChunkLoading(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = workspaceWithTables(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("INSERT INTO employees(id, name, salary, hired, active) "
                            + "SELECT X, 'n' || X, 1.0, DATE '2020-01-01', TRUE FROM SYSTEM_RANGE(4, 2500)");
                }
                return null;
            });
            TableRef table = new TableRef("PUBLIC", "EMPLOYEES");
            ViewDefinition definition = new ViewDefinition(table, "Many",
                    "SELECT id, name FROM employees ORDER BY id", ViewDefinition.MODE_SQL, null, false);

            java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
            ViewSource cancelledSource = null;
            try {
                cancelledSource = ViewMaterializer.materialize(ws, table, definition, cancelled::get, rows -> {
                    if (rows >= 1000) {
                        cancelled.set(true);
                    }
                });
            } catch (ResultMaterializer.CancelledException e) {
                // expected mid-materialization cancellation
            }
            assertThat(cancelledSource).isNull();
            assertThat(cancelled.get()).isTrue();
            assertThat(ws.activeSessionCount()).isZero();

            ViewSource source = ViewMaterializer.materialize(ws, table, definition, () -> false, null);
            try {
                assertThat(source.rowCount()).isEqualTo(2500);
                GridDataController controller = new GridDataController(ws, source.backend(),
                        new GridDataController.Listener() {
                            @Override
                            public void onRefreshStarted() {
                            }

                            @Override
                            public void onRefreshComplete() {
                            }

                            @Override
                            public void onChunkLoaded(int firstRow, int lastRow) {
                            }

                            @Override
                            public void onError(String message) {
                            }
                        }, Runnable::run);
                controller.refreshAndAwait(FilterSet.empty(), List.of());
                assertThat(controller.isReady()).isTrue();
                assertThat(controller.serverRowCount()).isEqualTo(2500);
                for (int row : new int[]{0, 256, 599, 2499}) {
                    long deadline = System.currentTimeMillis() + 10_000;
                    while (controller.getRow(row) == null && System.currentTimeMillis() < deadline) {
                        Thread.sleep(5);
                    }
                    assertThat(controller.getRow(row)).isNotNull();
                    assertThat(controller.getRow(row)[0]).isEqualTo(row + 1);
                }
                controller.close();
            } finally {
                source.close();
            }
            assertThat(ws.activeSessionCount()).isZero();
        }
    }
}
