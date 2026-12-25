package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.app.WorkbookExportCatalog;
import net.weichware.jtable.app.WorkbookExportEntry;
import net.weichware.jtable.app.WorkbookExportSelection;
import net.weichware.jtable.io.ExportFormat;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Window;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Multi-sheet XLSX workbook export dialog: candidates are loaded in the background
 * (open-tab state was captured on the EDT), sheet names are editable, selection can be
 * reordered, and progress/cancel is shown in a modal progress dialog.
 */
public final class WorkbookExportDialog {

    private WorkbookExportDialog() {
    }

    public static void show(Component parent, AppContext context, List<WorkbookExportEntry> openEntries) {
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = new JDialog(owner, "Export Workbook (XLSX)", JDialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        AtomicBoolean closed = new AtomicBoolean();
        dialog.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent e) {
                closed.set(true);
            }
        });

        EntryTableModel model = new EntryTableModel();
        JTable table = new JTable(model);
        table.setSelectionMode(javax.swing.ListSelectionModel.SINGLE_SELECTION);
        table.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
        table.getColumnModel().getColumn(0).setMaxWidth(65);
        table.getColumnModel().getColumn(1).setPreferredWidth(250);
        table.getColumnModel().getColumn(2).setPreferredWidth(170);
        table.getColumnModel().getColumn(3).setPreferredWidth(200);
        JScrollPane tableScroll = new JScrollPane(table);
        tableScroll.setBorder(BorderFactory.createTitledBorder("Sheets to export"));

        JButton includeAll = new JButton("Include All");
        JButton clearAll = new JButton("Clear");
        JButton upButton = new JButton("Move Up");
        JButton downButton = new JButton("Move Down");
        JPanel listButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        listButtons.add(includeAll);
        listButtons.add(clearAll);
        listButtons.add(upButton);
        listButtons.add(downButton);

        JCheckBox headerCheck = new JCheckBox("Include header row", true);
        JCheckBox formattedCheck = new JCheckBox("Formatted values (display formats)", false);
        JPanel options = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        options.add(headerCheck);
        options.add(formattedCheck);

        JTextField fileField = new JTextField(32);
        JButton browseButton = new JButton("Browse…");
        JPanel filePanel = new JPanel(new BorderLayout(4, 0));
        filePanel.add(fileField, BorderLayout.CENTER);
        filePanel.add(browseButton, BorderLayout.EAST);

        JLabel hintLabel = new JLabel("Loading tables, views and pivots…");
        JButton exportButton = new JButton("Export");
        JButton cancelButton = new JButton("Cancel");
        exportButton.setEnabled(false);

        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints gc = new GridBagConstraints();
        UiSizing.setInsets(gc, 3, 4, 3, 4);
        gc.anchor = GridBagConstraints.WEST;
        gc.fill = GridBagConstraints.HORIZONTAL;
        gc.gridx = 0;
        gc.gridy = 0;
        form.add(new JLabel("Output file:"), gc);
        gc.gridx = 1;
        gc.weightx = 1;
        form.add(filePanel, gc);
        gc.gridx = 0;
        gc.gridy = 1;
        gc.gridwidth = 2;
        form.add(options, gc);
        gc.gridy = 2;
        form.add(hintLabel, gc);
        gc.gridwidth = 1;
        gc.weightx = 0;

        JPanel center = new JPanel(new BorderLayout(0, 6));
        center.setBorder(UiSizing.emptyBorder(8, 8, 4, 8));
        center.add(tableScroll, BorderLayout.CENTER);
        center.add(listButtons, BorderLayout.WEST);

        JPanel south = new JPanel(new BorderLayout());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.add(exportButton);
        buttons.add(cancelButton);
        south.add(buttons, BorderLayout.EAST);

        JPanel content = new JPanel(new BorderLayout(0, 6));
        content.add(form, BorderLayout.NORTH);
        content.add(center, BorderLayout.CENTER);
        content.add(south, BorderLayout.SOUTH);
        dialog.setContentPane(content);

        Runnable updateMoveButtons = () -> {
            int row = table.getSelectedRow();
            upButton.setEnabled(row > 0);
            downButton.setEnabled(row >= 0 && row < model.getRowCount() - 1);
        };
        table.getSelectionModel().addListSelectionListener(e -> updateMoveButtons.run());
        updateMoveButtons.run();

        includeAll.addActionListener(e -> {
            model.setAllSelected(true);
            updateMoveButtons.run();
        });
        clearAll.addActionListener(e -> {
            model.setAllSelected(false);
            updateMoveButtons.run();
        });
        upButton.addActionListener(e -> {
            if (table.isEditing()) {
                table.getCellEditor().stopCellEditing();
            }
            moveRow(model, table, -1);
        });
        downButton.addActionListener(e -> {
            if (table.isEditing()) {
                table.getCellEditor().stopCellEditing();
            }
            moveRow(model, table, 1);
        });
        browseButton.addActionListener(e -> {
            JFileChooser chooser = new JFileChooser();
            chooser.setDialogTitle("Export Workbook");
            chooser.setFileFilter(new FileNameExtensionFilter("Excel workbook (*.xlsx)", "xlsx"));
            chooser.setAcceptAllFileFilterUsed(true);
            if (!fileField.getText().isBlank()) {
                File current = new File(fileField.getText().trim());
                if (current.getParentFile() != null) {
                    chooser.setCurrentDirectory(current.getParentFile());
                }
                chooser.setSelectedFile(current);
            }
            if (chooser.showSaveDialog(dialog) == JFileChooser.APPROVE_OPTION) {
                fileField.setText(chooser.getSelectedFile().getPath());
            }
        });
        cancelButton.addActionListener(e -> {
            closed.set(true);
            dialog.dispose();
        });

        exportButton.addActionListener(e -> {
            if (table.isEditing()) {
                table.getCellEditor().stopCellEditing();
            }
            List<RowState> rows = model.rows;
            boolean[] selected = new boolean[rows.size()];
            List<String> names = new ArrayList<>(rows.size());
            for (int i = 0; i < rows.size(); i++) {
                RowState row = rows.get(i);
                selected[i] = row.selected;
                names.add(row.sheetName);
            }
            String selectionError = WorkbookExportCatalog.validateSelection(selected, names);
            if (selectionError != null) {
                JOptionPane.showMessageDialog(dialog, selectionError, "Export Workbook",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }
            String pathText = fileField.getText() == null ? "" : fileField.getText().trim();
            if (pathText.isEmpty()) {
                JOptionPane.showMessageDialog(dialog, "Choose an output file.", "Export Workbook",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }
            Path file = Path.of(pathText);
            if (!file.getFileName().toString().toLowerCase(Locale.ROOT)
                    .endsWith(ExportFormat.XLSX.extension())) {
                file = Path.of(file + ExportFormat.XLSX.extension());
            }
            if (Files.exists(file)) {
                int confirm = JOptionPane.showConfirmDialog(dialog,
                        "Replace existing file?\n" + file, "Confirm export overwrite",
                        JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
                if (confirm != JOptionPane.YES_OPTION) {
                    return;
                }
            }
            List<WorkbookExportSelection> selections = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                if (!selected[i]) {
                    continue;
                }
                selections.add(new WorkbookExportSelection(names.get(i).trim(), rows.get(i).entry));
            }
            final Path target = file;
            AtomicBoolean cancelled = new AtomicBoolean();
            JDialog progressDialog = new JDialog(dialog, "Export Workbook",
                    JDialog.ModalityType.APPLICATION_MODAL);
            progressDialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
            JProgressBar progressBar = new JProgressBar();
            progressBar.setIndeterminate(true);
            progressBar.setStringPainted(true);
            progressBar.setString("Preparing export…");
            JButton cancelExport = new JButton("Cancel");
            cancelExport.addActionListener(a -> {
                cancelled.set(true);
                cancelExport.setEnabled(false);
                progressBar.setString("Cancelling…");
            });
            JPanel progressPanel = new JPanel(new BorderLayout(8, 8));
            progressPanel.setBorder(UiSizing.emptyBorder(12, 12, 8, 12));
            progressPanel.add(progressBar, BorderLayout.CENTER);
            JPanel progressButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
            progressButtons.add(cancelExport);
            progressPanel.add(progressButtons, BorderLayout.SOUTH);
            progressDialog.getContentPane().add(progressPanel);
            progressDialog.pack();
            progressDialog.setLocationRelativeTo(dialog);
            boolean[] finished = {false};
            context.exportWorkbookAsync(target, selections, headerCheck.isSelected(),
                    formattedCheck.isSelected(), cancelled::get,
                    (sheetIndex, sheetCount, sheetName, sheetRows, totalRows) -> {
                        progressBar.setIndeterminate(false);
                        progressBar.setMaximum(1000);
                        progressBar.setString("Sheet " + (sheetIndex + 1) + "/" + sheetCount + ": "
                                + sheetName + " — " + totalRows + " row(s)");
                    }, result -> {
                        finished[0] = true;
                        progressDialog.dispose();
                        StringBuilder summary = new StringBuilder();
                        summary.append("Exported ").append(result.sheetCount()).append(" sheet(s), ")
                                .append(result.rowCount()).append(" row(s) to:\n")
                                .append(result.file());
                        for (var sheet : result.sheets()) {
                            summary.append("\n  ").append(sheet.sheetName()).append(" — ")
                                    .append(sheet.rowCount()).append(" row(s)");
                        }
                        JOptionPane.showMessageDialog(dialog, summary.toString(), "Export Workbook",
                                JOptionPane.INFORMATION_MESSAGE);
                        closed.set(true);
                        dialog.dispose();
                    }, error -> {
                        finished[0] = true;
                        progressDialog.dispose();
                        boolean cancel = error.toLowerCase(Locale.ROOT).contains("cancel");
                        hintLabel.setText(cancel ? "Export cancelled" : "Export failed: " + error);
                        if (!cancel) {
                            JOptionPane.showMessageDialog(dialog, error, "Export failed",
                                    JOptionPane.ERROR_MESSAGE);
                        }
                    });
            if (!finished[0]) {
                progressDialog.setVisible(true);
            }
        });

        dialog.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosing(java.awt.event.WindowEvent e) {
                closed.set(true);
            }
        });

        UiSizing.setWindowSize(dialog, 820, 520);
        dialog.pack();
        dialog.setLocationRelativeTo(parent);

        Thread loader = new Thread(() -> {
            List<WorkbookExportEntry> loaded = null;
            Throwable error = null;
            try {
                loaded = WorkbookExportCatalog.build(context.workspace(), openEntries);
            } catch (Throwable t) {
                error = t;
            }
            final List<WorkbookExportEntry> entries = loaded;
            final Throwable failure = error;
            SwingUtilities.invokeLater(() -> {
                if (closed.get() || !dialog.isDisplayable()) {
                    return;
                }
                if (failure != null) {
                    JOptionPane.showMessageDialog(dialog,
                            "Could not list workbook export sources: " + failure.getMessage(),
                            "Export Workbook", JOptionPane.ERROR_MESSAGE);
                    dialog.dispose();
                    return;
                }
                model.setEntries(entries);
                hintLabel.setText(entries.isEmpty()
                        ? "No tables, views, results or pivots are available to export."
                        : entries.size() + " source(s) available; uncheck sheets you do not want to export.");
                exportButton.setEnabled(!entries.isEmpty());
                updateMoveButtons.run();
            });
        }, "jt-workbook-catalog");
        loader.setDaemon(true);
        loader.start();
        dialog.setVisible(true);
    }

    private static void moveRow(EntryTableModel model, JTable table, int delta) {
        int row = table.getSelectedRow();
        if (row < 0) {
            return;
        }
        int target = row + delta;
        if (target < 0 || target >= model.rows.size()) {
            return;
        }
        RowState moved = model.rows.remove(row);
        model.rows.add(target, moved);
        model.fireTableRowsDeleted(row, row);
        model.fireTableRowsInserted(target, target);
        table.setRowSelectionInterval(target, target);
    }

    private static final class RowState {
        final WorkbookExportEntry entry;
        boolean selected = true;
        String sheetName;

        RowState(WorkbookExportEntry entry) {
            this.entry = entry;
            this.sheetName = entry.suggestedSheetName();
        }
    }

    private static final class EntryTableModel extends AbstractTableModel {
        private static final String[] COLUMNS = {"Include", "Source", "Type / status", "Sheet name"};
        final List<RowState> rows = new ArrayList<>();

        void setEntries(List<WorkbookExportEntry> entries) {
            rows.clear();
            for (WorkbookExportEntry entry : entries) {
                rows.add(new RowState(entry));
            }
            fireTableDataChanged();
        }

        void setAllSelected(boolean selected) {
            for (RowState row : rows) {
                row.selected = selected;
            }
            if (!rows.isEmpty()) {
                fireTableRowsUpdated(0, rows.size() - 1);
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
            RowState row = rows.get(rowIndex);
            return switch (columnIndex) {
                case 0 -> row.selected;
                case 1 -> row.entry.sourceLabel();
                case 2 -> row.entry.status();
                case 3 -> row.sheetName;
                default -> "";
            };
        }

        @Override
        public void setValueAt(Object aValue, int rowIndex, int columnIndex) {
            if (rowIndex < 0 || rowIndex >= rows.size()) {
                return;
            }
            RowState row = rows.get(rowIndex);
            if (columnIndex == 0) {
                row.selected = Boolean.TRUE.equals(aValue);
            } else if (columnIndex == 3) {
                row.sheetName = aValue == null ? "" : aValue.toString();
            }
            fireTableCellUpdated(rowIndex, columnIndex);
        }
    }
}
