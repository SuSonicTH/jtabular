package net.weichware.jtable.views;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.grid.TableTab;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.ui.WaitCursor;

import net.weichware.jtable.ui.Dialogs;
import net.weichware.jtable.ui.DialogButtons;
import net.weichware.jtable.ui.FormLayout;
import net.weichware.jtable.ui.ThemeColors;
import net.weichware.jtable.ui.UiSizing;
import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.util.Comparator;
import java.util.List;

/**
 * Saves the SELECT statement of an SQL result tab as a named read-only saved view attached
 * to a chosen base table.
 */
public final class SaveResultAsViewDialog {

    private SaveResultAsViewDialog() {
    }

    public static void show(Component parent, AppContext context, TableTab resultTab) {
        if (resultTab == null || !resultTab.isResultTab()) {
            return;
        }
        String sql = resultTab.resultSource().sqlText();
        if (sql == null || sql.isBlank()) {
            Dialogs.showMessage(parent, "Save Result as View",
                    "This result does not retain its SELECT statement.");
            return;
        }
        List<TableRef> tables;
        try {
            tables = context.workspace().listTables().stream()
                    .sorted(Comparator.comparing(TableRef::displayName, String.CASE_INSENSITIVE_ORDER))
                    .toList();
        } catch (RuntimeException e) {
            Dialogs.showError(parent, "Could Not Load Tables", ViewService.messageOf(e));
            return;
        }
        if (tables.isEmpty()) {
            Dialogs.showMessage(parent, "Save Result as View",
                    "Create a base table before saving a view. Saved views belong to a base table.");
            return;
        }

        JDialog dialog = Dialogs.modal(parent, "Save Result as View");

        JTextField nameField = new JTextField(28);
        JComboBox<TableRef> tableCombo = new JComboBox<>(tables.toArray(new TableRef[0]));
        tableCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                          boolean isSelected, boolean cellHasFocus) {
                Object display = value instanceof TableRef ref ? ref.displayName() : value;
                return super.getListCellRendererComponent(list, display, index, isSelected, cellHasFocus);
            }
        });
        JTextArea sqlArea = new JTextArea(sql);
        sqlArea.setEditable(false);
        UiSizing.keepMonospacedFont(sqlArea);
        sqlArea.setLineWrap(false);
        sqlArea.setCaretPosition(0);
        JButton saveButton = new JButton("Save");
        JButton cancelButton = new JButton("Cancel");

        FormLayout form = new FormLayout();
        form.setBorder(UiSizing.emptyBorder(8, 8, 4, 8));
        form.addRow("name", "View name:", nameField, null);
        form.addRow("table", "Base table:", tableCombo, null);

        JPanel sqlPanel = new JPanel(new BorderLayout(0, 4));
        sqlPanel.setBorder(UiSizing.emptyBorder(4, 6, 4, 6));
        sqlPanel.add(new JLabel("SQL to save as a read-only view:"), BorderLayout.NORTH);
        JScrollPane sqlScroll = new JScrollPane(sqlArea);
        UiSizing.setPreferredSize(sqlScroll, 620, 150);
        sqlPanel.add(sqlScroll, BorderLayout.CENTER);

        JLabel hint = new JLabel("<html>The view is read-only and appears in the selected table's "
                + "View picker and view manager.</html>");
        hint.setForeground(ThemeColors.mutedForeground());
        hint.setBorder(UiSizing.emptyBorder(4, 8, 4, 8));

        saveButton.setEnabled(!context.isLifecycleBusy());

        saveButton.addActionListener(e -> {
            if (context.isLifecycleBusy()) {
                return;
            }
            form.clearErrors();
            String name = nameField.getText() == null ? "" : nameField.getText().trim();
            String nameError = ViewDefinition.validateName(name);
            if (nameError != null) {
                form.setFieldError("name", nameError);
                form.focusFirstInvalid();
                return;
            }
            TableRef baseTable = (TableRef) tableCombo.getSelectedItem();
            if (baseTable == null) {
                form.setFieldError("table", "Choose a base table for the view.");
                form.focusFirstInvalid();
                return;
            }
            saveButton.setEnabled(false);
            cancelButton.setEnabled(false);
            nameField.setEnabled(false);
            tableCombo.setEnabled(false);
            WaitCursor.push();
            new SwingWorker<ViewService.SaveResult, Void>() {
                @Override
                protected ViewService.SaveResult doInBackground() {
                    return resultTab.saveResultAsView(baseTable, name);
                }

                @Override
                protected void done() {
                    WaitCursor.pop();
                    try {
                        get();
                        dialog.dispose();
                    } catch (Exception ex) {
                        saveButton.setEnabled(true);
                        cancelButton.setEnabled(true);
                        nameField.setEnabled(true);
                        tableCombo.setEnabled(true);
                        Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                        form.setGeneralError(ViewService.messageOf(cause));
                    }
                }
            }.execute();
        });
        cancelButton.addActionListener(e -> dialog.dispose());

        JPanel buttons = DialogButtons.panel(
                DialogButtons.primary(saveButton), DialogButtons.cancel(cancelButton));

        JPanel content = new JPanel(new BorderLayout());
        content.add(form, BorderLayout.NORTH);
        content.add(sqlPanel, BorderLayout.CENTER);
        JPanel south = new JPanel(new BorderLayout());
        south.add(hint, BorderLayout.CENTER);
        south.add(buttons, BorderLayout.EAST);
        content.add(south, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        DialogButtons.setDefaultButton(dialog.getRootPane(), saveButton);
        Dialogs.installKeyboard(dialog.getRootPane(), saveButton, dialog::dispose);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(520, 360),
                UiSizing.logicalDimension(700, 500));
        Dialogs.firstFocus(dialog, nameField);
        dialog.setLocationRelativeTo(parent);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
    }
}
