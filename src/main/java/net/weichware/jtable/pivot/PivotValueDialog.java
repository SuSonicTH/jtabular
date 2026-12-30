package net.weichware.jtable.pivot;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TableMeta;

import net.weichware.jtable.ui.Dialogs;
import net.weichware.jtable.ui.ThemeColors;
import net.weichware.jtable.ui.DialogButtons;
import net.weichware.jtable.ui.FormLayout;
import net.weichware.jtable.ui.UiSizing;
import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.util.UUID;
import java.util.function.Function;

/** Modal editor for one pivot value measure (aggregation, expression, show-as mode, format). */
public final class PivotValueDialog {

    private PivotValueDialog() {
    }

    public static PivotSpec.Value show(Component parent, TableMeta sourceMeta, PivotSpec spec,
                                       PivotSpec.Value existing, String defaultColumn,
                                       DisplayFormats formats,
                                       Function<PivotSpec.Value, String> validator) {
        JDialog dialog = Dialogs.modal(parent, existing == null ? "Add Value Field" : "Value Field Settings");

        JTextField captionField = new JTextField(existing == null ? "" : existing.caption(), 20);
        JComboBox<PivotSpec.Aggregation> aggregationCombo =
                new JComboBox<>(PivotSpec.Aggregation.values());
        aggregationCombo.setRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(javax.swing.JList<?> list, Object value, int index,
                                                          boolean selected, boolean focus) {
                return super.getListCellRendererComponent(list,
                        value instanceof PivotSpec.Aggregation a ? a.displayName() : value,
                        index, selected, focus);
            }
        });
        JComboBox<String> columnCombo = new JComboBox<>();
        for (ColumnMeta column : sourceMeta.columns()) {
            columnCombo.addItem(column.name());
        }
        JTextField expressionField = new JTextField(existing == null ? "" : existing.expression(), 24);
        expressionField.setToolTipText("Optional expression over source columns, e.g. QTY * PRICE");
        JTextField percentileField = new JTextField(existing == null || existing.percentile() == null ? "50"
                : trimNumber(existing.percentile()), 8);
        JComboBox<PivotSpec.DisplayMode> modeCombo = new JComboBox<>(PivotSpec.DisplayMode.values());
        modeCombo.setRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(javax.swing.JList<?> list, Object value, int index,
                                                          boolean selected, boolean focus) {
                return super.getListCellRendererComponent(list,
                        value instanceof PivotSpec.DisplayMode m ? m.displayName() : value,
                        index, selected, focus);
            }
        });
        JComboBox<String> baseFieldCombo = new JComboBox<>();
        JTextField formatField = new JTextField(existing == null ? "" : existing.numberFormat(), 16);
        formatField.setToolTipText("Optional DecimalFormat pattern; blank uses the default");

        FormLayout panel = new FormLayout();
        panel.setBorder(UiSizing.emptyBorder(10, 10, 6, 10));
        panel.addRow("caption", "Caption (blank = auto):", captionField, null);
        panel.addRow("aggregation", "Aggregation:", aggregationCombo, null);
        panel.addRow("column", "Source column:", columnCombo, null);
        panel.addRow("expression", "Expression (optional):", expressionField, null);
        panel.addRow("percentile", "Percentile (0–100):", percentileField, null);
        panel.addRow("mode", "Show values as:", modeCombo, null);
        panel.addRow("baseField", "Base field:", baseFieldCombo, null);
        panel.addRow("format", "Number format:", formatField, null);
        JLabel hint = new JLabel("<html>Custom expressions support source columns, numbers, + - * /, parentheses, "
                + "and functions ABS, ROUND, COALESCE, NULLIF, UPPER, LOWER, TRIM, LENGTH, CEIL, FLOOR, CAST.</html>");
        hint.setForeground(ThemeColors.mutedForeground());
        panel.addFullRow(hint);

        if (existing != null && existing.column().isBlank()) {
            if (columnCombo.getItemCount() == 0) {
                columnCombo.addItem("");
            }
        }
        if (existing != null) {
            aggregationCombo.setSelectedItem(existing.aggregation());
            if (existing.column().isBlank() && columnCombo.getItemCount() > 0
                    && existing.aggregation() == PivotSpec.Aggregation.COUNT_ROWS) {
                columnCombo.setSelectedIndex(0);
            } else if (!existing.column().isBlank()) {
                columnCombo.setSelectedItem(existing.column());
            }
            modeCombo.setSelectedItem(existing.displayMode());
        } else {
            ColumnMeta defaultMeta = defaultColumn == null ? null : sourceMeta.column(defaultColumn);
            aggregationCombo.setSelectedItem(defaultMeta != null && defaultMeta.category().isNumeric()
                    ? PivotSpec.Aggregation.SUM : PivotSpec.Aggregation.COUNT);
            if (defaultColumn != null) {
                columnCombo.setSelectedItem(defaultColumn);
            }
            modeCombo.setSelectedItem(PivotSpec.DisplayMode.VALUE);
        }

        String[] baseSelection = {existing == null ? "" : existing.baseField()};
        Runnable updateEnabled = () -> {
            PivotSpec.Aggregation agg = (PivotSpec.Aggregation) aggregationCombo.getSelectedItem();
            boolean percentile = agg != null && agg.percentile();
            percentileField.setEnabled(percentile);
            boolean countRows = agg == PivotSpec.Aggregation.COUNT_ROWS;
            columnCombo.setEnabled(!countRows);
            expressionField.setEnabled(!countRows);
            PivotSpec.DisplayMode mode = (PivotSpec.DisplayMode) modeCombo.getSelectedItem();
            boolean needsBase = mode == PivotSpec.DisplayMode.PERCENT_PARENT_TOTAL
                    || mode == PivotSpec.DisplayMode.RUNNING_COLUMNS
                    || mode == PivotSpec.DisplayMode.RUNNING_ROWS;
            baseFieldCombo.setEnabled(needsBase);
            Object selectedBase = baseFieldCombo.getSelectedItem();
            String currentBase = selectedBase == null ? baseSelection[0]
                    : ("(none)".equals(selectedBase.toString()) ? "" : selectedBase.toString());
            updateBaseFields(spec, mode, baseFieldCombo, currentBase);
            Object rebuilt = baseFieldCombo.getSelectedItem();
            baseSelection[0] = rebuilt == null || "(none)".equals(rebuilt.toString()) ? ""
                    : rebuilt.toString();
        };
        aggregationCombo.addActionListener(e -> updateEnabled.run());
        modeCombo.addActionListener(e -> updateEnabled.run());
        updateEnabled.run();

        JButton ok = new JButton("OK");
        JButton cancel = new JButton("Cancel");
        cancel.addActionListener(e -> dialog.dispose());
        ok.addActionListener(e -> {
            panel.clearErrors();
            PivotSpec.Aggregation agg = (PivotSpec.Aggregation) aggregationCombo.getSelectedItem();
            String column = columnCombo.getSelectedItem() == null ? ""
                    : columnCombo.getSelectedItem().toString();
            String expression = expressionField.getText() == null ? "" : expressionField.getText().trim();
            Double percentile = null;
            if (agg != null && agg.percentile()) {
                try {
                    percentile = Double.parseDouble(percentileField.getText().trim());
                    if (percentile < 0 || percentile > 100 || Double.isNaN(percentile)) {
                        throw new NumberFormatException();
                    }
                } catch (NumberFormatException ex) {
                    panel.setFieldError("percentile", "Percentile must be a number between 0 and 100");
                    panel.focusFirstInvalid();
                    return;
                }
            }
            PivotSpec.DisplayMode mode = (PivotSpec.DisplayMode) modeCombo.getSelectedItem();
            String base = baseFieldCombo.getSelectedItem() == null ? ""
                    : baseFieldCombo.getSelectedItem().toString();
            if ("(none)".equals(base)) {
                base = "";
            }
            String id = existing == null ? "v" + UUID.randomUUID().toString().substring(0, 8) : existing.id();
            PivotSpec.Value value = new PivotSpec.Value(id, captionField.getText().trim(), agg, column,
                    expression, percentile, mode, base, formatField.getText().trim());
            String error = validator == null ? null : validator.apply(value);
            if (error != null) {
                panel.setGeneralError(error);
                panel.focusFirstInvalid();
                return;
            }
            dialog.getRootPane().putClientProperty("value", value);
            dialog.dispose();
        });

        JPanel content = new JPanel(new BorderLayout());
        content.add(panel, BorderLayout.CENTER);
        content.add(DialogButtons.panel(DialogButtons.primary(ok), DialogButtons.cancel(cancel)),
                BorderLayout.SOUTH);
        dialog.setContentPane(content);
        DialogButtons.setDefaultButton(dialog.getRootPane(), ok);
        Dialogs.installKeyboard(dialog.getRootPane(), ok, dialog::dispose);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(460, 360),
                UiSizing.logicalDimension(620, 520));
        Dialogs.firstFocus(dialog, captionField);
        dialog.setLocationRelativeTo(parent);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
        Object result = dialog.getRootPane().getClientProperty("value");
        return result instanceof PivotSpec.Value value ? value : null;
    }

    private static void updateBaseFields(PivotSpec spec, PivotSpec.DisplayMode mode,
                                         JComboBox<String> combo, String current) {
        DefaultComboBoxModel<String> model = new DefaultComboBoxModel<>();
        model.addElement("(none)");
        if (mode == PivotSpec.DisplayMode.RUNNING_ROWS) {
            for (PivotSpec.AxisField field : spec.rows()) {
                model.addElement(field.field());
            }
        } else if (mode == PivotSpec.DisplayMode.RUNNING_COLUMNS) {
            for (PivotSpec.AxisField field : spec.columns()) {
                model.addElement(field.field());
            }
        } else if (mode == PivotSpec.DisplayMode.PERCENT_PARENT_TOTAL) {
            for (PivotSpec.AxisField field : spec.rows()) {
                model.addElement(field.field());
            }
            for (PivotSpec.AxisField field : spec.columns()) {
                model.addElement(field.field());
            }
        }
        combo.setModel(model);
        if (current != null && !current.isBlank()) {
            boolean found = false;
            for (int i = 0; i < model.getSize(); i++) {
                if (current.equals(model.getElementAt(i))) {
                    combo.setSelectedItem(current);
                    found = true;
                    break;
                }
            }
            if (!found) {
                combo.setSelectedIndex(0);
            }
        }
    }

    private static void add(JPanel panel, GridBagConstraints gc, int row, String label, Component field,
                            int width) {
        gc.gridx = 0;
        gc.gridy = row;
        gc.gridwidth = 1;
        gc.weightx = 0;
        panel.add(new JLabel(label), gc);
        gc.gridx = 1;
        gc.gridwidth = width;
        gc.weightx = 1;
        panel.add(field, gc);
    }

    private static String trimNumber(double value) {
        if (value == Math.rint(value)) {
            return Long.toString((long) value);
        }
        return Double.toString(value);
    }
}
