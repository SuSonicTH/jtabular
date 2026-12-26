package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.io.FilenamePatterns;
import net.weichware.jtable.io.FixedWidthSpec;
import net.weichware.jtable.io.FixedWidthSpecStore;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;

/** Dialog for creating or editing a project/global fixed-width specification. */
public final class FixedWidthSpecEditDialog {

    private FixedWidthSpecEditDialog() {
    }

    public static FixedWidthSpecStore.SavedSpec show(Component parent, AppContext context,
                                                     FixedWidthSpecStore.SavedSpec initial) {
        if (context == null) {
            JOptionPane.showMessageDialog(parent, "Settings are unavailable.", "Fixed-width specification",
                    JOptionPane.WARNING_MESSAGE);
            return null;
        }
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = new JDialog(owner, initial == null ? "New fixed-width specification"
                : "Edit fixed-width specification", JDialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);

        JTextField nameField = new JTextField(24);
        JComboBox<FixedWidthSpecStore.Scope> scopeCombo = new JComboBox<>(FixedWidthSpecStore.Scope.values());
        JTextArea patternsArea = new JTextArea(2, 32);
        patternsArea.setLineWrap(false);
        FixedWidthSpecEditorPanel editor = new FixedWidthSpecEditorPanel();
        if (initial != null) {
            nameField.setText(initial.name());
            scopeCombo.setSelectedItem(initial.scope());
            patternsArea.setText(String.join("\n", initial.filePatterns()));
            editor.setSpec(initial.spec());
        }

        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(UiSizing.emptyBorder(8, 8, 4, 8));
        GridBagConstraints gc = new GridBagConstraints();
        UiSizing.setInsets(gc, 2, 4, 2, 4);
        gc.anchor = GridBagConstraints.WEST;
        gc.fill = GridBagConstraints.HORIZONTAL;
        int row = 0;
        gc.gridx = 0;
        gc.gridy = row;
        form.add(new JLabel("Name:"), gc);
        gc.gridx = 1;
        form.add(nameField, gc);
        gc.gridy = ++row;
        gc.gridx = 0;
        form.add(new JLabel("Scope:"), gc);
        gc.gridx = 1;
        form.add(scopeCombo, gc);
        gc.gridy = ++row;
        gc.gridx = 0;
        form.add(new JLabel("Import filename patterns:"), gc);
        gc.gridx = 1;
        JScrollPane patternScroll = new JScrollPane(patternsArea);
        patternScroll.setPreferredSize(new java.awt.Dimension(300, 48));
        form.add(patternScroll, gc);
        gc.gridy = ++row;
        gc.gridx = 0;
        gc.gridwidth = 2;
        form.add(new JLabel("Optional, one glob per line (* and ?); used only for import matching."), gc);

        JButton saveButton = new JButton("Save");
        JButton cancelButton = new JButton("Cancel");
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.add(saveButton);
        buttons.add(cancelButton);
        cancelButton.addActionListener(e -> dialog.dispose());

        FixedWidthSpecStore.SavedSpec[] result = {null};
        saveButton.addActionListener(e -> {
            try {
                editor.stopEditing();
                FixedWidthSpec spec = editor.getSpec();
                List<String> rawPatterns = new ArrayList<>();
                for (String line : patternsArea.getText().split("\\R")) {
                    if (!line.isBlank()) {
                        rawPatterns.add(line);
                    }
                }
                List<String> patterns = FilenamePatterns.normalize(rawPatterns);
                FixedWidthSpecStore.Scope scope = (FixedWidthSpecStore.Scope) scopeCombo.getSelectedItem();
                String name = nameField.getText();
                if (scope == FixedWidthSpecStore.Scope.PROJECT) {
                    FixedWidthSpecStore.saveProject(context.workspace(), name, patterns, spec);
                } else {
                    FixedWidthSpecStore.saveGlobal(context.settingsStore(), name, patterns, spec);
                }
                String normalizedName = net.weichware.jtable.io.ImportSettingNames.validate(name);
                boolean removeOld = false;
                if (initial != null) {
                    if (initial.scope() == scope) {
                        removeOld = !initial.name().equalsIgnoreCase(normalizedName);
                    } else {
                        int choice = JOptionPane.showConfirmDialog(dialog,
                                "Saved a copy in the " + scope.label() + " scope. Remove the original "
                                        + initial.scope().label() + " specification \"" + initial.name() + "\"?",
                                "Move fixed-width specification", JOptionPane.YES_NO_OPTION,
                                JOptionPane.QUESTION_MESSAGE);
                        removeOld = choice == JOptionPane.YES_OPTION;
                    }
                }
                if (removeOld) {
                    if (initial.scope() == FixedWidthSpecStore.Scope.PROJECT) {
                        FixedWidthSpecStore.deleteProject(context.workspace(), initial.name());
                    } else {
                        FixedWidthSpecStore.deleteGlobal(context.settingsStore(), initial.name());
                    }
                }
                result[0] = new FixedWidthSpecStore.SavedSpec(scope, normalizedName, patterns, spec);
                if (scope == FixedWidthSpecStore.Scope.PROJECT
                        || (initial != null && initial.scope() == FixedWidthSpecStore.Scope.PROJECT)) {
                    net.weichware.jtable.app.MainWindow window = context.window();
                    if (window != null) {
                        window.updateTitle();
                    }
                }
                dialog.dispose();
            } catch (RuntimeException ex) {
                JOptionPane.showMessageDialog(dialog, ex.getMessage(), "Invalid fixed-width specification",
                        JOptionPane.WARNING_MESSAGE);
            }
        });

        dialog.getContentPane().setLayout(new BorderLayout(0, 4));
        dialog.getContentPane().add(form, BorderLayout.NORTH);
        dialog.getContentPane().add(editor, BorderLayout.CENTER);
        dialog.getContentPane().add(buttons, BorderLayout.SOUTH);
        UiSizing.setWindowSize(dialog, 900, 650);
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
        return result[0];
    }
}
