package net.weichware.jtable.pivot;

import net.weichware.jtable.ui.Dialogs;
import net.weichware.jtable.ui.DialogButtons;
import net.weichware.jtable.ui.FormLayout;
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
        JDialog dialog = Dialogs.modal(parent, "Sort: " + field.field());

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

        FormLayout panel = new FormLayout();
        panel.setBorder(UiSizing.emptyBorder(10, 10, 6, 10));
        panel.addFullRow(byKey);
        panel.addRow("measure", "Measure:", measureCombo, null);
        panel.addFullRow(byMeasure);
        panel.addRow("direction", "Direction:", direction, null);
        JLabel hint = new JLabel("Measure sort uses each group's total across the other axis.");
        hint.setForeground(net.weichware.jtable.ui.ThemeColors.mutedForeground());
        panel.addFullRow(hint);

        JButton ok = new JButton("OK");
        JButton cancel = new JButton("Cancel");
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
        content.add(DialogButtons.panel(DialogButtons.primary(ok), DialogButtons.cancel(cancel)),
                BorderLayout.SOUTH);
        dialog.setContentPane(content);
        DialogButtons.setDefaultButton(dialog.getRootPane(), ok);
        Dialogs.installKeyboard(dialog.getRootPane(), ok, dialog::dispose);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(360, 240),
                UiSizing.logicalDimension(460, 320));
        Dialogs.firstFocus(dialog, byKey);
        dialog.setLocationRelativeTo(parent);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
        Object result = dialog.getRootPane().getClientProperty("axisField");
        return result instanceof PivotSpec.AxisField updated ? updated : field;
    }
}
