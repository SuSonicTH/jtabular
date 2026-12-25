package net.weichware.jtable.grid;

import net.weichware.jtable.model.TableMeta;

import javax.swing.table.AbstractTableModel;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Virtual JTable model backed by {@link GridDataController}. Chunk loads trigger row-range
 * updates; pending cell edits live in a separate map so cache eviction cannot lose them.
 */
public final class VirtualTableModel extends AbstractTableModel {

    public interface Listener {
        void onRefreshStarted();

        void onRefreshComplete(int rowCount, String error);

        void onError(String message);
    }

    private record PendingCell(Object value) {
    }

    private final TableMeta meta;
    private final GridDataController controller;
    private final Listener listener;
    private final BooleanSupplier editingAllowed;
    private final Map<String, PendingCell> pendingCells = new HashMap<>();
    private CellCommitter cellCommitter;

    /** Receives committed editor values on the EDT so the owner can submit async writes. */
    public interface CellCommitter {
        void commit(RowIdentity identity, String columnName, Object value);
    }

    public void setCellCommitter(CellCommitter cellCommitter) {
        this.cellCommitter = cellCommitter;
    }

    @Override
    public void setValueAt(Object aValue, int rowIndex, int columnIndex) {
        if (cellCommitter == null || rowIndex < 0 || columnIndex < 0 || columnIndex >= meta.columns().size()) {
            return;
        }
        RowIdentity identity = identityAt(rowIndex);
        if (identity != null) {
            cellCommitter.commit(identity, meta.columns().get(columnIndex).name(), aValue);
        }
    }

    public VirtualTableModel(WorkspaceHolder holder, Listener listener, BooleanSupplier editingAllowed) {
        this(holder.workspace(), new TableGridBackend(holder.workspace(), holder.meta()), listener,
                editingAllowed, holder.dispatcher());
    }

    public VirtualTableModel(net.weichware.jtable.storage.Workspace workspace, GridBackend backend,
                             Listener listener, BooleanSupplier editingAllowed, Consumer<Runnable> dispatcher) {
        this.meta = backend.meta();
        this.listener = listener;
        this.editingAllowed = editingAllowed == null ? () -> true : editingAllowed;
        this.controller = new GridDataController(workspace, backend, new GridDataController.Listener() {
            @Override
            public void onRefreshStarted() {
                fireTableDataChanged();
                if (VirtualTableModel.this.listener != null) {
                    VirtualTableModel.this.listener.onRefreshStarted();
                }
            }

            @Override
            public void onRefreshComplete() {
                fireTableDataChanged();
                if (VirtualTableModel.this.listener != null) {
                    VirtualTableModel.this.listener.onRefreshComplete(
                            (int) controller.serverRowCount(), controller.error());
                }
            }

            @Override
            public void onChunkLoaded(int firstRow, int lastRow) {
                if (lastRow >= firstRow && lastRow < getRowCount()) {
                    fireTableRowsUpdated(firstRow, lastRow);
                }
            }

            @Override
            public void onError(String message) {
                if (VirtualTableModel.this.listener != null) {
                    VirtualTableModel.this.listener.onError(message);
                }
            }
        }, dispatcher);
    }

    /** Small holder so the model constructor stays readable. */
    public record WorkspaceHolder(net.weichware.jtable.storage.Workspace workspace, TableMeta meta,
                                  Consumer<Runnable> dispatcher) {
    }

    public GridDataController controller() {
        return controller;
    }

    public TableMeta meta() {
        return meta;
    }

    @Override
    public int getRowCount() {
        return (int) controller.serverRowCount();
    }

    @Override
    public int getColumnCount() {
        return meta.columns().size();
    }

    @Override
    public String getColumnName(int column) {
        return meta.columns().get(column).name();
    }

    @Override
    public Class<?> getColumnClass(int columnIndex) {
        return Object.class;
    }

    @Override
    public Object getValueAt(int rowIndex, int columnIndex) {
        Object[] row = controller.getRow(rowIndex);
        if (row == null || columnIndex >= row.length) {
            return null;
        }
        Object base = row[columnIndex];
        if (pendingCells.isEmpty()) {
            return base;
        }
        RowIdentity identity = identityOf(row);
        if (identity == null) {
            return base;
        }
        PendingCell pending = pendingCells.get(cellKey(identity, meta.columns().get(columnIndex).name()));
        return pending == null ? base : pending.value();
    }

    @Override
    public boolean isCellEditable(int rowIndex, int columnIndex) {
        if (!editingAllowed.getAsBoolean() || !controller.isReady() || controller.isLoading()) {
            return false;
        }
        if (columnIndex < 0 || columnIndex >= meta.columns().size()) {
            return false;
        }
        if (!meta.columns().get(columnIndex).isEditable()) {
            return false;
        }
        Object[] row = controller.getRow(rowIndex);
        if (row == null) {
            return false;
        }
        RowIdentity identity = identityOf(row);
        return identity == null || !pendingCells.containsKey(cellKey(identity,
                meta.columns().get(columnIndex).name()));
    }

    public boolean isPending(int rowIndex, int columnIndex) {
        if (pendingCells.isEmpty()) {
            return false;
        }
        Object[] row = controller.getRow(rowIndex);
        if (row == null) {
            return false;
        }
        RowIdentity identity = identityOf(row);
        if (identity == null) {
            return false;
        }
        return pendingCells.containsKey(cellKey(identity, meta.columns().get(columnIndex).name()));
    }

    public void markPending(RowIdentity identity, String columnName, Object optimisticValue) {
        pendingCells.put(cellKey(identity, columnName), new PendingCell(optimisticValue));
        fireAllRowsUpdated();
    }

    public void clearPending(RowIdentity identity, String columnName) {
        if (pendingCells.remove(cellKey(identity, columnName)) != null) {
            fireAllRowsUpdated();
        }
    }

    /**
     * Applies a committed edit to the cached row without reloading the grid. Used when the
     * edit cannot change row ordering or filter membership.
     */
    public boolean applyCommittedEdit(RowIdentity identity, String columnName, Object value) {
        return applyCommittedEdit(identity, columnName, value, -1);
    }

    /**
     * Applies a committed edit to the cached row and acknowledges the exact generation
     * produced by that edit when supplied.
     */
    public boolean applyCommittedEdit(RowIdentity identity, String columnName, Object value,
                                      long editGeneration) {
        int rowIndex = controller.updateCachedCell(identity, columnName, value, editGeneration);
        if (rowIndex < 0) {
            return false;
        }
        fireTableRowsUpdated(rowIndex, rowIndex);
        return true;
    }

    public void clearAllPending() {
        if (!pendingCells.isEmpty()) {
            pendingCells.clear();
            fireAllRowsUpdated();
        }
    }

    public int pendingCount() {
        return pendingCells.size();
    }

    /** True when the row's chunk is loaded in the controller cache. */
    public boolean isRowLoaded(int rowIndex) {
        try {
            return controller.isRowLoaded(rowIndex);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Returns row identity for a loaded row, or null if the row/chunk is not loaded. */
    public RowIdentity identityAt(int rowIndex) {
        if (rowIndex < 0 || rowIndex >= getRowCount()) {
            return null;
        }
        Object[] row = controller.getRow(rowIndex);
        return row == null ? null : identityOf(row);
    }

    private RowIdentity identityOf(Object[] row) {
        try {
            return RowIdentity.fromRow(meta, row);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void fireAllRowsUpdated() {
        int rows = getRowCount();
        if (rows > 0) {
            fireTableRowsUpdated(0, rows - 1);
        }
    }

    private static String cellKey(RowIdentity identity, String column) {
        return identity.stableKey() + "\u001d" + column;
    }

    public void close() {
        controller.close();
    }
}
