package net.weichware.jtable.diff;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.ui.UiSizing;
import net.weichware.jtable.views.ViewDefinition;

import javax.swing.AbstractCellEditor;
import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultCellEditor;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableCellEditor;
import javax.swing.table.TableColumn;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/** Thin Swing binding for {@link DiffSetupController}. */
public final class DiffSetupDialog extends JDialog implements DiffSetupController.Listener {

    private final AppContext context;
    private final DiffSetupController controller;
    private final BiConsumer<DiffResultSession, DiffSetupController.TabState> onResult;
    private final Runnable onClosed;
    private final boolean configureMode;
    private final JComboBox<SourceChoice> sourceACombo = new JComboBox<>();
    private final JComboBox<SourceChoice> sourceBCombo = new JComboBox<>();
    private final JTextField nameField = new JTextField(18);
    private final JComboBox<String> definitionCombo = new JComboBox<>();
    private final JButton loadButton = new JButton("Load");
    private final JButton saveButton = new JButton("Save");
    private final JButton saveAsButton = new JButton("Save As");
    private final JButton renameButton = new JButton("Rename");
    private final JButton deleteButton = new JButton("Delete");
    private final JComboBox<String> presetCombo = new JComboBox<>();
    private final JButton applyPresetButton = new JButton("Apply Preset");
    private final JButton savePresetButton = new JButton("Save Preset");
    private final JButton deletePresetButton = new JButton("Delete Preset");
    private final JButton autoMatchButton = new JButton("Auto-match / Reset");
    private final JButton removeRuleButton = new JButton("Remove Rule");
    private final JButton compareButton = new JButton("Compare");
    private final JButton cancelButton = new JButton("Cancel");
    private final JLabel statusLabel = new JLabel(" ");
    private final JLabel warningLabel = new JLabel(" ");
    private final RuleTableModel ruleModel = new RuleTableModel();
    private final JTable rulesTable = new JTable(ruleModel);
    private boolean updatingCombos;
    private DiffKeyProblem lastKeyProblem;
    private boolean finished;

    private record SourceChoice(DiffSource source) {
        @Override
        public String toString() {
            return source == null ? "" : source.displayName();
        }
    }

    private DiffSetupDialog(Window owner, AppContext context, DiffSetupController controller,
                            BiConsumer<DiffResultSession, DiffSetupController.TabState> onResult,
                            Runnable onClosed, boolean configureMode) {
        super(owner, configureMode ? "Configure Diff" : "Compare Tables", ModalityType.APPLICATION_MODAL);
        this.context = context;
        this.controller = controller;
        this.onResult = onResult == null ? (r, s) -> {
        } : onResult;
        this.onClosed = onClosed;
        this.configureMode = configureMode;
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        controller.setListener(this);
        buildUi();
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosing(java.awt.event.WindowEvent e) {
                cancelAndClose();
            }
        });
        refreshAll();
        pack();
        setLocationRelativeTo(owner);
    }

    public static void show(Component parent, AppContext context, DiffSource sourceA, DiffSource sourceB,
                            DiffDefinition definition, boolean configureMode, DiffTab configureTarget,
                            DiffSetupController.TabState restoreState) {
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        DiffSetupController controller = new DiffSetupController(context.workspace(),
                context.settingsStore(), context.diffAsyncRunner());
        if (restoreState != null) {
            controller.restoreFromTab(restoreState);
        } else if (definition != null) {
            controller.loadDefinition(definition);
        } else if (sourceA != null && sourceB != null) {
            controller.startNew(sourceA, sourceB);
        } else {
            List<DiffSource> available = controller.availableSources();
            if (available.isEmpty()) {
                JOptionPane.showMessageDialog(parent, "No base tables are available to compare.",
                        "Compare Tables", JOptionPane.WARNING_MESSAGE);
                return;
            }
            DiffSource a = sourceA != null ? sourceA : available.get(0);
            DiffSource b = sourceB;
            if (b == null) {
                b = a;
                for (DiffSource candidate : available) {
                    if (!candidate.equals(a)) {
                        b = candidate;
                        break;
                    }
                }
            }
            controller.startNew(a, b);
        }
        BiConsumer<DiffResultSession, DiffSetupController.TabState> onResult = (session, state) -> {
            if (configureTarget != null) {
                configureTarget.applyConfiguredResult(session, state);
                if (context.window() != null) {
                    context.window().refreshDiffTabTitle(configureTarget);
                    context.window().refreshExplorer();
                }
            } else if (context.window() != null) {
                context.window().showDiffTab(session, state);
            } else {
                session.dispose();
            }
        };
        DiffSetupDialog dialog = new DiffSetupDialog(owner, context, controller, onResult, null, configureMode);
        if (context.window() != null) {
            context.window().registerDiffController(controller);
        }
        dialog.setVisible(true);
    }

    public static void show(Component parent, AppContext context, DiffSource sourceA, DiffSource sourceB,
                            DiffDefinition definition) {
        show(parent, context, sourceA, sourceB, definition, false, null, null);
    }

    private void buildUi() {
        JPanel content = new JPanel(new BorderLayout(6, 6));
        content.setBorder(UiSizing.emptyBorder(8, 8, 8, 8));
        JPanel top = new JPanel(new GridBagLayout());
        GridBagConstraints gc = new GridBagConstraints();
        gc.insets = new Insets(2, 3, 2, 3);
        gc.anchor = GridBagConstraints.WEST;
        gc.fill = GridBagConstraints.HORIZONTAL;
        int row = 0;
        addRow(top, gc, row++, "Table A:", sourceACombo, "Table B:", sourceBCombo);
        addRow(top, gc, row++, "Name:", nameField, "Saved:", definitionCombo);
        JPanel defButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
        defButtons.add(loadButton);
        defButtons.add(saveButton);
        defButtons.add(saveAsButton);
        defButtons.add(renameButton);
        defButtons.add(deleteButton);
        addWide(top, gc, row++, defButtons);
        JPanel presetPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
        presetPanel.add(new JLabel("Preset:"));
        presetPanel.add(presetCombo);
        presetPanel.add(applyPresetButton);
        presetPanel.add(savePresetButton);
        presetPanel.add(deletePresetButton);
        presetPanel.add(autoMatchButton);
        presetPanel.add(removeRuleButton);
        addWide(top, gc, row++, presetPanel);

        content.add(top, BorderLayout.NORTH);
        configureRulesTable();
        content.add(new JScrollPane(rulesTable), BorderLayout.CENTER);

        JPanel bottom = new JPanel(new BorderLayout());
        JPanel labels = new JPanel(new java.awt.GridLayout(2, 1));
        labels.add(statusLabel);
        warningLabel.setForeground(new java.awt.Color(160, 80, 0));
        labels.add(warningLabel);
        bottom.add(labels, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 2));
        buttons.add(cancelButton);
        buttons.add(compareButton);
        bottom.add(buttons, BorderLayout.EAST);
        content.add(bottom, BorderLayout.SOUTH);
        setContentPane(content);
        UiSizing.setWindowPreferredSize(this, 1050, 620);

        populateSources();
        populateDefinitions();
        populatePresets();
        nameField.setText(controller.definitionName());
        sourceACombo.addActionListener(e -> onSourceChanged(true));
        sourceBCombo.addActionListener(e -> onSourceChanged(false));
        nameField.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override
            public void insertUpdate(javax.swing.event.DocumentEvent e) {
                controller.setDefinitionName(nameField.getText());
            }

            @Override
            public void removeUpdate(javax.swing.event.DocumentEvent e) {
                controller.setDefinitionName(nameField.getText());
            }

            @Override
            public void changedUpdate(javax.swing.event.DocumentEvent e) {
                controller.setDefinitionName(nameField.getText());
            }
        });
        loadButton.addActionListener(e -> loadSelectedDefinition());
        saveButton.addActionListener(e -> doSave(false));
        saveAsButton.addActionListener(e -> doSave(true));
        renameButton.addActionListener(e -> doRename());
        deleteButton.addActionListener(e -> doDelete());
        applyPresetButton.addActionListener(e -> doApplyPreset());
        savePresetButton.addActionListener(e -> doSavePreset());
        deletePresetButton.addActionListener(e -> doDeletePreset());
        autoMatchButton.addActionListener(e -> {
            controller.autoMatch();
            refreshAll();
        });
        removeRuleButton.addActionListener(e -> {
            int rowSelected = rulesTable.getSelectedRow();
            if (rowSelected >= 0) {
                controller.removeRule(rowSelected);
                refreshAll();
            }
        });
        compareButton.addActionListener(e -> {
            lastKeyProblem = null;
            controller.startCompare();
        });
        cancelButton.addActionListener(e -> cancelAndClose());
    }

    private static void addRow(JPanel panel, GridBagConstraints gc, int row,
                               String label1, Component field1, String label2, Component field2) {
        gc.gridy = row;
        gc.gridx = 0;
        gc.weightx = 0;
        panel.add(new JLabel(label1), gc);
        gc.gridx = 1;
        gc.weightx = 0.5;
        panel.add(field1, gc);
        gc.gridx = 2;
        gc.weightx = 0;
        panel.add(new JLabel(label2), gc);
        gc.gridx = 3;
        gc.weightx = 0.5;
        panel.add(field2, gc);
    }

    private static void addWide(JPanel panel, GridBagConstraints gc, int row, Component component) {
        gc.gridy = row;
        gc.gridx = 0;
        gc.gridwidth = 4;
        gc.weightx = 1;
        panel.add(component, gc);
        gc.gridwidth = 1;
    }

    private void configureRulesTable() {
        rulesTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        rulesTable.setRowHeight(24);
        rulesTable.setFillsViewportHeight(true);
        rulesTable.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
        TableColumn bColumn = rulesTable.getColumnModel().getColumn(RuleTableModel.COL_B);
        DefaultCellEditor bEditor = new DefaultCellEditor(new JComboBox<String>());
        bEditor.setClickCountToStart(1);
        bColumn.setCellEditor(bEditor);
        TableColumn modeColumn = rulesTable.getColumnModel().getColumn(RuleTableModel.COL_MODE);
        JComboBox<DiffMatchMode> modeCombo = new JComboBox<>(DiffMatchMode.values());
        DefaultCellEditor modeEditor = new DefaultCellEditor(modeCombo);
        modeEditor.setClickCountToStart(1);
        modeColumn.setCellEditor(modeEditor);
        int[] widths = {160, 160, 48, 60, 88, 170, 80, 80, 95, 150};
        for (int i = 0; i < widths.length && i < rulesTable.getColumnCount(); i++) {
            rulesTable.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }
    }

    private void populateSources() {
        updatingCombos = true;
        try {
            DefaultComboBoxModel<SourceChoice> modelA = new DefaultComboBoxModel<>();
            DefaultComboBoxModel<SourceChoice> modelB = new DefaultComboBoxModel<>();
            for (DiffSource source : controller.availableSources()) {
                modelA.addElement(new SourceChoice(source));
                modelB.addElement(new SourceChoice(source));
            }
            sourceACombo.setModel(modelA);
            sourceBCombo.setModel(modelB);
            DiffConfig config = controller.config();
            if (config != null) {
                selectSource(sourceACombo, config.sourceA());
                selectSource(sourceBCombo, config.sourceB());
                if (config.sourceA() != null && findChoice(sourceACombo, config.sourceA()) == null) {
                    modelA.addElement(new SourceChoice(config.sourceA()));
                }
                if (config.sourceB() != null && findChoice(sourceBCombo, config.sourceB()) == null) {
                    modelB.addElement(new SourceChoice(config.sourceB()));
                }
                selectSource(sourceACombo, config.sourceA());
                selectSource(sourceBCombo, config.sourceB());
            }
        } finally {
            updatingCombos = false;
        }
    }

    private static SourceChoice findChoice(JComboBox<SourceChoice> combo, DiffSource source) {
        for (int i = 0; i < combo.getItemCount(); i++) {
            SourceChoice choice = combo.getItemAt(i);
            if (choice != null && source.equals(choice.source())) {
                return choice;
            }
        }
        return null;
    }

    private static void selectSource(JComboBox<SourceChoice> combo, DiffSource source) {
        if (source == null) {
            return;
        }
        SourceChoice found = findChoice(combo, source);
        if (found != null) {
            combo.setSelectedItem(found);
        }
    }

    private void onSourceChanged(boolean sideA) {
        if (updatingCombos) {
            return;
        }
        SourceChoice a = (SourceChoice) sourceACombo.getSelectedItem();
        SourceChoice b = (SourceChoice) sourceBCombo.getSelectedItem();
        if (a == null || b == null) {
            return;
        }
        controller.setSources(a.source(), b.source());
        populateDefinitions();
        refreshAll();
    }

    private void populateDefinitions() {
        updatingCombos = true;
        try {
            DiffConfig config = controller.config();
            TableRef tableA = config == null || config.sourceA() == null ? null : config.sourceA().table();
            definitionCombo.removeAllItems();
            if (tableA != null) {
                for (DiffDefinition definition : controller.listDefinitions(tableA)) {
                    definitionCombo.addItem(definition.name());
                }
            }
            if (!controller.definitionName().isBlank()) {
                definitionCombo.setSelectedItem(controller.definitionName());
            }
        } catch (RuntimeException e) {
            statusLabel.setText(e.getMessage());
        } finally {
            updatingCombos = false;
        }
    }

    private void populatePresets() {
        updatingCombos = true;
        try {
            presetCombo.removeAllItems();
            for (DiffPreset preset : controller.listPresets()) {
                presetCombo.addItem(preset.name());
            }
        } finally {
            updatingCombos = false;
        }
    }

    private void loadSelectedDefinition() {
        Object selected = definitionCombo.getSelectedItem();
        DiffConfig config = controller.config();
        if (selected == null || config == null || config.sourceA() == null) {
            return;
        }
        try {
            controller.loadDefinition(config.sourceA().table(), selected.toString());
            nameField.setText(controller.definitionName());
            populateSources();
            refreshAll();
        } catch (RuntimeException e) {
            showError(e.getMessage());
        }
    }

    private void doSave(boolean saveAs) {
        try {
            boolean saved = saveAs ? controller.saveAs(nameField.getText(), askOverwriteIfNeeded())
                    : controller.saveCurrent(false);
            if (saved) {
                populateDefinitions();
                refreshAll();
            }
        } catch (DiffSetupController.RequiresOverwriteException e) {
            if (confirmOverwrite(e.getMessage())) {
                controller.saveAs(nameField.getText(), true);
                populateDefinitions();
                refreshAll();
            }
        } catch (RuntimeException e) {
            showError(e.getMessage());
        }
    }

    private boolean askOverwriteIfNeeded() {
        return false;
    }

    private boolean confirmOverwrite(String message) {
        return JOptionPane.showConfirmDialog(this, message + "\nOverwrite?", "Confirm Overwrite",
                JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.YES_OPTION;
    }

    private void doRename() {
        try {
            if (controller.renameLoadedDefinition(nameField.getText())) {
                populateDefinitions();
                refreshAll();
            }
        } catch (RuntimeException e) {
            showError(e.getMessage());
        }
    }

    private void doDelete() {
        DiffConfig config = controller.config();
        Object selected = definitionCombo.getSelectedItem();
        if (config == null || config.sourceA() == null || selected == null) {
            return;
        }
        if (JOptionPane.showConfirmDialog(this, "Delete diff definition \"" + selected + "\"?",
                "Delete Diff Definition", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE)
                != JOptionPane.YES_OPTION) {
            return;
        }
        try {
            controller.deleteDefinition(config.sourceA().table(), selected.toString());
            populateDefinitions();
            refreshAll();
        } catch (RuntimeException e) {
            showError(e.getMessage());
        }
    }

    private void doApplyPreset() {
        Object selected = presetCombo.getSelectedItem();
        if (selected == null) {
            return;
        }
        DiffSetupController.ApplyOutcome outcome = controller.applyPreset(selected.toString());
        if (!outcome.applied()) {
            showError(String.join("\n", outcome.warnings()));
        } else if (!outcome.warnings().isEmpty()) {
            warningLabel.setText("<html>Preset applied with warnings: "
                    + escapeHtml(String.join("; ", outcome.warnings())) + "</html>");
        }
        populateSources();
        refreshAll();
    }

    private void doSavePreset() {
        String suggested = nameField.getText().isBlank() ? "Preset" : nameField.getText().trim();
        String name = JOptionPane.showInputDialog(this, "Global preset name:", suggested);
        if (name == null) {
            return;
        }
        try {
            if (!controller.savePreset(name, false)) {
                statusLabel.setText(controller.validationError() == null
                        ? "Preset was not saved" : controller.validationError());
            } else {
                populatePresets();
                presetCombo.setSelectedItem(name.trim());
            }
        } catch (DiffSetupController.RequiresOverwriteException e) {
            if (confirmOverwrite(e.getMessage())) {
                controller.savePreset(name, true);
                populatePresets();
                presetCombo.setSelectedItem(name.trim());
            }
        } catch (RuntimeException e) {
            showError(e.getMessage());
        }
    }

    private void doDeletePreset() {
        Object selected = presetCombo.getSelectedItem();
        if (selected == null) {
            return;
        }
        if (JOptionPane.showConfirmDialog(this, "Delete global diff preset \"" + selected + "\"?",
                "Delete Preset", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE)
                != JOptionPane.YES_OPTION) {
            return;
        }
        controller.deletePreset(selected.toString());
        populatePresets();
    }

    private void refreshAll() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::refreshAll);
            return;
        }
        DiffConfig config = controller.config();
        if (config != null) {
            updatingCombos = true;
            try {
                selectSource(sourceACombo, config.sourceA());
                selectSource(sourceBCombo, config.sourceB());
            } finally {
                updatingCombos = false;
            }
        }
        populateBChoices();
        ruleModel.fireTableDataChanged();
        updateStatusAndButtons();
    }

    private void populateBChoices() {
        TableColumn bColumn = rulesTable.getColumnModel().getColumn(RuleTableModel.COL_B);
        if (bColumn.getCellEditor() instanceof DefaultCellEditor editor
                && editor.getComponent() instanceof JComboBox rawCombo) {
            @SuppressWarnings("unchecked")
            JComboBox<String> combo = (JComboBox<String>) rawCombo;
            combo.removeAllItems();
            combo.addItem("");
            TableMeta metaB = controller.metaB();
            if (metaB != null) {
                for (ColumnMeta column : metaB.columns()) {
                    combo.addItem(column.name());
                }
            }
        }
    }

    private void updateStatusAndButtons() {
        String validation = controller.validate();
        List<String> unresolved = controller.unresolvedDescriptions();
        boolean busy = controller.isBusy();
        if (busy) {
            statusLabel.setText("Working…");
        } else if (!unresolved.isEmpty()) {
            statusLabel.setText("Unresolved: " + String.join("; ", unresolved));
        } else if (validation != null) {
            statusLabel.setText("Invalid: " + validation);
        } else if (controller.config().effectiveKeyRules().isEmpty()) {
            statusLabel.setText("Warning: no key columns are selected (Compare will ask how to proceed)");
        } else {
            statusLabel.setText("Ready");
        }
        sourceACombo.setEnabled(!busy);
        sourceBCombo.setEnabled(!busy);
        nameField.setEnabled(!busy);
        definitionCombo.setEnabled(!busy);
        loadButton.setEnabled(!busy);
        presetCombo.setEnabled(!busy);
        applyPresetButton.setEnabled(!busy);
        savePresetButton.setEnabled(!busy);
        deletePresetButton.setEnabled(!busy);
        autoMatchButton.setEnabled(!busy);
        removeRuleButton.setEnabled(!busy && rulesTable.getSelectedRow() >= 0);
        compareButton.setEnabled(controller.canCompare());
        if (!controller.warnings().isEmpty()) {
            warningLabel.setText("<html>Warnings: "
                    + escapeHtml(String.join("; ", controller.warnings())) + "</html>");
        } else if (warningLabel.getText() != null && warningLabel.getText().startsWith("<html>Warnings:")) {
            warningLabel.setText(" ");
        }
        saveButton.setEnabled(controller.canSave());
        saveAsButton.setEnabled(controller.canSaveAs());
        renameButton.setEnabled(!controller.isDraft() && !busy);
        deleteButton.setEnabled(!busy && (!controller.isDraft() || definitionCombo.getSelectedItem() != null));
        setCursor(controller.isBusy() ? java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.WAIT_CURSOR)
                : java.awt.Cursor.getDefaultCursor());
    }

    private static String escapeHtml(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private void showError(String message) {
        statusLabel.setText(message == null ? "Error" : message);
        JOptionPane.showMessageDialog(this, message == null ? "Error" : message, "Table Diff",
                JOptionPane.WARNING_MESSAGE);
    }

    private void cancelAndClose() {
        if (finished) {
            return;
        }
        finished = true;
        if (context.window() != null) {
            context.window().unregisterDiffController(controller);
        }
        controller.close();
        if (onClosed != null) {
            onClosed.run();
        }
        dispose();
    }

    // ---- controller listener ----

    @Override
    public void onStateChanged() {
        refreshAll();
    }

    @Override
    public void onKeyProblem(DiffKeyProblem problem) {
        lastKeyProblem = problem;
        KeyFallbackDialog.show(this, controller, problem);
    }

    @Override
    public void onResultReady(DiffResultSession result) {
        if (finished) {
            result.dispose();
            return;
        }
        finished = true;
        DiffSetupController.TabState state = controller.tabState();
        controller.setListener(new DiffSetupController.Listener() {
        });
        if (context.window() != null) {
            context.window().unregisterDiffController(controller);
        }
        controller.close();
        dispose();
        onResult.accept(result, state);
    }

    @Override
    public void onError(String message) {
        showError(message);
    }

    @Override
    public void onCancelled() {
        if (statusLabel != null) {
            statusLabel.setText("Cancelled");
        }
    }

    @Override
    public void onRedefineKeyRequested() {
        refreshAll();
    }

    @Override
    public void onDefinitionsChanged() {
        Runnable refresh = () -> {
            populateDefinitions();
            refreshAll();
            context.workspaceStateChanged();
            if (context.window() != null) {
                context.window().updateTitle();
                context.window().updateActions();
                context.window().refreshExplorer();
            }
        };
        if (SwingUtilities.isEventDispatchThread()) {
            refresh.run();
        } else {
            SwingUtilities.invokeLater(refresh);
        }
    }

    @Override
    public void onDefinitionRenamed(net.weichware.jtable.model.TableRef tableA, String oldName, String newName) {
        if (context.window() != null) {
            context.window().diffDefinitionRenamed(tableA, oldName, newName);
        }
    }

    @Override
    public void onDefinitionDeleted(net.weichware.jtable.model.TableRef tableA, String name) {
        if (context.window() != null) {
            context.window().diffDefinitionDeleted(tableA, name);
        }
    }

    private final class RuleTableModel extends AbstractTableModel {
        static final int COL_A = 0;
        static final int COL_B = 1;
        static final int COL_KEY = 2;
        static final int COL_IGNORED = 3;
        static final int COL_UNIMPORTANT = 4;
        static final int COL_MODE = 5;
        static final int COL_ABS = 6;
        static final int COL_REL = 7;
        static final int COL_BLANK = 8;
        static final int COL_STATUS = 9;
        private final String[] headers = {"Table A column", "Table B column", "Key", "Ignored",
                "Unimportant", "Mode", "Abs tolerance", "Rel tolerance", "Blank = NULL", "Status"};

        private List<DiffColumnRule> rules() {
            DiffConfig config = controller.config();
            return config == null ? List.of() : config.rules();
        }

        @Override
        public int getRowCount() {
            return rules().size();
        }

        @Override
        public int getColumnCount() {
            return headers.length;
        }

        @Override
        public String getColumnName(int column) {
            return headers[column];
        }

        @Override
        public Class<?> getColumnClass(int columnIndex) {
            return switch (columnIndex) {
                case COL_KEY, COL_IGNORED, COL_UNIMPORTANT, COL_BLANK -> Boolean.class;
                case COL_MODE -> DiffMatchMode.class;
                default -> String.class;
            };
        }

        @Override
        public boolean isCellEditable(int rowIndex, int columnIndex) {
            if (controller.isBusy() || rowIndex >= rules().size()) {
                return false;
            }
            DiffColumnRule rule = rules().get(rowIndex);
            return switch (columnIndex) {
                case COL_B, COL_IGNORED, COL_UNIMPORTANT -> true;
                case COL_KEY -> rule.mapped() && !rule.ignored() && !rule.unimportant();
                case COL_MODE -> rule.mapped() && !rule.ignored();
                case COL_ABS, COL_REL -> rule.mapped() && !rule.ignored() && rule.mode().numericTolerance();
                case COL_BLANK -> rule.mapped() && !rule.ignored() && !rule.mode().isExact();
                default -> false;
            };
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            List<DiffColumnRule> current = rules();
            if (rowIndex < 0 || rowIndex >= current.size()) {
                return "";
            }
            DiffColumnRule rule = current.get(rowIndex);
            return switch (columnIndex) {
                case COL_A -> rule.columnA() == null ? "" : rule.columnA();
                case COL_B -> rule.columnB() == null ? "" : rule.columnB();
                case COL_KEY -> rule.key();
                case COL_IGNORED -> rule.ignored();
                case COL_UNIMPORTANT -> rule.unimportant();
                case COL_MODE -> rule.mode();
                case COL_ABS -> rule.mode().numericTolerance()
                        ? rule.effectiveAbsoluteTolerance().toPlainString() : "";
                case COL_REL -> rule.mode().numericTolerance()
                        ? rule.effectiveRelativeTolerance().toPlainString() : "";
                case COL_BLANK -> rule.blankEqualsNull();
                case COL_STATUS -> statusFor(rule);
                default -> "";
            };
        }

        private String statusFor(DiffColumnRule rule) {
            List<String> unresolved = controller.unresolvedDescriptions();
            if (rule.columnA() != null && controller.metaA() != null
                    && DiffColumnMatcher.findIgnoreCase(controller.metaA(), rule.columnA()) == null) {
                return "A column missing";
            }
            if (rule.columnB() != null && controller.metaB() != null
                    && DiffColumnMatcher.findIgnoreCase(controller.metaB(), rule.columnB()) == null) {
                return "B column missing";
            }
            if (rule.columnA() == null && rule.columnB() != null) {
                return "B only";
            }
            if (rule.columnA() != null && rule.columnB() == null) {
                return "A only";
            }
            if (rule.newColumn()) {
                return "New column";
            }
            if (rule.unmatched()) {
                return "Unmatched";
            }
            return "Mapped";
        }

        @Override
        public void setValueAt(Object aValue, int rowIndex, int columnIndex) {
            if (rowIndex < 0 || rowIndex >= rules().size()) {
                return;
            }
            DiffColumnRule rule = rules().get(rowIndex);
            try {
                switch (columnIndex) {
                    case COL_B -> controller.remapBColumn(rowIndex,
                            aValue == null || aValue.toString().isBlank() ? null : aValue.toString());
                    case COL_KEY -> controller.setKey(rowIndex, Boolean.TRUE.equals(aValue));
                    case COL_IGNORED -> controller.setIgnored(rowIndex, Boolean.TRUE.equals(aValue));
                    case COL_UNIMPORTANT -> controller.setUnimportant(rowIndex, Boolean.TRUE.equals(aValue));
                    case COL_MODE -> controller.setMode(rowIndex,
                            aValue instanceof DiffMatchMode mode ? mode : DiffMatchMode.EXACT);
                    case COL_ABS -> controller.setAbsoluteTolerance(rowIndex, parseTolerance(aValue));
                    case COL_REL -> controller.setRelativeTolerance(rowIndex, parseTolerance(aValue));
                    case COL_BLANK -> controller.setBlankEqualsNull(rowIndex, Boolean.TRUE.equals(aValue));
                    default -> {
                    }
                }
            } catch (RuntimeException e) {
                showError(e.getMessage());
            }
            refreshAll();
        }

        private BigDecimal parseTolerance(Object value) {
            String text = value == null ? "" : value.toString().trim();
            if (text.isEmpty()) {
                return BigDecimal.ZERO;
            }
            try {
                return new BigDecimal(text);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Tolerance must be a number: " + text);
            }
        }
    }
}
