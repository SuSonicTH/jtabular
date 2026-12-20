package net.weichware.jtable.m0;

import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLightLaf;
import org.junit.jupiter.api.Test;

import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.JTableHeader;
import javax.swing.table.TableCellRenderer;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Polygon;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** M0 checklist item 12: custom header renderer prototype (sort/priority/filter) at 100%/200%. */
class HeaderPrototypeTest {

    static final int FILTER_ZONE_WIDTH = 22;
    static final int SORT_GLYPH_WIDTH = 14;

    enum Zone { SORT, FILTER }

    record HeaderState(String label, boolean ascending, int priority, boolean filterActive) {
    }

    static Zone zoneAt(int x, int width) {
        return x >= width - FILTER_ZONE_WIDTH ? Zone.FILTER : Zone.SORT;
    }

    static int sortZoneWidth(int priority) {
        if (priority <= 0) {
            return 0;
        }
        return priority >= 10 ? 24 : SORT_GLYPH_WIDTH;
    }

    static final class HeaderRenderer extends JComponent implements TableCellRenderer {
        private static final long serialVersionUID = 1L;
        private HeaderState state = new HeaderState("", true, 0, false);

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                       boolean hasFocus, int row, int column) {
            state = value instanceof HeaderState s ? s : new HeaderState(String.valueOf(value), false, 0, false);
            return this;
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(140, 26);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                        RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                int w = getWidth();
                int h = getHeight();
                Color bg = UIManager.getColor("TableHeader.background");
                Color fg = UIManager.getColor("TableHeader.foreground");
                Color border = UIManager.getColor("Component.borderColor");
                Color accent = UIManager.getColor("Component.accentColor");
                if (bg != null) {
                    g2.setColor(bg);
                    g2.fillRect(0, 0, w, h);
                }
                if (border != null) {
                    g2.setColor(border);
                    g2.drawLine(w - 1, 0, w - 1, h);
                    g2.drawLine(0, h - 1, w, h - 1);
                }
                if (fg == null) {
                    fg = Color.BLACK;
                }
                g2.setFont(getFont().deriveFont(Font.BOLD));
                FontMetrics fm = g2.getFontMetrics();
                int textX = 6;
                int sortZone = sortZoneWidth(state.priority());
                int textMax = w - textX - FILTER_ZONE_WIDTH - sortZone - 6;
                String text = state.label();
                String drawn = elide(text, fm, Math.max(0, textMax));
                int baseline = (h - fm.getHeight()) / 2 + fm.getAscent();
                g2.setColor(fg);
                g2.drawString(drawn, textX, baseline);

                // Sort indicator: vector triangle in the sort zone; draw priority when > 1.
                if (state.priority() > 0) {
                    int sx = w - FILTER_ZONE_WIDTH - sortZone;
                    int cy = h / 2;
                    g2.setColor(fg);
                    Polygon triangle = state.ascending()
                            ? new Polygon(new int[]{sx + 2, sx + 10, sx + 6}, new int[]{cy + 4, cy + 4, cy - 4}, 3)
                            : new Polygon(new int[]{sx + 2, sx + 10, sx + 6}, new int[]{cy - 4, cy - 4, cy + 4}, 3);
                    g2.fillPolygon(triangle);
                    if (state.priority() > 1) {
                        g2.setFont(getFont().deriveFont(Font.BOLD, 9f));
                        g2.drawString(Integer.toString(state.priority()), sx + 11, cy + 3);
                    }
                }

                // Filter icon: always visible in the filter hit zone, accent when active.
                int fx = w - FILTER_ZONE_WIDTH + 5;
                int fy = h / 2 - 5;
                g2.setColor(state.filterActive() ? accent : fg);
                g2.setStroke(new BasicStroke(state.filterActive() ? 2f : 1.2f));
                Polygon funnel = new Polygon(
                        new int[]{fx, fx + 12, fx + 8, fx + 8, fx + 4, fx + 4},
                        new int[]{fy, fy, fy + 5, fy + 10, fy + 10, fy + 5}, 6);
                g2.drawPolygon(funnel);
            } finally {
                g2.dispose();
            }
        }

        private static String elide(String text, FontMetrics fm, int maxWidth) {
            if (fm.stringWidth(text) <= maxWidth) {
                return text;
            }
            String ellipsis = "…";
            int end = text.length();
            while (end > 0 && fm.stringWidth(text.substring(0, end) + ellipsis) > maxWidth) {
                end--;
            }
            return text.substring(0, end) + ellipsis;
        }
    }

    private static JTable buildTable() {
        DefaultTableModel model = new DefaultTableModel(new Object[][]{{1}, {2}}, new String[]{"a", "b", "c"});
        JTable table = new JTable(model);
        JTableHeader header = table.getTableHeader();
        HeaderRenderer renderer = new HeaderRenderer();
        header.setDefaultRenderer(renderer);
        header.setReorderingAllowed(true);
        header.setResizingAllowed(true);
        for (int i = 0; i < 3; i++) {
            table.getColumnModel().getColumn(i).setHeaderValue(switch (i) {
                case 0 -> new HeaderState("Long column header that will be elided", true, 1, false);
                case 1 -> new HeaderState("name", false, 2, true);
                default -> new HeaderState("amount", false, 0, false);
            });
            table.getColumnModel().getColumn(i).setPreferredWidth(160);
        }
        table.setSize(480, 120);
        table.doLayout();
        header.setSize(480, 26);
        header.doLayout();
        return table;
    }

    private static BufferedImage paintHeader(JTableHeader header, int scale) {
        int w = header.getWidth();
        int h = header.getHeight();
        BufferedImage image = new BufferedImage(w * scale, h * scale, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = image.createGraphics();
        g2.scale(scale, scale);
        header.paint(g2);
        g2.dispose();
        return image;
    }

    private static void writePng(BufferedImage image, String name) throws Exception {
        Path dir = Path.of("target", "m0-reports");
        Files.createDirectories(dir);
        javax.imageio.ImageIO.write(image, "png", dir.resolve(name).toFile());
    }

    @Test
    void rendersHeaderInLightAndDarkAt100And200Percent() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            // Rendering components off-screen must be allowed in headless tests.
        });
        FlatLightLaf.setup();
        JTable lightTable = buildTable();
        for (int i = 0; i < 3; i++) {
            assertThat(lightTable.getTableHeader().getHeaderRect(i).width).isEqualTo(160);
        }
        BufferedImage light100 = paintHeader(lightTable.getTableHeader(), 1);
        BufferedImage light200 = paintHeader(lightTable.getTableHeader(), 2);
        assertThat(light100.getWidth()).isEqualTo(480);
        assertThat(light200.getWidth()).isEqualTo(960);
        assertThat(light200.getHeight()).isEqualTo(52);
        writePng(light100, "header-light-100.png");
        writePng(light200, "header-light-200.png");

        FlatDarkLaf.setup();
        JTable darkTable = buildTable();
        BufferedImage dark100 = paintHeader(darkTable.getTableHeader(), 1);
        BufferedImage dark200 = paintHeader(darkTable.getTableHeader(), 2);
        writePng(dark100, "header-dark-100.png");
        writePng(dark200, "header-dark-200.png");

        // Images are non-empty and differ between light/dark and density scales.
        assertThat(countNonTransparentPixels(light100)).isGreaterThan(1000);
        assertThat(countNonTransparentPixels(dark100)).isGreaterThan(1000);
        assertThat(hashPixels(light100)).isNotEqualTo(hashPixels(dark100));
        assertThat(light200.getWidth()).isEqualTo(light100.getWidth() * 2);

        FlatLightLaf.setup();
        M0Reports.write("header-prototype.txt", """
                header prototypes rendered: light/dark x 100%/200%
                files: header-light-100.png, header-light-200.png, header-dark-100.png, header-dark-200.png
                dimensions: 480x26 at 100%, 960x52 at 200%
                sort indicator: vector triangle + priority number; filter: vector funnel (accent when active)
                """);
    }

    @Test
    void hitTestingSeparatesSortAndFilterZonesAndHandlesColumnReorder() throws Exception {
        assertThat(zoneAt(10, 160)).isEqualTo(Zone.SORT);
        assertThat(zoneAt(160 - FILTER_ZONE_WIDTH - 1, 160)).isEqualTo(Zone.SORT);
        assertThat(zoneAt(160 - FILTER_ZONE_WIDTH, 160)).isEqualTo(Zone.FILTER);
        assertThat(zoneAt(159, 160)).isEqualTo(Zone.FILTER);
        assertThat(sortZoneWidth(0)).isZero();
        assertThat(sortZoneWidth(9)).isEqualTo(SORT_GLYPH_WIDTH);
        assertThat(sortZoneWidth(10)).isEqualTo(24);
        assertThat(sortZoneWidth(99)).isEqualTo(24);

        FlatLightLaf.setup();
        JTable table = buildTable();
        JTableHeader header = table.getTableHeader();
        // Determine x center of each view column from header bounds (laid out on EDT normally).
        int x0 = header.getHeaderRect(0).x + 10;
        int viewCol = header.columnAtPoint(new Point(x0, 5));
        assertThat(viewCol).isEqualTo(0);
        assertThat(table.convertColumnIndexToModel(viewCol)).isEqualTo(0);

        // Reorder view columns and verify convertColumnIndexToModel maps the clicked header to the model.
        table.moveColumn(0, 2);
        header.setSize(480, 26);
        header.doLayout();
        int movedViewCol = header.columnAtPoint(new Point(x0, 5));
        int modelCol = table.convertColumnIndexToModel(movedViewCol);
        assertThat(movedViewCol).isEqualTo(0); // leftmost visual column
        assertThat(modelCol).isNotEqualTo(0);   // now maps to a different model column
        assertThat(modelCol).isEqualTo(1);
    }

    private static int countNonTransparentPixels(BufferedImage image) {
        int count = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if ((image.getRGB(x, y) >>> 24) != 0) {
                    count++;
                }
            }
        }
        return count;
    }

    private static long hashPixels(BufferedImage image) {
        long hash = 1125899906842597L;
        for (int y = 0; y < image.getHeight(); y += 3) {
            for (int x = 0; x < image.getWidth(); x += 3) {
                hash = 31 * hash + image.getRGB(x, y);
            }
        }
        return hash;
    }
}
