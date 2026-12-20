package net.weichware.jtable.grid;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.config.ColumnDisplay;
import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.EditCoordinator;
import net.weichware.jtable.model.EditService;
import net.weichware.jtable.model.DisplayFormatValidator;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.model.TypeConverter;
import net.weichware.jtable.storage.FileSettings;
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
import javax.swing.Timer;
import javax.swing.UIManager;
import javax.swing.event.TableColumnModelEvent;
import javax.swing.event.TableColumnModelListener;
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
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.beans.PropertyChangeEvent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * One tab: virtual grid over an editable base table or a read-only materialized SQL
 * result, vector header sorting/filtering, inline async editing (base tables only),
 * display layout (label/visibility/order/width/alignment/format) with debounced
 * interactive persistence, add/delete rows, TSV copy and status/properties reporting.
 */
public final class TableTab {

    public static final String CLIENT_PROP_FORMATS = "jtabular.formats";
    public static final String CLIENT_PROP_LAYOUT = "jtabular.layout";
    private static final int COLUMN_PERSIST_DELAY_MS = 350;

    private final AppContext context;
    private final Workspace workspace;
    private final TableRef ref;
    private TableSource source;
    private ResultSource resultSource;
    private TableMeta meta;
    private DisplayFormats formats;
    private ColumnDisplayLayout layout;

    private final JPanel panel = new JPanel(new BorderLayout());
    private final JPanel centerArea = new JPanel(new BorderLayout());
    private final JScrollPane scrollPane;
    private final JLabel brokenLabel = new JLabel();
    private final JTable table;
    private VirtualTableModel model;
    private EditCoordinator editCoordinator;
    private GridCellEditor cellEditor;
    private TableColumnModelListener columnModelListener;
    private HeaderRenderer headerRenderer;

    private final JButton addButton = new JButton("Add Row");
    private final JButton deleteButton = new JButton("Delete Rows");
    private final JButton clearFiltersButton = new JButton("Clear Filters");
    private final JButton clearSortButton = new JButton("Clear Sort");
    private final JLabel infoLabel = new JLabel(" ");
    private final JLabel readOnlyLabel = new JLabel("Read-only");

    private FilterSet filters = FilterSet.empty();
    private SortState sortState = SortState.empty();
    private int pendingOperations;
    private int restoreScrollRow = -1;
    private boolean scrollToTopOnRefresh;
    private long insertBaselineCount = -1;
    private boolean insertRefreshPending;
    private ContextClick lastContextClick;
    private boolean disposed;
    private boolean broken;
    private String brokenMessage = "";
    private boolean updatingColumns;

    private final Timer columnPersistTimer;
    private final Map<String, Map<String, String>> pendingColumnSettings = new LinkedHashMap<>();

    private record ContextClick(int row, int viewColumn) {
    }

    public TableTab(AppContext context, TableSource source, DisplayFormats formats) {
        this(context, source, formats, null);
    }

    public TableTab(AppContext context, TableSource source, DisplayFormats formats, ColumnDisplayLayout layout) {
        this(context, source, null, formats, layout);
    }

    public TableTab(AppContext context, ResultSource resultSource, DisplayFormats formats) {
        this(context, null, resultSource, formats, null);
    }

    private TableTab(AppContext context, TableSource source, ResultSource resultSource, DisplayFormats formats,
                     ColumnDisplayLayout providedLayout) {
        this.context = context;
        this.workspace = context.workspace();
        this.source = source;
        this.resultSource = resultSource;
        this.meta = source != null ? source.meta() : resultSource.meta();
        this.ref = source != null ? source.ref() : resultSource.meta().ref();
        this.formats = formats == null ? DisplayFormats.defaults() : formats;
        this.layout = providedLayout != null ? providedLayout
                : (source != null ? workspace.loadColumnLayout(ref, meta)
                : ColumnDisplayLayout.defaults(meta, this.formats));

        this.model = createModel();
        this.table = new JTable(model);
        this.scrollPane = new JScrollPane(table);
        this.columnPersistTimer = new Timer(COLUMN_PERSIST_DELAY_MS, e -> persistPendingColumnSettings());
        this.columnPersistTimer.setRepeats(false);

        table.putClientProperty(CLIENT_PROP_FORMATS, this.formats);
        table.putClientProperty(CLIENT_PROP_LAYOUT, this.layout);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.setFillsViewportHeight(true);
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        table.setCellSelectionEnabled(true);
        table.setRowSelectionAllowed(true);
        table.setRowHeight(Math.max(22, table.getFontMetrics(table.getFont()).getHeight() + 8));
        table.setDefaultRenderer(Object.class, new GridCellRenderer());

        this.cellEditor = new GridCellEditor(message -> JOptionPane.showMessageDialog(table, message,
                "Invalid value", JOptionPane.WARNING_MESSAGE));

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

            @Override
            public String headerTooltip(int modelColumn) {
                if (modelColumn < 0 || modelColumn >= meta.columns().size()) {
                    return null;
                }
                ColumnMeta column = meta.columns().get(modelColumn);
                ColumnDisplay display = layout.display(column.name());
                String label = display.label().equals(column.name()) ? ""
                        : " (shown as \"" + display.label() + "\")";
                return column.name() + label + " — " + column.displayType();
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
        table.getColumnModel().getSelectionModel().addListSelectionListener(e -> updateToolbar());

        installColumnModelListener();
        installKeyBindings();
        if (resultSource == null) {
            this.editCoordinator = createCoordinator();
        }

        JPanel toolbar = new JPanel(new BorderLayout());
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        left.add(addButton);
        left.add(deleteButton);
        left.add(clearFiltersButton);
        left.add(clearSortButton);
        readOnlyLabel.setVisible(resultSource != null);
        left.add(readOnlyLabel);
        left.add(infoLabel);
        toolbar.add(left, BorderLayout.WEST);
        addButton.addActionListener(e -> addRow());
        deleteButton.addActionListener(e -> deleteSelectedRows());
        clearFiltersButton.addActionListener(e -> clearFilters());
        clearSortButton.addActionListener(e -> clearSort());

        centerArea.add(scrollPane, BorderLayout.CENTER);
        panel.add(toolbar, BorderLayout.NORTH);
        panel.add(centerArea, BorderLayout.CENTER);

        applyColumnLayout();
        updateColumnInteractionEnabled();
        updateToolbar();
        model.controller().refresh(filters, sortState.keys());
    }

    private VirtualTableModel createModel() {
        GridBackend backend = resultSource != null
                ? resultSource.backend()
                : new TableGridBackend(workspace, meta);
        VirtualTableModel created = new VirtualTableModel(workspace, backend, new ModelListener(),
                () -> !context.isLifecycleBusy() && !disposed && !broken && resultSource == null,
                SwingUtilities::invokeLater);
        if (resultSource == null) {
            created.setCellCommitter(this::commitCellEdit);
        }
        return created;
    }

    private EditCoordinator createCoordinator() {
        return new EditCoordinator(workspace, meta, new CoordinatorListener(),
                SwingUtilities::invokeLater, () -> filters);
    }

    private void installColumnModelListener() {
        if (columnModelListener != null) {
            table.getColumnModel().removeColumnModelListener(columnModelListener);
        }
        columnModelListener = new TableColumnModelListener() {
            @Override
            public void columnAdded(TableColumnModelEvent e) {
            }

            @Override
            public void columnRemoved(TableColumnModelEvent e) {
            }

            @Override
            public void columnMoved(TableColumnModelEvent e) {
                if (!updatingColumns && e.getFromIndex() != e.getToIndex()) {
                    onColumnMoved();
                }
            }

            @Override
            public void columnMarginChanged(javax.swing.event.ChangeEvent e) {
            }

            @Override
            public void columnSelectionChanged(javax.swing.event.ListSelectionEvent e) {
            }
        };
        table.getColumnModel().addColumnModelListener(columnModelListener);
    }

    private void installKeyBindings() {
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
        int menuMask = menuShortcutMask();
        input.put(KeyStroke.getKeyStroke(KeyEvent.VK_0, menuMask), "jtabSetNull");
        actions.put("jtabSetNull", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                setSelectedCellNull();
            }
        });
        input.put(KeyStroke.getKeyStroke(KeyEvent.VK_C, menuMask), "jtabCopyCells");
        actions.put("jtabCopyCells", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                copySelectedCells();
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

    public ColumnDisplayLayout displayLayout() {
        return layout;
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

    public boolean isResultTab() {
        return resultSource != null;
    }

    public ResultSource resultSource() {
        return resultSource;
    }

    public boolean isBroken() {
        return broken;
    }

    public boolean isDisplaySettingsEditable() {
        return resultSource == null && !broken && !disposed;
    }

    /** Column name of the current cell/column selection (or the first column). */
    public String selectedColumnName() {
        int viewCol = table.getSelectedColumn();
        if (viewCol < 0 && table.getColumnCount() > 0) {
            viewCol = 0;
        }
        if (viewCol < 0) {
            return null;
        }
        int modelCol = table.convertColumnIndexToModel(viewCol);
        if (modelCol < 0 || modelCol >= meta.columns().size()) {
            return null;
        }
        return meta.columns().get(modelCol).name();
    }

    public void markBrokenAfterSql(String message) {
        markBroken(message);
    }

    public boolean isEditableSource() {
        return resultSource == null && !broken && !disposed;
    }

    public int pendingOperations() {
        return pendingOperations;
    }

    /** Synchronous pending-write count including edits whose EDT callbacks have not run yet. */
    public int coordinatorPendingCount() {
        return editCoordinator == null ? 0 : editCoordinator.pendingCount();
    }

    /** True while any edit write/callback, pending cell or active cell editor is unresolved. */
    public boolean hasPendingEdits() {
        return coordinatorPendingCount() > 0 || pendingOperations > 0
                || model.pendingCount() > 0 || table.isEditing();
    }

    public boolean canAddRow() {
        return isEditableSource() && !context.isLifecycleBusy() && pendingOperations == 0
                && model.controller().isReady();
    }

    public boolean canDeleteRows() {
        return canAddRow() && table.getSelectedRowCount() > 0;
    }

    /** Current property-panel description for the selected cell/column. */
    public String selectedColumnInfo() {
        if (broken) {
            return "<html><b>" + escapeHtml(displayTitle()) + "</b><br>Unavailable: "
                    + escapeHtml(brokenMessage) + "</html>";
        }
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
        ColumnDisplay display = layout.display(column.name());
        StringBuilder sb = new StringBuilder("<html>");
        if (resultSource != null) {
            sb.append("<b>Result: ").append(escapeHtml(resultSource.title())).append("</b> (read-only)<br>");
        } else {
            sb.append("<b>").append(escapeHtml(ref.displayName())).append("</b><br>");
        }
        sb.append("Column: ").append(escapeHtml(display.label()));
        if (!display.label().equals(column.name())) {
            sb.append(" (source: ").append(escapeHtml(column.name())).append(")");
        }
        if (resultSource != null) {
            String original = resultSource.originalLabel(column.name());
            if (original != null && !original.equals(column.name())) {
                sb.append("<br>Original output label: ").append(escapeHtml(original));
            }
        }
        sb.append("<br>Type: ").append(escapeHtml(column.displayType()));
        sb.append("<br>Nullable: ").append(column.nullable() ? "yes" : "no");
        if (column.primaryKey()) {
            sb.append("<br>Primary key position: ").append(column.pkPosition());
        }
        if (column.identity()) {
            sb.append("<br>Identity column");
        }
        if (column.generated()) {
            sb.append("<br>Generated column");
        }
        if (resultSource != null) {
            sb.append("<br>Editable: no (read-only result)");
        } else {
            sb.append("<br>Editable: ").append(column.isEditable() ? "yes" : "no (read-only)");
        }
        sb.append("<br>Size: ").append(column.size()).append(", digits: ").append(column.decimalDigits());
        sb.append("<br>Label: ").append(escapeHtml(display.label()));
        sb.append("<br>Visible: ").append(display.visible() ? "yes" : "no");
        sb.append("<br>Order: ").append(layout.orderOf(column.name()));
        sb.append("<br>Width: ").append(display.width()).append(" px");
        ColumnDisplay.Alignment effectiveAlignment = display.effectiveAlignment(column);
        sb.append("<br>Alignment: ").append(effectiveAlignment.displayName());
        if (display.alignment() == ColumnDisplay.Alignment.DEFAULT) {
            sb.append(" (default)");
        }
        sb.append("<br>Format: ").append(display.formatOverride().isBlank()
                ? "default" : escapeHtml(display.formatOverride()));
        if (resultSource == null) {
            sb.append("<br><i>Column display settings can be edited from the button below.</i>");
        }
        sb.append("</html>");
        return sb.toString();
    }

    private String displayTitle() {
        if (resultSource != null) {
            return resultSource.title();
        }
        return ref.displayName();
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
        ColumnMeta column = meta.columns().get(modelColumn);
        String columnName = column.name();
        if (HeaderRenderer.isFilterHit(rect.width, xWithin)) {
            if (blockedByLifecycleOrPending() || broken) {
                return;
            }
            ColumnDisplay display = layout.display(columnName);
            DisplayFormats columnFormats = formatsForColumn(column);
            FilterPopup.showWithLoader(panel, workspace, meta, columnName, display.label(),
                    (col, currentFilters, search, effectiveFormats) -> {
                        if (resultSource != null) {
                            return resultSource.fetchDistinctValues(col, currentFilters, search, effectiveFormats);
                        }
                        return DistinctValuesService.fetch(workspace, meta, col, currentFilters, search,
                                effectiveFormats);
                    },
                    filters, columnFormats, filter -> applyColumnFilter(columnName, filter));
            return;
        }
        if (blockedByLifecycleOrPending() || broken) {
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
        if (broken) {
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
        if (resultSource != null) {
            context.status("This result is read-only");
            return;
        }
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
        if (disposed || resultSource != null) {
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
        if (editCoordinator != null) {
            editCoordinator.submitUpdate(identity, column, value);
        }
    }

    private void setSelectedCellNull() {
        if (resultSource != null) {
            context.status("This result is read-only; cannot set NULL");
            return;
        }
        if (context.isLifecycleBusy() || pendingOperations > 0 || editCoordinator == null) {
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
        if (resultSource != null) {
            context.status("This result is read-only");
            return;
        }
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
            Optional<Map<String, Object>> entered = RequiredValuesDialog.show(context.window(), required,
                    this::formatsForColumn);
            if (entered.isEmpty()) {
                return;
            }
            values = entered.get();
        }
        insertBaselineCount = model.controller().serverRowCount();
        insertRefreshPending = false;
        if (editCoordinator != null) {
            editCoordinator.submitInsert(values);
        }
    }

    private void deleteSelectedRows() {
        if (resultSource != null) {
            context.status("This result is read-only; rows cannot be deleted");
            return;
        }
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
        if (editCoordinator != null) {
            editCoordinator.submitDelete(identities);
        }
    }

    private boolean allRowsLoaded(int[] rows) {
        for (int row : rows) {
            if (!model.isRowLoaded(row)) {
                return false;
            }
        }
        return true;
    }

    public String selectedCellsTsv() {
        int[] selectedRows = table.getSelectedRows();
        if (selectedRows.length == 0 || broken) {
            return "";
        }
        if (!allRowsLoaded(selectedRows)) {
            throw new IllegalStateException("Selected rows are not loaded yet");
        }
        int[] selectedColumns = table.getSelectedColumns();
        if (selectedColumns.length == 0) {
            selectedColumns = new int[table.getColumnCount()];
            for (int i = 0; i < selectedColumns.length; i++) {
                selectedColumns[i] = i;
            }
        }
        selectedRows = selectedRows.clone();
        selectedColumns = selectedColumns.clone();
        java.util.Arrays.sort(selectedRows);
        java.util.Arrays.sort(selectedColumns);
        StringBuilder out = new StringBuilder();
        for (int r = 0; r < selectedRows.length; r++) {
            if (r > 0) {
                out.append('\n');
            }
            int viewRow = selectedRows[r];
            for (int c = 0; c < selectedColumns.length; c++) {
                if (c > 0) {
                    out.append('\t');
                }
                int viewCol = selectedColumns[c];
                int modelCol = table.convertColumnIndexToModel(viewCol);
                if (modelCol < 0 || modelCol >= meta.columns().size()) {
                    continue;
                }
                ColumnMeta column = meta.columns().get(modelCol);
                Object value = model.getValueAt(viewRow, modelCol);
                String text = TypeConverter.formatForDisplay(value, column, formatsForColumn(column));
                out.append(tsvCell(text));
            }
        }
        return out.toString();
    }

    private static String tsvCell(String text) {
        if (text == null) {
            return "";
        }
        if (text.indexOf('\t') >= 0 || text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0
                || text.indexOf('"') >= 0) {
            return "\"" + text.replace("\"", "\"\"") + "\"";
        }
        return text;
    }

    public void copySelectedCells() {
        if (broken) {
            return;
        }
        if (table.getSelectedRowCount() == 0) {
            context.status("Select one or more cells to copy");
            return;
        }
        if (!allRowsLoaded(table.getSelectedRows())) {
            context.status("Selected rows are not loaded yet; scroll to load them before copying");
            return;
        }
        String tsv = selectedCellsTsv();
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(tsv), null);
            context.status("Copied selected cells as TSV");
        } catch (RuntimeException e) {
            context.status("Could not copy to clipboard: " + e.getMessage());
        }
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
        JMenuItem copy = new JMenuItem("Copy");
        copy.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_C, menuShortcutMask()));
        copy.setEnabled(table.getSelectedRowCount() > 0);
        copy.addActionListener(e2 -> copySelectedCells());
        menu.add(copy);
        menu.addSeparator();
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
        if (resultSource != null || lastContextClick == null || context.isLifecycleBusy() || broken) {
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

    private DisplayFormats formatsForColumn(ColumnMeta column) {
        return layout.formatsFor(column, formats);
    }

    private void applyColumnLayout() {
        if (disposed) {
            return;
        }
        updatingColumns = true;
        try {
            if (table.isEditing()) {
                table.getCellEditor().cancelCellEditing();
            }
            javax.swing.table.TableColumnModel columnModel = table.getColumnModel();
            while (columnModel.getColumnCount() > 0) {
                columnModel.removeColumn(columnModel.getColumn(0));
            }
            for (ColumnDisplay display : layout.visibleDisplays()) {
                int modelIndex = meta.columnIndex(display.columnName());
                if (modelIndex < 0) {
                    continue;
                }
                int width = Math.max(ColumnDisplay.MIN_WIDTH,
                        Math.min(ColumnDisplay.MAX_WIDTH, display.width()));
                TableColumn column = new TableColumn(modelIndex, width);
                column.setHeaderValue(display.label());
                column.setMinWidth(ColumnDisplay.MIN_WIDTH);
                column.setMaxWidth(ColumnDisplay.MAX_WIDTH);
                column.setWidth(width);
                column.setPreferredWidth(width);
                column.setCellEditor(cellEditor);
                column.addPropertyChangeListener((PropertyChangeEvent event) -> {
                    if ("width".equals(event.getPropertyName())) {
                        onColumnWidthChanged(column);
                    }
                });
                columnModel.addColumn(column);
            }
            table.putClientProperty(CLIENT_PROP_FORMATS, formats);
            table.putClientProperty(CLIENT_PROP_LAYOUT, layout);
            table.getTableHeader().resizeAndRepaint();
            table.revalidate();
            table.repaint();
        } finally {
            updatingColumns = false;
        }
    }

    private void onColumnWidthChanged(TableColumn column) {
        if (updatingColumns || disposed || broken || columnPersistTimer == null) {
            return;
        }
        int modelIndex = column.getModelIndex();
        if (modelIndex < 0 || modelIndex >= meta.columns().size()) {
            return;
        }
        String columnName = meta.columns().get(modelIndex).name();
        if (context.isLifecycleBusy()) {
            int revertWidth = layout.display(columnName).width();
            if (column.getWidth() != revertWidth) {
                updatingColumns = true;
                try {
                    column.setWidth(revertWidth);
                } finally {
                    updatingColumns = false;
                }
            }
            return;
        }
        if (resultSource != null) {
            return;
        }
        int width = Math.max(ColumnDisplay.MIN_WIDTH,
                Math.min(ColumnDisplay.MAX_WIDTH, column.getWidth()));
        if (width <= 0) {
            return;
        }
        if (layout.display(columnName).width() == width) {
            return;
        }
        queueColumnSetting(columnName, FileSettings.KEY_WIDTH, Integer.toString(width));
        updateLayoutValue(columnName, d -> new ColumnDisplay(d.columnName(), d.label(), d.visible(), d.order(),
                width, d.alignment(), d.formatOverride()));
    }

    private void onColumnMoved() {
        if (updatingColumns || disposed || broken || resultSource != null || context.isLifecycleBusy()) {
            return;
        }
        List<String> visibleOrder = new ArrayList<>();
        for (int i = 0; i < table.getColumnModel().getColumnCount(); i++) {
            int modelIndex = table.getColumnModel().getColumn(i).getModelIndex();
            if (modelIndex >= 0 && modelIndex < meta.columns().size()) {
                visibleOrder.add(meta.columns().get(modelIndex).name());
            }
        }
        List<String> ordered = new ArrayList<>(visibleOrder);
        for (ColumnDisplay display : layout.displays()) {
            if (!ordered.contains(display.columnName())) {
                ordered.add(display.columnName());
            }
        }
        Map<String, Integer> newOrder = new LinkedHashMap<>();
        for (int i = 0; i < ordered.size(); i++) {
            newOrder.put(ordered.get(i), i);
        }
        for (Map.Entry<String, Integer> entry : newOrder.entrySet()) {
            queueColumnSetting(entry.getKey(), FileSettings.KEY_ORDER, Integer.toString(entry.getValue()));
        }
        List<ColumnDisplay> displays = new ArrayList<>();
        for (ColumnDisplay display : layout.displays()) {
            int order = newOrder.getOrDefault(display.columnName(), display.order());
            displays.add(new ColumnDisplay(display.columnName(), display.label(), display.visible(), order,
                    display.width(), display.alignment(), display.formatOverride()));
        }
        layout = new ColumnDisplayLayout(meta, displays);
        table.putClientProperty(CLIENT_PROP_LAYOUT, layout);
    }

    private void updateLayoutValue(String columnName, java.util.function.UnaryOperator<ColumnDisplay> updater) {
        List<ColumnDisplay> displays = new ArrayList<>();
        for (ColumnDisplay display : layout.displays()) {
            if (display.columnName().equals(columnName)) {
                displays.add(updater.apply(display));
            } else {
                displays.add(display);
            }
        }
        layout = new ColumnDisplayLayout(meta, displays);
        table.putClientProperty(CLIENT_PROP_LAYOUT, layout);
    }

    private void queueColumnSetting(String columnName, String key, String value) {
        boolean wasEmpty = pendingColumnSettings.isEmpty();
        pendingColumnSettings.computeIfAbsent(columnName, k -> new LinkedHashMap<>()).put(key, value);
        if (wasEmpty) {
            workspace.markDirty();
            context.workspaceStateChanged();
        }
        columnPersistTimer.restart();
    }

    public boolean hasPendingColumnSettings() {
        return !pendingColumnSettings.isEmpty();
    }

    /**
     * Persists queued resize/reorder metadata updates immediately (also used by tests and
     * before lifecycle actions). Returns false when persistence could not complete; in that
     * case the pending changes are retained for a later retry.
     */
    public boolean flushColumnPersistence() {
        if (columnPersistTimer != null) {
            columnPersistTimer.stop();
        }
        return persistPendingColumnSettings();
    }

    private boolean persistPendingColumnSettings() {
        if (pendingColumnSettings.isEmpty() || disposed || broken || resultSource != null) {
            pendingColumnSettings.clear();
            return true;
        }
        if (context.isLifecycleBusy()) {
            if (columnPersistTimer != null) {
                columnPersistTimer.restart();
            }
            return false;
        }
        Map<String, Map<String, String>> changes = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, String>> entry : pendingColumnSettings.entrySet()) {
            changes.put(entry.getKey(), new LinkedHashMap<>(entry.getValue()));
        }
        try {
            workspace.updateColumnSettings(ref, changes);
            pendingColumnSettings.clear();
            context.workspaceStateChanged();
            context.status("Column layout updated");
            return true;
        } catch (RuntimeException e) {
            // Keep pending changes queued so a later flush/action can retry.
            context.status("Could not save column layout: " + e.getMessage());
            return false;
        }
    }

    /**
     * Validates and persists column display settings for all columns, then applies them to
     * the live grid. Validation errors are returned to the caller (nothing is saved).
     */
    public List<String> saveDisplaySettings(List<ColumnDisplay> displays) {
        if (!isDisplaySettingsEditable()) {
            return List.of("This tab does not support column display settings");
        }
        List<String> errors = new ArrayList<>(validateDisplaySettings(displays));
        if (displays != null) {
            for (ColumnDisplay display : displays) {
                if (display == null) {
                    continue;
                }
                ColumnMeta column = meta.column(display.columnName());
                if (column == null) {
                    errors.add(display.columnName() + ": unknown column");
                    continue;
                }
                DisplayFormatValidator.validate(column.category(), display.formatOverride())
                        .ifPresent(error -> errors.add(display.columnName() + ": " + error));
            }
        }
        if (!errors.isEmpty()) {
            return errors;
        }
        Map<String, Map<String, String>> updates = new LinkedHashMap<>();
        for (ColumnDisplay display : displays) {
            Map<String, String> values = new LinkedHashMap<>();
            ColumnMeta column = meta.column(display.columnName());
            if (column == null) {
                continue;
            }
            if (display.label() == null || display.label().isBlank()
                    || display.label().equals(column.name())) {
                values.put(FileSettings.KEY_LABEL, null);
            } else {
                values.put(FileSettings.KEY_LABEL, display.label());
            }
            values.put(FileSettings.KEY_VISIBLE, Boolean.toString(display.visible()));
            values.put(FileSettings.KEY_ORDER, Integer.toString(display.order()));
            values.put(FileSettings.KEY_WIDTH, Integer.toString(display.width()));
            values.put(FileSettings.KEY_ALIGNMENT, display.alignment().name());
            if (display.formatOverride() == null || display.formatOverride().isBlank()) {
                values.put(FileSettings.KEY_FORMAT, null);
            } else {
                values.put(FileSettings.KEY_FORMAT, display.formatOverride());
            }
            updates.put(column.name(), values);
        }
        pendingColumnSettings.clear();
        if (columnPersistTimer != null) {
            columnPersistTimer.stop();
        }
        workspace.updateColumnSettings(ref, updates);
        layout = workspace.loadColumnLayout(ref, meta);
        applyColumnLayout();
        updateToolbar();
        context.workspaceStateChanged();
        context.status("Column display settings saved");
        return List.of();
    }

    public static List<String> validateDisplaySettings(List<ColumnDisplay> displays) {
        List<String> errors = new ArrayList<>();
        if (displays == null) {
            return List.of("No column settings supplied");
        }
        java.util.Set<String> names = new java.util.HashSet<>();
        for (ColumnDisplay display : displays) {
            if (display == null) {
                continue;
            }
            String label = display.columnName().isBlank() ? "Column" : display.columnName();
            if (!names.add(display.columnName())) {
                errors.add(label + ": duplicate column in settings");
            }
            if (display.order() < 0) {
                errors.add(label + ": order must be 0 or greater");
            }
            if (display.width() < ColumnDisplay.MIN_WIDTH || display.width() > ColumnDisplay.MAX_WIDTH) {
                errors.add(label + ": width must be between " + ColumnDisplay.MIN_WIDTH + " and "
                        + ColumnDisplay.MAX_WIDTH + " px");
            }
        }
        return errors;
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
            String text = TypeConverter.formatForDisplay(actual, column, formatsForColumn(column));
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
            if (pending) {
                setToolTipText("Pending update");
            } else if (column == null) {
                setToolTipText(null);
            } else {
                String tooltip = column.name() + " — " + column.displayType()
                        + (column.nullable() ? ", nullable" : ", NOT NULL");
                if (resultSource != null) {
                    String original = resultSource.originalLabel(column.name());
                    if (original != null && !original.isEmpty() && !original.equals(column.name())) {
                        tooltip = "Output label: " + original + " — " + column.displayType();
                    }
                }
                setToolTipText(tooltip);
            }
            return this;
        }

        private int alignmentFor(ColumnMeta column) {
            if (column == null) {
                return JLabel.LEFT;
            }
            ColumnDisplay.Alignment alignment = layout.display(column.name()).effectiveAlignment(column);
            return switch (alignment) {
                case LEFT, DEFAULT -> JLabel.LEFT;
                case CENTER -> JLabel.CENTER;
                case RIGHT -> JLabel.RIGHT;
            };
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
                    if (!disposed && !broken && target < table.getRowCount()) {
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
            if (disposed || broken) {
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

    private void updateToolbar() {
        if (disposed) {
            return;
        }
        boolean blocked = context.isLifecycleBusy() || pendingOperations > 0 || broken;
        boolean editable = resultSource == null;
        addButton.setEnabled(!blocked && editable && canAddRowStateOnly());
        deleteButton.setEnabled(!blocked && editable && table.getSelectedRowCount() > 0
                && model.controller().isReady());
        clearFiltersButton.setEnabled(!blocked && !filters.isEmpty());
        clearSortButton.setEnabled(!blocked && !sortState.isEmpty());
        readOnlyLabel.setVisible(resultSource != null);
        StringBuilder info = new StringBuilder();
        if (resultSource != null) {
            info.append("Read-only result");
        }
        if (!filters.isEmpty()) {
            if (info.length() > 0) {
                info.append("  ");
            }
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

    private boolean canAddRowStateOnly() {
        return model.controller().isReady();
    }

    /** Called after a successful Save when the workspace was reopened and settings reloaded. */
    public void onWorkspaceSaved(DisplayFormats newFormats, TableMeta refreshedMeta) {
        if (disposed || broken) {
            return;
        }
        if (!pendingColumnSettings.isEmpty() && !flushColumnPersistence()) {
            // Do not overwrite the unsaved in-memory layout; still update display formats.
            this.formats = newFormats == null ? DisplayFormats.defaults() : newFormats;
            table.putClientProperty(CLIENT_PROP_FORMATS, this.formats);
            model.clearAllPending();
            model.controller().refresh(filters, sortState.keys());
            updateToolbar();
            return;
        }
        this.formats = newFormats == null ? DisplayFormats.defaults() : newFormats;
        table.putClientProperty(CLIENT_PROP_FORMATS, this.formats);
        if (resultSource == null) {
            layout = workspace.loadColumnLayout(ref, meta);
        } else {
            layout = ColumnDisplayLayout.defaults(meta, this.formats);
        }
        applyColumnLayout();
        updateColumnInteractionEnabled();
        // Metadata is stable across Save for same schema; preserve filters/sorts and refresh.
        model.clearAllPending();
        model.controller().refresh(filters, sortState.keys());
        table.getTableHeader().repaint();
        updateToolbar();
    }

    /** Called when lifecycle operations begin/end so actions/editing reflect busy state. */
    public void onLifecycleStateChanged() {
        if (!disposed) {
            updateColumnInteractionEnabled();
            updateToolbar();
        }
    }

    private void updateColumnInteractionEnabled() {
        if (disposed || table == null) {
            return;
        }
        boolean allow = !context.isLifecycleBusy() && !broken;
        JTableHeader header = table.getTableHeader();
        if (header != null) {
            header.setResizingAllowed(allow);
            header.setReorderingAllowed(allow);
        }
    }

    /**
     * Reloads a base table tab after SQL changed the project (preserves filters/sorts for
     * still-compatible columns, otherwise drops them) or marks it broken if the table is gone.
     */
    public void reloadAfterSql(TableSource newSource, ColumnDisplayLayout newLayout, DisplayFormats newFormats) {
        if (disposed || resultSource != null) {
            return;
        }
        if (newSource == null) {
            markBroken("The table no longer exists or its metadata is unavailable.");
            return;
        }
        boolean hadPendingColumnSettings = !pendingColumnSettings.isEmpty();
        boolean flushedPending = hadPendingColumnSettings && flushColumnPersistence();
        if (table.isEditing()) {
            table.getCellEditor().cancelCellEditing();
        }
        TableMeta oldMeta = meta;
        FilterSet oldFilters = filters;
        SortState oldSorts = sortState;
        VirtualTableModel oldModel = model;
        boolean wasBroken = broken;
        broken = false;
        brokenMessage = "";
        source = newSource;
        meta = newSource.meta();
        formats = newFormats == null ? DisplayFormats.defaults() : newFormats;
        if (flushedPending) {
            newLayout = workspace.loadColumnLayout(ref, meta);
        }
        layout = newLayout != null ? newLayout : workspace.loadColumnLayout(ref, meta);

        FilterSet preservedFilters = FilterSet.empty();
        for (String columnName : oldFilters.activeColumns()) {
            ColumnMeta oldColumn = oldMeta.column(columnName);
            ColumnMeta newColumn = meta.column(columnName);
            if (oldColumn != null && newColumn != null && oldColumn.category() == newColumn.category()) {
                preservedFilters = preservedFilters.with(columnName, oldFilters.filter(columnName));
            }
        }
        List<SortKey> preservedSorts = new ArrayList<>();
        for (SortKey key : oldSorts.keys()) {
            if (meta.column(key.columnName()) != null) {
                preservedSorts.add(key);
            }
        }
        filters = preservedFilters;
        sortState = new SortState(preservedSorts);

        oldModel.close();
        model = createModel();
        editCoordinator = createCoordinator();
        applyModelToTable();
        if (wasBroken) {
            centerArea.removeAll();
            centerArea.add(scrollPane, BorderLayout.CENTER);
            centerArea.revalidate();
            centerArea.repaint();
        }
        applyColumnLayout();
        updateColumnInteractionEnabled();
        updateToolbar();
        model.controller().refresh(filters, sortState.keys());
    }

    private void applyModelToTable() {
        if (columnModelListener != null) {
            table.getColumnModel().removeColumnModelListener(columnModelListener);
        }
        table.setModel(model);
        table.setDefaultRenderer(Object.class, new GridCellRenderer());
        table.putClientProperty(CLIENT_PROP_FORMATS, formats);
        table.putClientProperty(CLIENT_PROP_LAYOUT, layout);
        installColumnModelListener();
    }

    private void markBroken(String message) {
        if (disposed) {
            return;
        }
        broken = true;
        brokenMessage = message == null ? "" : message;
        if (columnPersistTimer != null) {
            columnPersistTimer.stop();
        }
        pendingColumnSettings.clear();
        model.close();
        brokenLabel.setText("<html><b>" + escapeHtml(displayTitle()) + "</b><br>Unavailable: "
                + escapeHtml(brokenMessage) + "</html>");
        brokenLabel.setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));
        brokenLabel.setVerticalAlignment(JLabel.TOP);
        JButton closeButton = new JButton("Close Tab");
        closeButton.addActionListener(e -> {
            net.weichware.jtable.app.MainWindow window = context.window();
            if (window != null) {
                window.closeTab(TableTab.this);
            } else {
                dispose();
            }
        });
        JPanel brokenActions = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        brokenActions.add(closeButton);
        JPanel brokenPanel = new JPanel(new BorderLayout());
        brokenPanel.add(brokenLabel, BorderLayout.CENTER);
        brokenPanel.add(brokenActions, BorderLayout.SOUTH);
        centerArea.removeAll();
        centerArea.add(brokenPanel, BorderLayout.CENTER);
        centerArea.revalidate();
        centerArea.repaint();
        updateColumnInteractionEnabled();
        updateToolbar();
        context.status(displayTitle() + " is no longer available: " + brokenMessage);
    }

    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        if (columnPersistTimer != null) {
            columnPersistTimer.stop();
        }
        pendingColumnSettings.clear();
        if (resultSource != null) {
            resultSource.close();
        }
        model.close();
    }

}
