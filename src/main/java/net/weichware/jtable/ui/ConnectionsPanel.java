package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.config.ConnectionProfile;
import net.weichware.jtable.config.ConnectionProfileRepository;
import net.weichware.jtable.security.DriverCatalog;
import net.weichware.jtable.security.JdbcConnectionFactory;
import net.weichware.jtable.security.SecretStore;

import net.weichware.jtable.ui.UiSizing;
import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;

/**
 * Settings → Connections panel: connection profile CRUD/test and master-password
 * lifecycle controls (create/unlock/lock/change/forget reset). Passwords are entered in
 * char[] fields, never displayed back or logged, and optionally encrypted in the separate secrets.json vault.
 */
public final class ConnectionsPanel extends JPanel {

    private final AppContext context;
    private final ProfileTableModel model = new ProfileTableModel();
    private final JTable table = new JTable(model);
    private final JLabel masterLabel = new JLabel();
    private final JLabel statusLabel = new JLabel(" ");
    private final JButton addButton = new JButton("Add…");
    private final JButton editButton = new JButton("Edit…");
    private final JButton deleteButton = new JButton("Delete");
    private final JButton testButton = new JButton("Test Connection");
    private final JButton setMasterButton = new JButton("Set master password…");
    private final JButton unlockButton = new JButton("Unlock credentials…");
    private final JButton lockButton = new JButton("Lock credentials");
    private final JButton changeMasterButton = new JButton("Change master password…");
    private final JButton forgetButton = new JButton("Delete all remembered passwords…");
    private boolean masterSet;
    private boolean unlocked;

    public ConnectionsPanel(AppContext context) {
        super(new BorderLayout(0, 6));
        this.context = context;
        setBorder(UiSizing.emptyBorder(8, 8, 8, 8));
        JPanel security = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        security.setBorder(BorderFactory.createTitledBorder("Master password / credentials"));
        security.add(masterLabel);
        security.add(setMasterButton);
        security.add(unlockButton);
        security.add(lockButton);
        security.add(changeMasterButton);
        security.add(forgetButton);
        add(security, BorderLayout.NORTH);

        table.setSelectionMode(javax.swing.ListSelectionModel.SINGLE_SELECTION);
        UiSizing.setRowHeight(table, 22);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(0), 160);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(1), 140);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(2), 220);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(3), 120);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(4), 120);
        add(new JScrollPane(table), BorderLayout.CENTER);

        JPanel south = new JPanel(new BorderLayout(6, 4));
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        buttons.add(addButton);
        buttons.add(editButton);
        buttons.add(deleteButton);
        buttons.add(testButton);
        south.add(buttons, BorderLayout.NORTH);
        south.add(statusLabel, BorderLayout.SOUTH);
        add(south, BorderLayout.SOUTH);

        table.getSelectionModel().addListSelectionListener(e -> updateButtons());
        addButton.addActionListener(e -> editProfile(null));
        editButton.addActionListener(e -> {
            ConnectionProfile selected = selectedProfile();
            if (selected != null) {
                editProfile(selected);
            }
        });
        deleteButton.addActionListener(e -> deleteSelected());
        testButton.addActionListener(e -> testSelected());
        setMasterButton.addActionListener(e -> {
            if (CredentialPrompts.promptCreateMasterPassword(this, context)) {
                statusLabel.setText("Master password created; credentials unlocked for this session");
                refresh();
            }
        });
        unlockButton.addActionListener(e -> {
            if (CredentialPrompts.promptUnlock(this, context)) {
                statusLabel.setText("Credentials unlocked");
            }
            refresh();
        });
        lockButton.addActionListener(e -> {
            context.secretStore().lock();
            statusLabel.setText("Credentials locked");
            refresh();
        });
        changeMasterButton.addActionListener(e -> {
            if (CredentialPrompts.promptChangeMasterPassword(this, context)) {
                statusLabel.setText("Master password changed; all remembered secrets re-encrypted");
                refresh();
            }
        });
        forgetButton.addActionListener(e -> forgetAll());
        refresh();
    }

    private record SavePrep(List<String> errors, boolean hasExistingSecret) {
    }

    private record RefreshData(List<ConnectionProfile> profiles, boolean masterSet, boolean unlocked,
                               String error) {
    }

    private void refresh() {
        masterLabel.setText("Loading credentials state…  ");
        new SwingWorker<RefreshData, Void>() {
            @Override
            protected RefreshData doInBackground() {
                try {
                    return new RefreshData(context.connectionProfiles().list(),
                            context.secretStore().hasMasterPassword(),
                            context.secretStore().isUnlocked(), null);
                } catch (RuntimeException e) {
                    return new RefreshData(List.of(), false, false, e.getMessage());
                }
            }

            @Override
            protected void done() {
                try {
                    RefreshData data = get();
                    model.setProfiles(data.profiles());
                    masterSet = data.masterSet();
                    unlocked = data.unlocked();
                    if (data.error() != null) {
                        statusLabel.setText("Could not read connection profiles: " + data.error());
                    }
                    updateMasterLabel();
                    updateButtons();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    statusLabel.setText("Could not read connection profiles: " + e.getMessage());
                }
            }
        }.execute();
    }

    private void updateMasterLabel() {
        String text;
        if (!masterSet) {
            text = "Master password: not set";
        } else if (unlocked) {
            text = "Master password: set (unlocked)";
        } else {
            text = "Master password: set (locked)";
        }
        masterLabel.setText(text + "  ");
        setMasterButton.setEnabled(!masterSet);
        unlockButton.setEnabled(masterSet && !unlocked);
        lockButton.setEnabled(masterSet && unlocked);
        changeMasterButton.setEnabled(masterSet);
        forgetButton.setEnabled(masterSet);
    }

    private ConnectionProfile selectedProfile() {
        int row = table.getSelectedRow();
        return row < 0 || row >= model.profiles.size() ? null : model.profiles.get(row);
    }

    private void updateButtons() {
        ConnectionProfile selected = selectedProfile();
        editButton.setEnabled(selected != null);
        deleteButton.setEnabled(selected != null);
        testButton.setEnabled(selected != null);
    }

    private void forgetAll() {
        if (!Dialogs.confirmDestructive(this, "Delete All Remembered Passwords",
                "Delete all remembered passwords and the master password?\n"
                        + "This cannot be undone; you will need to re-enter database passwords.",
                "Delete All")) {
            return;
        }
        try {
            CredentialPrompts.runBackground(this, "Reset credentials", "Deleting remembered passwords…", () -> {
                context.secretStore().deleteAllSecrets();
                return null;
            });
            statusLabel.setText("All remembered passwords deleted; master password reset");
            refresh();
        } catch (RuntimeException e) {
            Dialogs.showError(this, "Could not reset credentials", e.getMessage());
        }
    }

    private void deleteSelected() {
        ConnectionProfile profile = selectedProfile();
        if (profile == null) {
            return;
        }
        if (!Dialogs.confirmDestructive(this, "Delete Connection Profile",
                "Delete connection profile \"" + profile.name() + "\" and its saved password?",
                "Delete")) {
            return;
        }
        try {
            CredentialPrompts.runBackground(this, "Delete connection profile",
                    "Deleting connection profile…", () -> {
                        context.connectionProfiles().delete(profile.id());
                        return null;
                    });
            statusLabel.setText("Deleted connection profile \"" + profile.name() + "\"");
            refresh();
        } catch (RuntimeException e) {
            Dialogs.showError(this, "Could not delete profile", e.getMessage());
        }
    }

    private void testSelected() {
        ConnectionProfile profile = selectedProfile();
        if (profile == null) {
            return;
        }
        char[] password = CredentialPrompts.resolveConnectionPassword(this, context, profile, true);
        if (password == null) {
            return;
        }
        testProfile(profile, password);
    }

    private void testProfile(ConnectionProfile profile, char[] password) {
        statusLabel.setText("Testing connection \"" + profile.name() + "\"…");
        testButton.setEnabled(false);
        SwingWorker<JdbcConnectionFactory.ConnectionInfo, Void> worker = new SwingWorker<>() {
            @Override
            protected JdbcConnectionFactory.ConnectionInfo doInBackground() {
                return context.jdbcConnections().testConnection(profile, password, 10);
            }

            @Override
            protected void done() {
                try {
                    testButton.setEnabled(selectedProfile() != null);
                    try {
                        JdbcConnectionFactory.ConnectionInfo info = get();
                        statusLabel.setText("Connection OK: " + info.productName() + " " + info.productVersion());
                        Dialogs.showMessage(ConnectionsPanel.this, "Connection Test",
                                "Connected successfully.\nServer: " + info.productName() + " "
                                        + info.productVersion() + "\nDriver: " + info.driverName() + " "
                                        + info.driverVersion());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } catch (ExecutionException e) {
                        Throwable cause = e.getCause() == null ? e : e.getCause();
                        String message = cause.getMessage() == null ? cause.toString() : cause.getMessage();
                        statusLabel.setText("Connection failed: " + message);
                        Dialogs.showError(ConnectionsPanel.this, "Connection Test Failed", message);
                    }
                } finally {
                    WaitCursor.pop();
                }
            }
        };
        WaitCursor.push();
        worker.execute();
    }

    private void editProfile(ConnectionProfile existing) {
        JDialog dialog = Dialogs.modal(this,
                existing == null ? "Add Connection Profile" : "Edit Connection Profile");

        JTextField nameField = new JTextField(existing == null ? "" : existing.name(), 24);
        JComboBox<DriverCatalog.DriverEntry> driverCombo = new JComboBox<>(
                DriverCatalog.all().toArray(DriverCatalog.DriverEntry[]::new));
        driverCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                          boolean isSelected, boolean cellHasFocus) {
                return super.getListCellRendererComponent(list,
                        value instanceof DriverCatalog.DriverEntry e ? e.displayName() : value, index,
                        isSelected, cellHasFocus);
            }
        });
        if (existing != null) {
            DriverCatalog.find(existing.driverId()).ifPresent(driverCombo::setSelectedItem);
        }
        JTextField hostField = new JTextField(existing == null ? "" : existing.host(), 24);
        JTextField portField = new JTextField(existing == null ? "" : existing.port(), 6);
        JTextField databaseField = new JTextField(existing == null ? "" : existing.database(), 24);
        JTextField urlField = new JTextField(existing == null ? "" : existing.url(), 34);
        JTextField userField = new JTextField(existing == null ? "" : existing.user(), 24);
        JPasswordField passwordField = new JPasswordField(24);
        passwordField.setToolTipText(existing != null && existing.hasSavedSecret()
                ? "Leave blank to keep the existing remembered password" : "Not stored unless Remember is checked");
        JCheckBox rememberCheck = new JCheckBox("Remember password (encrypted with master password)",
                existing != null && existing.rememberPassword());
        JCheckBox showPasswordCheck = new JCheckBox("Show password");
        char hiddenEcho = passwordField.getEchoChar();
        showPasswordCheck.addActionListener(e ->
                passwordField.setEchoChar(showPasswordCheck.isSelected() ? (char) 0 : hiddenEcho));

        FormLayout form = new FormLayout();
        form.setBorder(UiSizing.emptyBorder(10, 10, 6, 10));
        form.addRow("name", "Name:", nameField, null);
        form.addRow("driver", "Driver:", driverCombo, null);
        form.addRow("host", "Host (server databases):", hostField, null);
        form.addRow("port", "Port (optional):", portField, null);
        form.addRow("database", "Database / file path:", databaseField, null);
        form.addRow("url", "JDBC URL (optional override):", urlField, null);
        form.addRow("user", "User:", userField, null);
        form.addRow("password", "Password:", passwordField,
                existing != null && existing.hasSavedSecret()
                        ? "Leave blank to keep the existing remembered password." : null);
        form.addFullRow(showPasswordCheck);
        form.addFullRow(rememberCheck);
        JLabel note = new JLabel("<html><i>Use JDBC URL override for in-memory/custom URLs; otherwise database "
                + "(and host for server drivers) builds the URL. Passwords are never displayed or logged.</i></html>");
        note.setForeground(ThemeColors.mutedForeground());
        form.addFullRow(note);

        JButton save = new JButton("Save");
        JButton cancel = new JButton("Cancel");
        cancel.addActionListener(e -> {
            passwordField.setText("");
            dialog.dispose();
        });
        dialog.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent e) {
                passwordField.setText("");
            }
        });
        save.addActionListener(e -> {
            form.clearErrors();
            ConnectionProfile candidate = new ConnectionProfile(
                    existing == null ? UUID.randomUUID().toString() : existing.id(),
                    nameField.getText(), driverCombo.getSelectedItem() instanceof DriverCatalog.DriverEntry d
                    ? d.id() : "", hostField.getText(), portField.getText(), databaseField.getText(),
                    urlField.getText(), userField.getText(), rememberCheck.isSelected(), "password");
            char[] password = passwordField.getPassword();
            try {
                SavePrep prep = CredentialPrompts.runBackground(dialog, "Save connection profile",
                        "Checking connection profile…", () -> {
                            List<ConnectionProfile> existingList;
                            try {
                                existingList = context.connectionProfiles().list();
                            } catch (RuntimeException ex) {
                                existingList = List.of();
                            }
                            List<String> errors = ConnectionProfileRepository.validate(candidate, existingList);
                            boolean hasExistingSecret = existing != null && existing.hasSavedSecret()
                                    && context.secretStore().hasSecret(existing.id(), existing.secretRef());
                            return new SavePrep(errors, hasExistingSecret);
                        });
                if (!prep.errors().isEmpty()) {
                    for (String error : prep.errors()) {
                        String fieldId = fieldForProfileError(error);
                        if (fieldId != null) {
                            form.setFieldError(fieldId, error);
                        } else {
                            form.setGeneralError(error);
                        }
                    }
                    form.focusFirstInvalid();
                    return;
                }
                if (candidate.rememberPassword() && password.length == 0 && !prep.hasExistingSecret()) {
                    form.setFieldError("password",
                            "Enter a password to remember, or uncheck Remember password.");
                    Dialogs.focusComponent(passwordField);
                    return;
                }
                try {
                    SecretStore.EncryptedSecret encrypted = null;
                    if (candidate.rememberPassword() && password.length > 0) {
                        if (!context.secretStore().hasMasterPassword()) {
                            if (!CredentialPrompts.promptCreateMasterPassword(dialog, context)) {
                                return;
                            }
                        } else if (!context.secretStore().isUnlocked()) {
                            if (!CredentialPrompts.promptUnlock(dialog, context)) {
                                return;
                            }
                        }
                        encrypted = context.secretStore().encryptSecret(candidate.id(), "password", password);
                    }
                    // Profile row and remembered secret are saved/deleted in one settings transaction.
                    SecretStore.EncryptedSecret savedSecret = encrypted;
                    ConnectionProfile saved = CredentialPrompts.runBackground(dialog, "Save connection profile",
                            "Saving connection profile…",
                            () -> context.connectionProfiles().save(candidate, savedSecret));
                    passwordField.setText("");
                    dialog.dispose();
                    statusLabel.setText("Saved connection profile \"" + saved.name() + "\"");
                    refresh();
                } catch (RuntimeException ex) {
                    form.setGeneralError(ex.getMessage());
                }
            } catch (RuntimeException ex) {
                form.setGeneralError(ex.getMessage());
            } finally {
                SecretStore.clear(password);
            }
        });
        DialogButtons.setDefaultButton(dialog.getRootPane(), save);
        JPanel south = DialogButtons.panel(
                DialogButtons.primary(save), DialogButtons.cancel(cancel));
        south.setBorder(UiSizing.emptyBorder(0, 10, 8, 10));
        JScrollPane scroll = new JScrollPane(form);
        scroll.setBorder(null);
        dialog.setContentPane(new JPanel(new BorderLayout()) {{
            add(scroll, BorderLayout.CENTER);
            add(south, BorderLayout.SOUTH);
        }});
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(460, 360),
                UiSizing.logicalDimension(580, 500));
        Dialogs.installKeyboard(dialog.getRootPane(), save, dialog::dispose);
        Dialogs.firstFocus(dialog, nameField);
        dialog.setLocationRelativeTo(this);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
    }

    private static String fieldForProfileError(String error) {
        if (error == null) {
            return null;
        }
        String lower = error.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("name")) {
            return "name";
        }
        if (lower.contains("driver")) {
            return "driver";
        }
        if (lower.contains("port")) {
            return "port";
        }
        if (lower.contains("url")) {
            return "url";
        }
        if (lower.contains("host")) {
            return "host";
        }
        if (lower.contains("database") || lower.contains("file")) {
            return "database";
        }
        return null;
    }

    private static final class ProfileTableModel extends AbstractTableModel {
        private static final String[] COLUMNS = {"Name", "Driver", "Host / URL", "Database", "Remember password"};
        private List<ConnectionProfile> profiles = new ArrayList<>();

        void setProfiles(List<ConnectionProfile> list) {
            profiles = new ArrayList<>(list);
            fireTableDataChanged();
        }

        @Override
        public int getRowCount() {
            return profiles.size();
        }

        @Override
        public int getColumnCount() {
            return COLUMNS.length;
        }

        @Override
        public String getColumnName(int column) {
            return COLUMNS[column];
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            ConnectionProfile profile = profiles.get(rowIndex);
            return switch (columnIndex) {
                case 0 -> profile.name();
                case 1 -> DriverCatalog.find(profile.driverId()).map(DriverCatalog.DriverEntry::displayName)
                        .orElse(profile.driverId());
                case 2 -> !profile.url().isBlank() ? profile.url()
                        : (!profile.host().isBlank() ? profile.host()
                        + (profile.port().isBlank() ? "" : ":" + profile.port()) : "");
                case 3 -> profile.database();
                default -> profile.rememberPassword() ? "Yes" : "No";
            };
        }
    }
}
