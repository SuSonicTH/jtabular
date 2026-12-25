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
        int choice = JOptionPane.showConfirmDialog(this,
                "Delete all remembered passwords and the master password?\n"
                        + "This cannot be undone; you will need to re-enter database passwords.",
                "Delete all remembered passwords", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        if (choice != JOptionPane.YES_OPTION) {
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
            JOptionPane.showMessageDialog(this, e.getMessage(), "Could not reset credentials",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    private void deleteSelected() {
        ConnectionProfile profile = selectedProfile();
        if (profile == null) {
            return;
        }
        int choice = JOptionPane.showConfirmDialog(this,
                "Delete connection profile \"" + profile.name() + "\" and its saved password?",
                "Delete connection profile", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        if (choice != JOptionPane.YES_OPTION) {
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
            JOptionPane.showMessageDialog(this, e.getMessage(), "Could not delete profile",
                    JOptionPane.ERROR_MESSAGE);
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
                        JOptionPane.showMessageDialog(ConnectionsPanel.this,
                                "Connected successfully.\nServer: " + info.productName() + " "
                                        + info.productVersion() + "\nDriver: " + info.driverName() + " "
                                        + info.driverVersion(),
                                "Connection test", JOptionPane.INFORMATION_MESSAGE);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } catch (ExecutionException e) {
                        Throwable cause = e.getCause() == null ? e : e.getCause();
                        String message = cause.getMessage() == null ? cause.toString() : cause.getMessage();
                        statusLabel.setText("Connection failed: " + message);
                        JOptionPane.showMessageDialog(ConnectionsPanel.this, message, "Connection test failed",
                                JOptionPane.ERROR_MESSAGE);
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
        Window owner = SwingUtilities.getWindowAncestor(this);
        JDialog dialog = new JDialog(owner, existing == null ? "Add Connection Profile" : "Edit Connection Profile",
                JDialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);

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

        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(UiSizing.emptyBorder(10, 10, 6, 10));
        GridBagConstraints gc = new GridBagConstraints();
        UiSizing.setInsets(gc, 3, 4, 3, 4);
        gc.anchor = GridBagConstraints.WEST;
        gc.fill = GridBagConstraints.HORIZONTAL;
        int row = 0;
        addRow(form, gc, row++, "Name:", nameField);
        addRow(form, gc, row++, "Driver:", driverCombo);
        addRow(form, gc, row++, "Host (server databases):", hostField);
        addRow(form, gc, row++, "Port (optional):", portField);
        addRow(form, gc, row++, "Database / file path:", databaseField);
        addRow(form, gc, row++, "JDBC URL (optional override):", urlField);
        addRow(form, gc, row++, "User:", userField);
        addRow(form, gc, row++, "Password:", passwordField);
        gc.gridy = row++;
        gc.gridx = 1;
        gc.gridwidth = 2;
        form.add(rememberCheck, gc);
        gc.gridy = row;
        gc.gridx = 0;
        gc.gridwidth = 3;
        form.add(new JLabel("<html><i>Use JDBC URL override for in-memory/custom URLs; otherwise database "
                + "(and host for server drivers) builds the URL. Empty password fields are not saved. "
                + "Passwords are never displayed or logged.</i></html>"), gc);

        JButton save = new JButton("Save");
        JButton cancel = new JButton("Cancel");
        cancel.addActionListener(e -> dialog.dispose());
        save.addActionListener(e -> {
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
                    JOptionPane.showMessageDialog(dialog, String.join("\n", prep.errors()),
                            "Invalid connection profile", JOptionPane.WARNING_MESSAGE);
                    return;
                }
                if (candidate.rememberPassword() && password.length == 0 && !prep.hasExistingSecret()) {
                    JOptionPane.showMessageDialog(dialog,
                            "Enter a password to remember, or uncheck Remember password.",
                            "Password required", JOptionPane.WARNING_MESSAGE);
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
                    dialog.dispose();
                    statusLabel.setText("Saved connection profile \"" + saved.name() + "\"");
                    refresh();
                } catch (RuntimeException ex) {
                    JOptionPane.showMessageDialog(dialog, ex.getMessage(), "Could not save profile",
                            JOptionPane.ERROR_MESSAGE);
                }
            } catch (RuntimeException ex) {
                JOptionPane.showMessageDialog(dialog, ex.getMessage(), "Could not save profile",
                        JOptionPane.ERROR_MESSAGE);
            } finally {
                SecretStore.clear(password);
            }
        });
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.add(save);
        buttons.add(cancel);
        JPanel south = new JPanel(new BorderLayout());
        south.setBorder(UiSizing.emptyBorder(4, 10, 8, 10));
        south.add(buttons, BorderLayout.EAST);
        dialog.getContentPane().setLayout(new BorderLayout());
        dialog.getContentPane().add(form, BorderLayout.CENTER);
        dialog.getContentPane().add(south, BorderLayout.SOUTH);
        UiSizing.setWindowSize(dialog, 620, 410);
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    private static void addRow(JPanel panel, GridBagConstraints gc, int row, String label, Component field) {
        gc.gridy = row;
        gc.gridx = 0;
        gc.gridwidth = 1;
        panel.add(new JLabel(label), gc);
        gc.gridx = 1;
        gc.gridwidth = 2;
        panel.add(field, gc);
        gc.gridwidth = 1;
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
