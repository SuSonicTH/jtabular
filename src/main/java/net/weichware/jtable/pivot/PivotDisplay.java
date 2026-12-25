package net.weichware.jtable.pivot;

import net.weichware.jtable.config.ColumnDisplay;
import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.DisplayFormatValidator;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared construction of visible pivot display columns from a pivot result, its saved
 * column display layout and effective formats. Used by live pivot tabs and headless
 * workbook export resolution.
 */
public final class PivotDisplay {

    private PivotDisplay() {
    }

    public static List<PivotTab.DisplayColumn> columns(PivotResult result, ColumnDisplayLayout displayLayout,
                                                       DisplayFormats formats) {
        if (result == null || result.columns().isEmpty()) {
            return List.of();
        }
        DisplayFormats effectiveFormats = formats == null ? DisplayFormats.defaults() : formats;
        Map<String, ColumnDisplay> byKey = new LinkedHashMap<>();
        if (displayLayout != null) {
            for (ColumnDisplay display : displayLayout.displays()) {
                byKey.put(display.columnName(), display);
            }
        }
        List<ColumnDisplay> ordered = new ArrayList<>();
        Map<String, Integer> originalIndex = new LinkedHashMap<>();
        for (int i = 0; i < result.columns().size(); i++) {
            PivotResult.Column column = result.columns().get(i);
            originalIndex.put(column.key(), i);
            ColumnDisplay display = byKey.get(column.key());
            if (display == null) {
                display = new ColumnDisplay(column.key(), column.title(), true, i,
                        column.kind() == PivotResult.ColumnKind.ROW_LABEL ? 160 : 130,
                        ColumnDisplay.Alignment.DEFAULT, "");
            }
            ordered.add(display);
        }
        ordered.sort((a, b) -> {
            int cmp = Integer.compare(Math.max(0, a.order()), Math.max(0, b.order()));
            if (cmp != 0) {
                return cmp;
            }
            return Integer.compare(originalIndex.getOrDefault(a.columnName(), 0),
                    originalIndex.getOrDefault(b.columnName(), 0));
        });
        List<PivotTab.DisplayColumn> built = new ArrayList<>();
        for (ColumnDisplay display : ordered) {
            if (!display.visible()) {
                continue;
            }
            Integer idx = originalIndex.get(display.columnName());
            if (idx == null) {
                continue;
            }
            PivotResult.Column column = result.columns().get(idx);
            String defaultLabel = column.title();
            String label = display.label();
            if (label == null || label.isBlank() || label.equals(column.key())) {
                label = defaultLabel;
            }
            boolean overridden = !label.equals(defaultLabel);
            String numberFormat = column.numberFormat();
            if (display.formatOverride() != null && !display.formatOverride().isBlank()) {
                numberFormat = display.formatOverride();
            }
            DisplayFormats cellFormats = effectiveFormats;
            if (column.kind() == PivotResult.ColumnKind.MEASURE && !numberFormat.isBlank()) {
                cellFormats = DisplayFormatValidator.applyOverride(effectiveFormats, column.meta(),
                        numberFormat);
            }
            built.add(new PivotTab.DisplayColumn(idx, column, column.key(), label, overridden,
                    overridden ? List.of(label) : column.headerLabels(), numberFormat,
                    display.effectiveAlignment(column.meta()), display.width(), display.order(),
                    cellFormats));
        }
        // Add collapse/expand indicators to the first displayed column of each column group.
        List<PivotTab.DisplayColumn> withIndicators = new ArrayList<>(built);
        for (PivotResult.ColumnGroup group : result.columnGroups()) {
            int firstPos = -1;
            for (int pos = 0; pos < withIndicators.size(); pos++) {
                PivotTab.DisplayColumn dc = withIndicators.get(pos);
                if (dc.originalIndex() >= group.startColumn() && dc.originalIndex() <= group.endColumn()) {
                    firstPos = pos;
                    break;
                }
            }
            if (firstPos < 0) {
                continue;
            }
            PivotTab.DisplayColumn dc = withIndicators.get(firstPos);
            int level = group.depth() - 1;
            if (!dc.labelOverridden() && level >= 0 && level < dc.headerLabels().size()) {
                List<String> headers = new ArrayList<>(dc.headerLabels());
                String current = headers.get(level);
                String prefix = group.collapsed() ? "[+] " : "[-] ";
                headers.set(level, prefix + current);
                withIndicators.set(firstPos, new PivotTab.DisplayColumn(dc.originalIndex(), dc.column(),
                        dc.key(), dc.label(), dc.labelOverridden(), headers, dc.numberFormat(),
                        dc.alignment(), dc.width(), dc.order(), dc.cellFormats()));
            }
        }
        return List.copyOf(withIndicators);
    }
}
