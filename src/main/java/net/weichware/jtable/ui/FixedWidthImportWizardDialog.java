package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.io.CsvTableNames;
import net.weichware.jtable.io.FixedWidthColumn;
import net.weichware.jtable.io.FixedWidthImportConfig;
import net.weichware.jtable.io.FixedWidthImportService;
import net.weichware.jtable.io.FixedWidthSpec;
import net.weichware.jtable.io.FixedWidthSpecStore;
import net.weichware.jtable.io.ImportSettingNames;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.SchemaIntrospector;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.ui.Dialogs;
import net.weichware.jtable.ui.DialogButtons;
import net.weichware.jtable.ui.ThemeColors;

import javax.swing.AbstractCellEditor;
import javax.swing.BorderFactory;
import javax.swing.JButton;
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
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableCellEditor;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Window;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/** Fixed-width import wizard with spec editor, byte-aware preview and new/existing table mapping. */
public final class FixedWidthImportWizardDialog {

    private static final int SAMPLE_BYTES = 64 * 1024;

    private FixedWidthImportWizardDialog() {
    }

    public static void show(Component parent, AppContext context, Path file) {
        Sample sample;
        try {
            sample = readSample(file);
        } catch (IOException | RuntimeException e) {
            Dialogs.showError(parent, "Fixed-Width Import", "Could not read file: " + e.getMessage());
            return;
        }
        FixedWidthSpecStore.SavedSpec matched = FixedWidthSpecStore.findMatchingForFile(
                context.workspace(), context.settingsStore(), file).orElse(null);
        new Wizard(parent, context, file, sample.bytes(), sample.complete(), matched).show();
    }

    private record Sample(byte[] bytes, boolean complete) {
    }

    private static Sample readSample(Path file) throws IOException {
        try (InputStream input = Files.newInputStream(file)) {
            byte[] bytes = input.readNBytes(SAMPLE_BYTES);
            boolean complete = input.read() < 0;
            return new Sample(bytes, complete);
        }
    }

    private static final class Wizard {
        private final Component parent;
        private final AppContext context;
        private final Path file;
        private final byte[] sample;
        private final boolean sampleComplete;
        private final FixedWidthSpecStore.SavedSpec matched;
        private final JDialog dialog;
        private final FixedWidthSpecEditorPanel editor = new FixedWidthSpecEditorPanel();
        private final FixedWidthPreviewPanel preview = new FixedWidthPreviewPanel();
        private final JTextArea hintLabel = new JTextArea(" ");
        private final JComboBox<String> targetModeCombo =
                new JComboBox<>(new String[]{"New table", "Existing table"});
        private final JTextField targetField = new JTextField(22);
        private final JComboBox<String> existingTableCombo = new JComboBox<>();
        private final MappingModel mappingModel = new MappingModel();
        private final JTable mappingTable = new JTable(mappingModel);
        private final CardLayout targetCards = new CardLayout();
        private final JPanel targetCardPanel = new JPanel(targetCards);
        private final JProgressBar progressBar = new JProgressBar();
        private final JButton importButton = new JButton("Import");
        private final JButton cancelButton = new JButton("Cancel");
        private final JButton saveProjectButton = new JButton("Save project…");
        private final JButton saveGlobalButton = new JButton("Save global…");
        private final JButton loadSpecButton = new JButton("Load spec…");
        private final AtomicBoolean cancelRequested = new AtomicBoolean();
        private String currentSpecName = "";
        private List<String> currentPatterns = List.of();
        private List<String> lastSourceKeys = List.of();
        private boolean updating;
        private boolean updatingPreview;
        private boolean importing;

        Wizard(Component parent, AppContext context, Path file, byte[] sample, boolean sampleComplete,
               FixedWidthSpecStore.SavedSpec matched) {
            this.parent = parent;
            this.context = context;
            this.file = file;
            this.sample = sample;
            this.sampleComplete = sampleComplete;
            this.matched = matched;
            this.dialog = Dialogs.modal(parent, "Import Fixed Width");
            this.dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
            this.targetField.setText(CsvTableNames.sanitizeFileName(file));
            this.editor.setHintHandler(hintLabel::setText);
        }

        void show() {
            buildUi();
            if (matched != null) {
                editor.setSpec(matched.spec());
                currentSpecName = matched.name();
                currentPatterns = matched.filePatterns();
                hintLabel.setText("Loaded matching " + matched.label() + " specification");
            } else {
                editor.clear();
                hintLabel.setText("No matching specification — add columns and byte widths manually.");
            }
            updatePreview();
            hintLabel.setEditable(false);
            hintLabel.setOpaque(false);
            hintLabel.setLineWrap(true);
            hintLabel.setWrapStyleWord(true);
            hintLabel.setForeground(ThemeColors.mutedForeground());
            hintLabel.setBorder(null);
            Runnable escapeOrClose = () -> {
                if (importing) {
                    cancelRequested.set(true);
                    cancelButton.setEnabled(false);
                    progressBar.setString("Cancelling…");
                } else {
                    dialog.dispose();
                }
            };
            DialogButtons.setDefaultButton(dialog.getRootPane(), importButton);
            Dialogs.installKeyboard(dialog.getRootPane(), importButton, escapeOrClose,
                    Dialogs.KeyboardOptions.defaults());
            dialog.addWindowListener(new java.awt.event.WindowAdapter() {
                @Override
                public void windowClosing(java.awt.event.WindowEvent e) {
                    escapeOrClose.run();
                }
            });
            UiSizing.fitWindow(dialog, UiSizing.logicalDimension(820, 580),
                    UiSizing.logicalDimension(1140, 800));
            Dialogs.firstFocus(dialog, targetField);
            dialog.setLocationRelativeTo(parent);
            if (!java.awt.GraphicsEnvironment.isHeadless()) {
                dialog.setVisible(true);
            }
        }

        private void buildUi() {
            dialog.getContentPane().setLayout(new BorderLayout(0, 6));
            JPanel top = new JPanel(new BorderLayout(4, 4));
            top.setBorder(UiSizing.emptyBorder(8, 8, 0, 8));
            top.add(new JLabel("File: " + file.getFileName() + " (Fixed Width)"), BorderLayout.WEST);
            JScrollPane hintScroll = new JScrollPane(hintLabel);
            hintScroll.setBorder(null);
            hintScroll.setPreferredSize(UiSizing.logicalDimension(UiSizing.px(340), UiSizing.px(36)));
            top.add(hintScroll, BorderLayout.CENTER);

            editor.addChangeListener(this::onEditorChanged);
            UiSizing.setPreferredSize(preview, 600, 230);
            UiSizing.setMinimumSize(editor, 320, 180);
            UiSizing.setMinimumSize(preview, 320, 120);
            JSplitPane centerSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, editor, preview);
            centerSplit.setResizeWeight(0.55);
            centerSplit.setContinuousLayout(true);
            UiSizing.setDividerFraction(centerSplit, 0.55);
            centerSplit.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 8));

            JPanel targetNew = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
            targetNew.add(new JLabel("Target table:"));
            targetNew.add(targetField);
            targetCardPanel.add(targetNew, "new");

            JPanel targetExisting = new JPanel(new BorderLayout(0, 4));
            JPanel existingTop = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
            existingTop.add(new JLabel("Existing table:"));
            existingTop.add(existingTableCombo);
            targetExisting.add(existingTop, BorderLayout.NORTH);
            TableSupport.configure(mappingTable, true);
            UiSizing.setColumnPreferredWidth(mappingTable.getColumnModel().getColumn(0), 180);
            UiSizing.setColumnPreferredWidth(mappingTable.getColumnModel().getColumn(1), 80);
            UiSizing.setColumnPreferredWidth(mappingTable.getColumnModel().getColumn(2), 220);
            mappingTable.getColumnModel().getColumn(2).setCellEditor(new TargetCellEditor(mappingModel));
            JScrollPane mappingScroll = new JScrollPane(mappingTable);
            mappingScroll.setBorder(BorderFactory.createTitledBorder(
                    "Map specification fields to destination columns (unmapped fields are skipped)"));
            targetExisting.add(mappingScroll, BorderLayout.CENTER);
            targetCardPanel.add(targetExisting, "existing");

            JPanel targetPanel = new JPanel(new BorderLayout(0, 4));
            targetPanel.setBorder(UiSizing.emptyBorder(4, 8, 4, 8));
            JPanel modePanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
            modePanel.add(new JLabel("Import into:"));
            modePanel.add(targetModeCombo);
            targetPanel.add(modePanel, BorderLayout.NORTH);
            targetPanel.add(targetCardPanel, BorderLayout.CENTER);
            UiSizing.setPreferredSize(targetCardPanel, 600, 140);

            targetModeCombo.addActionListener(e -> {
                if (updating) {
                    return;
                }
                showTargetCard();
            });
            existingTableCombo.addActionListener(e -> {
                if (!updating) {
                    loadMappingForSelectedTable();
                }
            });

            JPanel buttonRow = new JPanel(new BorderLayout());
            JPanel specButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
            specButtons.add(saveProjectButton);
            specButtons.add(saveGlobalButton);
            specButtons.add(loadSpecButton);
            JPanel actionButtons = DialogButtons.panel(
                    DialogButtons.primary(importButton), DialogButtons.cancel(cancelButton));
            buttonRow.add(specButtons, BorderLayout.WEST);
            buttonRow.add(actionButtons, BorderLayout.EAST);
            buttonRow.setBorder(UiSizing.emptyBorder(4, 8, 8, 8));

            JPanel progressPanel = new JPanel(new BorderLayout(0, 4));
            progressPanel.setBorder(UiSizing.emptyBorder(0, 8, 0, 8));
            progressPanel.add(progressBar, BorderLayout.CENTER);

            JPanel south = new JPanel(new BorderLayout());
            south.add(progressPanel, BorderLayout.NORTH);
            south.add(buttonRow, BorderLayout.SOUTH);

            JPanel centerAndTarget = new JPanel(new BorderLayout(0, 4));
            centerAndTarget.add(centerSplit, BorderLayout.CENTER);
            centerAndTarget.add(targetPanel, BorderLayout.SOUTH);
            dialog.getContentPane().add(top, BorderLayout.NORTH);
            dialog.getContentPane().add(centerAndTarget, BorderLayout.CENTER);
            dialog.getContentPane().add(south, BorderLayout.SOUTH);

            saveProjectButton.addActionListener(e -> saveSpec(FixedWidthSpecStore.Scope.PROJECT));
            saveGlobalButton.addActionListener(e -> saveSpec(FixedWidthSpecStore.Scope.GLOBAL));
            loadSpecButton.addActionListener(e -> loadSpec());
            cancelButton.addActionListener(e -> {
                if (importing) {
                    cancelRequested.set(true);
                    cancelButton.setEnabled(false);
                    progressBar.setString("Cancelling…");
                } else {
                    dialog.dispose();
                }
            });
            importButton.addActionListener(e -> startImport());

            loadExistingTables();
            updating = true;
            try {
                targetModeCombo.setSelectedIndex(0);
            } finally {
                updating = false;
            }
            showTargetCard();
        }

        private void showHintError(String message) {
            hintLabel.setForeground(ThemeColors.errorForeground());
            hintLabel.setText(message == null ? "" : message);
        }

        private void onEditorChanged() {
            if (!updating) {
                updatePreview();
            }
        }

        private void updatePreview() {
            if (updatingPreview) {
                return;
            }
            updatingPreview = true;
            try {
                FixedWidthSpec spec = editor.getSpec();
                preview.setSpec(sample, sampleComplete, spec);
                refreshMappingForSpec(spec);
            } catch (RuntimeException e) {
                preview.clear("Preview unavailable: " + e.getMessage());
            } finally {
                updatingPreview = false;
            }
        }

        private void refreshMappingForSpec(FixedWidthSpec spec) {
            List<String> keys = new ArrayList<>();
            for (FixedWidthColumn column : spec.columns()) {
                keys.add(column.name().toLowerCase(Locale.ROOT));
            }
            if (!keys.equals(lastSourceKeys)) {
                lastSourceKeys = keys;
                List<String> targets = mappingModel.currentTargetsBySource(spec.columns());
                mappingModel.setSourceColumns(spec.columns(), targets);
            } else {
                mappingModel.setWidths(spec.columns());
            }
        }

        private void showTargetCard() {
            boolean existing = targetModeCombo.getSelectedIndex() == 1;
            targetCards.show(targetCardPanel, existing ? "existing" : "new");
            targetField.setEnabled(!importing && !existing);
            existingTableCombo.setEnabled(!importing && existing);
            mappingTable.setEnabled(!importing && existing);
            if (existing) {
                loadMappingForSelectedTable();
            }
        }

        private void loadExistingTables() {
            updating = true;
            try {
                existingTableCombo.removeAllItems();
                for (TableRef ref : context.workspace().listTables()) {
                    if ("PUBLIC".equalsIgnoreCase(ref.schema()) && !SchemaIntrospector.isInternalName(ref.name())) {
                        existingTableCombo.addItem(ref.name());
                    }
                }
            } finally {
                updating = false;
            }
            if (existingTableCombo.getItemCount() == 0) {
                existingTableCombo.addItem("(no tables)");
            }
        }

        private void loadMappingForSelectedTable() {
            if (updating) {
                return;
            }
            String table = (String) existingTableCombo.getSelectedItem();
            if (table == null || table.startsWith("(")) {
                mappingModel.setTargets(List.of(), List.of());
                return;
            }
            try {
                TableMeta meta = context.workspace().loadTable(new TableRef("PUBLIC", table));
                List<String> targetNames = new ArrayList<>();
                for (ColumnMeta column : meta.columns()) {
                    targetNames.add(column.name());
                }
                FixedWidthSpec spec = null;
                try {
                    spec = editor.getSpec();
                } catch (RuntimeException ignored) {
                    // Still offer destination column choices.
                }
                List<FixedWidthColumn> sources = spec == null ? mappingModel.sources() : spec.columns();
                mappingModel.setTargets(targetNames, sources);
            } catch (RuntimeException e) {
                mappingModel.setTargets(List.of(), List.of());
                hintLabel.setText("Could not load table columns: " + e.getMessage());
            }
        }

        private void saveSpec(FixedWidthSpecStore.Scope scope) {
            try {
                editor.stopEditing();
                FixedWidthSpec spec = editor.getSpec();
                java.util.Optional<String> input = Dialogs.promptText(dialog,
                        "Save Fixed-Width Specification", "Specification name:", currentSpecName,
                        value -> value.isBlank() ? "Enter a name for the specification." : null);
                if (input.isEmpty()) {
                    return;
                }
                String name = input.get();
                String validatedName = ImportSettingNames.validate(name);
                Optional<FixedWidthSpecStore.SavedSpec> existing = scope == FixedWidthSpecStore.Scope.PROJECT
                        ? FixedWidthSpecStore.findProject(context.workspace(), validatedName)
                        : FixedWidthSpecStore.findGlobal(context.settingsStore(), validatedName);
                if (existing.isPresent()) {
                    if (!Dialogs.confirmDestructive(dialog, "Replace Fixed-Width Specification",
                            "A " + scope.label() + " specification named \"" + existing.get().name()
                                    + "\" already exists. Replace it?", "Replace")) {
                        return;
                    }
                }
                List<String> initialPatterns = existing.map(FixedWidthSpecStore.SavedSpec::filePatterns)
                        .orElse(currentPatterns);
                Optional<List<String>> patterns = ImportPatternsPrompt.prompt(dialog, initialPatterns,
                        file.getFileName() == null ? null : file.getFileName().toString());
                if (patterns.isEmpty()) {
                    return;
                }
                if (scope == FixedWidthSpecStore.Scope.PROJECT) {
                    FixedWidthSpecStore.saveProject(context.workspace(), validatedName, patterns.get(), spec);
                } else {
                    FixedWidthSpecStore.saveGlobal(context.settingsStore(), validatedName, patterns.get(), spec);
                }
                currentSpecName = validatedName;
                currentPatterns = patterns.get();
                hintLabel.setText("Saved " + scope.label() + " specification \"" + validatedName + "\"");
                if (scope == FixedWidthSpecStore.Scope.PROJECT) {
                    net.weichware.jtable.app.MainWindow window = context.window();
                    if (window != null) {
                        window.updateTitle();
                    }
                }
            } catch (RuntimeException e) {
                showHintError(e.getMessage());
            }
        }

        private void loadSpec() {
            List<FixedWidthSpecStore.SavedSpec> presets = FixedWidthSpecStore.listAll(context.workspace(),
                    context.settingsStore());
            if (presets.isEmpty()) {
                Dialogs.showMessage(dialog, "Load Fixed-Width Specification",
                        "No fixed-width specifications have been saved yet.");
                return;
            }
            List<String> labels = presets.stream().map(FixedWidthSpecStore.SavedSpec::label).toList();
            java.util.Optional<String> choice = Dialogs.chooseFromList(dialog,
                    "Load Fixed-Width Specification", "Choose a fixed-width specification:",
                    labels, 0, "Apply");
            if (choice.isEmpty()) {
                return;
            }
            FixedWidthSpecStore.SavedSpec chosen = presets.stream()
                    .filter(p -> p.label().equals(choice.get())).findFirst().orElse(null);
            if (chosen == null) {
                return;
            }
            editor.setSpec(chosen.spec());
            currentSpecName = chosen.name();
            currentPatterns = chosen.filePatterns();
            hintLabel.setText("Loaded " + chosen.label());
        }

        private void startImport() {
            if (importing) {
                return;
            }
            FixedWidthImportConfig config;
            try {
                editor.stopEditing();
                FixedWidthSpec spec = editor.getSpec();
                if (targetModeCombo.getSelectedIndex() == 1) {
                    String table = (String) existingTableCombo.getSelectedItem();
                    if (table == null || table.isBlank() || table.startsWith("(")) {
                        throw new IllegalArgumentException("Choose an existing target table");
                    }
                    config = new FixedWidthImportConfig(file, spec, table, true,
                            mappingModel.targetColumns());
                } else {
                    config = new FixedWidthImportConfig(file, spec, targetField.getText().trim());
                }
                FixedWidthImportService.validateConfig(context.workspace(), config);
            } catch (RuntimeException e) {
                showHintError(e.getMessage());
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
            context.importFixedWidthAsync(config, cancelRequested::get, rows -> {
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
                boolean cancelled = error != null && error.toLowerCase(Locale.ROOT).contains("cancel");
                hintLabel.setForeground(cancelled ? ThemeColors.mutedForeground() : ThemeColors.errorForeground());
                hintLabel.setText(cancelled ? "Import cancelled; no table changes were kept"
                        : "Import failed; no table changes were kept — " + error);
                if (cancelled) {
                    Dialogs.showMessage(dialog, "Import Cancelled", error);
                } else {
                    Dialogs.showError(dialog, "Import Failed", error);
                }
            });
        }

        private void setControlsEnabled(boolean enabled) {
            editor.setEditable(enabled);
            targetModeCombo.setEnabled(enabled);
            targetField.setEnabled(enabled && targetModeCombo.getSelectedIndex() == 0);
            existingTableCombo.setEnabled(enabled && targetModeCombo.getSelectedIndex() == 1);
            mappingTable.setEnabled(enabled && targetModeCombo.getSelectedIndex() == 1);
            saveProjectButton.setEnabled(enabled);
            saveGlobalButton.setEnabled(enabled);
            loadSpecButton.setEnabled(enabled);
            importButton.setEnabled(enabled);
        }
    }

    /** Editable mapping table for existing-table imports with case-insensitive initial name matching. */
    private static final class MappingModel extends AbstractTableModel {
        private static final String[] COLUMNS = {"Specification column", "Width (bytes)", "Target column"};
        private List<FixedWidthColumn> sources = List.of();
        private final List<String> targets = new ArrayList<>();
        private List<String> availableTargets = List.of();

        void setSourceColumns(List<FixedWidthColumn> newSources, List<String> initialTargets) {
            sources = newSources == null ? List.of() : List.copyOf(newSources);
            targets.clear();
            for (int i = 0; i < sources.size(); i++) {
                String target = initialTargets != null && i < initialTargets.size() ? initialTargets.get(i) : "";
                targets.add(target == null ? "" : target.trim());
            }
            fireTableDataChanged();
        }

        List<String> currentTargetsBySource(List<FixedWidthColumn> newSources) {
            List<String> result = new ArrayList<>();
            for (FixedWidthColumn column : newSources) {
                String found = "";
                int oldIndex = -1;
                for (int i = 0; i < sources.size(); i++) {
                    if (sources.get(i).name().equalsIgnoreCase(column.name())) {
                        oldIndex = i;
                        break;
                    }
                }
                if (oldIndex >= 0 && oldIndex < targets.size()) {
                    found = targets.get(oldIndex);
                } else {
                    for (String available : availableTargets) {
                        if (available.equalsIgnoreCase(column.name())) {
                            found = available;
                            break;
                        }
                    }
                }
                result.add(found);
            }
            return result;
        }

        void setTargets(List<String> targetNames, List<FixedWidthColumn> columnSources) {
            availableTargets = targetNames == null ? List.of() : List.copyOf(targetNames);
            if (sources.isEmpty() && columnSources != null && !columnSources.isEmpty()) {
                sources = List.copyOf(columnSources);
            }
            List<String> mapped = new ArrayList<>();
            for (FixedWidthColumn source : sources) {
                String matched = "";
                for (String target : availableTargets) {
                    if (target.equalsIgnoreCase(source.name())) {
                        matched = target;
                        break;
                    }
                }
                mapped.add(matched);
            }
            setSourceColumns(sources, mapped);
            fireTableStructureChanged();
        }

        void setWidths(List<FixedWidthColumn> columns) {
            if (columns == null || columns.size() != sources.size()) {
                return;
            }
            sources = List.copyOf(columns);
            if (!sources.isEmpty()) {
                fireTableRowsUpdated(0, sources.size() - 1);
            }
        }

        List<FixedWidthColumn> sources() {
            return sources;
        }

        List<String> targetColumns() {
            return List.copyOf(targets);
        }

        @Override
        public int getRowCount() {
            return sources.size();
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
        public boolean isCellEditable(int rowIndex, int columnIndex) {
            return columnIndex == 2;
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            FixedWidthColumn source = sources.get(rowIndex);
            return switch (columnIndex) {
                case 0 -> source.name();
                case 1 -> source.width();
                default -> {
                    String target = rowIndex < targets.size() ? targets.get(rowIndex) : "";
                    yield target.isBlank() ? "(skip)" : target;
                }
            };
        }

        @Override
        public void setValueAt(Object value, int rowIndex, int columnIndex) {
            if (columnIndex != 2 || rowIndex < 0 || rowIndex >= sources.size()) {
                return;
            }
            String text = value == null ? "" : value.toString().trim();
            if ("(skip)".equalsIgnoreCase(text)) {
                text = "";
            }
            while (targets.size() <= rowIndex) {
                targets.add("");
            }
            targets.set(rowIndex, text);
            fireTableCellUpdated(rowIndex, columnIndex);
        }
    }

    private static final class TargetCellEditor extends AbstractCellEditor implements TableCellEditor {
        private final JComboBox<String> combo = new JComboBox<>();
        private final MappingModel mappingModel;
        private int editingRow = -1;

        TargetCellEditor(MappingModel mappingModel) {
            this.mappingModel = mappingModel;
        }

        @Override
        public Component getTableCellEditorComponent(JTable table, Object value, boolean isSelected, int row,
                                                     int column) {
            editingRow = row;
            combo.removeAllItems();
            combo.addItem("(skip)");
            String selected = value == null ? "(skip)" : value.toString();
            combo.addItem(selected);
            List<String> available = mappingModel.availableTargets;
            for (String target : available) {
                boolean present = false;
                for (int i = 0; i < combo.getItemCount(); i++) {
                    if (String.valueOf(combo.getItemAt(i)).equalsIgnoreCase(target)) {
                        present = true;
                        break;
                    }
                }
                if (!present) {
                    combo.addItem(target);
                }
            }
            combo.setSelectedItem(selected);
            return combo;
        }

        @Override
        public Object getCellEditorValue() {
            Object value = combo.getSelectedItem();
            return value == null ? "(skip)" : value.toString();
        }

        @Override
        public boolean stopCellEditing() {
            boolean stopped = super.stopCellEditing();
            if (stopped && editingRow >= 0) {
                mappingModel.setValueAt(getCellEditorValue(), editingRow, 2);
                mappingModel.fireTableRowsUpdated(editingRow, editingRow);
            }
            return stopped;
        }
    }
}
