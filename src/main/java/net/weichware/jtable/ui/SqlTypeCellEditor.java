package net.weichware.jtable.ui;

import javax.swing.AbstractCellEditor;
import javax.swing.JButton;
import javax.swing.JTable;
import javax.swing.table.TableCellEditor;
import java.awt.Component;
import java.util.Optional;

/** Table-cell editor that opens the shared type selector when its button is clicked. */
final class SqlTypeCellEditor extends AbstractCellEditor implements TableCellEditor {

    private final JButton button = new JButton();
    private final boolean allowCustom;
    private String value = "";

    SqlTypeCellEditor(boolean allowCustom) {
        this.allowCustom = allowCustom;
        button.setToolTipText("Choose the column type and its parameters");
        button.addActionListener(e -> chooseType());
    }

    private void chooseType() {
        Optional<String> chosen = SqlTypeDialog.edit(button, value, allowCustom);
        if (chosen.isPresent()) {
            value = chosen.get();
            fireEditingStopped();
        } else {
            fireEditingCanceled();
        }
    }

    @Override
    public Component getTableCellEditorComponent(JTable table, Object value, boolean isSelected,
                                                 int row, int column) {
        this.value = value == null ? "" : value.toString();
        button.setText(this.value);
        return button;
    }

    @Override
    public Object getCellEditorValue() {
        return value;
    }
}
