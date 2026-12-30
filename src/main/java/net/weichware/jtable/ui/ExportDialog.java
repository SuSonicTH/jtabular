package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.grid.TableTab;
import net.weichware.jtable.io.ExportFormat;
import net.weichware.jtable.io.ExportRequest;
import net.weichware.jtable.io.ExportSource;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Window;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

/** Export dialog with format tabs, source/selection choices, file chooser and progress. */
public final class ExportDialog {

    private ExportDialog() {
    }

    public static void show(Component parent, AppContext context, TableTab tab) {
        if (tab == null || !tab.canExport()) {
            Dialogs.showMessage(parent, "Export", "There is no exportable table, view or result tab open.");
            return;
        }
        JDialog dialog = Dialogs.modal(parent, "Export");

        String currentLabel = tab.isResultTab() ? "Current result (header filters/sorts applied)"
                : (tab.currentView() != null ? "Current view (header filters/sorts applied)"
                : "Current table (header filters/sorts applied)");
        String rawLabel = tab.isResultTab() ? "Original result order (no header filters/sorts)"
                : (tab.currentView() != null ? "View definition (no header filters/sorts)"
                : "Raw table data (no header filters/sorts)");
        JComboBox<String> sourceCombo = new JComboBox<>(new String[]{currentLabel, rawLabel});
        sourceCombo.setSelectedIndex(tab.hasActiveFiltersOrSort() ? 0 : 1);
        JCheckBox selectedOnlyCheck = new JCheckBox("Selected rows only");
        selectedOnlyCheck.setEnabled(tab.hasSelectedRows());
        selectedOnlyCheck.setToolTipText(tab.hasSelectedRows()
                ? "Export only the rows currently selected in the grid"
                : "Select one or more rows in the grid to enable this option");

        JTextField fileField = new JTextField(32);
        JButton browseButton = new JButton("Browse…");
        JPanel filePanel = new JPanel(new BorderLayout(4, 0));
        filePanel.add(fileField, BorderLayout.CENTER);
        filePanel.add(browseButton, BorderLayout.EAST);

        ExportOptionsTabs formatTabs = new ExportOptionsTabs("Include header row", false, "Export", context);

        FormLayout commonPanel = new FormLayout();
        commonPanel.setBorder(UiSizing.emptyBorder(8, 8, 2, 8));
        commonPanel.addRow("source", "Source:", sourceCombo, null);
        commonPanel.addRow("rows", "Rows:", selectedOnlyCheck, null);
        commonPanel.addRow("outputFile", "Output file:", filePanel, null);

        JPanel content = new JPanel(new BorderLayout(0, 8));
        content.setBorder(UiSizing.emptyBorder(10, 10, 6, 10));
        content.add(commonPanel, BorderLayout.NORTH);
        content.add(formatTabs, BorderLayout.CENTER);

        JButton copyButton = new JButton("Export to clipboard");
        JButton exportButton = new JButton("Export");
        JButton cancelButton = new JButton("Cancel");
        JPanel buttons = DialogButtons.panel(
                DialogButtons.primary(exportButton),
                DialogButtons.secondary(copyButton),
                DialogButtons.cancel(cancelButton));
        JPanel south = new JPanel(new BorderLayout());
        south.setBorder(UiSizing.emptyBorder(4, 10, 8, 10));
        south.add(buttons, BorderLayout.EAST);

        dialog.getContentPane().setLayout(new BorderLayout());
        dialog.getContentPane().add(content, BorderLayout.CENTER);
        dialog.getContentPane().add(south, BorderLayout.SOUTH);

        Form form = new Form(tab, sourceCombo, selectedOnlyCheck, formatTabs);
        String savedFormat = context.uiState("ui.export.format", "");
        try {
            formatTabs.selectFormat(ExportFormat.valueOf(savedFormat));
        } catch (RuntimeException ignored) {
            // use default format tab
        }
        String baseName = tab.isResultTab() ? "result"
                : (tab.currentView() != null ? tab.currentView().name() : tab.ref().name());
        String defaultDir = context.uiState("ui.export.dir", "");
        String initialDefaultPath = exportDefaultPath(defaultDir, baseName, formatTabs.selectedFormat());
        fileField.setText(initialDefaultPath);
        String[] lastDefaultPath = {initialDefaultPath};
        Runnable updateDefaultExtension = () -> {
            String current = fileField.getText() == null ? "" : fileField.getText().trim();
            if (current.isEmpty() || current.equals(lastDefaultPath[0])) {
                String next = exportDefaultPath(context.uiState("ui.export.dir", ""), baseName,
                        formatTabs.selectedFormat());
                fileField.setText(next);
                lastDefaultPath[0] = next;
            }
        };

        Runnable updateClipboardVisibility = () -> {
            boolean visible = clipboardAvailable(form.format());
            if (copyButton.isVisible() != visible) {
                copyButton.setVisible(visible);
                buttons.revalidate();
                buttons.repaint();
            }
            updateDefaultExtension.run();
        };
        formatTabs.addChangeListener(e -> updateClipboardVisibility.run());
        updateClipboardVisibility.run();

        browseButton.addActionListener(e -> {
            ExportFormat format = form.format();
            JFileChooser chooser = new JFileChooser();
            chooser.setDialogTitle("Export to File");
            chooser.setFileFilter(new FileNameExtensionFilter(format.displayName() + " (*" + format.extension() + ")",
                    format.extension().substring(1)));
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
        cancelButton.addActionListener(e -> dialog.dispose());

        copyButton.addActionListener(e -> {
            if (!clipboardAvailable(form.format())) {
                return;
            }
            ExportRequest request = form.buildRequest(null, dialog, "Export to clipboard");
            if (request == null) {
                return;
            }
            AtomicBoolean cancelled = new AtomicBoolean();
            JDialog progressDialog = Dialogs.modal(dialog, "Export to Clipboard");
            progressDialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
            JProgressBar progressBar = new JProgressBar();
            progressBar.setIndeterminate(true);
            progressBar.setStringPainted(true);
            progressBar.setString("Preparing clipboard export…");
            JButton cancelExport = new JButton("Cancel");
            cancelExport.addActionListener(a -> {
                cancelled.set(true);
                cancelExport.setEnabled(false);
                progressBar.setString("Cancelling…");
            });
            configureProgressDialog(progressDialog, progressBar, cancelExport);
            boolean[] finished = {false};
            context.exportTextAsync(request, cancelled::get, rows -> {
                progressBar.setIndeterminate(false);
                progressBar.setMaximum(1000);
                progressBar.setString(rows + " row(s) prepared");
            }, result -> {
                finished[0] = true;
                progressDialog.dispose();
                try {
                    java.awt.Toolkit.getDefaultToolkit().getSystemClipboard()
                            .setContents(new java.awt.datatransfer.StringSelection(result.text()), null);
                    context.status("Copied " + result.rowCount() + " row(s) to clipboard");
                    dialog.dispose();
                } catch (RuntimeException ex) {
                    Dialogs.showError(dialog, "Export to Clipboard",
                            "Could not copy to clipboard: " + ex.getMessage());
                }
            }, error -> {
                finished[0] = true;
                progressDialog.dispose();
                if (!error.toLowerCase(java.util.Locale.ROOT).contains("cancel")) {
                    Dialogs.showError(dialog, "Export to Clipboard Failed", error);
                }
            });
            if (!finished[0]) {
                progressDialog.setVisible(true);
            }
        });

        exportButton.addActionListener(e -> {
            ExportFormat format = form.format();
            String pathText = fileField.getText() == null ? "" : fileField.getText().trim();
            if (pathText.isEmpty()) {
                commonPanel.setFieldError("outputFile", "Choose an output file.");
                commonPanel.focusFirstInvalid();
                return;
            }
            commonPanel.clearErrors();
            Path file = format.ensureExtension(Path.of(pathText));
            if (Files.exists(file)) {
                if (!Dialogs.confirmDestructive(dialog, "Replace File",
                        "Replace existing file?\n" + file, "Replace")) {
                    return;
                }
            }
            context.saveUiState("ui.export.format", format.name());
            if (file.toAbsolutePath().getParent() != null) {
                context.saveUiState("ui.export.dir", file.toAbsolutePath().getParent().toString());
            }
            ExportRequest request = form.buildRequest(file, dialog, "Export");
            if (request == null) {
                return;
            }
            AtomicBoolean cancelled = new AtomicBoolean();
            JDialog progressDialog = Dialogs.modal(dialog, "Export");
            progressDialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
            JProgressBar progressBar = new JProgressBar();
            progressBar.setIndeterminate(true);
            progressBar.setStringPainted(true);
            progressBar.setString("Exporting…");
            JButton cancelExport = new JButton("Cancel");
            cancelExport.addActionListener(a -> {
                cancelled.set(true);
                cancelExport.setEnabled(false);
                progressBar.setString("Cancelling…");
            });
            configureProgressDialog(progressDialog, progressBar, cancelExport);
            boolean[] finished = {false};
            context.exportAsync(request, cancelled::get, rows -> {
                progressBar.setIndeterminate(false);
                progressBar.setMaximum(1000);
                progressBar.setString(rows + " row(s) exported");
            }, result -> {
                finished[0] = true;
                progressDialog.dispose();
                if (result.hasWarnings()) {
                    Dialogs.showValidation(dialog, "Export Completed with Truncation Warnings",
                            result.warningSummary());
                }
                dialog.dispose();
            }, error -> {
                finished[0] = true;
                progressDialog.dispose();
                if (!error.toLowerCase(java.util.Locale.ROOT).contains("cancel")) {
                    Dialogs.showError(dialog, "Export Failed", error);
                }
            });
            if (!finished[0]) {
                progressDialog.setVisible(true);
            }
        });

        DialogButtons.setDefaultButton(dialog.getRootPane(), exportButton);
        Dialogs.installKeyboard(dialog.getRootPane(), exportButton, dialog::dispose);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(600, 420),
                UiSizing.logicalDimension(800, 540));
        Dialogs.firstFocus(dialog, fileField);
        dialog.setLocationRelativeTo(parent);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
    }

    private static String exportDefaultPath(String directory, String baseName, ExportFormat format) {
        String safeBase = baseName == null || baseName.isBlank() ? "export" : baseName.trim();
        String fileName = safeBase + format.extension();
        if (directory == null || directory.isBlank()) {
            return fileName;
        }
        return Path.of(directory, fileName).toString();
    }

    private static void configureProgressDialog(JDialog progressDialog, JProgressBar progressBar,
                                                JButton cancelExport) {
        JPanel progressPanel = new JPanel(new BorderLayout(UiSizing.px(8), UiSizing.px(8)));
        progressPanel.setBorder(UiSizing.emptyBorder(12, 12, 8, 12));
        progressPanel.add(progressBar, BorderLayout.CENTER);
        progressPanel.add(DialogButtons.panel(DialogButtons.cancel(cancelExport)), BorderLayout.SOUTH);
        progressDialog.setContentPane(progressPanel);
        UiSizing.fitWindow(progressDialog, UiSizing.logicalDimension(320, 120),
                UiSizing.logicalDimension(440, 160));
        Dialogs.installKeyboard(progressDialog.getRootPane(), cancelExport, () -> {
        }, Dialogs.KeyboardOptions.forBusy());
        progressDialog.setLocationRelativeTo(progressDialog.getOwner());
    }

    static boolean clipboardAvailable(ExportFormat format) {
        return format != ExportFormat.XLSX && format != ExportFormat.FIXED_WIDTH;
    }

    private static void addRow(JPanel panel, GridBagConstraints gc, int row, String label,
                               Component field, int width) {
        gc.gridy = row;
        gc.gridx = 0;
        gc.gridwidth = 1;
        panel.add(new JLabel(label), gc);
        gc.gridx = 1;
        gc.gridwidth = width;
        panel.add(field, gc);
        gc.gridwidth = 1;
    }

    private static final class Form {
        private final TableTab tab;
        private final JComboBox<String> sourceCombo;
        private final JCheckBox selectedOnlyCheck;
        private final ExportOptionsTabs formatTabs;

        Form(TableTab tab, JComboBox<String> sourceCombo, JCheckBox selectedOnlyCheck,
             ExportOptionsTabs formatTabs) {
            this.tab = tab;
            this.sourceCombo = sourceCombo;
            this.selectedOnlyCheck = selectedOnlyCheck;
            this.formatTabs = formatTabs;
        }

        ExportFormat format() {
            return formatTabs.selectedFormat();
        }

        ExportRequest buildRequest(Path file, Component parent, String warningTitle) {
            boolean selectedOnly = selectedOnlyCheck.isSelected();
            if (selectedOnly && !tab.hasSelectedRows()) {
                Dialogs.showMessage(parent, warningTitle, "No rows are selected in the grid.");
                return null;
            }
            ExportSource source;
            try {
                boolean currentState = sourceCombo.getSelectedIndex() == 0;
                source = tab.exportSource(currentState);
                if (selectedOnly) {
                    int[] rows = tab.selectedDisplayRows();
                    source = currentState ? ExportSource.selected(source, rows)
                            : ExportSource.selected(tab.exportSource(true), source, rows);
                }
            } catch (RuntimeException ex) {
                Dialogs.showMessage(parent, "Cannot Export", ex.getMessage());
                return null;
            }
            try {
                return formatTabs.buildRequest(file, source, tab.displayLayout(), tab.formats());
            } catch (IllegalArgumentException ex) {
                Dialogs.showMessage(parent, "Cannot Export", ex.getMessage());
                return null;
            }
        }
    }
}
