package net.weichware.jtable.diff;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.TableRef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JLabel;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.table.TableCellRenderer;
import java.awt.Color;
import java.awt.Component;
import java.nio.file.Path;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CancellationException;

import static org.assertj.core.api.Assertions.assertThat;

class DiffUiTest {

    private static void createTables(AppContext context) {
        context.workspace().withConnection(c -> {
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TABLE A(ID INT PRIMARY KEY, NAME VARCHAR(20))");
                st.execute("INSERT INTO A VALUES (1,'same'),(2,'old')");
                st.execute("CREATE TABLE B(ID INT PRIMARY KEY, NAME VARCHAR(20))");
                st.execute("INSERT INTO B VALUES (1,'same'),(2,'new'),(3,'added')");
            }
            return null;
        });
    }

    private static DiffResultSession makeResult(AppContext context, DiffConfig config) throws Exception {
        PreparedDiff prepared = DiffEngine.stage(context.workspace(), config, new DiffCancellation(), null);
        return prepared.complete(null, null);
    }

    private static DiffConfig config() {
        return new DiffConfig(DiffSource.table(new TableRef("PUBLIC", "A")),
                DiffSource.table(new TableRef("PUBLIC", "B")),
                List.of(DiffColumnRule.mapped("ID", "ID").withKey(true),
                        DiffColumnRule.mapped("NAME", "NAME")),
                DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION);
    }

    @Test
    void paletteUsesFixedLightAndDarkSemanticColors() {
        assertThat(DiffPalette.colors(false).addedBackground()).isEqualTo(new Color(0xDDF4E4));
        assertThat(DiffPalette.colors(false).removedBackground()).isEqualTo(new Color(0xFBE0E0));
        assertThat(DiffPalette.colors(false).changedBackground()).isEqualTo(new Color(0xD8E8FF));
        assertThat(DiffPalette.colors(true).addedBackground()).isEqualTo(new Color(0x1E4D2B));
        assertThat(DiffPalette.colors(true).removedBackground()).isEqualTo(new Color(0x5A2222));
        assertThat(DiffPalette.colors(true).changedBackground()).isEqualTo(new Color(0x1F3A5F));
        assertThat(DiffPalette.background(DiffRowState.ADDED, true, false)).isEqualTo(DiffPalette.LIGHT_ADDED);
        assertThat(DiffPalette.background(DiffRowState.REMOVED, false, false)).isEqualTo(DiffPalette.LIGHT_REMOVED);
        assertThat(DiffPalette.background(DiffRowState.CHANGED, true, false)).isEqualTo(DiffPalette.LIGHT_CHANGED);
        assertThat(DiffPalette.background(DiffRowState.EQUAL, false, false)).isNull();
        assertThat(DiffPalette.background(DiffRowState.EQUAL, true, false)).isEqualTo(DiffPalette.LIGHT_CHANGED);
        assertThat(DiffPalette.selectionBorder(DiffRowState.ADDED, false, true)).isNotNull();
        assertThat(DiffPalette.selectionBorder(DiffRowState.EQUAL, false, true)).isNull();
    }

    @Test
    void gridPanelFiltersPagesSyncsSelectionWidthsAndRendersSemanticColors(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        AppContext context = AppContext.start(locator);
        DiffResultSession result = null;
        DiffGridPanel panel = null;
        try {
            createTables(context);
            result = makeResult(context, config());
            final DiffResultSession session = result;
            DiffGridPanel[] holder = new DiffGridPanel[1];
            SwingUtilities.invokeAndWait(() -> {
                DiffGridPanel p = new DiffGridPanel(session, DisplayFormats.defaults(), Runnable::run, null);
                p.setSize(800, 400);
                p.doLayout();
                holder[0] = p;
            });
            panel = holder[0];
            DiffGridPanel p = panel;
            assertThat(p.leftTable().getRowCount()).isEqualTo(3);
            assertThat(p.rightTable().getRowCount()).isEqualTo(3);
            assertThat(p.loadedRowCount()).isEqualTo(3);
            assertThat(p.summary()).isEqualTo(new DiffSummary(1, 1, 0, 1, 3, 0));
            assertThat(p.filterCombo().getItemCount()).isEqualTo(DiffFilter.values().length);
            assertThat(p.rowState(0)).isEqualTo(DiffRowState.EQUAL);
            assertThat(p.rowState(1)).isEqualTo(DiffRowState.CHANGED);
            assertThat(p.rowState(2)).isEqualTo(DiffRowState.ADDED);

            // Selection and column width sync both directions.
            SwingUtilities.invokeAndWait(() -> {
                p.leftTable().setRowSelectionInterval(1, 1);
                p.leftTable().getColumnModel().getColumn(0).setPreferredWidth(177);
            });
            assertThat(p.rightTable().getSelectedRow()).isEqualTo(1);
            assertThat(p.leftTable().getColumnModel().getColumn(0).getPreferredWidth()).isEqualTo(177);
            assertThat(p.rightTable().getColumnModel().getColumn(0).getPreferredWidth()).isEqualTo(177);

            // Renderer colors: added row green on both sides, changed cells blue.
            SwingUtilities.invokeAndWait(() -> {
                TableCellRenderer leftRenderer = p.leftTable().getCellRenderer(2, 0);
                Component added = leftRenderer.getTableCellRendererComponent(p.leftTable(), "", false, false, 2, 0);
                assertThat(added.getBackground()).isEqualTo(DiffPalette.LIGHT_ADDED);
                TableCellRenderer changedRenderer = p.leftTable().getCellRenderer(1, 1);
                Component changed = changedRenderer.getTableCellRendererComponent(p.leftTable(), "old", false, false, 1, 1);
                assertThat(changed.getBackground()).isEqualTo(DiffPalette.LIGHT_CHANGED);
                TableCellRenderer rightChangedRenderer = p.rightTable().getCellRenderer(1, 1);
                Component rightChanged = rightChangedRenderer.getTableCellRendererComponent(p.rightTable(), "new", false, false, 1, 1);
                assertThat(rightChanged.getBackground()).isEqualTo(DiffPalette.LIGHT_CHANGED);
                // Selected cell uses selection background instead of palette.
                Component selected = changedRenderer.getTableCellRendererComponent(p.leftTable(), "old", true, true, 1, 1);
                assertThat(selected.getBackground()).isEqualTo(p.leftTable().getSelectionBackground());
                // Header marks keys and exposes flags/mode tooltip.
                var header = (JLabel) p.leftTable().getTableHeader().getDefaultRenderer()
                        .getTableCellRendererComponent(p.leftTable(), "ID", false, false, -1, 0);
                assertThat(header.getText()).contains("ID").contains("★");
                assertThat(header.getToolTipText()).contains("key");
            });

            // Filter change clears selection and reloads rows from server.
            SwingUtilities.invokeAndWait(() -> {
                p.setFilter(DiffFilter.NON_MATCHING);
            });
            assertThat(p.leftTable().getRowCount()).isEqualTo(1);
            assertThat(p.leftTable().getSelectedRow()).isEqualTo(-1);
            assertThat(p.rowState(0)).isEqualTo(DiffRowState.ADDED);

            // Dark theme palette applies to renderer after setDark.
            SwingUtilities.invokeAndWait(() -> {
                p.setDark(true);
                TableCellRenderer renderer = p.leftTable().getCellRenderer(0, 0);
                Component added = renderer.getTableCellRendererComponent(p.leftTable(), "", false, false, 0, 0);
                assertThat(added.getBackground()).isEqualTo(DiffPalette.DARK_ADDED);
            });

            // Dispose cancels and closes the result session off the EDT.
            DiffResultSession sessionToClose = result;
            SwingUtilities.invokeAndWait(() -> {
                p.dispose();
                sessionToClose.dispose();
            });
            for (int i = 0; i < 200 && !sessionToClose.isClosed(); i++) {
                Thread.sleep(10);
            }
            assertThat(sessionToClose.isClosed()).isTrue();
            assertThatThrownByFetch(sessionToClose);
        } finally {
            if (panel != null) {
                panel.dispose();
            }
            if (result != null) {
                result.dispose();
            }
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    private static void assertThatThrownByFetch(DiffResultSession session) {
        try {
            session.fetch(DiffFilter.ALL, 0, 1);
            throw new AssertionError("Expected cancellation after dispose");
        } catch (CancellationException expected) {
            // expected
        }
    }

    @Test
    void diffTabTracksDefinitionIdentityModifiedSaveAndDeleteToDraft(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        AppContext context = AppContext.start(locator);
        try {
            createTables(context);
            DiffConfig initial = config();
            DiffDefinitionRepository.save(context.workspace(),
                    new DiffDefinition(new TableRef("PUBLIC", "A"), "Saved Def", initial));
            DiffResultSession result = makeResult(context, initial);
            DiffSetupController.TabState state = new DiffSetupController.TabState(
                    new TableRef("PUBLIC", "A"), "Saved Def", initial, initial);
            DiffTab tab = new DiffTab(context, result, state);
            assertThat(tab.title()).isEqualTo("Diff: Saved Def");
            assertThat(tab.isModified()).isFalse();
            assertThat(tab.isDraft()).isFalse();
            for (int i = 0; i < 300 && tab.gridPanel().leftTable().getRowCount() != 3; i++) {
                Thread.sleep(10);
                SwingUtilities.invokeAndWait(() -> {
                });
            }
            assertThat(tab.gridPanel().leftTable().getRowCount()).isEqualTo(3);
            assertThat(tab.definitionName()).isEqualTo("Saved Def");
            assertThat(tab.anchor()).isEqualTo(new TableRef("PUBLIC", "A"));

            // Configured change with same saved snapshot becomes modified.
            DiffConfig changed = initial.withKeyResolution(DiffKeyResolution.ALL_COMPARED_COLUMNS);
            DiffSetupController.TabState changedState = new DiffSetupController.TabState(
                    new TableRef("PUBLIC", "A"), "Saved Def", initial, changed);
            DiffResultSession result2 = makeResult(context, changed);
            tab.applyConfiguredResult(result2, changedState);
            assertThat(tab.isModified()).isTrue();
            assertThat(tab.title()).endsWith("*");
            assertThat(tab.saveDefinition()).isTrue();
            assertThat(tab.isModified()).isFalse();
            assertThat(DiffDefinitionRepository.find(context.workspace(), new TableRef("PUBLIC", "A"), "Saved Def")
                    .config().keyResolution()).isEqualTo(DiffKeyResolution.ALL_COMPARED_COLUMNS);

            // Deleting definition turns tab into draft keeping results and clearing modified state.
            tab.definitionDeleted();
            assertThat(tab.isDraft()).isTrue();
            assertThat(tab.isModified()).isFalse();
            assertThat(tab.savedSnapshot()).isNull();
            assertThat(tab.result()).isSameAs(result2);

            SwingUtilities.invokeAndWait(tab::disposeForLifecycle);
            assertThat(tab.isDisposed()).isTrue();
            for (int i = 0; i < 200 && !result2.isClosed(); i++) {
                Thread.sleep(10);
            }
            assertThat(result2.isClosed()).isTrue();
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void pageStoreLoadsOnlyInitialPageUntilRowsAreAccessedAndTabSaveGuardBlocksTableAChange(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        AppContext context = AppContext.start(locator);
        try {
            context.workspace().withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE BIGA(ID INT PRIMARY KEY, V VARCHAR(10))");
                    st.execute("INSERT INTO BIGA SELECT X, 'v' FROM SYSTEM_RANGE(1, 1300)");
                    st.execute("CREATE TABLE BIGB(ID INT PRIMARY KEY, V VARCHAR(10))");
                    st.execute("INSERT INTO BIGB SELECT X, 'v' FROM SYSTEM_RANGE(1, 1300)");
                }
                return null;
            });
            DiffConfig config = new DiffConfig(DiffSource.table(new TableRef("PUBLIC", "BIGA")),
                    DiffSource.table(new TableRef("PUBLIC", "BIGB")),
                    List.of(DiffColumnRule.mapped("ID", "ID").withKey(true),
                            DiffColumnRule.mapped("V", "V")),
                    DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION);
            DiffResultSession result = DiffEngine.stage(context.workspace(), config, new DiffCancellation(), null)
                    .complete(null, null);
            SwingUtilities.invokeAndWait(() -> {
                DiffGridPanel p = new DiffGridPanel(result, DisplayFormats.defaults(), Runnable::run, null);
                assertThat(p.leftTable().getRowCount()).isEqualTo(1300);
                assertThat(p.loadedRowCount()).isEqualTo(DiffGridPanel.PAGE_SIZE);
                // Accessing row 0 still does not eagerly fetch the next page.
                p.leftTable().getValueAt(0, 0);
                assertThat(p.loadedRowCount()).isEqualTo(DiffGridPanel.PAGE_SIZE);
                p.dispose();
            });
            result.dispose();
            context.workspace().close();
            context.settingsStore().close();

            // Tab save guard rejects saving under old anchor when Table A differs.
            ConfigLocator locator2 = TestSupport.locator(root.resolve("second"));
            AppContext context2 = AppContext.start(locator2);
            try {
                createTables(context2);
                DiffConfig initial = config();
                DiffResultSession r2 = makeResult(context2, initial);
                DiffConfig changedTable = new DiffConfig(
                        DiffSource.table(new TableRef("PUBLIC", "B")),
                        DiffSource.table(new TableRef("PUBLIC", "A")),
                        initial.rules(), initial.keyResolution(), initial.version());
                DiffTab tab = new DiffTab(context2, r2, new DiffSetupController.TabState(
                        new TableRef("PUBLIC", "A"), "Saved", initial, changedTable));
                assertThat(tab.isModified()).isTrue();
                assertThat(tab.canSaveDefinition()).isFalse();
                assertThat(tab.saveDefinition()).isFalse();
                tab.disposeForLifecycle();
            } finally {
                context2.workspace().close();
                context2.settingsStore().close();
            }
        } finally {
            try {
                context.workspace().close();
            } catch (RuntimeException ignored) {
            }
            try {
                context.settingsStore().close();
            } catch (RuntimeException ignored) {
            }
        }
    }

}
