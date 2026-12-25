package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.io.CsvAnalyzer;
import net.weichware.jtable.io.CsvColumnConfig;
import net.weichware.jtable.io.CsvField;
import net.weichware.jtable.io.CsvImportCancelledException;
import net.weichware.jtable.io.CsvImportService;
import net.weichware.jtable.io.CsvValueConverter;
import net.weichware.jtable.io.ImportFormat;
import net.weichware.jtable.io.TabularAnalysis;
import net.weichware.jtable.io.TabularImportConfig;
import net.weichware.jtable.io.TabularImportService;
import net.weichware.jtable.io.XlsxImportSettingsStore;
import net.weichware.jtable.io.XlsxTableReader;
import net.weichware.jtable.model.TableRef;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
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
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Multi-sheet XLSX import wizard: left sheet checklist/target table names with lazy
 * background analysis, detail preview/columns/header/target for the selected sheet,
 * per-sheet settings presets/history and all-or-nothing batch import progress.
 */
public final class XlsxImportWizardDialog {

    private XlsxImportWizardDialog() {
    }

    public static void show(Component parent, AppContext context, Path file) {
        new Wizard(parent, context, file).show();
    }

    private static final class Wizard {
        private final Component parent;
        private final AppContext context;
        private final Path file;
        private final JDialog dialog;

        private XlsxImportModel model;
        private final JTable sheetTable = new JTable();
        private final SheetTableModel sheetModel = new SheetTableModel();
        private final JLabel sheetTitleLabel = new JLabel("Sheet:");
        private final JCheckBox headerCheck = new JCheckBox("First row is header");
        private final JTextField targetField = new JTextField(22);
        private final JLabel hintLabel = new JLabel(" ");
        private final JProgressBar progressBar = new JProgressBar();
        private final JButton importButton = new JButton("Import selected sheets");
        private final JButton cancelButton = new JButton("Cancel");
        private final JButton saveSettingsButton = new JButton("Save settings…");
        private final JButton loadSettingsButton = new JButton("Load settings…");
        private final JButton includeAllButton = new JButton("Include all");
        private final JButton clearAllButton = new JButton("Clear");
        private final ImportColumnTableModel columnModel = new ImportColumnTableModel();
        private final PreviewModel previewModel = new PreviewModel();
        private final JTable previewTable = new JTable(previewModel);
        private final JTable columnsTable = new JTable(columnModel);
        private final AtomicBoolean cancelRequested = new AtomicBoolean();
        private final Set<String> autoSuggestedSheets = new HashSet<>();
        private final Map<Integer, AtomicBoolean> analysisCancels = new HashMap<>();
        private final Map<Integer, Long> analysisRequestIds = new HashMap<>();
        private long analysisRequestSeq;
        private boolean updating;
        private boolean importing;
        private boolean pendingImport;
        private boolean uiReady;

        Wizard(Component parent, AppContext context, Path file) {
            this.parent = parent;
            this.context = context;
            this.file = file;
            Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
            this.dialog = new JDialog(owner, "Import " + ImportFormat.XLSX.displayName(),
                    JDialog.ModalityType.APPLICATION_MODAL);
            this.dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
            this.columnModel.setHintHandler(hintLabel::setText);
            this.columnModel.setPreviewCallbacks(previewModel::columnsChanged,
                    previewModel::fireTableDataChanged);
        }

        void show() {
            JDialog loading = new JDialog(parent == null ? null : SwingUtilities.getWindowAncestor(parent),
                    "Reading " + file.getFileName(), JDialog.ModalityType.APPLICATION_MODAL);
            loading.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
            JProgressBar bar = new JProgressBar();
            bar.setIndeterminate(true);
            bar.setStringPainted(true);
            bar.setString("Reading workbook sheets…");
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
            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
            buttons.add(cancel);
            panel.add(buttons, BorderLayout.SOUTH);
            loading.add(panel);
            loading.pack();
            loading.setLocationRelativeTo(parent);
            boolean[] finished = {false};
            Thread worker = new Thread(() -> {
                List<String> sheetNames = null;
                List<String> existingTables = null;
                Throwable error = null;
                try {
                    if (loadCancelled.get()) {
                        throw new CsvImportCancelledException();
                    }
                    sheetNames = XlsxTableReader.listSheets(file);
                    if (sheetNames.isEmpty()) {
                        throw new IOException("Workbook has no sheets");
                    }
                    existingTables = new ArrayList<>();
                    for (TableRef ref : context.workspace().listTables()) {
                        if (ref.isPublic()) {
                            existingTables.add(ref.name());
                        }
                    }
                } catch (CsvImportCancelledException e) {
                    // cancelled
                } catch (IOException | RuntimeException e) {
                    if (!loadCancelled.get()) {
                        error = e;
                    }
                }
                final List<String> names = sheetNames;
                final List<String> existing = existingTables;
                final Throwable failure = error;
                SwingUtilities.invokeLater(() -> {
                    finished[0] = true;
                    loading.dispose();
                    if (loadCancelled.get()) {
                        return;
                    }
                    if (failure != null) {
                        JOptionPane.showMessageDialog(parent, "Could not read workbook: " + failure.getMessage(),
                                "Import", JOptionPane.ERROR_MESSAGE);
                        return;
                    }
                    if (names == null) {
                        return;
                    }
                    model = new XlsxImportModel(file, names, existing);
                    buildUi();
                    refreshAllSheetRows();
                    selectSheetRow(0);
                    refreshDetail();
                    UiSizing.setWindowSize(dialog, 1080, 720);
                    dialog.setLocationRelativeTo(parent);
                    uiReady = true;
                    SwingUtilities.invokeLater(() -> {
                        if (model != null && model.size() > 0) {
                            requestAnalysis(0, null, null, true);
                        }
                    });
                    dialog.setVisible(true);
                });
            }, "jt-xlsx-sheet-list");
            worker.setDaemon(true);
            worker.start();
            if (!finished[0]) {
                loading.setVisible(true);
            }
        }

        private void buildUi() {
            dialog.setLayout(new BorderLayout());
            JPanel top = new JPanel(new BorderLayout(8, 2));
            top.setBorder(UiSizing.emptyBorder(8, 8, 2, 8));
            top.add(new JLabel("File: " + file.getFileName() + " (" + ImportFormat.XLSX.displayName()
                    + ") — choose sheets and configure each sheet's columns, header and target table."),
                    BorderLayout.WEST);
            top.add(hintLabel, BorderLayout.SOUTH);

            sheetTable.setModel(sheetModel);
            sheetTable.setSelectionMode(javax.swing.ListSelectionModel.SINGLE_SELECTION);
            sheetTable.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
            UiSizing.setRowHeight(sheetTable, 24);
            sheetTable.getColumnModel().getColumn(0).setMaxWidth(64);
            sheetTable.getColumnModel().getColumn(1).setPreferredWidth(115);
            sheetTable.getColumnModel().getColumn(2).setPreferredWidth(145);
            sheetTable.getColumnModel().getColumn(3).setPreferredWidth(120);
            JScrollPane sheetScroll = new JScrollPane(sheetTable);
            JPanel left = new JPanel(new BorderLayout(0, 4));
            left.add(sheetScroll, BorderLayout.CENTER);
            JPanel leftButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
            leftButtons.add(includeAllButton);
            leftButtons.add(clearAllButton);
            left.add(leftButtons, BorderLayout.NORTH);
            UiSizing.setPreferredSize(left, 450, 500);

            JPanel sheetOptions = new JPanel(new BorderLayout(6, 2));
            JPanel leftOptions = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
            leftOptions.add(sheetTitleLabel);
            leftOptions.add(headerCheck);
            JPanel targetPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
            targetPanel.add(new JLabel("Target table:"));
            targetPanel.add(targetField);
            sheetOptions.add(leftOptions, BorderLayout.WEST);
            sheetOptions.add(targetPanel, BorderLayout.EAST);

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
            UiSizing.setPreferredSize(columnsScroll, 700, 170);

            JSplitPane detailSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, previewScroll, columnsScroll);
            detailSplit.setResizeWeight(0.72);
            JPanel detail = new JPanel(new BorderLayout(0, 4));
            detail.add(sheetOptions, BorderLayout.NORTH);
            detail.add(detailSplit, BorderLayout.CENTER);

            JSplitPane mainSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, detail);
            mainSplit.setResizeWeight(0.34);
            mainSplit.setDividerLocation(450);
            JPanel center = new JPanel(new BorderLayout());
            center.setBorder(UiSizing.emptyBorder(0, 8, 0, 8));
            center.add(mainSplit, BorderLayout.CENTER);

            progressBar.setStringPainted(true);
            progressBar.setString("0 rows");
            JPanel south = new JPanel(new BorderLayout(8, 4));
            south.setBorder(UiSizing.emptyBorder(6, 8, 8, 8));
            south.add(progressBar, BorderLayout.CENTER);
            JPanel buttonPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
            buttonPanel.add(saveSettingsButton);
            buttonPanel.add(loadSettingsButton);
            buttonPanel.add(importButton);
            buttonPanel.add(cancelButton);
            south.add(buttonPanel, BorderLayout.EAST);

            dialog.add(top, BorderLayout.NORTH);
            dialog.add(center, BorderLayout.CENTER);
            dialog.add(south, BorderLayout.SOUTH);

            columnsTable.getModel().addTableModelListener(e -> {
                previewModel.columnsChanged();
                if (!updating && model != null && model.currentSheet() != null) {
                    model.updateColumns(model.currentIndex(), columnModel.columns());
                }
            });
            targetField.getDocument().addDocumentListener(new DocumentListener() {
                @Override
                public void insertUpdate(DocumentEvent e) {
                    targetEdited();
                }

                @Override
                public void removeUpdate(DocumentEvent e) {
                    targetEdited();
                }

                @Override
                public void changedUpdate(DocumentEvent e) {
                    targetEdited();
                }

                private void targetEdited() {
                    if (updating || importing || model == null || model.currentSheet() == null) {
                        return;
                    }
                    model.setTargetTableName(model.currentIndex(), targetField.getText());
                    refreshSheetRow(model.currentIndex());
                }
            });
            sheetTable.getSelectionModel().addListSelectionListener(e -> {
                if (e.getValueIsAdjusting() || updating || !uiReady) {
                    return;
                }
                int row = sheetTable.getSelectedRow();
                if (row >= 0 && model != null && row != model.currentIndex()) {
                    switchToSheet(row);
                }
            });
            sheetTable.addMouseListener(new java.awt.event.MouseAdapter() {
                @Override
                public void mouseClicked(java.awt.event.MouseEvent e) {
                    if (e.getClickCount() == 1 && sheetTable.rowAtPoint(e.getPoint()) >= 0) {
                        int row = sheetTable.getSelectedRow();
                        if (row >= 0 && model != null && row == model.currentIndex()
                                && !sheetTable.isEditing()) {
                            maybeAnalyzeOnDemand(row, true);
                        }
                    }
                }
            });
            sheetTable.addKeyListener(new KeyAdapter() {
                @Override
                public void keyPressed(KeyEvent e) {
                    if (e.getKeyCode() == KeyEvent.VK_SPACE && sheetTable.getSelectedRow() >= 0
                            && model != null) {
                        // space is also handled by the checkbox editor; no extra action
                    }
                }
            });
            headerCheck.addActionListener(e -> {
                if (updating || importing || model == null || model.currentSheet() == null) {
                    return;
                }
                XlsxImportModel.SheetState state = model.currentSheet();
                if (state.analysis() == null || state.analyzing()) {
                    return;
                }
                model.setHasHeader(model.currentIndex(), headerCheck.isSelected());
                requestAnalysis(model.currentIndex(), headerCheck.isSelected(), null, false);
            });
            saveSettingsButton.addActionListener(e -> saveSettings());
            loadSettingsButton.addActionListener(e -> loadNamedSettings());
            importButton.addActionListener(e -> startImport());
            includeAllButton.addActionListener(e -> setAllSelected(true));
            clearAllButton.addActionListener(e -> setAllSelected(false));
            cancelButton.addActionListener(e -> {
                if (importing) {
                    cancelRequested.set(true);
                    hintLabel.setText("Cancelling import…");
                    cancelButton.setEnabled(false);
                } else {
                    cancelAllAnalyses();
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
                        cancelAllAnalyses();
                        dialog.dispose();
                    }
                }
            });
            rebuildColumnEditors();
        }

        private void selectSheetRow(int index) {
            if (index < 0 || index >= sheetModel.getRowCount()) {
                return;
            }
            updating = true;
            try {
                sheetTable.setRowSelectionInterval(index, index);
                sheetTable.scrollRectToVisible(sheetTable.getCellRect(index, 0, true));
            } finally {
                updating = false;
            }
        }

        private void switchToSheet(int newIndex) {
            int oldIndex = model.currentIndex();
            if (!commitCurrentEdits()) {
                selectSheetRow(oldIndex);
                return;
            }
            model.setCurrentIndex(newIndex);
            refreshDetail();
            maybeAnalyzeOnDemand(newIndex, true);
            if (model.sheet(newIndex).analysis() != null) {
                maybeSuggestSavedSettings(newIndex);
            }
        }

        private void maybeAnalyzeOnDemand(int index, boolean suggest) {
            if (model == null || importing) {
                return;
            }
            XlsxImportModel.SheetState state = model.sheet(index);
            if (state.analysis() == null && state.analysisError().isBlank() && !state.analyzing()) {
                requestAnalysis(index, null, null, suggest);
            }
        }

        private boolean commitCurrentEdits() {
            if (model == null || model.currentSheet() == null) {
                return true;
            }
            if (columnsTable.isEditing() && !columnsTable.getCellEditor().stopCellEditing()) {
                return false;
            }
            int index = model.currentIndex();
            XlsxImportModel.SheetState state = model.sheet(index);
            model.updateColumns(index, columnModel.columns());
            String target = targetField.getText() == null ? "" : targetField.getText().trim();
            if (!target.equals(state.targetTableName())) {
                model.setTargetTableName(index, target);
                refreshSheetRow(index);
            }
            model.setHasHeader(index, headerCheck.isSelected());
            return true;
        }

        private void setAllSelected(boolean selected) {
            if (model == null || importing) {
                return;
            }
            for (int i = 0; i < model.size(); i++) {
                model.setSelected(i, selected);
            }
            refreshAllSheetRows();
            refreshDetail();
            if (selected) {
                for (int i = 0; i < model.size(); i++) {
                    maybeAnalyzeOnDemand(i, true);
                }
            } else {
                pendingImport = false;
            }
        }

        private void requestAnalysis(int index, Boolean headerOverride, Runnable afterLoad,
                                     boolean suggestAfterLoad) {
            if (model == null || importing || index < 0 || index >= model.size()) {
                return;
            }
            AtomicBoolean previous = analysisCancels.get(index);
            if (previous != null) {
                previous.set(true);
            }
            long requestId = ++analysisRequestSeq;
            analysisRequestIds.put(index, requestId);
            AtomicBoolean cancelThis = new AtomicBoolean();
            analysisCancels.put(index, cancelThis);
            model.markAnalyzing(index);
            refreshSheetRow(index);
            if (index == model.currentIndex()) {
                refreshDetail();
            }
            WaitCursor.push();
            Thread worker = new Thread(() -> {
                TabularAnalysis updated = null;
                Throwable error = null;
                try {
                    updated = XlsxTableReader.analyze(file, ImportFormat.XLSX, index, headerOverride,
                            cancelThis::get);
                } catch (CsvImportCancelledException e) {
                    // superseded or cancelled
                } catch (IOException | RuntimeException e) {
                    if (!cancelThis.get()) {
                        error = e;
                    }
                }
                final TabularAnalysis result = updated;
                final Throwable failure = error;
                SwingUtilities.invokeLater(() -> {
                    WaitCursor.pop();
                    if (!dialog.isDisplayable()) {
                        analysisCancels.remove(index);
                        return;
                    }
                    Long latest = analysisRequestIds.get(index);
                    if (latest == null || latest != requestId) {
                        return;
                    }
                    analysisCancels.remove(index);
                    if (failure != null) {
                        model.markAnalysisError(index, failure.getMessage());
                        refreshSheetRow(index);
                        if (index == model.currentIndex()) {
                            refreshDetail();
                            hintLabel.setText("Could not analyze sheet \""
                                    + model.sheet(index).sheetName() + "\": " + failure.getMessage());
                        }
                        pendingImport = false;
                        refreshDetailControls();
                        return;
                    }
                    if (result != null) {
                        model.applyAnalysis(index, result);
                        refreshSheetRow(index);
                        if (index == model.currentIndex()) {
                            refreshDetail();
                            if (afterLoad != null) {
                                afterLoad.run();
                            }
                            if (suggestAfterLoad) {
                                SwingUtilities.invokeLater(() -> maybeSuggestSavedSettings(index));
                            }
                        } else if (afterLoad != null) {
                            afterLoad.run();
                        }
                        if (pendingImport) {
                            maybeContinuePendingImport();
                        }
                    }
                    refreshDetailControls();
                });
            }, "jt-xlsx-sheet-analyze");
            worker.setDaemon(true);
            worker.start();
        }

        private void cancelAllAnalyses() {
            for (AtomicBoolean cancel : analysisCancels.values()) {
                cancel.set(true);
            }
            analysisCancels.clear();
        }

        private void refreshAllSheetRows() {
            if (sheetModel.getRowCount() > 0) {
                sheetModel.fireTableDataChanged();
            }
        }

        private void refreshSheetRow(int index) {
            if (index >= 0 && index < sheetModel.getRowCount()) {
                sheetModel.fireTableRowsUpdated(index, index);
            }
        }

        private void refreshDetail() {
            if (model == null || model.size() == 0) {
                return;
            }
            XlsxImportModel.SheetState state = model.currentSheet();
            updating = true;
            try {
                sheetTitleLabel.setText("Sheet: " + state.sheetName());
                headerCheck.setSelected(state.hasHeader());
                targetField.setText(state.targetTableName());
                if (state.analysis() != null) {
                    columnModel.setColumns(state.columns());
                    previewModel.setData(state.analysis().previewRows(), columnModel.columns());
                } else {
                    columnModel.setColumns(List.of());
                    previewModel.setData(List.of(), List.of());
                }
            } finally {
                updating = false;
            }
            previewTable.getTableHeader().revalidate();
            rebuildColumnEditors();
            refreshDetailControls();
            if (state.analyzing()) {
                hintLabel.setText("Analyzing sheet \"" + state.sheetName() + "\"…");
            } else if (!state.analysisError().isBlank()) {
                hintLabel.setText("Could not analyze sheet \"" + state.sheetName() + "\": "
                        + state.analysisError());
            } else if (state.analysis() == null) {
                hintLabel.setText("Select or check sheet \"" + state.sheetName() + "\" to analyze it.");
            } else {
                hintLabel.setText(state.analysis().format().displayName() + " — "
                        + state.analysis().columns().size() + " column(s), "
                        + state.analysis().previewRows().size() + " preview row(s)"
                        + (state.settingsName().isBlank() ? "" : " · applied settings \""
                        + state.settingsName() + "\""));
            }
        }

        private void refreshDetailControls() {
            if (model == null || model.currentSheet() == null) {
                return;
            }
            XlsxImportModel.SheetState state = model.currentSheet();
            boolean loaded = state.analysis() != null && !state.analyzing();
            boolean editable = !importing;
            sheetTable.setEnabled(editable);
            includeAllButton.setEnabled(editable);
            clearAllButton.setEnabled(editable);
            sheetTitleLabel.setEnabled(editable);
            headerCheck.setEnabled(editable && loaded);
            targetField.setEnabled(editable);
            columnsTable.setEnabled(editable && loaded);
            saveSettingsButton.setEnabled(editable && loaded);
            loadSettingsButton.setEnabled(editable && loaded);
            importButton.setEnabled(editable && model.size() > 0);
        }

        private void rebuildColumnEditors() {
            if (columnsTable.getColumnCount() < 2) {
                return;
            }
            columnsTable.getColumnModel().getColumn(1).setCellEditor(new SqlTypeCellEditor(false));
        }

        private void maybeContinuePendingImport() {
            if (!pendingImport || !dialog.isDisplayable() || importing) {
                return;
            }
            List<XlsxImportModel.SheetState> selected = model.selectedSheets();
            boolean waiting = false;
            for (XlsxImportModel.SheetState state : selected) {
                if (state.analyzing()) {
                    waiting = true;
                }
            }
            if (waiting) {
                return;
            }
            for (XlsxImportModel.SheetState state : selected) {
                if (state.analysis() == null && state.analysisError().isBlank()) {
                    requestAnalysis(state.index(), null, null, false);
                    waiting = true;
                }
            }
            if (waiting) {
                return;
            }
            pendingImport = false;
            SwingUtilities.invokeLater(this::startImport);
        }

        private void maybeSuggestSavedSettings(int index) {
            if (model == null || importing || pendingImport || !dialog.isDisplayable()
                    || index != model.currentIndex()) {
                return;
            }
            XlsxImportModel.SheetState state = model.sheet(index);
            if (state.analysis() == null || !state.analysisError().isBlank()) {
                return;
            }
            String sheet = state.sheetName();
            if (sheet.isBlank() || !autoSuggestedSheets.add(sheet)) {
                return;
            }
            List<XlsxImportSettingsStore.Suggestion> suggestions =
                    XlsxImportSettingsStore.suggestions(context.settingsStore(), file, sheet);
            if (suggestions.isEmpty()) {
                return;
            }
            XlsxImportSettingsStore.Suggestion chosen = chooseHistorySettings(suggestions, sheet);
            if (chosen != null) {
                applyLoadedSettings(index, chosen.settings(), chosen.name());
            }
        }

        private XlsxImportSettingsStore.Suggestion chooseHistorySettings(
                List<XlsxImportSettingsStore.Suggestion> suggestions, String sheetName) {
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
            panel.add(new JLabel("Suggested settings for sheet \"" + sheetName + "\" in "
                    + file.getFileName() + ":"), BorderLayout.NORTH);
            panel.add(new JScrollPane(list), BorderLayout.CENTER);
            int choice = JOptionPane.showOptionDialog(dialog, panel, "Apply suggested import settings?",
                    JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null,
                    new Object[]{"Apply", "Skip"}, "Apply");
            if (choice != 0 || list.getSelectedIndex() < 0) {
                return null;
            }
            return suggestions.get(list.getSelectedIndex());
        }

        private boolean applyLoadedSettings(int index, XlsxImportSettingsStore.XlsxImportSettings settings,
                                            String name) {
            XlsxImportModel.SheetState state = model.sheet(index);
            if (state.analysis() == null) {
                return false;
            }
            if (settings.columns().size() != state.analysis().columns().size()) {
                JOptionPane.showMessageDialog(dialog,
                        "Saved settings have " + settings.columns().size() + " column(s) but sheet \""
                                + state.sheetName() + "\" has " + state.analysis().columns().size()
                                + "; settings were not applied.",
                        "Import settings", JOptionPane.WARNING_MESSAGE);
                return false;
            }
            if (state.analysis().hasHeader() != settings.hasHeader()) {
                requestAnalysis(index, settings.hasHeader(),
                        () -> applySettingsToUi(index, settings, name), false);
                return true;
            }
            applySettingsToUi(index, settings, name);
            return true;
        }

        private void applySettingsToUi(int index, XlsxImportSettingsStore.XlsxImportSettings settings,
                                       String name) {
            model.applySettings(index, settings, name);
            refreshSheetRow(index);
            if (index == model.currentIndex()) {
                refreshDetail();
                hintLabel.setText("Applied import settings"
                        + (name == null || name.isBlank() ? "" : " \"" + name + "\""));
            }
        }

        private void saveSettings() {
            if (model == null || model.currentSheet() == null) {
                return;
            }
            if (columnsTable.isEditing() && !columnsTable.getCellEditor().stopCellEditing()) {
                return;
            }
            XlsxImportModel.SheetState state = model.currentSheet();
            if (state.analysis() == null) {
                return;
            }
            TabularImportConfig config;
            try {
                List<String> errors = columnModel.validationErrors();
                if (!errors.isEmpty()) {
                    throw new IllegalArgumentException(String.join("\n", errors));
                }
                model.updateColumns(model.currentIndex(), columnModel.columns());
                String target = targetField.getText() == null ? "" : targetField.getText().trim();
                if (!target.equals(state.targetTableName())) {
                    model.setTargetTableName(model.currentIndex(), target);
                }
                config = new TabularImportConfig(file, ImportFormat.XLSX, model.currentIndex(),
                        headerCheck.isSelected(), columnModel.columns(), target);
                TabularImportService.validateConfig(null, config);
            } catch (RuntimeException e) {
                JOptionPane.showMessageDialog(dialog, e.getMessage(), "Cannot save import settings",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }
            Object input = JOptionPane.showInputDialog(dialog, "Settings name:", "Save import settings",
                    JOptionPane.QUESTION_MESSAGE, null, null, state.settingsName());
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
                model.setSettingsName(model.currentIndex(), name);
                refreshSheetRow(model.currentIndex());
                hintLabel.setText("Saved import settings \"" + name + "\"");
            } catch (RuntimeException e) {
                JOptionPane.showMessageDialog(dialog, e.getMessage(), "Could not save import settings",
                        JOptionPane.WARNING_MESSAGE);
            }
        }

        private void loadNamedSettings() {
            if (model == null || model.currentSheet() == null) {
                return;
            }
            if (columnsTable.isEditing() && !columnsTable.getCellEditor().stopCellEditing()) {
                return;
            }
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
            panel.add(new JLabel("Choose saved XLSX import settings to apply to sheet \""
                    + model.currentSheet().sheetName() + "\":"), BorderLayout.NORTH);
            panel.add(new JScrollPane(list), BorderLayout.CENTER);
            int choice = JOptionPane.showOptionDialog(dialog, panel, "Load import settings",
                    JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null,
                    new Object[]{"Apply", "Cancel"}, "Apply");
            if (choice != 0 || list.getSelectedIndex() < 0) {
                return;
            }
            XlsxImportSettingsStore.SavedPreset chosen = presets.get(list.getSelectedIndex());
            applyLoadedSettings(model.currentIndex(), chosen.settings(), chosen.name());
        }

        private void startImport() {
            if (model == null || importing) {
                return;
            }
            if (!commitCurrentEdits()) {
                return;
            }
            List<String> columnErrors = columnModel.validationErrors();
            if (!columnErrors.isEmpty()) {
                JOptionPane.showMessageDialog(dialog, String.join("\n", columnErrors),
                        "Invalid import configuration", JOptionPane.WARNING_MESSAGE);
                return;
            }
            List<XlsxImportModel.SheetState> selected = model.selectedSheets();
            if (selected.isEmpty()) {
                JOptionPane.showMessageDialog(dialog, "Select at least one sheet to import.",
                        "Invalid import configuration", JOptionPane.WARNING_MESSAGE);
                return;
            }
            boolean needsAnalysis = false;
            for (XlsxImportModel.SheetState state : selected) {
                if (state.analyzing() || (state.analysis() == null && state.analysisError().isBlank())) {
                    needsAnalysis = true;
                    break;
                }
            }
            if (needsAnalysis) {
                boolean started = false;
                for (XlsxImportModel.SheetState state : selected) {
                    if (!state.analyzing() && state.analysis() == null
                            && state.analysisError().isBlank()) {
                        requestAnalysis(state.index(), null, null, false);
                        started = true;
                    }
                }
                pendingImport = true;
                hintLabel.setText(started ? "Analyzing selected sheets before import…"
                        : "Waiting for sheet analysis…");
                return;
            }
            String validationError = model.validationError();
            if (validationError != null) {
                JOptionPane.showMessageDialog(dialog, validationError, "Invalid import configuration",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }
            List<TabularImportConfig> configs;
            List<XlsxImportHistory.Entry> history = new ArrayList<>();
            try {
                configs = model.buildConfigs();
                history.addAll(XlsxImportHistory.entriesFor(model));
            } catch (RuntimeException e) {
                JOptionPane.showMessageDialog(dialog, e.getMessage(), "Invalid import configuration",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }
            pendingImport = false;
            importing = true;
            cancelRequested.set(false);
            refreshDetailControls();
            sheetTable.setEnabled(false);
            cancelButton.setEnabled(true);
            cancelButton.setText("Cancel Import");
            progressBar.setIndeterminate(true);
            progressBar.setString("Importing…");
            hintLabel.setText("Importing selected sheets on a background thread…");
            context.importWorkbookAsync(configs, cancelRequested::get,
                    (sheetIndex, sheetCount, tableName, sheetRows, totalRows) -> {
                        progressBar.setIndeterminate(false);
                        progressBar.setMaximum(1000);
                        progressBar.setString("Sheet " + (sheetIndex + 1) + "/" + sheetCount + ": "
                                + tableName + " — " + totalRows + " row(s) imported");
                    }, result -> {
                        importing = false;
                        XlsxImportHistory.record(context.settingsStore(), file, history);
                        StringBuilder summary = new StringBuilder();
                        summary.append("Imported ").append(result.sheetCount()).append(" sheet(s), ")
                                .append(result.totalRows()).append(" row(s):");
                        for (int i = 0; i < result.sheets().size(); i++) {
                            CsvImportService.ImportResult sheet = result.sheets().get(i);
                            String sheetName = i < history.size() ? history.get(i).sheetName() : "";
                            summary.append("\n  Sheet \"").append(sheetName).append("\" → table \"")
                                    .append(sheet.tableName()).append("\": ")
                                    .append(sheet.rowCount()).append(" row(s)");
                        }
                        dialog.dispose();
                        JOptionPane.showMessageDialog(parent, summary.toString(), "Import complete",
                                JOptionPane.INFORMATION_MESSAGE);
                    }, error -> {
                        importing = false;
                        refreshDetailControls();
                        cancelButton.setEnabled(true);
                        cancelButton.setText("Cancel");
                        progressBar.setIndeterminate(false);
                        progressBar.setString("Import failed");
                        String lower = error.toLowerCase(java.util.Locale.ROOT);
                        boolean partialCleanup = lower.contains("cleanup failed")
                                || lower.contains("partial tables may remain");
                        boolean cancelled = !partialCleanup && lower.contains("cancel");
                        if (partialCleanup) {
                            hintLabel.setText("Import failed; cleanup failed and partial tables may remain");
                        } else {
                            hintLabel.setText(cancelled ? "Import cancelled; no tables were created"
                                    : "Import failed; per-sheet configuration preserved");
                        }
                        JOptionPane.showMessageDialog(dialog, error,
                                cancelled ? "Import cancelled" : "Import failed",
                                cancelled ? JOptionPane.INFORMATION_MESSAGE : JOptionPane.ERROR_MESSAGE);
                    });
        }

        private final class SheetTableModel extends AbstractTableModel {
            private static final String[] COLUMNS = {"Import", "Sheet", "Target table", "Status"};

            @Override
            public int getRowCount() {
                return model == null ? 0 : model.size();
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
                return !importing && (columnIndex == 0 || columnIndex == 2);
            }

            @Override
            public Object getValueAt(int rowIndex, int columnIndex) {
                if (model == null || rowIndex >= model.size()) {
                    return "";
                }
                XlsxImportModel.SheetState state = model.sheet(rowIndex);
                return switch (columnIndex) {
                    case 0 -> state.selected();
                    case 1 -> state.sheetName();
                    case 2 -> state.targetTableName();
                    case 3 -> state.statusText();
                    default -> "";
                };
            }

            @Override
            public void setValueAt(Object aValue, int rowIndex, int columnIndex) {
                if (model == null || rowIndex < 0 || rowIndex >= model.size() || importing) {
                    return;
                }
                if (columnIndex == 0) {
                    boolean selected = Boolean.TRUE.equals(aValue);
                    int currentIndex = model.currentIndex();
                    XlsxImportModel.SheetState currentState = model.currentSheet();
                    boolean currentWasAuto = currentState != null && currentState.targetAuto();
                    String oldCurrentTarget = currentState == null ? null : currentState.targetTableName();
                    model.setSelected(rowIndex, selected);
                    refreshAllSheetRows();
                    if (currentWasAuto && currentIndex != rowIndex) {
                        String newCurrentTarget = model.sheet(currentIndex).targetTableName();
                        if (!java.util.Objects.equals(oldCurrentTarget, newCurrentTarget)) {
                            updating = true;
                            try {
                                targetField.setText(newCurrentTarget);
                            } finally {
                                updating = false;
                            }
                        }
                    }
                    if (rowIndex == currentIndex) {
                        refreshDetail();
                    }
                    if (selected) {
                        maybeAnalyzeOnDemand(rowIndex, true);
                    }
                    if (pendingImport) {
                        maybeContinuePendingImport();
                    }
                } else if (columnIndex == 2) {
                    String target = aValue == null ? "" : aValue.toString().trim();
                    model.setTargetTableName(rowIndex, target);
                    if (rowIndex == model.currentIndex()) {
                        updating = true;
                        try {
                            targetField.setText(model.sheet(rowIndex).targetTableName());
                        } finally {
                            updating = false;
                        }
                    }
                    refreshSheetRow(rowIndex);
                }
            }
        }

        private final class PreviewModel extends AbstractTableModel {
            private List<List<CsvField>> rows = List.of();
            private List<CsvColumnConfig> columns = List.of();

            void setData(List<List<CsvField>> previewRows, List<CsvColumnConfig> configs) {
                rows = previewRows == null ? List.of() : previewRows;
                columns = configs == null ? List.of() : configs;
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
