package net.weichware.jtable.ui;

import com.formdev.flatlaf.util.UIScale;
import net.weichware.jtable.TestSupport;
import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.config.ConfigLocator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JMenu;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.SwingUtilities;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class UiZoomControllerTest {

    @AfterEach
    void resetGlobalScale() {
        UIScale.setZoomFactor(1f);
        UiSizing.refreshAll();
    }

    @Test
    void menuSelectionPersistsAndGestureUpdatesTheCheckedItem(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        AppContext context = AppContext.start(locator);
        AtomicReference<JMenu> menuRef = new AtomicReference<>();
        AtomicInteger listenerCalls = new AtomicInteger();
        try {
            UiZoom zoom = context.zoom();
            zoom.addListener(listenerCalls::incrementAndGet);
            onEdt(() -> menuRef.set(UiZoomMenu.create(zoom)));
            JMenu menu = menuRef.get();
            assertThat(menu.getItemCount()).isEqualTo(UiZoomLevel.values().length);
            JRadioButtonMenuItem item125 = menuItem(menu, "125%");
            JRadioButtonMenuItem item150 = menuItem(menu, "150%");
            assertThat(menuItem(menu, "100%").isSelected()).isTrue();

            onEdt(item150::doClick);
            assertThat(zoom.level()).isEqualTo(UiZoomLevel.Z150);
            assertThat(context.uiState(UiZoom.UI_KEY, "")).isEqualTo("150");
            assertThat(item150.isSelected()).isTrue();
            assertThat(item125.isSelected()).isFalse();
            assertThat(listenerCalls).hasValue(1);

            onEdt(() -> zoom.step(-1));
            assertThat(zoom.level()).isEqualTo(UiZoomLevel.Z125);
            assertThat(item125.isSelected()).isTrue();
            assertThat(item150.isSelected()).isFalse();
            assertThat(listenerCalls).hasValue(2);

            onEdt(() -> zoom.step(100));
            assertThat(zoom.level()).isEqualTo(UiZoomLevel.Z200);
            assertThat(menuItem(menu, "200%").isSelected()).isTrue();
            onEdt(() -> zoom.step(1));
            assertThat(zoom.level()).isEqualTo(UiZoomLevel.Z200);
            assertThat(listenerCalls).hasValue(3);
        } finally {
            UIScale.setZoomFactor(1f);
            UiSizing.refreshAll();
            context.workspace().close();
            context.settingsStore().close();
        }

        AppContext restored = AppContext.start(locator);
        try {
            assertThat(restored.zoom().level()).isEqualTo(UiZoomLevel.Z200);
        } finally {
            restored.workspace().close();
            restored.settingsStore().close();
        }
    }

    @Test
    void unsupportedPersistedValueFallsBackToDefault(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        AppContext context = AppContext.start(locator);
        try {
            context.saveUiState(UiZoom.UI_KEY, "115");
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
        AppContext restored = AppContext.start(locator);
        try {
            assertThat(restored.zoom().level()).isEqualTo(UiZoomLevel.Z100);
        } finally {
            restored.workspace().close();
            restored.settingsStore().close();
        }
    }

    private static JRadioButtonMenuItem menuItem(JMenu menu, String text) {
        for (int i = 0; i < menu.getItemCount(); i++) {
            if (menu.getItem(i) instanceof JRadioButtonMenuItem item && text.equals(item.getText())) {
                return item;
            }
        }
        throw new AssertionError("Missing menu item " + text);
    }

    private static void onEdt(Runnable runnable) throws Exception {
        SwingUtilities.invokeAndWait(runnable::run);
    }
}
