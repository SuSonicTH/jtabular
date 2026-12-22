package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.io.CsvAnalyzer;
import net.weichware.jtable.io.CsvColumnConfig;
import net.weichware.jtable.io.CsvImportCancelledException;
import net.weichware.jtable.io.CsvField;
import net.weichware.jtable.io.CsvTableNames;
import net.weichware.jtable.io.CsvTypeSpec;
import net.weichware.jtable.io.CsvValueConverter;
import net.weichware.jtable.io.ImportFormat;
import net.weichware.jtable.io.TabularAnalysis;
import net.weichware.jtable.io.TabularImportConfig;
import net.weichware.jtable.io.TabularImportService;
import net.weichware.jtable.io.XlsxTableReader;

import javax.swing.BorderFactory;
import javax.swing.DefaultCellEditor;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Shared wizard for JSON array / NDJSON / XLSX import: preview, inferred/editable columns,
 * XLSX sheet picker, header toggle, target name, progress/cancel and batching import.
 */
public final class StructuredImportWizardDialog {

    private static final String[] COMMON_TYPES = {"VARCHAR", "CHAR(255)", "INTEGER", "BIGINT", "SMALLINT",
            "BOOLEAN", "DECIMAL(10,2)", "DOUBLE PRECISION", "DATE", "TIME", "TIMESTAMP", "CLOB", "BLOB"};

    private StructuredImportWizardDialog() {
    }

    public static void show(Component parent, AppContext context, Path file) {
        ImportFormat requested = ImportFormat.fromFileName(file.getFileName().toString());
        if (requested != ImportFormat.JSON && requested != ImportFormat.NDJSON && requested != ImportFormat.XLSX) {
            JOptionPane.showMessageDialog(parent, "Unsupported structured import format: " + file.getFileName(),
                    "Import", JOptionPane.WARNING_MESSAGE);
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
        private final JComboBox<String> sheetCombo = new JComboBox<>();
        private final JCheckBox headerCheck = new JCheckBox("First row is header");
        private final JTextField targetField = new JTextField(22);
        private final JLabel hintLabel = new JLabel(" ");
        private final JProgressBar progressBar = new JProgressBar();
        private final JButton importButton = new JButton("Import");
        private final JButton cancelButton = new JButton("Cancel");
        private final ColumnModel columnModel = new ColumnModel();
        private final PreviewModel previewModel = new PreviewModel();
        private final JTable previewTable = new JTable(previewModel);
        private final JTable columnsTable = new JTable(columnModel);
        private final AtomicBoolean cancelRequested = new AtomicBoolean();
        private boolean updating;
        private boolean importing;
        private boolean analyzing;
        private long analysisRequestId;
        private java.util.concurrent.atomic.AtomicBoolean analysisCancelled = new java.util.concurrent.atomic.AtomicBoolean();
        private java.util.concurrent.atomic.AtomicBoolean analysisCancelledRef;

        Wizard(Component parent, AppContext context, Path file, ImportFormat requestedFormat) {
            this.parent = parent;
            this.context = context;
            this.file = file;
            this.requestedFormat = requestedFormat;
            Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
            this.dialog = new JDialog(owner, "Import " + requestedFormat.displayName(),
                    JDialog.ModalityType.APPLICATION_MODAL);
            this.dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
        }

        void show() {
            // Initial sheet listing/analysis runs off the EDT with a cancellable modal
            // progress dialog; large JSON/XLSX files never freeze the event thread.
            JDialog loading = new JDialog(parent == null ? null : SwingUtilities.getWindowAncestor(parent),
                    "Analyzing " + file.getFileName(), JDialog.ModalityType.APPLICATION_MODAL);
            loading.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
            JProgressBar bar = new JProgressBar();
            bar.setIndeterminate(true);
            bar.setStringPainted(true);
            bar.setString("Analyzing file…");
            JButton cancel = new JButton("Cancel");
            java.util.concurrent.atomic.AtomicBoolean loadCancelled = new java.util.concurrent.atomic.AtomicBoolean();
            cancel.addActionListener(e -> {
                loadCancelled.set(true);
                cancel.setEnabled(false);
                bar.setString("Cancelling…");
            });
            JPanel panel = new JPanel(new BorderLayout(8, 8));
            panel.setBorder(BorderFactory.createEmptyBorder(12, 12, 8, 12));
            panel.add(bar, BorderLayout.CENTER);
            JPanel b = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
            b.add(cancel);
            panel.add(b, BorderLayout.SOUTH);
            loading.add(panel);
            loading.pack();
            loading.setLocationRelativeTo(parent);
            boolean[] finished = {false};
            Thread worker = new Thread(() -> {
                TabularAnalysis loaded = null;
                List<String> sheets = List.of();
                Throwable error = null;
                try {
                    if (requestedFormat == ImportFormat.XLSX) {
                        sheets = XlsxTableReader.listSheets(file);
                        if (sheets.isEmpty()) {
                            throw new IOException("Workbook has no sheets");
                        }
                        loaded = XlsxTableReader.analyze(file, ImportFormat.XLSX, 0, null, loadCancelled::get);
                    } else {
                        loaded = net.weichware.jtable.io.JsonTableReader.analyze(file, requestedFormat,
                                loadCancelled::get);
                    }
                } catch (CsvImportCancelledException e) {
                    // cancelled by user
                } catch (IOException | RuntimeException e) {
                    if (!loadCancelled.get()) {
                        error = e;
                    }
                }
                final TabularAnalysis result = loaded;
                final List<String> sheetNames = sheets;
                final Throwable failure = error;
                SwingUtilities.invokeLater(() -> {
                    finished[0] = true;
                    loading.dispose();
                    if (loadCancelled.get() && result == null) {
                        return;
                    }
                    if (failure != null) {
                        JOptionPane.showMessageDialog(parent, "Could not analyze file: " + failure.getMessage(),
                                "Import", JOptionPane.ERROR_MESSAGE);
                        return;
                    }
                    if (result == null) {
                        return;
                    }
                    analysis = result;
                    for (String sheet : sheetNames) {
                        sheetCombo.addItem(sheet);
                    }
                    buildUi();
                    loadAnalysis();
                    dialog.setSize(980, 680);
                    dialog.setLocationRelativeTo(parent);
                    dialog.setVisible(true);
                });
            }, "jt-import-analyze");
            worker.setDaemon(true);
            worker.start();
            if (!finished[0]) {
                loading.setVisible(true);
            }
        }

        private void buildUi() {
            dialog.setLayout(new BorderLayout());
            JPanel options = new JPanel(new java.awt.GridBagLayout());
            options.setBorder(BorderFactory.createEmptyBorder(8, 8, 4, 8));
            java.awt.GridBagConstraints gc = new java.awt.GridBagConstraints();
            gc.insets = new java.awt.Insets(2, 4, 2, 4);
            gc.anchor = java.awt.GridBagConstraints.WEST;
            gc.gridy = 0;
            gc.gridx = 0;
            options.add(new JLabel("File: " + file.getFileName() + " (" + requestedFormat.displayName() + ")"), gc);
            gc.gridx = 1;
            gc.gridwidth = 3;
            options.add(hintLabel, gc);
            gc.gridwidth = 1;
            gc.gridy++;
            gc.gridx = 0;
            if (requestedFormat == ImportFormat.XLSX) {
                options.add(new JLabel("Sheet:"), gc);
                gc.gridx = 1;
                options.add(sheetCombo, gc);
                gc.gridx = 2;
                options.add(headerCheck, gc);
                sheetCombo.addActionListener(e -> {
                    if (!updating) {
                        reanalyze(null);
                    }
                });
                headerCheck.addActionListener(e -> {
                    if (!updating) {
                        reanalyze(headerCheck.isSelected());
                    }
                });
            } else {
                options.add(new JLabel("JSON object keys become columns; nested values are stored as JSON text."), gc);
                gc.gridx = 3;
            }
            gc.gridx = 3;
            JPanel targetPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
            targetPanel.add(new JLabel("Target table:"));
            targetPanel.add(targetField);
            options.add(targetPanel, gc);

            previewTable.setDefaultEditor(Object.class, null);
            previewTable.setRowHeight(22);
            previewTable.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
            previewTable.getTableHeader().setReorderingAllowed(false);
            JScrollPane previewScroll = new JScrollPane(previewTable);
            previewScroll.setBorder(BorderFactory.createTitledBorder(
                    "Preview (first " + CsvAnalyzer.PREVIEW_ROWS + " data rows, read-only)"));

            columnsTable.setRowHeight(24);
            columnsTable.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
            columnsTable.getColumnModel().getColumn(0).setPreferredWidth(180);
            columnsTable.getColumnModel().getColumn(1).setPreferredWidth(180);
            columnsTable.getColumnModel().getColumn(2).setPreferredWidth(200);
            JScrollPane columnsScroll = new JScrollPane(columnsTable);
            columnsScroll.setBorder(BorderFactory.createTitledBorder(
                    "Column names / types / optional date-time pattern"));
            columnsScroll.setPreferredSize(new Dimension(900, 150));

            JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, previewScroll, columnsScroll);
            split.setResizeWeight(0.72);
            JPanel center = new JPanel(new BorderLayout());
            center.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 8));
            center.add(split, BorderLayout.CENTER);

            progressBar.setStringPainted(true);
            progressBar.setString("0 rows");
            JPanel south = new JPanel(new BorderLayout(8, 4));
            south.setBorder(BorderFactory.createEmptyBorder(6, 8, 8, 8));
            south.add(progressBar, BorderLayout.CENTER);
            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
            buttons.add(importButton);
            buttons.add(cancelButton);
            south.add(buttons, BorderLayout.EAST);

            dialog.add(options, BorderLayout.NORTH);
            dialog.add(center, BorderLayout.CENTER);
            dialog.add(south, BorderLayout.SOUTH);
            columnsTable.getModel().addTableModelListener(e -> previewModel.columnsChanged());
            importButton.addActionListener(e -> startImport());
            cancelButton.addActionListener(e -> {
                if (importing) {
                    cancelRequested.set(true);
                    hintLabel.setText("Cancelling import…");
                    cancelButton.setEnabled(false);
                } else {
                    analysisCancelled.set(true);
                    if (analysisCancelledRef != null) {
                        analysisCancelledRef.set(true);
                    }
                    dialog.dispose();
                }
            });
            dialog.addWindowListener(new java.awt.event.WindowAdapter() {
                @Override
                public void windowClosing(java.awt.event.WindowEvent e) {
                    if (importing) {
                        cancelRequested.set(true);
                        hintLabel.setText("Cancelling import…");
                    } else {
                        dialog.dispose();
                    }
                }
            });
            if (targetField.getText().isBlank()) {
                targetField.setText(CsvTableNames.sanitizeFileName(file));
            }
        }

        private void reanalyze(Boolean headerOverride) {
            if (requestedFormat != ImportFormat.XLSX) {
                loadAnalysis();
                return;
            }
            final int sheetIndex = Math.max(0, sheetCombo.getSelectedIndex());
            final long requestId = ++analysisRequestId;
            analysisCancelled.set(true);
            java.util.concurrent.atomic.AtomicBoolean cancelThis = new java.util.concurrent.atomic.AtomicBoolean();
            analysisCancelledRef = cancelThis;
            setAnalysisBusy(true);
            Thread worker = new Thread(() -> {
                TabularAnalysis updated = null;
                Throwable error = null;
                try {
                    updated = XlsxTableReader.analyze(file, ImportFormat.XLSX, sheetIndex, headerOverride,
                            cancelThis::get);
                } catch (CsvImportCancelledException e) {
                    // superseded/cancelled
                } catch (IOException | RuntimeException e) {
                    if (!cancelThis.get()) {
                        error = e;
                    }
                }
                final TabularAnalysis result = updated;
                final Throwable failure = error;
                SwingUtilities.invokeLater(() -> {
                    WaitCursor.pop();
                    if (requestId != analysisRequestId || !dialog.isDisplayable()) {
                        return;
                    }
                    setAnalysisBusy(false);
                    if (failure != null) {
                        hintLabel.setText("Could not re-analyze file: " + failure.getMessage());
                        return;
                    }
                    if (result != null) {
                        analysis = result;
                        loadAnalysis();
                    }
                });
            }, "jt-import-reanalyze");
            worker.setDaemon(true);
            WaitCursor.push();
            worker.start();
        }

        private void setAnalysisBusy(boolean busy) {
            this.analyzing = busy;
            sheetCombo.setEnabled(!busy && !importing);
            headerCheck.setEnabled(!busy && !importing && requestedFormat == ImportFormat.XLSX);
            columnsTable.setEnabled(!busy && !importing);
            importButton.setEnabled(!busy && !importing);
            if (busy) {
                hintLabel.setText("Analyzing file…");
            }
        }

        private void loadAnalysis() {
            updating = true;
            try {
                if (requestedFormat == ImportFormat.XLSX) {
                    headerCheck.setSelected(analysis.hasHeader());
                    headerCheck.setEnabled(true);
                } else {
                    headerCheck.setSelected(false);
                    headerCheck.setEnabled(false);
                }
            } finally {
                updating = false;
            }
            columnModel.setColumns(analysis.columns());
            previewModel.setData(analysis.previewRows(), columnModel.columns());
            previewTable.getTableHeader().revalidate();
            rebuildColumnEditors();
            hintLabel.setText(analysis.format().displayName() + " — " + analysis.columns().size()
                    + " column(s), " + analysis.previewRows().size() + " preview row(s)");
        }

        private void rebuildColumnEditors() {
            if (columnsTable.getColumnCount() < 2) {
                return;
            }
            Set<String> typeItems = new LinkedHashSet<>();
            for (String type : COMMON_TYPES) {
                typeItems.add(type);
            }
            for (CsvColumnConfig column : columnModel.columns()) {
                typeItems.add(column.type().sql());
            }
            JComboBox<String> combo = new JComboBox<>(typeItems.toArray(new String[0]));
            combo.setEditable(true);
            columnsTable.getColumnModel().getColumn(1).setCellEditor(new DefaultCellEditor(combo));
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
                config = new TabularImportConfig(file, analysis.format(),
                        requestedFormat == ImportFormat.XLSX ? Math.max(0, sheetCombo.getSelectedIndex()) : -1,
                        requestedFormat == ImportFormat.XLSX && analysis.hasHeader(),
                        columnModel.columns(), targetField.getText().trim());
                TabularImportService.validateConfig(context.workspace(), config);
            } catch (RuntimeException e) {
                JOptionPane.showMessageDialog(dialog, e.getMessage(), "Invalid import configuration",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }
            importing = true;
            cancelRequested.set(false);
            setControlsEnabled(false);
            cancelButton.setEnabled(true);
            cancelButton.setText("Cancel Import");
            progressBar.setIndeterminate(true);
            progressBar.setString("Importing…");
            hintLabel.setText("Importing on a background thread…");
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
                hintLabel.setText("Import failed; no table was created");
                JOptionPane.showMessageDialog(dialog, error,
                        error.toLowerCase(java.util.Locale.ROOT).contains("cancel") ? "Import cancelled"
                                : "Import failed",
                        error.toLowerCase(java.util.Locale.ROOT).contains("cancel")
                                ? JOptionPane.INFORMATION_MESSAGE : JOptionPane.ERROR_MESSAGE);
            });
        }

        private void setControlsEnabled(boolean enabled) {
            sheetCombo.setEnabled(enabled && requestedFormat == ImportFormat.XLSX);
            headerCheck.setEnabled(enabled && requestedFormat == ImportFormat.XLSX);
            targetField.setEnabled(enabled);
            columnsTable.setEnabled(enabled);
            importButton.setEnabled(enabled);
        }

        private final class ColumnModel extends AbstractTableModel {
            private static final String[] NAMES = {"Name", "Type", "Format pattern (DATE/TIME/TIMESTAMP)"};
            private final List<CsvColumnConfig> columns = new ArrayList<>();
            private final java.util.Map<Integer, String> invalidTypes = new java.util.LinkedHashMap<>();

            void setColumns(List<CsvColumnConfig> newColumns) {
                columns.clear();
                columns.addAll(newColumns);
                invalidTypes.clear();
                fireTableDataChanged();
            }

            List<CsvColumnConfig> columns() {
                return List.copyOf(columns);
            }

            List<String> validationErrors() {
                List<String> errors = new ArrayList<>();
                for (java.util.Map.Entry<Integer, String> entry : invalidTypes.entrySet()) {
                    int row = entry.getKey();
                    String name = row < columns.size() ? columns.get(row).name() : "column " + (row + 1);
                    errors.add("Column \"" + name + "\": invalid type \"" + entry.getValue() + "\"");
                }
                return errors;
            }

            @Override
            public int getRowCount() {
                return columns.size();
            }

            @Override
            public int getColumnCount() {
                return NAMES.length;
            }

            @Override
            public String getColumnName(int column) {
                return NAMES[column];
            }

            @Override
            public boolean isCellEditable(int rowIndex, int columnIndex) {
                return true;
            }

            @Override
            public Object getValueAt(int rowIndex, int columnIndex) {
                CsvColumnConfig column = columns.get(rowIndex);
                return switch (columnIndex) {
                    case 0 -> column.name();
                    case 1 -> invalidTypes.containsKey(rowIndex) ? invalidTypes.get(rowIndex) : column.type().sql();
                    default -> column.formatPattern();
                };
            }

            @Override
            public void setValueAt(Object aValue, int rowIndex, int columnIndex) {
                CsvColumnConfig column = columns.get(rowIndex);
                String value = aValue == null ? "" : aValue.toString();
                switch (columnIndex) {
                    case 0 -> {
                        columns.set(rowIndex, column.withName(value.trim()));
                        fireTableRowsUpdated(rowIndex, rowIndex);
                        previewModel.columnsChanged();
                    }
                    case 1 -> {
                        try {
                            CsvTypeSpec parsed = CsvTypeSpec.parse(value);
                            columns.set(rowIndex, column.withType(parsed));
                            invalidTypes.remove(rowIndex);
                            hintLabel.setText(" ");
                            fireTableRowsUpdated(rowIndex, rowIndex);
                            previewModel.fireTableDataChanged();
                        } catch (IllegalArgumentException e) {
                            invalidTypes.put(rowIndex, value);
                            hintLabel.setText("Invalid type for column \"" + column.name() + "\": " + e.getMessage());
                            fireTableRowsUpdated(rowIndex, rowIndex);
                        }
                    }
                    default -> {
                        columns.set(rowIndex, column.withFormatPattern(value));
                        fireTableRowsUpdated(rowIndex, rowIndex);
                        previewModel.fireTableDataChanged();
                    }
                }
            }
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
