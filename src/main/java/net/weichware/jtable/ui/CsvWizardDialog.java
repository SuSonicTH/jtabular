package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.io.CsvAnalysis;
import net.weichware.jtable.io.CsvAnalyzer;
import net.weichware.jtable.io.CsvColumnConfig;
import net.weichware.jtable.io.CsvField;
import net.weichware.jtable.io.CsvHeaders;
import net.weichware.jtable.io.CsvImportConfig;
import net.weichware.jtable.io.CsvImportService;
import net.weichware.jtable.io.CsvImportSettingsStore;
import net.weichware.jtable.io.CsvNumberFormat;
import net.weichware.jtable.io.CsvTableNames;
import net.weichware.jtable.io.CsvTypeSpec;
import net.weichware.jtable.io.CsvValueConverter;

import net.weichware.jtable.ui.Dialogs;
import net.weichware.jtable.ui.DialogButtons;
import net.weichware.jtable.ui.ThemeColors;
import net.weichware.jtable.ui.UiSizing;
import javax.swing.BorderFactory;
import javax.swing.DefaultCellEditor;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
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
 * CSV/TSV import wizard: encoding/delimiter/quote/header options, 500-row preview,
 * editable headers/types/format patterns, target table name, progress/cancel and
 * all-or-nothing import via {@link CsvImportService}.
 */
public final class CsvWizardDialog {

    private static final String[] CHARSETS = {"UTF-8", "UTF-16", "UTF-16LE", "UTF-16BE", "UTF-32LE",
            "UTF-32BE", "ISO-8859-1", "windows-1252"};
    private static final String[] DELIMITER_LABELS = {"Comma (,)", "Semicolon (;)", "Tab (\\t)", "Pipe (|)",
            "Custom…"};
    private static final String[] QUOTE_LABELS = {"Double quote (\")", "Single quote (')"};
    private static final String[] DECIMAL_SEPARATOR_LABELS = {"Dot (.)", "Comma (,)"};
    private static final String[] THOUSANDS_SEPARATOR_LABELS = {"None", "Comma (,)", "Dot (.)", "Space"};

    private CsvWizardDialog() {
    }

    public static void show(Component parent, AppContext context, Path file) {
        CsvAnalysis initial;
        try {
            initial = CsvAnalyzer.analyze(file);
        } catch (IOException | RuntimeException e) {
            Dialogs.showError(parent, "CSV Import", "Could not read CSV file: " + e.getMessage());
            return;
        }
        CsvImportSettingsStore.Suggestion previous =
                chooseHistorySettings(parent, file, CsvImportSettingsStore.suggestions(context.settingsStore(), file));
        new Wizard(parent, context, initial, previous == null ? null : previous.settings(),
                previous == null ? "" : previous.name()).show();
    }

    private static CsvImportSettingsStore.Suggestion chooseHistorySettings(
            Component parent, Path file, List<CsvImportSettingsStore.Suggestion> suggestions) {
        if (suggestions == null || suggestions.isEmpty()) {
            return null;
        }
        String[] labels = new String[suggestions.size()];
        java.time.format.DateTimeFormatter formatter = java.time.format.DateTimeFormatter
                .ofPattern("yyyy-MM-dd HH:mm").withZone(java.time.ZoneId.systemDefault());
        for (int i = 0; i < suggestions.size(); i++) {
            CsvImportSettingsStore.Suggestion entry = suggestions.get(i);
            String name = entry.name().isBlank() ? "" : " — " + entry.name();
            String reason = entry.fromHistory() ? "Previously applied" : "Filename match";
            if (!entry.matchedPatterns().isEmpty()) {
                reason += " · " + String.join(", ", entry.matchedPatterns());
            }
            labels[i] = reason + name + " (" + entry.settings().columns().size() + " columns)";
        }
        java.util.Optional<String> chosen = Dialogs.chooseFromList(parent, "Apply Suggested Import Settings",
                "Suggested settings for " + file.getFileName() + ":", List.of(labels), 0, "Apply");
        if (chosen.isEmpty()) {
            return null;
        }
        int index = List.of(labels).indexOf(chosen.get());
        return index < 0 ? null : suggestions.get(index);
    }

    private static final class Wizard {
        private final Component parent;
        private final AppContext context;
        private CsvAnalysis analysis;
        private final CsvImportConfig savedSettings;
        private final JDialog dialog;
        private final JComboBox<String> charsetCombo = new JComboBox<>(charsetItems());
        private final JComboBox<String> delimiterCombo = new JComboBox<>(DELIMITER_LABELS);
        private final JTextField customDelimiterField = new JTextField(2);
        private final JComboBox<String> quoteCombo = new JComboBox<>(QUOTE_LABELS);
        private final JCheckBox backslashCheck = new JCheckBox("Backslash escapes");
        private final JCheckBox headerCheck = new JCheckBox("First row is header");
        private final JCheckBox trimHeaderCheck = new JCheckBox("Trim header", true);
        private final JCheckBox trimColumnsCheck = new JCheckBox("Trim columns");
        private final JCheckBox uppercaseSnakeCheck = new JCheckBox("Uppercase snake");
        private final JComboBox<String> decimalCombo = new JComboBox<>(DECIMAL_SEPARATOR_LABELS);
        private final JComboBox<String> thousandsCombo = new JComboBox<>(THOUSANDS_SEPARATOR_LABELS);
        private final JCheckBox appendCheck = new JCheckBox("Append to existing table");
        private String lastAutoTarget = "";
        private final JComboBox<String> appendTableCombo = new JComboBox<>();
        private final JTextField targetField = new JTextField(22);
        private List<String> targetTableColumns = List.of();
        private final JLabel fileLabel = new JLabel();
        private final JTextArea hintLabel = new JTextArea(" ");
        private final JProgressBar progressBar = new JProgressBar();
        private final JButton importButton = new JButton("Import");
        private final JButton cancelButton = new JButton("Cancel");
        private final JButton saveSettingsButton = new JButton("Save settings…");
        private final JButton loadSettingsButton = new JButton("Load settings…");
        private String currentSettingsName;
        private final ImportColumnTableModel columnModel = new ImportColumnTableModel();
        private final PreviewModel previewModel = new PreviewModel();
        private final JTable previewTable = new JTable(previewModel);
        private final JTable columnsTable = new JTable(columnModel);
        private final AtomicBoolean cancelRequested = new AtomicBoolean();
        private boolean updating = false;
        private boolean importing = false;
        private javax.swing.Timer charsetDebounceTimer;

        Wizard(Component parent, AppContext context, CsvAnalysis analysis, CsvImportConfig savedSettings,
               String initialSettingsName) {
            this.parent = parent;
            this.context = context;
            this.analysis = analysis;
            this.savedSettings = savedSettings;
            this.currentSettingsName = initialSettingsName == null ? "" : initialSettingsName;
            this.dialog = Dialogs.modal(parent, "Import CSV / TSV");
            this.dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
            this.thousandsCombo.setSelectedIndex(1); // English default: comma grouping
            this.columnModel.setHintHandler(hintLabel::setText);
            this.columnModel.setPreviewCallbacks(previewModel::columnsChanged,
                    previewModel::fireTableDataChanged);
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
            if (savedSettings != null) {
                applySavedOptions(savedSettings);
            }
            populateAppendTables();
            if (savedSettings != null) {
                restoreSavedAppendTarget(savedSettings);
            }
            rebuildColumnEditors();
            columnsTable.getModel().addTableModelListener(e -> previewModel.columnsChanged());
            if (savedSettings != null) {
                reanalyzeFromOptions(savedSettings.hasHeader());
                applySavedColumns(savedSettings);
            } else {
                loadAnalysisIntoUi();
            }
            hintLabel.setEditable(false);
            hintLabel.setOpaque(false);
            hintLabel.setLineWrap(true);
            hintLabel.setWrapStyleWord(true);
            hintLabel.setForeground(ThemeColors.mutedForeground());
            hintLabel.setBorder(null);
            Runnable escapeOrClose = () -> {
                if (importing) {
                    cancelRequested.set(true);
                    hintLabel.setText("Cancelling import…");
                    cancelButton.setEnabled(false);
                } else {
                    dialog.dispose();
                }
            };
            ImportDialogShell.configureDialog(dialog, importButton, escapeOrClose, targetField);
            dialog.setLocationRelativeTo(parent);
            dialog.addWindowListener(new java.awt.event.WindowAdapter() {
                @Override
                public void windowClosing(java.awt.event.WindowEvent e) {
                    escapeOrClose.run();
                }

                @Override
                public void windowClosed(java.awt.event.WindowEvent e) {
                    stopCharsetDebounce();
                }
            });
            if (!java.awt.GraphicsEnvironment.isHeadless()) {
                dialog.setVisible(true);
            }
        }

        private JPanel buildOptions() {
            fileLabel.setText("File: " + analysis.file().getFileName());
            backslashCheck.setToolTipText("Treat backslash as an escape character inside quoted fields");
            headerCheck.setToolTipText("Treat the first row as column names rather than data");
            trimHeaderCheck.setToolTipText("Trim leading and trailing whitespace from header names");
            trimColumnsCheck.setToolTipText("Trim leading and trailing whitespace from imported cell values");
            uppercaseSnakeCheck.setToolTipText(
                    "Convert table and column names to UPPERCASE and replace spaces with underscores");
            decimalCombo.setToolTipText("Separator before the fractional digits in numeric columns");
            thousandsCombo.setToolTipText("Optional digit-grouping separator (must differ from the decimal separator)");

            FormLayout formatForm = new FormLayout();
            formatForm.setBorder(UiSizing.emptyBorder(6, 8, 6, 8));
            formatForm.addRow("charset", "Encoding:", charsetCombo, null);
            JPanel delimPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, UiSizing.px(3), 0));
            delimPanel.add(delimiterCombo);
            delimPanel.add(customDelimiterField);
            formatForm.addRow("delimiter", "Delimiter:", delimPanel, null);
            formatForm.addRow("quote", "Quote:", quoteCombo, null);
            formatForm.addRow("decimal", "Decimal separator:", decimalCombo, null);
            formatForm.addRow("thousands", "Thousands separator:", thousandsCombo, null);
            formatForm.addFullRow(backslashCheck);

            FormLayout targetForm = new FormLayout();
            targetForm.setBorder(UiSizing.emptyBorder(6, 8, 6, 8));
            targetForm.addFullRow(headerCheck);
            targetForm.addFullRow(trimHeaderCheck);
            targetForm.addFullRow(trimColumnsCheck);
            targetForm.addFullRow(uppercaseSnakeCheck);
            targetForm.addRow("target", "Target table:", targetField, null);
            JPanel appendPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, UiSizing.px(4), 0));
            appendPanel.add(appendCheck);
            appendPanel.add(appendTableCombo);
            targetForm.addRow("append", "Existing table:", appendPanel,
                    "Choose an existing table to append rows to instead of creating a new table.");

            JPanel left = new JPanel(new BorderLayout());
            left.setBorder(BorderFactory.createTitledBorder("Format options"));
            left.add(formatForm, BorderLayout.CENTER);
            JPanel right = new JPanel(new BorderLayout());
            right.setBorder(BorderFactory.createTitledBorder("Data and target"));
            right.add(targetForm, BorderLayout.CENTER);
            JPanel columns = new JPanel(new java.awt.GridLayout(1, 2, UiSizing.px(8), 0));
            columns.add(left);
            columns.add(right);

            JPanel header = new JPanel(new BorderLayout(UiSizing.px(8), 0));
            header.setBorder(UiSizing.emptyBorder(6, 8, 0, 8));
            header.add(fileLabel, BorderLayout.WEST);
            JScrollPane hintScroll = new JScrollPane(hintLabel);
            hintScroll.setBorder(null);
            hintScroll.setPreferredSize(UiSizing.logicalDimension(UiSizing.px(320), UiSizing.px(36)));
            header.add(hintScroll, BorderLayout.CENTER);

            JPanel panel = new JPanel(new BorderLayout());
            panel.setBorder(UiSizing.emptyBorder(4, 6, 2, 6));
            panel.add(header, BorderLayout.NORTH);
            panel.add(columns, BorderLayout.CENTER);

            appendCheck.addActionListener(e -> {
                if (!updating) {
                    updateAppendMode();
                }
            });
            appendTableCombo.addActionListener(e -> {
                if (!updating) {
                    loadAppendTargetColumns();
                }
            });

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
            trimHeaderCheck.addActionListener(e -> {
                if (!updating) {
                    reanalyzeFromOptions(null);
                }
            });
            trimColumnsCheck.addActionListener(e -> {
                if (!updating) {
                    reanalyzeFromOptions(null);
                }
            });
            uppercaseSnakeCheck.addActionListener(e -> {
                if (!updating) {
                    refreshTargetForNameOptions();
                    reanalyzeFromOptions(null);
                }
            });
            decimalCombo.addActionListener(e -> {
                if (!updating) {
                    reanalyzeFromOptions(null);
                }
            });
            thousandsCombo.addActionListener(e -> {
                if (!updating) {
                    reanalyzeFromOptions(null);
                }
            });
            DialogButtons.MnemonicAllocator mnemonics = new DialogButtons.MnemonicAllocator();
            mnemonics.assign(backslashCheck);
            mnemonics.assign(headerCheck);
            mnemonics.assign(trimHeaderCheck);
            mnemonics.assign(trimColumnsCheck);
            mnemonics.assign(uppercaseSnakeCheck);
            mnemonics.assign(appendCheck);
            return panel;
        }

        private JPanel buildTables() {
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
            if (columnsTable.getColumnCount() > 6) {
                UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(6), 140);
            }
            columnsTable.getColumnModel().getColumn(1).setCellEditor(new SqlTypeCellEditor(false));
            JScrollPane columnsScroll = new JScrollPane(columnsTable);
            columnsScroll.setBorder(BorderFactory.createTitledBorder(
                    "Column names / types / constraints / optional date-time pattern"));
            UiSizing.setPreferredSize(columnsScroll, 900, 170);

            JSplitPane split = ImportDialogShell.previewMappingSplit(previewScroll, columnsScroll, 0.68);
            JPanel panel = new JPanel(new BorderLayout());
            panel.setBorder(UiSizing.emptyBorder(0, 8, 0, 8));
            panel.add(split, BorderLayout.CENTER);
            return panel;
        }

        private JPanel buildSouth() {
            progressBar.setStringPainted(true);
            progressBar.setString("0 rows");
            progressBar.getAccessibleContext().setAccessibleName("Import progress");
            JPanel panel = ImportDialogShell.footer(progressBar,
                    ImportDialogShell.settingsActions(saveSettingsButton, loadSettingsButton),
                    importButton, cancelButton);
            saveSettingsButton.addActionListener(e -> saveCurrentSettings());
            loadSettingsButton.addActionListener(e -> loadNamedSettings());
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

        private void populateAppendTables() {
            updating = true;
            try {
                appendTableCombo.removeAllItems();
                try {
                    for (net.weichware.jtable.model.TableRef ref : context.workspace().listTables()) {
                        if ("PUBLIC".equals(ref.schema())) {
                            appendTableCombo.addItem(ref.name());
                        }
                    }
                } catch (RuntimeException ignored) {
                    // workspace may be busy/closed; append remains empty
                }
                appendTableCombo.setEnabled(false);
                updateAppendMode();
            } finally {
                updating = false;
            }
        }

        private void updateAppendMode() {
            boolean append = appendCheck.isSelected();
            appendTableCombo.setEnabled(append && !importing);
            targetField.setEnabled(!append && !importing);
            if (append) {
                loadAppendTargetColumns();
            } else {
                columnModel.setAppendMode(false);
                columnModel.setTargetColumns(List.of());
                rebuildColumnEditors();
            }
        }

        private void loadAppendTargetColumns() {
            if (!appendCheck.isSelected()) {
                return;
            }
            Object selected = appendTableCombo.getSelectedItem();
            if (selected == null) {
                targetTableColumns = List.of();
                columnModel.setTargetColumns(List.of());
            } else {
                try {
                    targetTableColumns = context.workspace()
                            .loadTable(new net.weichware.jtable.model.TableRef("PUBLIC", selected.toString()))
                            .columns().stream().map(c -> c.name()).toList();
                } catch (RuntimeException e) {
                    targetTableColumns = List.of();
                    hintLabel.setText("Could not load target table columns: " + e.getMessage());
                }
                columnModel.setAppendMode(true);
                columnModel.setTargetColumns(targetTableColumns);
            }
            rebuildColumnEditors();
        }

        private CsvNumberFormat numberFormatFromUi() {
            char decimal = decimalCombo.getSelectedIndex() == 1 ? ',' : '.';
            char thousands = switch (thousandsCombo.getSelectedIndex()) {
                case 1 -> ',';
                case 2 -> '.';
                case 3 -> ' ';
                default -> CsvNumberFormat.NO_THOUSANDS_SEPARATOR;
            };
            return new CsvNumberFormat(decimal, thousands);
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
                    lastAutoTarget = suggestedTargetName();
                    targetField.setText(lastAutoTarget);
                }
            } finally {
                updating = false;
            }
        }

        private void applySavedOptions(CsvImportConfig saved) {
            updating = true;
            try {
                String charsetName = saved.charset().name();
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
                int delimIndex = switch (saved.delimiter()) {
                    case ',' -> 0;
                    case ';' -> 1;
                    case '\t' -> 2;
                    case '|' -> 3;
                    default -> 4;
                };
                delimiterCombo.setSelectedIndex(delimIndex);
                customDelimiterField.setText(delimIndex == 4 ? String.valueOf(saved.delimiter()) : "");
                quoteCombo.setSelectedIndex(saved.quote() == '\'' ? 1 : 0);
                backslashCheck.setSelected(saved.backslashEscape());
                headerCheck.setSelected(saved.hasHeader());
                trimHeaderCheck.setSelected(saved.trimHeader());
                trimColumnsCheck.setSelected(saved.trimColumns());
                uppercaseSnakeCheck.setSelected(saved.uppercaseSnake());
                decimalCombo.setSelectedIndex(saved.numberFormat().decimalSeparator() == ',' ? 1 : 0);
                thousandsCombo.setSelectedIndex(switch (saved.numberFormat().thousandsSeparator()) {
                    case ',' -> 1;
                    case '.' -> 2;
                    case ' ' -> 3;
                    default -> 0;
                });
                targetField.setText(saved.targetTableName());
                appendCheck.setSelected(saved.append());
                customDelimiterField.setEnabled(delimIndex == 4);
            } finally {
                updating = false;
            }
        }

        private void restoreSavedAppendTarget(CsvImportConfig saved) {
            if (!saved.append()) {
                updateAppendMode();
                return;
            }
            String target = saved.targetTableName();
            boolean found = false;
            updating = true;
            try {
                for (int i = 0; i < appendTableCombo.getItemCount(); i++) {
                    if (appendTableCombo.getItemAt(i).equalsIgnoreCase(target)) {
                        appendTableCombo.setSelectedIndex(i);
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    // The previously used target no longer exists; fall back to creating a table.
                    appendCheck.setSelected(false);
                    targetField.setText(target);
                }
            } finally {
                updating = false;
            }
            if (found) {
                loadAppendTargetColumns();
            } else {
                updateAppendMode();
            }
        }

        private void applySavedColumns(CsvImportConfig saved) {
            if (saved.columns().size() != columnModel.getRowCount()) {
                return;
            }
            columnModel.setColumns(saved.columns());
            if (saved.append()) {
                columnModel.setTargetMappings(saved.targetColumns());
            }
            previewModel.setData(analysis.previewRows(), columnModel.columns());
            previewTable.getTableHeader().revalidate();
            rebuildColumnEditors();
        }

        private String suggestedTargetName() {
            String name = CsvTableNames.sanitizeFileName(analysis.file());
            return uppercaseSnakeCheck.isSelected() ? CsvHeaders.toUpperSnake(name) : name;
        }

        private void refreshTargetForNameOptions() {
            String current = targetField.getText().trim();
            String rawAuto = CsvTableNames.sanitizeFileName(analysis.file());
            if (current.isEmpty() || current.equals(lastAutoTarget) || current.equals(rawAuto)) {
                lastAutoTarget = suggestedTargetName();
                targetField.setText(lastAutoTarget);
            } else if (uppercaseSnakeCheck.isSelected()) {
                lastAutoTarget = "";
                targetField.setText(CsvHeaders.toUpperSnake(current));
            }
        }

        private void updateCustomDelimiterEnabled() {
            customDelimiterField.setEnabled(delimiterCombo.getSelectedIndex() == 4);
        }

        private void loadAnalysisIntoUi() {
            loadAnalysisIntoUi(analysis.columns());
        }

        private void loadAnalysisIntoUi(List<CsvColumnConfig> columns) {
            columnModel.setColumns(columns);
            previewModel.setTrimColumns(trimColumnsCheck.isSelected());
            previewModel.setData(analysis.previewRows(), columnModel.columns());
            previewTable.getTableHeader().revalidate();
            rebuildColumnEditors();
        }

        private void rebuildColumnEditors() {
            if (columnsTable.getColumnCount() < 2) {
                return;
            }
            columnsTable.getColumnModel().getColumn(1).setCellEditor(new SqlTypeCellEditor(false));
            if (columnsTable.getColumnCount() > 6) {
                Set<String> targets = new LinkedHashSet<>();
                targets.add("(skip)");
                targets.addAll(targetTableColumns);
                JComboBox<String> targetCombo = new JComboBox<>(targets.toArray(new String[0]));
                columnsTable.getColumnModel().getColumn(6).setCellEditor(new DefaultCellEditor(targetCombo));
            }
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
            CsvNumberFormat numberFormat;
            try {
                numberFormat = numberFormatFromUi();
            } catch (IllegalArgumentException e) {
                hintLabel.setText(e.getMessage());
                return;
            }
            CsvAnalysis previousAnalysis = analysis;
            List<CsvColumnConfig> previousColumns = columnModel.columns();
            try {
                CsvAnalysis updated = CsvAnalyzer.reanalyze(analysis, charset, delimiter, quote, backslash,
                        override, trimHeaderCheck.isSelected(), trimColumnsCheck.isSelected(),
                        uppercaseSnakeCheck.isSelected(), numberFormat);
                List<CsvColumnConfig> merged = mergePreservingEdits(previousAnalysis, previousColumns,
                        updated.columns());
                analysis = updated;
                updating = true;
                try {
                    headerCheck.setSelected(updated.hasHeader());
                } finally {
                    updating = false;
                }
                previewModel.setNumberFormat(numberFormat);
                loadAnalysisIntoUi(merged);
                hintLabel.setText("Detected: " + updated.charsetReason() + ", "
                        + (updated.hasHeader() ? "header row" : "no header"));
            } catch (IOException | RuntimeException e) {
                hintLabel.setText("Could not re-read CSV: " + e.getMessage());
            }
        }

        private static List<CsvColumnConfig> mergePreservingEdits(CsvAnalysis previousAnalysis,
                                                                 List<CsvColumnConfig> previousColumns,
                                                                 List<CsvColumnConfig> inferred) {
            if (previousColumns.size() != inferred.size()
                    || previousAnalysis.columns().size() != previousColumns.size()) {
                return inferred;
            }
            List<CsvColumnConfig> merged = new ArrayList<>(inferred.size());
            for (int i = 0; i < inferred.size(); i++) {
                CsvColumnConfig old = previousColumns.get(i);
                CsvColumnConfig oldInferred = previousAnalysis.columns().get(i);
                merged.add(old.equals(oldInferred) ? inferred.get(i) : old);
            }
            return merged;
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
            boolean append = appendCheck.isSelected();
            String targetName;
            List<String> mapping = List.of();
            if (append) {
                Object selected = appendTableCombo.getSelectedItem();
                if (selected == null) {
                    throw new IllegalArgumentException("Choose an existing table to append to");
                }
                targetName = selected.toString();
                mapping = columnModel.targetColumns();
            } else {
                targetName = targetField.getText().trim();
            }
            return new CsvImportConfig(analysis.file(), charset, delimiter, quote,
                    backslashCheck.isSelected(), headerCheck.isSelected(), columnModel.columns(),
                    targetName, append, mapping,
                    trimHeaderCheck.isSelected(), trimColumnsCheck.isSelected(),
                    uppercaseSnakeCheck.isSelected(), numberFormatFromUi());
        }

        private void applyLoadedSettings(CsvImportConfig saved) {
            applySavedOptions(saved);
            restoreSavedAppendTarget(saved);
            reanalyzeFromOptions(saved.hasHeader());
            applySavedColumns(saved);
        }

        private void saveCurrentSettings() {
            CsvImportConfig config;
            try {
                config = buildConfig();
                CsvImportService.validateConfig(null, config);
            } catch (RuntimeException e) {
                showHintError(e.getMessage());
                return;
            }
            java.util.Optional<String> input = Dialogs.promptText(dialog, "Save Import Settings",
                    "Settings name:", currentSettingsName, value -> value.isBlank()
                            ? "Enter a name for the settings." : null);
            if (input.isEmpty()) {
                return;
            }
            String name = input.get();
            if (CsvImportSettingsStore.findPreset(context.settingsStore(), name).isPresent()) {
                if (!Dialogs.confirmDestructive(dialog, "Replace Import Settings",
                        "Settings named \"" + name + "\" already exist. Replace them?", "Replace")) {
                    return;
                }
            }
            List<String> initialPatterns = CsvImportSettingsStore.findPreset(context.settingsStore(), name)
                    .map(CsvImportSettingsStore.SavedPreset::filePatterns).orElse(List.of());
            java.util.Optional<List<String>> patterns = ImportPatternsPrompt.prompt(dialog, initialPatterns,
                    config.file().getFileName() == null ? null : config.file().getFileName().toString());
            if (patterns.isEmpty()) {
                return;
            }
            try {
                CsvImportSettingsStore.savePreset(context.settingsStore(), name, patterns.get(), config);
                currentSettingsName = name;
                showHintInfo("Saved import settings \"" + name + "\"");
            } catch (RuntimeException e) {
                showHintError(e.getMessage());
            }
        }

        private void loadNamedSettings() {
            List<CsvImportSettingsStore.SavedPreset> presets =
                    CsvImportSettingsStore.listPresets(context.settingsStore());
            if (presets.isEmpty()) {
                Dialogs.showMessage(dialog, "Load Import Settings",
                        "No named import settings have been saved yet.");
                return;
            }
            List<String> names = presets.stream().map(CsvImportSettingsStore.SavedPreset::name).toList();
            java.util.Optional<String> choice = Dialogs.chooseFromList(dialog, "Load Import Settings",
                    "Choose saved import settings to apply to this file:", names, 0, "Apply");
            if (choice.isEmpty()) {
                return;
            }
            CsvImportSettingsStore.SavedPreset chosen = presets.stream()
                    .filter(p -> p.name().equals(choice.get())).findFirst().orElse(null);
            if (chosen == null) {
                return;
            }
            CsvImportConfig p = chosen.settings();
            CsvImportConfig withFile = new CsvImportConfig(analysis.file(), p.charset(), p.delimiter(),
                    p.quote(), p.backslashEscape(), p.hasHeader(), p.columns(), p.targetTableName(),
                    p.append(), p.targetColumns(), p.trimHeader(), p.trimColumns(), p.uppercaseSnake(),
                    p.numberFormat());
            applyLoadedSettings(withFile);
            currentSettingsName = chosen.name();
            showHintInfo("Loaded import settings \"" + chosen.name() + "\"");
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
                CsvImportSettingsStore.recordApplied(context.settingsStore(), config.file(),
                        currentSettingsName, config);
            } catch (RuntimeException e) {
                showHintError(e.getMessage());
                if (columnsTable.isEnabled()) {
                    Dialogs.focusComponent(columnsTable);
                }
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
                boolean cancelled = error != null && error.toLowerCase().contains("cancel");
                hintLabel.setForeground(cancelled ? ThemeColors.mutedForeground() : ThemeColors.errorForeground());
                hintLabel.setText(cancelled ? "Import cancelled; no table was created"
                        : "Import failed; no table was created — " + error);
                if (cancelled) {
                    Dialogs.showMessage(dialog, "Import Cancelled", error);
                } else {
                    Dialogs.showError(dialog, "Import Failed", error);
                }
            });
        }

        private void showHintError(String message) {
            hintLabel.setForeground(ThemeColors.errorForeground());
            hintLabel.setText(message == null ? "" : message);
        }

        private void showHintInfo(String message) {
            hintLabel.setForeground(ThemeColors.mutedForeground());
            hintLabel.setText(message == null ? "" : message);
        }

        private void setControlsEnabled(boolean enabled) {
            charsetCombo.setEnabled(enabled);
            delimiterCombo.setEnabled(enabled);
            customDelimiterField.setEnabled(enabled && delimiterCombo.getSelectedIndex() == 4);
            quoteCombo.setEnabled(enabled);
            backslashCheck.setEnabled(enabled);
            headerCheck.setEnabled(enabled);
            trimHeaderCheck.setEnabled(enabled);
            trimColumnsCheck.setEnabled(enabled);
            uppercaseSnakeCheck.setEnabled(enabled);
            decimalCombo.setEnabled(enabled);
            thousandsCombo.setEnabled(enabled);
            saveSettingsButton.setEnabled(enabled);
            loadSettingsButton.setEnabled(enabled);
            targetField.setEnabled(enabled && !appendCheck.isSelected());
            appendCheck.setEnabled(enabled);
            appendTableCombo.setEnabled(enabled && appendCheck.isSelected());
            columnsTable.setEnabled(enabled);
            importButton.setEnabled(enabled);
        }

        private final class PreviewModel extends AbstractTableModel {
            private List<List<CsvField>> rows = List.of();
            private List<CsvColumnConfig> columns = List.of();
            private boolean trimColumns;
            private CsvNumberFormat numberFormat = CsvNumberFormat.defaults();

            void setNumberFormat(CsvNumberFormat numberFormat) {
                this.numberFormat = numberFormat == null ? CsvNumberFormat.defaults() : numberFormat;
                fireTableDataChanged();
            }

            void setTrimColumns(boolean trimColumns) {
                if (this.trimColumns != trimColumns) {
                    this.trimColumns = trimColumns;
                    fireTableDataChanged();
                }
            }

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
                if (trimColumns) {
                    field = new CsvField(field.value().trim(), field.quoted());
                }
                return CsvValueConverter.previewText(field, columns.get(columnIndex), numberFormat);
            }

            @Override
            public boolean isCellEditable(int rowIndex, int columnIndex) {
                return false;
            }
        }
    }
}
