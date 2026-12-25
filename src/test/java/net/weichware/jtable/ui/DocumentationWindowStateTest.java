package net.weichware.jtable.ui;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.app.AppContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.Frame;
import java.awt.Rectangle;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class DocumentationWindowStateTest {

    @Test
    void boundsRoundTripAndInvalidValuesFallBack() {
        Rectangle bounds = new Rectangle(100, 80, 1020, 720);

        assertThat(DocumentationWindow.formatBounds(bounds)).isEqualTo("100,80,1020,720");
        assertThat(DocumentationWindow.parseBounds(DocumentationWindow.formatBounds(bounds))).isEqualTo(bounds);

        assertThat(DocumentationWindow.parseBounds(null)).isNull();
        assertThat(DocumentationWindow.parseBounds("")).isNull();
        assertThat(DocumentationWindow.parseBounds("1,2,3")).isNull();
        assertThat(DocumentationWindow.parseBounds("1,2,3,4,5")).isNull();
        assertThat(DocumentationWindow.parseBounds("a,b,c,d")).isNull();
        assertThat(DocumentationWindow.parseBounds("1,2,0,300")).isNull();
        assertThat(DocumentationWindow.parseBounds("1,2,300,-5")).isNull();
    }

    @Test
    void locationRoundTripsPageAndAnchor() {
        assertThat(DocumentationWindow.formatLocation("index", "")).isEqualTo("index");
        assertThat(DocumentationWindow.formatLocation("index", null)).isEqualTo("index");
        assertThat(DocumentationWindow.formatLocation("pivot-tables", "filters"))
                .isEqualTo("pivot-tables#filters");
        assertThat(DocumentationWindow.formatLocation("", "ignored")).isEmpty();
        assertThat(DocumentationWindow.formatLocation(null, "ignored")).isEmpty();

        assertThat(DocumentationWindow.splitLocation("pivot-tables#filters"))
                .containsExactly("pivot-tables", "filters");
        assertThat(DocumentationWindow.splitLocation("index")).containsExactly("index", "");
        assertThat(DocumentationWindow.splitLocation(null)).containsExactly("", "");
        assertThat(DocumentationWindow.splitLocation("  ")).containsExactly("", "");
        assertThat(DocumentationWindow.splitLocation(" guide # details "))
                .containsExactly("guide", "details");
    }

    @Test
    void windowStateIsPersistedAndRestoredThroughUiState(@TempDir Path root) throws Exception {
        AppContext context = AppContext.start(TestSupport.locator(root));
        try {
            DocumentationWindow.WindowState defaults = DocumentationWindow.loadWindowState(context);
            assertThat(defaults.bounds()).isNull();
            assertThat(defaults.maximized()).isFalse();
            assertThat(defaults.splitFraction()).isEqualTo(0.27);
            assertThat(defaults.pageId()).isEmpty();
            assertThat(defaults.anchor()).isEmpty();

            Rectangle bounds = new Rectangle(-1500, 120, 1000, 700);
            DocumentationWindow.saveWindowState(context, bounds, true, 0.3456,
                    "pivot-tables", "filters");

            DocumentationWindow.WindowState loaded = DocumentationWindow.loadWindowState(context);
            assertThat(loaded.bounds()).isEqualTo(bounds);
            assertThat(loaded.maximized()).isTrue();
            assertThat(loaded.splitFraction()).isEqualTo(0.3456);
            assertThat(loaded.pageId()).isEqualTo("pivot-tables");
            assertThat(loaded.anchor()).isEqualTo("filters");

            context.saveUiState(DocumentationWindow.UI_DOCS_BOUNDS, "not-bounds");
            context.saveUiState(DocumentationWindow.UI_DOCS_MAXIMIZED, "sometimes");
            context.saveUiState(DocumentationWindow.UI_DOCS_SPLIT, "1.5");
            context.saveUiState(DocumentationWindow.UI_DOCS_LAST_PAGE, "   ");

            DocumentationWindow.WindowState invalid = DocumentationWindow.loadWindowState(context);
            assertThat(invalid.bounds()).isNull();
            assertThat(invalid.maximized()).isFalse();
            assertThat(invalid.splitFraction()).isEqualTo(0.27);
            assertThat(invalid.pageId()).isEmpty();
            assertThat(invalid.anchor()).isEmpty();
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void savedBoundsStayOnTheSecondaryScreenAndFallBackWhenOffScreen() {
        Rectangle primary = new Rectangle(0, 0, 1920, 1040);
        Rectangle secondary = new Rectangle(-1920, 0, 1920, 1040);
        List<Rectangle> screens = List.of(primary, secondary);

        Rectangle onSecondary = new Rectangle(-1500, 100, 1000, 700);
        assertThat(DocumentationWindow.pickScreen(onSecondary, screens, primary)).isEqualTo(secondary);
        assertThat(DocumentationWindow.pickScreen(onSecondary, screens, primary))
                .isEqualTo(DocumentationWindow.pickScreen(onSecondary, screens, secondary));

        Rectangle onPrimary = new Rectangle(100, 100, 800, 600);
        assertThat(DocumentationWindow.pickScreen(onPrimary, screens, secondary)).isEqualTo(primary);

        Rectangle offScreen = new Rectangle(5000, 5000, 800, 600);
        assertThat(DocumentationWindow.pickScreen(offScreen, screens, secondary)).isEqualTo(secondary);
        assertThat(DocumentationWindow.pickScreen(null, screens, secondary)).isEqualTo(secondary);

        Rectangle clamped = DocumentationWindow.clampBounds(new Rectangle(-2500, 100, 1000, 700), secondary);
        assertThat(clamped.x).isEqualTo(-1920);
        assertThat(clamped.y).isEqualTo(100);
        assertThat(clamped.width).isEqualTo(1000);
        assertThat(clamped.height).isEqualTo(700);

        Rectangle oversized = DocumentationWindow.clampBounds(new Rectangle(50, 60, 5000, 5000), primary);
        assertThat(oversized).isEqualTo(primary);
    }

    @Test
    void raisingClearsOnlyTheMinimizedBit() {
        assertThat(DocumentationWindow.stateAfterRaise(Frame.NORMAL)).isEqualTo(Frame.NORMAL);
        assertThat(DocumentationWindow.stateAfterRaise(Frame.ICONIFIED)).isEqualTo(Frame.NORMAL);
        assertThat(DocumentationWindow.stateAfterRaise(Frame.ICONIFIED | Frame.MAXIMIZED_BOTH))
                .isEqualTo(Frame.MAXIMIZED_BOTH);
        assertThat(DocumentationWindow.stateAfterRaise(Frame.MAXIMIZED_BOTH))
                .isEqualTo(Frame.MAXIMIZED_BOTH);
    }

    @Test
    void appearanceRefreshListenersAreRemovedWhenTheWindowCloses(@TempDir Path root) throws Exception {
        AppContext context = AppContext.start(TestSupport.locator(root));
        UiZoomLevel original = context.zoom().level();
        try {
            AtomicInteger refreshes = new AtomicInteger();
            int listenersBefore = UIManager.getPropertyChangeListeners().length;

            Runnable cleanup = DocumentationWindow.installAppearanceRefresh(context, refreshes::incrementAndGet);
            assertThat(UIManager.getPropertyChangeListeners().length).isEqualTo(listenersBefore + 1);

            UiZoomLevel zoomed = original == UiZoomLevel.Z125 ? UiZoomLevel.Z100 : UiZoomLevel.Z125;
            onEdt(() -> context.zoom().setLevel(zoomed));
            int beforeCleanup = refreshes.get();
            assertThat(beforeCleanup).isGreaterThan(0);

            cleanup.run();
            assertThat(UIManager.getPropertyChangeListeners().length).isEqualTo(listenersBefore);

            UiZoomLevel afterCleanup = zoomed == UiZoomLevel.Z125 ? UiZoomLevel.Z100 : UiZoomLevel.Z125;
            onEdt(() -> context.zoom().setLevel(afterCleanup));
            assertThat(refreshes.get()).isEqualTo(beforeCleanup);
        } finally {
            onEdt(() -> context.zoom().setLevel(original));
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    private static void onEdt(Runnable action) throws Exception {
        if (SwingUtilities.isEventDispatchThread()) {
            action.run();
        } else {
            SwingUtilities.invokeAndWait(action);
        }
    }
}
