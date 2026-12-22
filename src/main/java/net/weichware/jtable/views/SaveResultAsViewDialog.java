package net.weichware.jtable.views;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.grid.TableTab;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.ui.WaitCursor;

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
            JOptionPane.showMessageDialog(parent, "This result does not retain its SELECT statement.",
                    "Save as View", JOptionPane.WARNING_MESSAGE);
            return;
        }
        List<TableRef> tables;
        try {
            tables = context.workspace().listTables().stream()
                    .sorted(Comparator.comparing(TableRef::displayName, String.CASE_INSENSITIVE_ORDER))
                    .toList();
        } catch (RuntimeException e) {
            JOptionPane.showMessageDialog(parent, ViewService.messageOf(e), "Could not load tables",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (tables.isEmpty()) {
            JOptionPane.showMessageDialog(parent,
                    "Create a base table before saving a view. Saved views belong to a base table.",
                    "Save as View", JOptionPane.WARNING_MESSAGE);
            return;
        }

        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = new JDialog(owner, "Save Result as View", JDialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);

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
        sqlArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, sqlArea.getFont().getSize()));
        sqlArea.setLineWrap(false);
        sqlArea.setCaretPosition(0);
        JButton saveButton = new JButton("Save");
        JButton cancelButton = new JButton("Cancel");

        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(4, 6, 4, 6);
        gbc.anchor = GridBagConstraints.WEST;
        gbc.gridx = 0;
        gbc.gridy = 0;
        form.add(new JLabel("View name:"), gbc);
        gbc.gridx = 1;
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.weightx = 1;
        form.add(nameField, gbc);
        gbc.gridx = 0;
        gbc.gridy = 1;
        gbc.fill = GridBagConstraints.NONE;
        gbc.weightx = 0;
        form.add(new JLabel("Base table:"), gbc);
        gbc.gridx = 1;
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.weightx = 1;
        form.add(tableCombo, gbc);

        JPanel sqlPanel = new JPanel(new BorderLayout(0, 4));
        sqlPanel.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
        sqlPanel.add(new JLabel("SQL to save as a read-only view:"), BorderLayout.NORTH);
        JScrollPane sqlScroll = new JScrollPane(sqlArea);
        sqlScroll.setPreferredSize(new Dimension(620, 150));
        sqlPanel.add(sqlScroll, BorderLayout.CENTER);

        JLabel hint = new JLabel("<html>The view is read-only and appears in the selected table's "
                + "View picker and view manager.</html>");
        hint.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));

        saveButton.setEnabled(!context.isLifecycleBusy());

        saveButton.addActionListener(e -> {
            if (context.isLifecycleBusy()) {
                return;
            }
            String name = nameField.getText() == null ? "" : nameField.getText().trim();
            String nameError = ViewDefinition.validateName(name);
            if (nameError != null) {
                JOptionPane.showMessageDialog(dialog, nameError, "Invalid view name",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }
            TableRef baseTable = (TableRef) tableCombo.getSelectedItem();
            if (baseTable == null) {
                JOptionPane.showMessageDialog(dialog, "Choose a base table for the view.",
                        "Save as View", JOptionPane.WARNING_MESSAGE);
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
                        JOptionPane.showMessageDialog(dialog, ViewService.messageOf(cause),
                                "Could not save view", JOptionPane.WARNING_MESSAGE);
                    }
                }
            }.execute();
        });
        cancelButton.addActionListener(e -> dialog.dispose());

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 4));
        buttons.add(saveButton);
        buttons.add(cancelButton);

        JPanel content = new JPanel(new BorderLayout());
        content.add(form, BorderLayout.NORTH);
        content.add(sqlPanel, BorderLayout.CENTER);
        JPanel south = new JPanel(new BorderLayout());
        south.add(hint, BorderLayout.CENTER);
        south.add(buttons, BorderLayout.EAST);
        content.add(south, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        dialog.getRootPane().setDefaultButton(saveButton);
        dialog.setPreferredSize(new Dimension(660, 360));
        dialog.pack();
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
    }
}
