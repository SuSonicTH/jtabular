package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.io.CsvAnalyzer;
import net.weichware.jtable.io.CsvColumnConfig;
import net.weichware.jtable.io.CsvField;
import net.weichware.jtable.io.CsvTableNames;
import net.weichware.jtable.io.CsvValueConverter;
import net.weichware.jtable.io.ImportFormat;
import net.weichware.jtable.io.JsonTableReader;
import net.weichware.jtable.io.TabularAnalysis;
import net.weichware.jtable.io.TabularImportConfig;
import net.weichware.jtable.io.TabularImportService;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * JSON array / NDJSON import wizard: preview, inferred/editable columns with CSV-parity
 * constraints, target name, progress/cancel and batching import. XLSX is routed to
 * {@link XlsxImportWizardDialog}; there is no dead XLSX branch here.
 */
public final class StructuredImportWizardDialog {

    private StructuredImportWizardDialog() {
    }

    /** Implicit file opening: a matching fixed-width spec wins before extension-based selection. */
    public static void show(Component parent, AppContext context, Path file) {
        ImportFormat requested = ImportFormat.resolveImplicit(file, context.workspace(), context.settingsStore());
        switch (requested) {
            case FIXED_WIDTH -> FixedWidthImportWizardDialog.show(parent, context, file);
            case CSV, TSV -> CsvWizardDialog.show(parent, context, file);
            case SQL -> SqlImportDialog.show(parent, context, file);
            case XLSX -> XlsxImportWizardDialog.show(parent, context, file);
            default -> show(parent, context, file, requested);
        }
    }

    /** Explicit structured import choice (never overridden by fixed-width filename patterns). */
    public static void show(Component parent, AppContext context, Path file, ImportFormat requested) {
        if (requested == ImportFormat.XLSX) {
            XlsxImportWizardDialog.show(parent, context, file);
            return;
        }
        if (requested != ImportFormat.JSON && requested != ImportFormat.NDJSON) {
            Dialogs.showMessage(parent, "Import",
                    "Unsupported structured import format: " + file.getFileName());
            return;
        }
        new Wizard(parent, context, file, requested).show();
    }

    private static final class Wizard {
        private final Component parent;
        private final AppContext context;
        private final Path file;
        private final ImportFormat requestedFormat;
        private final JDialog dialog;
        private TabularAnalysis analysis;
        private final JCheckBox headerCheck = new JCheckBox("First row is header");
        private final JTextField targetField = new JTextField(22);
        private final JTextArea hintLabel = new JTextArea(" ");
        private final JProgressBar progressBar = new JProgressBar();
        private final JButton importButton = new JButton("Import");
        private final JButton cancelButton = new JButton("Cancel");
        private final ImportColumnTableModel columnModel = new ImportColumnTableModel();
        private final PreviewModel previewModel = new PreviewModel();
        private final JTable previewTable = new JTable(previewModel);
        private final JTable columnsTable = new JTable(columnModel);
        private final AtomicBoolean cancelRequested = new AtomicBoolean();
        private boolean updating;
        private boolean importing;
        private boolean analyzing;
        private String lastAutoTarget = "";
        private boolean importingJob;

        Wizard(Component parent, AppContext context, Path file, ImportFormat requestedFormat) {
            this.parent = parent;
            this.context = context;
            this.file = file;
            this.requestedFormat = requestedFormat;
            this.dialog = Dialogs.modal(parent, "Import " + requestedFormat.displayName());
            this.dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
            this.columnModel.setHintHandler(this::showHint);
            this.columnModel.setPreviewCallbacks(previewModel::columnsChanged,
                    previewModel::fireTableDataChanged);
        }

        private void showHint(String message) {
            hintLabel.setForeground(ThemeColors.mutedForeground());
            hintLabel.setText(message == null ? "" : message);
        }

        private void showHintError(String message) {
            hintLabel.setForeground(ThemeColors.errorForeground());
            hintLabel.setText(message == null ? "" : message);
        }

        void show() {
            JDialog loading = Dialogs.modal(parent, "Analyzing " + file.getFileName());
            loading.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
            JProgressBar bar = new JProgressBar();
            bar.setIndeterminate(true);
            bar.setStringPainted(true);
            bar.setString("Analyzing file…");
            JButton cancel = new JButton("Cancel");
            AtomicBoolean loadCancelled = new AtomicBoolean();
            cancel.addActionListener(e -> {
                loadCancelled.set(true);
                cancel.setEnabled(false);
                bar.setString("Cancelling…");
            });
            JPanel panel = new JPanel(new BorderLayout(UiSizing.px(8), UiSizing.px(8)));
            panel.setBorder(UiSizing.emptyBorder(12, 12, 8, 12));
            panel.add(bar, BorderLayout.CENTER);
            panel.add(DialogButtons.panel(DialogButtons.cancel(cancel)), BorderLayout.SOUTH);
            loading.setContentPane(panel);
            UiSizing.fitWindow(loading, UiSizing.logicalDimension(320, 120),
                    UiSizing.logicalDimension(430, 160));
            Dialogs.installKeyboard(loading.getRootPane(), cancel, () -> {
            }, Dialogs.KeyboardOptions.forBusy());
            loading.setLocationRelativeTo(parent);
            boolean[] finished = {false};
            Thread worker = new Thread(() -> {
                TabularAnalysis loaded = null;
                Throwable error = null;
                try {
                    loaded = JsonTableReader.analyze(file, requestedFormat, loadCancelled::get);
                } catch (net.weichware.jtable.io.CsvImportCancelledException e) {
                    // cancelled by user
                } catch (IOException | RuntimeException e) {
                    if (!loadCancelled.get()) {
                        error = e;
                    }
                }
                final TabularAnalysis result = loaded;
                final Throwable failure = error;
                SwingUtilities.invokeLater(() -> {
                    finished[0] = true;
                    loading.dispose();
                    if (loadCancelled.get() && result == null) {
                        return;
                    }
                    if (failure != null) {
                        Dialogs.showError(parent, "Import",
                                "Could not analyze file: " + failure.getMessage());
                        return;
                    }
                    if (result == null) {
                        return;
                    }
                    analysis = result;
                    buildUi();
                    loadAnalysis();
                    ImportDialogShell.configureDialog(dialog, importButton, this::cancelOrClose, targetField);
                    dialog.setLocationRelativeTo(parent);
                    if (!java.awt.GraphicsEnvironment.isHeadless()) {
                        dialog.setVisible(true);
                    }
                });
            }, "jt-import-analyze");
            worker.setDaemon(true);
            worker.start();
            if (!finished[0] && !java.awt.GraphicsEnvironment.isHeadless()) {
                loading.setVisible(true);
            }
        }

        private void buildUi() {
            dialog.setLayout(new BorderLayout());
            JPanel options = new JPanel(new BorderLayout(UiSizing.px(8), UiSizing.px(4)));
            options.setBorder(UiSizing.emptyBorder(8, 8, 4, 8));
            JLabel fileLabel = new JLabel("File: " + file.getFileName() + " (" + requestedFormat.displayName() + ")");
            options.add(fileLabel, BorderLayout.WEST);
            hintLabel.setEditable(false);
            hintLabel.setOpaque(false);
            hintLabel.setLineWrap(true);
            hintLabel.setWrapStyleWord(true);
            hintLabel.setForeground(ThemeColors.mutedForeground());
            hintLabel.setBorder(null);
            JScrollPane hintScroll = new JScrollPane(hintLabel);
            hintScroll.setBorder(null);
            hintScroll.setPreferredSize(UiSizing.logicalDimension(UiSizing.px(320), UiSizing.px(36)));
            options.add(hintScroll, BorderLayout.CENTER);

            headerCheck.setEnabled(false);
            headerCheck.setToolTipText("JSON array / NDJSON files have no separate header row");
            JPanel targetPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, UiSizing.px(4), 0));
            JLabel targetLabel = new JLabel("Target table:");
            targetLabel.setLabelFor(targetField);
            targetPanel.add(targetLabel);
            targetPanel.add(targetField);
            targetPanel.add(headerCheck);
            options.add(targetPanel, BorderLayout.EAST);

            previewTable.setDefaultEditor(Object.class, null);
            UiSizing.setRowHeight(previewTable, 22);
            previewTable.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
            previewTable.getTableHeader().setReorderingAllowed(false);
            JScrollPane previewScroll = new JScrollPane(previewTable);
            previewScroll.setBorder(BorderFactory.createTitledBorder(
                    "Preview (first " + CsvAnalyzer.PREVIEW_ROWS + " data rows, read-only)"));

            UiSizing.setRowHeight(columnsTable, 24);
            columnsTable.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
            UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(0), 160);
            UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(1), 160);
            UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(2), 60);
            UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(3), 75);
            UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(4), 60);
            UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(5), 190);
            columnsTable.getColumnModel().getColumn(1).setCellEditor(new SqlTypeCellEditor(false));
            JScrollPane columnsScroll = new JScrollPane(columnsTable);
            columnsScroll.setBorder(BorderFactory.createTitledBorder(
                    "Column names / types / constraints / optional date-time pattern"));

            JSplitPane split = ImportDialogShell.previewMappingSplit(previewScroll, columnsScroll, 0.68);
            JPanel center = new JPanel(new BorderLayout());
            center.setBorder(UiSizing.emptyBorder(0, 8, 0, 8));
            center.add(split, BorderLayout.CENTER);

            progressBar.setString("0 rows");
            JPanel south = ImportDialogShell.footer(progressBar, null, importButton, cancelButton);

            // Keep the header option reachable in the consistent top position even though JSON lacks headers.
            dialog.add(options, BorderLayout.NORTH);
            dialog.add(center, BorderLayout.CENTER);
            dialog.add(south, BorderLayout.SOUTH);
            columnsTable.getModel().addTableModelListener(e -> previewModel.columnsChanged());
            importButton.addActionListener(e -> startImport());
            cancelButton.addActionListener(e -> cancelOrClose());
            Runnable escapeOrClose = this::cancelOrClose;
            dialog.addWindowListener(new java.awt.event.WindowAdapter() {
                @Override
                public void windowClosing(java.awt.event.WindowEvent e) {
                    cancelOrClose();
                }
            });
            if (targetField.getText().isBlank()) {
                lastAutoTarget = suggestedTargetName();
                targetField.setText(lastAutoTarget);
            }
        }

        private void cancelOrClose() {
            if (importing || importingJob) {
                cancelRequested.set(true);
                showHint("Cancelling import…");
                cancelButton.setEnabled(false);
            } else {
                dialog.dispose();
            }
        }

        private String suggestedTargetName() {
            return CsvTableNames.sanitizeFileName(file);
        }

        private void loadAnalysis() {
            updating = true;
            try {
                headerCheck.setSelected(false);
            } finally {
                updating = false;
            }
            columnModel.setColumns(analysis.columns());
            previewModel.setData(analysis.previewRows(), columnModel.columns());
            previewTable.getTableHeader().revalidate();
            rebuildColumnEditors();
            showHint(analysis.format().displayName() + " — " + analysis.columns().size()
                    + " column(s), " + analysis.previewRows().size() + " preview row(s)");
        }

        private void rebuildColumnEditors() {
            if (columnsTable.getColumnCount() < 2) {
                return;
            }
            columnsTable.getColumnModel().getColumn(1).setCellEditor(new SqlTypeCellEditor(false));
        }

        private void startImport() {
            if (analyzing) {
                return;
            }
            if (columnsTable.isEditing()) {
                columnsTable.getCellEditor().stopCellEditing();
            }
            TabularImportConfig config;
            try {
                List<String> errors = columnModel.validationErrors();
                if (!errors.isEmpty()) {
                    throw new IllegalArgumentException(String.join("\n", errors));
                }
                config = new TabularImportConfig(file, analysis.format(), -1, false,
                        columnModel.columns(), targetField.getText().trim());
                TabularImportService.validateConfig(context.workspace(), config);
            } catch (RuntimeException e) {
                showHintError(e.getMessage());
                Dialogs.focusComponent(columnsTable);
                return;
            }
            importing = true;
            cancelRequested.set(false);
            setControlsEnabled(false);
            cancelButton.setEnabled(true);
            cancelButton.setText("Cancel Import");
            progressBar.setIndeterminate(true);
            progressBar.setString("Importing…");
            showHint("Importing on a background thread…");
            context.importTableAsync(config, cancelRequested::get, rows -> {
                progressBar.setString(rows + " row(s) imported");
            }, () -> {
                importing = false;
                dialog.dispose();
            }, error -> {
                importing = false;
                setControlsEnabled(true);
                cancelButton.setEnabled(true);
                cancelButton.setText("Cancel");
                progressBar.setIndeterminate(false);
                progressBar.setString("Import failed");
                boolean cancelled = error != null
                        && error.toLowerCase(java.util.Locale.ROOT).contains("cancel");
                if (cancelled) {
                    showHint("Import cancelled; no table was created");
                    Dialogs.showMessage(dialog, "Import Cancelled", error);
                } else {
                    showHintError("Import failed; no table was created — " + error);
                    Dialogs.showError(dialog, "Import Failed", error);
                }
            });
        }

        private void setControlsEnabled(boolean enabled) {
            targetField.setEnabled(enabled);
            columnsTable.setEnabled(enabled);
            importButton.setEnabled(enabled);
        }

        private final class PreviewModel extends AbstractTableModel {
            private List<List<CsvField>> rows = List.of();
            private List<CsvColumnConfig> columns = List.of();

            void setData(List<List<CsvField>> previewRows, List<CsvColumnConfig> configs) {
                rows = previewRows;
                columns = configs;
                fireTableStructureChanged();
            }

            void columnsChanged() {
                columns = columnModel.columns();
                fireTableStructureChanged();
            }

            @Override
            public int getRowCount() {
                return rows.size();
            }

            @Override
            public int getColumnCount() {
                return columns.size();
            }

            @Override
            public String getColumnName(int column) {
                return column < columns.size() ? columns.get(column).name() : "";
            }

            @Override
            public Object getValueAt(int rowIndex, int columnIndex) {
                if (columnIndex >= columns.size() || rowIndex >= rows.size()) {
                    return "";
                }
                List<CsvField> row = rows.get(rowIndex);
                CsvField field = columnIndex < row.size() ? row.get(columnIndex) : new CsvField("", false);
                return CsvValueConverter.previewText(field, columns.get(columnIndex));
            }

            @Override
            public boolean isCellEditable(int rowIndex, int columnIndex) {
                return false;
            }
        }
    }
}
