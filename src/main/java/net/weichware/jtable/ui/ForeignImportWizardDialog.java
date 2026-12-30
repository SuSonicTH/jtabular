package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.config.ConnectionProfile;
import net.weichware.jtable.foreign.ForeignImportConfig;
import net.weichware.jtable.foreign.ForeignImportService;
import net.weichware.jtable.foreign.ForeignMetadataBrowser;
import net.weichware.jtable.foreign.JdbcTypeMapper;
import net.weichware.jtable.io.CsvTableNames;
import net.weichware.jtable.model.SchemaIntrospector;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.security.JdbcConnectionFactory;
import net.weichware.jtable.security.SecretStore;
import net.weichware.jtable.ui.Dialogs;
import net.weichware.jtable.ui.DialogButtons;
import net.weichware.jtable.ui.ThemeColors;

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
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Foreign database import wizard: choose connection profile, browse schemas/tables,
 * select one or more tables, review/edit target names and H2 type mappings, then import
 * streaming with progress/cancel. Passwords are prompted/decrypted only for the
 * connection and cleared after use.
 */
public final class ForeignImportWizardDialog {

    private ForeignImportWizardDialog() {
    }

    public static void show(Component parent, AppContext context) {
        List<ConnectionProfile> profiles;
        try {
            profiles = context.connectionProfiles().list();
        } catch (RuntimeException e) {
            Dialogs.showError(parent, "Foreign Import", "Could not read connection profiles: " + e.getMessage());
            return;
        }
        if (profiles.isEmpty()) {
            Dialogs.showMessage(parent, "Foreign Import",
                    "No connection profiles yet. Add one in Tools → Connections….");
            return;
        }
        new Wizard(parent, context, profiles).show();
    }

    private static final class Wizard {
        private final Component parent;
        private final AppContext context;
        private final List<ConnectionProfile> profiles;
        private final JDialog dialog;
        private final JComboBox<ConnectionProfile> profileCombo = new JComboBox<>();
        private final JButton connectButton = new JButton("Connect");
        private final JButton previewButton = new JButton("Preview Rows…");
        private final JComboBox<String> schemaCombo = new JComboBox<>();
        private final JTextArea hintLabel = new JTextArea("Choose a connection profile and click Connect.");
        private final TableModel tablesModel = new TableModel();
        private final JTable tablesTable = new JTable(tablesModel);
        private final ColumnsModel columnsModel = new ColumnsModel();
        private final JTable columnsTable = new JTable(columnsModel);
        private final JProgressBar progressBar = new JProgressBar();
        private final JButton importButton = new JButton("Import");
        private final JButton cancelButton = new JButton("Cancel");

        private Connection connection;
        private ConnectionProfile connectedProfile;
        private char[] profilePassword;
        private final Map<String, List<ColumnMapping>> mappingByTable = new LinkedHashMap<>();
        private final Map<String, List<ForeignMetadataBrowser.ForeignColumnInfo>> sourceColumnsByTable =
                new LinkedHashMap<>();
        private String currentColumnsKey;
        private boolean importing;
        private volatile boolean disposed;
        private long connectRequestId;
        private long tableRequestId;
        private long columnRequestId;
        private boolean updatingSchemas;
        private final AtomicBoolean cancelRequested = new AtomicBoolean();
        private final java.util.concurrent.ExecutorService metadataExecutor =
                java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "jt-foreign-wizard-metadata");
                    t.setDaemon(true);
                    return t;
                });

        Wizard(Component parent, AppContext context, List<ConnectionProfile> profiles) {
            this.parent = parent;
            this.context = context;
            this.profiles = profiles;
            this.dialog = Dialogs.modal(parent, "Import from Database");
            this.dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
        }

        void show() {
            buildUi();
            hintLabel.setEditable(false);
            hintLabel.setOpaque(false);
            hintLabel.setLineWrap(true);
            hintLabel.setWrapStyleWord(true);
            hintLabel.setForeground(ThemeColors.mutedForeground());
            hintLabel.setBorder(null);
            Runnable escapeOrClose = () -> {
                if (importing) {
                    cancelRequested.set(true);
                    cancelButton.setEnabled(false);
                    hintLabel.setText("Cancelling import…");
                    progressBar.setString("Cancelling…");
                } else {
                    dispose();
                }
            };
            DialogButtons.setDefaultButton(dialog.getRootPane(), importButton);
            Dialogs.installKeyboard(dialog.getRootPane(), importButton, escapeOrClose,
                    Dialogs.KeyboardOptions.defaults());
            dialog.addWindowListener(new java.awt.event.WindowAdapter() {
                @Override
                public void windowClosing(java.awt.event.WindowEvent e) {
                    escapeOrClose.run();
                }

                @Override
                public void windowClosed(java.awt.event.WindowEvent e) {
                    dispose();
                }
            });
            UiSizing.fitWindow(dialog, UiSizing.logicalDimension(820, 560),
                    UiSizing.logicalDimension(1080, 720));
            Dialogs.firstFocus(dialog, profileCombo);
            dialog.setLocationRelativeTo(parent);
            if (!java.awt.GraphicsEnvironment.isHeadless()) {
                dialog.setVisible(true);
            }
        }

        private void buildUi() {
            for (ConnectionProfile profile : profiles) {
                profileCombo.addItem(profile);
            }
            profileCombo.setRenderer(new DefaultListCellRenderer() {
                @Override
                public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                              boolean isSelected, boolean cellHasFocus) {
                    String text = value instanceof ConnectionProfile p
                            ? p.name() + " — " + p.driverId()
                            : (value == null ? "" : value.toString());
                    return super.getListCellRendererComponent(list, text, index, isSelected, cellHasFocus);
                }
            });
            JPanel top = new JPanel(new BorderLayout(6, 4));
            top.setBorder(UiSizing.emptyBorder(8, 8, 2, 8));
            JPanel profileRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
            profileRow.add(new JLabel("Connection:"));
            profileRow.add(profileCombo);
            profileRow.add(connectButton);
            profileRow.add(new JLabel("Schema:"));
            profileRow.add(schemaCombo);
            profileRow.add(previewButton);
            top.add(profileRow, BorderLayout.NORTH);
            JScrollPane hintScroll = new JScrollPane(hintLabel);
            hintScroll.setBorder(null);
            hintScroll.setPreferredSize(UiSizing.logicalDimension(UiSizing.px(400), UiSizing.px(34)));
            top.add(hintScroll, BorderLayout.SOUTH);
            connectButton.addActionListener(e -> connect());
            previewButton.addActionListener(e -> showPreviewSelected());
            previewButton.setEnabled(false);
            profileCombo.addActionListener(e -> {
                if (!importing && connectedProfile != null
                        && !connectedProfile.equals(profileCombo.getSelectedItem())) {
                    closeConnection();
                    connectedProfile = null;
                    if (profilePassword != null) {
                        SecretStore.clear(profilePassword);
                        profilePassword = null;
                    }
                    profileCombo.setEnabled(true);
                    tablesModel.setRows(List.of());
                    columnsModel.setColumns(List.of());
                    mappingByTable.clear();
                    sourceColumnsByTable.clear();
                    currentColumnsKey = null;
                    updateImportEnabled();
                }
            });
            schemaCombo.addActionListener(e -> {
                if (!updatingSchemas && connection != null && !importing) {
                    loadTables();
                }
            });

            TableSupport.configure(tablesTable, false);
            UiSizing.setColumnPreferredWidth(tablesTable.getColumnModel().getColumn(0), 55);
            UiSizing.setColumnPreferredWidth(tablesTable.getColumnModel().getColumn(1), 200);
            UiSizing.setColumnPreferredWidth(tablesTable.getColumnModel().getColumn(2), 120);
            UiSizing.setColumnPreferredWidth(tablesTable.getColumnModel().getColumn(3), 220);
            tablesTable.getSelectionModel().addListSelectionListener(e -> {
                if (!e.getValueIsAdjusting() && !importing) {
                    persistCurrentColumns();
                    loadColumnsForSelected();
                    updatePreviewButton();
                }
            });
            JScrollPane tablesScroll = new JScrollPane(tablesTable);
            tablesScroll.setBorder(BorderFactory.createTitledBorder("Tables (check to import; edit target names)"));

            TableSupport.configure(columnsTable, false);
            UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(0), 180);
            UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(1), 160);
            UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(2), 170);
            UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(3), 320);
            JScrollPane columnsScroll = new JScrollPane(columnsTable);
            columnsScroll.setBorder(BorderFactory.createTitledBorder(
                    "Columns for selected table (edit target names / H2 types)"));
            UiSizing.setMinimumSize(tablesScroll, 320, 150);
            UiSizing.setMinimumSize(columnsScroll, 320, 130);
            JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, tablesScroll, columnsScroll);
            split.setResizeWeight(0.55);
            split.setContinuousLayout(true);
            UiSizing.setDividerFraction(split, 0.55);

            progressBar.setStringPainted(true);
            progressBar.setString("Ready");
            JPanel south = new JPanel(new BorderLayout(8, 4));
            south.setBorder(UiSizing.emptyBorder(4, 8, 8, 8));
            south.add(progressBar, BorderLayout.CENTER);
            JPanel buttons = DialogButtons.panel(
                    DialogButtons.primary(importButton), DialogButtons.cancel(cancelButton));
            south.add(buttons, BorderLayout.EAST);

            dialog.getContentPane().setLayout(new BorderLayout());
            dialog.getContentPane().add(top, BorderLayout.NORTH);
            dialog.getContentPane().add(split, BorderLayout.CENTER);
            dialog.getContentPane().add(south, BorderLayout.SOUTH);

            importButton.setEnabled(false);
            tablesModel.onChanged = this::updateImportEnabled;
            importButton.addActionListener(e -> startImport());
            cancelButton.addActionListener(e -> {
                if (importing) {
                    cancelRequested.set(true);
                    cancelButton.setEnabled(false);
                    hintLabel.setText("Cancelling import…");
                    progressBar.setString("Cancelling…");
                } else {
                    dispose();
                }
            });
        }

        private void dispose() {
            disposed = true;
            connectRequestId++;
            tableRequestId++;
            columnRequestId++;
            closeConnection();
            connectedProfile = null;
            if (profilePassword != null) {
                SecretStore.clear(profilePassword);
                profilePassword = null;
            }
            metadataExecutor.shutdownNow();
            dialog.dispose();
        }

        private void closeConnection() {
            if (connection != null) {
                try {
                    connection.close();
                } catch (Exception ignored) {
                    // best effort
                }
                connection = null;
            }
        }

        private void connect() {
            ConnectionProfile profile = (ConnectionProfile) profileCombo.getSelectedItem();
            if (profile == null) {
                return;
            }
            char[] password = CredentialPrompts.resolveConnectionPassword(parent, context, profile, true);
            if (password == null) {
                return;
            }
            closeConnection();
            connectedProfile = null;
            if (profilePassword != null) {
                SecretStore.clear(profilePassword);
            }
            profilePassword = password;
            long requestId = ++connectRequestId;
            tableRequestId++;
            columnRequestId++;
            tablesModel.setRows(List.of());
            columnsModel.setColumns(List.of());
            mappingByTable.clear();
            sourceColumnsByTable.clear();
            currentColumnsKey = null;
            connectButton.setEnabled(false);
            profileCombo.setEnabled(false);
            schemaCombo.setEnabled(false);
            previewButton.setEnabled(false);
            updateImportEnabled();
            hintLabel.setText("Connecting to \"" + profile.name() + "\"…");
            char[] forConnect = password == null ? null : password.clone();
            SwingWorker<ConnectResult, Void> worker = new SwingWorker<>() {
                @Override
                protected ConnectResult doInBackground() throws Exception {
                    Connection conn = context.jdbcConnections().connect(profile, forConnect);
                    try {
                        List<String> schemas = ForeignMetadataBrowser.listSchemas(conn);
                        return new ConnectResult(conn, schemas);
                    } catch (Exception e) {
                        try {
                            conn.close();
                        } catch (Exception ignored) {
                            // best effort
                        }
                        throw e;
                    }
                }

                @Override
                protected void done() {
                    try {
                        if (disposed || requestId != connectRequestId) {
                            try {
                                ConnectResult stale = get();
                                if (stale.connection() != null) {
                                    stale.connection().close();
                                }
                            } catch (Exception ignored) {
                                // stale result
                            }
                            return;
                        }
                        connectButton.setEnabled(true);
                        try {
                            ConnectResult result = get();
                            connection = result.connection();
                            connectedProfile = profile;
                            profileCombo.setEnabled(true);
                            updatingSchemas = true;
                            try {
                                schemaCombo.removeAllItems();
                                for (String schema : result.schemas()) {
                                    schemaCombo.addItem(schema);
                                }
                            } finally {
                                updatingSchemas = false;
                            }
                            schemaCombo.setEnabled(true);
                            hintLabel.setText("Connected to " + profile.name() + ". Choose a schema/table.");
                            if (schemaCombo.getItemCount() > 0) {
                                loadTables();
                            }
                            updateImportEnabled();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        } catch (ExecutionException e) {
                            connection = null;
                            connectedProfile = null;
                            if (profilePassword != null) {
                                SecretStore.clear(profilePassword);
                                profilePassword = null;
                            }
                            profileCombo.setEnabled(true);
                            schemaCombo.setEnabled(false);
                            Throwable cause = e.getCause() == null ? e : e.getCause();
                            hintLabel.setText("Connection failed: "
                                    + (cause.getMessage() == null ? cause.toString() : cause.getMessage()));
                            updateImportEnabled();
                            Dialogs.showError(dialog, "Connection Failed", hintLabel.getText());
                        }
                    } finally {
                        WaitCursor.pop();
                    }
                }
            };
            WaitCursor.push();
            worker.execute();
        }

        private record ConnectResult(Connection connection, List<String> schemas) {
        }

        private void loadTables() {
            if (connection == null) {
                return;
            }
            String schema = (String) schemaCombo.getSelectedItem();
            long requestId = ++tableRequestId;
            columnRequestId++;
            Connection conn = connection;
            tablesModel.setRows(List.of());
            columnsModel.setColumns(List.of());
            currentColumnsKey = null;
            previewButton.setEnabled(false);
            hintLabel.setText("Loading tables…");
            updateImportEnabled();
            try {
                metadataExecutor.submit(() -> {
                    if (disposed || requestId != tableRequestId || conn != connection) {
                        return;
                    }
                    try {
                        List<ForeignMetadataBrowser.ForeignTableInfo> infos =
                                ForeignMetadataBrowser.listTables(conn, schema);
                        SwingUtilities.invokeLater(() -> {
                            if (disposed || requestId != tableRequestId || conn != connection) {
                                return;
                            }
                            List<TableRow> rows = new ArrayList<>();
                            Set<String> existing = targetNamesInWorkspace();
                            Set<String> usedTargets = new LinkedHashSet<>();
                            for (ForeignMetadataBrowser.ForeignTableInfo info : infos) {
                                String baseTarget = CsvTableNames.sanitize(info.table());
                                String target = baseTarget;
                                int suffix = 2;
                                while (existing.contains(target) || usedTargets.contains(target)) {
                                    target = baseTarget + "_" + suffix++;
                                }
                                usedTargets.add(target);
                                rows.add(new TableRow(info, false, target));
                            }
                            tablesModel.setRows(rows);
                            hintLabel.setText(rows.size() + " table(s) found in schema \""
                                    + (schema == null || schema.isBlank() ? "(default)" : schema) + "\"");
                            updateImportEnabled();
                            updatePreviewButton();
                        });
                    } catch (Exception e) {
                        SwingUtilities.invokeLater(() -> {
                            if (disposed || requestId != tableRequestId) {
                                return;
                            }
                            hintLabel.setText("Could not list tables: " + e.getMessage());
                        });
                    }
                });
            } catch (java.util.concurrent.RejectedExecutionException ignored) {
                // dialog disposed
            }
        }

        private Set<String> targetNamesInWorkspace() {
            Set<String> names = new LinkedHashSet<>();
            try {
                for (TableRef ref : context.workspace().listTables()) {
                    if ("PUBLIC".equals(ref.schema())) {
                        names.add(ref.name());
                    }
                }
            } catch (RuntimeException ignored) {
                // best effort
            }
            return names;
        }

        private static String keyOf(ForeignMetadataBrowser.ForeignTableInfo info) {
            return info.schema() + "\u0000" + info.table();
        }

        private void persistCurrentColumns() {
            if (currentColumnsKey == null) {
                return;
            }
            List<ColumnMapping> mappings = new ArrayList<>();
            for (ColumnRow row : columnsModel.rows) {
                mappings.add(new ColumnMapping(row.sourceName, row.targetName, row.targetType, row.warning));
            }
            mappingByTable.put(currentColumnsKey, mappings);
        }

        private void loadColumnsForSelected() {
            int row = tablesTable.getSelectedRow();
            updatePreviewButton();
            if (row < 0 || row >= tablesModel.rows.size() || connection == null) {
                return;
            }
            TableRow tableRow = tablesModel.rows.get(row);
            String key = keyOf(tableRow.info);
            if (mappingByTable.containsKey(key)) {
                columnRequestId++;
                columnsModel.setColumns(new ArrayList<>(mappingByTable.get(key)));
                currentColumnsKey = key;
                updateImportEnabled();
                return;
            }
            long requestId = ++columnRequestId;
            Connection conn = connection;
            hintLabel.setText("Loading columns for " + tableRow.info().displayName() + "…");
            updateImportEnabled();
            try {
                metadataExecutor.submit(() -> {
                    if (disposed || requestId != columnRequestId || conn != connection) {
                        return;
                    }
                    try {
                        List<ForeignMetadataBrowser.ForeignColumnInfo> infos =
                                ForeignMetadataBrowser.listColumns(conn, tableRow.info().schema(),
                                        tableRow.info().table());
                        List<ForeignColumnInfoHolder> holders = new ArrayList<>();
                        Set<String> usedNames = new LinkedHashSet<>();
                        for (ForeignMetadataBrowser.ForeignColumnInfo info : infos) {
                            String target = info.name();
                            String candidate = target;
                            int suffix = 2;
                            while (!usedNames.add(candidate)) {
                                candidate = target + "_" + suffix++;
                            }
                            holders.add(new ForeignColumnInfoHolder(info, candidate));
                        }
                        List<ColumnMapping> mappings = new ArrayList<>();
                        for (ForeignColumnInfoHolder holder : holders) {
                            mappings.add(new ColumnMapping(holder.info().name(), holder.targetName(),
                                    holder.info().targetType(), holder.info().warning()));
                        }
                        SwingUtilities.invokeLater(() -> {
                            if (disposed || requestId != columnRequestId || conn != connection) {
                                return;
                            }
                            mappingByTable.put(key, mappings);
                            int selected = tablesTable.getSelectedRow();
                            boolean stillSelected = selected >= 0 && selected < tablesModel.rows.size()
                                    && key.equals(keyOf(tablesModel.rows.get(selected).info()));
                            if (stillSelected) {
                                currentColumnsKey = key;
                                columnsModel.setColumns(new ArrayList<>(mappings));
                                hintLabel.setText(holders.size() + " column(s) in "
                                        + tableRow.info().displayName());
                                updatePreviewButton();
                            }
                            updateImportEnabled();
                        });
                    } catch (Exception e) {
                        SwingUtilities.invokeLater(() -> {
                            if (disposed || requestId != columnRequestId) {
                                return;
                            }
                            hintLabel.setText("Could not load columns: " + e.getMessage());
                        });
                    }
                });
            } catch (java.util.concurrent.RejectedExecutionException ignored) {
                // dialog disposed
            }
        }

        private void updatePreviewButton() {
            int row = tablesTable.getSelectedRow();
            previewButton.setEnabled(!disposed && !importing && connection != null && connectedProfile != null
                    && row >= 0 && row < tablesModel.rows.size());
        }

        private void updateImportEnabled() {
            boolean anySelected = false;
            boolean allMapped = true;
            for (TableRow row : tablesModel.rows) {
                if (!row.selected()) {
                    continue;
                }
                anySelected = true;
                List<ColumnMapping> mappings = mappingByTable.get(keyOf(row.info()));
                if (mappings == null || mappings.isEmpty()) {
                    allMapped = false;
                    break;
                }
            }
            importButton.setEnabled(!disposed && !importing && connection != null && connectedProfile != null
                    && anySelected && allMapped);
            if (anySelected && !allMapped && !importing && connection != null) {
                hintLabel.setText("Select each checked table to load its columns before importing");
            }
        }

        private void showPreviewSelected() {
            int row = tablesTable.getSelectedRow();
            if (row < 0 || row >= tablesModel.rows.size() || connection == null) {
                return;
            }
            ForeignMetadataBrowser.ForeignTableInfo info = tablesModel.rows.get(row).info();
            Connection conn = connection;
            long requestId = tableRequestId;
            previewButton.setEnabled(false);
            try {
                metadataExecutor.submit(() -> {
                    if (disposed || requestId != tableRequestId || conn != connection) {
                        return;
                    }
                    try {
                        ForeignMetadataBrowser.PreviewData preview =
                                ForeignMetadataBrowser.preview(conn, info.schema(), info.table(), 100);
                        SwingUtilities.invokeLater(() -> {
                            if (disposed || requestId != tableRequestId) {
                                return;
                            }
                            updatePreviewButton();
                            javax.swing.table.DefaultTableModel tm = new javax.swing.table.DefaultTableModel(
                                    preview.columns().toArray(new String[0]), 0);
                            for (Object[] previewRow : preview.rows()) {
                                tm.addRow(previewRow);
                            }
                            JTable previewTable = new JTable(tm);
                            previewTable.setEnabled(false);
                            JScrollPane scroll = new JScrollPane(previewTable);
                            UiSizing.setPreferredSize(scroll, 720, 280);
                            Dialogs.showContent(dialog,
                                    "Preview: " + info.displayName() + " (first " + preview.rows().size() + " rows)",
                                    scroll, "Close");
                        });
                    } catch (Exception e) {
                        SwingUtilities.invokeLater(() -> {
                            if (disposed || requestId != tableRequestId) {
                                return;
                            }
                            updatePreviewButton();
                            Dialogs.showError(dialog, "Preview Failed",
                                    "Could not preview table: " + e.getMessage());
                        });
                    }
                });
            } catch (java.util.concurrent.RejectedExecutionException ignored) {
                // dialog disposed
            }
        }

        private void startImport() {
            if (connection == null || connectedProfile == null || importing) {
                return;
            }
            if (tablesTable.isEditing()) {
                tablesTable.getCellEditor().stopCellEditing();
            }
            if (columnsTable.isEditing()) {
                columnsTable.getCellEditor().stopCellEditing();
            }
            persistCurrentColumns();
            List<ForeignImportConfig.ForeignTableSpec> specs = new ArrayList<>();
            List<String> targets = new ArrayList<>();
            try {
                for (TableRow row : tablesModel.rows) {
                    if (!row.selected) {
                        continue;
                    }
                    String key = keyOf(row.info);
                    List<ColumnMapping> mappings = mappingByTable.get(key);
                    if (mappings == null || mappings.isEmpty()) {
                        hintLabel.setForeground(ThemeColors.errorForeground());
                        hintLabel.setText("Select table \"" + row.info().displayName()
                                + "\" to load its columns before importing.");
                        Dialogs.focusComponent(tablesTable);
                        return;
                    }
                    List<ForeignImportConfig.ForeignColumnSpec> columns = new ArrayList<>();
                    for (ColumnMapping mapping : mappings) {
                        columns.add(new ForeignImportConfig.ForeignColumnSpec(mapping.sourceName,
                                mapping.targetName, mapping.targetType));
                    }
                    specs.add(new ForeignImportConfig.ForeignTableSpec(row.info.schema(), row.info().table(),
                            row.targetName, columns));
                    targets.add(row.targetName);
                }
                if (specs.isEmpty()) {
                    hintLabel.setForeground(ThemeColors.errorForeground());
                    hintLabel.setText("Check at least one table to import.");
                    Dialogs.focusComponent(tablesTable);
                    return;
                }
                ForeignImportConfig config = new ForeignImportConfig(specs);
                ForeignImportService.validateConfig(config, context.workspace());
                if (profilePassword == null) {
                    char[] password = CredentialPrompts.resolveConnectionPassword(parent, context,
                            connectedProfile, true);
                    if (password == null) {
                        return;
                    }
                    profilePassword = password;
                }
                beginImport(config, targets);
            } catch (RuntimeException e) {
                hintLabel.setForeground(ThemeColors.errorForeground());
                hintLabel.setText(e.getMessage() == null ? "Invalid foreign import configuration" : e.getMessage());
            }
        }

        private void beginImport(ForeignImportConfig config, List<String> targets) {
            importing = true;
            cancelRequested.set(false);
            importButton.setEnabled(false);
            connectButton.setEnabled(false);
            profileCombo.setEnabled(false);
            schemaCombo.setEnabled(false);
            tablesTable.setEnabled(false);
            columnsTable.setEnabled(false);
            previewButton.setEnabled(false);
            updateImportEnabled();
            cancelButton.setEnabled(true);
            cancelButton.setText("Cancel Import");
            progressBar.setIndeterminate(true);
            progressBar.setString("Importing…");
            hintLabel.setText("Importing on a background thread…");
            char[] password = profilePassword;
            profilePassword = null;
            ConnectionProfile profile = connectedProfile;
            context.importForeignAsync(profile, password, config, cancelRequested::get,
                    total -> progressBar.setString(total + " row(s) imported"),
                    result -> {
                        importing = false;
                        if (result.success()) {
                            dispose();
                            if (!targets.isEmpty()) {
                                context.openTable(new TableRef("PUBLIC", targets.get(0)));
                            }
                            return;
                        }
                        progressBar.setIndeterminate(false);
                        StringBuilder sb = new StringBuilder();
                        if (result.cancelled()) {
                            sb.append("Import cancelled.");
                        } else {
                            sb.append(result.errorMessage() == null ? "Import failed." : result.errorMessage());
                        }
                        for (ForeignImportService.TableResult table : result.tables()) {
                            sb.append("\n").append(table.sourceTable()).append(" -> ")
                                    .append(table.targetTable()).append(": ");
                            if (table.success()) {
                                sb.append(table.rowCount()).append(" row(s) imported");
                            } else {
                                sb.append(table.error() == null ? "failed" : table.error());
                            }
                        }
                        progressBar.setString(result.cancelled() ? "Cancelled" : "Import failed");
                        hintLabel.setText(result.cancelled() ? "Import cancelled"
                                : "Import stopped; see details");
                        connectButton.setEnabled(true);
                        profileCombo.setEnabled(connectedProfile == null);
                        schemaCombo.setEnabled(connection != null);
                        tablesTable.setEnabled(true);
                        columnsTable.setEnabled(true);
                        cancelButton.setEnabled(true);
                        cancelButton.setText("Cancel");
                        updateImportEnabled();
                        updatePreviewButton();
                        if (result.cancelled()) {
                            Dialogs.showMessage(dialog, "Import Cancelled", sb.toString());
                        } else {
                            Dialogs.showError(dialog, "Foreign Import Failed", sb.toString());
                        }
                    }, error -> {
                        importing = false;
                        progressBar.setIndeterminate(false);
                        progressBar.setString("Import failed");
                        hintLabel.setText("Import failed");
                        connectButton.setEnabled(true);
                        profileCombo.setEnabled(connectedProfile == null);
                        schemaCombo.setEnabled(connection != null);
                        tablesTable.setEnabled(true);
                        columnsTable.setEnabled(true);
                        cancelButton.setEnabled(true);
                        cancelButton.setText("Cancel");
                        updateImportEnabled();
                        updatePreviewButton();
                        Dialogs.showError(dialog, "Foreign Import Failed", error);
                    });
        }
    }

    private record TableRow(ForeignMetadataBrowser.ForeignTableInfo info, boolean selected, String targetName) {
    }

    private record ColumnMapping(String sourceName, String targetName, String targetType, String warning) {
    }

    private record ColumnRow(String sourceName, String targetName, String targetType, String warning) {
    }

    private record ForeignColumnInfoHolder(ForeignMetadataBrowser.ForeignColumnInfo info, String targetName) {
    }

    private static final class TableModel extends AbstractTableModel {
        private static final String[] COLUMNS = {"Import", "Source table", "Type", "Target table"};
        private final List<TableRow> rows = new ArrayList<>();
        Runnable onChanged;

        void setRows(List<TableRow> newRows) {
            rows.clear();
            rows.addAll(newRows);
            fireTableDataChanged();
            if (onChanged != null) {
                onChanged.run();
            }
        }

        @Override
        public int getRowCount() {
            return rows.size();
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
        public Class<?> getColumnClass(int columnIndex) {
            return columnIndex == 0 ? Boolean.class : String.class;
        }

        @Override
        public boolean isCellEditable(int rowIndex, int columnIndex) {
            return columnIndex == 0 || columnIndex == 3;
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            TableRow row = rows.get(rowIndex);
            return switch (columnIndex) {
                case 0 -> row.selected();
                case 1 -> row.info().table();
                case 2 -> row.info().type();
                default -> row.targetName();
            };
        }

        @Override
        public void setValueAt(Object value, int rowIndex, int columnIndex) {
            TableRow row = rows.get(rowIndex);
            if (columnIndex == 0) {
                rows.set(rowIndex, new TableRow(row.info(), Boolean.TRUE.equals(value), row.targetName()));
            } else if (columnIndex == 3) {
                rows.set(rowIndex, new TableRow(row.info(), row.selected(),
                        value == null ? "" : value.toString().trim()));
            }
            fireTableRowsUpdated(rowIndex, rowIndex);
            if (onChanged != null) {
                onChanged.run();
            }
        }
    }

    private static final class ColumnsModel extends AbstractTableModel {
        private static final String[] COLUMNS = {"Source column", "Target column", "Target H2 type", "Warning"};
        private final List<ColumnRow> rows = new ArrayList<>();

        void setColumns(List<ColumnMapping> mappings) {
            rows.clear();
            for (ColumnMapping mapping : mappings) {
                rows.add(new ColumnRow(mapping.sourceName(), mapping.targetName(), mapping.targetType(),
                        mapping.warning() == null ? "" : mapping.warning()));
            }
            fireTableDataChanged();
        }

        @Override
        public int getRowCount() {
            return rows.size();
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
        public boolean isCellEditable(int rowIndex, int columnIndex) {
            return columnIndex == 1 || columnIndex == 2;
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            ColumnRow row = rows.get(rowIndex);
            return switch (columnIndex) {
                case 0 -> row.sourceName();
                case 1 -> row.targetName();
                case 2 -> row.targetType();
                default -> row.warning();
            };
        }

        @Override
        public void setValueAt(Object value, int rowIndex, int columnIndex) {
            ColumnRow row = rows.get(rowIndex);
            String text = value == null ? "" : value.toString().trim();
            if (columnIndex == 1) {
                rows.set(rowIndex, new ColumnRow(row.sourceName(), text, row.targetType(), row.warning()));
            } else if (columnIndex == 2) {
                try {
                    JdbcTypeMapper.parseH2Type(text);
                    rows.set(rowIndex, new ColumnRow(row.sourceName(), row.targetName(), text, row.warning()));
                } catch (IllegalArgumentException e) {
                    rows.set(rowIndex, new ColumnRow(row.sourceName(), row.targetName(), text,
                            "Invalid target type: " + e.getMessage()));
                }
            }
            fireTableRowsUpdated(rowIndex, rowIndex);
        }
    }
}
