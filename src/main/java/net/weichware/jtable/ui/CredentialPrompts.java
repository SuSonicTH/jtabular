package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.security.SecretStore;

import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Password/master-password prompt helpers shared by the settings and foreign import
 * dialogs. Password fields are char[] and cleared after use; passwords are never displayed
 * after entry or logged. Validation is inline and typed values are preserved on errors.
 */
public final class CredentialPrompts {

    private CredentialPrompts() {
    }

    /**
     * Runs a potentially slow operation (KDF derivation/secret re-encryption) off the EDT
     * with a modal indeterminate progress dialog and returns the result. Escape/close is
     * intentionally ignored while the operation runs.
     */
    public static <T> T runBackground(Component parent, String title, String message,
                                      java.util.concurrent.Callable<T> task) {
        if (java.awt.GraphicsEnvironment.isHeadless()) {
            try {
                return task.call();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new RuntimeException(e.getMessage(), e);
            }
        }
        Object[] result = {null};
        Throwable[] error = {null};
        boolean[] finished = {false};
        JDialog progress = Dialogs.modal(parent, title);
        progress.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
        JProgressBar bar = new JProgressBar();
        bar.setIndeterminate(true);
        bar.setStringPainted(true);
        bar.setString(message);
        bar.getAccessibleContext().setAccessibleName(message);
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBorder(UiSizing.emptyBorder(12, 12, 12, 12));
        panel.add(bar, BorderLayout.CENTER);
        progress.setContentPane(panel);
        UiSizing.fitWindow(progress, UiSizing.logicalDimension(340, 120),
                UiSizing.logicalDimension(440, 160));
        Dialogs.installKeyboard(progress.getRootPane(), null, () -> {
        }, Dialogs.KeyboardOptions.forBusy());
        progress.setLocationRelativeTo(parent);
        Thread worker = new Thread(() -> {
            try {
                result[0] = task.call();
            } catch (Throwable t) {
                error[0] = t;
            }
            SwingUtilities.invokeLater(() -> {
                finished[0] = true;
                progress.dispose();
            });
        }, "jt-credential-task");
        worker.setDaemon(true);
        worker.start();
        if (!finished[0] && !java.awt.GraphicsEnvironment.isHeadless()) {
            progress.setVisible(true);
        }
        if (error[0] instanceof RuntimeException re) {
            throw re;
        }
        if (error[0] instanceof Error er) {
            throw er;
        }
        if (error[0] != null) {
            throw new RuntimeException(error[0].getMessage(), error[0]);
        }
        @SuppressWarnings("unchecked")
        T value = (T) result[0];
        return value;
    }

    /** Prompts to create a master password (entered twice, min 8 chars). Returns success. */
    public static boolean promptCreateMasterPassword(Component parent, AppContext context) {
        List<PasswordDialog.Field> fields = List.of(
                new PasswordDialog.Field("password", "Create master password:",
                        "At least " + SecretStore.MIN_PASSWORD_LENGTH + " characters."),
                new PasswordDialog.Field("confirm", "Confirm master password:", null));
        return PasswordDialog.promptValidated(parent, "Create Master Password", fields, "Create",
                "There is no recovery if this password is forgotten; you can only delete all "
                        + "remembered passwords and re-enter them.", values -> {
                    char[] first = values.get("password");
                    char[] second = values.get("confirm");
                    if (first.length < SecretStore.MIN_PASSWORD_LENGTH) {
                        return new PasswordDialog.FieldError("password",
                                "Master password must be at least "
                                        + SecretStore.MIN_PASSWORD_LENGTH + " characters.");
                    }
                    if (!Arrays.equals(first, second)) {
                        return new PasswordDialog.FieldError("confirm", "Master passwords do not match.");
                    }
                    try {
                        runBackground(parent, "Master password", "Deriving encryption key…", () -> {
                            context.secretStore().createMasterPassword(first);
                            return null;
                        });
                        return null;
                    } catch (RuntimeException e) {
                        return new PasswordDialog.FieldError(null,
                                e.getMessage() == null ? "Could not create master password." : e.getMessage());
                    }
                });
    }

    /** Prompts to unlock credentials; wrong passwords keep the dialog open and value preserved. */
    public static boolean promptUnlock(Component parent, AppContext context) {
        if (context.secretStore().isUnlocked()) {
            return true;
        }
        if (!context.secretStore().hasMasterPassword()) {
            return false;
        }
        List<PasswordDialog.Field> fields = List.of(
                new PasswordDialog.Field("password", "Master password:", null));
        return PasswordDialog.promptValidated(parent, "Unlock Credentials", fields, "Unlock", null, values -> {
            char[] password = values.get("password");
            try {
                runBackground(parent, "Unlock credentials", "Verifying master password…", () -> {
                    context.secretStore().unlock(password);
                    return null;
                });
                return null;
            } catch (SecretStore.WrongMasterPasswordException e) {
                return new PasswordDialog.FieldError("password", "Wrong master password. Try again.");
            } catch (RuntimeException e) {
                return new PasswordDialog.FieldError(null,
                        e.getMessage() == null ? "Could not unlock credentials." : e.getMessage());
            }
        });
    }

    /** Prompts for a new master password (change flow; verifies old password first). */
    public static boolean promptChangeMasterPassword(Component parent, AppContext context) {
        if (!context.secretStore().hasMasterPassword()) {
            return promptCreateMasterPassword(parent, context);
        }
        List<PasswordDialog.Field> fields = List.of(
                new PasswordDialog.Field("current", "Current master password:", null),
                new PasswordDialog.Field("new", "New master password:",
                        "At least " + SecretStore.MIN_PASSWORD_LENGTH + " characters."),
                new PasswordDialog.Field("confirm", "Confirm new master password:", null));
        return PasswordDialog.promptValidated(parent, "Change Master Password", fields, "Change", null,
                values -> {
            char[] oldPwd = values.get("current");
            char[] newPwd = values.get("new");
            char[] confirmPwd = values.get("confirm");
            if (newPwd.length < SecretStore.MIN_PASSWORD_LENGTH) {
                return new PasswordDialog.FieldError("new", "New master password must be at least "
                        + SecretStore.MIN_PASSWORD_LENGTH + " characters.");
            }
            if (!Arrays.equals(newPwd, confirmPwd)) {
                return new PasswordDialog.FieldError("confirm", "New master passwords do not match.");
            }
            try {
                runBackground(parent, "Change master password", "Re-encrypting remembered passwords…", () -> {
                    context.secretStore().changeMasterPassword(oldPwd, newPwd);
                    return null;
                });
                return null;
            } catch (SecretStore.WrongMasterPasswordException e) {
                return new PasswordDialog.FieldError("current", "Wrong current master password. Try again.");
            } catch (RuntimeException e) {
                return new PasswordDialog.FieldError(null,
                        e.getMessage() == null ? "Could not change master password." : e.getMessage());
            }
        });
    }

    /** Prompts for a database password directly (not saved). Returns null on cancel. */
    public static char[] promptDatabasePassword(Component parent, String profileName) {
        List<PasswordDialog.Field> fields = List.of(
                new PasswordDialog.Field("password", "Password for \"" + profileName + "\" (not saved):", null));
        Optional<Map<String, char[]>> values = PasswordDialog.promptValues(
                parent, "Database Password", fields, "OK",
                "Your password is used for this connection and is not saved.");
        if (values.isEmpty()) {
            return null;
        }
        Map<String, char[]> map = values.get();
        for (Map.Entry<String, char[]> entry : map.entrySet()) {
            if (!"password".equals(entry.getKey())) {
                SecretStore.clear(entry.getValue());
            }
        }
        return map.get("password");
    }

    /**
     * Resolves the password for a profile: uses the encrypted saved secret when remembered
     * (prompting to unlock; cancel falls back to a direct prompt without saving), otherwise
     * prompts without saving. Returns null when the user cancels.
     */
    public static char[] resolveConnectionPassword(Component parent, AppContext context,
                                                   net.weichware.jtable.config.ConnectionProfile profile,
                                                   boolean allowSavedSecret) {
        if (allowSavedSecret && profile.hasSavedSecret()
                && context.secretStore().hasMasterPassword()
                && context.secretStore().hasSecret(profile.id(), profile.secretRef())) {
            if (!context.secretStore().isUnlocked()) {
                int choice = Dialogs.showChoice(parent, "Unlock Credentials",
                        "This connection has a remembered password. Unlock credentials with your master password, "
                                + "or enter the database password directly for this connection.",
                        List.of("Unlock…", "Enter Password Directly", "Cancel"), 0);
                if (choice == 0) {
                    if (promptUnlock(parent, context)) {
                        Optional<char[]> saved = context.secretStore().readSecret(profile.id(),
                                profile.secretRef());
                        if (saved.isPresent()) {
                            return saved.get();
                        }
                    } else {
                        return null;
                    }
                } else if (choice == 1) {
                    // fall through to direct prompt
                } else {
                    return null;
                }
            } else {
                Optional<char[]> saved = context.secretStore().readSecret(profile.id(), profile.secretRef());
                if (saved.isPresent()) {
                    return saved.get();
                }
            }
        }
        return promptDatabasePassword(parent, profile.name());
    }
}
