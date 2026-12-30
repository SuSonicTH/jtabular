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
            Dialogs.showMessage(parent, "Fixed-Width Specification", "Settings are unavailable.");
            return null;
        }
        JDialog dialog = Dialogs.modal(parent, initial == null ? "New Fixed-Width Specification"
                : "Edit Fixed-Width Specification");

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

        FormLayout form = new FormLayout();
        form.setBorder(UiSizing.emptyBorder(8, 8, 4, 8));
        form.addRow("name", "Name:", nameField, null);
        form.addRow("scope", "Scope:", scopeCombo, null);
        JScrollPane patternScroll = new JScrollPane(patternsArea);
        UiSizing.setPreferredSize(patternScroll, 300, 48);
        form.addRow("patterns", "Import filename patterns:", patternScroll,
                "Optional, one glob per line (* and ?); used only for import matching.");

        JButton saveButton = new JButton("Save");
        JButton cancelButton = new JButton("Cancel");
        JPanel buttons = DialogButtons.panel(
                DialogButtons.primary(saveButton), DialogButtons.cancel(cancelButton));
        cancelButton.addActionListener(e -> dialog.dispose());

        FixedWidthSpecStore.SavedSpec[] result = {null};
        saveButton.addActionListener(e -> {
            form.clearErrors();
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
                        removeOld = Dialogs.confirmDestructive(dialog, "Move Fixed-Width Specification",
                                "Saved a copy in the " + scope.label() + " scope. Remove the original "
                                        + initial.scope().label() + " specification \"" + initial.name() + "\"?",
                                "Move");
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
                String message = ex.getMessage() == null ? "Invalid fixed-width specification" : ex.getMessage();
                if (message.toLowerCase(java.util.Locale.ROOT).contains("name")) {
                    form.setFieldError("name", message);
                    form.focusFirstInvalid();
                } else {
                    form.setGeneralError(message);
                }
            }
        });

        dialog.getContentPane().setLayout(new BorderLayout(0, 4));
        dialog.getContentPane().add(form, BorderLayout.NORTH);
        dialog.getContentPane().add(editor, BorderLayout.CENTER);
        dialog.getContentPane().add(buttons, BorderLayout.SOUTH);
        DialogButtons.setDefaultButton(dialog.getRootPane(), saveButton);
        Dialogs.installKeyboard(dialog.getRootPane(), saveButton, dialog::dispose);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(680, 520),
                UiSizing.logicalDimension(960, 680));
        Dialogs.firstFocus(dialog, nameField);
        dialog.setLocationRelativeTo(parent);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
        return result[0];
    }
}
