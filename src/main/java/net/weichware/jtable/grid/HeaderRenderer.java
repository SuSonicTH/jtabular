package net.weichware.jtable.grid;

import net.weichware.jtable.ui.ThemeColors;
import net.weichware.jtable.ui.UiSizing;

import javax.swing.JComponent;
import javax.swing.JTable;
import javax.swing.UIManager;
import javax.swing.table.TableCellRenderer;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;

/**
 * Flat vector-painted table header renderer: label, vector sort arrow + priority number,
 * and a funnel filter glyph in the rightmost hit zone (accent color when active).
 */
public final class HeaderRenderer extends JComponent implements TableCellRenderer {

    public static final int FILTER_ZONE_WIDTH = 22;
    static final int PADDING = 6;
    static final int ARROW_AREA = 20;
    static final int PRIORITY_AREA = 12;

    public interface StateProvider {
        SortDirection sortDirection(int modelColumn);

        int sortPriority(int modelColumn);

        boolean isFilterActive(int modelColumn);

        default String headerTooltip(int modelColumn) {
            return null;
        }
    }

    private String label = "";
    private SortDirection sortDirection;
    private int sortPriority;
    private boolean filterActive;
    private boolean selected;
    private StateProvider provider;

    public HeaderRenderer(StateProvider provider) {
        this.provider = provider;
        setOpaque(true);
    }

    public void setProvider(StateProvider provider) {
        this.provider = provider;
    }

    @Override
    public Dimension getPreferredSize() {
        FontMetrics fm = getFontMetrics(getFont());
        Dimension preferred = UiSizing.dimension(80, 26);
        preferred.height = Math.max(preferred.height, fm.getHeight() + UiSizing.px(8));
        return preferred;
    }

    @Override
    public java.awt.Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                            boolean hasFocus, int row, int column) {
        label = value == null ? "" : value.toString();
        selected = isSelected;
        int modelColumn = table == null ? column : table.convertColumnIndexToModel(column);
        String tooltip = null;
        if (provider != null && modelColumn >= 0) {
            sortDirection = provider.sortDirection(modelColumn);
            sortPriority = provider.sortPriority(modelColumn);
            filterActive = provider.isFilterActive(modelColumn);
            tooltip = provider.headerTooltip(modelColumn);
        } else {
            sortDirection = null;
            sortPriority = 0;
            filterActive = false;
        }
        setToolTipText(tooltip);
        setFont(table == null ? getFont() : table.getTableHeader().getFont());
        return this;
    }

    /** Sets renderer state directly for headless rendering tests. */
    public void setState(String label, SortDirection sortDirection, int sortPriority, boolean filterActive) {
        this.label = label == null ? "" : label;
        this.sortDirection = sortDirection;
        this.sortPriority = sortPriority;
        this.filterActive = filterActive;
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            Color fallbackBg = ThemeColors.panelBackground();
            Color bg = selected
                    ? color("TableHeader.selectionBackground", "Table.selectionBackground", fallbackBg)
                    : color("TableHeader.background", null, fallbackBg);
            g2.setColor(bg);
            g2.fillRect(0, 0, getWidth(), getHeight());

            Color fg = color("TableHeader.foreground", null, ThemeColors.foreground());
            Color contrastFg = ThemeColors.ensureContrast(fg, bg, 4.5);
            if (contrastFg != null) {
                fg = contrastFg;
            }
            Color muted = color("Component.borderColor", null, ThemeColors.mutedForeground());
            Color accent = color("Component.accentColor", "TableHeader.selectionForeground",
                    ThemeColors.linkForeground());

            int right = getWidth();
            int filterLeft = right - UiSizing.px(FILTER_ZONE_WIDTH);
            g2.setColor(muted);
            g2.drawLine(right - 1, 0, right - 1, getHeight() - 1);
            g2.drawLine(0, getHeight() - 1, right, getHeight() - 1);

            int textRight = filterLeft - UiSizing.px(PADDING);
            if (sortDirection != null) {
                textRight -= UiSizing.px(ARROW_AREA) + (sortPriority > 0 ? UiSizing.px(PRIORITY_AREA) : 0);
            }
            int textLeft = UiSizing.px(PADDING);
            int available = Math.max(0, textRight - textLeft);
            FontMetrics fm = g2.getFontMetrics(getFont());
            String shown = elide(label, fm, available);
            g2.setColor(fg);
            g2.setFont(getFont());
            int baseline = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
            g2.drawString(shown, textLeft, baseline);

            if (sortDirection != null) {
                float s = UiSizing.px(1f);
                int arrowX = filterLeft - UiSizing.px(ARROW_AREA)
                        - (sortPriority > 0 ? UiSizing.px(PRIORITY_AREA) : 0) + UiSizing.px(4);
                int cx = arrowX + UiSizing.px(6);
                int cy = getHeight() / 2;
                g2.setColor(accent);
                Polygon triangle = new Polygon();
                if (sortDirection == SortDirection.ASC) {
                    triangle.addPoint(cx, cy - Math.round(5 * s));
                    triangle.addPoint(cx - Math.round(5 * s), cy + Math.round(4 * s));
                    triangle.addPoint(cx + Math.round(5 * s), cy + Math.round(4 * s));
                } else {
                    triangle.addPoint(cx, cy + Math.round(5 * s));
                    triangle.addPoint(cx - Math.round(5 * s), cy - Math.round(4 * s));
                    triangle.addPoint(cx + Math.round(5 * s), cy - Math.round(4 * s));
                }
                g2.fillPolygon(triangle);
                if (sortPriority > 0) {
                    String number = Integer.toString(sortPriority);
                    Font small = getFont().deriveFont(Math.max(UiSizing.px(9f),
                            getFont().getSize2D() - UiSizing.px(3f)));
                    g2.setFont(small);
                    FontMetrics sfm = g2.getFontMetrics(small);
                    int nx = arrowX + UiSizing.px(12);
                    g2.drawString(number, nx, cy + sfm.getAscent() / 2 - UiSizing.px(1));
                }
            }

            paintFunnel(g2, filterLeft, getWidth(), getHeight(), filterActive ? accent : muted, filterActive);
        } finally {
            g2.dispose();
        }
    }

    private static void paintFunnel(Graphics2D g2, int left, int right, int height, Color color, boolean filled) {
        int w = right - left;
        int cx = left + w / 2;
        int cy = height / 2;
        double s = UiSizing.px(1f);
        Path2D funnel = new Path2D.Double();
        funnel.moveTo(cx - 6 * s, cy - 6 * s);
        funnel.lineTo(cx + 6 * s, cy - 6 * s);
        funnel.lineTo(cx + 1.5 * s, cy);
        funnel.lineTo(cx + 1.5 * s, cy + 6 * s);
        funnel.lineTo(cx - 1.5 * s, cy + 4 * s);
        funnel.lineTo(cx - 1.5 * s, cy);
        funnel.closePath();
        g2.setColor(color);
        if (filled) {
            g2.fill(funnel);
        } else {
            g2.setStroke(new java.awt.BasicStroke(UiSizing.px(1.4f)));
            g2.draw(funnel);
        }
    }

    private static Color color(String key, String fallbackKey, Color fallback) {
        Color c = UIManager.getColor(key);
        if (c == null && fallbackKey != null) {
            c = UIManager.getColor(fallbackKey);
        }
        return c == null ? fallback : c;
    }

    static String elide(String text, FontMetrics fm, int width) {
        if (text == null) {
            return "";
        }
        if (fm.stringWidth(text) <= width) {
            return text;
        }
        if (width <= fm.charWidth('…')) {
            return "";
        }
        int lo = 0;
        int hi = text.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (fm.stringWidth(text.substring(0, mid) + "…") <= width) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return text.substring(0, lo) + "…";
    }

    /** Vector funnel hit zone is always the rightmost 22 px of a header column. */
    public static boolean isFilterHit(int columnWidth, int xWithinColumn) {
        return xWithinColumn >= Math.max(0, columnWidth - UiSizing.px(FILTER_ZONE_WIDTH));
    }
}
