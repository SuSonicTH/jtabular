package net.weichware.jtable.grid;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.EditCoordinator;
import net.weichware.jtable.model.EditService;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.model.TypeConverter;
import net.weichware.jtable.storage.Workspace;
import net.weichware.jtable.ui.RequiredValuesDialog;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.JTableHeader;
import javax.swing.table.TableColumn;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * One table tab: virtual grid, vector header sorting/filtering, inline async editing,
 * add/delete rows, toolbar actions and status/properties reporting.
 */
public final class TableTab {

    private final AppContext context;
    private final Workspace workspace;
    private final TableRef ref;
    private TableSource source;
    private TableMeta meta;
    private DisplayFormats formats;

    private final JPanel panel = new JPanel(new BorderLayout());
    private final VirtualTableModel model;
    private final JTable table;
    private final EditCoordinator editCoordinator;
    private final HeaderRenderer headerRenderer;
    private final JButton addButton = new JButton("Add Row");
    private final JButton deleteButton = new JButton("Delete Rows");
    private final JButton clearFiltersButton = new JButton("Clear Filters");
    private final JButton clearSortButton = new JButton("Clear Sort");
    private final JLabel infoLabel = new JLabel(" ");

    private FilterSet filters = FilterSet.empty();
    private SortState sortState = SortState.empty();
    private int pendingOperations;
    private int restoreScrollRow = -1;
    private boolean scrollToTopOnRefresh;
    private long insertBaselineCount = -1;
    private boolean insertRefreshPending;
    private ContextClick lastContextClick;
    private boolean disposed;

    private record ContextClick(int row, int viewColumn) {
    }

    public TableTab(AppContext context, TableSource source, DisplayFormats formats) {
        this.context = context;
        this.workspace = context.workspace();
        this.source = source;
        this.ref = source.ref();
        this.meta = source.meta();
        this.formats = formats == null ? DisplayFormats.defaults() : formats;

        this.model = new VirtualTableModel(
                new VirtualTableModel.WorkspaceHolder(workspace, meta, SwingUtilities::invokeLater),
                new ModelListener(), () -> !context.isLifecycleBusy() && !disposed);
        this.table = new JTable(model);
        this.table.putClientProperty("jtabular.formats", this.formats);
        this.table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        this.table.setFillsViewportHeight(true);
        this.table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        this.table.setRowSelectionAllowed(true);
        this.table.setCellSelectionEnabled(false);
        this.table.setRowHeight(Math.max(22, table.getFontMetrics(table.getFont()).getHeight() + 8));
        this.table.setDefaultRenderer(Object.class, new GridCellRenderer());

        GridCellEditor editor = new GridCellEditor(message -> JOptionPane.showMessageDialog(table, message,
                "Invalid value", JOptionPane.WARNING_MESSAGE));
        for (int i = 0; i < table.getColumnModel().getColumnCount(); i++) {
            TableColumn column = table.getColumnModel().getColumn(i);
            column.setPreferredWidth(140);
            column.setWidth(140);
            column.setCellEditor(editor);
        }

        this.headerRenderer = new HeaderRenderer(new HeaderRenderer.StateProvider() {
            @Override
            public SortDirection sortDirection(int modelColumn) {
                if (modelColumn < 0 || modelColumn >= meta.columns().size()) {
                    return null;
                }
                return sortState.directionOf(meta.columns().get(modelColumn).name());
            }

            @Override
            public int sortPriority(int modelColumn) {
                if (modelColumn < 0 || modelColumn >= meta.columns().size()) {
                    return 0;
                }
                return sortState.priorityOf(meta.columns().get(modelColumn).name());
            }

            @Override
            public boolean isFilterActive(int modelColumn) {
                if (modelColumn < 0 || modelColumn >= meta.columns().size()) {
                    return false;
                }
                return filters.filter(meta.columns().get(modelColumn).name()).isActive();
            }
        });
        JTableHeader header = table.getTableHeader();
        header.setDefaultRenderer(headerRenderer);
        header.setReorderingAllowed(true);
        header.setResizingAllowed(true);
        header.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                handleHeaderClick(e);
            }
        });

        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                maybeShowPopup(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                maybeShowPopup(e);
            }
        });
        table.getSelectionModel().addListSelectionListener(e -> updateToolbar());

        installKeyBindings(editor);
        model.setCellCommitter(this::commitCellEdit);

        this.editCoordinator = new EditCoordinator(workspace, meta, new CoordinatorListener(),
                SwingUtilities::invokeLater, () -> filters);

        JPanel toolbar = new JPanel(new BorderLayout());
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        left.add(addButton);
        left.add(deleteButton);
        left.add(clearFiltersButton);
        left.add(clearSortButton);
        left.add(infoLabel);
        toolbar.add(left, BorderLayout.WEST);
        addButton.addActionListener(e -> addRow());
        deleteButton.addActionListener(e -> deleteSelectedRows());
        clearFiltersButton.addActionListener(e -> clearFilters());
        clearSortButton.addActionListener(e -> clearSort());

        panel.add(toolbar, BorderLayout.NORTH);
        panel.add(new JScrollPane(table), BorderLayout.CENTER);

        updateToolbar();
        model.controller().refresh(filters, sortState.keys());
    }

    private void installKeyBindings(GridCellEditor editor) {
        javax.swing.InputMap input = table.getInputMap(JComponent.WHEN_FOCUSED);
        javax.swing.ActionMap actions = table.getActionMap();
        input.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "jtabStartEdit");
        actions.put("jtabStartEdit", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                startEditingSelectedCell();
            }
        });
        input.put(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), "jtabDeleteRows");
        actions.put("jtabDeleteRows", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                deleteSelectedRows();
            }
        });
        input.put(KeyStroke.getKeyStroke(KeyEvent.VK_INSERT, 0), "jtabAddRow");
        actions.put("jtabAddRow", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                addRow();
            }
        });
        int menuMask;
        try {
            menuMask = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
        } catch (RuntimeException e) {
            menuMask = java.awt.event.InputEvent.CTRL_DOWN_MASK;
        }
        input.put(KeyStroke.getKeyStroke(KeyEvent.VK_0, menuMask), "jtabSetNull");
        actions.put("jtabSetNull", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                setSelectedCellNull();
            }
        });
    }

    public JPanel component() {
        return panel;
    }

    public TableRef ref() {
        return ref;
    }

    public TableMeta meta() {
        return meta;
    }

    public JTable table() {
        return table;
    }

    public VirtualTableModel model() {
        return model;
    }

    public DisplayFormats formats() {
        return formats;
    }

    public FilterSet filters() {
        return filters;
    }

    public SortState sortState() {
        return sortState;
    }

    public JButton addButton() {
        return addButton;
    }

    public JButton deleteButton() {
        return deleteButton;
    }

    public JButton clearFiltersButton() {
        return clearFiltersButton;
    }

    public JButton clearSortButton() {
        return clearSortButton;
    }

    public int pendingOperations() {
        return pendingOperations;
    }

    /** Synchronous pending-write count including edits whose EDT callbacks have not run yet. */
    public int coordinatorPendingCount() {
        return editCoordinator.pendingCount();
    }

    /** True while any edit write/callback, pending cell or active cell editor is unresolved. */
    public boolean hasPendingEdits() {
        return editCoordinator.pendingCount() > 0 || pendingOperations > 0
                || model.pendingCount() > 0 || table.isEditing();
    }

    public boolean canAddRow() {
        return !disposed && !context.isLifecycleBusy() && pendingOperations == 0 && model.controller().isReady();
    }

    public boolean canDeleteRows() {
        return canAddRow() && table.getSelectedRowCount() > 0;
    }

    /** Current property-panel description for the selected cell/column. */
    public String selectedColumnInfo() {
        int viewCol = table.getSelectedColumn();
        if (viewCol < 0) {
            viewCol = table.getColumnCount() > 0 ? 0 : -1;
        }
        if (viewCol < 0) {
            return "No columns";
        }
        int modelCol = table.convertColumnIndexToModel(viewCol);
        if (modelCol < 0 || modelCol >= meta.columns().size()) {
            return "No selection";
        }
        ColumnMeta column = meta.columns().get(modelCol);
        StringBuilder sb = new StringBuilder("<html><b>").append(escapeHtml(ref.displayName())).append("</b><br>");
        sb.append("Column: ").append(escapeHtml(column.name())).append("<br>");
        sb.append("Type: ").append(escapeHtml(column.displayType())).append("<br>");
        sb.append("Nullable: ").append(column.nullable() ? "yes" : "no");
        if (column.primaryKey()) {
            sb.append("<br>Primary key position: ").append(column.pkPosition());
        }
        if (column.identity()) {
            sb.append("<br>Identity column");
        }
        if (column.generated()) {
            sb.append("<br>Generated column");
        }
        sb.append("<br>Editable: ").append(column.isEditable() ? "yes" : "no (read-only)");
        sb.append("<br>Size: ").append(column.size()).append(", digits: ").append(column.decimalDigits());
        sb.append("</html>");
        return sb.toString();
    }

    private static String escapeHtml(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private void handleHeaderClick(MouseEvent e) {
        if (!SwingUtilities.isLeftMouseButton(e) || e.getClickCount() != 1 || e.isConsumed()) {
            return;
        }
        JTableHeader header = table.getTableHeader();
        if (header.getResizingColumn() != null) {
            return;
        }
        int viewColumn = header.columnAtPoint(e.getPoint());
        if (viewColumn < 0) {
            return;
        }
        int modelColumn = table.convertColumnIndexToModel(viewColumn);
        if (modelColumn < 0 || modelColumn >= meta.columns().size()) {
            return;
        }
        Rectangle rect = header.getHeaderRect(viewColumn);
        int xWithin = e.getX() - rect.x;
        String columnName = meta.columns().get(modelColumn).name();
        if (HeaderRenderer.isFilterHit(rect.width, xWithin)) {
            if (blockedByLifecycleOrPending()) {
                return;
            }
            FilterPopup.show(panel, workspace, meta, columnName, filters, formats,
                    filter -> applyColumnFilter(columnName, filter));
            return;
        }
        if (blockedByLifecycleOrPending()) {
            return;
        }
        sortState = sortState.click(columnName, e.isShiftDown());
        header.repaint();
        refreshForUserChange(true);
    }

    private boolean blockedByLifecycleOrPending() {
        if (context.isLifecycleBusy()) {
            return true;
        }
        if (pendingOperations > 0 || model.pendingCount() > 0) {
            context.status("Wait for pending edits to finish before sorting or filtering");
            return true;
        }
        return false;
    }

    private void applyColumnFilter(String columnName, ColumnFilter filter) {
        if (filter == null || !filter.isActive()) {
            filters = filters.without(columnName);
        } else {
            filters = filters.with(columnName, filter);
        }
        table.getTableHeader().repaint();
        refreshForUserChange(true);
    }

    private void clearFilters() {
        if (filters.isEmpty() || blockedByLifecycleOrPending()) {
            return;
        }
        filters = FilterSet.empty();
        table.getTableHeader().repaint();
        refreshForUserChange(true);
    }

    private void clearSort() {
        if (sortState.isEmpty() || blockedByLifecycleOrPending()) {
            return;
        }
        sortState = SortState.empty();
        table.getTableHeader().repaint();
        refreshForUserChange(true);
    }

    private void refreshForUserChange(boolean scrollTop) {
        scrollToTopOnRefresh = scrollTop;
        if (scrollTop) {
            restoreScrollRow = 0;
        } else {
            captureScrollRow();
        }
        model.controller().refresh(filters, sortState.keys());
        updateToolbar();
        context.actionsChanged();
    }

    private void captureScrollRow() {
        if (table.getRowCount() == 0) {
            restoreScrollRow = -1;
            return;
        }
        Rectangle visible = table.getVisibleRect();
        if (visible == null) {
            restoreScrollRow = -1;
            return;
        }
        int row = table.rowAtPoint(new Point(visible.x, visible.y));
        restoreScrollRow = Math.max(0, row);
    }

    private void startEditingSelectedCell() {
        if (context.isLifecycleBusy() || table.isEditing()) {
            return;
        }
        int row = table.getSelectedRow();
        int viewColumn = table.getSelectedColumn();
        if (row < 0 || viewColumn < 0) {
            if (table.getRowCount() > 0 && table.getColumnCount() > 0) {
                row = 0;
                viewColumn = 0;
            } else {
                return;
            }
        }
        int modelColumn = table.convertColumnIndexToModel(viewColumn);
        if (model.isCellEditable(row, modelColumn)) {
            if (table.editCellAt(row, viewColumn)) {
                Component editor = table.getEditorComponent();
                if (editor != null) {
                    editor.requestFocusInWindow();
                }
            }
        }
    }

    private void commitCellEdit(RowIdentity identity, String columnName, Object value) {
        if (disposed) {
            return;
        }
        ColumnMeta column = meta.column(columnName);
        if (column == null) {
            return;
        }
        if (!column.isEditable()) {
            context.status("Column \"" + columnName + "\" is read-only");
            return;
        }
        if (context.isLifecycleBusy()) {
            context.status("Project is busy; edit was not applied");
            model.controller().refresh(filters, sortState.keys());
            return;
        }
        editCoordinator.submitUpdate(identity, column, value);
    }

    private void setSelectedCellNull() {
        if (context.isLifecycleBusy() || pendingOperations > 0) {
            return;
        }
        int row = table.getSelectedRow();
        int viewColumn = table.getSelectedColumn();
        if (row < 0 || viewColumn < 0) {
            return;
        }
        int modelColumn = table.convertColumnIndexToModel(viewColumn);
        if (modelColumn < 0 || modelColumn >= meta.columns().size()) {
            return;
        }
        ColumnMeta column = meta.columns().get(modelColumn);
        if (!column.isEditable()) {
            context.status("Column \"" + column.name() + "\" is read-only; cannot set NULL");
            return;
        }
        RowIdentity identity = model.identityAt(row);
        if (identity == null) {
            context.status("Row is still loading; try again");
            return;
        }
        editCoordinator.submitUpdate(identity, column, null);
    }

    private void addRow() {
        if (blockedByLifecycleOrPending()) {
            return;
        }
        if (!model.controller().isReady()) {
            context.status("Table is still loading");
            return;
        }
        List<ColumnMeta> required = EditService.requiredColumns(meta);
        Map<String, Object> values = Map.of();
        if (!required.isEmpty()) {
            Optional<Map<String, Object>> entered = RequiredValuesDialog.show(context.window(), required, formats);
            if (entered.isEmpty()) {
                return;
            }
            values = entered.get();
        }
        insertBaselineCount = model.controller().serverRowCount();
        insertRefreshPending = false;
        editCoordinator.submitInsert(values);
    }

    private void deleteSelectedRows() {
        if (blockedByLifecycleOrPending()) {
            return;
        }
        int[] selected = table.getSelectedRows();
        if (selected.length == 0) {
            context.status("Select one or more rows to delete");
            return;
        }
        List<RowIdentity> identities = new ArrayList<>();
        int unresolved = 0;
        for (int viewRow : selected) {
            RowIdentity identity = model.identityAt(viewRow);
            if (identity != null) {
                identities.add(identity);
            } else {
                unresolved++;
            }
        }
        if (unresolved > 0) {
            // Never silently delete only the loaded subset of a selection.
            context.status(unresolved == selected.length
                    ? "Selected rows are not loaded yet; scroll to load them before deleting"
                    : "Wait until all " + unresolved + " unloaded selected row(s) are loaded before deleting");
            return;
        }
        editCoordinator.submitDelete(identities);
    }

    private void maybeShowPopup(MouseEvent e) {
        if (!e.isPopupTrigger()) {
            return;
        }
        int row = table.rowAtPoint(e.getPoint());
        int viewCol = table.columnAtPoint(e.getPoint());
        if (row >= 0 && viewCol >= 0) {
            if (!table.isRowSelected(row)) {
                table.changeSelection(row, viewCol, false, false);
            }
            lastContextClick = new ContextClick(row, viewCol);
        } else {
            lastContextClick = null;
        }
        JPopupMenu menu = new JPopupMenu();
        JMenuItem setNull = new JMenuItem("Set NULL");
        setNull.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_0, menuShortcutMask()));
        setNull.setEnabled(canSetNullForContext());
        setNull.addActionListener(e2 -> {
            if (lastContextClick != null) {
                table.changeSelection(lastContextClick.row, lastContextClick.viewColumn, false, false);
                setSelectedCellNull();
            }
        });
        menu.add(setNull);
        menu.addSeparator();
        JMenuItem add = new JMenuItem("Add Row");
        add.setEnabled(canAddRow());
        add.addActionListener(e2 -> addRow());
        menu.add(add);
        JMenuItem delete = new JMenuItem("Delete Rows");
        delete.setEnabled(canDeleteRows());
        delete.addActionListener(e2 -> deleteSelectedRows());
        menu.add(delete);
        menu.addSeparator();
        JMenuItem clearFilter = new JMenuItem("Clear Filters");
        clearFilter.setEnabled(!filters.isEmpty());
        clearFilter.addActionListener(e2 -> clearFilters());
        menu.add(clearFilter);
        JMenuItem clearSortItem = new JMenuItem("Clear Sort");
        clearSortItem.setEnabled(!sortState.isEmpty());
        clearSortItem.addActionListener(e2 -> clearSort());
        menu.add(clearSortItem);
        menu.show(table, e.getX(), e.getY());
    }

    private boolean canSetNullForContext() {
        if (lastContextClick == null || context.isLifecycleBusy()) {
            return false;
        }
        int modelCol = table.convertColumnIndexToModel(lastContextClick.viewColumn);
        if (modelCol < 0 || modelCol >= meta.columns().size()) {
            return false;
        }
        return meta.columns().get(modelCol).isEditable();
    }

    private static int menuShortcutMask() {
        try {
            return Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
        } catch (RuntimeException e) {
            return java.awt.event.InputEvent.CTRL_DOWN_MASK;
        }
    }

    private void updateToolbar() {
        if (disposed) {
            return;
        }
        boolean blocked = context.isLifecycleBusy() || pendingOperations > 0;
        addButton.setEnabled(!blocked);
        deleteButton.setEnabled(!blocked && table.getSelectedRowCount() > 0);
        clearFiltersButton.setEnabled(!blocked && !filters.isEmpty());
        clearSortButton.setEnabled(!blocked && !sortState.isEmpty());
        StringBuilder info = new StringBuilder();
        if (!filters.isEmpty()) {
            info.append("Filters: ").append(filters.activeCount());
        }
        if (!sortState.isEmpty()) {
            if (info.length() > 0) {
                info.append("  ");
            }
            info.append("Sort: ").append(sortState.keys().size());
        }
        if (pendingOperations > 0) {
            if (info.length() > 0) {
                info.append("  ");
            }
            info.append("Pending…");
        }
        infoLabel.setText(info.length() == 0 ? " " : info.toString());
        context.actionsChanged();
    }

    private final class GridCellRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                       boolean hasFocus, int row, int viewColumn) {
            int modelColumn = table.convertColumnIndexToModel(viewColumn);
            ColumnMeta column = modelColumn >= 0 && modelColumn < meta.columns().size()
                    ? meta.columns().get(modelColumn) : null;
            Object actual = column == null ? value : model.getValueAt(row, modelColumn);
            boolean pending = column != null && model.isPending(row, modelColumn);
            String text = TypeConverter.formatForDisplay(actual, column, formats);
            if (pending) {
                text = text + " …";
            }
            setText(text);
            setOpaque(true);
            setHorizontalAlignment(alignmentFor(column));
            setFont(table.getFont().deriveFont(pending ? Font.ITALIC : Font.PLAIN));
            Color bg = isSelected ? table.getSelectionBackground() : table.getBackground();
            Color fg = isSelected ? table.getSelectionForeground() : table.getForeground();
            if (pending) {
                bg = mix(bg, UIManager.getColor("Component.accentColor") != null
                        ? UIManager.getColor("Component.accentColor") : new Color(42, 120, 200));
            }
            setBackground(bg);
            setForeground(fg);
            setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 4));
            setToolTipText(pending ? "Pending update" : (column == null ? null
                    : column.name() + " — " + column.displayType() + (column.nullable() ? ", nullable" : ", NOT NULL")));
            return this;
        }

        private int alignmentFor(ColumnMeta column) {
            if (column == null) {
                return JLabel.LEFT;
            }
            DataCategory category = column.category();
            if (category.isNumeric()) {
                return JLabel.RIGHT;
            }
            if (category == DataCategory.BOOLEAN) {
                return JLabel.CENTER;
            }
            return JLabel.LEFT;
        }

        private Color mix(Color base, Color accent) {
            if (base == null || accent == null) {
                return base;
            }
            double t = 0.18;
            return new Color(
                    (int) Math.round(base.getRed() * (1 - t) + accent.getRed() * t),
                    (int) Math.round(base.getGreen() * (1 - t) + accent.getGreen() * t),
                    (int) Math.round(base.getBlue() * (1 - t) + accent.getBlue() * t),
                    base.getAlpha());
        }
    }

    private final class ModelListener implements VirtualTableModel.Listener {
        @Override
        public void onRefreshStarted() {
            context.tableStateChanged(TableTab.this, true, 0, null);
        }

        @Override
        public void onRefreshComplete(int rowCount, String error) {
            if (error != null) {
                context.tableStateChanged(TableTab.this, false, rowCount, error);
                context.status(error);
                updateToolbar();
                return;
            }
            context.tableStateChanged(TableTab.this, false, rowCount, null);
            if (insertRefreshPending) {
                insertRefreshPending = false;
                boolean hiddenByFilter = !filters.isEmpty() && insertBaselineCount >= 0
                        && rowCount <= insertBaselineCount;
                context.status(hiddenByFilter ? "Row added; hidden by current filter" : "Row added");
            }
            if (restoreScrollRow >= 0 && rowCount > 0) {
                int target = Math.min(restoreScrollRow, rowCount - 1);
                restoreScrollRow = -1;
                SwingUtilities.invokeLater(() -> {
                    if (!disposed && target < table.getRowCount()) {
                        table.scrollRectToVisible(table.getCellRect(target, 0, true));
                    }
                });
            }
            scrollToTopOnRefresh = false;
            updateToolbar();
        }

        @Override
        public void onError(String message) {
            context.status(message);
        }
    }

    private final class CoordinatorListener implements EditCoordinator.Listener {
        @Override
        public void onPendingChanged(int pendingCount) {
            pendingOperations = pendingCount;
            updateToolbar();
        }

        @Override
        public void onPendingCell(RowIdentity identity, String columnName, Object pendingValue) {
            if (!disposed) {
                model.markPending(identity, columnName, pendingValue);
            }
        }

        @Override
        public void onUpdateFinished(RowIdentity identity, String columnName, Object value, boolean updated,
                                     boolean rowVisible, boolean rowMissing, String errorMessage) {
            if (disposed) {
                return;
            }
            model.clearPending(identity, columnName);
            if (errorMessage != null) {
                if (rowMissing) {
                    context.status(errorMessage);
                } else {
                    context.status(errorMessage);
                    context.showNonModalError("Edit failed", errorMessage);
                }
            } else if (updated) {
                context.status(rowVisible ? "Row updated"
                        : "Row updated; row is hidden by current filter or sort");
            }
        }

        @Override
        public void onDeleteFinished(int requested, int deleted, String errorMessage) {
            if (disposed) {
                return;
            }
            if (errorMessage != null) {
                context.status(errorMessage);
                if (!errorMessage.toLowerCase().contains("no longer exist")) {
                    context.showNonModalError("Delete failed", errorMessage);
                }
            } else if (deleted < requested) {
                context.status("Deleted " + deleted + " row(s); " + (requested - deleted)
                        + " selected row(s) no longer existed");
            } else {
                context.status("Deleted " + deleted + " row(s)");
            }
        }

        @Override
        public void onInsertFinished(String errorMessage) {
            if (disposed) {
                return;
            }
            if (errorMessage != null) {
                context.status(errorMessage);
                context.showNonModalError("Add row failed", errorMessage);
            } else {
                insertRefreshPending = true;
            }
        }

        @Override
        public void onDataChanged() {
            if (disposed) {
                return;
            }
            context.workspaceStateChanged();
            if (!scrollToTopOnRefresh) {
                captureScrollRow();
            }
            model.controller().refresh(filters, sortState.keys());
            updateToolbar();
        }
    }

    /** Called after a successful Save when the workspace was reopened and settings reloaded. */
    public void onWorkspaceSaved(DisplayFormats newFormats, TableMeta refreshedMeta) {
        if (disposed) {
            return;
        }
        this.formats = newFormats == null ? DisplayFormats.defaults() : newFormats;
        table.putClientProperty("jtabular.formats", this.formats);
        // Metadata is stable across Save for same schema; preserve filters/sorts and refresh.
        model.clearAllPending();
        model.controller().refresh(filters, sortState.keys());
        table.getTableHeader().repaint();
        updateToolbar();
    }

    /** Called when lifecycle operations begin/end so actions/editing reflect busy state. */
    public void onLifecycleStateChanged() {
        if (!disposed) {
            updateToolbar();
        }
    }

    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        model.close();
    }
}
