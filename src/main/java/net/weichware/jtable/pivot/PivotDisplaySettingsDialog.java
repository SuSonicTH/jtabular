package net.weichware.jtable.pivot;

import net.weichware.jtable.config.ColumnDisplay;
import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.StyleRule;
import net.weichware.jtable.model.StyleRuleValidator;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.ui.ColumnDisplaySettingsDialog;
import net.weichware.jtable.ui.StyleRuleEditorPanel;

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
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Per-pivot column display settings and conditional style editor for generated columns. */
public final class PivotDisplaySettingsDialog {

    private PivotDisplaySettingsDialog() {
    }

    public static void show(Component parent, PivotTab tab) {
        if (tab == null) {
            return;
        }
        if (tab.pivotName() == null) {
            JOptionPane.showMessageDialog(parent, "Save the pivot before configuring display settings.",
                    "Display settings", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (tab.result() == null || tab.result().isEmpty()) {
            JOptionPane.showMessageDialog(parent, "There is no pivot result to configure.",
                    "Display settings", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        TableMeta meta = tab.displayTableMeta();
        ColumnDisplayLayout layout = tab.currentDisplayLayout();
        ColumnDisplaySettingsDialog.ColumnModel model = new ColumnDisplaySettingsDialog.ColumnModel(meta, layout);
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = new JDialog(owner, "Display Settings — Pivot \"" + tab.pivotName() + "\"",
                JDialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);

        JTable table = new JTable(model);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        UiSizing.setFontBasedRowHeight(table, 24, 4);
        JComboBox<ColumnDisplay.Alignment> alignmentCombo =
                new JComboBox<>(ColumnDisplay.Alignment.values());
        table.getColumnModel().getColumn(ColumnDisplaySettingsDialog.ColumnModel.COL_ALIGNMENT)
                .setCellEditor(new DefaultCellEditor(alignmentCombo));
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(ColumnDisplaySettingsDialog.ColumnModel.COL_LABEL), 160);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(ColumnDisplaySettingsDialog.ColumnModel.COL_FORMAT), 150);
        table.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);

        JLabel hint = new JLabel("<html>Column names are stable pivot column keys; labels apply to header cells. "
                + "Order controls display order, visibility hides columns, and format overrides apply to numeric "
                + "measure columns (blank = inherited).</html>");
        hint.setBorder(UiSizing.emptyBorder(6, 8, 6, 8));
        JPanel columnsPanel = new JPanel(new BorderLayout());
        columnsPanel.add(hint, BorderLayout.NORTH);
        columnsPanel.add(new JScrollPane(table), BorderLayout.CENTER);

        List<String> columnNames = new ArrayList<>();
        Map<String, String> labels = new LinkedHashMap<>();
        for (ColumnMeta column : meta.columns()) {
            columnNames.add(column.name());
            ColumnDisplay display = layout.display(column.name());
            labels.put(column.name(), display == null ? column.name() : display.label());
        }
        StyleRuleEditorPanel stylePanel = new StyleRuleEditorPanel(tab.ownStyleRules(), columnNames, false,
                rules -> StyleRuleValidator.validate(rules, meta, layout, tab.formats()),
                tab.styleOwnerScope(), tab.styleOwnerId(), labels);
        JTabbedPane tabbed = new JTabbedPane();
        tabbed.addTab("Columns", columnsPanel);
        tabbed.addTab("Conditional Styles", stylePanel);

        JButton save = new JButton("Save");
        JButton cancel = new JButton("Cancel");
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 4));
        buttons.add(save);
        buttons.add(cancel);
        cancel.addActionListener(e -> dialog.dispose());
        save.addActionListener(e -> {
            if (table.isEditing() && !table.getCellEditor().stopCellEditing()) {
                return;
            }
            List<String> errors = new ArrayList<>(model.validationErrors());
            if (!errors.isEmpty()) {
                JOptionPane.showMessageDialog(dialog, String.join("\n", errors),
                        "Invalid display settings", JOptionPane.WARNING_MESSAGE);
                return;
            }
            List<String> saveErrors = tab.saveDisplayAndStyleSettings(model.toDisplays(),
                    stylePanel.getRules());
            if (!saveErrors.isEmpty()) {
                JOptionPane.showMessageDialog(dialog, String.join("\n", saveErrors),
                        "Invalid display settings or conditional style rules",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }
            dialog.dispose();
        });

        JPanel content = new JPanel(new BorderLayout());
        content.add(tabbed, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        UiSizing.setWindowPreferredSize(dialog, 960, 470);
        dialog.pack();
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
    }
}
