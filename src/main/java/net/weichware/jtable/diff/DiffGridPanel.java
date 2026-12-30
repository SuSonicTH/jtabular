package net.weichware.jtable.diff;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TypeConverter;
import net.weichware.jtable.ui.TableSupport;
import net.weichware.jtable.ui.UiSizing;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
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
import java.awt.Rectangle;
import java.awt.event.AdjustmentEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Side-by-side aligned read-only diff grid with one shared paged model, synchronized scroll,
 * selection and column widths, prefetch/stale-generation guards and semantic renderer.
 */
public final class DiffGridPanel extends JPanel implements AutoCloseable {

    public static final int PAGE_SIZE = 500;

    @FunctionalInterface
    public interface TaskExecutor {
        void execute(Runnable task);
    }

    private final DiffResultSession session;
    private DisplayFormats formats;
    private final TaskExecutor executor;
    private final java.util.function.Consumer<String> errorReporter;
    private final JButton configureButton = new JButton("Configure…");
    private final JButton refreshButton = new JButton("Refresh");
    private final JButton summaryButton = new JButton("Summary");
    private final JComboBox<DiffFilter> filterCombo = new JComboBox<>(DiffFilter.values());
    private final JTable leftTable;
    private final JTable rightTable;
    private final JScrollPane leftScroll;
    private final JScrollPane rightScroll;
    private final PageStore store;
    private boolean dark;
    private boolean syncing;
    private boolean disposed;

    public DiffGridPanel(DiffResultSession session, DisplayFormats formats, TaskExecutor executor,
                         java.util.function.Consumer<String> errorReporter) {
        super(new BorderLayout());
        this.session = session;
        this.formats = formats == null ? DisplayFormats.defaults() : formats;
        this.executor = executor == null ? Runnable::run : executor;
        this.errorReporter = errorReporter == null ? message -> {
        } : errorReporter;
        this.store = new PageStore();
        this.leftTable = createTable(0);
        this.rightTable = createTable(1);
        this.leftScroll = new JScrollPane(leftTable);
        this.rightScroll = new JScrollPane(rightTable);
        buildUi();
        wireSync();
        reload();
    }

    private void buildUi() {
        JPanel toolbar = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        toolbar.add(configureButton);
        toolbar.add(refreshButton);
        toolbar.add(summaryButton);
        toolbar.add(new JLabel("Filter:"));
        filterCombo.setToolTipText("Filter diff rows");
        toolbar.add(filterCombo);
        add(toolbar, BorderLayout.NORTH);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftScroll, rightScroll);
        split.setResizeWeight(0.5);
        split.setContinuousLayout(true);
        add(split, BorderLayout.CENTER);
        filterCombo.addActionListener(e -> {
            if (!syncing && filterCombo.getSelectedItem() instanceof DiffFilter) {
                reload();
            }
        });
        summaryButton.addActionListener(e -> showSummaryPopup());
    }

    private JTable createTable(int side) {
        JTable table = new JTable(new SideModel(side));
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        table.setCellSelectionEnabled(false);
        table.setRowSelectionAllowed(true);
        table.setColumnSelectionAllowed(false);
        table.setAutoCreateRowSorter(false);
        TableSupport.configure(table, false);
        table.setDefaultRenderer(Object.class, new DiffCellRenderer(side));
        table.getTableHeader().setReorderingAllowed(false);
        table.getTableHeader().setDefaultRenderer(new DiffHeaderRenderer(side));
        table.setDefaultEditor(Object.class, null);
        return table;
    }

    private void wireSync() {
        leftScroll.getVerticalScrollBar().addAdjustmentListener(e -> syncVertical(leftScroll, rightScroll, e));
        rightScroll.getVerticalScrollBar().addAdjustmentListener(e -> syncVertical(rightScroll, leftScroll, e));
        leftScroll.getHorizontalScrollBar().addAdjustmentListener(e -> syncHorizontal(leftScroll, rightScroll, e));
        rightScroll.getHorizontalScrollBar().addAdjustmentListener(e -> syncHorizontal(rightScroll, leftScroll, e));
        leftTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                syncSelection(leftTable, rightTable);
            }
        });
        rightTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                syncSelection(rightTable, leftTable);
            }
        });
        leftTable.getColumnModel().addColumnModelListener(new WidthSyncListener(leftTable, rightTable));
        rightTable.getColumnModel().addColumnModelListener(new WidthSyncListener(rightTable, leftTable));
        attachColumnWidthListeners(leftTable, rightTable);
        attachColumnWidthListeners(rightTable, leftTable);
    }

    private void syncVertical(JScrollPane source, JScrollPane target, AdjustmentEvent e) {
        if (syncing) {
            return;
        }
        syncing = true;
        try {
            int value = source.getVerticalScrollBar().getValue();
            if (target.getVerticalScrollBar().getValue() != value) {
                target.getVerticalScrollBar().setValue(value);
            }
        } finally {
            syncing = false;
        }
    }

    private void syncHorizontal(JScrollPane source, JScrollPane target, AdjustmentEvent e) {
        if (syncing) {
            return;
        }
        syncing = true;
        try {
            int value = source.getHorizontalScrollBar().getValue();
            if (target.getHorizontalScrollBar().getValue() != value) {
                target.getHorizontalScrollBar().setValue(value);
            }
        } finally {
            syncing = false;
        }
    }

    private void syncSelection(JTable source, JTable target) {
        if (syncing) {
            return;
        }
        syncing = true;
        try {
            int[] selected = source.getSelectedRows();
            target.clearSelection();
            for (int row : selected) {
                if (row >= 0 && row < target.getRowCount()) {
                    target.addRowSelectionInterval(row, row);
                }
            }
        } finally {
            syncing = false;
        }
    }


    private void attachColumnWidthListeners(JTable source, JTable target) {
        for (int i = 0; i < source.getColumnModel().getColumnCount(); i++) {
            final int index = i;
            TableColumn column = source.getColumnModel().getColumn(i);
            column.addPropertyChangeListener(evt -> {
                String name = evt.getPropertyName();
                if (syncing || disposed || (!"preferredWidth".equals(name) && !"width".equals(name))) {
                    return;
                }
                if (index >= target.getColumnModel().getColumnCount()) {
                    return;
                }
                syncing = true;
                try {
                    int width = source.getColumnModel().getColumn(index).getPreferredWidth();
                    TableColumn other = target.getColumnModel().getColumn(index);
                    if (other.getPreferredWidth() != width) {
                        other.setPreferredWidth(width);
                    }
                    other.setWidth(width);
                } finally {
                    syncing = false;
                }
            });
        }
    }

    private final class WidthSyncListener implements javax.swing.event.TableColumnModelListener {
        private final JTable source;
        private final JTable target;

        WidthSyncListener(JTable source, JTable target) {
            this.source = source;
            this.target = target;
        }

        private void syncWidths() {
            if (syncing || disposed) {
                return;
            }
            syncing = true;
            try {
                int count = Math.min(source.getColumnModel().getColumnCount(),
                        target.getColumnModel().getColumnCount());
                for (int i = 0; i < count; i++) {
                    int preferred = source.getColumnModel().getColumn(i).getPreferredWidth();
                    TableColumn other = target.getColumnModel().getColumn(i);
                    if (other.getPreferredWidth() != preferred) {
                        other.setPreferredWidth(preferred);
                    }
                    if (other.getWidth() != preferred) {
                        other.setWidth(preferred);
                    }
                }
            } finally {
                syncing = false;
            }
        }

        @Override
        public void columnAdded(javax.swing.event.TableColumnModelEvent e) {
        }

        @Override
        public void columnRemoved(javax.swing.event.TableColumnModelEvent e) {
        }

        @Override
        public void columnMoved(javax.swing.event.TableColumnModelEvent e) {
        }

        @Override
        public void columnMarginChanged(javax.swing.event.ChangeEvent e) {
            SwingUtilities.invokeLater(this::syncWidths);
        }

        @Override
        public void columnSelectionChanged(javax.swing.event.ListSelectionEvent e) {
        }
    }

    private final class SideModel extends AbstractTableModel {
        private final int side;

        SideModel(int side) {
            this.side = side;
        }

        @Override
        public int getRowCount() {
            return store.rowCount();
        }

        @Override
        public int getColumnCount() {
            return session.displayColumns().size();
        }

        @Override
        public String getColumnName(int column) {
            DiffDisplayColumn display = session.displayColumns().get(column);
            return side == 0 ? display.leftLabel() : display.rightLabel();
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            DiffRow row = store.row(rowIndex);
            if (row == null || columnIndex < 0 || columnIndex >= row.cells().size()) {
                return "";
            }
            DiffCell cell = row.cells().get(columnIndex);
            DiffDisplayColumn display = session.displayColumns().get(columnIndex);
            boolean present = side == 0 ? cell.leftPresent() : cell.rightPresent();
            if (!present) {
                return "";
            }
            Object raw = side == 0 ? cell.leftValue() : cell.rightValue();
            ColumnMeta meta = side == 0 ? display.leftMeta() : display.rightMeta();
            return TypeConverter.formatForDisplay(raw, meta, formats);
        }
    }

    private final class DiffCellRenderer extends DefaultTableCellRenderer {
        private final int side;
        private boolean selectedState;
        private Color selectedBorderColor;

        DiffCellRenderer(int side) {
            this.side = side;
            setOpaque(true);
        }

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                       boolean hasFocus, int row, int column) {
            super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
            selectedState = isSelected;
            selectedBorderColor = null;
            DiffRow diffRow = store.row(row);
            if (diffRow == null) {
                setBackground(table.getBackground());
                return this;
            }
            boolean different = column < diffRow.cells().size() && diffRow.cells().get(column).different();
            Color bg = DiffPalette.background(diffRow.state(), different, dark);
            Color fg = DiffPalette.foreground(diffRow.state(), different, dark);
            if (isSelected) {
                setBackground(table.getSelectionBackground());
                setForeground(table.getSelectionForeground());
                selectedBorderColor = DiffPalette.selectionBorder(diffRow.state(), different, dark);
            } else {
                setBackground(bg == null ? table.getBackground() : bg);
                setForeground(fg == null ? table.getForeground() : fg);
            }
            return this;
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            if (selectedState && selectedBorderColor != null) {
                Color previous = g.getColor();
                g.setColor(selectedBorderColor);
                g.fillRect(1, 1, 2, getHeight() - 2);
                g.setColor(previous);
            }
        }
    }

    private final class DiffHeaderRenderer extends DefaultTableCellHeaderRenderer {
        private final int side;

        DiffHeaderRenderer(int side) {
            this.side = side;
        }

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                       boolean hasFocus, int row, int column) {
            DiffDisplayColumn display = column >= 0 && column < session.displayColumns().size()
                    ? session.displayColumns().get(column) : null;
            String label = display == null ? ""
                    : side == 0 ? (display.leftPresent() ? display.leftLabel() : "—")
                    : (display.rightPresent() ? display.rightLabel() : "—");
            if (display != null && isEffectiveKey(session.config(), display.rule())
                    && (side == 0 ? display.leftPresent() : display.rightPresent())) {
                label = label + " ★";
            }
            JLabel component = (JLabel) super.getTableCellRendererComponent(table, label, isSelected, hasFocus,
                    row, column);
            component.setToolTipText(display == null ? null : headerTooltip(display));
            return component;
        }
    }

    private static boolean isEffectiveKey(DiffConfig config, DiffColumnRule rule) {
        if (config != null && config.keyResolution() == DiffKeyResolution.ALL_COMPARED_COLUMNS) {
            return rule.mapped() && rule.important();
        }
        return rule.key();
    }

    private String headerTooltip(DiffDisplayColumn display) {
        if (display == null) {
            return null;
        }
        DiffColumnRule rule = display.rule();
        StringBuilder sb = new StringBuilder();
        sb.append(display.leftPresent() ? display.leftLabel() : "(not in A)")
                .append(" → ")
                .append(display.rightPresent() ? display.rightLabel() : "(not in B)");
        if (isEffectiveKey(session.config(), rule)) {
            sb.append(" — key");
        }
        if (rule.unimportant()) {
            sb.append(" — unimportant");
        }
        if (!rule.mode().isExact()) {
            sb.append(" — ").append(rule.mode());
            if (rule.mode().numericTolerance()) {
                sb.append(" abs=").append(rule.effectiveAbsoluteTolerance().toPlainString())
                        .append(" rel=").append(rule.effectiveRelativeTolerance().toPlainString());
            }
            if (rule.blankEqualsNull()) {
                sb.append(" blank=NULL");
            }
        }
        return sb.toString();
    }

    private abstract static class DefaultTableCellHeaderRenderer extends DefaultTableCellRenderer {
    }

    public JTable leftTable() {
        return leftTable;
    }

    public JTable rightTable() {
        return rightTable;
    }

    public JScrollPane leftScroll() {
        return leftScroll;
    }

    public JScrollPane rightScroll() {
        return rightScroll;
    }

    public JButton configureButton() {
        return configureButton;
    }

    public JButton refreshButton() {
        return refreshButton;
    }

    public JButton summaryButton() {
        return summaryButton;
    }

    public JComboBox<DiffFilter> filterCombo() {
        return filterCombo;
    }

    public DiffResultSession session() {
        return session;
    }

    public DiffFilter filter() {
        Object selected = filterCombo.getSelectedItem();
        return selected instanceof DiffFilter f ? f : DiffFilter.ALL;
    }

    public void setFilter(DiffFilter filter) {
        DiffFilter effective = filter == null ? DiffFilter.ALL : filter;
        if (filterCombo.getSelectedItem() != effective) {
            filterCombo.setSelectedItem(effective);
        } else {
            reload();
        }
    }

    public void setDark(boolean dark) {
        this.dark = dark;
        leftTable.repaint();
        rightTable.repaint();
        leftTable.getTableHeader().repaint();
        rightTable.getTableHeader().repaint();
    }

    public boolean isDark() {
        return dark;
    }

    public DiffSummary summary() {
        return session.summary();
    }

    public void showSummaryPopup() {
        DiffSummary summary = session.summary();
        JPopupMenu popup = new JPopupMenu();
        popup.add(menuItem("Equal: " + summary.equal()));
        popup.add(menuItem("Added: " + summary.added()));
        popup.add(menuItem("Removed: " + summary.removed()));
        popup.add(menuItem("Changed: " + summary.changed()));
        popup.add(menuItem("Total: " + summary.total()));
        popup.addSeparator();
        popup.add(menuItem("Equal with only unimportant differences: "
                + summary.equalWithUnimportantDifferences()));
        popup.show(summaryButton, 0, summaryButton.getHeight());
    }

    private static JMenuItem menuItem(String text) {
        JMenuItem item = new JMenuItem(text);
        item.setEnabled(false);
        return item;
    }

    public void applyDisplayFormats(DisplayFormats newFormats) {
        if (disposed || newFormats == null) {
            return;
        }
        this.formats = newFormats;
        leftTable.repaint();
        rightTable.repaint();
        leftTable.getTableHeader().repaint();
        rightTable.getTableHeader().repaint();
    }

    public void reload() {
        if (disposed) {
            return;
        }
        syncing = true;
        try {
            leftTable.clearSelection();
            rightTable.clearSelection();
            leftScroll.getVerticalScrollBar().setValue(0);
            rightScroll.getVerticalScrollBar().setValue(0);
        } finally {
            syncing = false;
        }
        store.reload(filter(), true);
    }

    @Override
    public void close() {
        dispose();
    }

    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        store.cancel();
    }

    /** Returned state of a row currently loaded in the page cache (null if not loaded). */
    public DiffRowState rowState(int row) {
        DiffRow diffRow = store.row(row);
        return diffRow == null ? null : diffRow.state();
    }

    public int loadedRowCount() {
        return store.cachedRowCount();
    }

    private final class PageStore {
        private DiffFilter filter = DiffFilter.ALL;
        private long total;
        private int generation;
        private final Map<Integer, List<DiffRow>> pages = new java.util.LinkedHashMap<>(16, 0.75f, true);
        private final Set<Integer> loadingPages = new HashSet<>();
        private volatile DiffCancellation activeCancel = new DiffCancellation();
        private final AtomicBoolean reloadPending = new AtomicBoolean(false);

        int rowCount() {
            return (int) Math.min(Integer.MAX_VALUE, total);
        }

        int cachedRowCount() {
            int count = 0;
            for (List<DiffRow> page : pages.values()) {
                count += page.size();
            }
            return count;
        }

        DiffRow row(int index) {
            if (index < 0 || index >= total) {
                return null;
            }
            int page = index / PAGE_SIZE;
            List<DiffRow> rows = pages.get(page);
            if (rows == null) {
                ensurePage(page);
                return null;
            }
            int within = index % PAGE_SIZE;
            if (within >= rows.size()) {
                return null;
            }
            // Prefetch the next page as the user approaches the end of the current one.
            if (within >= PAGE_SIZE - 50) {
                ensurePage(page + 1);
            }
            return rows.get(within);
        }

        void reload(DiffFilter nextFilter, boolean initial) {
            generation++;
            DiffCancellation old = activeCancel;
            activeCancel = new DiffCancellation();
            if (old != null) {
                old.cancel();
            }
            pages.clear();
            loadingPages.clear();
            filter = nextFilter == null ? DiffFilter.ALL : nextFilter;
            total = 0;
            fireRowsChanged();
            ensurePage(0);
        }

        private void ensurePage(int page) {
            if (page < 0 || disposed) {
                return;
            }
            if (pages.containsKey(page) || loadingPages.contains(page)) {
                return;
            }
            int currentGeneration = generation;
            DiffFilter currentFilter = filter;
            loadingPages.add(page);
            DiffCancellation cancel = activeCancel;
            executor.execute(() -> {
                try {
                    DiffPage result = session.fetchPage(currentFilter, (long) page * PAGE_SIZE, PAGE_SIZE, cancel);
                    deliver(currentGeneration, page, result, null);
                } catch (CancellationException e) {
                    deliver(currentGeneration, page, null, null);
                } catch (Throwable e) {
                    deliver(currentGeneration, page, null, e);
                }
            });
        }

        private void deliver(int forGeneration, int page, DiffPage result, Throwable failure) {
            Runnable apply = () -> {
                if (disposed || forGeneration != generation) {
                    return;
                }
                loadingPages.remove(page);
                if (result != null) {
                    pages.put(page, result.rows());
                    if (pages.size() > 4) {
                        java.util.Iterator<Integer> it = pages.keySet().iterator();
                        while (pages.size() > 4 && it.hasNext()) {
                            int candidate = it.next();
                            if (candidate != page) {
                                it.remove();
                            }
                        }
                    }
                    total = result.total();
                    fireRowsChanged();
                } else if (failure != null) {
                    errorReporter.accept("Could not load diff rows: " + failure.getMessage());
                }
            };
            if (SwingUtilities.isEventDispatchThread()) {
                apply.run();
            } else {
                SwingUtilities.invokeLater(apply);
            }
        }

        private void fireRowsChanged() {
            ((AbstractTableModel) leftTable.getModel()).fireTableDataChanged();
            ((AbstractTableModel) rightTable.getModel()).fireTableDataChanged();
            leftTable.revalidate();
            rightTable.revalidate();
        }

        void cancel() {
            generation++;
            DiffCancellation current = activeCancel;
            if (current != null) {
                current.cancel();
            }
        }
    }
}
