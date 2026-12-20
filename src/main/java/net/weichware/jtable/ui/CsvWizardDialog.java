package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.io.CsvAnalysis;
import net.weichware.jtable.io.CsvAnalyzer;
import net.weichware.jtable.io.CsvColumnConfig;
import net.weichware.jtable.io.CsvField;
import net.weichware.jtable.io.CsvImportConfig;
import net.weichware.jtable.io.CsvImportService;
import net.weichware.jtable.io.CsvTableNames;
import net.weichware.jtable.io.CsvTypeSpec;
import net.weichware.jtable.io.CsvValueConverter;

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
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * CSV/TSV import wizard: encoding/delimiter/quote/header options, 100-row preview,
 * editable headers/types/format patterns, target table name, progress/cancel and
 * all-or-nothing import via {@link CsvImportService}.
 */
public final class CsvWizardDialog {

    private static final String[] CHARSETS = {"UTF-8", "UTF-16", "UTF-16LE", "UTF-16BE", "UTF-32LE",
            "UTF-32BE", "ISO-8859-1", "windows-1252"};
    private static final String[] DELIMITER_LABELS = {"Comma (,)", "Semicolon (;)", "Tab (\\t)", "Pipe (|)",
            "Custom…"};
    private static final String[] QUOTE_LABELS = {"Double quote (\")", "Single quote (')"};
    private static final String[] COMMON_TYPES = {"VARCHAR", "CHAR(255)", "INTEGER", "BIGINT", "SMALLINT",
            "BOOLEAN", "DECIMAL(10,2)", "DOUBLE PRECISION", "DATE", "TIME", "TIMESTAMP", "CLOB", "BLOB"};

    private CsvWizardDialog() {
    }

    public static void show(Component parent, AppContext context, Path file) {
        CsvAnalysis initial;
        try {
            initial = CsvAnalyzer.analyze(file);
        } catch (IOException | RuntimeException e) {
            JOptionPane.showMessageDialog(parent, "Could not read CSV file: " + e.getMessage(),
                    "CSV import", JOptionPane.ERROR_MESSAGE);
            return;
        }
        new Wizard(parent, context, initial).show();
    }

    private static final class Wizard {
        private final Component parent;
        private final AppContext context;
        private CsvAnalysis analysis;
        private final JDialog dialog;
        private final JComboBox<String> charsetCombo = new JComboBox<>(charsetItems());
        private final JComboBox<String> delimiterCombo = new JComboBox<>(DELIMITER_LABELS);
        private final JTextField customDelimiterField = new JTextField(2);
        private final JComboBox<String> quoteCombo = new JComboBox<>(QUOTE_LABELS);
        private final JCheckBox backslashCheck = new JCheckBox("Backslash escapes");
        private final JCheckBox headerCheck = new JCheckBox("First row is header");
        private final JTextField targetField = new JTextField(22);
        private final JLabel fileLabel = new JLabel();
        private final JLabel hintLabel = new JLabel(" ");
        private final JProgressBar progressBar = new JProgressBar();
        private final JButton importButton = new JButton("Import");
        private final JButton cancelButton = new JButton("Cancel");
        private final ColumnModel columnModel = new ColumnModel();
        private final PreviewModel previewModel = new PreviewModel();
        private final JTable previewTable = new JTable(previewModel);
        private final JTable columnsTable = new JTable(columnModel);
        private final AtomicBoolean cancelRequested = new AtomicBoolean();
        private boolean updating = false;
        private boolean importing = false;
        private javax.swing.Timer charsetDebounceTimer;

        Wizard(Component parent, AppContext context, CsvAnalysis analysis) {
            this.parent = parent;
            this.context = context;
            this.analysis = analysis;
            Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
            this.dialog = new JDialog(owner, "Import CSV / TSV", JDialog.ModalityType.APPLICATION_MODAL);
            this.dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
        }

        private static String[] charsetItems() {
            Set<String> items = new LinkedHashSet<>();
            for (String charset : CHARSETS) {
                items.add(charset);
            }
            items.add(Charset.defaultCharset().name());
            return items.toArray(new String[0]);
        }

        void show() {
            dialog.setLayout(new BorderLayout());
            charsetCombo.setEditable(true);
            JPanel options = buildOptions();
            JPanel tables = buildTables();
            JPanel south = buildSouth();
            dialog.add(options, BorderLayout.NORTH);
            dialog.add(tables, BorderLayout.CENTER);
            dialog.add(south, BorderLayout.SOUTH);

            syncOptionsFromAnalysis();
            rebuildColumnEditors();
            columnsTable.getModel().addTableModelListener(e -> previewModel.columnsChanged());
            loadAnalysisIntoUi();
            dialog.setSize(980, 680);
            dialog.setLocationRelativeTo(parent);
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

                @Override
                public void windowClosed(java.awt.event.WindowEvent e) {
                    stopCharsetDebounce();
                }
            });
            dialog.setVisible(true);
        }

        private JPanel buildOptions() {
            fileLabel.setText("File: " + analysis.file().getFileName());
            JPanel panel = new JPanel(new GridBagLayout());
            panel.setBorder(BorderFactory.createEmptyBorder(8, 8, 4, 8));
            GridBagConstraints gc = new GridBagConstraints();
            gc.insets = new Insets(2, 4, 2, 4);
            gc.anchor = GridBagConstraints.WEST;
            gc.gridy = 0;
            gc.gridx = 0;
            panel.add(fileLabel, gc);
            gc.gridx = 1;
            gc.gridwidth = 4;
            panel.add(hintLabel, gc);
            gc.gridwidth = 1;

            int row = 1;
            addLabeled(panel, gc, row, 0, "Encoding:");
            gc.gridx = 1;
            panel.add(charsetCombo, gc);
            addLabeled(panel, gc, row, 2, "Delimiter:");
            gc.gridx = 3;
            JPanel delimPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 3, 0));
            delimPanel.add(delimiterCombo);
            delimPanel.add(customDelimiterField);
            panel.add(delimPanel, gc);
            gc.gridx = 4;
            panel.add(quoteCombo, gc);

            row++;
            addLabeled(panel, gc, row, 0, "Quote:");
            gc.gridx = 1;
            // Quote combo is placed in row 1 col 4; keep options compact.
            JPanel row2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
            row2.add(backslashCheck);
            row2.add(headerCheck);
            gc.gridx = 1;
            gc.gridwidth = 2;
            panel.add(row2, gc);
            gc.gridwidth = 1;
            gc.gridx = 3;
            panel.add(new JLabel("Target table:"), gc);
            gc.gridx = 4;
            panel.add(targetField, gc);

            charsetCombo.addActionListener(e -> {
                if (!updating) {
                    reanalyzeFromOptions(null);
                }
            });
            if (charsetCombo.isEditable()
                    && charsetCombo.getEditor().getEditorComponent() instanceof JTextField charsetField) {
                charsetDebounceTimer = new javax.swing.Timer(250,
                        e -> { if (!updating) { reanalyzeFromOptions(null); } });
                charsetDebounceTimer.setRepeats(false);
                charsetField.getDocument().addDocumentListener(new DocumentListener() {
                    @Override
                    public void insertUpdate(DocumentEvent e) {
                        if (!updating && charsetDebounceTimer != null) {
                            charsetDebounceTimer.restart();
                        }
                    }

                    @Override
                    public void removeUpdate(DocumentEvent e) {
                        if (!updating && charsetDebounceTimer != null) {
                            charsetDebounceTimer.restart();
                        }
                    }

                    @Override
                    public void changedUpdate(DocumentEvent e) {
                        if (!updating && charsetDebounceTimer != null) {
                            charsetDebounceTimer.restart();
                        }
                    }
                });
            }
            delimiterCombo.addActionListener(e -> {
                updateCustomDelimiterEnabled();
                if (!updating) {
                    reanalyzeFromOptions(null);
                }
            });
            Runnable customAction = () -> {
                if (!updating) {
                    reanalyzeFromOptions(null);
                }
            };
            customDelimiterField.addActionListener(e -> customAction.run());
            customDelimiterField.getDocument().addDocumentListener(new DocumentListener() {
                @Override
                public void insertUpdate(DocumentEvent e) {
                    if (!updating && delimiterCombo.getSelectedIndex() == 4 && customDelimiterField.getText().length() == 1) {
                        reanalyzeFromOptions(null);
                    }
                }

                @Override
                public void removeUpdate(DocumentEvent e) {
                }

                @Override
                public void changedUpdate(DocumentEvent e) {
                }
            });
            quoteCombo.addActionListener(e -> {
                if (!updating) {
                    reanalyzeFromOptions(null);
                }
            });
            backslashCheck.addActionListener(e -> {
                if (!updating) {
                    reanalyzeFromOptions(null);
                }
            });
            headerCheck.addActionListener(e -> {
                if (!updating) {
                    reanalyzeFromOptions(headerCheck.isSelected());
                }
            });
            return panel;
        }

        private void addLabeled(JPanel panel, GridBagConstraints gc, int row, int col, String text) {
            gc.gridx = col;
            gc.gridy = row;
            panel.add(new JLabel(text), gc);
        }

        private JPanel buildTables() {
            previewTable.setDefaultEditor(Object.class, null);
            previewTable.setRowHeight(22);
            previewTable.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
            previewTable.getTableHeader().setReorderingAllowed(false);
            JScrollPane previewScroll = new JScrollPane(previewTable);
            previewScroll.setBorder(BorderFactory.createTitledBorder("Preview (first 100 data rows, read-only)"));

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
            JPanel panel = new JPanel(new BorderLayout());
            panel.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 8));
            panel.add(split, BorderLayout.CENTER);
            return panel;
        }

        private JPanel buildSouth() {
            progressBar.setStringPainted(true);
            progressBar.setString("0 rows");
            JPanel panel = new JPanel(new BorderLayout(8, 4));
            panel.setBorder(BorderFactory.createEmptyBorder(6, 8, 8, 8));
            panel.add(progressBar, BorderLayout.CENTER);
            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
            buttons.add(importButton);
            buttons.add(cancelButton);
            panel.add(buttons, BorderLayout.EAST);
            importButton.addActionListener(e -> startImport());
            cancelButton.addActionListener(e -> {
                if (importing) {
                    cancelRequested.set(true);
                    hintLabel.setText("Cancelling import…");
                    cancelButton.setEnabled(false);
                } else {
                    dialog.dispose();
                }
            });
            return panel;
        }

        private String charsetInput() {
            Object item = charsetCombo.isEditable()
                    ? charsetCombo.getEditor().getItem() : charsetCombo.getSelectedItem();
            return item == null ? "" : item.toString().trim();
        }

        private void syncOptionsFromAnalysis() {
            updating = true;
            try {
                String charsetName = analysis.charset().name();
                boolean found = false;
                for (int i = 0; i < charsetCombo.getItemCount(); i++) {
                    if (charsetCombo.getItemAt(i).equalsIgnoreCase(charsetName)) {
                        charsetCombo.setSelectedIndex(i);
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    charsetCombo.setSelectedItem(charsetName);
                }
                if (charsetCombo.isEditable()) {
                    charsetCombo.getEditor().setItem(charsetName);
                }
                int delimIndex = switch (analysis.delimiter()) {
                    case ',' -> 0;
                    case ';' -> 1;
                    case '\t' -> 2;
                    case '|' -> 3;
                    default -> 4;
                };
                delimiterCombo.setSelectedIndex(delimIndex);
                customDelimiterField.setText(delimIndex == 4 ? String.valueOf(analysis.delimiter()) : "");
                customDelimiterField.setEnabled(delimIndex == 4);
                quoteCombo.setSelectedIndex(analysis.quote() == '\'' ? 1 : 0);
                backslashCheck.setSelected(analysis.backslashEscape());
                headerCheck.setSelected(analysis.hasHeader());
                if (targetField.getText().isBlank()) {
                    targetField.setText(CsvTableNames.sanitizeFileName(analysis.file()));
                }
            } finally {
                updating = false;
            }
        }

        private void updateCustomDelimiterEnabled() {
            customDelimiterField.setEnabled(delimiterCombo.getSelectedIndex() == 4);
        }

        private void loadAnalysisIntoUi() {
            columnModel.setColumns(analysis.columns());
            previewModel.setData(analysis.previewRows(), columnModel.columns());
            previewTable.getTableHeader().revalidate();
            rebuildColumnEditors();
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

        private void reanalyzeFromOptions(Boolean headerOverride) {
            Charset charset;
            try {
                charset = Charset.forName(charsetInput());
            } catch (RuntimeException e) {
                hintLabel.setText("Invalid encoding: " + e.getMessage());
                return;
            }
            char delimiter;
            if (delimiterCombo.getSelectedIndex() == 4) {
                String custom = customDelimiterField.getText();
                if (custom.length() != 1) {
                    hintLabel.setText("Custom delimiter must be exactly one character");
                    return;
                }
                delimiter = custom.charAt(0);
            } else {
                delimiter = switch (delimiterCombo.getSelectedIndex()) {
                    case 0 -> ',';
                    case 1 -> ';';
                    case 2 -> '\t';
                    default -> '|';
                };
            }
            char quote = quoteCombo.getSelectedIndex() == 1 ? '\'' : '"';
            if (quote == delimiter) {
                hintLabel.setText("Quote character and delimiter must differ");
                return;
            }
            boolean backslash = backslashCheck.isSelected();
            Boolean override = headerOverride == null ? headerCheck.isSelected() : headerOverride;
            try {
                CsvAnalysis updated = CsvAnalyzer.reanalyze(analysis, charset, delimiter, quote, backslash, override);
                analysis = updated;
                updating = true;
                try {
                    headerCheck.setSelected(updated.hasHeader());
                } finally {
                    updating = false;
                }
                loadAnalysisIntoUi();
                hintLabel.setText("Detected: " + updated.charsetReason() + ", "
                        + (updated.hasHeader() ? "header row" : "no header"));
            } catch (IOException | RuntimeException e) {
                hintLabel.setText("Could not re-read CSV: " + e.getMessage());
            }
        }

        private CsvImportConfig buildConfig() {
            Charset charset = Charset.forName(charsetInput());
            char delimiter;
            if (delimiterCombo.getSelectedIndex() == 4) {
                String custom = customDelimiterField.getText();
                if (custom.length() != 1) {
                    throw new IllegalArgumentException("Custom delimiter must be exactly one character");
                }
                delimiter = custom.charAt(0);
            } else {
                delimiter = switch (delimiterCombo.getSelectedIndex()) {
                    case 0 -> ',';
                    case 1 -> ';';
                    case 2 -> '\t';
                    default -> '|';
                };
            }
            char quote = quoteCombo.getSelectedIndex() == 1 ? '\'' : '"';
            return new CsvImportConfig(analysis.file(), charset, delimiter, quote,
                    backslashCheck.isSelected(), headerCheck.isSelected(), columnModel.columns(),
                    targetField.getText().trim());
        }

        private void stopCharsetDebounce() {
            if (charsetDebounceTimer != null) {
                charsetDebounceTimer.stop();
            }
        }

        private void startImport() {
            // Cancel any pending debounced charset re-analysis and apply a just-typed valid
            // charset synchronously so preview/columns and the import config always agree.
            stopCharsetDebounce();
            if (columnsTable.isEditing()) {
                columnsTable.getCellEditor().stopCellEditing();
            }
            try {
                if (!Charset.forName(charsetInput()).equals(analysis.charset())) {
                    reanalyzeFromOptions(null);
                }
            } catch (RuntimeException ignored) {
                // Reported by buildConfig/config validation below.
            }
            CsvImportConfig config;
            try {
                List<String> columnErrors = columnModel.validationErrors();
                if (!columnErrors.isEmpty()) {
                    throw new IllegalArgumentException(String.join("\n", columnErrors));
                }
                config = buildConfig();
                CsvImportService.validateConfig(context.workspace(), config);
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
            context.importCsvAsync(config, cancelRequested::get, rows -> {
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
                        error.toLowerCase().contains("cancel") ? "Import cancelled" : "Import failed",
                        error.toLowerCase().contains("cancel") ? JOptionPane.INFORMATION_MESSAGE
                                : JOptionPane.ERROR_MESSAGE);
            });
        }

        private void setControlsEnabled(boolean enabled) {
            charsetCombo.setEnabled(enabled);
            delimiterCombo.setEnabled(enabled);
            customDelimiterField.setEnabled(enabled && delimiterCombo.getSelectedIndex() == 4);
            quoteCombo.setEnabled(enabled);
            backslashCheck.setEnabled(enabled);
            headerCheck.setEnabled(enabled);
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
                    case 1 -> invalidTypes.containsKey(rowIndex)
                            ? invalidTypes.get(rowIndex) : column.type().sql();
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
                            hintLabel.setText("Invalid type for column \"" + column.name()
                                    + "\": " + e.getMessage());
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
