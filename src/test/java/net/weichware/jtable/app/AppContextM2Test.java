package net.weichware.jtable.app;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.DisplayDefaults;
import net.weichware.jtable.grid.ResultSource;
import net.weichware.jtable.query.SqlExecutionService;
import net.weichware.jtable.query.SqlHistory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Statement;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AppContextM2Test {

    @Test
    void executeSqlAsyncPersistsHistoryRunsCallbackOnEdtAndClosesResults(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        AppContext context = AppContext.start(locator);
        try {
            context.workspace().withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE t(id INT PRIMARY KEY, v VARCHAR(20))");
                    st.execute("INSERT INTO t VALUES (1, 'one')");
                }
                return null;
            });
            assertThat(context.workspace().isDirty()).isFalse();

            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<SqlExecutionService.ExecutionResult> resultRef = new AtomicReference<>();
            AtomicReference<String> errorRef = new AtomicReference<>();
            AtomicReference<Boolean> onEdt = new AtomicReference<>();
            String sql = "SELECT id, v FROM t ORDER BY id";
            context.executeSqlAsync(sql, () -> false, null, result -> {
                onEdt.set(javax.swing.SwingUtilities.isEventDispatchThread());
                resultRef.set(result);
                latch.countDown();
            }, error -> {
                errorRef.set(error);
                latch.countDown();
            });
            assertThat(latch.await(15, TimeUnit.SECONDS)).isTrue();
            assertThat(errorRef.get()).isNull();
            assertThat(onEdt.get()).isTrue();
            SqlExecutionService.ExecutionResult result = resultRef.get();
            assertThat(result.success()).isTrue();
            assertThat(context.workspace().isDirty()).isFalse();
            assertThat(SqlHistory.load(context.settingsStore())).contains(sql);
            ResultSource source = result.results().get(0);
            assertThat(source.fetchPage(net.weichware.jtable.grid.FilterSet.empty(),
                    java.util.List.of(), 0, 10)[0][1]).isEqualTo("one");
            assertThat(context.workspace().activeSessionCount()).isEqualTo(1);
            source.close();
            assertThat(context.workspace().activeSessionCount()).isZero();
            await(() -> !context.isLifecycleBusy());
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void globalAndFileSettingsScopesAreIndependentValidatedAndCopyable(@TempDir Path root) {
        ConfigLocator locator = TestSupport.locator(root);
        AppContext context = AppContext.start(locator);
        try {
            Map<String, String> global = Map.of(
                    DisplayDefaults.KEY_NULL_DISPLAY, "<GLOBAL>",
                    DisplayDefaults.KEY_DECIMAL_FORMAT, "#,##0.000",
                    DisplayDefaults.KEY_DEFAULT_WIDTH, "175");
            context.saveGlobalDefaults(global);
            assertThat(context.globalSettings().get(DisplayDefaults.KEY_NULL_DISPLAY)).isEqualTo("<GLOBAL>");
            assertThat(context.globalSettings().get(DisplayDefaults.KEY_DECIMAL_FORMAT)).isEqualTo("#,##0.000");
            // Existing project snapshot is unaffected by later global changes.
            assertThat(context.workspace().rememberedSnapshot().get(DisplayDefaults.KEY_NULL_DISPLAY)).isEmpty();
            assertThat(context.displayFormats().nullDisplay()).isEmpty();

            assertThat(context.copyGlobalDefaultsToFile()).isTrue();
            assertThat(context.workspace().isDirty()).isTrue();
            assertThat(context.workspace().rememberedSnapshot().get(DisplayDefaults.KEY_NULL_DISPLAY))
                    .isEqualTo("<GLOBAL>");
            assertThat(context.displayFormats().nullDisplay()).isEqualTo("<GLOBAL>");
            assertThat(context.copyGlobalDefaultsToFile()).isFalse();

            context.applyFileSnapshot(Map.of(
                    DisplayDefaults.KEY_NULL_DISPLAY, "<FILE>",
                    DisplayDefaults.KEY_DATE_FORMAT, "dd.MM.uuuu"));
            assertThat(context.workspace().rememberedSnapshot().get(DisplayDefaults.KEY_NULL_DISPLAY))
                    .isEqualTo("<FILE>");
            assertThat(context.displayFormats().nullDisplay()).isEqualTo("<FILE>");
            assertThat(context.globalSettings().get(DisplayDefaults.KEY_NULL_DISPLAY)).isEqualTo("<GLOBAL>");

            assertThatThrownBy(() -> context.saveGlobalDefaults(Map.of(
                    DisplayDefaults.KEY_DATE_FORMAT, "not a [pattern")))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Date format");
            assertThat(context.globalSettings().get(DisplayDefaults.KEY_DATE_FORMAT))
                    .isEqualTo(DisplayDefaults.BUILT_IN.get(DisplayDefaults.KEY_DATE_FORMAT));
            assertThatThrownBy(() -> context.applyFileSnapshot(Map.of(
                    DisplayDefaults.KEY_DECIMAL_FORMAT, "no-digits")))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThat(context.workspace().rememberedSnapshot().get(DisplayDefaults.KEY_NULL_DISPLAY))
                    .isEqualTo("<FILE>");
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    private static void await(Check check) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            if (check.ok()) {
                return;
            }
            Thread.sleep(5);
        }
        throw new AssertionError("Timed out waiting for condition");
    }

    @FunctionalInterface
    private interface Check {
        boolean ok() throws Exception;
    }
}
