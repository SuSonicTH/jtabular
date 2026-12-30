package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.model.TableDdl;

import net.weichware.jtable.ui.UiSizing;
import javax.swing.BorderFactory;
import javax.swing.DefaultCellEditor;
import javax.swing.JButton;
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
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableColumn;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.Window;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** M1 New Table dialog: table name, column name/type/params/nullable/PK/identity, add/remove/reorder. */
public final class NewTableDialog {

    private NewTableDialog() {
    }

    public static void show(Component parent, AppContext context) {
        JDialog dialog = Dialogs.modal(parent, "New Table");
        JTextField tableNameField = new JTextField("new_table", 24);
        FormLayout nameForm = new FormLayout();
        nameForm.setBorder(UiSizing.emptyBorder(8, 8, 0, 8));
        nameForm.addRow("tableName", "Table name:", tableNameField, null);
        JPanel namePanel = nameForm;

        ColumnTableModel model = new ColumnTableModel();
        JTable table = new JTable(model);
        TableSupport.configure(table, true);
        TableColumn typeColumn = table.getColumnModel().getColumn(1);
        JComboBox<TableDdl.NewColumnType> typeCombo = new JComboBox<>(TableDdl.NewColumnType.values());
        typeCombo.setRenderer((list, value, index, isSelected, cellHasFocus) -> {
            JLabel label = new JLabel(value == null ? "" : value.displayName());
            label.setOpaque(true);
            if (isSelected) {
                label.setBackground(list.getSelectionBackground());
                label.setForeground(list.getSelectionForeground());
            }
            return label;
        });
        typeColumn.setCellEditor(new DefaultCellEditor(typeCombo));
        TableColumn nameCol = table.getColumnModel().getColumn(0);
        UiSizing.setColumnPreferredWidth(nameCol, 140);
        UiSizing.setColumnPreferredWidth(typeColumn, 130);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(2), 60);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(3), 65);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(4), 55);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(5), 70);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(6), 80);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(7), 65);

        JButton addColumn = new JButton("Add Column");
        JButton removeColumn = new JButton("Remove");
        JButton up = new JButton("Up");
        JButton down = new JButton("Down");
        addColumn.addActionListener(e -> {
            if (table.isEditing()) {
                table.getCellEditor().stopCellEditing();
            }
            model.addRow();
            int newRow = model.getRowCount() - 1;
            table.getSelectionModel().setSelectionInterval(newRow, newRow);
        });
        removeColumn.addActionListener(e -> {
            stopEditing(table);
            int row = table.getSelectedRow();
            if (row >= 0 && model.getRowCount() > 1) {
                model.removeRow(row);
                int next = Math.min(row, model.getRowCount() - 1);
                table.getSelectionModel().setSelectionInterval(next, next);
            }
        });
        up.addActionListener(e -> {
            stopEditing(table);
            int row = table.getSelectedRow();
            if (row > 0) {
                model.move(row, row - 1);
                table.getSelectionModel().setSelectionInterval(row - 1, row - 1);
            }
        });
        down.addActionListener(e -> {
            stopEditing(table);
            int row = table.getSelectedRow();
            if (row >= 0 && row < model.getRowCount() - 1) {
                model.move(row, row + 1);
                table.getSelectionModel().setSelectionInterval(row + 1, row + 1);
            }
        });
        JPanel side = new JPanel(new GridLayout(4, 1, 4, 4));
        side.setBorder(UiSizing.emptyBorder(0, 6, 0, 0));
        side.add(addColumn);
        side.add(removeColumn);
        side.add(up);
        side.add(down);

        JPanel center = new JPanel(new BorderLayout());
        center.setBorder(UiSizing.emptyBorder(4, 8, 4, 8));
        center.add(new JScrollPane(table), BorderLayout.CENTER);
        center.add(side, BorderLayout.EAST);

        JButton ok = new JButton("Create Table");
        JButton cancel = new JButton("Cancel");
        ok.addActionListener(e -> {
            stopEditing(table);
            nameForm.clearErrors();
            List<String> modelErrors = model.validationErrors();
            if (!modelErrors.isEmpty()) {
                nameForm.setGeneralError(String.join("\n", modelErrors));
                Dialogs.focusComponent(table);
                return;
            }
            TableDdl.NewTableSpec spec = new TableDdl.NewTableSpec(
                    tableNameField.getText() == null ? "" : tableNameField.getText().trim(), model.toColumns());
            List<String> errors = TableDdl.validate(spec);
            if (!errors.isEmpty()) {
                String joined = String.join("\n", errors);
                String tableNameError = null;
                List<String> remaining = new ArrayList<>();
                for (String error : errors) {
                    String lower = error.toLowerCase(java.util.Locale.ROOT);
                    boolean isTableName = lower.contains("table name") || lower.startsWith("name")
                            || lower.contains("\"name\"");
                    if (isTableName && tableNameError == null) {
                        tableNameError = error;
                    } else {
                        remaining.add(error);
                    }
                }
                if (!remaining.isEmpty()) {
                    nameForm.setGeneralError(String.join("\n", remaining));
                }
                if (tableNameError != null) {
                    nameForm.setFieldError("tableName", tableNameError);
                    if (remaining.isEmpty()) {
                        nameForm.focusFirstInvalid();
                    } else {
                        Dialogs.focusComponent(table);
                    }
                } else {
                    nameForm.setGeneralError(joined);
                    Dialogs.focusComponent(table);
                }
                return;
            }
            ok.setEnabled(false);
            cancel.setEnabled(false);
            context.createTable(spec, error -> {
                ok.setEnabled(true);
                cancel.setEnabled(true);
                nameForm.setGeneralError(error);
                Dialogs.focusComponent(tableNameField);
            }, dialog::dispose);
        });
        cancel.addActionListener(e -> dialog.dispose());
        JPanel buttons = DialogButtons.panel(DialogButtons.primary(ok), DialogButtons.cancel(cancel));
        DialogButtons.setDefaultButton(dialog.getRootPane(), ok);
        Dialogs.installKeyboard(dialog.getRootPane(), ok, dialog::dispose);

        dialog.getContentPane().setLayout(new BorderLayout());
        dialog.getContentPane().add(namePanel, BorderLayout.NORTH);
        dialog.getContentPane().add(center, BorderLayout.CENTER);
        dialog.getContentPane().add(buttons, BorderLayout.SOUTH);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(640, 420),
                UiSizing.logicalDimension(820, 540));
        Dialogs.firstFocus(dialog, tableNameField);
        dialog.setLocationRelativeTo(parent);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
    }

    private static void formFocusNameInvalid(JDialog dialog, JTextField tableNameField) {
        Dialogs.focusComponent(tableNameField);
        java.awt.Toolkit.getDefaultToolkit().beep();
    }

    private static void stopEditing(JTable table) {
        if (table.isEditing()) {
            table.getCellEditor().stopCellEditing();
        }
    }

    private static final class MutableColumn {
        String name;
        TableDdl.NewColumnType type;
        int length = 255;
        int precision = 10;
        int scale = 2;
        boolean nullable = true;
        boolean primaryKey;
        boolean identity;

        MutableColumn(String name, TableDdl.NewColumnType type) {
            this.name = name;
            this.type = type;
        }

        TableDdl.NewColumn toColumn() {
            return new TableDdl.NewColumn(name, type, length, precision, scale, nullable, primaryKey, identity);
        }
    }

    static final class ColumnTableModel extends AbstractTableModel {
        private static final String[] NAMES = {"Name", "Type", "Length", "Precision", "Scale", "Nullable",
                "Primary Key", "Identity"};
        private final List<MutableColumn> rows = new ArrayList<>();
        /** Invalid raw cell text keyed by column identity so row reordering preserves errors. */
        private final Map<MutableColumn, Map<Integer, String>> cellErrors = new IdentityHashMap<>();

        ColumnTableModel() {
            rows.add(new MutableColumn("col_1", TableDdl.NewColumnType.VARCHAR));
        }

        void addRow() {
            int n = rows.size() + 1;
            String name = "col_" + n;
            java.util.Set<String> used = new java.util.HashSet<>();
            for (MutableColumn row : rows) {
                used.add(row.name);
            }
            int suffix = 2;
            while (used.contains(name)) {
                name = "col_" + n + "_" + suffix++;
            }
            rows.add(new MutableColumn(name, TableDdl.NewColumnType.VARCHAR));
            fireTableRowsInserted(rows.size() - 1, rows.size() - 1);
        }

        void removeRow(int row) {
            if (row >= 0 && row < rows.size() && rows.size() > 1) {
                MutableColumn removed = rows.remove(row);
                cellErrors.remove(removed);
                fireTableRowsDeleted(row, row);
            }
        }

        void move(int from, int to) {
            if (from < 0 || from >= rows.size() || to < 0 || to >= rows.size()) {
                return;
            }
            MutableColumn column = rows.remove(from);
            rows.add(to, column);
            fireTableRowsUpdated(Math.min(from, to), Math.max(from, to));
        }

        List<TableDdl.NewColumn> toColumns() {
            List<TableDdl.NewColumn> columns = new ArrayList<>();
            for (MutableColumn row : rows) {
                columns.add(row.toColumn());
            }
            return columns;
        }

        List<String> validationErrors() {
            List<String> messages = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                MutableColumn row = rows.get(i);
                Map<Integer, String> errors = cellErrors.get(row);
                if (errors == null || errors.isEmpty()) {
                    continue;
                }
                String label = "Column " + (i + 1) + (row.name.isBlank() ? "" : " (\"" + row.name + "\")");
                for (Map.Entry<Integer, String> entry : errors.entrySet()) {
                    int column = entry.getKey();
                    if (column == 7) {
                        messages.add(label + ": identity requires an integer type");
                    } else if (column == 2 && !row.type.usesLength()) {
                        continue; // irrelevant field for the current type
                    } else if ((column == 3 || column == 4) && !row.type.usesPrecisionScale()) {
                        continue;
                    } else {
                        String field = switch (column) {
                            case 2 -> "Length";
                            case 3 -> "Precision";
                            default -> "Scale";
                        };
                        messages.add(label + ": " + field + " must be an integer (got \""
                                + entry.getValue() + "\")");
                    }
                }
            }
            return messages;
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return NAMES.length;
        }

        @Override
        public String getColumnName(int column) {
            return NAMES[column];
        }

        @Override
        public Class<?> getColumnClass(int columnIndex) {
            return switch (columnIndex) {
                case 1 -> TableDdl.NewColumnType.class;
                case 2, 3, 4 -> Object.class; // raw text may be invalid and must remain visible
                case 5, 6, 7 -> Boolean.class;
                default -> String.class;
            };
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            MutableColumn row = rows.get(rowIndex);
            Map<Integer, String> errors = cellErrors.get(row);
            return switch (columnIndex) {
                case 0 -> row.name;
                case 1 -> row.type;
                case 2 -> errors != null && errors.containsKey(2) ? errors.get(2) : row.length;
                case 3 -> errors != null && errors.containsKey(3) ? errors.get(3) : row.precision;
                case 4 -> errors != null && errors.containsKey(4) ? errors.get(4) : row.scale;
                case 5 -> row.nullable;
                case 6 -> row.primaryKey;
                case 7 -> row.identity;
                default -> null;
            };
        }

        @Override
        public boolean isCellEditable(int rowIndex, int columnIndex) {
            return true;
        }

        @Override
        public void setValueAt(Object aValue, int rowIndex, int columnIndex) {
            MutableColumn row = rows.get(rowIndex);
            switch (columnIndex) {
                case 0 -> row.name = aValue == null ? "" : aValue.toString();
                case 1 -> {
                    if (aValue instanceof TableDdl.NewColumnType type) {
                        row.type = type;
                        if (!type.isInteger()) {
                            row.identity = false;
                        }
                        removeError(row, 7);
                        if (!type.usesLength()) {
                            removeError(row, 2);
                        }
                        if (!type.usesPrecisionScale()) {
                            removeError(row, 3);
                            removeError(row, 4);
                        }
                    }
                }
                case 2 -> setIntegerCell(row, 2, aValue);
                case 3 -> setIntegerCell(row, 3, aValue);
                case 4 -> setIntegerCell(row, 4, aValue);
                case 5 -> row.nullable = Boolean.TRUE.equals(aValue);
                case 6 -> {
                    row.primaryKey = Boolean.TRUE.equals(aValue);
                    if (row.primaryKey) {
                        row.nullable = false;
                    }
                }
                case 7 -> {
                    boolean wantIdentity = Boolean.TRUE.equals(aValue);
                    if (wantIdentity && !row.type.isInteger()) {
                        row.identity = false;
                        putError(row, 7, "Identity requires an integer type");
                    } else {
                        row.identity = wantIdentity;
                        removeError(row, 7);
                        if (row.identity) {
                            row.nullable = false;
                        }
                    }
                }
                default -> {
                }
            }
            fireTableRowsUpdated(rowIndex, rowIndex);
        }

        private void setIntegerCell(MutableColumn row, int column, Object value) {
            String raw = value == null ? "" : value.toString().trim();
            try {
                int parsed = Integer.parseInt(raw);
                switch (column) {
                    case 2 -> row.length = parsed;
                    case 3 -> row.precision = parsed;
                    case 4 -> row.scale = parsed;
                    default -> {
                    }
                }
                removeError(row, column);
            } catch (NumberFormatException e) {
                boolean applicable = column == 2 ? row.type.usesLength() : row.type.usesPrecisionScale();
                if (applicable) {
                    putError(row, column, value == null ? "" : value.toString());
                } else {
                    removeError(row, column);
                }
            }
        }

        private void putError(MutableColumn row, int column, String value) {
            cellErrors.computeIfAbsent(row, key -> new LinkedHashMap<>()).put(column, value);
        }

        private void removeError(MutableColumn row, int column) {
            Map<Integer, String> errors = cellErrors.get(row);
            if (errors != null) {
                errors.remove(column);
                if (errors.isEmpty()) {
                    cellErrors.remove(row);
                }
            }
        }
    }
}
