package net.weichware.jtable.config;

import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DisplayFormatValidator;
import net.weichware.jtable.model.TableMeta;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Ordered effective display layout for a table's columns. */
public final class ColumnDisplayLayout {

    private final TableMeta meta;
    private final List<ColumnDisplay> displays;
    private final Map<String, ColumnDisplay> byName;

    public ColumnDisplayLayout(TableMeta meta, List<ColumnDisplay> displays) {
        this.meta = meta;
        List<ColumnDisplay> ordered = new ArrayList<>(displays == null ? List.of() : displays);
        List<String> metaOrder = new ArrayList<>();
        for (ColumnMeta column : meta.columns()) {
            metaOrder.add(column.name());
        }
        ordered.sort((a, b) -> {
            int byOrder = Integer.compare(a.order(), b.order());
            if (byOrder != 0) {
                return byOrder;
            }
            return Integer.compare(metaOrder.indexOf(a.columnName()), metaOrder.indexOf(b.columnName()));
        });
        this.displays = List.copyOf(ordered);
        Map<String, ColumnDisplay> map = new LinkedHashMap<>();
        for (ColumnDisplay display : displays == null ? List.<ColumnDisplay>of() : displays) {
            map.put(display.columnName(), display);
        }
        this.byName = java.util.Collections.unmodifiableMap(map);
    }

    /** Builds default display settings for a result/meta without stored overrides. */
    public static ColumnDisplayLayout defaults(TableMeta meta) {
        return defaults(meta, DisplayFormats.defaults());
    }

    /** Builds defaults using the file-snapshot default width/alignment from formats. */
    public static ColumnDisplayLayout defaults(TableMeta meta, DisplayFormats formats) {
        DisplayFormats effective = formats == null ? DisplayFormats.defaults() : formats;
        int defaultWidth = ColumnDisplay.DEFAULT_WIDTH;
        String widthText = effective.get(DisplayDefaults.KEY_DEFAULT_WIDTH);
        if (widthText != null && !widthText.isBlank()) {
            try {
                int parsed = Integer.parseInt(widthText.trim());
                if (parsed >= ColumnDisplay.MIN_WIDTH && parsed <= ColumnDisplay.MAX_WIDTH) {
                    defaultWidth = parsed;
                }
            } catch (NumberFormatException ignored) {
                // keep built-in default
            }
        }
        ColumnDisplay.Alignment defaultAlignment = ColumnDisplay.Alignment.parse(
                effective.get(DisplayDefaults.KEY_DEFAULT_ALIGNMENT));
        List<ColumnDisplay> list = new ArrayList<>();
        List<ColumnMeta> columns = meta.columns();
        for (int i = 0; i < columns.size(); i++) {
            ColumnMeta column = columns.get(i);
            list.add(new ColumnDisplay(column.name(), column.name(), true, i,
                    defaultWidth, defaultAlignment, ""));
        }
        return new ColumnDisplayLayout(meta, list);
    }

    public TableMeta meta() {
        return meta;
    }

    /** All columns sorted by effective order (including hidden columns). */
    public List<ColumnDisplay> displays() {
        return displays;
    }

    /** Visible columns in effective order. */
    public List<ColumnDisplay> visibleDisplays() {
        return displays.stream().filter(ColumnDisplay::visible).toList();
    }

    public ColumnDisplay display(String columnName) {
        ColumnDisplay display = byName.get(columnName);
        if (display != null) {
            return display;
        }
        int index = meta.columnIndex(columnName);
        if (index < 0) {
            throw new IllegalArgumentException("Unknown column \"" + columnName + "\"");
        }
        ColumnMeta column = meta.columns().get(index);
        return new ColumnDisplay(column.name(), column.name(), true, index,
                ColumnDisplay.DEFAULT_WIDTH, ColumnDisplay.Alignment.DEFAULT, "");
    }

    /** Returns base formats with this column's format override applied. */
    public DisplayFormats formatsFor(ColumnMeta column, DisplayFormats base) {
        if (column == null) {
            return base == null ? DisplayFormats.defaults() : base;
        }
        ColumnDisplay display = byName.get(column.name());
        String override = display == null ? "" : display.formatOverride();
        return DisplayFormatValidator.applyOverride(base, column, override);
    }

    public int orderOf(String columnName) {
        for (int i = 0; i < displays.size(); i++) {
            if (displays.get(i).columnName().equals(columnName)) {
                return i;
            }
        }
        return -1;
    }
}
