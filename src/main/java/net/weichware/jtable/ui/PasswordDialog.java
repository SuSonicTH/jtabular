package net.weichware.jtable.ui;

import net.weichware.jtable.security.SecretStore;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * Reusable password entry dialog with inline validation, show/hide toggle and values
 * preserved on validation errors. Password fields are char[]; secrets are never converted
 * to String, and all field content and char[] copies are cleared on close/cancel/success.
 */
public final class PasswordDialog {

    /** One password field definition. */
    public record Field(String id, String label, String helper) {
        public Field {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("id must not be blank");
            }
            if (label == null) {
                label = id;
            }
        }
    }

    /** Inline validation error optionally attached to a specific field id. */
    public record FieldError(String fieldId, String message) {
    }

    /** Submission/validation callback returning a field error or {@code null} when accepted. */
    @FunctionalInterface
    public interface SubmitHandler {
        FieldError submit(Map<String, char[]> values);
    }

    private PasswordDialog() {
    }

    /**
     * Prompts for password values and returns cleared-on-error versions of the values.
     * The handler returns an inline error message, or {@code null} when accepted.
     */
    public static boolean prompt(Component owner, String title, List<Field> fields,
                                 String submitLabel, String guidance,
                                 Function<Map<String, char[]>, String> handler) {
        return promptValidated(owner, title, fields, submitLabel, guidance, values -> {
            String error = handler == null ? null : handler.apply(values);
            return error == null ? null : new FieldError(null, error);
        });
    }

    /** Prompts with field-specific inline validation (values preserved on error). */
    public static boolean promptValidated(Component owner, String title, List<Field> fields,
                                          String submitLabel, String guidance, SubmitHandler handler) {
        if (GraphicsEnvironment.isHeadless()) {
            return false;
        }
        JDialog dialog = Dialogs.modal(owner, title);
        FormLayout form = new FormLayout();
        form.setBorder(UiSizing.emptyBorder(10, 10, 4, 10));
        Map<String, JPasswordField> passwordFields = new LinkedHashMap<>();
        List<Character> originalEcho = new ArrayList<>();
        for (Field field : fields) {
            JPasswordField passwordField = new JPasswordField(22);
            if (passwordField.getAccessibleContext() != null) {
                passwordField.getAccessibleContext().setAccessibleName(field.label());
            }
            passwordFields.put(field.id(), passwordField);
            originalEcho.add(passwordField.getEchoChar());
            form.addRow(field.id(), field.label(), passwordField, field.helper());
        }
        JCheckBox show = new JCheckBox("Show passwords");
        show.setMnemonic(java.awt.event.KeyEvent.VK_S);
        show.addActionListener(e -> {
            int index = 0;
            for (JPasswordField field : passwordFields.values()) {
                field.setEchoChar(show.isSelected() ? (char) 0 : originalEcho.get(index));
                index++;
            }
        });
        form.addFullRow(show);
        if (guidance != null && !guidance.isBlank()) {
            javax.swing.JLabel note = new javax.swing.JLabel("<html><i>" + guidance + "</i></html>");
            note.setForeground(ThemeColors.mutedForeground());
            form.addFullRow(note);
        }

        JButton ok = new JButton(submitLabel == null || submitLabel.isBlank() ? "OK" : submitLabel);
        JButton cancel = new JButton("Cancel");
        boolean[] accepted = {false};
        Runnable accept = () -> {
            form.clearErrors();
            Map<String, char[]> values = new LinkedHashMap<>();
            for (Map.Entry<String, JPasswordField> entry : passwordFields.entrySet()) {
                values.put(entry.getKey(), entry.getValue().getPassword());
            }
            try {
                FieldError error = handler == null ? null : handler.submit(values);
                if (error != null && error.message() != null && !error.message().isBlank()) {
                    String firstId = fields.isEmpty() ? null : fields.get(0).id();
                    String targetId = error.fieldId() != null && passwordFields.containsKey(error.fieldId())
                            ? error.fieldId() : null;
                    if (targetId != null) {
                        form.setFieldError(targetId, error.message());
                        form.focusFirstInvalid();
                        Dialogs.focusComponent(passwordFields.get(targetId));
                    } else {
                        form.setGeneralError(error.message());
                        if (firstId != null) {
                            Dialogs.focusComponent(passwordFields.get(firstId));
                        }
                    }
                    return;
                }
                accepted[0] = true;
                dialog.dispose();
            } finally {
                for (char[] value : values.values()) {
                    SecretStore.clear(value);
                }
            }
        };
        ok.addActionListener(e -> accept.run());
        cancel.addActionListener(e -> {
            clearFields(passwordFields);
            dialog.dispose();
        });
        DialogButtons.setDefaultButton(dialog.getRootPane(), ok);
        JScrollPane scroll = new JScrollPane(form);
        scroll.setBorder(null);
        JPanelHolder content = new JPanelHolder(scroll,
                DialogButtons.panel(DialogButtons.primary(ok), DialogButtons.cancel(cancel)));
        dialog.setContentPane(content);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(400, 220),
                UiSizing.logicalDimension(520, Math.max(260, 180 + fields.size() * 70)));
        Dialogs.installKeyboard(dialog.getRootPane(), ok, () -> {
            clearFields(passwordFields);
            dialog.dispose();
        });
        DialogButtons.MnemonicAllocator allocator = new DialogButtons.MnemonicAllocator();
        allocator.reserve(java.awt.event.KeyEvent.VK_S);
        allocator.assign(ok);
        allocator.assign(cancel);
        DialogButtons.setDefaultButton(dialog.getRootPane(), ok);
        if (!passwordFields.isEmpty()) {
            Dialogs.firstFocus(dialog, passwordFields.values().iterator().next());
        }
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
        clearFields(passwordFields);
        dialog.dispose();
        return accepted[0];
    }

    /**
     * Prompts and returns char[] values on success. Callers must clear the returned arrays.
     * On cancel/error clears field content and any temporary copies.
     */
    public static Optional<Map<String, char[]>> promptValues(Component owner, String title,
                                                             List<Field> fields, String submitLabel,
                                                             String guidance) {
        Map<String, char[]> result = new LinkedHashMap<>();
        boolean accepted = promptValidated(owner, title, fields, submitLabel, guidance, values -> {
            for (Map.Entry<String, char[]> entry : values.entrySet()) {
                result.put(entry.getKey(), entry.getValue().clone());
            }
            return null;
        });
        if (!accepted) {
            for (char[] value : result.values()) {
                SecretStore.clear(value);
            }
            return Optional.empty();
        }
        return Optional.of(result);
    }

    private static void clearFields(Map<String, JPasswordField> fields) {
        for (JPasswordField field : fields.values()) {
            field.setText("");
            field.setEchoChar('•');
        }
    }

    /** Avoids importing JPanel in this small helper. */
    private static final class JPanelHolder extends javax.swing.JPanel {
        JPanelHolder(java.awt.Component center, java.awt.Component south) {
            super(new BorderLayout());
            add(center, BorderLayout.CENTER);
            add(south, BorderLayout.SOUTH);
        }
    }
}
