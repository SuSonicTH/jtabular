package net.weichware.jtable.ui;

import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.table.JTableHeader;
import javax.swing.table.TableColumn;

/**
 * Shared table defaults: font-based zoom-aware row heights, header defaults, selection
 * behavior and terminate-edit-on-focus-lost.
 */
public final class TableSupport {

    private TableSupport() {
    }

    /** Applies standard single-selection table defaults. */
    public static void configure(JTable table) {
        configure(table, true);
    }

    /** Applies standard table defaults; {@code singleSelection} chooses single vs interval. */
    public static void configure(JTable table, boolean singleSelection) {
        if (table == null) {
            return;
        }
        table.setSelectionMode(singleSelection
                ? ListSelectionModel.SINGLE_SELECTION : ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        table.setRowSelectionAllowed(true);
        table.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
        UiSizing.setFontBasedRowHeight(table, 20, 10);
        configureHeader(table.getTableHeader());
    }

    /** Applies consistent header defaults (non-reordering, scaled height). */
    public static void configureHeader(JTableHeader header) {
        if (header == null) {
            return;
        }
        header.setReorderingAllowed(false);
        header.setDefaultRenderer(header.getDefaultRenderer());
    }

    /** Sets a column's preferred width through UiSizing so it scales with zoom. */
    public static void setColumnWidth(JTable table, int modelOrViewIndex, int logicalWidth) {
        if (table == null || table.getColumnCount() == 0) {
            return;
        }
        TableColumn column = table.getColumnModel().getColumn(modelOrViewIndex);
        UiSizing.setColumnPreferredWidth(column, logicalWidth);
    }

    /** Applies scaled column widths to every column in order. */
    public static void setColumnWidths(JTable table, int... logicalWidths) {
        if (table == null || logicalWidths == null) {
            return;
        }
        int count = Math.min(logicalWidths.length, table.getColumnCount());
        for (int i = 0; i < count; i++) {
            setColumnWidth(table, i, logicalWidths[i]);
        }
    }
}
