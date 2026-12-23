package net.weichware.jtable.pivot;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.app.MainWindow;
import net.weichware.jtable.config.ColumnDisplay;
import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.grid.QueryCancel;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.DisplayFormatValidator;
import net.weichware.jtable.model.StyleRule;
import net.weichware.jtable.model.StyleRuleEvaluator;
import net.weichware.jtable.model.StyleRuleValidator;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.model.TypeConverter;
import net.weichware.jtable.query.ResultMaterializer;
import net.weichware.jtable.storage.Workspace;

import net.weichware.jtable.ui.UiSizing;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.JTableHeader;
import javax.swing.table.TableCellRenderer;
import javax.swing.table.TableColumn;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One open pivot tab: docked field-list editor, live read-only pivot grid with multi-row
 * column headers, subtotal/grand rows, collapse/expand, sorting, TSV copy, drill-down,
 * display settings, export and working-copy live persistence for saved pivots.
 */
public final class PivotTab {

    public record DisplayColumn(int originalIndex, PivotResult.Column column, String key, String label,
                                boolean labelOverridden, List<String> headerLabels, String numberFormat,
                                ColumnDisplay.Alignment alignment, int width, int order,
                                DisplayFormats cellFormats) {
        public DisplayColumn {
            headerLabels = headerLabels == null ? List.of() : List.copyOf(headerLabels);
            numberFormat = numberFormat == null ? "" : numberFormat;
        }
    }

    private final AppContext context;
    private final Workspace workspace;
    private ResolvedSource source;
    private PivotDefinition definition;
    private String pivotName;
    private PivotSpec spec;
    private PivotSpec persistedSpec;
    private List<String> knownColumnKeys = new ArrayList<>();
    private final PivotViewState viewState = new PivotViewState();
    private DisplayFormats formats;
    private PivotDataset lastDataset;
    private volatile PivotResult result;
    private volatile List<DisplayColumn> displayColumns = List.of();
    private ColumnDisplayLayout displayLayout;
    private List<StyleRule> styleRules = List.of();
    private boolean disposed;
    private boolean loading;
    private long querySeq;
    private QueryCancel activeCancel;
    private Future<?> activeFuture;
    private final Timer reloadTimer;
    private PivotSpec pendingSpec;

    private final JPanel panel = new JPanel(new BorderLayout());
    private final JTable table = new JTable();
    private final PivotTableModel tableModel = new PivotTableModel();
    private final JLabel titleLabel = new JLabel();
    private final JLabel statusLabel = new JLabel(" ");
    private final JLabel errorLabel = new JLabel(" ");
    private final JLabel noticeLabel = new JLabel(" ");
    private final JButton refreshButton = new JButton("Refresh");
    private final JButton saveButton = new JButton("Save…");
    private final JButton copyButton = new JButton("Copy");
    private final JButton displaySettingsButton = new JButton("Display settings…");
    private final JButton exportButton = new JButton("Export…");
    private final JComboBox<String> layoutCombo = new JComboBox<>(new String[]{"Tabular", "Compact"});
    private final PivotFieldPanel fieldPanel;
    private final Runnable zoomListener = this::refreshZoomSizes;

    public PivotTab(AppContext context, Workspace workspace, ResolvedSource source, PivotDefinition definition) {
        this.context = context;
        this.workspace = workspace;
        this.source = source;
        this.definition = definition;
        this.pivotName = definition == null ? null : definition.name();
        this.spec = definition == null ? PivotSpec.empty() : definition.spec();
        this.persistedSpec = definition == null ? PivotSpec.empty() : definition.spec();
        this.formats = loadFormats();
        this.result = PivotResult.empty(source.meta(), spec);
        if (definition != null) {
            try {
                knownColumnKeys = workspace.withConnection(c -> PivotMetadata.storedColumnKeys(c,
                        source.table(), definition.name()));
            } catch (RuntimeException e) {
                knownColumnKeys = new ArrayList<>();
            }
        }
        this.reloadTimer = new Timer(250, e -> startQuery());
        this.reloadTimer.setRepeats(false);
        this.fieldPanel = new PivotFieldPanel(workspace, source, spec, formats, this::handleSpecEdited);
        buildUi();
        if (context != null) {
            context.zoom().addListener(zoomListener);
        }
        applyEmptyState();
        if (definition != null && definition.spec().values().isEmpty()) {
            // A saved pivot with broken/empty layout still opens for repair.
            scheduleQuery();
        } else if (definition != null || !spec.values().isEmpty()) {
            scheduleQuery();
        }
    }

    private DisplayFormats loadFormats() {
        try {
            DisplayFormats fromWorkspace = workspace.displayFormats();
            if (fromWorkspace != null) {
                return fromWorkspace;
            }
        } catch (RuntimeException e) {
            // Fall back to the context snapshot while the workspace is busy/closed.
        }
        if (context != null && context.displayFormats() != null) {
            return context.displayFormats();
        }
        return DisplayFormats.defaults();
    }

    public JComponent component() {
        return panel;
    }

    public TableRef tableRef() {
        return source.table();
    }

    public String pivotName() {
        return pivotName;
    }

    public PivotDefinition definition() {
        return definition;
    }

    public PivotSpec spec() {
        return spec;
    }

    public ResolvedSource source() {
        return source;
    }

    public PivotResult result() {
        return result;
    }

    public List<DisplayColumn> visibleColumns() {
        return displayColumns;
    }

    public DisplayFormats formats() {
        return formats;
    }

    PivotViewState viewState() {
        return viewState;
    }

    public String title() {
        if (pivotName != null) {
            return "Pivot: " + pivotName;
        }
        return "New Pivot — " + source.displayName();
    }

    public String tooltip() {
        return "Pivot on " + source.displayName() + " (" + source.meta().columns().size() + " field(s))";
    }

    public void dispose() {
        disposed = true;
        if (context != null) {
            context.zoom().removeListener(zoomListener);
        }
        reloadTimer.stop();
        cancelActive();
    }

    public boolean isDisposed() {
        return disposed;
    }

    public boolean isLoading() {
        return loading;
    }

    /** Reflects a rename committed by the pivot manager without closing/reopening the tab. */
    public void renamedTo(String newName) {
        if (pivotName == null || newName == null || newName.isBlank()) {
            return;
        }
        pivotName = newName;
        definition = new PivotDefinition(source.table(), newName, source.viewName(), spec);
        persistedSpec = spec;
        applyResultToGrid();
        updateToolbarState();
    }

    public void refresh() {
        if (!disposed) {
            formats = loadFormats();
            startQuery();
        }
    }

    /** Re-renders after project/workspace display settings change without re-querying. */
    public void onWorkspaceSaved() {
        if (disposed) {
            return;
        }
        formats = loadFormats();
        if (lastDataset != null) {
            try {
                result = PivotEngine.build(lastDataset, source, spec, formats, viewState);
            } catch (RuntimeException e) {
                showError(messageOf(e));
                return;
            }
        }
        applyResultToGrid();
    }

    public void cancelActive() {
        QueryCancel cancel = activeCancel;
        activeCancel = null;
        if (cancel != null) {
            cancel.cancel();
        }
        Future<?> future = activeFuture;
        activeFuture = null;
        if (future != null) {
            future.cancel(true);
        }
    }

    // ---- UI construction ----

    private void buildUi() {
        titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD));
        statusLabel.setBorder(UiSizing.emptyBorder(2, 8, 2, 8));
        errorLabel.setForeground(new Color(170, 40, 30));
        errorLabel.setBorder(UiSizing.emptyBorder(2, 8, 2, 8));
        noticeLabel.setForeground(new Color(100, 90, 30));
        noticeLabel.setBorder(UiSizing.emptyBorder(2, 8, 2, 8));

        refreshButton.addActionListener(e -> refresh());
        saveButton.addActionListener(e -> saveNewPivot());
        copyButton.addActionListener(e -> copySelectedCells());
        displaySettingsButton.addActionListener(e -> PivotDisplaySettingsDialog.show(panel, this));
        exportButton.addActionListener(e -> PivotExportDialog.show(panel, context, this));
        layoutCombo.addActionListener(e -> {
            if (disposed) {
                return;
            }
            PivotSpec updated = spec.withLayout(layoutCombo.getSelectedIndex() == 1
                    ? PivotSpec.Layout.COMPACT : PivotSpec.Layout.TABULAR);
            if (!updated.equals(spec)) {
                editSpecFromUi(updated);
            }
        });

        JPanel toolbar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 3));
        toolbar.add(titleLabel);
        toolbar.add(new JLabel("  "));
        toolbar.add(layoutCombo);
        toolbar.add(refreshButton);
        toolbar.add(copyButton);
        toolbar.add(saveButton);
        toolbar.add(displaySettingsButton);
        toolbar.add(exportButton);

        table.setModel(tableModel);
        table.setAutoCreateColumnsFromModel(false);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        UiSizing.setRowHeight(table, 23);
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        table.setCellSelectionEnabled(true);
        table.setDefaultRenderer(Object.class, new PivotCellRenderer());
        table.getTableHeader().setDefaultRenderer(new PivotHeaderRenderer());
        table.getTableHeader().setReorderingAllowed(false);
        int shortcutMask;
        try {
            shortcutMask = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
        } catch (RuntimeException e) {
            shortcutMask = java.awt.event.InputEvent.CTRL_DOWN_MASK;
        }
        table.getInputMap(JComponent.WHEN_FOCUSED).put(
                KeyStroke.getKeyStroke(KeyEvent.VK_C, shortcutMask), "pivot-copy");
        table.getActionMap().put("pivot-copy", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                copySelectedCells();
            }
        });
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                handleTableClick(e);
            }
        });
        table.getTableHeader().addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                handleHeaderClick(e);
            }
        });

        JScrollPane gridScroll = new JScrollPane(table);
        JPanel gridArea = new JPanel(new BorderLayout());
        gridArea.add(gridScroll, BorderLayout.CENTER);
        if (result.isEmpty()) {
            // Hint is shown in status/error labels; an empty table remains above.
        }
        JPanel messages = new JPanel(new BorderLayout());
        JPanel statusRow = new JPanel(new BorderLayout());
        statusRow.add(statusLabel, BorderLayout.WEST);
        statusRow.add(noticeLabel, BorderLayout.CENTER);
        messages.add(errorLabel, BorderLayout.NORTH);
        messages.add(statusRow, BorderLayout.SOUTH);
        gridArea.add(messages, BorderLayout.SOUTH);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, gridArea, fieldPanel);
        split.setResizeWeight(0.78);
        split.setOneTouchExpandable(true);

        panel.add(toolbar, BorderLayout.NORTH);
        panel.add(split, BorderLayout.CENTER);
        updateToolbarState();
    }

    private void updateToolbarState() {
        boolean saved = pivotName != null;
        saveButton.setVisible(!saved);
        saveButton.setEnabled(!saved);
        displaySettingsButton.setEnabled(saved && result != null && !result.isEmpty());
        exportButton.setEnabled(result != null && !result.isEmpty());
        copyButton.setEnabled(result != null && !result.isEmpty());
        layoutCombo.setEnabled(true);
        layoutCombo.setSelectedIndex(spec.layout() == PivotSpec.Layout.COMPACT ? 1 : 0);
        titleLabel.setText(title());
    }

    // ---- query lifecycle ----

    private void scheduleQuery() {
        reloadTimer.restart();
    }

    private void startQuery() {
        if (disposed) {
            return;
        }
        cancelActive();
        final long seq = ++querySeq;
        final PivotSpec querySpec = spec;
        final DisplayFormats queryFormats = formats;
        final String viewName = source.viewName();
        final QueryCancel cancel = new QueryCancel();
        activeCancel = cancel;
        loading = true;
        statusLabel.setText("Loading pivot…");
        errorLabel.setText(" ");
        try {
            Future<?> future = workspace.submitFetch(() -> {
                ResolvedSource freshSource = null;
                try {
                    freshSource = ResolvedSource.resolve(workspace, tableRef(), viewName);
                    String structural = PivotValidator.validateSpec(querySpec, freshSource.meta(), queryFormats);
                    if (structural != null) {
                        final ResolvedSource resolved = freshSource;
                        SwingUtilities.invokeLater(() -> {
                            if (disposed || seq != querySeq) {
                                return;
                            }
                            onQueryFailure(structural, resolved);
                        });
                        return null;
                    }
                    PivotDataset dataset = PivotLoader.load(workspace, freshSource, querySpec, queryFormats, cancel);
                    final ResolvedSource resolved = freshSource;
                    SwingUtilities.invokeLater(() -> {
                        if (disposed || seq != querySeq) {
                            return;
                        }
                        onQuerySuccess(dataset, querySpec, queryFormats, resolved);
                    });
                } catch (CancellationException ignored) {
                    // Superseded or disposed.
                } catch (RuntimeException e) {
                    if (cancel.isCancelled()) {
                        return null;
                    }
                    final ResolvedSource resolved = freshSource;
                    final String message = messageOf(e);
                    SwingUtilities.invokeLater(() -> {
                        if (disposed || seq != querySeq) {
                            return;
                        }
                        onQueryFailure(message, resolved);
                    });
                }
                return null;
            });
            activeFuture = future;
        } catch (RuntimeException e) {
            loading = false;
            showError(messageOf(e));
        }
    }

    private void applyFreshSource(ResolvedSource freshSource) {
        if (freshSource == null) {
            return;
        }
        boolean columnsChanged = !sameColumns(source == null ? null : source.meta(), freshSource.meta());
        source = freshSource;
        if (columnsChanged) {
            formats = loadFormats();
            fieldPanel.updateSource(freshSource, formats);
            titleLabel.setText(title());
        }
        if (context != null && context.window() != null) {
            context.window().refreshPendingPivotTitle(this);
        }
    }

    private static boolean sameColumns(TableMeta first, TableMeta second) {
        if (first == null || second == null) {
            return false;
        }
        if (first.columns().size() != second.columns().size()) {
            return false;
        }
        for (int i = 0; i < first.columns().size(); i++) {
            ColumnMeta left = first.columns().get(i);
            ColumnMeta right = second.columns().get(i);
            if (!left.name().equals(right.name()) || left.category() != right.category()
                    || left.jdbcType() != right.jdbcType()) {
                return false;
            }
        }
        return true;
    }

    private void onQueryFailure(String message, ResolvedSource freshSource) {
        loading = false;
        if (freshSource != null) {
            applyFreshSource(freshSource);
        }
        showError(message);
    }

    private void onQuerySuccess(PivotDataset dataset, PivotSpec querySpec, DisplayFormats queryFormats,
                                ResolvedSource freshSource) {
        if (!querySpec.equals(spec)) {
            return; // stale result for a superseded layout
        }
        loading = false;
        lastDataset = dataset;
        formats = queryFormats;
        applyFreshSource(freshSource);
        PivotResult newResult;
        try {
            newResult = PivotEngine.build(dataset, source, querySpec, queryFormats, viewState);
            if (!viewState.collapsedRows().isEmpty() || !viewState.collapsedColumns().isEmpty()) {
                PivotEngine.validateUncollapsedLimits(dataset, source, querySpec, queryFormats);
            }
        } catch (RuntimeException e) {
            showError(messageOf(e));
            return;
        }
        errorLabel.setText(" ");
        noticeLabel.setText(" ");
        if (pivotName != null) {
            PivotDefinition newDefinition = new PivotDefinition(source.table(), pivotName, source.viewName(),
                    querySpec);
            boolean specChanged = !querySpec.equals(persistedSpec);
            List<String> outputKeys = newResult.isEmpty() ? knownColumnKeys
                    : outputColumnKeys(dataset, freshSource, querySpec, queryFormats, newResult);
            boolean keysChanged = !newResult.isEmpty() && !outputKeys.equals(knownColumnKeys);
            if (specChanged || keysChanged) {
                List<String> newKeys = outputKeys;
                try {
                    PivotService.SaveResult saved = PivotService.update(workspace, newDefinition,
                            knownColumnKeys, newKeys);
                    definition = saved.pivot();
                    persistedSpec = querySpec;
                    if (!newResult.isEmpty()) {
                        knownColumnKeys = new ArrayList<>(newKeys);
                    }
                    if (saved.reconciliation().changed() && !saved.reconciliation().warningMessage().isBlank()) {
                        noticeLabel.setText(saved.reconciliation().warningMessage());
                    }
                    if (context != null) {
                        context.workspaceStateChanged();
                    }
                } catch (PivotService.PivotException e) {
                    showError(e.getMessage());
                    applyResultToGrid(newResult);
                    return;
                }
            } else {
                definition = newDefinition;
            }
        }
        applyResultToGrid(newResult);
        if (context != null) {
            context.status("Pivot refreshed: " + result.rows().size() + " row(s), "
                    + result.columns().size() + " column(s)");
        }
    }

    private void showError(String message) {
        errorLabel.setText("Error: " + (message == null || message.isBlank() ? "Pivot failed" : message));
        if (!loading) {
            statusLabel.setText(result != null && !result.isEmpty()
                    ? result.rows().size() + " row(s), " + result.columns().size() + " column(s) — last result shown"
                    : "No pivot result");
        }
        updateToolbarState();
    }

    private void applyEmptyState() {
        displayColumns = List.of();
        result = PivotResult.empty(source.meta(), spec);
        buildTableColumns();
        updateStatus();
        updateToolbarState();
    }

    private void applyResultToGrid() {
        applyResultToGrid(result);
    }

    private void applyResultToGrid(PivotResult newResult) {
        displayLayout = null;
        styleRules = List.of();
        if (pivotName != null && newResult != null && !newResult.isEmpty()) {
            try {
                TableMeta displayMeta = displayMeta(newResult);
                displayLayout = workspace.loadPivotColumnLayout(source.table(), pivotName, displayMeta);
                styleRules = workspace.effectiveStyleRules(StyleRuleValidator.SCOPE_PIVOT,
                        FileSettingsOwner.owner(source.table(), pivotName));
            } catch (RuntimeException e) {
                displayLayout = null;
                styleRules = List.of();
            }
        }
        List<DisplayColumn> newDisplayColumns = buildDisplayColumns(newResult);
        // Publish the display columns before the result so observers waiting for a non-empty
        // result never read stale columns from a previous layout.
        displayColumns = newDisplayColumns;
        result = newResult;
        buildTableColumns();
        if (errorLabel.getText() == null || errorLabel.getText().isBlank()
                || errorLabel.getText().equals(" ")) {
            // keep any error message
        }
        updateStatus();
        updateToolbarState();
    }

    private static final class FileSettingsOwner {
        static String owner(TableRef table, String pivotName) {
            return net.weichware.jtable.storage.FileSettings.pivotOwner(table, pivotName);
        }
    }

    private TableMeta displayMeta() {
        return displayMeta(result);
    }

    private TableMeta displayMeta(PivotResult pivotResult) {
        List<ColumnMeta> columns = new ArrayList<>();
        for (PivotResult.Column column : pivotResult.columns()) {
            columns.add(column.meta());
        }
        return new TableMeta(new TableRef("RESULT", "PIVOT"), columns);
    }

    private List<DisplayColumn> buildDisplayColumns(PivotResult pivotResult) {
        if (pivotResult == null || pivotResult.columns().isEmpty()) {
            return List.of();
        }
        Map<String, ColumnDisplay> byKey = new LinkedHashMap<>();
        if (displayLayout != null) {
            for (ColumnDisplay display : displayLayout.displays()) {
                byKey.put(display.columnName(), display);
            }
        }
        List<ColumnDisplay> ordered = new ArrayList<>();
        Map<String, Integer> originalIndex = new LinkedHashMap<>();
        for (int i = 0; i < pivotResult.columns().size(); i++) {
            PivotResult.Column column = pivotResult.columns().get(i);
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
        List<DisplayColumn> built = new ArrayList<>();
        for (ColumnDisplay display : ordered) {
            if (!display.visible()) {
                continue;
            }
            Integer idx = originalIndex.get(display.columnName());
            if (idx == null) {
                continue;
            }
            PivotResult.Column column = pivotResult.columns().get(idx);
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
            DisplayFormats cellFormats = formats;
            if (column.kind() == PivotResult.ColumnKind.MEASURE && !numberFormat.isBlank()) {
                cellFormats = DisplayFormatValidator.applyOverride(formats, column.meta(), numberFormat);
            }
            built.add(new DisplayColumn(idx, column, column.key(), label, overridden,
                    overridden ? List.of(label) : column.headerLabels(), numberFormat,
                    display.effectiveAlignment(column.meta()), display.width(), display.order(), cellFormats));
        }
        // Add collapse/expand indicators to the first displayed column of each column group.
        List<DisplayColumn> withIndicators = new ArrayList<>(built);
        for (PivotResult.ColumnGroup group : pivotResult.columnGroups()) {
            int firstPos = -1;
            for (int pos = 0; pos < withIndicators.size(); pos++) {
                DisplayColumn dc = withIndicators.get(pos);
                if (dc.originalIndex() >= group.startColumn() && dc.originalIndex() <= group.endColumn()) {
                    firstPos = pos;
                    break;
                }
            }
            if (firstPos < 0) {
                continue;
            }
            DisplayColumn dc = withIndicators.get(firstPos);
            int level = group.depth() - 1;
            if (!dc.labelOverridden() && level >= 0 && level < dc.headerLabels().size()) {
                List<String> headers = new ArrayList<>(dc.headerLabels());
                String current = headers.get(level);
                String prefix = group.collapsed() ? "[+] " : "[-] ";
                headers.set(level, prefix + current);
                withIndicators.set(firstPos, new DisplayColumn(dc.originalIndex(), dc.column(), dc.key(),
                        dc.label(), dc.labelOverridden(), headers, dc.numberFormat(), dc.alignment(),
                        dc.width(), dc.order(), dc.cellFormats()));
            }
        }
        return List.copyOf(withIndicators);
    }

    private void buildTableColumns() {
        table.setModel(tableModel);
        while (table.getColumnModel().getColumnCount() > 0) {
            table.removeColumn(table.getColumnModel().getColumn(0));
        }
        for (int i = 0; i < displayColumns.size(); i++) {
            DisplayColumn dc = displayColumns.get(i);
            TableColumn column = new TableColumn(i);
            column.setHeaderValue(dc);
            column.setPreferredWidth(UiSizing.px(dc.width()));
            column.setWidth(UiSizing.px(dc.width()));
            table.addColumn(column);
        }
        int headerHeight = result == null || result.headerRows() <= 0 ? 23 : result.headerRows() * 23;
        UiSizing.setPreferredSize(table.getTableHeader(), 0, headerHeight);
        table.getTableHeader().revalidate();
        tableModel.fireTableStructureChanged();
        tableModel.fireTableDataChanged();
        table.revalidate();
        table.repaint();
    }

    private void updateStatus() {
        if (result == null || result.isEmpty()) {
            if (spec.values().isEmpty() || (spec.rows().isEmpty() && spec.columns().isEmpty())) {
                statusLabel.setText("Add at least one row/column field and one value field to build a pivot.");
            } else {
                statusLabel.setText("No data matches this pivot layout and filters.");
            }
        } else {
            statusLabel.setText(result.rows().size() + " row(s), " + result.columns().size()
                    + " column(s) — source: " + source.displayName() + (loading ? " (loading…)" : ""));
        }
        if (!loading && result != null && result.isEmpty() && errorLabel.getText().isBlank()) {
            errorLabel.setText(" ");
        }
        UiSizing.setPreferredSize(table.getTableHeader(), 0,
                result == null ? 23 : Math.max(1, result.headerRows()) * 23);
    }

    private void refreshZoomSizes() {
        if (disposed || displayColumns.isEmpty()) {
            return;
        }
        javax.swing.table.TableColumnModel columns = table.getColumnModel();
        int count = Math.min(columns.getColumnCount(), displayColumns.size());
        for (int i = 0; i < count; i++) {
            int width = UiSizing.px(displayColumns.get(i).width());
            columns.getColumn(i).setWidth(width);
            columns.getColumn(i).setPreferredWidth(width);
        }
        UiSizing.setPreferredSize(table.getTableHeader(), 0,
                result == null ? 23 : Math.max(1, result.headerRows()) * 23);
        table.revalidate();
        table.repaint();
    }

    // ---- edit/save/display settings ----

    void handleSpecEdited(PivotSpec updated) {
        if (disposed) {
            return;
        }
        boolean changed = !updated.equals(spec);
        spec = updated;
        if (changed) {
            // Invalidate any in-flight query for the previous layout immediately so it
            // cannot apply/persist a stale layout while this edit is being handled.
            cancelActive();
            querySeq++;
            loading = false;
        }
        updateSaveButtonState();
        String error = PivotValidator.validateSpec(spec, source.meta(), formats);
        if (error != null) {
            showError(error);
            return;
        }
        if (pivotName != null && !spec.equals(persistedSpec)) {
            // Valid pending edits make the project dirty immediately so Save/Close/Exit
            // prompts account for them even before the debounced query completes.
            workspace.markDirty();
            if (context != null) {
                context.workspaceStateChanged();
            }
        }
        noticeLabel.setText(" ");
        scheduleQuery();
    }

    private void editSpecFromUi(PivotSpec updated) {
        fieldPanel.updateSpec(updated);
        handleSpecEdited(updated);
    }

    private void updateSaveButtonState() {
        updateToolbarState();
    }


    /**
     * Synchronously validates, queries and persists a pending saved-pivot edit. Used before
     * close/save/rename/lifecycle operations so edits are not lost and specs that fail at
     * query/build/output-limit time are never committed. Returns true when there is nothing
     * pending or persistence succeeded.
     */
    public boolean flushPendingSpecSync() {
        if (pivotName == null || spec.equals(persistedSpec)) {
            return true;
        }
        String structural = PivotValidator.validateSpec(spec, source.meta(), formats);
        if (structural != null) {
            showError(structural);
            return false;
        }
        cancelActive();
        querySeq++;
        loading = false;
        reloadTimer.stop();
        final PivotSpec targetSpec = spec;
        final String targetName = pivotName;
        final DisplayFormats targetFormats = loadFormats();
        PivotDataset dataset = null;
        PivotResult checked = null;
        ResolvedSource fresh = null;
        try {
            fresh = ResolvedSource.resolve(workspace, source.table(), source.viewName());
            String freshError = PivotValidator.validateSpec(targetSpec, fresh.meta(), targetFormats);
            if (freshError != null) {
                applyFreshSource(fresh);
                formats = targetFormats;
                showError(freshError);
                return false;
            }
            dataset = PivotLoader.load(workspace, fresh, targetSpec, targetFormats, new QueryCancel());
            checked = PivotEngine.build(dataset, fresh, targetSpec, targetFormats, viewState);
            if (!viewState.collapsedRows().isEmpty() || !viewState.collapsedColumns().isEmpty()) {
                PivotEngine.validateUncollapsedLimits(dataset, fresh, targetSpec, targetFormats);
            }
            List<String> outputKeys = checked.isEmpty() ? knownColumnKeys
                    : outputColumnKeys(dataset, fresh, targetSpec, targetFormats, checked);
            PivotDefinition candidate = new PivotDefinition(source.table(), targetName, source.viewName(),
                    targetSpec);
            PivotService.SaveResult saved = PivotService.update(workspace, candidate, knownColumnKeys,
                    outputKeys);
            // Apply the validated result to an open tab.
            applyFreshSource(fresh);
            formats = targetFormats;
            definition = saved.pivot();
            persistedSpec = targetSpec;
            if (!checked.isEmpty()) {
                knownColumnKeys = new ArrayList<>(outputKeys);
            }
            lastDataset = dataset;
            result = checked;
            loading = false;
            errorLabel.setText(" ");
            noticeLabel.setText(saved.reconciliation().changed()
                    ? saved.reconciliation().warningMessage() : " ");
            applyResultToGrid();
            if (context != null) {
                context.workspaceStateChanged();
                context.status("Pivot \"" + targetName + "\" updated");
            }
            return true;
        } catch (RuntimeException e) {
            if (!disposed) {
                showError(messageOf(e));
            }
            return false;
        }
    }

    /** Builds reconciliation column keys from the uncollapsed output, independent of view state. */
    private List<String> outputColumnKeys(PivotDataset dataset, ResolvedSource src, PivotSpec targetSpec,
                                          DisplayFormats targetFormats, PivotResult displayedResult) {
        if (displayedResult == null || displayedResult.isEmpty()) {
            return knownColumnKeys;
        }
        if (viewState.collapsedColumns().isEmpty()) {
            return displayedResult.columnKeys();
        }
        return PivotEngine.uncollapsedColumnKeys(dataset, src, targetSpec, targetFormats);
    }

    private void saveNewPivot() {
        if (pivotName != null) {
            return;
        }
        String structural = PivotValidator.validateSpec(spec, source.meta(), formats);
        if (structural != null) {
            showError(structural);
            return;
        }
        String name = null;
        while (true) {
            String suggested = name == null ? "Pivot 1" : name;
            String input = (String) JOptionPane.showInputDialog(panel, "Pivot name:", "Save Pivot",
                    JOptionPane.PLAIN_MESSAGE, null, null, suggested);
            if (input == null) {
                return;
            }
            String trial = input.trim();
            String nameError = PivotDefinition.validateName(trial);
            if (nameError != null) {
                JOptionPane.showMessageDialog(panel, nameError, "Invalid pivot name",
                        JOptionPane.WARNING_MESSAGE);
                name = trial;
                continue;
            }
            boolean exists;
            try {
                exists = workspace.withConnection(c -> PivotRepository.exists(c, source.table(), trial));
            } catch (RuntimeException e) {
                showError(messageOf(e));
                return;
            }
            if (exists) {
                JOptionPane.showMessageDialog(panel, "A pivot named \"" + trial
                        + "\" already exists for this table.", "Pivot name",
                        JOptionPane.WARNING_MESSAGE);
                name = trial;
                continue;
            }
            name = trial;
            break;
        }
        PivotDefinition def = new PivotDefinition(source.table(), name, source.viewName(), spec);
        try {
            List<String> keys = result == null || result.isEmpty() ? List.of() : result.columnKeys();
            PivotService.SaveResult saved = PivotService.create(workspace, def, keys);
            definition = saved.pivot();
            pivotName = name;
            persistedSpec = spec;
            knownColumnKeys = result == null || result.isEmpty() ? new ArrayList<>()
                    : new ArrayList<>(result.columnKeys());
            if (saved.reconciliation().changed() && !saved.reconciliation().warningMessage().isBlank()) {
                noticeLabel.setText(saved.reconciliation().warningMessage());
            }
            applyResultToGrid();
            if (context != null && context.window() != null) {
                context.window().pivotSaved(this);
            }
            if (context != null) {
                context.workspaceStateChanged();
                context.status("Pivot \"" + name + "\" saved");
            }
        } catch (PivotService.PivotException e) {
            JOptionPane.showMessageDialog(panel, e.getMessage(), "Could not save pivot",
                    JOptionPane.ERROR_MESSAGE);
            showError(e.getMessage());
        }
    }

    public TableMeta displayTableMeta() {
        return displayMeta();
    }

    public ColumnDisplayLayout currentDisplayLayout() {
        TableMeta meta = displayMeta();
        ColumnDisplayLayout defaults = displayLayout;
        List<ColumnDisplay> displays = new ArrayList<>();
        for (int i = 0; i < result.columns().size(); i++) {
            PivotResult.Column column = result.columns().get(i);
            ColumnDisplay existing = defaults == null ? null : defaults.display(column.key());
            if (existing == null) {
                displays.add(new ColumnDisplay(column.key(), column.title(), true, i,
                        column.kind() == PivotResult.ColumnKind.ROW_LABEL ? 160 : 130,
                        ColumnDisplay.Alignment.DEFAULT, ""));
            } else {
                String label = existing.label();
                if (label == null || label.isBlank() || label.equals(column.key())) {
                    label = column.title();
                }
                displays.add(new ColumnDisplay(column.key(), label, existing.visible(), existing.order(),
                        existing.width(), existing.alignment(), existing.formatOverride()));
            }
        }
        return new ColumnDisplayLayout(meta, displays);
    }

    public List<StyleRule> ownStyleRules() {
        if (pivotName == null) {
            return List.of();
        }
        try {
            return workspace.ownStyleRules(StyleRuleValidator.SCOPE_PIVOT,
                    FileSettingsOwner.owner(source.table(), pivotName));
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    public String styleOwnerScope() {
        return StyleRuleValidator.SCOPE_PIVOT;
    }

    public String styleOwnerId() {
        return pivotName == null ? "" : FileSettingsOwner.owner(source.table(), pivotName);
    }

    public List<String> saveDisplayAndStyleSettings(List<ColumnDisplay> displays, List<StyleRule> rules) {
        if (pivotName == null) {
            return List.of("Save the pivot before configuring display settings.");
        }
        if (result == null || result.isEmpty()) {
            return List.of("There is no pivot result to configure.");
        }
        TableMeta meta = displayMeta();
        List<String> errors = new ArrayList<>();
        List<ColumnDisplay> nonNull = new ArrayList<>();
        Map<String, PivotResult.Column> byKey = new LinkedHashMap<>();
        for (PivotResult.Column column : result.columns()) {
            byKey.put(column.key(), column);
        }
        if (displays != null) {
            for (ColumnDisplay display : displays) {
                if (display == null) {
                    continue;
                }
                PivotResult.Column column = byKey.get(display.columnName());
                if (column == null) {
                    errors.add(display.columnName() + ": unknown pivot column");
                    continue;
                }
                nonNull.add(display);
                if (column.kind() == PivotResult.ColumnKind.MEASURE) {
                    DisplayFormatValidator.validate(column.meta().category(), display.formatOverride())
                            .ifPresent(error -> errors.add(display.label() + ": " + error));
                }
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
            PivotResult.Column column = byKey.get(display.columnName());
            Map<String, String> values = new LinkedHashMap<>();
            if (display.label() == null || display.label().isBlank()
                    || display.label().equals(column.title()) || display.label().equals(column.key())) {
                values.put(net.weichware.jtable.storage.FileSettings.KEY_LABEL, null);
            } else {
                values.put(net.weichware.jtable.storage.FileSettings.KEY_LABEL, display.label());
            }
            values.put(net.weichware.jtable.storage.FileSettings.KEY_VISIBLE,
                    Boolean.toString(display.visible()));
            values.put(net.weichware.jtable.storage.FileSettings.KEY_ORDER,
                    Integer.toString(display.order()));
            values.put(net.weichware.jtable.storage.FileSettings.KEY_WIDTH,
                    Integer.toString(display.width()));
            values.put(net.weichware.jtable.storage.FileSettings.KEY_ALIGNMENT,
                    display.alignment().name());
            if (display.formatOverride() == null || display.formatOverride().isBlank()) {
                values.put(net.weichware.jtable.storage.FileSettings.KEY_FORMAT, null);
            } else {
                values.put(net.weichware.jtable.storage.FileSettings.KEY_FORMAT,
                        display.formatOverride());
            }
            updates.put(column.key(), values);
        }
        try {
            workspace.updatePivotColumnSettingsAndStyleRules(source.table(), pivotName, updates, rules);
        } catch (RuntimeException e) {
            return List.of(messageOf(e));
        }
        applyResultToGrid();
        if (context != null) {
            context.workspaceStateChanged();
            context.status("Pivot display settings and conditional styles saved");
        }
        return List.of();
    }

    // ---- grid interactions ----

    private void handleHeaderClick(MouseEvent e) {
        if (result == null || result.isEmpty()) {
            return;
        }
        int viewCol = table.getTableHeader().columnAtPoint(e.getPoint());
        if (viewCol < 0 || viewCol >= displayColumns.size()) {
            return;
        }
        DisplayColumn dc = displayColumns.get(viewCol);
        int headerHeight = Math.max(1, table.getTableHeader().getHeight());
        int headerRows = Math.max(1, result.headerRows());
        int level = Math.min(headerRows - 1, Math.max(0, e.getY() * headerRows / headerHeight));
        for (PivotResult.ColumnGroup group : result.columnGroups()) {
            if (group.depth() - 1 == level && dc.originalIndex() >= group.startColumn()
                    && dc.originalIndex() <= group.endColumn() && group.toggleKey() != null) {
                viewState.toggleGroup(group.toggleKey());
                rebuildFromCachedDataset();
                return;
            }
        }
        if (dc.column().isMeasure()) {
            if (spec.rows().isEmpty()) {
                return;
            }
            String valueId = dc.column().value().id();
            boolean already = false;
            boolean descending = false;
            for (PivotSpec.AxisField field : spec.rows()) {
                if (field.measureSort() != null && valueId.equals(field.measureSort().valueId())) {
                    already = true;
                    descending = !field.measureSort().descending();
                    break;
                }
            }
            if (!already) {
                descending = false;
            }
            List<PivotSpec.AxisField> rows = new ArrayList<>();
            for (PivotSpec.AxisField field : spec.rows()) {
                rows.add(new PivotSpec.AxisField(field.field(), field.descending(),
                        new PivotSpec.MeasureSort(valueId, descending)));
            }
            editSpecFromUi(spec.withRows(rows));
            return;
        }
        if (dc.column().kind() == PivotResult.ColumnKind.ROW_LABEL && !spec.rows().isEmpty()) {
            int fieldIndex = 0;
            for (int i = 0; i < spec.rows().size(); i++) {
                if (dc.key().equals("row|" + spec.rows().get(i).field())) {
                    fieldIndex = i;
                    break;
                }
            }
            List<PivotSpec.AxisField> rows = new ArrayList<>(spec.rows());
            PivotSpec.AxisField current = rows.get(fieldIndex);
            boolean nextDescending = current.measureSort() != null ? false : !current.descending();
            rows.set(fieldIndex, new PivotSpec.AxisField(current.field(), nextDescending, null));
            editSpecFromUi(spec.withRows(rows));
        }
    }

    private void handleTableClick(MouseEvent e) {
        int row = table.rowAtPoint(e.getPoint());
        int viewCol = table.columnAtPoint(e.getPoint());
        if (row < 0 || viewCol < 0 || row >= result.rows().size() || viewCol >= displayColumns.size()) {
            return;
        }
        DisplayColumn dc = displayColumns.get(viewCol);
        PivotResult.Row pivotRow = result.rows().get(row);
        if (e.getClickCount() == 2 && dc.column().isMeasure()) {
            drillDown(row, viewCol);
            return;
        }
        if (e.getClickCount() == 1 && e.getButton() == MouseEvent.BUTTON1) {
            Rectangle cell = table.getCellRect(row, viewCol, false);
            if (pivotRow.hasToggle() && dc.column().kind() == PivotResult.ColumnKind.ROW_LABEL
                    && dc.originalIndex() == firstRowLabelOriginalIndex() && e.getX() - cell.x <= 22) {
                viewState.toggleGroup(pivotRow.toggleKey());
                rebuildFromCachedDataset();
            }
        }
    }

    private void rebuildFromCachedDataset() {
        if (lastDataset == null || disposed) {
            return;
        }
        try {
            result = PivotEngine.build(lastDataset, source, spec, formats, viewState);
        } catch (RuntimeException e) {
            showError(messageOf(e));
            return;
        }
        applyResultToGrid();
    }

    private void drillDown(int rowIndex, int viewCol) {
        DisplayColumn dc = displayColumns.get(viewCol);
        PivotResult.Row row = result.rows().get(rowIndex);
        PivotSqlBuilder.BuiltSql drill;
        try {
            drill = PivotSqlBuilder.drillSql(source, spec, formats, row.rowScope(), dc.column().colScope());
        } catch (RuntimeException e) {
            JOptionPane.showMessageDialog(panel, e.getMessage(), "Cannot drill down",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }
        String title = (pivotName == null ? "Pivot" : pivotName) + " detail — " + dc.column().title();
        statusLabel.setText("Loading drill-down detail…");
        try {
            Future<?> future = workspace.submitFetch(() -> {
                try {
                    net.weichware.jtable.grid.ResultSource detail = workspace.withConnection(connection -> {
                        try (PreparedStatement ps = connection.prepareStatement(drill.sql())) {
                            for (int i = 0; i < drill.params().size(); i++) {
                                ps.setObject(i + 1, drill.params().get(i));
                            }
                            try (java.sql.ResultSet rs = ps.executeQuery()) {
                                return ResultMaterializer.materialize(workspace, rs, title, source.table(),
                                        drill.sql(), () -> false, null);
                            }
                        } catch (java.sql.SQLException e) {
                            throw new RuntimeException(e.getMessage(), e);
                        }
                    });
                    SwingUtilities.invokeLater(() -> {
                        if (disposed) {
                            detail.close();
                            return;
                        }
                        MainWindow window = context == null ? null : context.window();
                        if (window != null) {
                            window.showResultTab(detail, loadFormats());
                            statusLabel.setText("Opened drill-down detail for " + dc.column().title());
                        } else {
                            detail.close();
                        }
                    });
                } catch (RuntimeException e) {
                    SwingUtilities.invokeLater(() -> {
                        if (!disposed) {
                            statusLabel.setText("Drill-down failed: " + messageOf(e));
                        }
                    });
                }
                return null;
            });
            activeFuture = future;
        } catch (RuntimeException e) {
            statusLabel.setText("Drill-down failed: " + messageOf(e));
        }
    }

    public void copySelectedCells() {
        if (result == null || result.isEmpty() || displayColumns.isEmpty()) {
            return;
        }
        int[] rows = table.getSelectedRows();
        int[] cols = table.getSelectedColumns();
        if (rows == null || rows.length == 0 || cols == null || cols.length == 0) {
            return;
        }
        java.util.Arrays.sort(rows);
        java.util.Arrays.sort(cols);
        StringBuilder sb = new StringBuilder();
        for (int r : rows) {
            if (r < 0 || r >= result.rows().size()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            boolean first = true;
            for (int c : cols) {
                if (c < 0 || c >= displayColumns.size()) {
                    continue;
                }
                if (!first) {
                    sb.append('\t');
                }
                first = false;
                sb.append(formatCellText(r, c).replace('\t', ' ').replace('\n', ' ').replace('\r', ' '));
            }
        }
        if (sb.length() == 0) {
            return;
        }
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(sb.toString()),
                    null);
            statusLabel.setText("Copied " + rows.length + " row(s) × " + cols.length + " column(s) as TSV");
        } catch (RuntimeException e) {
            statusLabel.setText("Could not copy cells: " + messageOf(e));
        }
    }

    private int firstRowLabelOriginalIndex() {
        for (DisplayColumn dc : displayColumns) {
            if (dc.column().kind() == PivotResult.ColumnKind.ROW_LABEL) {
                return dc.originalIndex();
            }
        }
        return -1;
    }

    private String formatCellText(int rowIndex, int viewCol) {
        DisplayColumn dc = displayColumns.get(viewCol);
        Object value = result.cell(rowIndex, dc.originalIndex());
        if (dc.column().kind() == PivotResult.ColumnKind.ROW_LABEL) {
            String text = value == null ? "" : value.toString();
            PivotResult.Row row = result.rows().get(rowIndex);
            if (dc.originalIndex() == firstRowLabelOriginalIndex() && row.hasToggle()) {
                text = (row.collapsed() ? "[+] " : "[-] ") + text;
            }
            return text;
        }
        return formatMeasureValue(dc, value);
    }

    private String formatMeasureValue(DisplayColumn dc, Object raw) {
        if (raw == null) {
            String nullText = dc.cellFormats().nullDisplay();
            return nullText == null ? "" : nullText;
        }
        if (raw instanceof Number number) {
            BigDecimal decimal;
            try {
                decimal = number instanceof BigDecimal bd ? bd : new BigDecimal(number.toString());
            } catch (NumberFormatException e) {
                decimal = null;
            }
            if (decimal != null) {
                return dc.cellFormats().formatDecimal(decimal);
            }
        }
        if (dc.column().meta().category().isNumeric()) {
            return String.valueOf(raw);
        }
        String text = TypeConverter.formatForDisplay(raw, dc.column().meta(), dc.cellFormats());
        return text == null ? "" : text;
    }

    private static String messageOf(Throwable error) {
        String message = error == null ? null : error.getMessage();
        return message == null || message.isBlank()
                ? (error == null ? "Unknown error" : error.getClass().getSimpleName()) : message;
    }

    // ---- Swing models and renderers ----

    private final class PivotTableModel extends AbstractTableModel {
        @Override
        public int getRowCount() {
            return result == null ? 0 : result.rows().size();
        }

        @Override
        public int getColumnCount() {
            return displayColumns.size();
        }

        @Override
        public String getColumnName(int column) {
            return column >= 0 && column < displayColumns.size() ? displayColumns.get(column).label() : "";
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            if (result == null || rowIndex < 0 || rowIndex >= result.rows().size()
                    || columnIndex < 0 || columnIndex >= displayColumns.size()) {
                return null;
            }
            return result.cell(rowIndex, displayColumns.get(columnIndex).originalIndex());
        }

        @Override
        public boolean isCellEditable(int rowIndex, int columnIndex) {
            return false;
        }
    }

    private final class PivotCellRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                       boolean hasFocus, int row, int column) {
            super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
            if (result == null || row < 0 || row >= result.rows().size()
                    || column < 0 || column >= displayColumns.size()) {
                return this;
            }
            DisplayColumn dc = displayColumns.get(column);
            PivotResult.Row pivotRow = result.rows().get(row);
            String text;
            if (dc.column().kind() == PivotResult.ColumnKind.ROW_LABEL) {
                text = value == null ? "" : value.toString();
                if (dc.originalIndex() == firstRowLabelOriginalIndex() && pivotRow.hasToggle()) {
                    text = (pivotRow.collapsed() ? "[+] " : "[-] ") + text;
                }
            } else {
                text = formatMeasureValue(dc, value);
            }
            setText(text);
            setHorizontalAlignment(switch (dc.alignment()) {
                case LEFT -> SwingConstants.LEFT;
                case CENTER -> SwingConstants.CENTER;
                case RIGHT -> SwingConstants.RIGHT;
                default -> dc.column().kind() == PivotResult.ColumnKind.ROW_LABEL
                        ? SwingConstants.LEFT : SwingConstants.RIGHT;
            });
            Font font = table.getFont();
            StyleRuleEvaluator.Result style = StyleRuleEvaluator.evaluate(styleRules, dc.column().meta(),
                    dc.label(), value, dc.cellFormats());
            boolean bold = pivotRow.kind() == PivotResult.RowKind.GRAND
                    || pivotRow.kind() == PivotResult.RowKind.SUBTOTAL
                    || pivotRow.kind() == PivotResult.RowKind.COLLAPSED;
            if (style.bold() != null) {
                bold = style.bold();
            }
            boolean italic = style.italic() != null && style.italic();
            if (bold || italic) {
                int styleBits = (bold ? Font.BOLD : 0) | (italic ? Font.ITALIC : 0);
                setFont(font.deriveFont(styleBits));
            } else {
                setFont(font);
            }
            if (!isSelected) {
                if (style.bgArgb() != null) {
                    setBackground(new Color(style.bgArgb(), true));
                }
                if (style.fgArgb() != null) {
                    setForeground(new Color(style.fgArgb(), true));
                }
            }
            if (hasFocus) {
                setBorder(BorderFactory.createLineBorder(table.getForeground()));
            } else {
                setBorder(UiSizing.emptyBorder(0, 4, 0, 4));
            }
            return this;
        }
    }

    private final class PivotHeaderRenderer extends JComponent implements TableCellRenderer {
        private DisplayColumn displayColumn;

        PivotHeaderRenderer() {
            setOpaque(true);
        }

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                       boolean hasFocus, int row, int column) {
            displayColumn = value instanceof DisplayColumn dc ? dc : null;
            JTableHeader header = table.getTableHeader();
            setFont(header.getFont() == null ? new Font(Font.SANS_SERIF, Font.BOLD, 12)
                    : header.getFont().deriveFont(Font.BOLD));
            setBackground(header.getBackground());
            setForeground(header.getForeground());
            setPreferredSize(new Dimension(UiSizing.px(displayColumn == null ? 80 : displayColumn.width()),
                    UiSizing.px(Math.max(23, result == null ? 23
                            : Math.max(1, result.headerRows()) * 23))));
            return this;
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            if (displayColumn == null) {
                return;
            }
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g.setColor(getBackground());
                g.fillRect(0, 0, getWidth(), getHeight());
                g.setColor(UIManagerColor.gridColor());
                g.drawLine(getWidth() - 1, 0, getWidth() - 1, getHeight());
                g.drawLine(0, getHeight() - 1, getWidth(), getHeight() - 1);
                g.setFont(getFont());
                g.setColor(getForeground());
                java.awt.FontMetrics fm = g.getFontMetrics();
                List<String> headers = displayColumn.headerLabels();
                int headerRows = result == null ? 1 : Math.max(1, result.headerRows());
                if (displayColumn.labelOverridden() || displayColumn.column().kind()
                        == PivotResult.ColumnKind.ROW_LABEL || headers.size() <= 1 || headerRows <= 1) {
                    String text = headers.isEmpty() ? displayColumn.label() : headers.get(0);
                    if (text == null) {
                        text = displayColumn.label();
                    }
                    drawClipped(g, text, fm, 4, (getHeight() + fm.getAscent() - fm.getDescent()) / 2,
                            getWidth() - 8);
                } else {
                    int rowHeight = Math.max(1, getHeight() / headerRows);
                    for (int i = 0; i < headers.size() && i < headerRows; i++) {
                        String text = headers.get(i);
                        if (text == null || text.isBlank()) {
                            continue;
                        }
                        int y = i * rowHeight + (rowHeight + fm.getAscent() - fm.getDescent()) / 2;
                        int textWidth = fm.stringWidth(text);
                        int x = Math.max(3, (getWidth() - textWidth) / 2);
                        drawClipped(g, text, fm, x, y, getWidth() - 6);
                    }
                }
            } finally {
                g.dispose();
            }
        }

        private void drawClipped(Graphics2D g, String text, java.awt.FontMetrics fm, int x, int y,
                                 int maxWidth) {
            if (maxWidth <= 0) {
                return;
            }
            String draw = text;
            if (fm.stringWidth(draw) > maxWidth) {
                String ellipsis = "…";
                while (draw.length() > 1 && fm.stringWidth(draw + ellipsis) > maxWidth) {
                    draw = draw.substring(0, draw.length() - 1);
                }
                draw = draw + ellipsis;
            }
            g.drawString(draw, x, y);
        }
    }

    private static final class UIManagerColor {
        static Color gridColor() {
            Color color = javax.swing.UIManager.getColor("Table.gridColor");
            return color == null ? new Color(180, 180, 180) : color;
        }
    }
}
