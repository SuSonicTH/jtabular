package net.weichware.jtable.pivot;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.config.ColumnDisplay;
import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.io.ExportFormat;
import net.weichware.jtable.io.ExportRequest;
import net.weichware.jtable.io.ExportSource;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.Workspace;

import net.weichware.jtable.ui.Dialogs;
import net.weichware.jtable.ui.DialogButtons;
import net.weichware.jtable.ui.ExportOptionsTabs;
import net.weichware.jtable.ui.FormLayout;
import net.weichware.jtable.ui.UiSizing;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.GridBagConstraints;
import java.awt.FlowLayout;
import java.awt.GridBagLayout;
import java.awt.Window;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Export the currently visible pivot layout (collapsed groups and totals included). */
public final class PivotExportDialog {

    private PivotExportDialog() {
    }

    public static void show(Component parent, AppContext context, PivotTab tab) {
        if (tab == null || tab.result() == null || tab.result().isEmpty()) {
            Dialogs.showMessage(parent, "Export", "There is no pivot result to export.");
            return;
        }
        JDialog dialog = Dialogs.modal(parent, "Export Pivot");

        JTextField fileField = new JTextField(32);
        JButton browseButton = new JButton("Browse…");
        ExportOptionsTabs formatTabs = new ExportOptionsTabs(
                "Include visible pivot header row(s)", true, "Pivot", context);
        JLabel hintLabel = new JLabel("<html>Exports visible rows and columns, including subtotals/grand totals and "
                + "expanded/collapsed state.</html>");
        String savedFormat = context == null ? "" : context.uiState("ui.export.format", "");
        try {
            if (!savedFormat.isBlank()) {
                formatTabs.selectFormat(ExportFormat.valueOf(savedFormat));
            }
        } catch (RuntimeException ignored) {
            // default tab
        }
        String defaultDir = context == null ? "" : context.uiState("ui.export.dir", "");
        String baseName = tab.pivotName() == null || tab.pivotName().isBlank() ? "pivot" : tab.pivotName();
        Path defaultPath = defaultDir.isBlank() ? Path.of(baseName + formatTabs.selectedFormat().extension())
                : Path.of(defaultDir, baseName + formatTabs.selectedFormat().extension());
        fileField.setText(defaultPath.toString());
        String[] lastDefaultPath = {defaultPath.toString()};
        formatTabs.addChangeListener(e -> {
            String current = fileField.getText() == null ? "" : fileField.getText().trim();
            if (current.isEmpty() || current.equals(lastDefaultPath[0])) {
                String dir = context == null ? "" : context.uiState("ui.export.dir", "");
                Path next = dir.isBlank()
                        ? Path.of(baseName + formatTabs.selectedFormat().extension())
                        : Path.of(dir, baseName + formatTabs.selectedFormat().extension());
                fileField.setText(next.toString());
                lastDefaultPath[0] = next.toString();
            }
        });

        JPanel filePanel = new JPanel(new BorderLayout(4, 0));
        filePanel.add(fileField, BorderLayout.CENTER);
        filePanel.add(browseButton, BorderLayout.EAST);
        FormLayout panel = new FormLayout();
        panel.setBorder(UiSizing.emptyBorder(10, 10, 6, 10));
        panel.addRow("outputFile", "Output file:", filePanel, null);
        panel.addFullRow(formatTabs);
        panel.addFullRow(hintLabel);

        browseButton.addActionListener(e -> {
            ExportFormat format = formatTabs.selectedFormat();
            JFileChooser chooser = new JFileChooser();
            chooser.setDialogTitle("Export Pivot to File");
            chooser.setFileFilter(new FileNameExtensionFilter(format.displayName() + " (*"
                    + format.extension() + ")", format.extension().substring(1)));
            String lastDir = context == null ? "" : context.uiState("ui.export.dir", "");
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

        JButton exportButton = new JButton("Export");
        JButton cancelButton = new JButton("Cancel");
        JPanel buttons = DialogButtons.panel(
                DialogButtons.primary(exportButton), DialogButtons.cancel(cancelButton));
        cancelButton.addActionListener(e -> dialog.dispose());
        exportButton.addActionListener(e -> {
            ExportFormat format = formatTabs.selectedFormat();
            String pathText = fileField.getText() == null ? "" : fileField.getText().trim();
            panel.clearErrors();
            if (pathText.isEmpty()) {
                panel.setFieldError("outputFile", "Choose an output file.");
                panel.focusFirstInvalid();
                return;
            }
            Path file = format.ensureExtension(Path.of(pathText));
            if (Files.exists(file)) {
                if (!Dialogs.confirmDestructive(dialog, "Replace File",
                        "Replace existing file?\n" + file, "Replace")) {
                    return;
                }
            }
            PivotExport export = buildExport(tab);
            ExportRequest request;
            try {
                request = formatTabs.buildRequest(file, export.source(), export.layout(), tab.formats());
            } catch (IllegalArgumentException ex) {
                panel.setGeneralError(ex.getMessage());
                return;
            }
            if (context != null) {
                context.saveUiState("ui.export.format", format.name());
                if (file.toAbsolutePath().getParent() != null) {
                    context.saveUiState("ui.export.dir", file.toAbsolutePath().getParent().toString());
                }
            }
            dialog.dispose();
            if (context == null) {
                return;
            }
            final Path exportedFile = file;
            context.exportAsync(request, () -> false, null,
                    result -> {
                        String message = "Exported pivot to " + exportedFile;
                        if (result.hasWarnings()) {
                            message += "\n\n" + result.warningSummary();
                            Dialogs.showValidation(parent, "Export Completed with Truncation Warnings", message);
                        } else {
                            Dialogs.showMessage(parent, "Export", message);
                        }
                    },
                    error -> Dialogs.showError(parent, "Export Failed", error));
        });

        JPanel content = new JPanel(new BorderLayout());
        content.add(panel, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        DialogButtons.setDefaultButton(dialog.getRootPane(), exportButton);
        Dialogs.installKeyboard(dialog.getRootPane(), exportButton, dialog::dispose);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(500, 340),
                UiSizing.logicalDimension(680, 480));
        Dialogs.firstFocus(dialog, fileField);
        dialog.setLocationRelativeTo(parent);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
    }

    record PivotExport(ExportSource source, ColumnDisplayLayout layout) {
    }

    static PivotExport buildExport(PivotTab tab) {
        PivotExportService.PivotExport export = PivotExportService.forTab(tab);
        return new PivotExport(export.source(), export.layout());
    }
}
