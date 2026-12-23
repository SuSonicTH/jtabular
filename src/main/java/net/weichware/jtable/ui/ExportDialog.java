package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.grid.TableTab;
import net.weichware.jtable.io.ExportFormat;
import net.weichware.jtable.io.ExportRequest;
import net.weichware.jtable.io.ExportSource;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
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
import java.awt.Insets;
import java.awt.Window;
import java.io.File;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

/** M4 export dialog: format/source/options, file chooser and progress/cancel. */
public final class ExportDialog {

    private ExportDialog() {
    }

    public static void show(Component parent, AppContext context, TableTab tab) {
        if (tab == null || !tab.canExport()) {
            JOptionPane.showMessageDialog(parent, "There is no exportable table, view or result tab open.",
                    "Export", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = new JDialog(owner, "Export", JDialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);

        JComboBox<ExportFormat> formatCombo = new JComboBox<>(ExportFormat.values());
        formatCombo.setRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(javax.swing.JList<?> list, Object value, int index,
                                                          boolean isSelected, boolean cellHasFocus) {
                return super.getListCellRendererComponent(list,
                        value instanceof ExportFormat f ? f.displayName() : value, index, isSelected,
                        cellHasFocus);
            }
        });
        String currentLabel = tab.isResultTab() ? "Current result (header filters/sorts applied)"
                : (tab.currentView() != null ? "Current view (header filters/sorts applied)"
                : "Current table (header filters/sorts applied)");
        String rawLabel = tab.isResultTab() ? "Original result order (no header filters/sorts)"
                : (tab.currentView() != null ? "View definition (no header filters/sorts)"
                : "Raw table data (no header filters/sorts)");
        JComboBox<String> sourceCombo = new JComboBox<>(new String[]{currentLabel, rawLabel});
        sourceCombo.setSelectedIndex(tab.hasActiveFiltersOrSort() ? 0 : 1);

        JTextField fileField = new JTextField(32);
        JButton browseButton = new JButton("Browse…");
        JCheckBox headerCheck = new JCheckBox("Include header row", true);
        JCheckBox selectedOnlyCheck = new JCheckBox("Selected rows only");
        selectedOnlyCheck.setEnabled(tab.hasSelectedRows());
        selectedOnlyCheck.setToolTipText(tab.hasSelectedRows()
                ? "Export only the rows currently selected in the grid"
                : "Select one or more rows in the grid to enable this option");
        JTextField delimiterField = new JTextField(",", 3);
        JTextField quoteField = new JTextField("\"", 3);
        JComboBox<String> charsetCombo = new JComboBox<>(new String[]{"UTF-8", "UTF-16", "ISO-8859-1",
                "windows-1252"});
        JTextField nullField = new JTextField("", 10);
        JCheckBox formattedCheck = new JCheckBox("Formatted values (display formats)");
        formattedCheck.setToolTipText("Off: raw ISO/numeric values for fidelity. On: effective display formats.");
        JTextField sheetField = new JTextField("Export", 16);
        JLabel hintLabel = new JLabel("Choose output format and file.");

        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(10, 10, 6, 10));
        GridBagConstraints gc = new GridBagConstraints();
        gc.insets = new Insets(3, 4, 3, 4);
        gc.anchor = GridBagConstraints.WEST;
        gc.fill = GridBagConstraints.HORIZONTAL;
        int row = 0;
        add(panel, gc, row++, 0, "Format:", formatCombo, 3);
        add(panel, gc, row++, 0, "Source:", sourceCombo, 3);
        add(panel, gc, row++, 0, "Selection:", selectedOnlyCheck, 3);
        JPanel filePanel = new JPanel(new BorderLayout(4, 0));
        filePanel.add(fileField, BorderLayout.CENTER);
        filePanel.add(browseButton, BorderLayout.EAST);
        add(panel, gc, row++, 0, "Output file:", filePanel, 3);
        add(panel, gc, row++, 0, "Encoding:", charsetCombo, 1);
        gc.gridx = 2;
        panel.add(headerCheck, gc);
        gc.gridx = 3;
        gc.gridwidth = 1;
        gc.gridx = 0;
        row++;
        JPanel csvPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        csvPanel.add(new JLabel("Delimiter:"));
        csvPanel.add(delimiterField);
        csvPanel.add(new JLabel("Quote:"));
        csvPanel.add(quoteField);
        csvPanel.add(new JLabel("NULL text:"));
        csvPanel.add(nullField);
        add(panel, gc, row++, 0, "CSV/TSV options:", csvPanel, 3);
        add(panel, gc, row++, 0, "XLSX sheet name:", sheetField, 1);
        gc.gridx = 2;
        gc.gridwidth = 2;
        panel.add(formattedCheck, gc);
        gc.gridwidth = 1;
        gc.gridx = 0;
        gc.fill = GridBagConstraints.HORIZONTAL;
        gc.gridy = row;
        gc.gridwidth = 4;
        panel.add(hintLabel, gc);

        JButton copyButton = new JButton("Export to clipboard");
        JButton exportButton = new JButton("Export");
        JButton cancelButton = new JButton("Cancel");
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.add(copyButton);
        buttons.add(exportButton);
        buttons.add(cancelButton);
        JPanel south = new JPanel(new BorderLayout());
        south.setBorder(BorderFactory.createEmptyBorder(4, 10, 8, 10));
        south.add(buttons, BorderLayout.EAST);

        dialog.getContentPane().setLayout(new BorderLayout());
        dialog.getContentPane().add(panel, BorderLayout.CENTER);
        dialog.getContentPane().add(south, BorderLayout.SOUTH);

        int[] savedSourceSelection = {sourceCombo.getSelectedIndex()};
        boolean[] sourceForcedBySelection = {false};
        Runnable syncOptions = () -> {
            ExportFormat format = (ExportFormat) formatCombo.getSelectedItem();
            boolean delimited = format == ExportFormat.CSV || format == ExportFormat.TSV;
            boolean xlsx = format == ExportFormat.XLSX;
            boolean sql = format == ExportFormat.SQL;
            delimiterField.setEnabled(delimited);
            quoteField.setEnabled(delimited);
            nullField.setEnabled(delimited);
            headerCheck.setEnabled(!sql);
            sheetField.setEnabled(xlsx);
            formattedCheck.setEnabled(!sql);
            copyButton.setEnabled(!xlsx);
            copyButton.setToolTipText(xlsx ? "Clipboard export is available for text formats only"
                    : "Copy the export to the clipboard instead of writing a file");
            boolean selectedOnly = selectedOnlyCheck.isSelected();
            if (selectedOnly) {
                if (!sourceForcedBySelection[0]) {
                    savedSourceSelection[0] = sourceCombo.getSelectedIndex();
                    sourceForcedBySelection[0] = true;
                }
                sourceCombo.setEnabled(false);
                sourceCombo.setSelectedIndex(0);
            } else {
                sourceCombo.setEnabled(true);
                if (sourceForcedBySelection[0]) {
                    sourceForcedBySelection[0] = false;
                    sourceCombo.setSelectedIndex(savedSourceSelection[0]);
                }
            }
            if (sql) {
                formattedCheck.setSelected(false);
            }
            boolean utf8Only = !delimited;
            charsetCombo.setEnabled(!utf8Only);
            if (utf8Only) {
                charsetCombo.setSelectedItem("UTF-8");
            }
            if (format == ExportFormat.TSV) {
                if (delimiterField.getText().equals(",") || delimiterField.getText().isBlank()) {
                    delimiterField.setText("\\t");
                }
            } else if (delimiterField.getText().equals("\\t")) {
                delimiterField.setText(",");
            }
        };
        formatCombo.addActionListener(e -> syncOptions.run());
        selectedOnlyCheck.addActionListener(e -> syncOptions.run());
        syncOptions.run();
        browseButton.addActionListener(e -> {
            ExportFormat format = (ExportFormat) formatCombo.getSelectedItem();
            JFileChooser chooser = new JFileChooser();
            chooser.setDialogTitle("Export to File");
            chooser.setFileFilter(new FileNameExtensionFilter(format.displayName() + " (*" + format.extension() + ")",
                    format.extension().substring(1)));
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
        cancelButton.addActionListener(e -> dialog.dispose());

        copyButton.addActionListener(e -> {
            ExportFormat format = (ExportFormat) formatCombo.getSelectedItem();
            if (format == ExportFormat.XLSX) {
                JOptionPane.showMessageDialog(dialog, "Clipboard export is not available for XLSX.",
                        "Export to clipboard", JOptionPane.WARNING_MESSAGE);
                return;
            }
            char delimiter;
            char quote;
            Charset charset;
            try {
                delimiter = parseChar(delimiterField.getText(), "Delimiter");
                quote = parseChar(quoteField.getText(), "Quote character");
                charset = Charset.forName(((String) charsetCombo.getSelectedItem()).trim());
            } catch (RuntimeException ex) {
                JOptionPane.showMessageDialog(dialog, ex.getMessage(), "Invalid export options",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }
            if (format == ExportFormat.SQL && formattedCheck.isSelected()) {
                JOptionPane.showMessageDialog(dialog,
                        "Formatted values are not supported for SQL export; use raw values.",
                        "Invalid export options", JOptionPane.WARNING_MESSAGE);
                return;
            }
            boolean selectedOnly = selectedOnlyCheck.isSelected();
            if (selectedOnly && !tab.hasSelectedRows()) {
                JOptionPane.showMessageDialog(dialog, "No rows are selected in the grid.",
                        "Export to clipboard", JOptionPane.WARNING_MESSAGE);
                return;
            }
            ExportSource source;
            try {
                source = tab.exportSource(selectedOnly || sourceCombo.getSelectedIndex() == 0);
                if (selectedOnly) {
                    source = ExportSource.selected(source, tab.selectedDisplayRows());
                }
            } catch (RuntimeException ex) {
                JOptionPane.showMessageDialog(dialog, ex.getMessage(), "Cannot export",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }
            ExportRequest request = new ExportRequest(null, format, source, headerCheck.isSelected(),
                    charset, delimiter, quote, nullField.getText(), formattedCheck.isSelected(),
                    sheetField.getText(), tab.displayLayout(), tab.formats());
            AtomicBoolean cancelled = new AtomicBoolean();
            JDialog progressDialog = new JDialog(dialog, "Export to clipboard",
                    JDialog.ModalityType.APPLICATION_MODAL);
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
            JPanel progressPanel = new JPanel(new BorderLayout(8, 8));
            progressPanel.setBorder(BorderFactory.createEmptyBorder(12, 12, 8, 12));
            progressPanel.add(progressBar, BorderLayout.CENTER);
            JPanel progressButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
            progressButtons.add(cancelExport);
            progressPanel.add(progressButtons, BorderLayout.SOUTH);
            progressDialog.getContentPane().add(progressPanel);
            progressDialog.pack();
            progressDialog.setLocationRelativeTo(dialog);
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
                    exportButton.setEnabled(true);
                    hintLabel.setText("Could not copy to clipboard: " + ex.getMessage());
                    JOptionPane.showMessageDialog(dialog, "Could not copy to clipboard: " + ex.getMessage(),
                            "Export to clipboard", JOptionPane.ERROR_MESSAGE);
                }
            }, error -> {
                finished[0] = true;
                progressDialog.dispose();
                exportButton.setEnabled(true);
                if (!error.toLowerCase(java.util.Locale.ROOT).contains("cancel")) {
                    JOptionPane.showMessageDialog(dialog, error, "Export to clipboard failed",
                            JOptionPane.ERROR_MESSAGE);
                } else {
                    hintLabel.setText("Clipboard export cancelled");
                }
            });
            if (!finished[0]) {
                progressDialog.setVisible(true);
            }
        });

        exportButton.addActionListener(e -> {
            ExportFormat format = (ExportFormat) formatCombo.getSelectedItem();
            String pathText = fileField.getText().trim();
            if (pathText.isEmpty()) {
                JOptionPane.showMessageDialog(dialog, "Choose an output file.", "Export",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }
            Path file = Path.of(pathText);
            if (!file.getFileName().toString().toLowerCase(java.util.Locale.ROOT)
                    .endsWith(format.extension())) {
                file = Path.of(file + format.extension());
            }
            if (Files.exists(file)) {
                int confirm = JOptionPane.showConfirmDialog(dialog,
                        "Replace existing file?\n" + file, "Confirm export overwrite",
                        JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
                if (confirm != JOptionPane.YES_OPTION) {
                    return;
                }
            }
            char delimiter;
            char quote;
            Charset charset;
            try {
                delimiter = parseChar(delimiterField.getText(), "Delimiter");
                quote = parseChar(quoteField.getText(), "Quote character");
                charset = Charset.forName(((String) charsetCombo.getSelectedItem()).trim());
            } catch (RuntimeException ex) {
                JOptionPane.showMessageDialog(dialog, ex.getMessage(), "Invalid export options",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }
            boolean selectedOnly = selectedOnlyCheck.isSelected();
            if (selectedOnly && !tab.hasSelectedRows()) {
                JOptionPane.showMessageDialog(dialog, "No rows are selected in the grid.",
                        "Export", JOptionPane.WARNING_MESSAGE);
                return;
            }
            ExportSource source;
            try {
                source = tab.exportSource(selectedOnly || sourceCombo.getSelectedIndex() == 0);
                if (selectedOnly) {
                    source = ExportSource.selected(source, tab.selectedDisplayRows());
                }
            } catch (RuntimeException ex) {
                JOptionPane.showMessageDialog(dialog, ex.getMessage(), "Cannot export",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }
            if (format == ExportFormat.SQL && formattedCheck.isSelected()) {
                JOptionPane.showMessageDialog(dialog,
                        "Formatted values are not supported for SQL export; use raw values.",
                        "Invalid export options", JOptionPane.WARNING_MESSAGE);
                return;
            }
            ExportRequest request = new ExportRequest(file, format, source, headerCheck.isSelected(), charset,
                    delimiter, quote, nullField.getText(), formattedCheck.isSelected(),
                    sheetField.getText(), tab.displayLayout(), tab.formats());
            AtomicBoolean cancelled = new AtomicBoolean();
            JDialog progressDialog = new JDialog(dialog, "Export", JDialog.ModalityType.APPLICATION_MODAL);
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
            JPanel progressPanel = new JPanel(new BorderLayout(8, 8));
            progressPanel.setBorder(BorderFactory.createEmptyBorder(12, 12, 8, 12));
            progressPanel.add(progressBar, BorderLayout.CENTER);
            JPanel progressButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
            progressButtons.add(cancelExport);
            progressPanel.add(progressButtons, BorderLayout.SOUTH);
            progressDialog.getContentPane().add(progressPanel);
            progressDialog.pack();
            progressDialog.setLocationRelativeTo(dialog);
            boolean[] finished = {false};
            context.exportAsync(request, cancelled::get, rows -> {
                progressBar.setIndeterminate(false);
                progressBar.setMaximum(1000);
                progressBar.setString(rows + " row(s) exported");
            }, () -> {
                finished[0] = true;
                progressDialog.dispose();
                dialog.dispose();
            }, error -> {
                finished[0] = true;
                progressDialog.dispose();
                exportButton.setEnabled(true);
                if (!error.toLowerCase(java.util.Locale.ROOT).contains("cancel")) {
                    JOptionPane.showMessageDialog(dialog, error, "Export failed", JOptionPane.ERROR_MESSAGE);
                } else {
                    hintLabel.setText("Export cancelled");
                }
            });
            if (!finished[0]) {
                progressDialog.setVisible(true);
            }
        });

        dialog.setSize(new java.awt.Dimension(720, 380));
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
    }

    private static char parseChar(String text, String label) {
        String value = text == null ? "" : text;
        if ("\\t".equals(value)) {
            return '\t';
        }
        if (value.length() != 1) {
            throw new IllegalArgumentException(label + " must be exactly one character (use \\t for tab)");
        }
        return value.charAt(0);
    }

    private static void add(JPanel panel, GridBagConstraints gc, int row, int col, String label,
                            Component field, int width) {
        gc.gridy = row;
        gc.gridx = col;
        gc.gridwidth = 1;
        panel.add(new JLabel(label), gc);
        gc.gridx = col + 1;
        gc.gridwidth = width;
        panel.add(field, gc);
        gc.gridwidth = 1;
    }
}
