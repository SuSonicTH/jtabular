package net.weichware.jtable.pivot;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TableMeta;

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
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = new JDialog(owner, existing == null ? "Add Value Field" : "Value Field Settings",
                JDialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);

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

        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(UiSizing.emptyBorder(10, 10, 6, 10));
        GridBagConstraints gc = new GridBagConstraints();
        UiSizing.setInsets(gc, 3, 4, 3, 4);
        gc.anchor = GridBagConstraints.WEST;
        gc.fill = GridBagConstraints.HORIZONTAL;
        int row = 0;
        add(panel, gc, row++, "Caption (blank = auto):", captionField, 2);
        add(panel, gc, row++, "Aggregation:", aggregationCombo, 1);
        add(panel, gc, row++, "Source column:", columnCombo, 1);
        add(panel, gc, row++, "Expression (optional):", expressionField, 2);
        add(panel, gc, row++, "Percentile (0–100):", percentileField, 1);
        add(panel, gc, row++, "Show values as:", modeCombo, 1);
        add(panel, gc, row++, "Base field:", baseFieldCombo, 1);
        add(panel, gc, row++, "Number format:", formatField, 1);
        JLabel hint = new JLabel("<html>Custom expressions support source columns, numbers, + - * /, parentheses, "
                + "and functions ABS, ROUND, COALESCE, NULLIF, UPPER, LOWER, TRIM, LENGTH, CEIL, FLOOR, CAST.</html>");
        hint.setBorder(UiSizing.emptyBorder(4, 4, 4, 4));
        gc.gridx = 0;
        gc.gridy = row++;
        gc.gridwidth = 3;
        panel.add(hint, gc);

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
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 4));
        buttons.add(ok);
        buttons.add(cancel);
        cancel.addActionListener(e -> dialog.dispose());
        ok.addActionListener(e -> {
            PivotSpec.Aggregation agg = (PivotSpec.Aggregation) aggregationCombo.getSelectedItem();
            String column = columnCombo.getSelectedItem() == null ? ""
                    : columnCombo.getSelectedItem().toString();
            String expression = expressionField.getText() == null ? "" : expressionField.getText().trim();
            Double percentile = null;
            if (agg != null && agg.percentile()) {
                try {
                    percentile = Double.parseDouble(percentileField.getText().trim());
                } catch (NumberFormatException ex) {
                    JOptionPane.showMessageDialog(dialog, "Percentile must be a number between 0 and 100",
                            "Invalid value", JOptionPane.WARNING_MESSAGE);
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
                JOptionPane.showMessageDialog(dialog, error, "Invalid value field",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }
            dialog.getRootPane().putClientProperty("value", value);
            dialog.dispose();
        });

        JPanel content = new JPanel(new BorderLayout());
        content.add(panel, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        dialog.pack();
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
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
