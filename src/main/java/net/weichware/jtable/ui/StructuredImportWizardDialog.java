package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.io.CsvAnalyzer;
import net.weichware.jtable.io.CsvColumnConfig;
import net.weichware.jtable.io.CsvField;
import net.weichware.jtable.io.CsvImportCancelledException;
import net.weichware.jtable.io.CsvTableNames;
import net.weichware.jtable.io.CsvTypeSpec;
import net.weichware.jtable.io.CsvValueConverter;
import net.weichware.jtable.io.ImportFormat;
import net.weichware.jtable.io.TabularAnalysis;
import net.weichware.jtable.io.TabularImportConfig;
import net.weichware.jtable.io.TabularImportService;
import net.weichware.jtable.io.XlsxImportSettingsStore;
import net.weichware.jtable.io.XlsxTableReader;

import net.weichware.jtable.ui.UiSizing;
import javax.swing.BorderFactory;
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
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Shared wizard for JSON array / NDJSON / XLSX import: preview, inferred/editable columns
 * with CSV-parity constraints, XLSX sheet picker, header toggle, target name, settings
 * presets/history for XLSX, progress/cancel and batching import.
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
            default -> show(parent, context, file, requested);
        }
    }

    /** Explicit structured import choice (never overridden by fixed-width filename patterns). */
    public static void show(Component parent, AppContext context, Path file, ImportFormat requested) {
        if (requested != ImportFormat.JSON && requested != ImportFormat.NDJSON && requested != ImportFormat.XLSX) {
            JOptionPane.showMessageDialog(parent, "Unsupported structured import format: " + file.getFileName(),
                    "Import", JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (requested == ImportFormat.XLSX) {
            XlsxImportWizardDialog.show(parent, context, file);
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
        private final JButton saveSettingsButton = new JButton("Save settings…");
        private final JButton loadSettingsButton = new JButton("Load settings…");
        private final ImportColumnTableModel columnModel = new ImportColumnTableModel();
        private final PreviewModel previewModel = new PreviewModel();
        private final JTable previewTable = new JTable(previewModel);
        private final JTable columnsTable = new JTable(columnModel);
        private final AtomicBoolean cancelRequested = new AtomicBoolean();
        private final Set<String> autoSuggestedSheets = new HashSet<>();
        private boolean updating;
        private boolean importing;
        private boolean analyzing;
        private long analysisRequestId;
        private final AtomicBoolean analysisCancelled = new AtomicBoolean();
        private AtomicBoolean analysisCancelledRef;
        private String currentSettingsName = "";
        private String lastAutoTarget = "";

        Wizard(Component parent, AppContext context, Path file, ImportFormat requestedFormat) {
            this.parent = parent;
            this.context = context;
            this.file = file;
            this.requestedFormat = requestedFormat;
            Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
            this.dialog = new JDialog(owner, "Import " + requestedFormat.displayName(),
                    JDialog.ModalityType.APPLICATION_MODAL);
            this.dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
            this.columnModel.setHintHandler(hintLabel::setText);
            this.columnModel.setPreviewCallbacks(previewModel::columnsChanged,
                    previewModel::fireTableDataChanged);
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
            AtomicBoolean loadCancelled = new AtomicBoolean();
            cancel.addActionListener(e -> {
                loadCancelled.set(true);
                cancel.setEnabled(false);
                bar.setString("Cancelling…");
            });
            JPanel panel = new JPanel(new BorderLayout(8, 8));
            panel.setBorder(UiSizing.emptyBorder(12, 12, 8, 12));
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
                    updating = true;
                    try {
                        for (String sheet : sheetNames) {
                            sheetCombo.addItem(sheet);
                        }
                    } finally {
                        updating = false;
                    }
                    buildUi();
                    loadAnalysis();
                    UiSizing.setWindowSize(dialog, 980, 680);
                    dialog.setLocationRelativeTo(parent);
                    if (requestedFormat == ImportFormat.XLSX) {
                        SwingUtilities.invokeLater(this::maybeSuggestSavedSettings);
                    }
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
            options.setBorder(UiSizing.emptyBorder(8, 8, 4, 8));
            java.awt.GridBagConstraints gc = new java.awt.GridBagConstraints();
            UiSizing.setInsets(gc, 2, 4, 2, 4);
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
                        reanalyze(null, null, true);
                    }
                });
                headerCheck.addActionListener(e -> {
                    if (!updating) {
                        reanalyze(headerCheck.isSelected(), null, false);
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
            UiSizing.setPreferredSize(columnsScroll, 900, 170);

            JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, previewScroll, columnsScroll);
            split.setResizeWeight(0.72);
            JPanel center = new JPanel(new BorderLayout());
            center.setBorder(UiSizing.emptyBorder(0, 8, 0, 8));
            center.add(split, BorderLayout.CENTER);

            progressBar.setStringPainted(true);
            progressBar.setString("0 rows");
            JPanel south = new JPanel(new BorderLayout(8, 4));
            south.setBorder(UiSizing.emptyBorder(6, 8, 8, 8));
            south.add(progressBar, BorderLayout.CENTER);
            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
            saveSettingsButton.setVisible(requestedFormat == ImportFormat.XLSX);
            loadSettingsButton.setVisible(requestedFormat == ImportFormat.XLSX);
            buttons.add(saveSettingsButton);
            buttons.add(loadSettingsButton);
            buttons.add(importButton);
            buttons.add(cancelButton);
            south.add(buttons, BorderLayout.EAST);

            dialog.add(options, BorderLayout.NORTH);
            dialog.add(center, BorderLayout.CENTER);
            dialog.add(south, BorderLayout.SOUTH);
            columnsTable.getModel().addTableModelListener(e -> previewModel.columnsChanged());
            saveSettingsButton.addActionListener(e -> saveSettings());
            loadSettingsButton.addActionListener(e -> loadNamedSettings());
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
                lastAutoTarget = suggestedTargetName();
                targetField.setText(lastAutoTarget);
            }
        }

        private String selectedSheetName() {
            if (requestedFormat != ImportFormat.XLSX) {
                return "";
            }
            Object selected = sheetCombo.getSelectedItem();
            return selected == null ? "" : selected.toString();
        }

        private String suggestedTargetName() {
            String base = CsvTableNames.sanitizeFileName(file);
            if (requestedFormat != ImportFormat.XLSX) {
                return base;
            }
            String sheet = selectedSheetName();
            return sheet.isBlank() ? base : CsvTableNames.sanitize(base + "_" + sheet);
        }

        private void updateAutoTargetForCurrentSheet() {
            if (requestedFormat != ImportFormat.XLSX) {
                return;
            }
            String current = targetField.getText().trim();
            if (current.isEmpty() || current.equals(lastAutoTarget)) {
                lastAutoTarget = suggestedTargetName();
                targetField.setText(lastAutoTarget);
            }
        }

        private void reanalyze(Boolean headerOverride, Runnable afterLoad, boolean suggestAfterLoad) {
            if (requestedFormat != ImportFormat.XLSX) {
                loadAnalysis();
                if (afterLoad != null) {
                    afterLoad.run();
                }
                return;
            }
            final int sheetIndex = Math.max(0, sheetCombo.getSelectedIndex());
            final long requestId = ++analysisRequestId;
            analysisCancelled.set(true);
            AtomicBoolean cancelThis = new AtomicBoolean();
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
                        if (afterLoad != null) {
                            afterLoad.run();
                        }
                        if (suggestAfterLoad) {
                            SwingUtilities.invokeLater(this::maybeSuggestSavedSettings);
                        }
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
            saveSettingsButton.setEnabled(!busy && !importing && requestedFormat == ImportFormat.XLSX);
            loadSettingsButton.setEnabled(!busy && !importing && requestedFormat == ImportFormat.XLSX);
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
                updateAutoTargetForCurrentSheet();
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
            columnsTable.getColumnModel().getColumn(1).setCellEditor(new SqlTypeCellEditor(false));
        }

        private XlsxImportSettingsStore.XlsxImportSettings currentSettings() {
            return new XlsxImportSettingsStore.XlsxImportSettings(headerCheck.isSelected(),
                    columnModel.columns(), targetField.getText().trim());
        }

        private void maybeSuggestSavedSettings() {
            if (requestedFormat != ImportFormat.XLSX || !dialog.isDisplayable() || analyzing) {
                return;
            }
            String sheet = selectedSheetName();
            if (sheet.isBlank() || !autoSuggestedSheets.add(sheet)) {
                return;
            }
            List<XlsxImportSettingsStore.Suggestion> suggestions =
                    XlsxImportSettingsStore.suggestions(context.settingsStore(), file, sheet);
            if (suggestions.isEmpty()) {
                return;
            }
            XlsxImportSettingsStore.Suggestion chosen = chooseHistorySettings(suggestions);
            if (chosen != null) {
                applyLoadedSettings(chosen.settings(), chosen.name());
            }
        }

        private XlsxImportSettingsStore.Suggestion chooseHistorySettings(
                List<XlsxImportSettingsStore.Suggestion> suggestions) {
            String[] labels = new String[suggestions.size()];
            for (int i = 0; i < suggestions.size(); i++) {
                XlsxImportSettingsStore.Suggestion entry = suggestions.get(i);
                String name = entry.name().isBlank() ? "" : " — " + entry.name();
                String reason = entry.fromHistory() ? "Previously applied" : "Filename match";
                if (!entry.matchedPatterns().isEmpty()) {
                    reason += " · " + String.join(", ", entry.matchedPatterns());
                }
                labels[i] = reason + name + " (" + entry.settings().columns().size() + " columns)";
            }
            JList<String> list = new JList<>(labels);
            list.setSelectedIndex(0);
            list.setVisibleRowCount(Math.min(8, labels.length));
            JPanel panel = new JPanel(new BorderLayout(0, 6));
            panel.add(new JLabel("Suggested settings for \"" + selectedSheetName()
                    + "\" in " + file.getFileName() + ":"), BorderLayout.NORTH);
            panel.add(new JScrollPane(list), BorderLayout.CENTER);
            int choice = JOptionPane.showOptionDialog(dialog, panel, "Apply suggested import settings?",
                    JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null,
                    new Object[]{"Apply", "Skip"}, "Apply");
            if (choice != 0 || list.getSelectedIndex() < 0) {
                return null;
            }
            return suggestions.get(list.getSelectedIndex());
        }

        private boolean applyLoadedSettings(XlsxImportSettingsStore.XlsxImportSettings settings, String name) {
            if (settings.columns().size() != analysis.columns().size()) {
                JOptionPane.showMessageDialog(dialog,
                        "Saved settings have " + settings.columns().size() + " column(s) but this sheet has "
                                + analysis.columns().size() + "; settings were not applied.",
                        "Import settings", JOptionPane.WARNING_MESSAGE);
                return false;
            }
            Runnable apply = () -> {
                if (settings.columns().size() != analysis.columns().size()) {
                    return;
                }
                columnModel.setColumns(settings.columns());
                previewModel.setData(analysis.previewRows(), columnModel.columns());
                previewTable.getTableHeader().revalidate();
                rebuildColumnEditors();
                String target = settings.targetTableName().trim();
                if (!target.isEmpty()) {
                    targetField.setText(target);
                    lastAutoTarget = target;
                }
                currentSettingsName = name == null ? "" : name;
                hintLabel.setText("Applied import settings"
                        + (currentSettingsName.isBlank() ? "" : " \"" + currentSettingsName + "\""));
            };
            updating = true;
            try {
                headerCheck.setSelected(settings.hasHeader());
            } finally {
                updating = false;
            }
            if (analysis.hasHeader() != settings.hasHeader()) {
                reanalyze(settings.hasHeader(), apply, false);
            } else {
                apply.run();
            }
            return true;
        }

        private void saveSettings() {
            if (columnsTable.isEditing()) {
                columnsTable.getCellEditor().stopCellEditing();
            }
            TabularImportConfig config;
            try {
                List<String> errors = columnModel.validationErrors();
                if (!errors.isEmpty()) {
                    throw new IllegalArgumentException(String.join("\n", errors));
                }
                config = new TabularImportConfig(file, analysis.format(), Math.max(0, sheetCombo.getSelectedIndex()),
                        headerCheck.isSelected(), columnModel.columns(), targetField.getText().trim());
                TabularImportService.validateConfig(null, config);
            } catch (RuntimeException e) {
                JOptionPane.showMessageDialog(dialog, e.getMessage(), "Cannot save import settings",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }
            Object input = JOptionPane.showInputDialog(dialog, "Settings name:", "Save import settings",
                    JOptionPane.QUESTION_MESSAGE, null, null, currentSettingsName);
            if (input == null) {
                return;
            }
            String name = input.toString().trim();
            if (name.isEmpty()) {
                JOptionPane.showMessageDialog(dialog, "Enter a name for the settings.",
                        "Save import settings", JOptionPane.WARNING_MESSAGE);
                return;
            }
            if (XlsxImportSettingsStore.findPreset(context.settingsStore(), name).isPresent()) {
                int overwrite = JOptionPane.showConfirmDialog(dialog,
                        "Settings named \"" + name + "\" already exist. Replace them?",
                        "Save import settings", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
                if (overwrite != JOptionPane.YES_OPTION) {
                    return;
                }
            }
            List<String> initialPatterns = XlsxImportSettingsStore.findPreset(context.settingsStore(), name)
                    .map(XlsxImportSettingsStore.SavedPreset::filePatterns).orElse(List.of());
            java.util.Optional<List<String>> patterns = ImportPatternsPrompt.prompt(dialog, initialPatterns,
                    file.getFileName() == null ? null : file.getFileName().toString());
            if (patterns.isEmpty()) {
                return;
            }
            try {
                XlsxImportSettingsStore.savePreset(context.settingsStore(), name, patterns.get(),
                        new XlsxImportSettingsStore.XlsxImportSettings(config.hasHeader(), config.columns(),
                                config.targetTableName()));
                currentSettingsName = name;
                hintLabel.setText("Saved import settings \"" + name + "\"");
            } catch (RuntimeException e) {
                JOptionPane.showMessageDialog(dialog, e.getMessage(), "Could not save import settings",
                        JOptionPane.WARNING_MESSAGE);
            }
        }

        private void loadNamedSettings() {
            List<XlsxImportSettingsStore.SavedPreset> presets =
                    XlsxImportSettingsStore.listPresets(context.settingsStore());
            if (presets.isEmpty()) {
                JOptionPane.showMessageDialog(dialog, "No named XLSX import settings have been saved yet.",
                        "Load import settings", JOptionPane.INFORMATION_MESSAGE);
                return;
            }
            String[] labels = presets.stream().map(XlsxImportSettingsStore.SavedPreset::name)
                    .toArray(String[]::new);
            JList<String> list = new JList<>(labels);
            list.setSelectedIndex(0);
            list.setVisibleRowCount(Math.min(10, labels.length));
            JPanel panel = new JPanel(new BorderLayout(0, 6));
            panel.add(new JLabel("Choose saved XLSX import settings to apply to this sheet:"), BorderLayout.NORTH);
            panel.add(new JScrollPane(list), BorderLayout.CENTER);
            int choice = JOptionPane.showOptionDialog(dialog, panel, "Load import settings",
                    JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null,
                    new Object[]{"Apply", "Cancel"}, "Apply");
            if (choice != 0 || list.getSelectedIndex() < 0) {
                return;
            }
            XlsxImportSettingsStore.SavedPreset chosen = presets.get(list.getSelectedIndex());
            applyLoadedSettings(chosen.settings(), chosen.name());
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
                if (requestedFormat == ImportFormat.XLSX) {
                    XlsxImportSettingsStore.recordApplied(context.settingsStore(), file, selectedSheetName(),
                            currentSettingsName, new XlsxImportSettingsStore.XlsxImportSettings(
                                    config.hasHeader(), config.columns(), config.targetTableName()));
                }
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
            saveSettingsButton.setEnabled(enabled && requestedFormat == ImportFormat.XLSX);
            loadSettingsButton.setEnabled(enabled && requestedFormat == ImportFormat.XLSX);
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
