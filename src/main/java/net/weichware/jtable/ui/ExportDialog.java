package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.grid.TableTab;
import net.weichware.jtable.io.ExportFormat;
import net.weichware.jtable.io.ExportLineEnding;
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
import javax.swing.JTabbedPane;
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
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** Export dialog with format tabs, source/selection choices, file chooser and progress. */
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

        JTabbedPane formatTabs = new JTabbedPane();
        Map<ExportFormat, FormatOptions> optionsByFormat = new EnumMap<>(ExportFormat.class);
        for (ExportFormat format : ExportFormat.values()) {
            FormatOptions options = new FormatOptions(format);
            optionsByFormat.put(format, options);
            formatTabs.addTab(format.displayName(), options);
        }

        JPanel commonPanel = new JPanel(new GridBagLayout());
        GridBagConstraints gc = new GridBagConstraints();
        UiSizing.setInsets(gc, 3, 4, 3, 4);
        gc.anchor = GridBagConstraints.WEST;
        gc.fill = GridBagConstraints.HORIZONTAL;
        addRow(commonPanel, gc, 0, "Source:", sourceCombo, 3);
        addRow(commonPanel, gc, 1, "Rows:", selectedOnlyCheck, 3);
        addRow(commonPanel, gc, 2, "Output file:", filePanel, 3);

        JPanel content = new JPanel(new BorderLayout(0, 8));
        content.setBorder(UiSizing.emptyBorder(10, 10, 6, 10));
        content.add(commonPanel, BorderLayout.NORTH);
        content.add(formatTabs, BorderLayout.CENTER);

        JButton copyButton = new JButton("Export to clipboard");
        JButton exportButton = new JButton("Export");
        JButton cancelButton = new JButton("Cancel");
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.add(copyButton);
        buttons.add(exportButton);
        buttons.add(cancelButton);
        JPanel south = new JPanel(new BorderLayout());
        south.setBorder(UiSizing.emptyBorder(4, 10, 8, 10));
        south.add(buttons, BorderLayout.EAST);

        dialog.getContentPane().setLayout(new BorderLayout());
        dialog.getContentPane().add(content, BorderLayout.CENTER);
        dialog.getContentPane().add(south, BorderLayout.SOUTH);

        Form form = new Form(tab, sourceCombo, selectedOnlyCheck, formatTabs, optionsByFormat);

        Runnable updateClipboardVisibility = () -> {
            boolean visible = form.format() != ExportFormat.XLSX;
            if (copyButton.isVisible() != visible) {
                copyButton.setVisible(visible);
                buttons.revalidate();
                buttons.repaint();
            }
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
            if (form.format() == ExportFormat.XLSX) {
                return;
            }
            ExportRequest request = form.buildRequest(null, dialog, "Export to clipboard");
            if (request == null) {
                return;
            }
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
            progressPanel.setBorder(UiSizing.emptyBorder(12, 12, 8, 12));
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
                    JOptionPane.showMessageDialog(dialog, "Could not copy to clipboard: " + ex.getMessage(),
                            "Export to clipboard", JOptionPane.ERROR_MESSAGE);
                }
            }, error -> {
                finished[0] = true;
                progressDialog.dispose();
                if (!error.toLowerCase(java.util.Locale.ROOT).contains("cancel")) {
                    JOptionPane.showMessageDialog(dialog, error, "Export to clipboard failed",
                            JOptionPane.ERROR_MESSAGE);
                }
            });
            if (!finished[0]) {
                progressDialog.setVisible(true);
            }
        });

        exportButton.addActionListener(e -> {
            ExportFormat format = form.format();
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
            ExportRequest request = form.buildRequest(file, dialog, "Export");
            if (request == null) {
                return;
            }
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
            progressPanel.setBorder(UiSizing.emptyBorder(12, 12, 8, 12));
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
                if (!error.toLowerCase(java.util.Locale.ROOT).contains("cancel")) {
                    JOptionPane.showMessageDialog(dialog, error, "Export failed", JOptionPane.ERROR_MESSAGE);
                }
            });
            if (!finished[0]) {
                progressDialog.setVisible(true);
            }
        });

        UiSizing.setWindowSize(dialog, 760, 460);
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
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

    private static void addWide(JPanel panel, GridBagConstraints gc, int row, Component field) {
        gc.gridy = row;
        gc.gridx = 0;
        gc.gridwidth = 2;
        gc.fill = GridBagConstraints.HORIZONTAL;
        panel.add(field, gc);
        gc.gridwidth = 1;
    }

    private enum Delimiter {
        COMMA("Comma (,)", ','),
        SEMICOLON("Semicolon (;)", ';'),
        TAB("Tab", '\t'),
        PIPE("Pipe (|)", '|'),
        NUL("NUL (0x00)", '\0');

        private final String displayName;
        private final char character;

        Delimiter(String displayName, char character) {
            this.displayName = displayName;
            this.character = character;
        }

        char character() {
            return character;
        }

        @Override
        public String toString() {
            return displayName;
        }
    }

    private enum Quote {
        DOUBLE("Double quote (\")", '"'),
        SINGLE("Single quote (')", '\'');

        private final String displayName;
        private final char character;

        Quote(String displayName, char character) {
            this.displayName = displayName;
            this.character = character;
        }

        char character() {
            return character;
        }

        @Override
        public String toString() {
            return displayName;
        }
    }

    private static final class Form {
        private final TableTab tab;
        private final JComboBox<String> sourceCombo;
        private final JCheckBox selectedOnlyCheck;
        private final JTabbedPane formatTabs;
        private final Map<ExportFormat, FormatOptions> optionsByFormat;

        Form(TableTab tab, JComboBox<String> sourceCombo, JCheckBox selectedOnlyCheck,
             JTabbedPane formatTabs, Map<ExportFormat, FormatOptions> optionsByFormat) {
            this.tab = tab;
            this.sourceCombo = sourceCombo;
            this.selectedOnlyCheck = selectedOnlyCheck;
            this.formatTabs = formatTabs;
            this.optionsByFormat = optionsByFormat;
        }

        ExportFormat format() {
            return ((FormatOptions) formatTabs.getSelectedComponent()).format;
        }

        ExportRequest buildRequest(Path file, Component parent, String warningTitle) {
            boolean selectedOnly = selectedOnlyCheck.isSelected();
            if (selectedOnly && !tab.hasSelectedRows()) {
                JOptionPane.showMessageDialog(parent, "No rows are selected in the grid.",
                        warningTitle, JOptionPane.WARNING_MESSAGE);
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
                JOptionPane.showMessageDialog(parent, ex.getMessage(), "Cannot export",
                        JOptionPane.WARNING_MESSAGE);
                return null;
            }
            FormatOptions options = optionsByFormat.get(format());
            return options.buildRequest(file, source, tab);
        }
    }

    private static final class FormatOptions extends JPanel {
        private final ExportFormat format;
        private final JCheckBox headerCheck = new JCheckBox("Include header row", true);
        private final JComboBox<Delimiter> delimiterCombo = new JComboBox<>(Delimiter.values());
        private final JComboBox<Quote> quoteCombo = new JComboBox<>(Quote.values());
        private final JComboBox<ExportLineEnding> lineEndingCombo = new JComboBox<>(ExportLineEnding.values());
        private final JComboBox<String> charsetCombo = new JComboBox<>(new String[]{"UTF-8", "UTF-16",
                "ISO-8859-1", "windows-1252"});
        private final JTextField nullField = new JTextField("", 10);
        private final JCheckBox formattedCheck = new JCheckBox("Formatted values (display formats)");
        private final JTextField sheetField = new JTextField("Export", 16);

        FormatOptions(ExportFormat format) {
            super(new GridBagLayout());
            this.format = format;
            setBorder(UiSizing.emptyBorder(10, 10, 6, 10));
            GridBagConstraints gc = new GridBagConstraints();
            UiSizing.setInsets(gc, 3, 4, 3, 4);
            gc.anchor = GridBagConstraints.WEST;
            gc.fill = GridBagConstraints.HORIZONTAL;
            int row = 0;
            switch (format) {
                case CSV, TSV -> {
                    delimiterCombo.setSelectedItem(format == ExportFormat.TSV ? Delimiter.TAB : Delimiter.COMMA);
                    addRow(this, gc, row++, "Delimiter:", delimiterCombo, 1);
                    addRow(this, gc, row++, "Quote:", quoteCombo, 1);
                    addRow(this, gc, row++, "Line ending:", lineEndingCombo, 1);
                    addRow(this, gc, row++, "Encoding:", charsetCombo, 1);
                    addRow(this, gc, row++, "NULL text:", nullField, 1);
                    addWide(this, gc, row++, headerCheck);
                    addWide(this, gc, row, formattedCheck);
                }
                case JSON, NDJSON -> addWide(this, gc, row, formattedCheck);
                case XLSX -> {
                    addRow(this, gc, row++, "Sheet name:", sheetField, 1);
                    addWide(this, gc, row++, headerCheck);
                    addWide(this, gc, row, formattedCheck);
                }
                case SQL -> addWide(this, gc, row, new JLabel(
                        "SQL scripts are written as UTF-8 with raw values."));
            }
            formattedCheck.setToolTipText(
                    "Off: raw ISO/numeric values for fidelity. On: effective display formats.");
        }

        ExportRequest buildRequest(Path file, ExportSource source, TableTab tab) {
            char delimiter = delimiterCombo.getSelectedItem() instanceof Delimiter d
                    ? d.character() : format.defaultDelimiter();
            char quote = quoteCombo.getSelectedItem() instanceof Quote q ? q.character() : '"';
            Charset charset = Charset.forName((String) charsetCombo.getSelectedItem());
            ExportLineEnding lineEnding = (ExportLineEnding) lineEndingCombo.getSelectedItem();
            return new ExportRequest(file, format, source, headerCheck.isSelected(), charset,
                    delimiter, quote, nullField.getText(), formattedCheck.isSelected(),
                    sheetField.getText(), tab.displayLayout(), tab.formats(), lineEnding);
        }
    }
}
