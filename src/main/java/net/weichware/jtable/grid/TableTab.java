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
import net.weichware.jtable.model.StyleRule;
import net.weichware.jtable.model.StyleRuleEvaluator;
import net.weichware.jtable.model.StyleRuleValidator;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.model.TypeConverter;
import net.weichware.jtable.query.ResultMaterializer;
import net.weichware.jtable.storage.FileSettings;
import net.weichware.jtable.storage.Workspace;
import net.weichware.jtable.io.ExportSource;
import net.weichware.jtable.ui.ColumnDisplaySettingsDialog;
import net.weichware.jtable.ui.RequiredValuesDialog;
import net.weichware.jtable.views.SaveResultAsViewDialog;
import net.weichware.jtable.views.ViewBuilderDialog;
import net.weichware.jtable.views.ViewDefinition;
import net.weichware.jtable.views.ViewManagerDialog;
import net.weichware.jtable.views.ViewMaterializer;
import net.weichware.jtable.views.ViewMetadata;
import net.weichware.jtable.views.ViewService;
import net.weichware.jtable.views.ViewSource;

import net.weichware.jtable.ui.Dialogs;
import net.weichware.jtable.ui.ThemeColors;
import net.weichware.jtable.ui.UiSizing;
import net.weichware.jtable.ui.WrapLayout;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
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
import java.awt.FontMetrics;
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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Future;

/**
 * One tab: virtual grid over an editable base table or a read-only materialized SQL
 * result, vector header sorting/filtering, inline async editing (base tables only),
 * display layout (label/visibility/order/width/alignment/format) with debounced
 * interactive persistence, add/delete rows, TSV copy and status reporting.
 */
public final class TableTab {

    public static final String CLIENT_PROP_FORMATS = "jtabular.formats";
    public static final String CLIENT_PROP_LAYOUT = "jtabular.layout";
    private static final int COLUMN_PERSIST_DELAY_MS = 350;

    private final AppContext context;
    private final Runnable zoomListener = this::refreshZoomSizes;
    private final Workspace workspace;
    private final TableRef ref;
    private TableSource source;
    private ResultSource resultSource;
    private ViewSource viewSource;
    private ViewDefinition currentView;
    private List<ViewDefinition> views = List.of();
    private TableMeta meta;
    private DisplayFormats formats;
    private ColumnDisplayLayout layout;
    private List<StyleRule> styleRules = List.of();
    private ColumnDisplayLayout cachedColumnFormatsLayout;
    private DisplayFormats cachedColumnFormatsBase;
    private final Map<String, DisplayFormats> cachedColumnFormats = new HashMap<>();

    private final JPanel panel = new JPanel(new BorderLayout());
    private final JPanel centerArea = new JPanel(new BorderLayout());
    private final JScrollPane scrollPane;
    private final JLabel brokenLabel = new JLabel();
    private final GridTable table;
    private VirtualTableModel model;
    private EditCoordinator editCoordinator;
    private GridCellEditor cellEditor;
    private TableColumnModelListener columnModelListener;
    private HeaderRenderer headerRenderer;

    private final JButton addButton = new JButton("Add Row");
    private final JButton deleteButton = new JButton("Delete Rows");
    private final JButton clearFiltersButton = new JButton("Clear Filters");
    private final JButton clearSortButton = new JButton("Clear Sort");
    private final JButton fitColumnsButton = new JButton("Fit Columns");
    private final JButton displaySettingsButton = new JButton("Display settings…");
    private final JButton viewsButton = new JButton("Views…");
    private final JButton pivotButton = new JButton("Pivot…");
    private final JButton compareButton = new JButton("Compare with…");
    private final JButton saveAsViewButton = new JButton("Save as View…");
    private final JLabel infoLabel = new JLabel(" ");
    private final JLabel readOnlyLabel = new JLabel("Read-only");
    private final JLabel viewLabel = new JLabel("View:");
    private final JComboBox<ViewChoice> viewPicker = new JComboBox<>();

    private FilterSet filters = FilterSet.empty();
    private SortState sortState = SortState.empty();
    private int pendingOperations;
    private int restoreScrollRow = -1;
    private boolean scrollToTopOnRefresh;
    private long insertBaselineCount = -1;
    private boolean insertRefreshPending;
    private ContextClick lastContextClick;
    private boolean suppressContextSelectionFallback;
    private int contextPopupMouseRow = -1;
    private int contextPopupMouseColumn = -1;
    private final JPopupMenu contextMenu = new JPopupMenu() {
        @Override
        public void show(Component invoker, int x, int y) {
            preparePopupForLocation(invoker, x, y);
            populateContextMenu(this);
            super.show(invoker, x, y);
        }
    };
    private int activeRow = -1;
    private int activeViewColumn = -1;
    private boolean disposed;
    private boolean broken;
    private String brokenMessage = "";
    private boolean updatingColumns;
    private boolean updatingViewPicker;
    private boolean viewLoading;
    private boolean viewBroken;
    private String viewBrokenMessage = "";
    private ViewDefinition viewBrokenDefinition;
    private String loadedViewName;
    private String baseUnavailableMessage;
    private long viewLoadSequence;
    private Future<?> viewLoadFuture;
    private Timer viewRetryTimer;
    private String pendingColumnViewName;
    private boolean refreshWaitCursorActive;
    private boolean viewLoadWaitCursorActive;
    private long columnFitSequence;
    private Future<?> columnFitFuture;
    private QueryCancel columnFitCancel;
    private boolean columnFitRunning;
    private boolean columnFitWaitCursorActive;

    private final Timer columnPersistTimer;
    private final Map<String, Map<String, String>> pendingColumnSettings = new LinkedHashMap<>();

    private record ContextClick(int row, int viewColumn) {
    }

    private record ViewChoice(String label, ViewDefinition view) {
        @Override
        public String toString() {
            return label;
        }
    }

    private record LoadedView(ViewSource view, ColumnDisplayLayout layout, List<StyleRule> rules,
                              ViewMetadata.ReconcileResult reconciliation, String error) {
    }

    public TableTab(AppContext context, TableSource source, DisplayFormats formats) {
        this(context, source, formats, null);
    }

    public TableTab(AppContext context, TableSource source, DisplayFormats formats, ColumnDisplayLayout layout) {
        this(context, source, formats, layout, loadViewsQuietly(context, source.ref()), null);
    }

    public TableTab(AppContext context, TableSource source, DisplayFormats formats, ColumnDisplayLayout layout,
                    List<ViewDefinition> providedViews, String initialViewName) {
        this(context, source, null, formats, layout, providedViews, initialViewName);
    }

    public TableTab(AppContext context, ResultSource resultSource, DisplayFormats formats) {
        this(context, null, resultSource, formats, null, null, null);
    }

    private TableTab(AppContext context, TableSource source, ResultSource resultSource, DisplayFormats formats,
                     ColumnDisplayLayout providedLayout, List<ViewDefinition> providedViews,
                     String initialViewName) {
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
        if (source != null) {
            this.views = providedViews == null ? loadViewsQuietly(context, ref) : List.copyOf(providedViews);
            this.styleRules = loadEffectiveRules(StyleRuleValidator.SCOPE_TABLE, FileSettings.tableOwner(ref));
        } else {
            this.styleRules = loadEffectiveRules(StyleRuleValidator.SCOPE_DEFAULT,
                    StyleRuleValidator.DEFAULT_OWNER_ID);
        }

        this.model = createModel();
        this.table = new GridTable(model);
        this.scrollPane = new JScrollPane(table);
        this.columnPersistTimer = new Timer(COLUMN_PERSIST_DELAY_MS, e -> persistPendingColumnSettings());
        this.columnPersistTimer.setRepeats(false);

        table.putClientProperty(CLIENT_PROP_FORMATS, this.formats);
        table.putClientProperty(CLIENT_PROP_LAYOUT, this.layout);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.setFillsViewportHeight(true);
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        table.setRowSelectionAllowed(true);
        table.setColumnSelectionAllowed(false);
        UiSizing.setFontBasedRowHeight(table, 22, 8);
        table.setDefaultRenderer(Object.class, new GridCellRenderer());

        this.cellEditor = new GridCellEditor(message -> Dialogs.showMessage(table, "Invalid Value", message));
        this.cellEditor.setNavigation(this::moveEditAfterCommit);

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
                int row = table.rowAtPoint(e.getPoint());
                int viewColumn = table.columnAtPoint(e.getPoint());
                if (row >= 0 && viewColumn >= 0) {
                    activeRow = row;
                    activeViewColumn = viewColumn;
                }
                maybeShowPopup(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                maybeShowPopup(e);
            }
        });
        table.setComponentPopupMenu(contextMenu);
        table.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                int lead = table.getSelectionModel().getLeadSelectionIndex();
                if (lead >= 0 && lead < table.getRowCount() && table.isRowSelected(lead)) {
                    activeRow = lead;
                } else if (activeRow < 0 || activeRow >= table.getRowCount()
                        || !table.isRowSelected(activeRow)) {
                    activeRow = -1;
                }
            }
            updateToolbar();
        });
        table.getColumnModel().getSelectionModel().addListSelectionListener(e -> {
            int selectedColumn = table.getSelectedColumn();
            if (selectedColumn >= 0 && selectedColumn < table.getColumnCount()) {
                activeViewColumn = selectedColumn;
            }
            updateToolbar();
        });

        installColumnModelListener();
        installKeyBindings();
        if (resultSource == null) {
            this.editCoordinator = createCoordinator();
        }

        JPanel left = new JPanel(new WrapLayout(FlowLayout.LEFT, UiSizing.px(4), UiSizing.px(2)));
        JPanel toolbar = left;
        boolean baseTab = resultSource == null;
        viewLabel.setVisible(baseTab);
        viewPicker.setVisible(baseTab);
        viewsButton.setVisible(baseTab);
        if (baseTab) {
            left.add(viewLabel);
            viewPicker.setMaximumRowCount(16);
            left.add(viewPicker);
            left.add(viewsButton);
            left.add(pivotButton);
            left.add(compareButton);
        }
        left.add(addButton);
        left.add(deleteButton);
        left.add(clearFiltersButton);
        left.add(clearSortButton);
        left.add(fitColumnsButton);
        left.add(displaySettingsButton);
        saveAsViewButton.setVisible(!baseTab);
        saveAsViewButton.setToolTipText("Save the SELECT statement of this result as a named read-only view");
        left.add(saveAsViewButton);
        readOnlyLabel.setVisible(resultSource != null);
        left.add(readOnlyLabel);
        left.add(infoLabel);
        addButton.addActionListener(e -> addRow());
        deleteButton.addActionListener(e -> deleteSelectedRows());
        clearFiltersButton.addActionListener(e -> clearFilters());
        clearSortButton.addActionListener(e -> clearSort());
        fitColumnsButton.setToolTipText("Set column widths from current content"
                + " (samples the first, middle and last " + GridTuning.COLUMN_WIDTH_SAMPLE_ROWS + " rows)");
        fitColumnsButton.addActionListener(e -> fitColumnWidths());
        displaySettingsButton.setEnabled(false);
        displaySettingsButton.setToolTipText("Edit label, visibility, order, width, alignment, format override and conditional styles");
        displaySettingsButton.addActionListener(e -> {
            if (!disposed && !context.isLifecycleBusy() && isDisplaySettingsEditable()) {
                ColumnDisplaySettingsDialog.show(panel, context, TableTab.this, selectedColumnName());
            }
        });
        viewPicker.addActionListener(e -> {
            if (!updatingViewPicker && !disposed) {
                handleViewPickerChanged();
            }
        });
        viewsButton.addActionListener(e -> {
            if (!disposed && !context.isLifecycleBusy()) {
                ViewManagerDialog.show(panel, context, TableTab.this);
            }
        });
        pivotButton.setToolTipText("Create or open a pivot on this table/view");
        pivotButton.addActionListener(e -> {
            if (!disposed && !context.isLifecycleBusy()) {
                showPivotMenu();
            }
        });
        compareButton.setToolTipText("Compare this table or selected view with another source");
        compareButton.addActionListener(e -> {
            if (!disposed && !context.isLifecycleBusy() && context.window() != null && resultSource == null) {
                context.window().openCompareWith(ref(), currentView == null ? null : currentView.name());
            }
        });
        saveAsViewButton.addActionListener(e -> {
            if (!disposed && !context.isLifecycleBusy() && resultSource != null && !resultSource.isClosed()) {
                SaveResultAsViewDialog.show(panel, context, TableTab.this);
            }
        });

        centerArea.add(scrollPane, BorderLayout.CENTER);
        panel.add(toolbar, BorderLayout.NORTH);
        panel.add(centerArea, BorderLayout.CENTER);

        if (source != null) {
            rebuildViewPicker(null);
            String targetName = initialViewName;
            boolean usingDefault = false;
            if (targetName == null) {
                ViewDefinition defaultView = views.stream().filter(ViewDefinition::isDefault).findFirst().orElse(null);
                if (defaultView != null) {
                    targetName = defaultView.name();
                    usingDefault = true;
                }
            } else if ("Table".equals(targetName)) {
                targetName = null;
            }
            ViewDefinition initialDef = targetName == null ? null : findView(targetName);
            if (initialDef != null) {
                selectPickerValue(initialDef);
                startViewLoad(initialDef, null, false, usingDefault);
                return;
            }
        }
        applyColumnLayout();
        context.zoom().addListener(zoomListener);
        updateColumnInteractionEnabled();
        updateToolbar();
        model.controller().refresh(filters, sortState.keys());
    }

    private static List<ViewDefinition> loadViewsQuietly(AppContext context, TableRef ref) {
        try {
            return context.workspace().listViews(ref);
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private VirtualTableModel createModel() {
        GridBackend backend = resultSource != null
                ? resultSource.backend()
                : (viewSource != null ? viewSource.backend() : new TableGridBackend(workspace, source.meta()));
        VirtualTableModel created = new VirtualTableModel(workspace, backend, new ModelListener(),
                () -> !context.isLifecycleBusy() && !disposed && !broken && !viewBroken && !viewLoading
                        && resultSource == null && currentView == null,
                SwingUtilities::invokeLater);
        if (resultSource == null && currentView == null) {
            created.setCellCommitter(this::commitCellEdit);
        }
        return created;
    }

    private EditCoordinator createCoordinator() {
        return new EditCoordinator(workspace, source.meta(), new CoordinatorListener(),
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
        input.put(KeyStroke.getKeyStroke(KeyEvent.VK_F2, 0), "jtabStartEdit");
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
        input.put(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, java.awt.event.InputEvent.ALT_DOWN_MASK),
                "jtabOpenFilter");
        input.put(KeyStroke.getKeyStroke(KeyEvent.VK_F, menuMask | java.awt.event.InputEvent.SHIFT_DOWN_MASK),
                "jtabOpenFilter");
        actions.put("jtabOpenFilter", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                openFilterForActiveColumn();
            }
        });
    }

    private void openFilterForActiveColumn() {
        if (blockedByLifecycleOrPending() || broken || viewLoading) {
            return;
        }
        int viewColumn = activeViewColumn();
        if (viewColumn < 0 || viewColumn >= table.getColumnCount()) {
            viewColumn = table.getSelectedColumn();
        }
        if ((viewColumn < 0 || viewColumn >= table.getColumnCount()) && table.getColumnCount() > 0) {
            viewColumn = 0;
        }
        if (viewColumn >= 0) {
            openFilterForColumn(viewColumn);
        }
    }

    private void openFilterForColumn(int viewColumn) {
        if (viewColumn < 0 || viewColumn >= table.getColumnCount()) {
            return;
        }
        if (blockedByLifecycleOrPending() || broken) {
            return;
        }
        int modelColumn = table.convertColumnIndexToModel(viewColumn);
        if (modelColumn < 0 || modelColumn >= meta.columns().size()) {
            return;
        }
        ColumnMeta column = meta.columns().get(modelColumn);
        String columnName = column.name();
        ColumnDisplay display = layout.display(columnName);
        DisplayFormats columnFormats = formatsForColumn(column);
        activeViewColumn = viewColumn;
        FilterPopup.showWithLoader(panel, workspace, meta, columnName, display.label(),
                (col, currentFilters, search, effectiveFormats) -> {
                    if (resultSource != null) {
                        return resultSource.fetchDistinctValues(col, currentFilters, search, effectiveFormats);
                    }
                    if (viewSource != null) {
                        return viewSource.fetchDistinctValues(col, currentFilters, search, effectiveFormats);
                    }
                    return DistinctValuesService.fetch(workspace, meta, col, currentFilters, search,
                            effectiveFormats);
                },
                filters, columnFormats, filter -> applyColumnFilter(columnName, filter));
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

    public JButton fitColumnsButton() {
        return fitColumnsButton;
    }

    public JButton displaySettingsButton() {
        return displaySettingsButton;
    }

    public JButton viewsButton() {
        return viewsButton;
    }

    public JButton saveAsViewButton() {
        return saveAsViewButton;
    }

    public JComboBox<?> viewPicker() {
        return viewPicker;
    }

    public List<ViewDefinition> views() {
        return views;
    }

    public ViewDefinition currentView() {
        return currentView;
    }

    public ViewSource viewSource() {
        return viewSource;
    }

    public boolean isViewLoading() {
        return viewLoading;
    }

    public boolean isViewBroken() {
        return viewBroken;
    }

    public String viewErrorMessage() {
        return viewBrokenMessage;
    }

    /** Current picker selection label: "Table" or the selected view name. */
    public String selectedViewName() {
        return currentView == null ? "Table" : currentView.name();
    }

    public List<String> viewNames() {
        return views.stream().map(ViewDefinition::name).toList();
    }

    public List<StyleRule> styleRules() {
        return styleRules;
    }

    /**
     * Saves the SQL statement of this read-only result tab as a named saved view attached to
     * the given base table, refreshing explorer/tab metadata.
     */
    public ViewService.SaveResult saveResultAsView(TableRef baseTable, String viewName) {
        if (disposed || resultSource == null) {
            throw new IllegalStateException("Save as View is available only for SQL result tabs");
        }
        if (context.isLifecycleBusy()) {
            throw new ViewService.ViewException("Another project operation is in progress");
        }
        String sql = resultSource.sqlText();
        if (sql == null || sql.isBlank()) {
            throw new ViewService.ViewException("This result does not retain its SELECT statement");
        }
        String name = viewName == null ? "" : viewName.trim();
        String nameError = ViewDefinition.validateName(name);
        if (nameError != null) {
            throw new ViewService.ViewException(nameError);
        }
        if (baseTable == null) {
            throw new ViewService.ViewException("Choose a base table for the view");
        }
        ViewDefinition definition = new ViewDefinition(baseTable, name, sql,
                ViewDefinition.MODE_SQL, null, false);
        ViewService.SaveResult saved = ViewService.createView(workspace, definition);
        context.status("Saved view \"" + name + "\" on " + baseTable.displayName());
        if (context.window() != null) {
            context.window().refreshViewsForTable(baseTable);
            context.window().refreshExplorer();
        }
        context.workspaceStateChanged();
        return saved;
    }

    public boolean isResultTab() {
        return resultSource != null;
    }

    public ResultSource resultSource() {
        return resultSource;
    }

    public boolean isBroken() {
        return broken || viewBroken;
    }

    public boolean isDisplaySettingsEditable() {
        return resultSource == null && !broken && !viewBroken && !viewLoading && !disposed;
    }

    /** Selects "Table" (null/blank/"Table") or a view by name; returns false if unknown. */
    public boolean selectView(String viewName) {
        if (disposed || resultSource != null) {
            return false;
        }
        if (viewName == null || viewName.isBlank()) {
            selectPickerValue(null);
            requestSelectView(null);
            return true;
        }
        ViewDefinition def = findView(viewName);
        if (def == null) {
            try {
                views = workspace.listViews(ref);
            } catch (RuntimeException e) {
                return false;
            }
            rebuildViewPicker(currentView == null ? null : currentView.name());
            def = findView(viewName);
        }
        if (def == null) {
            if ("Table".equals(viewName)) {
                selectPickerValue(null);
                requestSelectView(null);
                return true;
            }
            return false;
        }
        selectPickerValue(def);
        requestSelectView(def);
        return true;
    }

    private ViewDefinition findView(String name) {
        if (name == null) {
            return null;
        }
        for (ViewDefinition view : views) {
            if (view.name().equals(name)) {
                return view;
            }
        }
        return null;
    }

    private void rebuildViewPicker(String selectedName) {
        if (viewPicker == null) {
            return;
        }
        updatingViewPicker = true;
        try {
            viewPicker.removeAllItems();
            viewPicker.addItem(new ViewChoice("Table", null));
            for (ViewDefinition view : views) {
                viewPicker.addItem(new ViewChoice(view.name(), view));
            }
            int index = 0;
            if (selectedName != null) {
                for (int i = 1; i < viewPicker.getItemCount(); i++) {
                    ViewChoice choice = viewPicker.getItemAt(i);
                    if (choice.view() != null && choice.view().name().equals(selectedName)) {
                        index = i;
                        break;
                    }
                }
            }
            viewPicker.setSelectedIndex(index);
        } finally {
            updatingViewPicker = false;
        }
    }

    private void selectPickerValue(ViewDefinition def) {
        if (viewPicker == null) {
            return;
        }
        updatingViewPicker = true;
        try {
            String name = def == null ? null : def.name();
            int target = 0;
            for (int i = 1; i < viewPicker.getItemCount(); i++) {
                ViewChoice choice = viewPicker.getItemAt(i);
                if (choice.view() != null && choice.view().name().equals(name)) {
                    target = i;
                    break;
                }
            }
            if (viewPicker.getSelectedIndex() != target) {
                viewPicker.setSelectedIndex(target);
            }
        } finally {
            updatingViewPicker = false;
        }
    }

    private void handleViewPickerChanged() {
        Object item = viewPicker.getSelectedItem();
        if (!(item instanceof ViewChoice choice)) {
            return;
        }
        if (choice.view() == null) {
            requestSelectView(null);
        } else {
            requestSelectView(choice.view());
        }
    }

    private boolean hasPendingEditWork() {
        return pendingOperations > 0 || (editCoordinator != null && editCoordinator.pendingCount() > 0)
                || model.pendingCount() > 0 || table.isEditing();
    }

    private void requestSelectView(ViewDefinition def) {
        if (disposed || resultSource != null) {
            return;
        }
        if (context.isLifecycleBusy()) {
            syncPickerToCurrentView();
            return;
        }
        if (hasPendingEditWork()) {
            context.status("Wait for pending edits to finish before switching views");
            syncPickerToCurrentView();
            return;
        }
        if (def == null) {
            if (currentView == null && !viewBroken && !viewLoading) {
                syncPickerToCurrentView();
                return;
            }
            if (!flushColumnPersistence()) {
                syncPickerToCurrentView();
                return;
            }
            filters = FilterSet.empty();
            sortState = SortState.empty();
            table.getTableHeader().repaint();
            cancelPendingViewLoad();
            closeViewSource();
            viewLoading = false;
            viewBroken = false;
            viewBrokenMessage = "";
            viewBrokenDefinition = null;
            loadedViewName = null;
            currentView = null;
            selectPickerValue(null);
            if (baseUnavailableMessage != null) {
                markBroken(baseUnavailableMessage);
                updateToolbar();
                return;
            }
            activateBaseMode();
            return;
        }
        if (currentView != null && def.name().equals(currentView.name()) && !viewBroken && !viewLoading
                && viewSource != null) {
            currentView = def;
            syncPickerToCurrentView();
            return;
        }
        if (!flushColumnPersistence()) {
            syncPickerToCurrentView();
            return;
        }
        filters = FilterSet.empty();
        sortState = SortState.empty();
        table.getTableHeader().repaint();
        cancelPendingViewLoad();
        closeViewSource();
        currentView = def;
        selectPickerValue(def);
        startViewLoad(def, null, false, false);
    }

    private void syncPickerToCurrentView() {
        selectPickerValue(currentView);
    }

    private void cancelPendingViewLoad() {
        viewLoadSequence++;
        if (viewLoadFuture != null) {
            viewLoadFuture.cancel(false);
            viewLoadFuture = null;
        }
    }

    private void closeViewSource() {
        if (viewSource != null) {
            try {
                viewSource.close();
            } catch (RuntimeException ignored) {
                // best effort
            }
            viewSource = null;
        }
    }

    private void activateBaseMode() {
        if (disposed || source == null) {
            return;
        }
        cancelColumnFit();
        stopViewRetryTimer();
        cancelPendingViewLoad();
        closeViewSource();
        currentView = null;
        loadedViewName = null;
        viewLoading = false;
        endViewLoadWaitCursor();
        viewBroken = false;
        viewBrokenMessage = "";
        viewBrokenDefinition = null;
        selectPickerValue(null);
        meta = source.meta();
        layout = workspace.loadColumnLayout(ref, meta);
        styleRules = loadEffectiveRules(StyleRuleValidator.SCOPE_TABLE, FileSettings.tableOwner(ref));
        endRefreshWaitCursor();
        if (model != null) {
            model.close();
        }
        editCoordinator = createCoordinator();
        model = createModel();
        applyModelToTable();
        centerArea.removeAll();
        centerArea.add(scrollPane, BorderLayout.CENTER);
        centerArea.revalidate();
        centerArea.repaint();
        applyColumnLayout();
        updateColumnInteractionEnabled();
        updateToolbar();
        model.controller().refresh(filters, sortState.keys());
        context.actionsChanged();
    }

    private void startViewLoad(ViewDefinition def, List<String> previousLabels, boolean preserveFiltersSorts,
                               boolean fallbackToTableOnFailure) {
        if (disposed || def == null) {
            return;
        }
        cancelColumnFit();
        stopViewRetryTimer();
        TableMeta oldMeta = meta;
        FilterSet oldFilters = preserveFiltersSorts ? filters : FilterSet.empty();
        SortState oldSorts = preserveFiltersSorts ? sortState : SortState.empty();
        currentView = def;
        selectPickerValue(def);
        viewLoading = true;
        beginViewLoadWaitCursor();
        viewBroken = false;
        viewBrokenMessage = "";
        viewBrokenDefinition = null;
        closeViewSource();
        endRefreshWaitCursor();
        if (model != null) {
            model.close();
        }
        editCoordinator = null;
        pendingOperations = 0;
        showLoadingPanel("Loading view \"" + def.name() + "\"…");
        updateToolbar();
        long sequence = ++viewLoadSequence;
        Workspace ws = context.workspace();
        context.status("Loading view \"" + def.name() + "\"…");
        Future<?>[] selfFuture = new Future<?>[1];
        java.util.concurrent.atomic.AtomicReference<ViewSource> owned = new java.util.concurrent.atomic.AtomicReference<>();
        try {
            viewLoadFuture = ws.submitFetch(() -> {
                try {
                    ViewSource loaded = ViewMaterializer.materialize(ws, ref, def,
                            () -> viewLoadCancelled(sequence, ws, selfFuture),
                            rows -> {
                                if (ws == context.workspace() && sequence == viewLoadSequence) {
                                    context.status("Loading view \"" + def.name() + "\"… " + rows + " row(s)");
                                }
                            });
                    owned.set(loaded);
                    if (viewLoadCancelled(sequence, ws, selfFuture)) {
                        closeOwnedView(owned);
                        return null;
                    }
                    List<String> newLabels = loaded.meta().columns().stream().map(ColumnMeta::name).toList();
                    boolean explicitReload = previousLabels != null;
                    ViewMetadata.ReconcileResult[] holder = new ViewMetadata.ReconcileResult[1];
                    ws.withConnection(connection -> {
                        boolean autoCommit = connection.getAutoCommit();
                        connection.setAutoCommit(false);
                        try {
                            List<String> oldLabels = previousLabels;
                            if (oldLabels == null) {
                                List<String> stored = ViewMetadata.storedColumnLabels(connection, ref, def.name());
                                List<StyleRule> ownRules = net.weichware.jtable.storage.MetadataSchema.readRules(
                                        connection, StyleRuleValidator.SCOPE_VIEW,
                                        FileSettings.viewOwner(ref, def.name()));
                                if (!stored.isEmpty()) {
                                    oldLabels = stored;
                                } else if (!ownRules.isEmpty()) {
                                    oldLabels = newLabels;
                                }
                            }
                            if (oldLabels != null) {
                                holder[0] = ViewMetadata.reconcile(connection, ref, def.name(), oldLabels,
                                        newLabels);
                            }
                            connection.commit();
                        } catch (java.sql.SQLException | RuntimeException e) {
                            try {
                                connection.rollback();
                            } catch (java.sql.SQLException rollbackFailure) {
                                e.addSuppressed(rollbackFailure);
                            }
                            throw e;
                        } finally {
                            try {
                                connection.setAutoCommit(autoCommit);
                            } catch (java.sql.SQLException ignored) {
                                // best effort
                            }
                        }
                        return null;
                    });
                    ViewMetadata.ReconcileResult reconcile = holder[0];
                    if (reconcile != null && reconcile.changed() && explicitReload) {
                        ws.markDirty();
                    }
                    if (viewLoadCancelled(sequence, ws, selfFuture)) {
                        closeOwnedView(owned);
                        return null;
                    }
                    ColumnDisplayLayout loadedLayout = ws.loadViewColumnLayout(ref, def.name(), loaded.meta());
                    List<StyleRule> loadedRules = ws.effectiveStyleRules(StyleRuleValidator.SCOPE_VIEW,
                            FileSettings.viewOwner(ref, def.name()));
                    if (viewLoadCancelled(sequence, ws, selfFuture)) {
                        closeOwnedView(owned);
                        return null;
                    }
                    ViewSource handedOff = owned.get();
                    if (handedOff == null) {
                        return null;
                    }
                    return new LoadedView(handedOff, loadedLayout, loadedRules, reconcile, null);
                } catch (CancellationException | ResultMaterializer.CancelledException e) {
                    closeOwnedView(owned);
                    return null;
                } catch (Throwable e) {
                    closeOwnedView(owned);
                    return new LoadedView(null, null, null, null, messageOf(e));
                }
            });
            selfFuture[0] = viewLoadFuture;
        } catch (RuntimeException e) {
            viewLoading = false;
            LoadedView failed = new LoadedView(null, null, null, null, messageOf(e));
            SwingUtilities.invokeLater(() -> finishViewLoad(sequence, def, failed, previousLabels,
                    preserveFiltersSorts, fallbackToTableOnFailure, oldMeta, oldFilters, oldSorts));
            return;
        }
        // Observe completion on a daemon thread that only posts the result to the EDT.
        Future<?> future = viewLoadFuture;
        Thread observer = new Thread(() -> {
            LoadedView result = null;
            try {
                result = (LoadedView) future.get();
                // Ownership transfers to the LoadedView/finishViewLoad on normal completion.
                owned.set(null);
            } catch (CancellationException e) {
                closeOwnedView(owned);
                result = null;
            } catch (Exception e) {
                closeOwnedView(owned);
                if (!(e.getCause() instanceof CancellationException)) {
                    result = new LoadedView(null, null, null, null, messageOf(e));
                }
            }
            final LoadedView value = result;
            SwingUtilities.invokeLater(() -> {
                if (ws != context.workspace()) {
                    if (value != null && value.view() != null) {
                        value.view().close();
                    }
                    return;
                }
                finishViewLoad(sequence, def, value, previousLabels, preserveFiltersSorts,
                        fallbackToTableOnFailure, oldMeta, oldFilters, oldSorts);
            });
        }, "jt-view-wait");
        observer.setDaemon(true);
        observer.start();
    }

    private static void closeOwnedView(java.util.concurrent.atomic.AtomicReference<ViewSource> owned) {
        ViewSource view = owned.getAndSet(null);
        if (view != null) {
            try {
                view.close();
            } catch (RuntimeException ignored) {
                // best effort
            }
        }
    }

    private boolean viewLoadCancelled(long sequence, Workspace ws, Future<?>[] selfFuture) {
        return disposed || sequence != viewLoadSequence || ws != context.workspace()
                || Thread.currentThread().isInterrupted()
                || (selfFuture[0] != null && selfFuture[0].isCancelled());
    }

    private void scheduleViewRetry(long sequence, ViewDefinition def, List<String> previousLabels,
                                   boolean preserveFiltersSorts, boolean fallbackToTableOnFailure) {
        stopViewRetryTimer();
        viewRetryTimer = new Timer(50, e -> {
            if (disposed || sequence != viewLoadSequence) {
                stopViewRetryTimer();
                return;
            }
            if (context.isLifecycleBusy()) {
                return;
            }
            stopViewRetryTimer();
            if (currentView != null && currentView.name().equals(def.name())) {
                viewLoading = false;
                startViewLoad(def, previousLabels, preserveFiltersSorts, fallbackToTableOnFailure);
            }
        });
        viewRetryTimer.setRepeats(true);
        viewRetryTimer.start();
    }

    private void stopViewRetryTimer() {
        if (viewRetryTimer != null) {
            viewRetryTimer.stop();
            viewRetryTimer = null;
        }
    }

    private void finishViewLoad(long sequence, ViewDefinition def, LoadedView loaded,
                                List<String> previousLabels, boolean preserveFiltersSorts,
                                boolean fallbackToTableOnFailure, TableMeta oldMeta, FilterSet oldFilters,
                                SortState oldSorts) {
        if (disposed) {
            if (loaded != null && loaded.view() != null) {
                loaded.view().close();
            }
            return;
        }
        if (sequence != viewLoadSequence) {
            if (loaded != null && loaded.view() != null) {
                loaded.view().close();
            }
            return;
        }
        viewLoadFuture = null;
        if (loaded == null || loaded.view() == null || loaded.error() != null) {
            if (loaded == null) {
                // Cancelled by a lifecycle operation: retry once the lifecycle busy state clears
                // (and onWorkspaceSaved/refreshTabsAfterLifecycle may also retry sooner).
                if (context.isLifecycleBusy()) {
                    scheduleViewRetry(sequence, def, previousLabels, preserveFiltersSorts,
                            fallbackToTableOnFailure);
                    return;
                }
                viewLoading = false;
                startViewLoad(def, previousLabels, preserveFiltersSorts, fallbackToTableOnFailure);
                return;
            }
            viewLoading = false;
            String message = loaded.error() == null ? "View could not be loaded" : loaded.error();
            if (fallbackToTableOnFailure) {
                currentView = null;
                loadedViewName = null;
                viewBroken = false;
                selectPickerValue(null);
                activateBaseMode();
                context.status("Default view \"" + def.name() + "\" could not be opened; showing Table: " + message);
                context.showNonModalError("Default view unavailable",
                        "View \"" + def.name() + "\" could not be opened; showing Table instead.\n\n" + message);
            } else {
                showBrokenViewPanel(def, message);
            }
            return;
        }
        viewLoading = false;
        viewSource = loaded.view();
        currentView = viewSource.definition();
        selectPickerValue(currentView);
        loadedViewName = currentView.name();
        meta = viewSource.meta();
        layout = loaded.layout;
        styleRules = loaded.rules == null ? List.of() : loaded.rules;
        FilterSet preservedFilters = FilterSet.empty();
        List<SortKey> preservedSorts = new ArrayList<>();
        if (preserveFiltersSorts && oldMeta != null) {
            for (String columnName : oldFilters.activeColumns()) {
                ColumnMeta oldColumn = oldMeta.column(columnName);
                ColumnMeta newColumn = meta.column(columnName);
                if (oldColumn != null && newColumn != null && oldColumn.category() == newColumn.category()) {
                    preservedFilters = preservedFilters.with(columnName, oldFilters.filter(columnName));
                }
            }
            for (SortKey key : oldSorts.keys()) {
                if (meta.column(key.columnName()) != null) {
                    preservedSorts.add(key);
                }
            }
        }
        if (preserveFiltersSorts) {
            filters = preservedFilters;
            sortState = new SortState(preservedSorts);
            table.getTableHeader().repaint();
        }
        editCoordinator = null;
        model = createModel();
        applyModelToTable();
        centerArea.removeAll();
        centerArea.add(scrollPane, BorderLayout.CENTER);
        centerArea.revalidate();
        centerArea.repaint();
        applyColumnLayout();
        updateColumnInteractionEnabled();
        updateToolbar();
        model.controller().refresh(filters, sortState.keys());
        if (loaded.reconciliation() != null && loaded.reconciliation().changed()) {
            String warning = loaded.reconciliation().warningMessage();
            context.status(warning);
            if (!warning.isBlank()) {
                context.showNonModalError("View columns changed", warning);
            }
            context.workspaceStateChanged();
        } else {
            context.actionsChanged();
        }
        endViewLoadWaitCursor();
    }

    private void endRefreshWaitCursor() {
        if (refreshWaitCursorActive) {
            refreshWaitCursorActive = false;
            context.popWaitCursor();
        }
    }

    private void beginViewLoadWaitCursor() {
        if (!viewLoadWaitCursorActive && !disposed) {
            viewLoadWaitCursorActive = true;
            context.pushWaitCursor();
        }
    }

    private void endViewLoadWaitCursor() {
        if (viewLoadWaitCursorActive) {
            viewLoadWaitCursorActive = false;
            context.popWaitCursor();
        }
    }

    private void showLoadingPanel(String message) {
        JLabel loading = new JLabel(message);
        loading.setBorder(UiSizing.emptyBorder(16, 16, 16, 16));
        loading.setVerticalAlignment(JLabel.TOP);
        centerArea.removeAll();
        centerArea.add(loading, BorderLayout.CENTER);
        centerArea.revalidate();
        centerArea.repaint();
    }

    private void showBrokenViewPanel(ViewDefinition def, String message) {
        viewBroken = true;
        viewBrokenMessage = message == null ? "" : message;
        viewBrokenDefinition = def;
        viewLoading = false;
        endViewLoadWaitCursor();
        viewSource = null;
        editCoordinator = null;
        if (def != null) {
            currentView = def;
            selectPickerValue(def);
        }
        String title = (def == null ? "View" : "View \"" + def.name() + "\"") + " on " + ref.displayName();
        JLabel label = new JLabel("<html><b>" + escapeHtml(title) + "</b><br>Unavailable: "
                + escapeHtml(viewBrokenMessage) + "</html>");
        label.setBorder(UiSizing.emptyBorder(16, 16, 16, 16));
        label.setVerticalAlignment(JLabel.TOP);
        JButton editButton = new JButton("Edit view…");
        editButton.addActionListener(e -> {
            ViewDefinition target = viewBrokenDefinition != null ? viewBrokenDefinition
                    : (currentView != null ? currentView : workspace.findView(ref, selectedViewName()));
            if (target != null) {
                ViewBuilderDialog.showEdit(panel, context, ref, target, () -> reloadAfterViewEdited(target.name()));
            }
        });
        JButton closeButton = new JButton("Close Tab");
        closeButton.addActionListener(e -> {
            net.weichware.jtable.app.MainWindow window = context.window();
            if (window != null) {
                window.closeTab(TableTab.this);
            } else {
                dispose();
            }
        });
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        actions.add(editButton);
        actions.add(closeButton);
        JPanel brokenPanel = new JPanel(new BorderLayout());
        brokenPanel.add(label, BorderLayout.CENTER);
        brokenPanel.add(actions, BorderLayout.SOUTH);
        centerArea.removeAll();
        centerArea.add(brokenPanel, BorderLayout.CENTER);
        centerArea.revalidate();
        centerArea.repaint();
        updateColumnInteractionEnabled();
        updateToolbar();
        context.status("View \"" + (def == null ? "" : def.name()) + "\" is unavailable: " + viewBrokenMessage);
    }

    private void reloadAfterViewEdited(String editedName) {
        if (disposed || resultSource != null) {
            return;
        }
        refreshViewsMetadataInternal(editedName, true);
    }

    /** Refreshes the view picker after manager/builder changes and reloads the active view. */
    public void refreshViewsAfterMetadataChange() {
        if (disposed || resultSource != null) {
            return;
        }
        refreshViewsMetadataInternal(null, true);
    }

    private void refreshViewsMetadataInternal(String editedName, boolean reloadChangedView) {
        try {
            views = workspace.listViews(ref);
        } catch (RuntimeException e) {
            return;
        }
        ViewDefinition selected = currentView;
        rebuildViewPicker(selected == null ? null : selected.name());
        if (selected == null) {
            selectPickerValue(null);
            return;
        }
        ViewDefinition updated = findView(selected.name());
        if (updated == null) {
            // The active view was deleted: fall back to the base table with temporary state reset.
            currentView = null;
            selectPickerValue(null);
            filters = FilterSet.empty();
            sortState = SortState.empty();
            table.getTableHeader().repaint();
            cancelPendingViewLoad();
            closeViewSource();
            viewLoading = false;
            viewBroken = false;
            viewBrokenMessage = "";
            viewBrokenDefinition = null;
            loadedViewName = null;
            activateBaseMode();
            return;
        }
        boolean definitionChanged = !updated.sqlText().equals(selected.sqlText())
                || !updated.sourceMode().equals(selected.sourceMode())
                || !java.util.Objects.equals(updated.builderJson(), selected.builderJson());
        currentView = updated;
        selectPickerValue(updated);
        if (reloadChangedView && (definitionChanged || viewBroken || editedName != null && editedName.equals(updated.name()))) {
            List<String> oldLabels = loadedViewName != null && loadedViewName.equals(updated.name())
                    ? meta.columns().stream().map(ColumnMeta::name).toList() : null;
            if (!hasPendingEditWork()) {
                cancelPendingViewLoad();
                closeViewSource();
                startViewLoad(updated, oldLabels, true, false);
            }
        }
    }

    private List<StyleRule> loadEffectiveRules(String scope, String ownerId) {
        try {
            return workspace.effectiveStyleRules(scope, ownerId);
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private String activeStyleScope() {
        if (resultSource != null) {
            return StyleRuleValidator.SCOPE_DEFAULT;
        }
        return currentView != null ? StyleRuleValidator.SCOPE_VIEW : StyleRuleValidator.SCOPE_TABLE;
    }

    private String activeStyleOwnerId() {
        if (resultSource != null) {
            return StyleRuleValidator.DEFAULT_OWNER_ID;
        }
        return currentView != null ? FileSettings.viewOwner(ref, currentView.name())
                : FileSettings.tableOwner(ref);
    }

    public boolean isStyleRulesEditable() {
        return resultSource == null && !broken && !viewBroken && !viewLoading && !disposed;
    }

    /** Own rule list for the active owner (empty means the DEFAULT rule list is inherited). */
    public List<StyleRule> ownStyleRules() {
        if (resultSource != null) {
            return List.of();
        }
        try {
            return workspace.ownStyleRules(activeStyleScope(), activeStyleOwnerId());
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    public String styleOwnerScope() {
        return activeStyleScope();
    }

    public String styleOwnerId() {
        return activeStyleOwnerId();
    }

    /** Validates, persists and applies conditional style rules for the active table/view owner. */
    public List<String> saveStyleRules(List<StyleRule> rules) {
        if (!isStyleRulesEditable()) {
            return List.of("Conditional styles can be edited only for available tables and views");
        }
        List<String> errors = StyleRuleValidator.validate(rules, meta, layout, formats);
        if (!errors.isEmpty()) {
            return errors;
        }
        String scope = activeStyleScope();
        String ownerId = activeStyleOwnerId();
        workspace.replaceStyleRules(scope, ownerId, rules);
        styleRules = loadEffectiveRules(scope, ownerId);
        table.repaint();
        context.status("Conditional style rules saved");
        context.workspaceStateChanged();
        return List.of();
    }

    /** Column name of the current cell/column selection (or the first column). */
    public String selectedColumnName() {
        int viewCol = activeViewColumn();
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
        if (currentView != null) {
            markViewBrokenAfterSql(message);
        } else {
            markBroken(message);
        }
    }

    public void markViewBrokenAfterSql(String message) {
        if (disposed) {
            return;
        }
        cancelColumnFit();
        cancelPendingViewLoad();
        closeViewSource();
        endRefreshWaitCursor();
        if (model != null) {
            model.close();
        }
        applyModelToTable();
        showBrokenViewPanel(currentView, message);
    }

    /** True when the active tab content can be exported right now. */
    private int activeRow() {
        if (activeRow >= 0 && activeRow < table.getRowCount() && table.isRowSelected(activeRow)) {
            return activeRow;
        }
        int lead = table.getSelectionModel().getLeadSelectionIndex();
        if (lead >= 0 && lead < table.getRowCount() && table.isRowSelected(lead)) {
            return lead;
        }
        int[] selected = table.getSelectedRows();
        return selected.length == 0 ? -1 : selected[selected.length - 1];
    }

    private int activeViewColumn() {
        int selectedColumn = table.getSelectedColumn();
        if (selectedColumn >= 0 && selectedColumn < table.getColumnCount()) {
            activeViewColumn = selectedColumn;
            return selectedColumn;
        }
        if (activeViewColumn >= 0 && activeViewColumn < table.getColumnCount()) {
            return activeViewColumn;
        }
        int requested = table.activeColumn();
        if (requested >= 0 && requested < table.getColumnCount()) {
            return requested;
        }
        return table.getColumnCount() > 0 ? 0 : -1;
    }

    private void moveEditAfterCommit(int rowDelta, int columnDelta) {
        SwingUtilities.invokeLater(() -> {
            if (disposed || broken || viewBroken || viewLoading || context.isLifecycleBusy()) {
                return;
            }
            int rowCount = table.getRowCount();
            int columnCount = table.getColumnCount();
            if (rowCount <= 0 || columnCount <= 0) {
                return;
            }
            int row = activeRow();
            int viewColumn = activeViewColumn();
            if (row < 0 || viewColumn < 0) {
                return;
            }
            if (columnDelta != 0) {
                int nextColumn = viewColumn + columnDelta;
                if (nextColumn >= columnCount) {
                    nextColumn = 0;
                    row = Math.min(rowCount - 1, row + 1);
                } else if (nextColumn < 0) {
                    nextColumn = columnCount - 1;
                    row = Math.max(0, row - 1);
                }
                viewColumn = nextColumn;
            } else if (rowDelta != 0) {
                int nextRow = row + rowDelta;
                if (nextRow < 0 || nextRow >= rowCount) {
                    table.requestFocusInWindow();
                    return;
                }
                row = nextRow;
            }
            focusCell(row, viewColumn, true);
        });
    }

    private void focusCell(int row, int viewColumn, boolean startEditing) {
        if (row < 0 || row >= table.getRowCount() || viewColumn < 0
                || viewColumn >= table.getColumnCount()) {
            return;
        }
        table.changeSelection(row, viewColumn, false, false);
        activeRow = row;
        activeViewColumn = viewColumn;
        java.awt.Rectangle cell = table.getCellRect(row, viewColumn, true);
        if (cell != null) {
            table.scrollRectToVisible(cell);
        }
        if (startEditing && !table.isEditing() && model.isCellEditable(row,
                table.convertColumnIndexToModel(viewColumn)) && table.editCellAt(row, viewColumn)) {
            Component editor = table.getEditorComponent();
            if (editor != null) {
                editor.requestFocusInWindow();
            }
        } else {
            table.requestFocusInWindow();
        }
    }

    /** Copy of the selected display row indices (ascending), for selection-only export. */
    public int[] selectedDisplayRows() {
        return table.getSelectedRows();
    }

    public boolean hasSelectedRows() {
        return table.getSelectedRowCount() > 0;
    }

    public boolean canExport() {
        if (disposed || broken || viewBroken || viewLoading) {
            return false;
        }
        if (currentView != null) {
            return viewSource != null && !viewSource.isClosed();
        }
        if (resultSource != null) {
            return !resultSource.isClosed();
        }
        return source != null;
    }

    /**
     * Builds an export source for the active tab. For base tables {@code currentState}
     * selects the current header filters/sorts (vs raw table data in default identity
     * order); for views/results it selects outer header filters/sorts vs original order.
     */
    public ExportSource exportSource(boolean currentState) {
        if (!canExport()) {
            throw new IllegalStateException(isViewBroken() ? viewErrorMessage()
                    : (isBroken() ? "Table is unavailable" : "Nothing is loaded to export"));
        }
        FilterSet effectiveFilters = currentState ? filters : FilterSet.empty();
        List<SortKey> effectiveSorts = currentState ? sortState.keys() : List.of();
        if (resultSource != null) {
            return ExportSource.materialized(resultSource, effectiveFilters, effectiveSorts);
        }
        if (currentView != null) {
            return ExportSource.materialized(viewSource.materialized(), effectiveFilters, effectiveSorts);
        }
        return ExportSource.baseTable(workspace, meta, effectiveFilters, effectiveSorts);
    }

    public boolean hasActiveFiltersOrSort() {
        return !filters.isEmpty() || !sortState.keys().isEmpty();
    }

    public boolean isEditableSource() {
        return resultSource == null && currentView == null && !broken && !viewBroken && !viewLoading && !disposed;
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
        if (viewBroken) {
            return "<html><b>View \"" + escapeHtml(currentView == null ? "" : currentView.name())
                    + "\" on " + escapeHtml(ref.displayName()) + "</b><br>Unavailable: "
                    + escapeHtml(viewBrokenMessage) + "</html>";
        }
        if (viewLoading && (meta == null || model == null)) {
            return "Loading view…";
        }
        int viewCol = activeViewColumn();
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
        } else if (currentView != null) {
            sb.append("<b>View: ").append(escapeHtml(currentView.name())).append("</b> on ")
                    .append(escapeHtml(ref.displayName())).append(" (read-only)<br>");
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
        } else if (currentView != null) {
            sb.append("<br>Editable: no (read-only view)");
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
        if (currentView != null) {
            return ref.displayName() + " — " + currentView.name();
        }
        return ref.displayName();
    }

    private static String messageOf(Throwable error) {
        Throwable current = error;
        while (current != null && current.getCause() != null
                && (current.getMessage() == null || current.getMessage().isBlank())) {
            current = current.getCause();
        }
        if (current == null) {
            return "Unknown error";
        }
        return current.getMessage() == null || current.getMessage().isBlank()
                ? current.getClass().getSimpleName() : current.getMessage();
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
            openFilterForColumn(viewColumn);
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
        if (broken || viewBroken || viewLoading) {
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

    private String readOnlyMessage() {
        if (resultSource != null) {
            return "This result is read-only";
        }
        if (currentView != null) {
            return "This view is read-only";
        }
        return null;
    }

    private void startEditingSelectedCell() {
        String readOnly = readOnlyMessage();
        if (readOnly != null) {
            context.status(readOnly);
            return;
        }
        if (context.isLifecycleBusy() || table.isEditing()) {
            return;
        }
        int row = activeRow();
        int viewColumn = activeViewColumn();
        if (row < 0 || viewColumn < 0) {
            if (table.getRowCount() > 0 && table.getColumnCount() > 0) {
                row = 0;
                viewColumn = 0;
                table.changeSelection(row, viewColumn, false, false);
                activeRow = row;
                activeViewColumn = viewColumn;
            } else {
                return;
            }
        }
        int modelColumn = table.convertColumnIndexToModel(viewColumn);
        if (model.isCellEditable(row, modelColumn)) {
            if (table.editCellAt(row, viewColumn)) {
                activeRow = row;
                activeViewColumn = viewColumn;
                Component editor = table.getEditorComponent();
                if (editor != null) {
                    editor.requestFocusInWindow();
                }
            }
        }
    }

    private void commitCellEdit(RowIdentity identity, String columnName, Object value) {
        if (disposed || resultSource != null || currentView != null) {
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
        String readOnly = readOnlyMessage();
        if (readOnly != null) {
            context.status(readOnly + "; cannot set NULL");
            return;
        }
        if (context.isLifecycleBusy() || pendingOperations > 0 || editCoordinator == null) {
            return;
        }
        int row = activeRow();
        int viewColumn = activeViewColumn();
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
        String readOnly = readOnlyMessage();
        if (readOnly != null) {
            context.status(readOnly);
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
        String readOnly = readOnlyMessage();
        if (readOnly != null) {
            context.status(readOnly + "; rows cannot be deleted");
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
        if (!e.isPopupTrigger() || contextMenu.isVisible()) {
            return;
        }
        int row = table.rowAtPoint(e.getPoint());
        int viewCol = table.columnAtPoint(e.getPoint());
        if (row >= 0 && viewCol >= 0) {
            if (!table.isRowSelected(row)) {
                table.changeSelection(row, viewCol, false, false);
            }
            activeRow = row;
            activeViewColumn = viewCol;
            lastContextClick = new ContextClick(row, viewCol);
        } else {
            lastContextClick = null;
        }
    }

    private void preparePopupForLocation(Component invoker, int x, int y) {
        if (!(invoker instanceof JTable)) {
            return;
        }
        boolean mousePopup = pointerAt(invoker, x, y);
        if (!mousePopup) {
            return;
        }
        int row = table.rowAtPoint(new Point(x, y));
        int viewCol = table.columnAtPoint(new Point(x, y));
        if (row >= 0 && viewCol >= 0) {
            if (!table.isRowSelected(row)) {
                table.changeSelection(row, viewCol, false, false);
            }
            activeRow = row;
            activeViewColumn = viewCol;
            lastContextClick = new ContextClick(row, viewCol);
            contextPopupMouseRow = row;
            contextPopupMouseColumn = viewCol;
            suppressContextSelectionFallback = false;
        } else {
            lastContextClick = null;
            contextPopupMouseRow = -1;
            contextPopupMouseColumn = -1;
            suppressContextSelectionFallback = true;
        }
    }

    private static boolean pointerAt(Component invoker, int x, int y) {
        try {
            Point pointer = java.awt.MouseInfo.getPointerInfo().getLocation();
            Point origin = invoker.getLocationOnScreen();
            return Math.abs(pointer.x - (origin.x + x)) <= 2
                    && Math.abs(pointer.y - (origin.y + y)) <= 2;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private void populateContextMenu(JPopupMenu menu) {
        menu.removeAll();
        int row;
        int viewCol;
        if (suppressContextSelectionFallback) {
            row = -1;
            viewCol = -1;
        } else if (contextPopupMouseRow >= 0 && contextPopupMouseColumn >= 0) {
            row = contextPopupMouseRow;
            viewCol = contextPopupMouseColumn;
        } else {
            row = table.getSelectedRow();
            viewCol = activeViewColumn();
            if (viewCol < 0) {
                viewCol = table.getSelectedColumn();
            }
        }
        contextPopupMouseRow = -1;
        contextPopupMouseColumn = -1;
        boolean allowFallback = !suppressContextSelectionFallback;
        suppressContextSelectionFallback = false;
        if (allowFallback && (lastContextClick == null
                || lastContextClick.row != row
                || lastContextClick.viewColumn != viewCol
                || !table.isRowSelected(row))) {
            if (row >= 0 && viewCol >= 0 && table.isRowSelected(row)) {
                lastContextClick = new ContextClick(row, viewCol);
                activeRow = row;
                activeViewColumn = viewCol;
            } else {
                lastContextClick = null;
            }
        }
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
                activeRow = lastContextClick.row;
                activeViewColumn = lastContextClick.viewColumn;
                setSelectedCellNull();
            }
        });
        menu.add(setNull);
        menu.addSeparator();
        JMenuItem filter = new JMenuItem("Filter Column…");
        filter.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN,
                java.awt.event.InputEvent.ALT_DOWN_MASK));
        final int filterViewColumn = viewCol;
        filter.setEnabled(!blockedByLifecycleOrPending() && !broken
                && filterViewColumn >= 0 && filterViewColumn < table.getColumnCount());
        filter.addActionListener(e2 -> openFilterForColumn(filterViewColumn));
        menu.add(filter);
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
        if (resultSource == null) {
            menu.addSeparator();
            JMenuItem compareWithItem = new JMenuItem("Compare with…");
            compareWithItem.addActionListener(e2 -> {
                if (!context.isLifecycleBusy() && context.window() != null) {
                    context.window().openCompareWith(ref(), currentView == null ? null : currentView.name());
                }
            });
            menu.add(compareWithItem);
        }
        menu.revalidate();
    }

    private boolean canSetNullForContext() {
        if (!isEditableSource() || lastContextClick == null || context.isLifecycleBusy()) {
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
        if (column == null) {
            return formats;
        }
        if (cachedColumnFormatsLayout != layout || cachedColumnFormatsBase != formats) {
            cachedColumnFormatsLayout = layout;
            cachedColumnFormatsBase = formats;
            cachedColumnFormats.clear();
        }
        return cachedColumnFormats.computeIfAbsent(column.name(), name -> layout.formatsFor(column, formats));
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
                int logicalWidth = Math.max(ColumnDisplay.MIN_WIDTH,
                        Math.min(ColumnDisplay.MAX_WIDTH, display.width()));
                int width = viewWidth(logicalWidth);
                TableColumn column = new TableColumn(modelIndex, width);
                column.setHeaderValue(display.label());
                column.setMinWidth(viewWidth(ColumnDisplay.MIN_WIDTH));
                column.setMaxWidth(viewWidth(ColumnDisplay.MAX_WIDTH));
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

    private int viewWidth(int logicalWidth) {
        return UiSizing.px(logicalWidth);
    }

    private int logicalColumnWidth(int viewWidth) {
        return UiSizing.logicalPixels(viewWidth);
    }

    /** Rescales interactive column widths without rebuilding columns or losing selection. */
    private void refreshZoomSizes() {
        if (disposed) {
            return;
        }
        updatingColumns = true;
        try {
            javax.swing.table.TableColumnModel columnModel = table.getColumnModel();
            for (int i = 0; i < columnModel.getColumnCount(); i++) {
                TableColumn column = columnModel.getColumn(i);
                int modelIndex = column.getModelIndex();
                if (modelIndex < 0 || modelIndex >= meta.columns().size()) {
                    continue;
                }
                ColumnDisplay display = layout.display(meta.columns().get(modelIndex).name());
                int logicalWidth = Math.max(ColumnDisplay.MIN_WIDTH,
                        Math.min(ColumnDisplay.MAX_WIDTH, display.width()));
                int width = viewWidth(logicalWidth);
                column.setMinWidth(viewWidth(ColumnDisplay.MIN_WIDTH));
                column.setMaxWidth(viewWidth(ColumnDisplay.MAX_WIDTH));
                column.setWidth(width);
                column.setPreferredWidth(width);
            }
            table.getTableHeader().resizeAndRepaint();
            table.revalidate();
            table.repaint();
        } finally {
            updatingColumns = false;
        }
    }

    /**
     * Samples the current grid content in the background and sizes columns to fit their
     * formatted cells and headers. Visible widths are applied in place and persisted for
     * tables and views.
     */
    private void fitColumnWidths() {
        if (disposed || context.isLifecycleBusy() || broken || viewBroken || viewLoading || columnFitRunning) {
            return;
        }
        GridDataController controller = model.controller();
        if (controller.isClosed() || !controller.isReady() || controller.isLoading()) {
            return;
        }
        TableMeta capturedMeta = meta;
        ColumnDisplayLayout capturedLayout = layout;
        DisplayFormats capturedFormats = formats;
        SortState capturedSorts = sortState;
        long capturedToken = controller.contentToken();
        Font cellFont = table.getFont();
        Font headerFont = table.getTableHeader().getFont();
        FontMetrics cellMetrics = table.getFontMetrics(cellFont);
        FontMetrics headerMetrics = table.getTableHeader().getFontMetrics(headerFont);
        QueryCancel cancel = new QueryCancel();
        long sequence = ++columnFitSequence;
        columnFitCancel = cancel;
        columnFitRunning = true;
        beginColumnFitWaitCursor();
        updateToolbar();
        context.status("Calculating optimal column widths…");
        try {
            columnFitFuture = workspace.submitFetch(() -> {
                try {
                    Object[][] sample = controller.fetchSampleRows(capturedToken,
                            GridTuning.COLUMN_WIDTH_SAMPLE_ROWS, cancel);
                    int[] widths = ColumnWidthOptimizer.optimalLogicalWidths(capturedMeta, capturedLayout,
                            capturedFormats, capturedSorts, sample, cellMetrics, headerMetrics);
                    SwingUtilities.invokeLater(() -> finishColumnFit(sequence, controller, capturedToken,
                            capturedMeta, widths, sample.length));
                } catch (CancellationException e) {
                    SwingUtilities.invokeLater(() -> columnFitCancelled(sequence));
                } catch (Throwable e) {
                    String message = messageOf(e);
                    SwingUtilities.invokeLater(() -> failColumnFit(sequence, message));
                }
                return null;
            });
        } catch (RuntimeException e) {
            failColumnFit(sequence, messageOf(e));
        }
    }

    private void finishColumnFit(long sequence, GridDataController controller, long contentToken,
                                 TableMeta expectedMeta, int[] widths, int sampledRows) {
        if (sequence != columnFitSequence) {
            return;
        }
        clearColumnFitState();
        if (disposed || broken || viewBroken || viewLoading || meta != expectedMeta
                || model == null || model.controller() != controller
                || !controller.isCurrentContent(contentToken)) {
            updateToolbar();
            return;
        }
        List<ColumnDisplay> displays = new ArrayList<>();
        List<String> changedColumns = new ArrayList<>();
        for (ColumnDisplay display : layout.displays()) {
            int modelIndex = meta.columnIndex(display.columnName());
            int width = modelIndex >= 0 && modelIndex < widths.length ? widths[modelIndex] : display.width();
            if (width != display.width()) {
                changedColumns.add(display.columnName());
            }
            displays.add(new ColumnDisplay(display.columnName(), display.label(), display.visible(),
                    display.order(), width, display.alignment(), display.formatOverride()));
        }
        if (changedColumns.isEmpty()) {
            context.status("Column widths already fit the current content");
            updateToolbar();
            return;
        }
        layout = new ColumnDisplayLayout(meta, displays);
        table.putClientProperty(CLIENT_PROP_LAYOUT, layout);
        updatingColumns = true;
        try {
            javax.swing.table.TableColumnModel columnModel = table.getColumnModel();
            for (int i = 0; i < columnModel.getColumnCount(); i++) {
                TableColumn column = columnModel.getColumn(i);
                int modelIndex = column.getModelIndex();
                if (modelIndex < 0 || modelIndex >= meta.columns().size()) {
                    continue;
                }
                int width = viewWidth(layout.display(meta.columns().get(modelIndex).name()).width());
                column.setMinWidth(viewWidth(ColumnDisplay.MIN_WIDTH));
                column.setMaxWidth(viewWidth(ColumnDisplay.MAX_WIDTH));
                column.setWidth(width);
                column.setPreferredWidth(width);
            }
        } finally {
            updatingColumns = false;
        }
        table.getTableHeader().resizeAndRepaint();
        table.revalidate();
        table.repaint();

        boolean persisted = true;
        if (isDisplaySettingsEditable()) {
            for (String columnName : changedColumns) {
                queueColumnSetting(columnName, FileSettings.KEY_WIDTH,
                        Integer.toString(layout.display(columnName).width()));
            }
            persisted = flushColumnPersistence();
        }
        String message = sampledRows > 0
                ? "Column widths fitted from " + sampledRows + " sampled row(s)"
                : "Column widths fitted from headers";
        context.status(persisted ? message : message + "; layout could not be saved");
        updateToolbar();
    }

    private void columnFitCancelled(long sequence) {
        if (sequence != columnFitSequence) {
            return;
        }
        clearColumnFitState();
        if (!disposed) {
            updateToolbar();
        }
    }

    private void failColumnFit(long sequence, String message) {
        if (sequence != columnFitSequence) {
            return;
        }
        clearColumnFitState();
        if (!disposed) {
            context.status("Could not calculate column widths: " + message);
            updateToolbar();
        }
    }

    private void cancelColumnFit() {
        if (!columnFitRunning && columnFitFuture == null && columnFitCancel == null) {
            return;
        }
        columnFitSequence++;
        if (columnFitCancel != null) {
            columnFitCancel.cancel();
        }
        if (columnFitFuture != null) {
            columnFitFuture.cancel(false);
        }
        clearColumnFitState();
    }

    private void clearColumnFitState() {
        columnFitFuture = null;
        columnFitCancel = null;
        columnFitRunning = false;
        endColumnFitWaitCursor();
    }

    private void beginColumnFitWaitCursor() {
        if (!columnFitWaitCursorActive && !disposed) {
            columnFitWaitCursorActive = true;
            context.pushWaitCursor();
        }
    }

    private void endColumnFitWaitCursor() {
        if (columnFitWaitCursorActive) {
            columnFitWaitCursorActive = false;
            context.popWaitCursor();
        }
    }

    private void onColumnWidthChanged(TableColumn column) {
        if (updatingColumns || disposed || broken || viewBroken || viewLoading || columnPersistTimer == null) {
            return;
        }
        int modelIndex = column.getModelIndex();
        if (modelIndex < 0 || modelIndex >= meta.columns().size()) {
            return;
        }
        String columnName = meta.columns().get(modelIndex).name();
        if (context.isLifecycleBusy()) {
            int revertWidth = viewWidth(layout.display(columnName).width());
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
                Math.min(ColumnDisplay.MAX_WIDTH, logicalColumnWidth(column.getWidth())));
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
        if (updatingColumns || disposed || broken || viewBroken || viewLoading || resultSource != null
                || context.isLifecycleBusy()) {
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
        if (wasEmpty) {
            pendingColumnViewName = currentView == null ? null : currentView.name();
        }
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
            pendingColumnViewName = null;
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
            if (pendingColumnViewName != null) {
                workspace.updateViewColumnSettings(ref, pendingColumnViewName, changes);
            } else {
                workspace.updateColumnSettings(ref, changes);
            }
            pendingColumnSettings.clear();
            pendingColumnViewName = null;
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
        pendingColumnViewName = null;
        if (columnPersistTimer != null) {
            columnPersistTimer.stop();
        }
        String viewName = currentView == null ? null : currentView.name();
        if (viewName != null) {
            workspace.updateViewColumnSettings(ref, viewName, updates);
            layout = workspace.loadViewColumnLayout(ref, viewName, meta);
        } else {
            workspace.updateColumnSettings(ref, updates);
            layout = workspace.loadColumnLayout(ref, meta);
        }
        applyColumnLayout();
        updateToolbar();
        context.workspaceStateChanged();
        context.status("Column display settings saved");
        return List.of();
    }

    /**
     * Validates and persists column display settings together with owner conditional style
     * rules in one transaction. Both are validated against the prospective new layout before
     * anything is written, so invalid style rules never leave column settings partially saved.
     */
    public List<String> saveDisplayAndStyleSettings(List<ColumnDisplay> displays, List<StyleRule> rules) {
        if (!isDisplaySettingsEditable() || !isStyleRulesEditable()) {
            return List.of("This tab does not support display settings");
        }
        List<String> errors = new ArrayList<>(validateDisplaySettings(displays));
        List<ColumnDisplay> nonNull = new ArrayList<>();
        if (displays != null) {
            for (ColumnDisplay display : displays) {
                if (display == null) {
                    continue;
                }
                nonNull.add(display);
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
        ColumnDisplayLayout prospective = new ColumnDisplayLayout(meta, nonNull);
        List<String> styleErrors = StyleRuleValidator.validate(rules, meta, prospective, formats);
        if (!styleErrors.isEmpty()) {
            return styleErrors;
        }
        Map<String, Map<String, String>> updates = new LinkedHashMap<>();
        for (ColumnDisplay display : nonNull) {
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
        pendingColumnViewName = null;
        if (columnPersistTimer != null) {
            columnPersistTimer.stop();
        }
        String viewName = currentView == null ? null : currentView.name();
        String scope = activeStyleScope();
        String ownerId = activeStyleOwnerId();
        workspace.updateColumnSettingsAndStyleRules(ref, viewName, updates, scope, ownerId, rules);
        if (viewName != null) {
            layout = workspace.loadViewColumnLayout(ref, viewName, meta);
        } else {
            layout = workspace.loadColumnLayout(ref, meta);
        }
        styleRules = loadEffectiveRules(scope, ownerId);
        applyColumnLayout();
        updateToolbar();
        context.workspaceStateChanged();
        context.status("Display settings and conditional styles saved");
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
        private static final javax.swing.border.Border CELL_BORDER = UiSizing.emptyBorder(0, 4, 0, 4);
        private Font cachedFontBase;
        private Font cachedFontPlain;
        private Font cachedFontBold;
        private Font cachedFontItalic;
        private Font cachedFontBoldItalic;

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                       boolean hasFocus, int row, int viewColumn) {
            int modelColumn = table.convertColumnIndexToModel(viewColumn);
            ColumnMeta column = modelColumn >= 0 && modelColumn < meta.columns().size()
                    ? meta.columns().get(modelColumn) : null;
            Object actual = value;
            if (actual == null && column != null) {
                actual = model.getValueAt(row, modelColumn);
            }
            boolean pending = column != null && model.isPending(row, modelColumn);
            DisplayFormats columnFormats = formatsForColumn(column);
            ColumnDisplay display = column == null ? null : layout.display(column.name());
            String text = TypeConverter.formatForDisplay(actual, column, columnFormats);
            if (pending) {
                text = text + " …";
            }
            setText(text);
            setOpaque(true);
            setHorizontalAlignment(alignmentFor(display, column));
            int fontStyle = pending ? Font.ITALIC : Font.PLAIN;
            boolean rowSelected = isSelected || table.isRowSelected(row);
            Color bg = rowSelected ? table.getSelectionBackground() : table.getBackground();
            Color fg = rowSelected ? table.getSelectionForeground() : table.getForeground();
            if (pending) {
                bg = mix(bg, UIManager.getColor("Component.accentColor") != null
                        ? UIManager.getColor("Component.accentColor") : ThemeColors.linkForeground());
            }
            if (column != null && !styleRules.isEmpty()) {
                StyleRuleEvaluator.Result style = StyleRuleEvaluator.evaluate(styleRules, column,
                        display == null ? column.name() : display.label(), actual, columnFormats);
                if (style.fgArgb() != null) {
                    fg = new Color(style.fgArgb(), true);
                }
                if (style.bgArgb() != null) {
                    bg = new Color(style.bgArgb(), true);
                }
                if (style.bold() != null) {
                    fontStyle = style.bold() ? (fontStyle | Font.BOLD) : (fontStyle & ~Font.BOLD);
                }
                if (style.italic() != null) {
                    fontStyle = style.italic() ? (fontStyle | Font.ITALIC) : (fontStyle & ~Font.ITALIC);
                }
            }
            setFont(fontFor(table.getFont(), fontStyle));
            setBackground(bg);
            setForeground(fg);
            setBorder(CELL_BORDER);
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

        private Font fontFor(Font base, int style) {
            if (base == null) {
                return null;
            }
            if (!base.equals(cachedFontBase)) {
                cachedFontBase = base;
                cachedFontPlain = base.deriveFont(Font.PLAIN);
                cachedFontBold = base.deriveFont(Font.BOLD);
                cachedFontItalic = base.deriveFont(Font.ITALIC);
                cachedFontBoldItalic = base.deriveFont(Font.BOLD | Font.ITALIC);
            }
            return switch (style) {
                case Font.BOLD -> cachedFontBold;
                case Font.ITALIC -> cachedFontItalic;
                case Font.BOLD | Font.ITALIC -> cachedFontBoldItalic;
                default -> cachedFontPlain;
            };
        }

        private int alignmentFor(ColumnDisplay display, ColumnMeta column) {
            if (column == null || display == null) {
                return JLabel.LEFT;
            }
            ColumnDisplay.Alignment alignment = display.effectiveAlignment(column);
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
            if (!disposed && !refreshWaitCursorActive) {
                refreshWaitCursorActive = true;
                context.pushWaitCursor();
            }
            context.tableStateChanged(TableTab.this, true, 0, null);
        }

        @Override
        public void onRefreshComplete(int rowCount, String error) {
            endRefreshWaitCursor();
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
            context.dataChanged();
            if (!scrollToTopOnRefresh) {
                captureScrollRow();
            }
            model.controller().refresh(filters, sortState.keys());
            updateToolbar();
        }

        @Override
        public void onCellUpdated(RowIdentity identity, String columnName, Object value, boolean updated,
                                  boolean rowVisible, boolean rowMissing, String errorMessage) {
            onCellUpdated(identity, columnName, value, updated, rowVisible, rowMissing, errorMessage, -1);
        }

        @Override
        public void onCellUpdated(RowIdentity identity, String columnName, Object value, boolean updated,
                                  boolean rowVisible, boolean rowMissing, String errorMessage,
                                  long workspaceGeneration) {
            if (disposed || broken) {
                return;
            }
            context.workspaceStateChanged();
            if (updated || rowMissing) {
                context.dataChanged();
            }
            if (updated && !rowMissing && rowVisible && !editAffectsSortOrder(columnName)) {
                if (model.applyCommittedEdit(identity, columnName, value, workspaceGeneration)) {
                    updateToolbar();
                    return;
                }
            }
            if (!updated && !rowMissing) {
                // Failed/rejected edit: pending cleared back to the unchanged cached value.
                updateToolbar();
                return;
            }
            if (!scrollToTopOnRefresh) {
                captureScrollRow();
            }
            model.controller().refresh(filters, sortState.keys());
            updateToolbar();
        }
    }

    /** True when editing the column may reorder rows (user sort or identity/PK tie-breaker). */
    private boolean editAffectsSortOrder(String columnName) {
        for (SqlQueryBuilder.OrderTerm term : SqlQueryBuilder.effectiveOrder(meta, sortState.keys())) {
            if (term.columnName().equals(columnName)) {
                return true;
            }
        }
        return false;
    }

    private void showPivotMenu() {
        JPopupMenu popup = new JPopupMenu();
        TableRef currentRef = ref();
        String sourceView = currentView == null ? null : currentView.name();
        JMenuItem newItem = new JMenuItem("New Pivot…");
        newItem.addActionListener(e -> context.openNewPivot(currentRef, sourceView));
        popup.add(newItem);
        JMenuItem manageItem = new JMenuItem("Manage Pivots…");
        manageItem.addActionListener(e -> net.weichware.jtable.pivot.PivotManagerDialog.show(panel, context,
                currentRef, sourceView));
        popup.add(manageItem);
        popup.addSeparator();
        try {
            java.util.List<net.weichware.jtable.pivot.PivotDefinition> pivots =
                    net.weichware.jtable.pivot.PivotService.list(workspace, currentRef);
            boolean any = false;
            for (net.weichware.jtable.pivot.PivotDefinition pivot : pivots) {
                if (!java.util.Objects.equals(pivot.sourceView(), sourceView)) {
                    continue;
                }
                any = true;
                JMenuItem item = new JMenuItem(pivot.name());
                item.addActionListener(e -> context.openPivot(currentRef, pivot.name()));
                popup.add(item);
            }
            if (!any) {
                JMenuItem empty = new JMenuItem(sourceView == null ? "No saved pivots for this table"
                        : "No saved pivots for this view");
                empty.setEnabled(false);
                popup.add(empty);
            }
        } catch (RuntimeException ex) {
            JMenuItem error = new JMenuItem("Could not list pivots: " + ex.getMessage());
            error.setEnabled(false);
            popup.add(error);
        }
        popup.show(pivotButton, 0, pivotButton.getHeight());
    }

    private void updateToolbar() {
        if (disposed) {
            return;
        }
        boolean blocked = context.isLifecycleBusy() || pendingOperations > 0 || broken || viewBroken || viewLoading;
        boolean editable = resultSource == null && currentView == null && !broken && !viewBroken && !viewLoading;
        addButton.setEnabled(!blocked && editable && canAddRowStateOnly());
        deleteButton.setEnabled(!blocked && editable && table.getSelectedRowCount() > 0
                && model.controller().isReady());
        clearFiltersButton.setEnabled(!blocked && !filters.isEmpty());
        clearSortButton.setEnabled(!blocked && !sortState.isEmpty());
        fitColumnsButton.setEnabled(!context.isLifecycleBusy() && !columnFitRunning && !blocked
                && model != null && !model.controller().isClosed()
                && model.controller().isReady() && !model.controller().isLoading());
        displaySettingsButton.setEnabled(!context.isLifecycleBusy() && isDisplaySettingsEditable());
        displaySettingsButton.setToolTipText(isDisplaySettingsEditable()
                ? "Edit label, visibility, order, width, alignment, format override and conditional styles"
                : "Display settings apply to tables and views only");
        saveAsViewButton.setVisible(resultSource != null);
        saveAsViewButton.setEnabled(!blocked && resultSource != null && !resultSource.isClosed()
                && resultSource.sqlText() != null && !resultSource.sqlText().isBlank());
        readOnlyLabel.setVisible(resultSource != null || currentView != null);
        if (viewPicker != null) {
            boolean baseTab = resultSource == null;
            viewLabel.setVisible(baseTab);
            viewPicker.setVisible(baseTab);
            viewsButton.setVisible(baseTab);
            pivotButton.setVisible(baseTab);
            viewPicker.setEnabled(baseTab && !context.isLifecycleBusy());
            viewsButton.setEnabled(baseTab && !context.isLifecycleBusy() && !broken);
            pivotButton.setEnabled(baseTab && !context.isLifecycleBusy() && !broken && !viewBroken
                    && !viewLoading);
        }
        StringBuilder info = new StringBuilder();
        if (resultSource != null) {
            info.append("Read-only result");
        } else if (currentView != null) {
            info.append(viewBroken ? "View unavailable" : "View: " + currentView.name());
        }
        if (viewLoading) {
            if (info.length() > 0) {
                info.append("  ");
            }
            info.append("Loading view…");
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
        return editCoordinator != null && model.controller().isReady();
    }

    /** Called after a successful Save when the workspace was reopened and settings reloaded. */
    public void onWorkspaceSaved(DisplayFormats newFormats, TableMeta refreshedMeta) {
        if (disposed || broken) {
            return;
        }
        cancelColumnFit();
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
        if (resultSource != null) {
            layout = ColumnDisplayLayout.defaults(meta, this.formats);
            styleRules = loadEffectiveRules(StyleRuleValidator.SCOPE_DEFAULT,
                    StyleRuleValidator.DEFAULT_OWNER_ID);
            applyColumnLayout();
            updateColumnInteractionEnabled();
            model.clearAllPending();
            model.controller().refresh(filters, sortState.keys());
            table.getTableHeader().repaint();
            updateToolbar();
            return;
        }
        if (currentView != null) {
            try {
                views = workspace.listViews(ref);
            } catch (RuntimeException ignored) {
                // keep previous view list
            }
            ViewDefinition updated = findView(currentView.name());
            if (updated == null) {
                currentView = null;
                selectPickerValue(null);
                viewBroken = false;
                viewBrokenMessage = "";
                viewBrokenDefinition = null;
                loadedViewName = null;
                filters = FilterSet.empty();
                sortState = SortState.empty();
                table.getTableHeader().repaint();
                activateBaseMode();
                return;
            }
            currentView = updated;
            rebuildViewPicker(updated.name());
            List<String> oldLabels = loadedViewName != null && loadedViewName.equals(updated.name()) && meta != null
                    ? meta.columns().stream().map(ColumnMeta::name).toList() : null;
            cancelPendingViewLoad();
            closeViewSource();
            startViewLoad(updated, oldLabels, true, false);
            return;
        }
        styleRules = loadEffectiveRules(StyleRuleValidator.SCOPE_TABLE, FileSettings.tableOwner(ref));
        layout = workspace.loadColumnLayout(ref, meta);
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
        boolean allow = !context.isLifecycleBusy() && !broken && !viewBroken && !viewLoading;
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
        List<ViewDefinition> refreshed = null;
        try {
            refreshed = workspace.listViews(ref);
        } catch (RuntimeException ignored) {
            // use existing view list
        }
        reloadAfterSql(newSource, newLayout, newFormats, refreshed, false, null);
    }

    public void reloadAfterSql(TableSource newSource, ColumnDisplayLayout newLayout, DisplayFormats newFormats,
                               List<ViewDefinition> refreshedViews, boolean tableMissing, String errorMessage) {
        if (disposed || resultSource != null) {
            return;
        }
        cancelColumnFit();
        if (refreshedViews != null) {
            views = List.copyOf(refreshedViews);
            rebuildViewPicker(currentView == null ? null : currentView.name());
        }
        if (newSource == null) {
            String message = errorMessage == null || errorMessage.isBlank()
                    ? "The table no longer exists or its metadata is unavailable." : errorMessage;
            baseUnavailableMessage = message;
            if (currentView != null) {
                cancelPendingViewLoad();
                closeViewSource();
                endRefreshWaitCursor();
                if (model != null) {
                    model.close();
                }
                applyModelToTable();
                showBrokenViewPanel(currentView, message);
            } else {
                markBroken(message);
            }
            return;
        }
        boolean hadPendingColumnSettings = !pendingColumnSettings.isEmpty();
        boolean flushedPending = hadPendingColumnSettings && flushColumnPersistence();
        if (table.isEditing()) {
            table.getCellEditor().cancelCellEditing();
        }
        source = newSource;
        baseUnavailableMessage = null;
        formats = newFormats == null ? DisplayFormats.defaults() : newFormats;
        table.putClientProperty(CLIENT_PROP_FORMATS, formats);
        if (currentView != null) {
            ViewDefinition updated = findView(currentView.name());
            if (updated == null) {
                cancelPendingViewLoad();
                closeViewSource();
                currentView = null;
                viewBroken = false;
                viewBrokenMessage = "";
                viewBrokenDefinition = null;
                loadedViewName = null;
                broken = false;
                brokenMessage = "";
                selectPickerValue(null);
                filters = FilterSet.empty();
                sortState = SortState.empty();
                table.getTableHeader().repaint();
                activateBaseMode();
                return;
            }
            currentView = updated;
            selectPickerValue(updated);
            List<String> oldLabels = loadedViewName != null && loadedViewName.equals(updated.name()) && meta != null
                    ? meta.columns().stream().map(ColumnMeta::name).toList() : null;
            if (!hasPendingEditWork()) {
                cancelPendingViewLoad();
                closeViewSource();
                startViewLoad(updated, oldLabels, true, false);
            }
            return;
        }
        TableMeta oldMeta = meta;
        FilterSet oldFilters = filters;
        SortState oldSorts = sortState;
        VirtualTableModel oldModel = model;
        boolean wasBroken = broken;
        broken = false;
        brokenMessage = "";
        viewBroken = false;
        viewBrokenMessage = "";
        viewBrokenDefinition = null;
        loadedViewName = null;
        meta = newSource.meta();
        if (flushedPending) {
            newLayout = workspace.loadColumnLayout(ref, meta);
        }
        layout = newLayout != null ? newLayout : workspace.loadColumnLayout(ref, meta);
        styleRules = loadEffectiveRules(StyleRuleValidator.SCOPE_TABLE, FileSettings.tableOwner(ref));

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

        endRefreshWaitCursor();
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
        cancelColumnFit();
        stopViewRetryTimer();
        broken = true;
        brokenMessage = message == null ? "" : message;
        viewBroken = false;
        viewLoading = false;
        endViewLoadWaitCursor();
        loadedViewName = null;
        cancelPendingViewLoad();
        closeViewSource();
        if (columnPersistTimer != null) {
            columnPersistTimer.stop();
        }
        pendingColumnSettings.clear();
        pendingColumnViewName = null;
        endRefreshWaitCursor();
        model.close();
        brokenLabel.setText("<html><b>" + escapeHtml(displayTitle()) + "</b><br>Unavailable: "
                + escapeHtml(brokenMessage) + "</html>");
        brokenLabel.setBorder(UiSizing.emptyBorder(16, 16, 16, 16));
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
        cancelColumnFit();
        context.zoom().removeListener(zoomListener);
        if (columnPersistTimer != null) {
            columnPersistTimer.stop();
        }
        pendingColumnSettings.clear();
        pendingColumnViewName = null;
        stopViewRetryTimer();
        cancelPendingViewLoad();
        closeViewSource();
        endViewLoadWaitCursor();
        endRefreshWaitCursor();
        if (resultSource != null) {
            resultSource.close();
        }
        model.close();
    }

}
