package net.weichware.jtable.grid;

import net.weichware.jtable.config.ColumnDisplay;
import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.TableMeta;
import com.formdev.flatlaf.util.UIScale;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.ui.UiSizing;
import org.junit.jupiter.api.Test;

import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.sql.Types;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ColumnWidthOptimizerTest {

    @Test
    void sampleRangesCoverAllWhenSmallAndFirstMiddleLastWhenLarge() {
        assertThat(ColumnWidthOptimizer.sampleRanges(0, 1000)).isEmpty();
        assertThat(ColumnWidthOptimizer.sampleRanges(2500, 1000))
                .containsExactly(new ColumnWidthOptimizer.RowRange(0, 2500));
        assertThat(ColumnWidthOptimizer.sampleRanges(10000, 1000)).containsExactly(
                new ColumnWidthOptimizer.RowRange(0, 1000),
                new ColumnWidthOptimizer.RowRange(4500, 1000),
                new ColumnWidthOptimizer.RowRange(9000, 1000));
    }

    @Test
    void widthsFitFormattedContentAndHeadersWithClamping() {
        ColumnMeta id = new ColumnMeta("ID", Types.INTEGER, "INTEGER", 0, 0, false, 0,
                null, true, 1, false, false, DataCategory.INTEGER);
        ColumnMeta name = new ColumnMeta("NAME", Types.VARCHAR, "CHARACTER VARYING", 30, 0, true, 1,
                null, false, 0, false, false, DataCategory.TEXT);
        TableMeta meta = new TableMeta(new TableRef("PUBLIC", "T"), List.of(id, name));
        ColumnDisplayLayout layout = ColumnDisplayLayout.defaults(meta);
        Object[][] rows = {
                {1L, "short"},
                {2L, "x".repeat(80)},
                {null, null}
        };

        Font font = new Font(Font.DIALOG, Font.PLAIN, 12);
        BufferedImage image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setFont(font);
            FontMetrics metrics = graphics.getFontMetrics(font);
            int[] unsorted = ColumnWidthOptimizer.optimalLogicalWidths(meta, layout, DisplayFormats.defaults(),
                    SortState.empty(), rows, metrics, metrics);
            assertThat(unsorted[1]).isGreaterThan(metrics.stringWidth("x".repeat(80)));
            assertThat(unsorted[0]).isLessThan(unsorted[1]);
            assertThat(unsorted[0]).isGreaterThanOrEqualTo(ColumnDisplay.MIN_WIDTH);

            SortState sorted = new SortState(List.of(new SortKey("ID", SortDirection.ASC)));
            int sortedIdWidth = ColumnWidthOptimizer.optimalLogicalWidths(meta, layout, DisplayFormats.defaults(),
                    sorted, rows, metrics, metrics)[0];
            assertThat(sortedIdWidth).isGreaterThan(unsorted[0]);

            Object[][] huge = {{1L, "h".repeat(5000)}};
            int clamped = ColumnWidthOptimizer.optimalLogicalWidths(meta, layout, DisplayFormats.defaults(),
                    SortState.empty(), huge, metrics, metrics)[1];
            assertThat(clamped).isEqualTo(ColumnDisplay.MAX_WIDTH);
        } finally {
            graphics.dispose();
        }
    }

    @Test
    void roundedZoomWidthsStillFitTextAndBorders() {
        ColumnMeta text = new ColumnMeta("V", Types.VARCHAR, "CHARACTER VARYING", 100, 0, true, 0,
                null, false, 0, false, false, DataCategory.TEXT);
        TableMeta meta = new TableMeta(new TableRef("PUBLIC", "T"), List.of(text));
        ColumnDisplayLayout layout = ColumnDisplayLayout.defaults(meta);
        String[] samples = {"2,054,965,453", "01-Nov-2026 00:59:20", "222880213007797"};
        Font font = new Font("Noto Sans", Font.PLAIN, 14);
        try {
            UIScale.setZoomFactor(0.9f);
            BufferedImage image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
            Graphics2D graphics = image.createGraphics();
            try {
                graphics.setFont(font);
                FontMetrics metrics = graphics.getFontMetrics(font);
                for (String sample : samples) {
                    Object[][] rows = {{sample}};
                    int logicalWidth = ColumnWidthOptimizer.optimalLogicalWidths(meta, layout,
                            DisplayFormats.defaults(), SortState.empty(), rows, metrics, metrics)[0];
                    int viewWidth = UiSizing.px(logicalWidth);
                    int requiredView = metrics.stringWidth(sample)
                            + UiSizing.px(4) + UiSizing.px(4);
                    assertThat(viewWidth).as("view width for %s", sample)
                            .isGreaterThanOrEqualTo(requiredView);
                }
            } finally {
                graphics.dispose();
            }
        } finally {
            UIScale.setZoomFactor(1f);
        }
    }
}
