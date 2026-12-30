package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;

import javax.swing.UIManager;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.beans.PropertyChangeListener;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Theme-aware semantic colours derived from FlatLaf/UIManager values with readable,
 * contrast-checked fallbacks for both light and dark themes. Colours are computed from
 * the current UI defaults on every call so they stay correct when the theme switches.
 */
public final class ThemeColors {

    private static final double MIN_CONTRAST = 4.5;

    private ThemeColors() {
    }

    /** Foreground for error text, validation messages and destructive emphasis. */
    public static Color errorForeground() {
        return semantic("Actions.Red", new Color(0xB3, 0x26, 0x1E), new Color(0xFF, 0x6B, 0x6B));
    }

    /** Foreground for warning text and warning hints. */
    public static Color warningForeground() {
        return semantic("Actions.Yellow", new Color(0x8A, 0x5A, 0x00), new Color(0xE8, 0xBF, 0x5A));
    }

    /** Foreground for success/confirmation text. */
    public static Color successForeground() {
        return semantic("Actions.Green", new Color(0x1B, 0x6E, 0x20), new Color(0x6C, 0xCB, 0x5F));
    }

    /** Foreground for links, derived from the LAF link colour with contrast fallback. */
    public static Color linkForeground() {
        return semantic("Component.linkColor", new Color(0x1F, 0x5F, 0xBF), new Color(0x7A, 0xA7, 0xFF));
    }

    /** Foreground for secondary/help text. */
    public static Color mutedForeground() {
        Color key = safeKey("Label.disabledForeground", "Component.foreground");
        Color background = panelBackground();
        if (key != null) {
            Color adjusted = ensureContrast(key, background, 3.0);
            if (adjusted != null) {
                return adjusted;
            }
        }
        return ensureContrast(foreground(), background, 3.0);
    }

    /** Current panel background used for contrast checks. */
    public static Color panelBackground() {
        Color background = safeKey("Panel.background", "control", "TextArea.background");
        if (background == null) {
            background = isDarkUi() ? new Color(0x2B, 0x2D, 0x30) : new Color(0xF2, 0xF2, 0xF2);
        }
        return background;
    }

    /** Current normal text foreground. */
    public static Color foreground() {
        Color color = safeKey("Label.foreground", "Panel.foreground", "TextArea.foreground");
        if (color == null) {
            color = isDarkUi() ? new Color(0xE6, 0xE6, 0xE6) : new Color(0x1E, 0x1E, 0x1E);
        }
        return color;
    }

    /** True when the current LAF/theme appears dark. */
    public static boolean isDarkUi() {
        return luminance(panelBackground()) < 0.5;
    }

    private static Color semantic(String uiKey, Color lightFallback, Color darkFallback) {
        Color background = panelBackground();
        boolean dark = luminance(background) < 0.5;
        Color fallback = dark ? darkFallback : lightFallback;
        Color base = safeKey(uiKey);
        if (base == null) {
            base = fallback;
        }
        Color adjusted = ensureContrast(base, background, MIN_CONTRAST);
        if (adjusted != null) {
            return adjusted;
        }
        // The UI key may be too saturated for the current background; prefer the semantic fallback.
        Color fallbackAdjusted = ensureContrast(fallback, background, MIN_CONTRAST);
        return fallbackAdjusted != null ? fallbackAdjusted : fallback;
    }

    private static Color safeKey(String... keys) {
        for (String key : keys) {
            try {
                Color color = UIManager.getColor(key);
                if (color != null) {
                    return color;
                }
            } catch (RuntimeException ignored) {
                // Missing or invalid UI defaults fall through to the next key/fallback.
            }
        }
        return null;
    }

    /**
     * Returns a colour derived from {@code color} that meets at least {@code minContrast}
     * against {@code background}, or {@code null} when even black/white cannot meet it.
     */
    public static Color ensureContrast(Color color, Color background, double minContrast) {
        if (color == null || background == null) {
            return color;
        }
        if (contrastRatio(color, background) >= minContrast) {
            return color;
        }
        Color black = new Color(0, 0, 0, color.getAlpha());
        Color white = new Color(255, 255, 255, color.getAlpha());
        Color toward = contrastRatio(black, background) >= contrastRatio(white, background) ? black : white;
        if (contrastRatio(toward, background) < minContrast) {
            return null;
        }
        Color best = color;
        for (int step = 1; step <= 20; step++) {
            double amount = step / 20.0;
            Color candidate = blend(color, toward, amount);
            best = candidate;
            if (contrastRatio(candidate, background) >= minContrast) {
                return candidate;
            }
        }
        return best;
    }

    private static Color blend(Color from, Color to, double amount) {
        int r = (int) Math.round(from.getRed() + (to.getRed() - from.getRed()) * amount);
        int g = (int) Math.round(from.getGreen() + (to.getGreen() - from.getGreen()) * amount);
        int b = (int) Math.round(from.getBlue() + (to.getBlue() - from.getBlue()) * amount);
        return new Color(clamp(r), clamp(g), clamp(b), from.getAlpha());
    }

    private static int clamp(int value) {
        return Math.max(0, Math.min(255, value));
    }

    /** WCAG relative luminance of a colour. */
    public static double luminance(Color color) {
        return 0.2126 * linear(color.getRed())
                + 0.7152 * linear(color.getGreen())
                + 0.0722 * linear(color.getBlue());
    }

    private static double linear(int channel) {
        double value = channel / 255.0;
        return value <= 0.03928 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
    }

    /** WCAG contrast ratio between two opaque colours (1.0–21.0). */
    public static double contrastRatio(Color a, Color b) {
        if (a == null || b == null) {
            return 1.0;
        }
        double la = luminance(a);
        double lb = luminance(b);
        double lighter = Math.max(la, lb);
        double darker = Math.min(la, lb);
        return (lighter + 0.05) / (darker + 0.05);
    }

    /** Registers a listener invoked after look-and-feel changes and returns a cleanup hook. */
    public static Runnable onAppearanceChange(Runnable listener) {
        if (listener == null) {
            return () -> {
            };
        }
        PropertyChangeListener propertyListener = event -> {
            if ("lookAndFeel".equals(event.getPropertyName())) {
                SwingUtilities.invokeLater(listener);
            }
        };
        UIManager.addPropertyChangeListener(propertyListener);
        return () -> UIManager.removePropertyChangeListener(propertyListener);
    }

    /** Registers both theme and application zoom changes, returning a cleanup hook. */
    public static Runnable installAppearanceRefresh(AppContext context, Runnable listener) {
        Runnable zoomListener = listener;
        PropertyChangeListener propertyListener = event -> {
            if ("lookAndFeel".equals(event.getPropertyName())) {
                SwingUtilities.invokeLater(listener);
            }
        };
        context.zoom().addListener(zoomListener);
        UIManager.addPropertyChangeListener(propertyListener);
        return () -> {
            context.zoom().removeListener(zoomListener);
            UIManager.removePropertyChangeListener(propertyListener);
        };
    }
}
