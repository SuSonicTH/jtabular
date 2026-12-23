package net.weichware.jtable.pivot;

import net.weichware.jtable.ui.UiSizing;
import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;

/** Modal sort editor for one row or column axis field (by member value or by a measure). */
public final class PivotAxisSortDialog {

    private PivotAxisSortDialog() {
    }

    public static PivotSpec.AxisField show(Component parent, PivotSpec spec, PivotSpec.AxisField field) {
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = new JDialog(owner, "Sort: " + field.field(), JDialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);

        JRadioButton byKey = new JRadioButton("By member value", field.measureSort() == null);
        JRadioButton byMeasure = new JRadioButton("By measure total", field.measureSort() != null);
        ButtonGroup group = new ButtonGroup();
        group.add(byKey);
        group.add(byMeasure);
        JComboBox<String> direction = new JComboBox<>(new String[]{"Ascending", "Descending"});
        if (field.measureSort() != null) {
            direction.setSelectedItem(field.measureSort().descending() ? "Descending" : "Ascending");
        } else {
            direction.setSelectedItem(field.descending() ? "Descending" : "Ascending");
        }
        JComboBox<String> measureCombo = new JComboBox<>();
        for (PivotSpec.Value value : spec.values()) {
            measureCombo.addItem(value.effectiveCaption());
        }
        int selectedMeasure = 0;
        if (field.measureSort() != null) {
            for (int i = 0; i < spec.values().size(); i++) {
                if (spec.values().get(i).id().equals(field.measureSort().valueId())) {
                    selectedMeasure = i;
                    break;
                }
            }
        }
        if (measureCombo.getItemCount() > 0) {
            measureCombo.setSelectedIndex(selectedMeasure);
        }
        Runnable enable = () -> {
            boolean measure = byMeasure.isSelected();
            measureCombo.setEnabled(measure && measureCombo.getItemCount() > 0);
            byMeasure.setEnabled(measureCombo.getItemCount() > 0);
        };
        byKey.addActionListener(e -> enable.run());
        byMeasure.addActionListener(e -> enable.run());
        enable.run();

        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(UiSizing.emptyBorder(10, 10, 6, 10));
        GridBagConstraints gc = new GridBagConstraints();
        UiSizing.setInsets(gc, 3, 4, 3, 4);
        gc.anchor = GridBagConstraints.WEST;
        gc.gridx = 0;
        gc.gridy = 0;
        gc.gridwidth = 2;
        panel.add(byKey, gc);
        gc.gridy = 1;
        gc.gridx = 1;
        gc.gridwidth = 1;
        panel.add(measureCombo, gc);
        gc.gridx = 0;
        gc.gridwidth = 1;
        panel.add(byMeasure, gc);
        gc.gridx = 0;
        gc.gridy = 2;
        panel.add(new JLabel("Direction:"), gc);
        gc.gridx = 1;
        panel.add(direction, gc);
        JLabel hint = new JLabel("Measure sort uses each group's total across the other axis.");
        gc.gridx = 0;
        gc.gridy = 3;
        gc.gridwidth = 2;
        panel.add(hint, gc);

        JButton ok = new JButton("OK");
        JButton cancel = new JButton("Cancel");
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 4));
        buttons.add(ok);
        buttons.add(cancel);
        cancel.addActionListener(e -> dialog.dispose());
        ok.addActionListener(e -> {
            boolean desc = "Descending".equals(direction.getSelectedItem());
            PivotSpec.AxisField updated;
            if (byMeasure.isSelected() && measureCombo.getItemCount() > 0
                    && measureCombo.getSelectedIndex() >= 0) {
                String valueId = spec.values().get(measureCombo.getSelectedIndex()).id();
                updated = new PivotSpec.AxisField(field.field(), false,
                        new PivotSpec.MeasureSort(valueId, desc));
            } else {
                updated = new PivotSpec.AxisField(field.field(), desc, null);
            }
            dialog.getRootPane().putClientProperty("axisField", updated);
            dialog.dispose();
        });

        JPanel content = new JPanel(new BorderLayout());
        content.add(panel, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        dialog.pack();
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
        Object result = dialog.getRootPane().getClientProperty("axisField");
        return result instanceof PivotSpec.AxisField updated ? updated : field;
    }
}
