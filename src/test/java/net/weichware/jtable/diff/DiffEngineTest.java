package net.weichware.jtable.diff;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.Workspace;
import net.weichware.jtable.views.ViewDefinition;
import net.weichware.jtable.views.ViewService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DiffEngineTest {

    private static Workspace open(ConfigLocator locator, SettingsStore store) {
        return Workspace.createInMemory(locator, store);
    }

    private static DiffSource src(String name) {
        return DiffSource.table(new TableRef("PUBLIC", name));
    }

    private static DiffConfig config(String a, String b, DiffKeyResolution resolution,
                                     DiffColumnRule... rules) {
        return new DiffConfig(src(a), src(b), List.of(rules), resolution, DiffConfig.CURRENT_VERSION);
    }

    private static PreparedDiff stage(Workspace ws, DiffConfig config) {
        return DiffEngine.stage(ws, config, new DiffCancellation(), null);
    }

    @Test
    void comparesTablesFiltersSummaryPagingAndPlaceholdersVsNull(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = open(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE a(id INT PRIMARY KEY, name VARCHAR(20), amount DECIMAL(10,2), extra VARCHAR(10))");
                    st.execute("INSERT INTO a VALUES (1,'Alpha',10.00,NULL),(2,'Beta',20.00,'x'),(3,'Gamma',30.00,NULL)");
                    st.execute("CREATE TABLE b(id INT PRIMARY KEY, name VARCHAR(20), amount DECIMAL(10,2))");
                    st.execute("INSERT INTO b VALUES (1,'Alpha',10.0),(2,'Beta',25.00),(4,'Delta',40.00)");
                }
                return null;
            });
            DiffConfig config = config("A", "B", DiffKeyResolution.REQUIRE_UNIQUE,
                    DiffColumnRule.mapped("ID", "ID").withKey(true),
                    DiffColumnRule.mapped("NAME", "NAME"),
                    DiffColumnRule.mapped("AMOUNT", "AMOUNT"),
                    DiffColumnRule.unmatchedA("EXTRA"));
            boolean dirtyBefore = ws.isDirty();
            long genBefore = ws.generation();
            PreparedDiff prepared = stage(ws, config);
            assertThat(prepared.keyProblem()).isNull();
            DiffResultSession result = prepared.complete(null, null);
            assertThat(result.summary()).isEqualTo(new DiffSummary(0, 1, 1, 2, 4, 0));
            assertThat(result.displayColumns()).hasSize(4);
            DiffPage page = result.fetch(DiffFilter.ALL, 0, 100);
            assertThat(page.rows()).extracting(DiffRow::state).containsExactly(
                    DiffRowState.CHANGED, DiffRowState.CHANGED, DiffRowState.REMOVED, DiffRowState.ADDED);
            assertThat(page.rows()).extracting(DiffRow::rowSeq).containsExactly(1L, 2L, 3L, 4L);
            // Row 1: mapped values equal, unmatched EXTRA (null literal) flagged diff on matched row.
            DiffRow row1 = page.rows().get(0);
            assertThat(row1.cells().get(0).different()).isFalse();
            assertThat(row1.cells().get(3).leftPresent()).isTrue();
            assertThat(row1.cells().get(3).leftValue()).isNull(); // literal NULL is present, not placeholder
            assertThat(row1.cells().get(3).rightPresent()).isFalse();
            assertThat(row1.cells().get(3).different()).isTrue();
            // Row 3 removed: right side placeholders, not values.
            DiffRow row3 = page.rows().get(2);
            assertThat(row3.cells().get(0).rightPresent()).isFalse();
            assertThat(row3.cells().get(0).leftValue()).isEqualTo(3);
            assertThat(row3.cells().get(0).rightValue()).isNull();
            // Filters.
            assertThat(result.count(DiffFilter.CHANGED)).isEqualTo(2);
            assertThat(result.count(DiffFilter.ADDED)).isEqualTo(1);
            assertThat(result.count(DiffFilter.REMOVED)).isEqualTo(1);
            assertThat(result.count(DiffFilter.NON_MATCHING)).isEqualTo(2);
            DiffPage added = result.fetch(DiffFilter.ADDED, 0, 10);
            assertThat(added.total()).isEqualTo(1);
            assertThat(added.rows().get(0).state()).isEqualTo(DiffRowState.ADDED);
            // Paging boundaries.
            DiffPage first = result.fetch(DiffFilter.ALL, 0, 2);
            DiffPage second = result.fetch(DiffFilter.ALL, 2, 2);
            DiffPage third = result.fetch(DiffFilter.ALL, 4, 2);
            assertThat(first.rows()).hasSize(2);
            assertThat(second.rows()).hasSize(2);
            assertThat(third.rows()).isEmpty();
            assertThat(first.total()).isEqualTo(4);
            assertThat(second.offset()).isEqualTo(2);
            // Read-only snapshot did not touch workspace dirty/generation or data.
            assertThat(ws.isDirty()).isEqualTo(dirtyBefore);
            assertThat(ws.generation()).isEqualTo(genBefore);
            int countA = ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     var rs = st.executeQuery("SELECT COUNT(*) FROM A")) {
                    rs.next();
                    return rs.getInt(1);
                }
            });
            assertThat(countA).isEqualTo(3);
            result.dispose();
            waitClosed(result);
        }
    }

    @Test
    void ignoredUnimportantAndUnmatchedRulesDriveStatesAndSummary() throws Exception {
        ConfigLocator locator = TestSupport.locator(rootDir());
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = open(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE a(id INT PRIMARY KEY, ignoredCol VARCHAR(10), minor VARCHAR(10), "
                            + "onlyA VARCHAR(10))");
                    st.execute("INSERT INTO a VALUES (1,'x','a','p'),(2,'y','b','r')");
                    st.execute("CREATE TABLE b(id INT PRIMARY KEY, ignoredCol VARCHAR(10), minor VARCHAR(10))");
                    st.execute("INSERT INTO b VALUES (1,'DIFF','b'),(2,'same','b')");
                }
                return null;
            });
            DiffConfig config = config("A", "B", DiffKeyResolution.REQUIRE_UNIQUE,
                    DiffColumnRule.mapped("ID", "ID").withKey(true),
                    DiffColumnRule.mapped("IGNOREDCOL", "IGNOREDCOL").withIgnored(true),
                    DiffColumnRule.mapped("MINOR", "MINOR").withUnimportant(true),
                    DiffColumnRule.unmatchedA("ONLYA").withUnimportant(true));
            DiffResultSession result = stage(ws, config).complete(null, null);
            assertThat(result.displayColumns()).extracting(DiffDisplayColumn::leftLabel)
                    .doesNotContain("IGNOREDCOL");
            assertThat(result.summary()).isEqualTo(new DiffSummary(2, 0, 0, 0, 2, 2));
            DiffPage page = result.fetch(DiffFilter.ALL, 0, 10);
            assertThat(page.rows().get(0).state()).isEqualTo(DiffRowState.EQUAL);
            assertThat(page.rows().get(1).state()).isEqualTo(DiffRowState.EQUAL);
            // Minor differs only row 1; unmatched-onlyA flag true on both matched rows.
            assertThat(page.rows().get(0).cells().get(1).different()).isTrue();
            assertThat(page.rows().get(1).cells().get(1).different()).isFalse();
            assertThat(page.rows().get(0).cells().get(2).different()).isTrue();
            result.dispose();
            waitClosed(result);
        }
    }

    @Test
    void unimportantUnmatchedRowsStayEqualAndAppearUnderAllOnly() throws Exception {
        ConfigLocator locator = TestSupport.locator(rootDir());
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = open(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE a(id INT PRIMARY KEY, minor VARCHAR(10), extraA VARCHAR(10))");
                    st.execute("INSERT INTO a VALUES (1,'a','x'),(2,'b','y')");
                    st.execute("CREATE TABLE b(id INT PRIMARY KEY, minor VARCHAR(10), extraB VARCHAR(10))");
                    st.execute("INSERT INTO b VALUES (1,'z','p'),(2,'b','q')");
                }
                return null;
            });
            DiffConfig config = config("A", "B", DiffKeyResolution.REQUIRE_UNIQUE,
                    DiffColumnRule.mapped("ID", "ID").withKey(true),
                    DiffColumnRule.mapped("MINOR", "MINOR").withUnimportant(true),
                    DiffColumnRule.unmatchedA("EXTRAA").withUnimportant(true),
                    DiffColumnRule.unmatchedB("EXTRA B".replace(" ", "")).withUnimportant(true));
            DiffResultSession result = stage(ws, config).complete(null, null);
            assertThat(result.summary()).isEqualTo(new DiffSummary(2, 0, 0, 0, 2, 2));
            assertThat(result.count(DiffFilter.CHANGED)).isZero();
            assertThat(result.count(DiffFilter.ALL)).isEqualTo(2);
            // Unmatched cell diff flags true on both sides (placeholder also blue) for row 2.
            DiffRow row2 = result.fetch(DiffFilter.ALL, 1, 1).rows().get(0);
            assertThat(row2.cells().get(1).different()).isFalse();
            assertThat(row2.cells().get(2).leftPresent()).isTrue();
            assertThat(row2.cells().get(2).rightPresent()).isFalse();
            assertThat(row2.cells().get(2).different()).isTrue();
            DiffRow row1 = result.fetch(DiffFilter.ALL, 0, 1).rows().get(0);
            assertThat(row1.cells().get(1).different()).isTrue();
            assertThat(row1.cells().get(2).different()).isTrue();
            result.dispose();
            waitClosed(result);
        }
    }

    @Test
    void duplicateKeysReportProblemAndPairByOrderLeavesLeftovers(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = open(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE a(id INT, name VARCHAR(10))");
                    st.execute("INSERT INTO a VALUES (1,'b'),(1,'a')");
                    st.execute("CREATE TABLE b(id INT, name VARCHAR(10))");
                    st.execute("INSERT INTO b VALUES (1,'c'),(1,'a'),(1,'d')");
                }
                return null;
            });
            DiffConfig config = config("A", "B", DiffKeyResolution.REQUIRE_UNIQUE,
                    DiffColumnRule.mapped("ID", "ID").withKey(true),
                    DiffColumnRule.mapped("NAME", "NAME"));
            PreparedDiff prepared = stage(ws, config);
            DiffKeyProblem problem = prepared.keyProblem();
            assertThat(problem).isNotNull();
            assertThat(problem.kind()).isEqualTo(DiffKeyProblem.Kind.DUPLICATE_KEY);
            assertThat(problem.duplicateRowsA()).isEqualTo(2);
            assertThat(problem.duplicateGroupsA()).isEqualTo(1);
            assertThat(problem.duplicateRowsB()).isEqualTo(3);
            assertThat(problem.duplicateGroupsB()).isEqualTo(1);
            assertThat(problem.sampleKeys()).isNotEmpty();
            assertThat(problem.sampleKeys().get(0)).containsExactly("1");
            DiffKeyProblem pairProblem = prepared.recomputeKeys(
                    prepared.config().withKeyResolution(DiffKeyResolution.PAIR_DUPLICATES_BY_ORDER),
                    new DiffCancellation());
            assertThat(pairProblem).isNull();
            DiffResultSession result = prepared.complete(null, null);
            // sorted A: (1,a),(1,b); B: (1,a),(1,c),(1,d)
            DiffPage page = result.fetch(DiffFilter.ALL, 0, 10);
            assertThat(page.rows()).extracting(DiffRow::state).containsExactly(
                    DiffRowState.EQUAL, DiffRowState.CHANGED, DiffRowState.ADDED);
            assertThat(page.rows().get(0).cells().get(1).leftValue()).isEqualTo("a");
            assertThat(page.rows().get(0).cells().get(1).rightValue()).isEqualTo("a");
            assertThat(page.rows().get(1).cells().get(1).leftValue()).isEqualTo("b");
            assertThat(page.rows().get(1).cells().get(1).rightValue()).isEqualTo("c");
            result.dispose();
            waitClosed(result);
        }
    }

    @Test
    void allComparedColumnsExcludesUnimportantAndToleranceKeysUseExactNumeric() throws Exception {
        ConfigLocator locator = TestSupport.locator(rootDir());
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = open(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE a(id INT, amount DECIMAL(10,2), note VARCHAR(10))");
                    st.execute("INSERT INTO a VALUES (1,10.00,'A'),(2,20.00,'B')");
                    st.execute("CREATE TABLE b(id INT, amount DECIMAL(10,2), note VARCHAR(10))");
                    st.execute("INSERT INTO b VALUES (1,10.4,'Z'),(2,20.00,'B')");
                }
                return null;
            });
            DiffConfig config = config("A", "B", DiffKeyResolution.ALL_COMPARED_COLUMNS,
                    DiffColumnRule.mapped("ID", "ID"),
                    DiffColumnRule.mapped("AMOUNT", "AMOUNT").withMode(DiffMatchMode.NUMERIC_TOLERANCE)
                            .withAbsoluteTolerance(new BigDecimal("1")),
                    DiffColumnRule.mapped("NOTE", "NOTE").withUnimportant(true));
            PreparedDiff prepared = stage(ws, config);
            assertThat(prepared.keyProblem()).isNull();
            // Keys are ID (important) and AMOUNT (important) using exact canonical numeric equality,
            // NOT tolerance: row 1 id/amount key (1,10) vs (1,10.4) do not match.
            DiffResultSession result = prepared.complete(null, null);
            DiffPage page = result.fetch(DiffFilter.ALL, 0, 10);
            assertThat(page.rows()).extracting(DiffRow::state).containsExactly(
                    DiffRowState.REMOVED, DiffRowState.ADDED, DiffRowState.EQUAL);
            assertThat(page.rows().get(2).cells().get(2).different()).isFalse();
            assertThat(result.summary().equalWithUnimportantDifferences()).isZero();
            result.dispose();
            waitClosed(result);

            // With exact same amount 10.00, unimportant note differs but ALL_COMPARED keys exclude NOTE.
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("UPDATE B SET AMOUNT = 10.00, NOTE = 'Z' WHERE ID = 1");
                }
                return null;
            });
            PreparedDiff p2 = stage(ws, config);
            DiffResultSession r2 = p2.complete(null, null);
            assertThat(r2.summary()).isEqualTo(new DiffSummary(2, 0, 0, 0, 2, 1));
            r2.dispose();
            waitClosed(r2);
        }
    }

    @Test
    void crossTypeMappedColumnsKeepIndependentTypedValuesAndOrdering() throws Exception {
        ConfigLocator locator = TestSupport.locator(rootDir());
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = open(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE a(id INT PRIMARY KEY, val INT)");
                    st.execute("INSERT INTO a VALUES (1,1),(2,2)");
                    st.execute("CREATE TABLE b(id INT PRIMARY KEY, val VARCHAR(10))");
                    st.execute("INSERT INTO b VALUES (1,'1'),(2,'2')");
                }
                return null;
            });
            DiffConfig config = config("A", "B", DiffKeyResolution.REQUIRE_UNIQUE,
                    DiffColumnRule.mapped("ID", "ID").withKey(true),
                    DiffColumnRule.mapped("VAL", "VAL"));
            DiffResultSession result = stage(ws, config).complete(null, null);
            DiffPage page = result.fetch(DiffFilter.ALL, 0, 10);
            assertThat(page.rows()).extracting(DiffRow::state).containsExactly(DiffRowState.EQUAL, DiffRowState.EQUAL);
            DiffCell cell = page.rows().get(0).cells().get(1);
            assertThat(cell.leftValue()).isInstanceOf(Integer.class).isEqualTo(1);
            assertThat(cell.rightValue()).isInstanceOf(String.class).isEqualTo("1");
            assertThat(result.displayColumns().get(1).leftMeta().name()).isEqualTo("VAL");
            result.dispose();
            waitClosed(result);
        }
    }

    @Test
    void orderingUsesNormalizedKeyBytewiseNullFirstAndTieRules() throws Exception {
        ConfigLocator locator = TestSupport.locator(rootDir());
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = open(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE a(id VARCHAR(20), v VARCHAR(10))");
                    st.execute("INSERT INTO a VALUES ('a','1'),('B','2'),(NULL,'3'),('é','4')");
                    st.execute("CREATE TABLE b(id VARCHAR(20), v VARCHAR(10))");
                    st.execute("INSERT INTO b VALUES ('a','1'),('b','5'),('Z','6'),('😀','7')");
                }
                return null;
            });
            DiffConfig config = config("A", "B", DiffKeyResolution.REQUIRE_UNIQUE,
                    DiffColumnRule.mapped("ID", "ID").withKey(true),
                    DiffColumnRule.mapped("V", "V"));
            DiffResultSession result = stage(ws, config).complete(null, null);
            DiffPage page = result.fetch(DiffFilter.ALL, 0, 20);
            // null first, then bytewise UTF-8: 'B'(42) < 'Z'(5a) < 'a'(61) < 'b'(62) < 'é'(c3a9) < '😀'(f0...)
            // For 'a' matched row then? only a matched. Removed/added at same key tie matched first.
            assertThat(page.rows()).extracting(row -> row.cells().get(0).leftPresent() ? row.cells().get(0).leftValue()
                            : row.cells().get(0).rightValue())
                    .containsExactly(null, "B", "Z", "a", "b", "é", "😀");
            assertThat(page.rows().get(3).state()).isEqualTo(DiffRowState.EQUAL);
            result.dispose();
            waitClosed(result);
        }
    }

    @Test
    void viewsSavedSourcesAndCancellationWork() throws Exception {
        ConfigLocator locator = TestSupport.locator(rootDir());
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = open(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE a(id INT PRIMARY KEY, name VARCHAR(10))");
                    st.execute("INSERT INTO a VALUES (1,'x'),(2,'y')");
                    st.execute("CREATE TABLE b(id INT PRIMARY KEY, name VARCHAR(10))");
                    st.execute("INSERT INTO b VALUES (1,'x'),(3,'z')");
                }
                return null;
            });
            ViewService.createView(ws, new ViewDefinition(new TableRef("PUBLIC", "A"), "VA",
                    "SELECT ID, NAME FROM A ORDER BY ID DESC", ViewDefinition.MODE_SQL, null, false));
            ViewService.createView(ws, new ViewDefinition(new TableRef("PUBLIC", "B"), "VB",
                    "SELECT ID, NAME FROM B ORDER BY ID", ViewDefinition.MODE_SQL, null, false));
            DiffConfig config = new DiffConfig(
                    new DiffSource(new TableRef("PUBLIC", "A"), "VA"),
                    new DiffSource(new TableRef("PUBLIC", "B"), "VB"),
                    List.of(DiffColumnRule.mapped("ID", "ID").withKey(true),
                            DiffColumnRule.mapped("NAME", "NAME")),
                    DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION);
            DiffResultSession result = stage(ws, config).complete(null, null);
            // View A returned id order 2,1 but final display ordering still key ascending 1,2,3.
            assertThat(result.fetch(DiffFilter.ALL, 0, 10).rows()).extracting(DiffRow::state)
                    .containsExactly(DiffRowState.EQUAL, DiffRowState.REMOVED, DiffRowState.ADDED);

            // Cancellation during staging via progress after first batch.
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE big(id INT PRIMARY KEY, v VARCHAR(10))");
                    st.execute("INSERT INTO big SELECT X, 'v' FROM SYSTEM_RANGE(1, 1300)");
                }
                return null;
            });
            DiffCancellation cancel = new DiffCancellation();
            DiffConfig bigConfig = config("BIG", "B", DiffKeyResolution.REQUIRE_UNIQUE,
                    DiffColumnRule.mapped("ID", "ID").withKey(true),
                    DiffColumnRule.mapped("V", "NAME").withUnimportant(true));
            assertThatThrownBy(() -> DiffEngine.stage(ws, bigConfig, cancel, rows -> {
                if (rows >= 1000) {
                    cancel.cancel();
                }
            })).isInstanceOf(CancellationException.class);
            // Cancelled page fetch.
            DiffCancellation pageCancel = new DiffCancellation();
            pageCancel.cancel();
            assertThatThrownBy(() -> result.fetch(DiffFilter.ALL, 0, 10, pageCancel))
                    .isInstanceOf(CancellationException.class);
            result.dispose();
            waitClosed(result);
            // Workspace remains usable after cancellation.
            assertThat(ws.listTables()).extracting(TableRef::name).contains("A", "B", "BIG");
        }
    }


    @Test
    void lowercaseRuleNamesResolveAndCancellationDuringCompleteAndKeysIsClean(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = open(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE A(ID INT PRIMARY KEY, NAME VARCHAR(10))");
                    st.execute("INSERT INTO A VALUES (1,'x')");
                    st.execute("CREATE TABLE B(ID INT PRIMARY KEY, NAME VARCHAR(10))");
                    st.execute("INSERT INTO B VALUES (1,'x')");
                }
                return null;
            });
            DiffConfig lower = new DiffConfig(src("A"), src("B"),
                    List.of(DiffColumnRule.mapped("id", "id").withKey(true),
                            DiffColumnRule.mapped("name", "name")),
                    DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION);
            PreparedDiff prepared = stage(ws, lower);
            assertThat(prepared.keyProblem()).isNull();
            DiffCancellation cancel = new DiffCancellation();
            cancel.cancel();
            assertThatThrownBy(() -> prepared.recomputeKeys(prepared.config(), cancel))
                    .isInstanceOf(CancellationException.class);
            assertThatThrownBy(() -> prepared.complete(cancel, null))
                    .isInstanceOf(CancellationException.class);
            DiffResultSession result = prepared.complete(new DiffCancellation(), null);
            assertThat(result.summary().equal()).isEqualTo(1);
            result.dispose();
            waitClosed(result);
        }
    }

    private static void waitClosed(DiffResultSession session) throws InterruptedException {
        for (int i = 0; i < 200 && !session.isClosed(); i++) {
            Thread.sleep(10);
        }
        assertThat(session.isClosed()).isTrue();
    }

    private static Path rootDir() {
        try {
            Path p = java.nio.file.Files.createTempDirectory("diff-engine-");
            p.toFile().deleteOnExit();
            return p;
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        }
    }
}
