package net.weichware.jtable.grid;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TypeConverter;

import net.weichware.jtable.ui.UiSizing;
import javax.swing.AbstractCellEditor;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.math.BigDecimal;
import java.util.EventObject;

/**
 * Cell editor for editable M1 types: text field with typed parse/validation (invalid input
 * keeps the cell in edit mode) and a checkbox for BOOLEAN. Esc cancels, Enter commits.
 */
public final class GridCellEditor extends AbstractCellEditor implements javax.swing.table.TableCellEditor {

    public interface ErrorReporter {
        void report(String message);
    }

    /** Navigation callback invoked after a successful commit (row/column deltas). */
    public interface Navigation {
        void move(int rowDelta, int columnDelta);
    }

    private final JTextField textField = new JTextField();
    private final JCheckBox checkBox = new JCheckBox();
    private final ErrorReporter errorReporter;
    private Navigation navigation;
    private JComponent activeComponent;
    private JTable activeTable;
    private ColumnMeta column;
    private DisplayFormats formats;
    private Object parsedValue;
    private boolean editing;

    public GridCellEditor(ErrorReporter errorReporter) {
        this.errorReporter = errorReporter;
        textField.setFocusTraversalKeysEnabled(false);
        textField.setBorder(UiSizing.emptyBorder(0, 3, 0, 3));
        checkBox.setHorizontalAlignment(JCheckBox.CENTER);
        textField.addActionListener(e -> {
            if (stopCellEditing()) {
                JTable table = activeTable;
                if (table != null) {
                    SwingUtilities.invokeLater(table::requestFocusInWindow);
                }
            }
        });
        checkBox.addActionListener(e -> {
            if (editing && activeComponent == checkBox) {
                if (stopCellEditing()) {
                    JTable table = activeTable;
                    if (table != null) {
                        SwingUtilities.invokeLater(table::requestFocusInWindow);
                    }
                }
            }
        });
        installEscapeKey(textField);
        installEscapeKey(checkBox);
        installNavigationKeys(textField);
        installNavigationKeys(checkBox);
    }

    /** Installs Tab/Shift+Tab and Enter navigation used while a cell is being edited. */
    public void setNavigation(Navigation navigation) {
        this.navigation = navigation;
    }

    private void installNavigationKeys(JComponent component) {
        javax.swing.InputMap input = component.getInputMap(JComponent.WHEN_FOCUSED);
        javax.swing.ActionMap actions = component.getActionMap();
        input.put(KeyStroke.getKeyStroke(KeyEvent.VK_TAB, 0), "jtabEditNextColumn");
        actions.put("jtabEditNextColumn", new javax.swing.AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                finishEditAndMove(0, 1);
            }
        });
        input.put(KeyStroke.getKeyStroke(KeyEvent.VK_TAB, java.awt.event.InputEvent.SHIFT_DOWN_MASK),
                "jtabEditPreviousColumn");
        actions.put("jtabEditPreviousColumn", new javax.swing.AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                finishEditAndMove(0, -1);
            }
        });
        input.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "jtabEditNextRow");
        actions.put("jtabEditNextRow", new javax.swing.AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                finishEditAndMove(1, 0);
            }
        });
    }

    private void finishEditAndMove(int rowDelta, int columnDelta) {
        if (!stopCellEditing()) {
            return;
        }
        if (navigation != null) {
            navigation.move(rowDelta, columnDelta);
        } else if (activeTable != null) {
            JTable table = activeTable;
            SwingUtilities.invokeLater(table::requestFocusInWindow);
        }
    }

    private void installEscapeKey(JComponent component) {
        component.getInputMap(JComponent.WHEN_FOCUSED)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "cancelEdit");
        component.getActionMap().put("cancelEdit", new javax.swing.AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                cancelCellEditing();
                if (activeTable != null) {
                    SwingUtilities.invokeLater(activeTable::requestFocusInWindow);
                }
            }
        });
    }

    @Override
    public Component getTableCellEditorComponent(JTable table, Object value, boolean isSelected,
                                                 int row, int columnIndex) {
        this.activeTable = table;
        TableMeta meta = table.getModel() instanceof VirtualTableModel vtm ? vtm.meta() : null;
        if (meta == null) {
            this.column = null;
        } else {
            int modelColumn = table.convertColumnIndexToModel(columnIndex);
            this.column = meta.columns().get(modelColumn);
            DisplayFormats baseFormats = table.getClientProperty("jtabular.formats") instanceof DisplayFormats f
                    ? f : DisplayFormats.defaults();
            this.formats = table.getClientProperty("jtabular.layout") instanceof
                    net.weichware.jtable.config.ColumnDisplayLayout layout
                    ? layout.formatsFor(this.column, baseFormats) : baseFormats;
        }
        if (column == null) {
            column = fallbackColumn(value);
        }
        parsedValue = value;
        editing = true;
        // Editor components are not in the table hierarchy while idle, so FlatLaf zoom/theme
        // updates do not refresh them automatically; adopt the table's current font on edit.
        textField.setFont(table.getFont());
        checkBox.setFont(table.getFont());
        if (column.category() == DataCategory.BOOLEAN) {
            activeComponent = checkBox;
            checkBox.setSelected(Boolean.TRUE.equals(value));
            return checkBox;
        }
        activeComponent = textField;
        textField.setText(value == null ? "" : editorText(value));
        textField.selectAll();
        return textField;
    }

    private static ColumnMeta fallbackColumn(Object value) {
        return new ColumnMeta("value", java.sql.Types.VARCHAR, "CHARACTER VARYING", 0, 0, true, 1,
                null, false, 0, false, false, DataCategory.TEXT);
    }

    private static String editorText(Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal.toPlainString();
        }
        return value.toString();
    }

    @Override
    public boolean isCellEditable(EventObject anEvent) {
        return true;
    }

    @Override
    public boolean shouldSelectCell(EventObject anEvent) {
        return true;
    }

    @Override
    public boolean stopCellEditing() {
        if (!editing) {
            return super.stopCellEditing();
        }
        if (activeComponent == checkBox) {
            parsedValue = checkBox.isSelected();
            editing = false;
            fireEditingStopped();
            return true;
        }
        try {
            Object value = TypeConverter.parseForColumn(textField.getText(), column,
                    formats == null ? DisplayFormats.defaults() : formats);
            parsedValue = value;
            editing = false;
            fireEditingStopped();
            return true;
        } catch (IllegalArgumentException e) {
            if (errorReporter != null) {
                errorReporter.report(e.getMessage());
            }
            return false;
        }
    }

    @Override
    public void cancelCellEditing() {
        if (editing) {
            editing = false;
            fireEditingCanceled();
        } else {
            super.cancelCellEditing();
        }
    }

    @Override
    public Object getCellEditorValue() {
        return parsedValue;
    }
}
