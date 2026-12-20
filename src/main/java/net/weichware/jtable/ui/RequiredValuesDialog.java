package net.weichware.jtable.ui;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.TypeConverter;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/** Small dialog collecting typed values for NOT NULL columns without defaults when adding a row. */
public final class RequiredValuesDialog {

    private RequiredValuesDialog() {
    }

    public static Optional<Map<String, Object>> show(Component parent, List<ColumnMeta> required,
                                                     DisplayFormats formats) {
        DisplayFormats effective = formats == null ? DisplayFormats.defaults() : formats;
        return show(parent, required, column -> effective);
    }

    public static Optional<Map<String, Object>> show(Component parent, List<ColumnMeta> required,
                                                     Function<ColumnMeta, DisplayFormats> columnFormats) {
        if (required == null || required.isEmpty()) {
            return Optional.of(Map.of());
        }
        for (ColumnMeta column : required) {
            if (!column.category().isEditable() && !column.isClob()) {
                JOptionPane.showMessageDialog(parent,
                        "Cannot add a row: required column \"" + column.name() + "\" ("
                                + column.displayType() + ") cannot be entered in this dialog.\n"
                                + "Allow NULL, provide a default value, or use the SQL console (M2).",
                        "Required values", JOptionPane.ERROR_MESSAGE);
                return Optional.empty();
            }
        }
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = new JDialog(owner, "Required values", JDialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        Map<String, JTextField> fields = new LinkedHashMap<>();
        Map<String, JCheckBox> booleans = new LinkedHashMap<>();
        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        GridBagConstraints gc = new GridBagConstraints();
        gc.insets = new Insets(4, 4, 4, 4);
        gc.anchor = GridBagConstraints.WEST;
        int row = 0;
        for (ColumnMeta column : required) {
            gc.gridx = 0;
            gc.gridy = row;
            gc.weightx = 0;
            gc.fill = GridBagConstraints.NONE;
            form.add(new JLabel(column.name() + " (" + column.displayType() + "):"), gc);
            gc.gridx = 1;
            gc.weightx = 1;
            gc.fill = GridBagConstraints.HORIZONTAL;
            if (column.category() == DataCategory.BOOLEAN) {
                JCheckBox box = new JCheckBox();
                booleans.put(column.name(), box);
                form.add(box, gc);
            } else {
                JTextField field = new JTextField(22);
                fields.put(column.name(), field);
                form.add(field, gc);
            }
            row++;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        JButton ok = new JButton("OK");
        JButton cancel = new JButton("Cancel");
        ok.addActionListener(e -> {
            Map<String, Object> values = new LinkedHashMap<>();
            try {
                for (ColumnMeta column : required) {
                    Object value;
                    if (column.category() == DataCategory.BOOLEAN) {
                        value = booleans.get(column.name()).isSelected();
                    } else if (column.isClob()) {
                        // CLOB is read-only for inline grid editing but can be collected as text here.
                        value = fields.get(column.name()).getText();
                    } else {
                        String text = fields.get(column.name()).getText();
                        DisplayFormats effective = columnFormats == null ? null : columnFormats.apply(column);
                        value = TypeConverter.parseForColumn(text, column,
                                effective == null ? DisplayFormats.defaults() : effective);
                        if (value == null) {
                            throw new IllegalArgumentException("Column \"" + column.name() + "\" requires a value");
                        }
                    }
                    values.put(column.name(), value);
                }
            } catch (IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(dialog, ex.getMessage(), "Invalid value", JOptionPane.ERROR_MESSAGE);
                return;
            }
            result.clear();
            result.putAll(values);
            dialog.dispose();
        });
        cancel.addActionListener(e -> dialog.dispose());
        dialog.getRootPane().setDefaultButton(ok);
        dialog.getRootPane().registerKeyboardAction(e -> dialog.dispose(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), javax.swing.JComponent.WHEN_IN_FOCUSED_WINDOW);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(ok);
        buttons.add(cancel);
        dialog.getContentPane().setLayout(new BorderLayout());
        dialog.getContentPane().add(form, BorderLayout.CENTER);
        dialog.getContentPane().add(buttons, BorderLayout.SOUTH);
        dialog.pack();
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
        return result.isEmpty() ? Optional.empty() : Optional.of(result);
    }
}
