package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.help.DocCatalog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JOptionPane;
import javax.swing.JRootPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.BorderLayout;
import java.awt.Desktop;
import java.awt.Frame;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.beans.PropertyChangeListener;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Non-modal documentation window. Restores and saves its bounds, maximized state, sidebar
 * split and last page through the application UI state, and keeps the rendered page in sync
 * with the current light/dark theme and UI zoom.
 */
public final class DocumentationWindow extends JFrame {

    private static final Logger LOG = LoggerFactory.getLogger(DocumentationWindow.class);

    static final String UI_DOCS_BOUNDS = "ui.docs.bounds";
    static final String UI_DOCS_MAXIMIZED = "ui.docs.maximized";
    static final String UI_DOCS_SPLIT = "ui.docs.split";
    static final String UI_DOCS_LAST_PAGE = "ui.docs.lastPage";

    private static final double DEFAULT_SPLIT = 0.27;

    /** Persisted documentation window state, loaded and saved through the app UI state. */
    record WindowState(Rectangle bounds, boolean maximized, double splitFraction,
                       String pageId, String anchor) {
    }

    private final AppContext context;
    private final DocumentationPanel panel;
    private final Runnable appearanceCleanup;
    private Rectangle lastNormalBounds;

    public DocumentationWindow(AppContext context, Window owner) {
        super("jtabular Documentation");
        this.context = context;
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        UiSizing.bindFrameConstraints(this, 720, 480, 1020, 720);
        if (owner != null) {
            setIconImages(owner.getIconImages());
        }

        WindowState state = loadWindowState(context);
        DocCatalog catalog = DocCatalog.load();
        panel = new DocumentationPanel(catalog, this::openExternal);
        add(panel, BorderLayout.CENTER);

        if (!state.pageId().isEmpty()) {
            panel.open(state.pageId(), state.anchor());
        }
        panel.setDividerFraction(state.splitFraction());

        Rectangle normal = state.bounds() != null ? clampBounds(state.bounds(), owner) : defaultBounds(owner);
        lastNormalBounds = normal;
        setBounds(normal);
        if (state.maximized()) {
            setExtendedState(Frame.MAXIMIZED_BOTH);
        }

        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                rememberNormalBounds();
            }

            @Override
            public void componentMoved(ComponentEvent e) {
                rememberNormalBounds();
            }
        });
        appearanceCleanup = installAppearanceRefresh(context, panel::refreshAppearance);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                saveState();
                dispose();
            }

            @Override
            public void windowClosed(WindowEvent e) {
                appearanceCleanup.run();
            }
        });

        JRootPane root = getRootPane();
        root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_F1, 0), "focusDocsSearch");
        root.getActionMap().put("focusDocsSearch", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                panel.focusSearch();
            }
        });
    }

    /** Persists the window bounds, maximized state, split and current page. */
    public void saveState() {
        boolean maximized = (getExtendedState() & Frame.MAXIMIZED_BOTH) == Frame.MAXIMIZED_BOTH;
        Rectangle bounds = lastNormalBounds;
        if (!maximized && isShowing() && getWidth() > 0 && getHeight() > 0) {
            bounds = getBounds();
        }
        saveWindowState(context, bounds, maximized, panel.dividerFraction(),
                panel.currentPageId(), panel.currentAnchor());
    }

    private void rememberNormalBounds() {
        if ((getExtendedState() & Frame.MAXIMIZED_BOTH) == 0
                && isShowing() && getWidth() > 0 && getHeight() > 0) {
            lastNormalBounds = getBounds();
        }
    }

    /**
     * Returns the extended state to use when raising an existing documentation window:
     * only the minimized bit is cleared, so a maximized window stays maximized.
     */
    public static int stateAfterRaise(int extendedState) {
        return extendedState & ~Frame.ICONIFIED;
    }

    /**
     * Registers the documentation view for theme and zoom refreshes and returns a cleanup
     * action that removes both listeners.
     */
    static Runnable installAppearanceRefresh(AppContext context, Runnable onAppearanceChange) {
        Runnable zoomListener = onAppearanceChange;
        PropertyChangeListener lookAndFeelListener = event -> {
            if ("lookAndFeel".equals(event.getPropertyName())) {
                SwingUtilities.invokeLater(onAppearanceChange);
            }
        };
        context.zoom().addListener(zoomListener);
        UIManager.addPropertyChangeListener(lookAndFeelListener);
        return () -> {
            context.zoom().removeListener(zoomListener);
            UIManager.removePropertyChangeListener(lookAndFeelListener);
        };
    }

    /** Loads the persisted window state, falling back to defaults for missing or invalid values. */
    static WindowState loadWindowState(AppContext context) {
        Rectangle bounds = parseBounds(context.uiState(UI_DOCS_BOUNDS, ""));
        boolean maximized = "true".equalsIgnoreCase(context.uiState(UI_DOCS_MAXIMIZED, "false"));
        double split = parseFraction(context.uiState(UI_DOCS_SPLIT, ""));
        String[] location = splitLocation(context.uiState(UI_DOCS_LAST_PAGE, ""));
        return new WindowState(bounds, maximized, split > 0 ? split : DEFAULT_SPLIT,
                location[0], location[1]);
    }

    /** Saves the documentation window state into the application UI state. */
    static void saveWindowState(AppContext context, Rectangle bounds, boolean maximized,
                                double splitFraction, String pageId, String anchor) {
        if (bounds != null && bounds.width > 0 && bounds.height > 0) {
            context.saveUiState(UI_DOCS_BOUNDS, formatBounds(bounds));
            context.saveUiState(UI_DOCS_MAXIMIZED, Boolean.toString(maximized));
        }
        context.saveUiState(UI_DOCS_SPLIT,
                String.format(Locale.ROOT, "%.4f", Math.max(0, Math.min(1, splitFraction))));
        context.saveUiState(UI_DOCS_LAST_PAGE, formatLocation(pageId, anchor));
    }

    private void openExternal(String href) {
        String target = href == null ? "" : href.trim();
        if (target.isEmpty()) {
            return;
        }
        URI uri = parseUri(target);
        if (uri != null) {
            try {
                if (Desktop.isDesktopSupported()
                        && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                    Desktop.getDesktop().browse(uri);
                    return;
                }
            } catch (Exception e) {
                LOG.warn("Could not open documentation link in the system browser: {}", target, e);
            }
        }
        copyToClipboard(target);
        if (!GraphicsEnvironment.isHeadless()) {
            JOptionPane.showMessageDialog(this,
                    "Could not open your web browser.\nThe link was copied to the clipboard:\n\n" + target,
                    "Open link", JOptionPane.INFORMATION_MESSAGE);
        }
    }

    private static URI parseUri(String value) {
        try {
            return new URI(value);
        } catch (URISyntaxException first) {
            try {
                return new URI(value.replace(" ", "%20"));
            } catch (URISyntaxException second) {
                return null;
            }
        }
    }

    private static void copyToClipboard(String text) {
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
        } catch (RuntimeException e) {
            LOG.warn("Could not copy documentation link to the clipboard", e);
        }
    }

    private static Rectangle defaultBounds(Window owner) {
        Rectangle screen = usableScreenFor(owner);
        int width = Math.min(UiSizing.px(1020), screen.width);
        int height = Math.min(UiSizing.px(720), screen.height);
        int centerX;
        int centerY;
        if (owner != null && owner.isShowing()) {
            centerX = owner.getX() + owner.getWidth() / 2;
            centerY = owner.getY() + owner.getHeight() / 2;
        } else {
            centerX = screen.x + screen.width / 2;
            centerY = screen.y + screen.height / 2;
        }
        int x = Math.max(screen.x, Math.min(centerX - width / 2, screen.x + screen.width - width));
        int y = Math.max(screen.y, Math.min(centerY - height / 2, screen.y + screen.height - height));
        return new Rectangle(x, y, width, height);
    }

    private static Rectangle usableScreenFor(Window window) {
        if (window != null) {
            try {
                GraphicsConfiguration configuration = window.getGraphicsConfiguration();
                if (configuration != null) {
                    return usableBounds(configuration);
                }
            } catch (RuntimeException ignored) {
                // Fall back to the primary screen's usable bounds.
            }
        }
        return GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
    }

    private static List<Rectangle> availableScreens() {
        List<Rectangle> screens = new ArrayList<>();
        try {
            for (GraphicsDevice device : GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices()) {
                try {
                    screens.add(usableBounds(device.getDefaultConfiguration()));
                } catch (RuntimeException ignored) {
                    // Skip a screen whose bounds cannot be queried.
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Fall back to the primary screen below.
        }
        if (screens.isEmpty()) {
            screens.add(GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds());
        }
        return screens;
    }

    private static Rectangle usableBounds(GraphicsConfiguration configuration) {
        Rectangle bounds = configuration.getBounds();
        Insets insets = Toolkit.getDefaultToolkit().getScreenInsets(configuration);
        return new Rectangle(bounds.x + insets.left, bounds.y + insets.top,
                Math.max(1, bounds.width - insets.left - insets.right),
                Math.max(1, bounds.height - insets.top - insets.bottom));
    }

    /**
     * Picks the provided screen that overlaps {@code target} the most; returns
     * {@code fallback} when the target does not overlap any screen.
     */
    static Rectangle pickScreen(Rectangle target, List<Rectangle> screens, Rectangle fallback) {
        if (target != null && screens != null) {
            Rectangle best = null;
            long bestArea = 0;
            for (Rectangle screen : screens) {
                if (screen == null) {
                    continue;
                }
                Rectangle overlap = screen.intersection(target);
                long area = overlap.width > 0 && overlap.height > 0
                        ? (long) overlap.width * (long) overlap.height : 0;
                if (area > bestArea) {
                    bestArea = area;
                    best = screen;
                }
            }
            if (best != null) {
                return best;
            }
        }
        return fallback;
    }

    private static Rectangle clampBounds(Rectangle stored, Window owner) {
        Rectangle fallback = usableScreenFor(owner);
        Rectangle screen = pickScreen(stored, availableScreens(), fallback);
        return clampBounds(stored, screen);
    }

    /** Fits a stored rectangle into the given usable screen bounds while honouring minimum size. */
    static Rectangle clampBounds(Rectangle stored, Rectangle screen) {
        int minWidth = Math.min(UiSizing.px(720), screen.width);
        int minHeight = Math.min(UiSizing.px(480), screen.height);
        int width = Math.max(minWidth, Math.min(stored.width, screen.width));
        int height = Math.max(minHeight, Math.min(stored.height, screen.height));
        int x = Math.max(screen.x, Math.min(stored.x, screen.x + screen.width - width));
        int y = Math.max(screen.y, Math.min(stored.y, screen.y + screen.height - height));
        return new Rectangle(x, y, width, height);
    }

    static String formatBounds(Rectangle bounds) {
        return bounds.x + "," + bounds.y + "," + bounds.width + "," + bounds.height;
    }

    /** Parses {@code x,y,width,height}; returns {@code null} for malformed or empty values. */
    static Rectangle parseBounds(String stored) {
        if (stored == null || stored.isBlank()) {
            return null;
        }
        String[] parts = stored.split(",");
        if (parts.length != 4) {
            return null;
        }
        try {
            int x = Integer.parseInt(parts[0].trim());
            int y = Integer.parseInt(parts[1].trim());
            int width = Integer.parseInt(parts[2].trim());
            int height = Integer.parseInt(parts[3].trim());
            if (width <= 0 || height <= 0) {
                return null;
            }
            return new Rectangle(x, y, width, height);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static double parseFraction(String stored) {
        if (stored == null || stored.isBlank()) {
            return -1;
        }
        try {
            double value = Double.parseDouble(stored.trim());
            return value > 0 && value < 1 ? value : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    static String formatLocation(String pageId, String anchor) {
        if (pageId == null || pageId.isBlank()) {
            return "";
        }
        String cleanPage = pageId.trim();
        String cleanAnchor = anchor == null ? "" : anchor.trim();
        return cleanAnchor.isEmpty() ? cleanPage : cleanPage + "#" + cleanAnchor;
    }

    /** Splits a stored {@code page} or {@code page#anchor} location; never returns null entries. */
    static String[] splitLocation(String stored) {
        if (stored == null || stored.isBlank()) {
            return new String[]{"", ""};
        }
        String value = stored.trim();
        int hash = value.indexOf('#');
        if (hash < 0) {
            return new String[]{value, ""};
        }
        return new String[]{value.substring(0, hash).trim(), value.substring(hash + 1).trim()};
    }
}
