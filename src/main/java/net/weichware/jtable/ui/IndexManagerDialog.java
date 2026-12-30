package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.grid.TableTab;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.IndexInfo;
import net.weichware.jtable.model.IndexService;
import net.weichware.jtable.model.TableRef;

import net.weichware.jtable.ui.UiSizing;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Index manager for a base table: lists H2 indexes (unique/columns/direction/type) off the
 * EDT, creates new unique or non-unique indexes with ordered ASC/DESC columns and drops
 * user indexes (PK/system indexes are protected).
 */
public final class IndexManagerDialog {

    private IndexManagerDialog() {
    }

    public static void show(Component parent, AppContext context, TableTab tab) {
        if (tab == null || !tab.isEditableSource() || tab.currentView() != null) {
            Dialogs.showMessage(parent, "Index Manager", "Select an editable base table first.");
            return;
        }
        TableRef ref = tab.ref();
        JDialog dialog = Dialogs.modal(parent, "Index Manager: " + ref.displayName());
        IndexTableModel model = new IndexTableModel();
        JTable table = new JTable(model);
        TableSupport.configure(table, true);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(0), 220);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(1), 70);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(2), 300);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(3), 150);
        JScrollPane scroll = new JScrollPane(table);
        scroll.setBorder(BorderFactory.createTitledBorder("Indexes on " + ref.displayName()));
        JButton createButton = new JButton("Create…");
        JButton dropButton = new JButton("Drop");
        JButton refreshButton = new JButton("Refresh");
        JButton closeButton = new JButton("Close");
        JLabel statusLabel = new JLabel("Loading indexes…");
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        buttons.add(createButton);
        buttons.add(dropButton);
        buttons.add(refreshButton);
        JPanel rightButtons = DialogButtons.panel(DialogButtons.cancel(closeButton));
        JPanel south = new JPanel(new BorderLayout());
        south.setBorder(UiSizing.emptyBorder(4, 8, 8, 8));
        south.add(buttons, BorderLayout.WEST);
        south.add(rightButtons, BorderLayout.EAST);
        JPanel statusPanel = new JPanel(new BorderLayout());
        statusPanel.setBorder(UiSizing.emptyBorder(0, 10, 4, 10));
        statusPanel.add(statusLabel, BorderLayout.WEST);

        java.util.concurrent.atomic.AtomicLong refreshToken = new java.util.concurrent.atomic.AtomicLong();
        boolean[] disposed = {false};
        dialog.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent e) {
                disposed[0] = true;
                refreshToken.incrementAndGet();
            }
        });
        java.util.function.Consumer<String> refresh = message ->
                loadIndexes(context, ref, model, statusLabel, table, dropButton, message, dialog,
                        refreshToken, disposed);
        table.getSelectionModel().addListSelectionListener(e -> updateButtons(model, table, dropButton));
        createButton.addActionListener(e -> showCreateDialog(dialog, context, tab, name -> {
        }, statusLabel, code -> refresh.accept(code)));
        dropButton.addActionListener(e -> {
            int row = table.getSelectedRow();
            if (row < 0 || row >= model.indexes.size()) {
                return;
            }
            IndexInfo index = model.indexes.get(row);
            if (index.primaryKey() || index.generated()) {
                Dialogs.showMessage(dialog, "Index Manager",
                        "Primary-key/system indexes cannot be dropped.");
                return;
            }
            if (!Dialogs.confirmDestructive(dialog, "Drop Index",
                    "Drop index \"" + index.name() + "\"?", "Drop")) {
                return;
            }
            dropButton.setEnabled(false);
            context.runSchemaTaskAsync("Dropping index…", ws -> {
                IndexService.dropIndex(ws, ref, index.name());
                return null;
            }, ignored -> {
                context.status("Dropped index \"" + index.name() + "\"");
                refresh.accept("Dropped index \"" + index.name() + "\"");
            }, failure -> {
                if (!disposed[0] && dialog.isDisplayable()) {
                    Dialogs.showError(dialog, "Could Not Drop Index", failure.message());
                    updateButtons(model, table, dropButton);
                }
            });
        });
        refreshButton.addActionListener(e -> refresh.accept(null));
        closeButton.addActionListener(e -> dialog.dispose());

        dialog.getContentPane().setLayout(new BorderLayout());
        dialog.getContentPane().add(statusPanel, BorderLayout.NORTH);
        dialog.getContentPane().add(scroll, BorderLayout.CENTER);
        dialog.getContentPane().add(south, BorderLayout.SOUTH);
        updateButtons(model, table, dropButton);
        refresh.accept(null);
        DialogButtons.setDefaultButton(dialog.getRootPane(), closeButton);
        Dialogs.installKeyboard(dialog.getRootPane(), closeButton, dialog::dispose);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(560, 340),
                UiSizing.logicalDimension(780, 480));
        Dialogs.firstFocus(dialog, table);
        dialog.setLocationRelativeTo(parent);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
    }

    private static void loadIndexes(AppContext context, TableRef ref, IndexTableModel model,
                                    JLabel statusLabel, JTable table, JButton dropButton, String message,
                                    JDialog dialog, java.util.concurrent.atomic.AtomicLong refreshToken,
                                    boolean[] disposed) {
        long token = refreshToken.incrementAndGet();
        statusLabel.setText("Loading indexes…");
        WaitCursor.push();
        new SwingWorker<List<IndexInfo>, Void>() {
            @Override
            protected List<IndexInfo> doInBackground() {
                return IndexService.listIndexes(context.workspace(), ref);
            }

            @Override
            protected void done() {
                try {
                    if (disposed[0] || token != refreshToken.get() || !dialog.isDisplayable()) {
                        return;
                    }
                    try {
                        List<IndexInfo> indexes = get();
                        model.setIndexes(indexes);
                        statusLabel.setText(message != null ? message : indexes.size() + " index(es)");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } catch (java.util.concurrent.ExecutionException e) {
                        model.setIndexes(List.of());
                        Throwable cause = e.getCause() == null ? e : e.getCause();
                        statusLabel.setText("Could not load indexes: " + cause.getMessage());
                    }
                    updateButtons(model, table, dropButton);
                } finally {
                    WaitCursor.pop();
                }
            }
        }.execute();
    }

    private static void updateButtons(IndexTableModel model, JTable table, JButton dropButton) {
        int row = table.getSelectedRow();
        boolean droppable = row >= 0 && row < model.indexes.size()
                && !model.indexes.get(row).primaryKey() && !model.indexes.get(row).generated();
        dropButton.setEnabled(droppable);
    }

    private static void showCreateDialog(JDialog owner, AppContext context, TableTab tab,
                                         java.util.function.Consumer<String> onCreated,
                                         JLabel managerStatus, java.util.function.Consumer<String> refreshManager) {
        JDialog dialog = Dialogs.modal(owner, "Create Index");
        TableRef ref = tab.ref();
        JTextField nameField = new JTextField("ix_" + ref.name().toLowerCase(Locale.ROOT) + "_1", 24);
        JCheckBox uniqueCheck = new JCheckBox("Unique index");
        List<String> columnNames = new ArrayList<>();
        for (ColumnMeta column : tab.meta().columns()) {
            columnNames.add(column.name());
        }
        JComboBox<String> availableCombo = new JComboBox<>(columnNames.toArray(new String[0]));
        IndexColumnModel columnModel = new IndexColumnModel();
        JTable selectedTable = new JTable(columnModel);
        TableSupport.configure(selectedTable, true);
        UiSizing.setColumnPreferredWidth(selectedTable.getColumnModel().getColumn(0), 180);
        UiSizing.setColumnPreferredWidth(selectedTable.getColumnModel().getColumn(1), 70);
        JButton addColumn = new JButton("Add →");
        JButton removeColumn = new JButton("Remove");
        JButton upButton = new JButton("Up");
        JButton downButton = new JButton("Down");
        JButton saveButton = new JButton("Create");
        JButton cancelButton = new JButton("Cancel");
        JLabel hint = new JLabel("Columns are indexed in the order shown; check Desc for descending order.");

        JPanel form = new JPanel(new BorderLayout(0, 6));
        form.setBorder(UiSizing.emptyBorder(8, 8, 4, 8));
        JPanel fields = new JPanel(new GridLayout(0, 1, 4, 4));
        fields.add(new JLabel("Index name:"));
        fields.add(nameField);
        fields.add(uniqueCheck);
        form.add(fields, BorderLayout.NORTH);
        JPanel columnsPanel = new JPanel(new BorderLayout(6, 4));
        JPanel left = new JPanel(new BorderLayout(4, 4));
        left.add(new JLabel("Available columns:"), BorderLayout.NORTH);
        left.add(availableCombo, BorderLayout.CENTER);
        JPanel leftButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        leftButtons.add(addColumn);
        left.add(leftButtons, BorderLayout.SOUTH);
        JPanel right = new JPanel(new BorderLayout(4, 4));
        right.add(new JLabel("Index columns (ordered):"), BorderLayout.NORTH);
        right.add(new JScrollPane(selectedTable), BorderLayout.CENTER);
        JPanel rightButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        rightButtons.add(removeColumn);
        rightButtons.add(upButton);
        rightButtons.add(downButton);
        right.add(rightButtons, BorderLayout.SOUTH);
        columnsPanel.add(left, BorderLayout.WEST);
        columnsPanel.add(right, BorderLayout.CENTER);
        JPanel center = new JPanel(new BorderLayout());
        center.add(columnsPanel, BorderLayout.CENTER);
        center.add(hint, BorderLayout.SOUTH);
        form.add(center, BorderLayout.CENTER);
        JPanel buttons = DialogButtons.panel(
                DialogButtons.primary(saveButton), DialogButtons.cancel(cancelButton));
        JPanel south = new JPanel(new BorderLayout());
        south.setBorder(UiSizing.emptyBorder(4, 8, 8, 8));
        south.add(buttons, BorderLayout.EAST);

        addColumn.addActionListener(e -> {
            Object selected = availableCombo.getSelectedItem();
            if (selected != null) {
                columnModel.add(selected.toString());
            }
        });
        removeColumn.addActionListener(e -> {
            int index = selectedTable.getSelectedRow();
            if (index >= 0) {
                columnModel.remove(index);
            }
        });
        upButton.addActionListener(e -> {
            int index = selectedTable.getSelectedRow();
            if (index > 0) {
                columnModel.move(index, index - 1);
                selectedTable.setRowSelectionInterval(index - 1, index - 1);
            }
        });
        downButton.addActionListener(e -> {
            int index = selectedTable.getSelectedRow();
            if (index >= 0 && index < columnModel.getRowCount() - 1) {
                columnModel.move(index, index + 1);
                selectedTable.setRowSelectionInterval(index + 1, index + 1);
            }
        });
        cancelButton.addActionListener(e -> dialog.dispose());
        saveButton.addActionListener(e -> {
            if (selectedTable.isEditing()) {
                selectedTable.getCellEditor().stopCellEditing();
            }
            IndexService.CreateSpec spec = new IndexService.CreateSpec(nameField.getText(),
                    uniqueCheck.isSelected(), columnModel.columns());
            saveButton.setEnabled(false);
            context.runSchemaTaskAsync("Creating index…", ws -> IndexService.createIndex(ws, ref, spec),
                    created -> {
                        context.status("Created index \"" + created.name() + "\"");
                        dialog.dispose();
                        onCreated.accept(created.name());
                        refreshManager.accept("Created index \"" + created.name() + "\"");
                    }, failure -> {
                        if (!dialog.isDisplayable()) {
                            return;
                        }
                        saveButton.setEnabled(true);
                        Dialogs.showError(dialog, "Could Not Create Index", failure.message());
                    });
        });
        dialog.getContentPane().setLayout(new BorderLayout());
        dialog.getContentPane().add(form, BorderLayout.CENTER);
        dialog.getContentPane().add(south, BorderLayout.SOUTH);
        DialogButtons.setDefaultButton(dialog.getRootPane(), saveButton);
        Dialogs.installKeyboard(dialog.getRootPane(), saveButton, dialog::dispose);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(480, 320),
                UiSizing.logicalDimension(640, 420));
        Dialogs.firstFocus(dialog, nameField);
        dialog.setLocationRelativeTo(owner);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
    }

    private static final class IndexColumnRow {
        final String column;
        boolean descending;

        IndexColumnRow(String column, boolean descending) {
            this.column = column;
            this.descending = descending;
        }
    }

    private static final class IndexColumnModel extends AbstractTableModel {
        private static final String[] COLUMNS = {"Column", "Desc"};
        private final List<IndexColumnRow> rows = new ArrayList<>();

        void add(String column) {
            for (IndexColumnRow row : rows) {
                if (row.column.equals(column)) {
                    return;
                }
            }
            rows.add(new IndexColumnRow(column, false));
            fireTableRowsInserted(rows.size() - 1, rows.size() - 1);
        }

        void remove(int index) {
            rows.remove(index);
            fireTableDataChanged();
        }

        void move(int from, int to) {
            IndexColumnRow row = rows.remove(from);
            rows.add(to, row);
            fireTableRowsUpdated(Math.min(from, to), Math.max(from, to));
        }

        List<IndexInfo.IndexColumn> columns() {
            return rows.stream().map(r -> new IndexInfo.IndexColumn(r.column, r.descending)).toList();
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return COLUMNS.length;
        }

        @Override
        public String getColumnName(int column) {
            return COLUMNS[column];
        }

        @Override
        public Class<?> getColumnClass(int columnIndex) {
            return columnIndex == 1 ? Boolean.class : String.class;
        }

        @Override
        public boolean isCellEditable(int rowIndex, int columnIndex) {
            return columnIndex == 1;
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            IndexColumnRow row = rows.get(rowIndex);
            return columnIndex == 0 ? row.column : row.descending;
        }

        @Override
        public void setValueAt(Object value, int rowIndex, int columnIndex) {
            if (columnIndex == 1) {
                rows.get(rowIndex).descending = Boolean.TRUE.equals(value);
                fireTableRowsUpdated(rowIndex, rowIndex);
            }
        }
    }

    private static final class IndexTableModel extends AbstractTableModel {
        private static final String[] COLUMNS = {"Index", "Unique", "Columns", "Type"};
        private List<IndexInfo> indexes = new ArrayList<>();

        void setIndexes(List<IndexInfo> list) {
            indexes = new ArrayList<>(list);
            fireTableDataChanged();
        }

        @Override
        public int getRowCount() {
            return indexes.size();
        }

        @Override
        public int getColumnCount() {
            return COLUMNS.length;
        }

        @Override
        public String getColumnName(int column) {
            return COLUMNS[column];
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            IndexInfo index = indexes.get(rowIndex);
            return switch (columnIndex) {
                case 0 -> index.name();
                case 1 -> index.unique() ? "Yes" : "No";
                case 2 -> index.columns().stream()
                        .map(c -> c.columnName() + (c.descending() ? " DESC" : " ASC"))
                        .reduce((a, b) -> a + ", " + b).orElse("");
                default -> index.primaryKey() ? "PRIMARY KEY"
                        : (index.unique() ? "UNIQUE INDEX" : "INDEX");
            };
        }
    }
}
