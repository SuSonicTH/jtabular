package net.weichware.jtable.ui;

import com.formdev.flatlaf.FlatLaf;
import com.formdev.flatlaf.util.UIScale;
import net.weichware.jtable.app.AppContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import java.awt.Window;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Application-wide UI zoom. The percentage is the source of truth; FlatLaf supplies the actual
 * font, icon and component scaling and keeps it composed with operating-system DPI scaling.
 */
public final class UiZoom {

    public static final String UI_KEY = "ui.zoom";
    private static final Logger LOG = LoggerFactory.getLogger(UiZoom.class);

    private final AppContext context;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private UiZoomLevel level;
    private boolean refreshing;

    public UiZoom(AppContext context) {
        this.context = context;
        this.level = UiZoomLevel.parseStored(context.uiState(UI_KEY, Integer.toString(UiZoomLevel.DEFAULT.percent())));
    }

    public UiZoomLevel level() {
        return level;
    }

    public boolean addListener(Runnable listener) {
        return listeners.add(listener);
    }

    public void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    /** Applies the saved zoom before any application window or dialog is constructed. */
    public void configureBeforeUiConstruction() {
        configureSupportedFactors();
        UIScale.setZoomFactor(level.factor());
    }

    /** Applies a level selected from a menu or gesture and persists it as a global preference. */
    public void setLevel(UiZoomLevel requested) {
        if (requested == null || requested == level) {
            return;
        }
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> setLevel(requested));
            return;
        }
        level = requested;
        context.saveUiState(UI_KEY, Integer.toString(level.percent()));
        refreshUi();
    }

    public void step(int levels) {
        setLevel(level.shift(levels));
    }

    /** Re-applies the current zoom and refreshes all windows after the look and feel is replaced. */
    public void refreshAfterLookAndFeelChange() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::refreshAfterLookAndFeelChange);
            return;
        }
        configureSupportedFactors();
        UIScale.setZoomFactor(level.factor());
        FlatLaf.updateUI();
        refreshRegisteredState();
    }

    private void refreshUi() {
        if (refreshing) {
            return;
        }
        refreshing = true;
        try {
            MenuSelectionManager.defaultManager().clearSelectedPath();
            configureSupportedFactors();
            if (UIScale.setZoomFactor(level.factor())) {
                FlatLaf.updateUI();
            }
            refreshRegisteredState();
        } finally {
            refreshing = false;
        }
    }

    private void refreshRegisteredState() {
        UiSizing.refreshAll();
        for (Runnable listener : listeners) {
            try {
                listener.run();
            } catch (RuntimeException e) {
                // A stale view must not prevent the rest of the application from rescaling.
                LOG.warn("Could not refresh a view after UI zoom changed", e);
            }
        }
        for (Window window : Window.getWindows()) {
            if (window.isDisplayable()) {
                window.invalidate();
                window.validate();
                window.repaint();
            }
        }
    }

    private static void configureSupportedFactors() {
        float[] factors = new float[UiZoomLevel.values().length];
        for (int i = 0; i < factors.length; i++) {
            factors[i] = UiZoomLevel.values()[i].factor();
        }
        UIScale.setSupportedZoomFactors(factors);
    }
}
