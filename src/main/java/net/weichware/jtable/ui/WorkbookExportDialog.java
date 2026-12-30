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
        JDialog dialog = Dialogs.modal(parent, "Export Workbook (XLSX)");
        AtomicBoolean closed = new AtomicBoolean();
        dialog.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent e) {
                closed.set(true);
            }
        });

        EntryTableModel model = new EntryTableModel();
        JTable table = new JTable(model);
        TableSupport.configure(table, true);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(0), 65);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(1), 250);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(2), 170);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(3), 200);
        table.getColumnModel().getColumn(0).setMaxWidth(UiSizing.px(80));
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
        String savedExportDir = context.uiState("ui.export.dir", "");
        String workspaceBase = context.workspace().displayName();
        if (workspaceBase == null || workspaceBase.isBlank()) {
            workspaceBase = "workbook";
        }
        workspaceBase = workspaceBase.replaceAll("[^A-Za-z0-9._-]+", "_");
        if (!workspaceBase.toLowerCase(Locale.ROOT).endsWith(".xlsx")) {
            workspaceBase = workspaceBase + ".xlsx";
        }
        String defaultWorkbookPath = savedExportDir.isBlank()
                ? workspaceBase : Path.of(savedExportDir, workspaceBase).toString();
        fileField.setText(defaultWorkbookPath);
        JButton browseButton = new JButton("Browse…");
        JPanel filePanel = new JPanel(new BorderLayout(4, 0));
        filePanel.add(fileField, BorderLayout.CENTER);
        filePanel.add(browseButton, BorderLayout.EAST);

        JLabel hintLabel = new JLabel("Loading tables, views and pivots…");
        JButton exportButton = new JButton("Export");
        JButton cancelButton = new JButton("Cancel");
        exportButton.setEnabled(false);

        FormLayout form = new FormLayout();
        form.setBorder(UiSizing.emptyBorder(8, 8, 2, 8));
        form.addRow("outputFile", "Output file:", filePanel, null);
        form.addFullRow(options);
        form.addFullRow(hintLabel);

        JPanel center = new JPanel(new BorderLayout(0, 6));
        center.setBorder(UiSizing.emptyBorder(8, 8, 4, 8));
        center.add(listButtons, BorderLayout.NORTH);
        center.add(tableScroll, BorderLayout.CENTER);

        JPanel south = new JPanel(new BorderLayout());
        JPanel buttons = DialogButtons.panel(
                DialogButtons.primary(exportButton), DialogButtons.cancel(cancelButton));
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
            String lastDir = context.uiState("ui.export.dir", "");
            if (!lastDir.isBlank()) {
                chooser.setCurrentDirectory(new File(lastDir));
            }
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
            form.clearErrors();
            String selectionError = WorkbookExportCatalog.validateSelection(selected, names);
            if (selectionError != null) {
                hintLabel.setForeground(ThemeColors.errorForeground());
                hintLabel.setText(selectionError);
                Dialogs.focusComponent(table);
                return;
            }
            String pathText = fileField.getText() == null ? "" : fileField.getText().trim();
            if (pathText.isEmpty()) {
                form.setFieldError("outputFile", "Choose an output file.");
                form.focusFirstInvalid();
                return;
            }
            Path file = ExportFormat.XLSX.ensureExtension(Path.of(pathText));
            fileField.setText(file.toString());
            if (Files.exists(file)) {
                if (!Dialogs.confirmDestructive(dialog, "Replace File",
                        "Replace existing file?\n" + file, "Replace")) {
                    return;
                }
            }
            context.saveUiState("ui.export.dir", file.toAbsolutePath().getParent() == null ? ""
                    : file.toAbsolutePath().getParent().toString());
            context.saveUiState("ui.export.format", ExportFormat.XLSX.name());
            List<WorkbookExportSelection> selections = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                if (!selected[i]) {
                    continue;
                }
                selections.add(new WorkbookExportSelection(names.get(i).trim(), rows.get(i).entry));
            }
            final Path target = file;
            AtomicBoolean cancelled = new AtomicBoolean();
            JDialog progressDialog = Dialogs.modal(dialog, "Export Workbook");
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
            JPanel progressPanel = new JPanel(new BorderLayout(UiSizing.px(8), UiSizing.px(8)));
            progressPanel.setBorder(UiSizing.emptyBorder(12, 12, 8, 12));
            progressPanel.add(progressBar, BorderLayout.CENTER);
            progressPanel.add(DialogButtons.panel(DialogButtons.cancel(cancelExport)), BorderLayout.SOUTH);
            progressDialog.setContentPane(progressPanel);
            UiSizing.fitWindow(progressDialog, UiSizing.logicalDimension(320, 120),
                    UiSizing.logicalDimension(440, 160));
            Dialogs.installKeyboard(progressDialog.getRootPane(), cancelExport, () -> {
            }, Dialogs.KeyboardOptions.forBusy());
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
                        Dialogs.showMessage(dialog, "Export Workbook", summary.toString());
                        closed.set(true);
                        dialog.dispose();
                    }, error -> {
                        finished[0] = true;
                        progressDialog.dispose();
                        boolean cancel = error.toLowerCase(Locale.ROOT).contains("cancel");
                        hintLabel.setForeground(cancel ? ThemeColors.mutedForeground() : ThemeColors.errorForeground());
                        hintLabel.setText(cancel ? "Export cancelled" : "Export failed: " + error);
                        if (!cancel) {
                            Dialogs.showError(dialog, "Export Failed", error);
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

        DialogButtons.setDefaultButton(dialog.getRootPane(), exportButton);
        Dialogs.installKeyboard(dialog.getRootPane(), exportButton, () -> {
            closed.set(true);
            dialog.dispose();
        });
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(640, 420),
                UiSizing.logicalDimension(840, 560));
        Dialogs.firstFocus(dialog, fileField);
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
                    Dialogs.showError(dialog, "Export Workbook",
                            "Could not list workbook export sources: " + failure.getMessage());
                    closed.set(true);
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
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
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
