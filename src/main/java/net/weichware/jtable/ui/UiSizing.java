package net.weichware.jtable.ui;

import com.formdev.flatlaf.util.UIScale;

import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JTable;
import javax.swing.border.AbstractBorder;
import javax.swing.border.Border;
import javax.swing.table.TableColumn;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsEnvironment;
import java.awt.GridBagConstraints;
import java.awt.Insets;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/**
 * Central place for scaling logical 100% dimensions to the current UI zoom and for refreshing
 * dimensions that Swing does not recompute when the FlatLaf scale changes.
 */
public final class UiSizing {

    private record Size(int width, int height) {
        Dimension scale() {
            return new Dimension(px(width), px(height));
        }
    }

    private record WindowSize(int width, int height, boolean preferred) {
        Dimension scale() {
            return new Dimension(px(width), px(height));
        }
    }

    private record FrameConstraints(int minWidth, int minHeight, int prefWidth, int prefHeight) {
    }

    private record FitConstraints(int minWidth, int minHeight, int prefWidth, int prefHeight) {
    }

    private record FontRowHeight(int minimum, int padding) {
    }

    private record EdgeInsets(int top, int left, int bottom, int right) {
        Insets insets() {
            return UiSizing.insets(top, left, bottom, right);
        }
    }

    private record FontSpec(String family, int style, int logicalPoints) {
        java.awt.Font font() {
            return new java.awt.Font(family, style, fontSize(logicalPoints));
        }
    }

    /**
     * Insets shared with GridBagConstraints clones. GridBagLayout stores a clone of the
     * constraints, so keeping the same mutable Insets instance lets the layout see zoom changes.
     */
    private static final class ScaledInsets extends Insets {
        private final int logicalTop;
        private final int logicalLeft;
        private final int logicalBottom;
        private final int logicalRight;

        private ScaledInsets(int top, int left, int bottom, int right) {
            super(px(top), px(left), px(bottom), px(right));
            this.logicalTop = top;
            this.logicalLeft = left;
            this.logicalBottom = bottom;
            this.logicalRight = right;
        }

        void update() {
            top = px(logicalTop);
            left = px(logicalLeft);
            bottom = px(logicalBottom);
            right = px(logicalRight);
        }

        @Override
        public Object clone() {
            return this;
        }
    }

    /** An empty border whose insets follow zoom without needing to be replaced. */
    private static final class ScaledEmptyBorder extends AbstractBorder {
        private final int top;
        private final int left;
        private final int bottom;
        private final int right;

        private ScaledEmptyBorder(int top, int left, int bottom, int right) {
            this.top = top;
            this.left = left;
            this.bottom = bottom;
            this.right = right;
        }

        @Override
        public Insets getBorderInsets(Component component) {
            return getBorderInsets(component, new Insets(0, 0, 0, 0));
        }

        @Override
        public Insets getBorderInsets(Component component, Insets insets) {
            insets.set(px(top), px(left), px(bottom), px(right));
            return insets;
        }
    }

    private static final Map<JComponent, Size> PREFERRED = new WeakHashMap<>();
    private static final Map<JComponent, Size> MINIMUM = new WeakHashMap<>();
    private static final Map<JComponent, Size> MAXIMUM = new WeakHashMap<>();
    private static final Map<JTable, Integer> ROW_HEIGHTS = new WeakHashMap<>();
    private static final Map<JTable, FontRowHeight> FONT_ROW_HEIGHTS = new WeakHashMap<>();
    private static final Map<JComponent, FontSpec> FONTS = new WeakHashMap<>();
    private static final Map<TableColumn, Integer> COLUMN_WIDTHS = new WeakHashMap<>();
    private static final Map<AbstractButton, EdgeInsets> MARGINS = new WeakHashMap<>();
    // Insets equality is field-based and these instances are mutable, so track them by identity.
    private static final List<WeakReference<ScaledInsets>> CONSTRAINTS_INSETS = new ArrayList<>();
    private static final Map<Window, WindowSize> WINDOW_SIZES = new WeakHashMap<>();
    private static final Map<Window, Size> WINDOW_MINIMUMS = new WeakHashMap<>();
    private static final Map<Window, Boolean> AUTO_PACK_WINDOWS = new WeakHashMap<>();
    private static final Map<JFrame, FrameConstraints> FRAME_CONSTRAINTS = new WeakHashMap<>();
    private static final Map<Window, FitConstraints> FIT_WINDOWS = new WeakHashMap<>();
    private static final Map<javax.swing.JSplitPane, DividerState> DIVIDERS = new WeakHashMap<>();

    private UiSizing() {
    }

    public static int px(int logicalPixels) {
        return Math.round(logicalPixels * UIScale.getZoomFactor());
    }

    public static float px(float logicalPixels) {
        return logicalPixels * UIScale.getZoomFactor();
    }

    /** Converts a displayed pixel measurement back to logical 100% units. */
    public static int logicalPixels(int viewPixels) {
        return Math.round(viewPixels / UIScale.getZoomFactor());
    }

    /** Converts view pixels to logical 100% units, rounding up so content is never truncated. */
    public static int logicalPixelsCeiling(int viewPixels) {
        return (int) Math.ceil(viewPixels / UIScale.getZoomFactor());
    }

    public static Dimension dimension(int logicalWidth, int logicalHeight) {
        return new Dimension(px(logicalWidth), px(logicalHeight));
    }

    /** Unscaled logical dimensions (for passing as fitWindow tiers or layout arithmetic). */
    public static Dimension logicalDimension(int width, int height) {
        return new Dimension(width, height);
    }

    public static Insets insets(int top, int left, int bottom, int right) {
        return new Insets(px(top), px(left), px(bottom), px(right));
    }

    public static Border emptyBorder(int top, int left, int bottom, int right) {
        return new ScaledEmptyBorder(top, left, bottom, right);
    }

    /** Sets and tracks button margin padding in logical 100% pixels. */
    public static void setMargin(AbstractButton button, int top, int left, int bottom, int right) {
        EdgeInsets edges = new EdgeInsets(top, left, bottom, right);
        synchronized (MARGINS) {
            MARGINS.put(button, edges);
        }
        button.setMargin(edges.insets());
    }

    /** Sets and tracks GridBagConstraints insets in logical 100% pixels. */
    public static void setInsets(GridBagConstraints constraints, int top, int left, int bottom, int right) {
        ScaledInsets insets = new ScaledInsets(top, left, bottom, right);
        synchronized (CONSTRAINTS_INSETS) {
            CONSTRAINTS_INSETS.removeIf(reference -> reference.get() == null);
            CONSTRAINTS_INSETS.add(new WeakReference<>(insets));
        }
        constraints.insets = insets;
    }

    /** Sets and tracks a table column preferred width in logical 100% pixels. */
    public static void setColumnPreferredWidth(TableColumn column, int logicalWidth) {
        synchronized (COLUMN_WIDTHS) {
            COLUMN_WIDTHS.put(column, logicalWidth);
        }
        column.setPreferredWidth(px(logicalWidth));
        column.setWidth(px(logicalWidth));
    }

    /** Registers a dialog that has no explicit size so it is repacked when zoom changes. */
    public static void registerAutoPack(Window window) {
        if (window instanceof java.awt.Dialog) {
            synchronized (AUTO_PACK_WINDOWS) {
                if (!WINDOW_SIZES.containsKey(window)) {
                    AUTO_PACK_WINDOWS.put(window, Boolean.TRUE);
                }
            }
        }
    }

    public static void setPreferredSize(JComponent component, int logicalWidth, int logicalHeight) {
        synchronized (PREFERRED) {
            PREFERRED.put(component, new Size(logicalWidth, logicalHeight));
        }
        component.setPreferredSize(new Size(logicalWidth, logicalHeight).scale());
    }

    public static void setMinimumSize(JComponent component, int logicalWidth, int logicalHeight) {
        synchronized (MINIMUM) {
            MINIMUM.put(component, new Size(logicalWidth, logicalHeight));
        }
        component.setMinimumSize(new Size(logicalWidth, logicalHeight).scale());
    }

    public static void setMaximumSize(JComponent component, int logicalWidth, int logicalHeight) {
        synchronized (MAXIMUM) {
            MAXIMUM.put(component, new Size(logicalWidth, logicalHeight));
        }
        component.setMaximumSize(new Size(logicalWidth, logicalHeight).scale());
    }

    public static void setRowHeight(JTable table, int logicalHeight) {
        synchronized (ROW_HEIGHTS) {
            ROW_HEIGHTS.put(table, logicalHeight);
        }
        table.setRowHeight(px(logicalHeight));
    }

    /**
     * Gives a component a monospaced font at the normal UI text size. Font point sizes follow the
     * user zoom only; operating-system DPI scaling is applied by the Java font system itself.
     */
    public static void setMonospacedFont(JComponent component, int logicalPoints) {
        FontSpec spec = new FontSpec(java.awt.Font.MONOSPACED, java.awt.Font.PLAIN, logicalPoints);
        synchronized (FONTS) {
            FONTS.put(component, spec);
        }
        component.setFont(spec.font());
    }

    /** Infers the logical point size of the component's current font and keeps it zoom-aware. */
    public static void keepMonospacedFont(JComponent component) {
        java.awt.Font current = component.getFont();
        int logicalPoints = Math.max(1, Math.round(current.getSize2D() / UIScale.getZoomFactor()));
        setMonospacedFont(component, logicalPoints);
    }

    private static int fontSize(int logicalPoints) {
        return Math.max(1, Math.round(logicalPoints * UIScale.getZoomFactor()));
    }

    /** Sizes row height from the current font plus scaled padding, with a scaled minimum. */
    public static void setFontBasedRowHeight(JTable table, int logicalMinimum, int logicalPadding) {
        FontRowHeight height = new FontRowHeight(logicalMinimum, logicalPadding);
        synchronized (FONT_ROW_HEIGHTS) {
            ROW_HEIGHTS.remove(table);
            FONT_ROW_HEIGHTS.put(table, height);
        }
        applyFontRowHeight(table, height);
    }

    private static void applyFontRowHeight(JTable table, FontRowHeight height) {
        int fontHeight = table.getFontMetrics(table.getFont()).getHeight();
        table.setRowHeight(Math.max(px(height.minimum()), fontHeight + px(height.padding())));
    }

    public static void setWindowMinimumSize(Window window, int logicalWidth, int logicalHeight) {
        synchronized (WINDOW_MINIMUMS) {
            WINDOW_MINIMUMS.put(window, new Size(logicalWidth, logicalHeight));
        }
        window.setMinimumSize(new Size(logicalWidth, logicalHeight).scale());
    }

    /** Sizes a dialog from its preferred size, keeping it centred and on-screen when already open. */
    public static void setWindowPreferredSize(Window window, int logicalWidth, int logicalHeight) {
        synchronized (WINDOW_SIZES) {
            WINDOW_SIZES.put(window, new WindowSize(logicalWidth, logicalHeight, true));
        }
        window.setPreferredSize(new Size(logicalWidth, logicalHeight).scale());
    }

    /** Sizes a window to fixed logical dimensions. */
    public static void setWindowSize(Window window, int logicalWidth, int logicalHeight) {
        synchronized (WINDOW_SIZES) {
            WINDOW_SIZES.put(window, new WindowSize(logicalWidth, logicalHeight, false));
        }
        window.setSize(new Size(logicalWidth, logicalHeight).scale());
    }

    public static void bindFrameConstraints(JFrame frame, int minWidth, int minHeight,
                                            int preferredWidth, int preferredHeight) {
        FrameConstraints constraints = new FrameConstraints(minWidth, minHeight, preferredWidth, preferredHeight);
        synchronized (FRAME_CONSTRAINTS) {
            FRAME_CONSTRAINTS.put(frame, constraints);
        }
        frame.setMinimumSize(cappedMinimum(frame, dimension(minWidth, minHeight)));
        frame.setPreferredSize(dimension(preferredWidth, preferredHeight));
    }

    /**
     * Sizes a dialog/window to a logical preferred tier with a logical minimum, clamped to
     * the owner/current screen, and keeps it scaled on zoom changes. Callers must not call
     * {@code pack()} after this method.
     */
    public static void fitWindow(Window window, Dimension minLogical, Dimension preferredLogical) {
        if (window == null) {
            return;
        }
        Dimension min = minLogical == null ? new Dimension(0, 0) : minLogical;
        Dimension pref = preferredLogical == null ? min : preferredLogical;
        FitConstraints constraints = new FitConstraints(min.width, min.height, pref.width, pref.height);
        synchronized (FIT_WINDOWS) {
            FIT_WINDOWS.put(window, constraints);
            WINDOW_SIZES.remove(window);
            WINDOW_MINIMUMS.remove(window);
            AUTO_PACK_WINDOWS.remove(window);
        }
        applyFit(window, constraints, true);
    }

    /** Convenience overload taking logical pixel dimensions. */
    public static void fitWindow(Window window, int minWidth, int minHeight,
                                 int preferredWidth, int preferredHeight) {
        fitWindow(window, new Dimension(minWidth, minHeight), new Dimension(preferredWidth, preferredHeight));
    }

    private static void applyFit(Window window, FitConstraints constraints, boolean first) {
        Dimension minimum = dimension(constraints.minWidth(), constraints.minHeight());
        Dimension preferred = dimension(constraints.prefWidth(), constraints.prefHeight());
        Rectangle usable = usableBounds(window);
        minimum.width = Math.min(minimum.width, usable.width);
        minimum.height = Math.min(minimum.height, usable.height);
        preferred.width = Math.min(Math.max(preferred.width, minimum.width), usable.width);
        preferred.height = Math.min(Math.max(preferred.height, minimum.height), usable.height);
        window.setMinimumSize(minimum);
        window.setPreferredSize(preferred);
        int width = preferred.width;
        int height = preferred.height;
        if (!first && window.isDisplayable() && window.getWidth() > 0 && window.getHeight() > 0) {
            Point center = new Point(window.getX() + window.getWidth() / 2,
                    window.getY() + window.getHeight() / 2);
            width = Math.max(minimum.width, Math.min(width, usable.width));
            height = Math.max(minimum.height, Math.min(height, usable.height));
            clampBoundsTo(window, usable, new Rectangle(center.x - width / 2, center.y - height / 2, width, height));
            return;
        }
        window.setSize(width, height);
        if (window.isDisplayable()) {
            clampToScreen(window);
        }
    }

    private static void clampBoundsTo(Window window, Rectangle usable, Rectangle desired) {
        int width = Math.min(desired.width, usable.width);
        int height = Math.min(desired.height, usable.height);
        int x = Math.max(usable.x, Math.min(desired.x, usable.x + usable.width - width));
        int y = Math.max(usable.y, Math.min(desired.y, usable.y + usable.height - height));
        window.setBounds(x, y, width, height);
    }

    // ---- persisted split-pane fractions ----

    private static final class DividerState {
        private final WeakReference<javax.swing.JSplitPane> paneRef;
        private double fraction;
        private double lastFraction;
        private boolean applied;
        private boolean applying;
        private boolean dragging;
        private int lastExtent;
        private Consumer<Double> persist;
        private javax.swing.Timer persistTimer;

        private DividerState(javax.swing.JSplitPane pane, double fraction, Consumer<Double> persist) {
            this.paneRef = new WeakReference<>(pane);
            this.fraction = clampFraction(fraction);
            this.lastFraction = this.fraction;
            this.persist = persist;
            installListeners(pane);
        }

        private static double clampFraction(double value) {
            if (!Double.isFinite(value)) {
                return 0.2;
            }
            return Math.max(0.0, Math.min(1.0, value));
        }

        private void installListeners(javax.swing.JSplitPane pane) {
            pane.addComponentListener(new ComponentAdapter() {
                @Override
                public void componentResized(ComponentEvent e) {
                    javax.swing.JSplitPane target = paneRef.get();
                    if (target == null) {
                        return;
                    }
                    int extent = extent(target);
                    if (extent <= 0) {
                        applied = false;
                        lastExtent = 0;
                        return;
                    }
                    boolean widthChanged = lastExtent > 0 && extent != lastExtent;
                    lastExtent = extent;
                    if (!applied) {
                        applied = true;
                        applyFraction(target, fraction);
                    } else if (widthChanged && !dragging) {
                        applyFraction(target, lastFraction);
                        // Some LaFs adjust the divider again during the subsequent layout pass.
                        javax.swing.SwingUtilities.invokeLater(() -> {
                            javax.swing.JSplitPane current = paneRef.get();
                            if (current != null && !dragging) {
                                applyFraction(current, lastFraction);
                            }
                        });
                    }
                }

                @Override
                public void componentHidden(ComponentEvent e) {
                    rememberCurrent();
                    applied = false;
                }

                @Override
                public void componentShown(ComponentEvent e) {
                    javax.swing.JSplitPane target = paneRef.get();
                    if (target == null) {
                        return;
                    }
                    int extent = extent(target);
                    if (extent > 0) {
                        applied = true;
                        lastExtent = extent;
                        applyFraction(target, fraction);
                    }
                }
            });
            pane.addPropertyChangeListener("dividerLocation", event -> {
                javax.swing.JSplitPane target = paneRef.get();
                if (target == null || applying) {
                    return;
                }
                int extent = extent(target);
                if (extent <= 0 || target.getDividerSize() >= extent) {
                    return;
                }
                // Ignore layout-driven changes while the split is being resized.
                if (lastExtent > 0 && extent != lastExtent && !dragging) {
                    return;
                }
                double actual = currentFraction(target);
                if (!Double.isFinite(actual)) {
                    return;
                }
                lastFraction = clampFraction(actual);
                fraction = lastFraction;
                if (dragging) {
                    schedulePersist();
                } else {
                    schedulePersist();
                }
            });
            attachDividerMouseListener(pane);
        }

        private void attachDividerMouseListener(javax.swing.JSplitPane pane) {
            if (!(pane.getUI() instanceof javax.swing.plaf.basic.BasicSplitPaneUI ui)) {
                return;
            }
            java.awt.Component divider = ui.getDivider();
            if (divider == null) {
                return;
            }
            divider.addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    dragging = true;
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    dragging = false;
                    rememberCurrent();
                    if (persist != null) {
                        cancelTimer();
                        persist.accept(fraction);
                    } else {
                        schedulePersist();
                    }
                }
            });
        }

        private void rememberCurrent() {
            javax.swing.JSplitPane target = paneRef.get();
            if (target == null) {
                return;
            }
            double actual = currentFraction(target);
            if (Double.isFinite(actual) && extent(target) > 0) {
                lastFraction = clampFraction(actual);
                fraction = lastFraction;
            }
        }

        private void applyFraction(javax.swing.JSplitPane pane, double targetFraction) {
            if (pane == null) {
                return;
            }
            int extent = extent(pane);
            int total = extent - pane.getDividerSize();
            if (extent <= 0 || total <= 0) {
                applied = false;
                return;
            }
            int min = minimumLocation(pane, total);
            int max = maximumLocation(pane, total);
            int location = (int) Math.round(total * clampFraction(targetFraction));
            location = Math.max(min, Math.min(max, location));
            if (pane.getDividerLocation() == location) {
                return;
            }
            applying = true;
            try {
                pane.setDividerLocation(location);
            } finally {
                applying = false;
            }
        }

        private int minimumLocation(javax.swing.JSplitPane pane, int total) {
            java.awt.Component left = pane.getLeftComponent();
            int minimum = 0;
            if (left != null) {
                Dimension size = left.getMinimumSize();
                minimum = pane.getOrientation() == javax.swing.JSplitPane.HORIZONTAL_SPLIT ? size.width : size.height;
            }
            return Math.max(0, Math.min(minimum, total));
        }

        private int maximumLocation(javax.swing.JSplitPane pane, int total) {
            java.awt.Component right = pane.getRightComponent();
            int minimum = 0;
            if (right != null) {
                Dimension size = right.getMinimumSize();
                minimum = pane.getOrientation() == javax.swing.JSplitPane.HORIZONTAL_SPLIT ? size.width : size.height;
            }
            int min = minimumLocation(pane, total);
            return Math.max(min, total - Math.max(0, minimum));
        }

        private void schedulePersist() {
            if (persist == null) {
                return;
            }
            cancelTimer();
            persistTimer = new javax.swing.Timer(250, e -> {
                javax.swing.JSplitPane target = paneRef.get();
                if (target == null) {
                    return;
                }
                persist.accept(fraction);
            });
            persistTimer.setRepeats(false);
            persistTimer.start();
        }

        private void cancelTimer() {
            if (persistTimer != null) {
                persistTimer.stop();
                persistTimer = null;
            }
        }

        private void flushPersist() {
            cancelTimer();
            if (persist != null) {
                persist.accept(fraction);
            }
        }
    }

    private static int extent(javax.swing.JSplitPane pane) {
        return pane.getOrientation() == javax.swing.JSplitPane.HORIZONTAL_SPLIT
                ? pane.getWidth() : pane.getHeight();
    }

    private static double currentFraction(javax.swing.JSplitPane pane) {
        int extent = extent(pane);
        int total = extent - pane.getDividerSize();
        if (extent <= 0 || total <= 0) {
            return Double.NaN;
        }
        return pane.getDividerLocation() / (double) total;
    }

    /**
     * Applies a fractional divider position with min-size clamping, persists it across
     * window resizes/hide-show/zoom, and never overrides an active user drag.
     */
    public static void setDividerFraction(javax.swing.JSplitPane splitPane, double fraction) {
        setDividerFraction(splitPane, fraction, null);
    }

    /**
     * Applies a fractional divider and registers a debounced persistence callback invoked
     * after drags settle (not on every continuous layout event).
     */
    public static void setDividerFraction(javax.swing.JSplitPane splitPane, double fraction,
                                          Consumer<Double> onPersist) {
        if (splitPane == null) {
            return;
        }
        DividerState state;
        synchronized (DIVIDERS) {
            state = DIVIDERS.get(splitPane);
            if (state == null) {
                state = new DividerState(splitPane, fraction, onPersist);
                DIVIDERS.put(splitPane, state);
            } else {
                state.fraction = DividerState.clampFraction(fraction);
                state.lastFraction = state.fraction;
                state.persist = onPersist;
            }
        }
        int extent = extent(splitPane);
        if (extent > 0) {
            state.applied = true;
            state.lastExtent = extent;
            state.applyFraction(splitPane, state.fraction);
        } else {
            state.applied = false;
        }
    }

    /** Returns the current on-screen fraction when laid out, otherwise the stored fraction. */
    public static double dividerFraction(javax.swing.JSplitPane splitPane) {
        if (splitPane == null) {
            return 0.0;
        }
        DividerState state;
        synchronized (DIVIDERS) {
            state = DIVIDERS.get(splitPane);
        }
        double actual = currentFraction(splitPane);
        if (Double.isFinite(actual)) {
            return Math.max(0.0, Math.min(1.0, actual));
        }
        return state == null ? 0.0 : state.fraction;
    }

    /** Immediately flushes any pending debounced divider persistence callback. */
    public static void flushDividerPersistence(javax.swing.JSplitPane splitPane) {
        if (splitPane == null) {
            return;
        }
        DividerState state;
        synchronized (DIVIDERS) {
            state = DIVIDERS.get(splitPane);
        }
        if (state != null) {
            state.flushPersist();
        }
    }

    /**
     * Re-applies every registered logical dimension at the current scale. Call only on the EDT,
     * after FlatLaf has updated fonts and UI defaults.
     */
    public static void refreshAll() {
        List<Map.Entry<JComponent, Size>> preferred;
        List<Map.Entry<JComponent, Size>> minimum;
        List<Map.Entry<JComponent, Size>> maximum;
        List<Map.Entry<JTable, Integer>> rows;
        List<Map.Entry<JTable, FontRowHeight>> fontRows;
        List<Map.Entry<JComponent, FontSpec>> fonts;
        List<Map.Entry<TableColumn, Integer>> columnWidths;
        List<Map.Entry<AbstractButton, EdgeInsets>> margins;
        List<WeakReference<ScaledInsets>> constraintsInsets;
        List<Map.Entry<Window, WindowSize>> windows;
        List<Map.Entry<Window, Size>> windowMinimums;
        List<Map.Entry<JFrame, FrameConstraints>> frames;
        List<Map.Entry<Window, FitConstraints>> fits;
        List<javax.swing.JSplitPane> dividers;
        List<Window> autoPackWindows;
        synchronized (PREFERRED) {
            preferred = new ArrayList<>(PREFERRED.entrySet());
        }
        synchronized (MINIMUM) {
            minimum = new ArrayList<>(MINIMUM.entrySet());
        }
        synchronized (MAXIMUM) {
            maximum = new ArrayList<>(MAXIMUM.entrySet());
        }
        synchronized (ROW_HEIGHTS) {
            rows = new ArrayList<>(ROW_HEIGHTS.entrySet());
        }
        synchronized (FONT_ROW_HEIGHTS) {
            fontRows = new ArrayList<>(FONT_ROW_HEIGHTS.entrySet());
        }
        synchronized (FONTS) {
            fonts = new ArrayList<>(FONTS.entrySet());
        }
        synchronized (COLUMN_WIDTHS) {
            columnWidths = new ArrayList<>(COLUMN_WIDTHS.entrySet());
        }
        synchronized (MARGINS) {
            margins = new ArrayList<>(MARGINS.entrySet());
        }
        synchronized (CONSTRAINTS_INSETS) {
            constraintsInsets = new ArrayList<>(CONSTRAINTS_INSETS);
        }
        synchronized (WINDOW_SIZES) {
            windows = new ArrayList<>(WINDOW_SIZES.entrySet());
        }
        synchronized (AUTO_PACK_WINDOWS) {
            autoPackWindows = new ArrayList<>(AUTO_PACK_WINDOWS.keySet());
        }
        synchronized (WINDOW_MINIMUMS) {
            windowMinimums = new ArrayList<>(WINDOW_MINIMUMS.entrySet());
        }
        synchronized (FRAME_CONSTRAINTS) {
            frames = new ArrayList<>(FRAME_CONSTRAINTS.entrySet());
        }
        synchronized (FIT_WINDOWS) {
            fits = new ArrayList<>(FIT_WINDOWS.entrySet());
        }
        synchronized (DIVIDERS) {
            dividers = new ArrayList<>(DIVIDERS.keySet());
        }

        for (Map.Entry<JComponent, Size> entry : preferred) {
            if (entry.getKey() != null) {
                entry.getKey().setPreferredSize(entry.getValue().scale());
            }
        }
        for (Map.Entry<JComponent, Size> entry : minimum) {
            if (entry.getKey() != null) {
                entry.getKey().setMinimumSize(entry.getValue().scale());
            }
        }
        for (Map.Entry<JComponent, Size> entry : maximum) {
            if (entry.getKey() != null) {
                entry.getKey().setMaximumSize(entry.getValue().scale());
            }
        }
        for (Map.Entry<JTable, Integer> entry : rows) {
            if (entry.getKey() != null) {
                entry.getKey().setRowHeight(px(entry.getValue()));
            }
        }
        for (Map.Entry<JTable, FontRowHeight> entry : fontRows) {
            if (entry.getKey() != null) {
                applyFontRowHeight(entry.getKey(), entry.getValue());
            }
        }
        for (Map.Entry<JComponent, FontSpec> entry : fonts) {
            if (entry.getKey() != null) {
                entry.getKey().setFont(entry.getValue().font());
            }
        }
        for (Map.Entry<TableColumn, Integer> entry : columnWidths) {
            if (entry.getKey() != null) {
                entry.getKey().setPreferredWidth(px(entry.getValue()));
                entry.getKey().setWidth(px(entry.getValue()));
            }
        }
        for (Map.Entry<AbstractButton, EdgeInsets> entry : margins) {
            if (entry.getKey() != null) {
                entry.getKey().setMargin(entry.getValue().insets());
            }
        }
        for (WeakReference<ScaledInsets> reference : constraintsInsets) {
            ScaledInsets insets = reference.get();
            if (insets != null) {
                insets.update();
            }
        }
        for (Map.Entry<Window, Size> entry : windowMinimums) {
            if (entry.getKey() != null) {
                entry.getKey().setMinimumSize(entry.getValue().scale());
            }
        }
        for (Map.Entry<JFrame, FrameConstraints> entry : frames) {
            JFrame frame = entry.getKey();
            if (frame == null) {
                continue;
            }
            FrameConstraints constraints = entry.getValue();
            Dimension minimumSize = cappedMinimum(frame, dimension(constraints.minWidth(), constraints.minHeight()));
            frame.setMinimumSize(minimumSize);
            frame.setPreferredSize(dimension(constraints.prefWidth(), constraints.prefHeight()));
            if (frame.isDisplayable()) {
                int width = Math.max(frame.getWidth(), minimumSize.width);
                int height = Math.max(frame.getHeight(), minimumSize.height);
                if (width != frame.getWidth() || height != frame.getHeight()) {
                    frame.setSize(width, height);
                    clampToScreen(frame);
                }
            }
        }
        for (Map.Entry<Window, FitConstraints> entry : fits) {
            Window window = entry.getKey();
            if (window != null) {
                applyFit(window, entry.getValue(), false);
            }
        }
        for (javax.swing.JSplitPane splitPane : dividers) {
            if (splitPane == null) {
                continue;
            }
            DividerState state;
            synchronized (DIVIDERS) {
                state = DIVIDERS.get(splitPane);
            }
            if (state != null && extent(splitPane) > 0) {
                state.applied = true;
                state.lastExtent = extent(splitPane);
                state.applyFraction(splitPane, state.fraction);
            }
        }
        for (Map.Entry<Window, WindowSize> entry : windows) {
            Window window = entry.getKey();
            if (window == null) {
                continue;
            }
            WindowSize size = entry.getValue();
            Rectangle oldBounds = window.getBounds();
            boolean visible = window.isDisplayable();
            Point center = null;
            if (visible && oldBounds.width > 0 && oldBounds.height > 0) {
                center = new Point(oldBounds.x + oldBounds.width / 2, oldBounds.y + oldBounds.height / 2);
            }
            if (size.preferred()) {
                window.setPreferredSize(size.scale());
                if (visible) {
                    window.pack();
                }
            } else {
                window.setSize(size.scale());
            }
            if (visible && center != null) {
                if (size.preferred()) {
                    window.setLocation(center.x - window.getWidth() / 2, center.y - window.getHeight() / 2);
                }
                clampToScreen(window);
            }
        }
        for (Window window : autoPackWindows) {
            if (window != null && window.isDisplayable()) {
                Rectangle oldBounds = window.getBounds();
                Point center = oldBounds.width > 0 && oldBounds.height > 0
                        ? new Point(oldBounds.x + oldBounds.width / 2, oldBounds.y + oldBounds.height / 2)
                        : null;
                window.pack();
                if (center != null) {
                    window.setLocation(center.x - window.getWidth() / 2, center.y - window.getHeight() / 2);
                }
                clampToScreen(window);
            }
        }
    }

    private static Dimension cappedMinimum(Window window, Dimension minimum) {
        if (GraphicsEnvironment.isHeadless()) {
            return minimum;
        }
        Rectangle screen = usableBounds(window);
        return new Dimension(Math.min(minimum.width, screen.width), Math.min(minimum.height, screen.height));
    }

    /** Keeps a resized window on its screen and below the usable screen bounds. */
    public static void clampToScreen(Window window) {
        if (GraphicsEnvironment.isHeadless()) {
            return;
        }
        Rectangle screen = usableBounds(window);
        int width = Math.min(window.getWidth(), screen.width);
        int height = Math.min(window.getHeight(), screen.height);
        int x = Math.max(screen.x, Math.min(window.getX(), screen.x + screen.width - width));
        int y = Math.max(screen.y, Math.min(window.getY(), screen.y + screen.height - height));
        if (width != window.getWidth() || height != window.getHeight() || x != window.getX() || y != window.getY()) {
            window.setBounds(x, y, width, height);
        }
    }

    private static Rectangle usableBounds(Window window) {
        if (GraphicsEnvironment.isHeadless()) {
            return new Rectangle(0, 0, 1920, 1080);
        }
        try {
            GraphicsConfiguration configuration = targetConfiguration(window);
            if (configuration != null) {
                Rectangle bounds = configuration.getBounds();
                Insets insets = Toolkit.getDefaultToolkit().getScreenInsets(configuration);
                return new Rectangle(bounds.x + insets.left, bounds.y + insets.top,
                        bounds.width - insets.left - insets.right,
                        bounds.height - insets.top - insets.bottom);
            }
        } catch (RuntimeException ignored) {
            // Fall through to the primary screen's usable bounds.
        }
        return GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
    }

    private static GraphicsConfiguration targetConfiguration(Window window) {
        if (window == null) {
            return null;
        }
        try {
            if (window instanceof Dialog dialog && !window.isShowing() && dialog.getOwner() != null) {
                GraphicsConfiguration ownerConfig = dialog.getOwner().getGraphicsConfiguration();
                if (ownerConfig != null) {
                    return ownerConfig;
                }
            }
            return window.getGraphicsConfiguration();
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
