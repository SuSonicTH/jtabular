package net.weichware.jtable.grid;

import net.weichware.jtable.config.ColumnDisplay;
import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TypeConverter;
import net.weichware.jtable.ui.UiSizing;

import java.awt.FontMetrics;
import java.util.List;

/**
 * Computes content-based column widths from the sampled rows of the current grid view.
 * Cell text is measured using the same display formatting and fonts as the grid renderers,
 * while header widths include the filter and sort glyph zones.
 */
public final class ColumnWidthOptimizer {

    /** Logical padding on each side of cell text (matches the renderer's 4 px border). */
    private static final int CELL_SIDE_PADDING = 4;
    /** Small logical safety margin so rounded zoom widths never ellipsize the final glyph. */
    private static final int CELL_SLACK = 2;

    public record RowRange(int offset, int limit) {
        public RowRange {
            if (offset < 0 || limit < 0) {
                throw new IllegalArgumentException("Row range must be non-negative");
            }
        }
    }

    private ColumnWidthOptimizer() {
    }

    /**
     * Returns the ranges sampled for width fitting: all rows when the grid is small, otherwise
     * the first, centered middle and last {@code perRange} rows.
     */
    public static List<RowRange> sampleRanges(int rowCount, int perRange) {
        if (rowCount <= 0 || perRange <= 0) {
            return List.of();
        }
        if (rowCount <= (long) perRange * 3L) {
            return List.of(new RowRange(0, rowCount));
        }
        int middleStart = (rowCount - perRange) / 2;
        int lastStart = rowCount - perRange;
        return List.of(new RowRange(0, perRange),
                new RowRange(middleStart, perRange),
                new RowRange(lastStart, perRange));
    }

    /**
     * Computes one logical (100% zoom) width per model column, clamped to the configured
     * column width bounds. Hidden columns are measured too so revealing them later is sized
     * from the same content.
     */
    public static int[] optimalLogicalWidths(TableMeta meta, ColumnDisplayLayout layout, DisplayFormats formats,
                                             SortState sortState, Object[][] rows,
                                             FontMetrics cellMetrics, FontMetrics headerMetrics) {
        List<ColumnMeta> columns = meta.columns();
        int[] widths = new int[columns.size()];
        if (columns.isEmpty()) {
            return widths;
        }
        DisplayFormats baseFormats = formats == null ? DisplayFormats.defaults() : formats;
        SortState sorts = sortState == null ? SortState.empty() : sortState;
        int cellPaddingView = UiSizing.px(CELL_SIDE_PADDING) * 2 + UiSizing.px(CELL_SLACK);
        int headerBaseView = UiSizing.px(HeaderRenderer.PADDING) * 2
                + UiSizing.px(HeaderRenderer.FILTER_ZONE_WIDTH);
        int arrowView = UiSizing.px(HeaderRenderer.ARROW_AREA);
        int priorityView = UiSizing.px(HeaderRenderer.PRIORITY_AREA);

        for (int c = 0; c < columns.size(); c++) {
            ColumnMeta column = columns.get(c);
            ColumnDisplay display = layout.display(column.name());
            DisplayFormats columnFormats = layout.formatsFor(column, baseFormats);

            int maxCellText = 0;
            for (Object[] row : rows) {
                Object value = row != null && c < row.length ? row[c] : null;
                String text = TypeConverter.formatForDisplay(value, column, columnFormats);
                if (text != null && !text.isEmpty()) {
                    maxCellText = Math.max(maxCellText, cellMetrics.stringWidth(text));
                }
            }
            int cellWidthView = maxCellText + cellPaddingView;

            int headerWidthView = headerMetrics.stringWidth(display.label()) + headerBaseView;
            if (sorts.directionOf(column.name()) != null) {
                headerWidthView += arrowView;
                if (sorts.priorityOf(column.name()) > 0) {
                    headerWidthView += priorityView;
                }
            }
            int needed = UiSizing.logicalPixelsCeiling(Math.max(cellWidthView, headerWidthView));
            widths[c] = Math.max(ColumnDisplay.MIN_WIDTH,
                    Math.min(ColumnDisplay.MAX_WIDTH, needed));
        }
        return widths;
    }
}
