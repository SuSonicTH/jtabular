package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.security.DriverCatalog;
import net.weichware.jtable.security.DriverDownloadManager;

import net.weichware.jtable.ui.UiSizing;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Settings → Drivers panel: lists bundled/downloaded/available drivers with licenses,
 * downloads with explicit license confirmation/progress/cancel and removes downloaded
 * drivers. Bundled drivers cannot be removed.
 */
public final class DriversPanel extends JPanel {

    private final AppContext context;
    private final DriverTableModel model = new DriverTableModel();
    private final JTable table = new JTable(model);
    private final JLabel statusLabel = new JLabel(" ");
    private final JButton licenseButton = new JButton("View License…");
    private final JButton downloadButton = new JButton("Download…");
    private final JButton removeButton = new JButton("Remove");
    private final JButton refreshButton = new JButton("Refresh");

    public DriversPanel(AppContext context) {
        super(new BorderLayout(0, 6));
        this.context = context;
        setBorder(UiSizing.emptyBorder(8, 8, 8, 8));
        table.setSelectionMode(javax.swing.ListSelectionModel.SINGLE_SELECTION);
        UiSizing.setRowHeight(table, 22);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(0), 220);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(1), 110);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(2), 80);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(3), 230);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(4), 160);
        add(new JScrollPane(table), BorderLayout.CENTER);
        JPanel south = new JPanel(new BorderLayout(6, 4));
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        buttons.add(licenseButton);
        buttons.add(downloadButton);
        buttons.add(removeButton);
        buttons.add(refreshButton);
        south.add(buttons, BorderLayout.NORTH);
        south.add(statusLabel, BorderLayout.SOUTH);
        add(south, BorderLayout.SOUTH);
        table.getSelectionModel().addListSelectionListener(e -> updateButtons());
        licenseButton.addActionListener(e -> showLicense());
        downloadButton.addActionListener(e -> downloadSelected());
        removeButton.addActionListener(e -> removeSelected());
        refreshButton.addActionListener(e -> refresh());
        refresh();
    }

    private void refresh() {
        statusLabel.setText("Checking driver catalog and installed jars…");
        refreshButton.setEnabled(false);
        new javax.swing.SwingWorker<List<DriverDownloadManager.DriverStatus>, Void>() {
            @Override
            protected List<DriverDownloadManager.DriverStatus> doInBackground() {
                return context.driverDownloads().statuses();
            }

            @Override
            protected void done() {
                refreshButton.setEnabled(true);
                try {
                    model.setStatuses(get());
                    statusLabel.setText("Downloaded drivers are stored in " + context.config().driversDir());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (java.util.concurrent.ExecutionException e) {
                    model.setStatuses(List.of());
                    Throwable cause = e.getCause() == null ? e : e.getCause();
                    statusLabel.setText("Could not read driver catalog/status: " + cause.getMessage());
                }
                updateButtons();
            }
        }.execute();
    }

    private DriverDownloadManager.DriverStatus selectedStatus() {
        int row = table.getSelectedRow();
        return row < 0 || row >= model.statuses.size() ? null : model.statuses.get(row);
    }

    private void updateButtons() {
        DriverDownloadManager.DriverStatus status = selectedStatus();
        licenseButton.setEnabled(status != null);
        boolean downloadable = status != null
                && (status.status() == DriverDownloadManager.Status.AVAILABLE
                || status.status() == DriverDownloadManager.Status.HASH_MISMATCH);
        downloadButton.setEnabled(downloadable);
        removeButton.setEnabled(status != null
                && !status.entry().bundled()
                && (status.status() == DriverDownloadManager.Status.DOWNLOADED
                || status.status() == DriverDownloadManager.Status.HASH_MISMATCH));
    }

    private void showLicense() {
        DriverDownloadManager.DriverStatus status = selectedStatus();
        if (status == null) {
            return;
        }
        DriverCatalog.DriverEntry entry = status.entry();
        JOptionPane.showMessageDialog(this,
                entry.displayName() + " " + entry.version() + "\n"
                        + "License: " + entry.licenseName() + "\n"
                        + "License URL: " + entry.licenseUrl() + "\n"
                        + "Coordinates: " + entry.coordinates() + "\n"
                        + "SHA-256: " + entry.sha256(),
                "Driver License", JOptionPane.INFORMATION_MESSAGE);
    }

    private void downloadSelected() {
        DriverDownloadManager.DriverStatus status = selectedStatus();
        if (status == null) {
            return;
        }
        DriverCatalog.DriverEntry entry = status.entry();
        String message = "Download " + entry.displayName() + " " + entry.version() + "?\n\n"
                + "License: " + entry.licenseName() + "\n"
                + "License URL: " + entry.licenseUrl() + "\n"
                + "Source: " + entry.mavenUrl() + "\n\n"
                + "The jar is verified against the pinned SHA-256 before installation. "
                + "By downloading you confirm that you accept the license terms.";
        int choice = JOptionPane.showConfirmDialog(this, message, "Confirm driver download and license",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (choice != JOptionPane.OK_OPTION) {
            return;
        }
        JDialog progress = new JDialog(SwingUtilities.getWindowAncestor(this), "Downloading " + entry.displayName(),
                JDialog.ModalityType.APPLICATION_MODAL);
        progress.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
        JProgressBar bar = new JProgressBar();
        bar.setIndeterminate(true);
        bar.setStringPainted(true);
        bar.setString("Downloading…");
        JButton cancel = new JButton("Cancel");
        AtomicBoolean cancelled = new AtomicBoolean();
        cancel.addActionListener(e -> {
            cancelled.set(true);
            cancel.setEnabled(false);
            bar.setString("Cancelling…");
        });
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(UiSizing.emptyBorder(12, 12, 8, 12));
        panel.add(bar, BorderLayout.CENTER);
        JPanel bp = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        bp.add(cancel);
        panel.add(bp, BorderLayout.SOUTH);
        progress.add(panel);
        progress.pack();
        progress.setLocationRelativeTo(this);
        boolean[] finished = {false};
        java.util.concurrent.atomic.AtomicLong latestBytes = new java.util.concurrent.atomic.AtomicLong();
        java.util.concurrent.atomic.AtomicBoolean progressQueued = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.function.LongConsumer progressListener = bytes -> {
            latestBytes.set(bytes);
            if (progressQueued.compareAndSet(false, true)) {
                SwingUtilities.invokeLater(() -> {
                    progressQueued.set(false);
                    long value = latestBytes.get();
                    bar.setIndeterminate(false);
                    bar.setMaximum(1000);
                    bar.setString(value + " bytes downloaded");
                });
            }
        };
        Thread worker = new Thread(() -> {
            Path installed = null;
            Throwable error = null;
            try {
                installed = context.driverDownloads().download(entry, true, progressListener, cancelled::get);
            } catch (Throwable e) {
                error = e;
            }
            final Path path = installed;
            final Throwable failure = error;
            SwingUtilities.invokeLater(() -> {
                finished[0] = true;
                progress.dispose();
                if (failure != null) {
                    String text = failure.getMessage() == null ? failure.toString() : failure.getMessage();
                    JOptionPane.showMessageDialog(this, text,
                            cancelled.get() ? "Driver download cancelled" : "Driver download failed",
                            cancelled.get() ? JOptionPane.INFORMATION_MESSAGE : JOptionPane.ERROR_MESSAGE);
                } else {
                    context.jdbcConnections().clearDriverCache();
                    statusLabel.setText("Downloaded and verified " + path);
                    refresh();
                }
            });
        }, "jt-driver-download");
        worker.setDaemon(true);
        worker.start();
        if (!finished[0]) {
            progress.setVisible(true);
        }
    }

    private void removeSelected() {
        DriverDownloadManager.DriverStatus status = selectedStatus();
        if (status == null) {
            return;
        }
        int choice = JOptionPane.showConfirmDialog(this,
                "Remove downloaded driver " + status.entry().displayName() + "?",
                "Remove driver", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        if (choice != JOptionPane.YES_OPTION) {
            return;
        }
        try {
            context.jdbcConnections().clearDriverCache();
            context.driverDownloads().remove(status.entry());
            refresh();
        } catch (RuntimeException e) {
            JOptionPane.showMessageDialog(this, e.getMessage(), "Could not remove driver",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    private static final class DriverTableModel extends AbstractTableModel {
        private static final String[] COLUMNS = {"Driver", "Status", "Version", "Coordinates", "License"};
        private List<DriverDownloadManager.DriverStatus> statuses = new ArrayList<>();

        void setStatuses(List<DriverDownloadManager.DriverStatus> list) {
            statuses = new ArrayList<>(list);
            fireTableDataChanged();
        }

        @Override
        public int getRowCount() {
            return statuses.size();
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
            DriverDownloadManager.DriverStatus status = statuses.get(rowIndex);
            DriverCatalog.DriverEntry entry = status.entry();
            return switch (columnIndex) {
                case 0 -> entry.displayName();
                case 1 -> switch (status.status()) {
                    case BUNDLED -> "Bundled";
                    case DOWNLOADED -> "Downloaded (verified)";
                    case AVAILABLE -> "Available";
                    case HASH_MISMATCH -> "Hash mismatch";
                };
                case 2 -> entry.version();
                case 3 -> entry.coordinates();
                default -> entry.licenseName();
            };
        }
    }
}
