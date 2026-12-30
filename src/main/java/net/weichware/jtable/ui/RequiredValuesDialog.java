package net.weichware.jtable.ui;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.TypeConverter;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import java.awt.BorderLayout;
import java.awt.Component;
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
                Dialogs.showError(parent, "Required Values",
                        "Cannot add a row: required column \"" + column.name() + "\" ("
                                + column.displayType() + ") cannot be entered in this dialog.\n"
                                + "Allow NULL, provide a default value, or use the SQL console.");
                return Optional.empty();
            }
        }
        JDialog dialog = Dialogs.modal(parent, "Required Values");
        Map<String, JTextField> fields = new LinkedHashMap<>();
        Map<String, JCheckBox> booleans = new LinkedHashMap<>();
        FormLayout form = new FormLayout();
        form.setBorder(UiSizing.emptyBorder(10, 10, 4, 10));
        for (ColumnMeta column : required) {
            String label = column.name() + " (" + column.displayType() + "):";
            if (column.category() == DataCategory.BOOLEAN) {
                JCheckBox box = new JCheckBox();
                booleans.put(column.name(), box);
                form.addRow(column.name(), label, box, null);
            } else {
                JTextField field = new JTextField(22);
                fields.put(column.name(), field);
                form.addRow(column.name(), label, field, null);
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        JButton ok = new JButton("OK");
        JButton cancel = new JButton("Cancel");
        ok.addActionListener(e -> {
            form.clearErrors();
            Map<String, Object> values = new LinkedHashMap<>();
            boolean valid = true;
            for (ColumnMeta column : required) {
                try {
                    Object value;
                    if (column.category() == DataCategory.BOOLEAN) {
                        value = booleans.get(column.name()).isSelected();
                    } else if (column.isClob()) {
                        value = fields.get(column.name()).getText();
                    } else {
                        String text = fields.get(column.name()).getText();
                        DisplayFormats effective = columnFormats == null ? null : columnFormats.apply(column);
                        value = TypeConverter.parseForColumn(text, column,
                                effective == null ? DisplayFormats.defaults() : effective);
                        if (value == null) {
                            form.setFieldError(column.name(),
                                    "Column \"" + column.name() + "\" requires a value");
                            valid = false;
                            continue;
                        }
                    }
                    values.put(column.name(), value);
                } catch (IllegalArgumentException ex) {
                    form.setFieldError(column.name(), ex.getMessage());
                    valid = false;
                }
            }
            if (!valid) {
                form.focusFirstInvalid();
                return;
            }
            result.clear();
            result.putAll(values);
            dialog.dispose();
        });
        cancel.addActionListener(e -> dialog.dispose());
        DialogButtons.setDefaultButton(dialog.getRootPane(), ok);
        JPanel buttons = DialogButtons.panel(DialogButtons.primary(ok), DialogButtons.cancel(cancel));
        JScrollPane scroll = new JScrollPane(form);
        scroll.setBorder(null);
        JPanel content = new JPanel(new BorderLayout());
        content.add(scroll, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(380, 220),
                UiSizing.logicalDimension(500, Math.max(260, 200 + required.size() * 56)));
        Dialogs.installKeyboard(dialog.getRootPane(), ok, dialog::dispose);
        if (!fields.isEmpty()) {
            Dialogs.firstFocus(dialog, fields.values().iterator().next());
        } else if (!booleans.isEmpty()) {
            Dialogs.firstFocus(dialog, booleans.values().iterator().next());
        }
        dialog.setLocationRelativeTo(parent);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
        dialog.dispose();
        return result.isEmpty() ? Optional.empty() : Optional.of(result);
    }
}
