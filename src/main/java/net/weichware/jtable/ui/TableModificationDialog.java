package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.grid.TableTab;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TableAlterService;
import net.weichware.jtable.model.TableModification;

import net.weichware.jtable.ui.UiSizing;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Modify Table dialog: add/rename/drop columns, change SQL type/length, nullability, primary
 * key membership and identity, optionally rename the table. Saving delegates to the
 * business-copy alter service (create new + copy/validate + swap/drop with restore attempts).
 */
public final class TableModificationDialog {

    private TableModificationDialog() {
    }

    public static void show(Component parent, AppContext context, TableTab tab) {
        if (tab == null || tab.meta() == null || !tab.isEditableSource() || tab.currentView() != null) {
            JOptionPane.showMessageDialog(parent, "Select an editable base table first.", "Modify Table",
                    JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = new JDialog(owner, "Modify Table: " + tab.ref().displayName(),
                JDialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);

        JTextField tableNameField = new JTextField(tab.ref().name(), 28);
        JPanel namePanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        namePanel.add(new JLabel("Table name:"));
        namePanel.add(tableNameField);

        ColumnModel model = new ColumnModel(tab);
        JTable columnsTable = new JTable(model);
        UiSizing.setRowHeight(columnsTable, 24);
        columnsTable.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
        UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(0), 120);
        UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(1), 160);
        UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(2), 150);
        UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(3), 70);
        UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(4), 85);
        UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(5), 70);
        columnsTable.getColumnModel().getColumn(2).setCellEditor(new SqlTypeCellEditor(true));
        JScrollPane scroll = new JScrollPane(columnsTable);
        scroll.setBorder(BorderFactory.createTitledBorder(
                "Columns (choose type; DECIMAL precision and scale are editable)"));

        JButton addButton = new JButton("Add Column");
        JButton removeButton = new JButton("Remove Column");
        JButton upButton = new JButton("Up");
        JButton downButton = new JButton("Down");
        JPanel columnButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        columnButtons.add(addButton);
        columnButtons.add(removeButton);
        columnButtons.add(upButton);
        columnButtons.add(downButton);

        JButton saveButton = new JButton("Save Changes");
        JButton cancelButton = new JButton("Cancel");
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.add(saveButton);
        buttons.add(cancelButton);
        JPanel south = new JPanel(new BorderLayout());
        south.setBorder(UiSizing.emptyBorder(4, 8, 8, 8));
        south.add(columnButtons, BorderLayout.WEST);
        south.add(buttons, BorderLayout.EAST);

        addButton.addActionListener(e -> {
            if (columnsTable.isEditing()) {
                columnsTable.getCellEditor().stopCellEditing();
            }
            model.addColumn();
            int row = model.getRowCount() - 1;
            columnsTable.setRowSelectionInterval(row, row);
            columnsTable.editCellAt(row, 1);
        });
        removeButton.addActionListener(e -> {
            if (columnsTable.isEditing()) {
                columnsTable.getCellEditor().stopCellEditing();
            }
            int[] rows = columnsTable.getSelectedRows();
            if (rows.length == 0) {
                return;
            }
            model.removeColumns(rows);
            if (model.getRowCount() > 0) {
                columnsTable.setRowSelectionInterval(Math.min(rows[0], model.getRowCount() - 1),
                        Math.min(rows[0], model.getRowCount() - 1));
            }
        });
        upButton.addActionListener(e -> {
            if (columnsTable.isEditing()) {
                columnsTable.getCellEditor().stopCellEditing();
            }
            int row = columnsTable.getSelectedRow();
            if (row > 0 && model.move(row, row - 1)) {
                columnsTable.setRowSelectionInterval(row - 1, row - 1);
            }
        });
        downButton.addActionListener(e -> {
            if (columnsTable.isEditing()) {
                columnsTable.getCellEditor().stopCellEditing();
            }
            int row = columnsTable.getSelectedRow();
            if (row >= 0 && row < model.getRowCount() - 1 && model.move(row, row + 1)) {
                columnsTable.setRowSelectionInterval(row + 1, row + 1);
            }
        });
        cancelButton.addActionListener(e -> dialog.dispose());
        saveButton.addActionListener(e -> {
            if (columnsTable.isEditing()) {
                if (!columnsTable.getCellEditor().stopCellEditing()) {
                    return;
                }
            }
            TableModification spec = new TableModification(tab.ref(), tableNameField.getText(),
                    model.toColumnDefs());
            setEnabled(dialog, false);
            context.runSchemaTaskAsync("Modifying table…", ws -> TableAlterService.alter(ws, spec),
                    result -> {
                        dialog.dispose();
                        if (context.window() != null) {
                            context.window().onTableAltered(result);
                        }
                    }, failure -> {
                        if (failure.partialState()) {
                            dialog.dispose();
                        } else {
                            setEnabled(dialog, true);
                        }
                        JOptionPane.showMessageDialog(dialog, failure.message(), "Table modification failed",
                                JOptionPane.ERROR_MESSAGE);
                    });
        });

        JPanel content = new JPanel(new BorderLayout(0, 6));
        content.setBorder(UiSizing.emptyBorder(8, 8, 4, 8));
        content.add(namePanel, BorderLayout.NORTH);
        content.add(scroll, BorderLayout.CENTER);
        dialog.getContentPane().setLayout(new BorderLayout());
        dialog.getContentPane().add(content, BorderLayout.CENTER);
        dialog.getContentPane().add(south, BorderLayout.SOUTH);
        UiSizing.setWindowSize(dialog, 780, 500);
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
    }

    private static void setEnabled(java.awt.Container container, boolean enabled) {
        for (Component component : container.getComponents()) {
            component.setEnabled(enabled);
            if (component instanceof java.awt.Container nested) {
                setEnabled(nested, enabled);
            }
        }
    }

    private static final class ColumnRow {
        String sourceName;
        boolean generated;
        String name;
        String typeSql;
        boolean nullable;
        boolean primaryKey;
        boolean identity;
        int pkOrder;

        ColumnRow(String sourceName, boolean generated, String name, String typeSql, boolean nullable,
                  boolean primaryKey, boolean identity, int pkOrder) {
            this.sourceName = sourceName;
            this.generated = generated;
            this.name = name;
            this.typeSql = typeSql;
            this.nullable = nullable;
            this.primaryKey = primaryKey;
            this.identity = identity;
            this.pkOrder = pkOrder;
        }
    }

    private static final class ColumnModel extends AbstractTableModel {
        private static final String[] COLUMNS = {"Source", "Name", "Type", "Nullable", "Primary Key", "Identity"};
        private final List<ColumnRow> rows = new ArrayList<>();

        ColumnModel(TableTab tab) {
            for (ColumnMeta column : tab.meta().columns()) {
                rows.add(new ColumnRow(column.name(), column.generated(), column.name(),
                        TableAlterService.sqlType(column), column.nullable(), column.primaryKey(),
                        column.identity(), column.primaryKey() ? column.pkPosition() : 0));
            }
        }

        List<TableModification.ColumnDef> toColumnDefs() {
            List<TableModification.ColumnDef> result = new ArrayList<>();
            for (ColumnRow row : rows) {
                result.add(new TableModification.ColumnDef(row.sourceName, row.name, row.typeSql,
                        row.nullable, row.primaryKey, row.identity, row.primaryKey ? row.pkOrder : 0));
            }
            return result;
        }

        void addColumn() {
            Set<String> used = new HashSet<>();
            for (ColumnRow row : rows) {
                used.add(row.name);
            }
            int suffix = rows.size() + 1;
            String name = "column_" + suffix;
            while (!used.add(name)) {
                suffix++;
                name = "column_" + suffix;
            }
            rows.add(new ColumnRow(null, false, name, "VARCHAR(255)", true, false, false, 0));
            fireTableRowsInserted(rows.size() - 1, rows.size() - 1);
        }

        void removeColumns(int[] selectedRows) {
            List<Integer> sorted = new ArrayList<>();
            for (int row : selectedRows) {
                sorted.add(row);
            }
            sorted.sort(java.util.Comparator.reverseOrder());
            for (int row : sorted) {
                if (row >= 0 && row < rows.size()) {
                    rows.remove(row);
                }
            }
            fireTableDataChanged();
        }

        boolean move(int from, int to) {
            if (from < 0 || from >= rows.size() || to < 0 || to >= rows.size()) {
                return false;
            }
            ColumnRow row = rows.remove(from);
            rows.add(to, row);
            fireTableRowsUpdated(Math.min(from, to), Math.max(from, to));
            return true;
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
            return columnIndex >= 3 ? Boolean.class : String.class;
        }

        @Override
        public boolean isCellEditable(int rowIndex, int columnIndex) {
            if (columnIndex == 0) {
                return false;
            }
            return !rows.get(rowIndex).generated;
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            ColumnRow row = rows.get(rowIndex);
            return switch (columnIndex) {
                case 0 -> row.sourceName == null ? "(new)" : row.sourceName;
                case 1 -> row.name;
                case 2 -> row.typeSql;
                case 3 -> row.nullable;
                case 4 -> row.primaryKey;
                default -> row.identity;
            };
        }

        @Override
        public void setValueAt(Object value, int rowIndex, int columnIndex) {
            ColumnRow row = rows.get(rowIndex);
            if (row.generated) {
                return;
            }
            switch (columnIndex) {
                case 1 -> row.name = value == null ? "" : value.toString().trim();
                case 2 -> row.typeSql = value == null ? "" : value.toString().trim();
                case 3 -> row.nullable = Boolean.TRUE.equals(value);
                case 4 -> {
                    row.primaryKey = Boolean.TRUE.equals(value);
                    if (row.primaryKey) {
                        row.nullable = false;
                    }
                }
                case 5 -> {
                    row.identity = Boolean.TRUE.equals(value);
                    if (row.identity) {
                        row.nullable = false;
                    }
                }
                default -> {
                    // read-only source column
                }
            }
            fireTableRowsUpdated(rowIndex, rowIndex);
        }
    }
}
