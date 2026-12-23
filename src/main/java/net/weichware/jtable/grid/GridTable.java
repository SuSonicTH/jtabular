package net.weichware.jtable.grid;

import javax.swing.JTable;
import java.awt.event.MouseEvent;
import java.util.EventObject;

/**
 * Grid table that starts inline editing only on a double-click. Keyboard/programmatic
 * starts (Enter, F2, {@link #editCellAt(int, int)}) remain available.
 */
final class GridTable extends JTable {

    private int requestedColumn = -1;

    GridTable(javax.swing.table.TableModel model) {
        super(model);
    }

    @Override
    public void changeSelection(int rowIndex, int columnIndex, boolean toggle, boolean extend) {
        requestedColumn = columnIndex;
        super.changeSelection(rowIndex, columnIndex, toggle, extend);
    }

    /** Last view column targeted by selection/navigation, used as the active cell cursor. */
    int activeColumn() {
        return requestedColumn;
    }

    @Override
    public boolean editCellAt(int row, int column, EventObject event) {
        if (event instanceof MouseEvent mouse && mouse.getClickCount() < 2) {
            return false;
        }
        return super.editCellAt(row, column, event);
    }
}
