package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.security.SecretStore;

import javax.swing.BorderFactory;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JProgressBar;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.GridLayout;
import java.util.Arrays;
import java.util.Optional;

/**
 * Password/master-password prompt helpers shared by the settings and foreign import
 * dialogs. Password fields are char[] and cleared after use; passwords are never displayed
 * after entry or logged.
 */
public final class CredentialPrompts {

    private CredentialPrompts() {
    }

    /**
     * Runs a potentially slow operation (KDF derivation/secret re-encryption) off the EDT
     * with a modal indeterminate progress dialog and returns the result.
     */
    public static <T> T runBackground(Component parent, String title, String message,
                                      java.util.concurrent.Callable<T> task) {
        Object[] result = {null};
        Throwable[] error = {null};
        boolean[] finished = {false};
        JDialog progress = new JDialog(parent == null ? null : SwingUtilities.getWindowAncestor(parent),
                title, JDialog.ModalityType.APPLICATION_MODAL);
        progress.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
        JProgressBar bar = new JProgressBar();
        bar.setIndeterminate(true);
        bar.setStringPainted(true);
        bar.setString(message);
        JPanel panel = new JPanel(new java.awt.BorderLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        panel.add(bar, java.awt.BorderLayout.CENTER);
        progress.add(panel);
        progress.pack();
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
        if (!finished[0]) {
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
        while (true) {
            JPasswordField first = new JPasswordField(20);
            JPasswordField second = new JPasswordField(20);
            JPanel panel = new JPanel(new GridLayout(0, 1, 4, 4));
            panel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
            panel.add(new JLabel("Create master password (at least 8 characters):"));
            panel.add(first);
            panel.add(new JLabel("Confirm master password:"));
            panel.add(second);
            panel.add(new JLabel("<html><i>There is no recovery if this password is forgotten; you can only "
                    + "delete all remembered passwords and re-enter them.</i></html>"));
            int choice = JOptionPane.showConfirmDialog(parent, panel, "Create master password",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            char[] p1 = first.getPassword();
            char[] p2 = second.getPassword();
            try {
                if (choice != JOptionPane.OK_OPTION) {
                    return false;
                }
                if (p1.length < SecretStore.MIN_PASSWORD_LENGTH) {
                    JOptionPane.showMessageDialog(parent, "Master password must be at least "
                            + SecretStore.MIN_PASSWORD_LENGTH + " characters.", "Master password",
                            JOptionPane.WARNING_MESSAGE);
                    continue;
                }
                if (!Arrays.equals(p1, p2)) {
                    JOptionPane.showMessageDialog(parent, "Master passwords do not match.", "Master password",
                            JOptionPane.WARNING_MESSAGE);
                    continue;
                }
                try {
                    runBackground(parent, "Master password", "Deriving encryption key…", () -> {
                        context.secretStore().createMasterPassword(p1);
                        return null;
                    });
                    return true;
                } catch (RuntimeException e) {
                    JOptionPane.showMessageDialog(parent, e.getMessage(), "Could not create master password",
                            JOptionPane.ERROR_MESSAGE);
                    return false;
                }
            } finally {
                SecretStore.clear(p1);
                SecretStore.clear(p2);
            }
        }
    }

    /** Prompts to unlock credentials; retries on wrong master password. */
    public static boolean promptUnlock(Component parent, AppContext context) {
        if (context.secretStore().isUnlocked()) {
            return true;
        }
        if (!context.secretStore().hasMasterPassword()) {
            return false;
        }
        while (true) {
            JPasswordField field = new JPasswordField(20);
            JPanel panel = new JPanel(new GridLayout(0, 1, 4, 4));
            panel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
            panel.add(new JLabel("Enter master password:"));
            panel.add(field);
            int choice = JOptionPane.showConfirmDialog(parent, panel, "Unlock credentials",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            char[] password = field.getPassword();
            if (choice != JOptionPane.OK_OPTION) {
                SecretStore.clear(password);
                return false;
            }
            try {
                runBackground(parent, "Unlock credentials", "Verifying master password…", () -> {
                    context.secretStore().unlock(password);
                    return null;
                });
                return true;
            } catch (SecretStore.WrongMasterPasswordException e) {
                JOptionPane.showMessageDialog(parent, "Wrong master password. Try again.",
                        "Unlock credentials", JOptionPane.WARNING_MESSAGE);
            } catch (RuntimeException e) {
                JOptionPane.showMessageDialog(parent, e.getMessage(), "Unlock credentials",
                        JOptionPane.ERROR_MESSAGE);
                return false;
            } finally {
                SecretStore.clear(password);
            }
        }
    }

    /** Prompts for a new master password (change flow; verifies old password first). */
    public static boolean promptChangeMasterPassword(Component parent, AppContext context) {
        if (!context.secretStore().hasMasterPassword()) {
            return promptCreateMasterPassword(parent, context);
        }
        while (true) {
            JPasswordField oldField = new JPasswordField(20);
            JPasswordField newField = new JPasswordField(20);
            JPasswordField confirmField = new JPasswordField(20);
            JPanel panel = new JPanel(new GridLayout(0, 1, 4, 4));
            panel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
            panel.add(new JLabel("Current master password:"));
            panel.add(oldField);
            panel.add(new JLabel("New master password (at least 8 characters):"));
            panel.add(newField);
            panel.add(new JLabel("Confirm new master password:"));
            panel.add(confirmField);
            int choice = JOptionPane.showConfirmDialog(parent, panel, "Change master password",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            char[] oldPwd = oldField.getPassword();
            char[] newPwd = newField.getPassword();
            char[] confirmPwd = confirmField.getPassword();
            try {
                if (choice != JOptionPane.OK_OPTION) {
                    return false;
                }
                if (newPwd.length < SecretStore.MIN_PASSWORD_LENGTH) {
                    JOptionPane.showMessageDialog(parent, "New master password must be at least "
                            + SecretStore.MIN_PASSWORD_LENGTH + " characters.", "Change master password",
                            JOptionPane.WARNING_MESSAGE);
                    continue;
                }
                if (!Arrays.equals(newPwd, confirmPwd)) {
                    JOptionPane.showMessageDialog(parent, "New master passwords do not match.",
                            "Change master password", JOptionPane.WARNING_MESSAGE);
                    continue;
                }
                try {
                    runBackground(parent, "Change master password", "Re-encrypting remembered passwords…", () -> {
                        context.secretStore().changeMasterPassword(oldPwd, newPwd);
                        return null;
                    });
                    return true;
                } catch (SecretStore.WrongMasterPasswordException e) {
                    JOptionPane.showMessageDialog(parent, "Wrong current master password. Try again.",
                            "Change master password", JOptionPane.WARNING_MESSAGE);
                } catch (RuntimeException e) {
                    JOptionPane.showMessageDialog(parent, e.getMessage(), "Change master password",
                            JOptionPane.ERROR_MESSAGE);
                    return false;
                }
            } finally {
                SecretStore.clear(oldPwd);
                SecretStore.clear(newPwd);
                SecretStore.clear(confirmPwd);
            }
        }
    }

    /** Prompts for a database password directly (not saved). Returns null on cancel. */
    public static char[] promptDatabasePassword(Component parent, String profileName) {
        JPasswordField field = new JPasswordField(20);
        JPanel panel = new JPanel(new GridLayout(0, 1, 4, 4));
        panel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        panel.add(new JLabel("Password for \"" + profileName + "\" (not saved):"));
        panel.add(field);
        int choice = JOptionPane.showConfirmDialog(parent, panel, "Database password",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        char[] password = field.getPassword();
        if (choice != JOptionPane.OK_OPTION) {
            SecretStore.clear(password);
            return null;
        }
        return password;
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
                int choice = JOptionPane.showOptionDialog(parent,
                        "This connection has a remembered password. Unlock credentials with your master password, "
                                + "or enter the database password directly for this connection.",
                        "Unlock credentials", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null,
                        new String[]{"Unlock…", "Enter Password Directly", "Cancel"}, "Unlock…");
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
