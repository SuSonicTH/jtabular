package net.weichware.jtable.views;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.SchemaIntrospector;
import net.weichware.jtable.model.StyleOperator;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.model.TypeConverter;
import net.weichware.jtable.ui.WaitCursor;

import net.weichware.jtable.ui.Dialogs;
import net.weichware.jtable.ui.DialogButtons;
import net.weichware.jtable.ui.FormLayout;
import net.weichware.jtable.ui.TableSupport;
import net.weichware.jtable.ui.ThemeColors;
import net.weichware.jtable.ui.UiSizing;
import net.weichware.jtable.ui.WrapLayout;
import javax.swing.BorderFactory;
import javax.swing.DefaultCellEditor;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableColumn;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Visual view builder/editor with Builder and SQL tabs. Builder mode persists builder JSON
 * and regenerates SQL; editing SQL is a one-way escape that discards builder metadata.
 */
public final class ViewBuilderDialog {

    private final Component parent;
    private final AppContext context;
    private final TableRef baseTable;
    private final ViewDefinition original;
    private final Runnable onSaved;
    private final Map<String, TableMeta> metas = new LinkedHashMap<>();
    private final Map<String, TableRef> refsByDisplayName = new LinkedHashMap<>();
    private TableMeta baseMeta;

    private final JDialog dialog;
    private final FormLayout topForm = new FormLayout();
    private final JButton switchToSqlButton = new JButton("Edit SQL (switches to SQL mode)…");
    private final JTextField nameField = new JTextField(22);
    private final JCheckBox defaultCheck = new JCheckBox("Default view for this table");
    private final JLabel modeLabel = new JLabel();
    private final JTextField baseAliasField = new JTextField(10);
    private final JoinModel joinModel = new JoinModel();
    private final JTable joinsTable = new JTable(joinModel);
    private final DefaultListModel<AvailableColumn> availableModel = new DefaultListModel<>();
    private final JList<AvailableColumn> availableList = new JList<>(availableModel);
    private final ColumnSelectionModel columnModel = new ColumnSelectionModel();
    private final JTable columnsTable = new JTable(columnModel);
    private final FilterModel filterModel = new FilterModel();
    private final JTable filtersTable = new JTable(filterModel);
    private final JTextArea sqlArea = new JTextArea(12, 70);
    private final JTabbedPane editorTabs = new JTabbedPane();
    private final PreviewModel previewModel = new PreviewModel();
    private final JTable previewTable = new JTable(previewModel);
    private final JLabel statusLabel = new JLabel(" ");
    private final JLabel sqlErrorLabel = new JLabel(" ");
    private final JButton saveButton = new JButton("Save");
    private final JButton previewButton = new JButton("Preview");
    private final JButton cancelButton = new JButton("Cancel");
    private boolean disposed;

    private String sourceMode;
    private ViewBuilderSpec spec;
    private String lastGeneratedSql = "";
    private boolean updatingSqlArea;
    private boolean updatingMode;

    private record AvailableColumn(String alias, String column) {
        @Override
        public String toString() {
            return alias + "." + column;
        }
    }

    private ViewBuilderDialog(Component parent, AppContext context, TableRef baseTable, ViewDefinition original,
                              Runnable onSaved) {
        this.parent = parent;
        this.context = context;
        this.baseTable = baseTable;
        this.original = original;
        this.onSaved = onSaved;
        loadTableMetadata();
        this.baseMeta = metas.get(baseTable.displayName());
        String title = original == null ? "New View — " + baseTable.displayName()
                : "Edit View \"" + original.name() + "\" on " + baseTable.displayName();
        this.dialog = Dialogs.modal(parent, title);
        this.dialog.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent e) {
                disposed = true;
            }
        });
        initializeState();
        buildUi();
        applyModeUi();
        rebuildAvailableColumns();
        refreshGeneratedSql();
        syncSqlAreaFromModel();
    }

    public static void showCreate(Component parent, AppContext context, TableRef table, Runnable onSaved) {
        new ViewBuilderDialog(parent, context, table, null, onSaved).show();
    }

    public static void showEdit(Component parent, AppContext context, TableRef table, ViewDefinition view,
                                Runnable onSaved) {
        new ViewBuilderDialog(parent, context, table, view, onSaved).show();
    }

    private void show() {
        syncSqlAreaFromModel();
        DialogButtons.setDefaultButton(dialog.getRootPane(), saveButton);
        Dialogs.installKeyboard(dialog.getRootPane(), saveButton, dialog::dispose);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(820, 600),
                UiSizing.logicalDimension(1080, 780));
        Dialogs.firstFocus(dialog, nameField);
        dialog.setLocationRelativeTo(parent);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
    }

    private void loadTableMetadata() {
        try {
            context.workspace().withConnection(connection -> {
                for (TableRef ref : SchemaIntrospector.listTables(connection)) {
                    TableMeta meta = SchemaIntrospector.loadTable(connection, ref);
                    metas.put(ref.displayName(), meta);
                    refsByDisplayName.put(ref.displayName(), ref);
                }
                return null;
            });
        } catch (RuntimeException ignored) {
            // Validation will surface any unavailable base table.
        }
        if (!metas.containsKey(baseTable.displayName())) {
            TableMeta meta = metas.get(baseTable.displayName());
            if (meta == null) {
                metas.put(baseTable.displayName(), null);
                refsByDisplayName.put(baseTable.displayName(), baseTable);
            }
        }
    }

    private void initializeState() {
        if (original != null) {
            nameField.setText(original.name());
            nameField.setEnabled(false);
            defaultCheck.setSelected(original.isDefault());
            sourceMode = original.isBuilderMode() ? ViewDefinition.MODE_BUILDER : ViewDefinition.MODE_SQL;
            if (original.isBuilderMode()) {
                try {
                    spec = ViewBuilderSql.fromJson(original.builderJson());
                    lastGeneratedSql = original.sqlText();
                } catch (IllegalArgumentException e) {
                    spec = new ViewBuilderSpec("t1", List.of(),
                            List.of(), List.of());
                    sourceMode = ViewDefinition.MODE_SQL;
                }
            } else {
                spec = new ViewBuilderSpec("t1", List.of(), List.of(), List.of());
                lastGeneratedSql = original.sqlText();
            }
        } else {
            nameField.setText("");
            nameField.setEnabled(true);
            sourceMode = ViewDefinition.MODE_BUILDER;
            spec = ViewBuilderSql.defaultSpec(baseTable, baseMeta);
            lastGeneratedSql = "";
        }
        baseAliasField.setText(ViewBuilderSql.effectiveBaseAlias(spec));
        joinModel.setJoins(spec.joins());
        columnModel.setColumns(spec.columns());
        filterModel.setFilters(spec.filters());
        if (ViewDefinition.MODE_SQL.equals(sourceMode)) {
            lastGeneratedSql = original == null ? "" : original.sqlText();
        } else if (lastGeneratedSql.isBlank()) {
            try {
                lastGeneratedSql = ViewBuilderSql.generateSql(baseTable, spec);
            } catch (IllegalArgumentException e) {
                lastGeneratedSql = "";
            }
        }
    }

    private void buildUi() {
        nameField.setToolTipText("Unique view name for this table (not blank, not the _jtabular_ prefix)");
        topForm.setBorder(UiSizing.emptyBorder(6, 8, 0, 8));
        topForm.addRow("name", "Name:", nameField, null);
        JPanel topFlags = new JPanel(new WrapLayout(FlowLayout.LEFT, UiSizing.px(6), UiSizing.px(2)));
        topFlags.add(defaultCheck);
        topFlags.add(modeLabel);
        topForm.addFullRow(topFlags);
        JPanel top = topForm;

        baseAliasField.getDocument().addDocumentListener(simpleListener(this::onBuilderPieceChanged));
        joinModel.listener = this::onBuilderPieceChanged;
        columnModel.listener = this::onBuilderPieceChanged;
        filterModel.listener = this::onBuilderPieceChanged;

        TableSupport.configure(joinsTable, true);
        TableColumn typeCol = joinsTable.getColumnModel().getColumn(0);
        typeCol.setCellEditor(new DefaultCellEditor(new JComboBox<>(ViewBuilderSpec.JoinType.values())));
        JComboBox<String> tableCombo = new JComboBox<>(refsByDisplayName.keySet().toArray(new String[0]));
        tableCombo.setEditable(true);
        joinsTable.getColumnModel().getColumn(1).setCellEditor(new DefaultCellEditor(tableCombo));
        UiSizing.setColumnPreferredWidth(joinsTable.getColumnModel().getColumn(0), 75);
        UiSizing.setColumnPreferredWidth(joinsTable.getColumnModel().getColumn(1), 160);
        UiSizing.setColumnPreferredWidth(joinsTable.getColumnModel().getColumn(2), 70);
        JButton addJoin = new JButton("Add Join");
        JButton removeJoin = new JButton("Remove");
        JButton editConditions = new JButton("Conditions…");
        addJoin.addActionListener(e -> {
            stopEditing(joinsTable);
            String alias = ViewBuilderSql.uniqueJoinAlias(currentSpec());
            String defaultTable = refsByDisplayName.isEmpty() ? baseTable.displayName() : baseTable.displayName();
            TableRef ref = refsByDisplayName.getOrDefault(defaultTable, baseTable);
            joinModel.add(new ViewBuilderSpec.Join(ViewBuilderSpec.JoinType.INNER, ref.schema(), ref.name(),
                    alias, List.of()));
            int row = joinModel.getRowCount() - 1;
            joinsTable.getSelectionModel().setSelectionInterval(row, row);
            onBuilderPieceChanged();
        });
        removeJoin.addActionListener(e -> {
            stopEditing(joinsTable);
            int row = joinsTable.getSelectedRow();
            if (row >= 0) {
                joinModel.remove(row);
                rebuildAvailableColumns();
                onBuilderPieceChanged();
            }
        });
        editConditions.addActionListener(e -> {
            stopEditing(joinsTable);
            int row = joinsTable.getSelectedRow();
            if (row < 0) {
                Dialogs.showMessage(dialog, "Join Conditions", "Select a join first.");
                return;
            }
            editJoinConditions(row);
        });
        JPanel joinButtons = new JPanel(new WrapLayout(FlowLayout.LEFT, UiSizing.px(4), UiSizing.px(2)));
        joinButtons.add(addJoin);
        joinButtons.add(removeJoin);
        joinButtons.add(editConditions);
        JPanel joinsPanel = new JPanel(new BorderLayout());
        joinsPanel.add(new JScrollPane(joinsTable), BorderLayout.CENTER);
        joinsPanel.add(joinButtons, BorderLayout.SOUTH);

        JPanel joinsSection = new JPanel(new BorderLayout(4, 4));
        JPanel baseRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        baseRow.add(new JLabel("Base table: " + baseTable.displayName() + "  Alias:"));
        baseRow.add(baseAliasField);
        joinsSection.add(baseRow, BorderLayout.NORTH);
        joinsSection.add(joinsPanel, BorderLayout.CENTER);
        joinsSection.setBorder(BorderFactory.createTitledBorder("Joins"));

        availableList.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        availableList.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 2) {
                    addSelectedAvailableColumns();
                }
            }
        });
        JButton addColumns = new JButton("Add →");
        addColumns.addActionListener(e -> addSelectedAvailableColumns());
        JPanel availablePanel = new JPanel(new BorderLayout());
        availablePanel.add(new JLabel("Available columns"), BorderLayout.NORTH);
        availablePanel.add(new JScrollPane(availableList), BorderLayout.CENTER);
        availablePanel.add(addColumns, BorderLayout.SOUTH);

        TableSupport.configure(columnsTable, true);
        UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(0), 70);
        UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(1), 140);
        UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(2), 160);
        JButton removeColumn = new JButton("Remove");
        JButton upColumn = new JButton("Up");
        JButton downColumn = new JButton("Down");
        removeColumn.addActionListener(e -> {
            stopEditing(columnsTable);
            int row = columnsTable.getSelectedRow();
            if (row >= 0) {
                columnModel.remove(row);
                onBuilderPieceChanged();
            }
        });
        upColumn.addActionListener(e -> {
            stopEditing(columnsTable);
            moveColumnRow(-1);
        });
        downColumn.addActionListener(e -> {
            stopEditing(columnsTable);
            moveColumnRow(1);
        });
        JPanel selectedButtons = new JPanel(new WrapLayout(FlowLayout.LEFT, UiSizing.px(4), UiSizing.px(2)));
        selectedButtons.add(removeColumn);
        selectedButtons.add(upColumn);
        selectedButtons.add(downColumn);
        JPanel selectedPanel = new JPanel(new BorderLayout());
        selectedPanel.add(new JLabel("Selected output columns (order = list order; edit output alias)"),
                BorderLayout.NORTH);
        selectedPanel.add(new JScrollPane(columnsTable), BorderLayout.CENTER);
        selectedPanel.add(selectedButtons, BorderLayout.SOUTH);
        JPanel columnsSection = new JPanel(new BorderLayout(6, 0));
        columnsSection.add(availablePanel, BorderLayout.WEST);
        columnsSection.add(selectedPanel, BorderLayout.CENTER);
        columnsSection.setBorder(BorderFactory.createTitledBorder("Column picker"));
        UiSizing.setPreferredSize(columnsSection, 850, 180);

        TableSupport.configure(filtersTable, true);
        JComboBox<StyleOperator> operatorCombo = new JComboBox<>(StyleOperator.values());
        filtersTable.getColumnModel().getColumn(2).setCellEditor(new DefaultCellEditor(operatorCombo));
        JComboBox<DataCategory> typeCombo = new JComboBox<>(DataCategory.values());
        filtersTable.getColumnModel().getColumn(5).setCellEditor(new DefaultCellEditor(typeCombo));
        UiSizing.setColumnPreferredWidth(filtersTable.getColumnModel().getColumn(0), 60);
        UiSizing.setColumnPreferredWidth(filtersTable.getColumnModel().getColumn(1), 110);
        UiSizing.setColumnPreferredWidth(filtersTable.getColumnModel().getColumn(2), 95);
        UiSizing.setColumnPreferredWidth(filtersTable.getColumnModel().getColumn(3), 120);
        UiSizing.setColumnPreferredWidth(filtersTable.getColumnModel().getColumn(4), 120);
        UiSizing.setColumnPreferredWidth(filtersTable.getColumnModel().getColumn(5), 90);
        JButton addFilter = new JButton("Add Filter");
        JButton removeFilter = new JButton("Remove");
        addFilter.addActionListener(e -> {
            stopEditing(filtersTable);
            filterModel.add(new ViewBuilderSpec.Filter("t1", "", StyleOperator.EQ.name(), "", "",
                    DataCategory.TEXT));
            int row = filterModel.getRowCount() - 1;
            filtersTable.getSelectionModel().setSelectionInterval(row, row);
            onBuilderPieceChanged();
        });
        removeFilter.addActionListener(e -> {
            stopEditing(filtersTable);
            int row = filtersTable.getSelectedRow();
            if (row >= 0) {
                filterModel.remove(row);
                onBuilderPieceChanged();
            }
        });
        JPanel filterButtons = new JPanel(new WrapLayout(FlowLayout.LEFT, UiSizing.px(4), UiSizing.px(2)));
        filterButtons.add(addFilter);
        filterButtons.add(removeFilter);
        JPanel filtersSection = new JPanel(new BorderLayout());
        filtersSection.add(new JScrollPane(filtersTable), BorderLayout.CENTER);
        filtersSection.add(filterButtons, BorderLayout.SOUTH);
        filtersSection.setBorder(BorderFactory.createTitledBorder("Base filter conditions (AND-ed into SQL WHERE)"));
        UiSizing.setPreferredSize(filtersSection, 850, 150);

        JPanel builderPanel = new JPanel(new BorderLayout(4, 4));
        JSplitPane lower = new JSplitPane(JSplitPane.VERTICAL_SPLIT, columnsSection, filtersSection);
        lower.setResizeWeight(0.55);
        lower.setContinuousLayout(true);
        UiSizing.setDividerFraction(lower, 0.55);
        JSplitPane builderSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, joinsSection, lower);
        builderSplit.setResizeWeight(0.45);
        builderSplit.setContinuousLayout(true);
        UiSizing.setDividerFraction(builderSplit, 0.45);
        builderPanel.add(builderSplit, BorderLayout.CENTER);
        JLabel builderHint = new JLabel("Edited SQL switches this view to SQL mode permanently and discards "
                + "builder settings. Filter values are rendered as typed H2 literals.");
        builderHint.setBorder(UiSizing.emptyBorder(4, 6, 4, 6));
        builderPanel.add(builderHint, BorderLayout.SOUTH);

        UiSizing.keepMonospacedFont(sqlArea);
        sqlArea.setLineWrap(false);
        sqlArea.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                sqlAreaEdited();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                sqlAreaEdited();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                sqlAreaEdited();
            }
        });
        JPanel sqlPanel = new JPanel(new BorderLayout());
        JLabel sqlHint = new JLabel("Editable SQL (SELECT / WITH query). SQL mode is permanent and discards "
                + "builder settings.");
        sqlHint.setBorder(UiSizing.emptyBorder(4, 6, 4, 6));
        switchToSqlButton.addActionListener(e -> switchToSqlMode());
        JPanel sqlNorth = new JPanel(new BorderLayout());
        sqlNorth.add(sqlHint, BorderLayout.CENTER);
        JPanel sqlButtonRow = DialogButtons.panel(DialogButtons.secondary(switchToSqlButton));
        sqlNorth.add(sqlButtonRow, BorderLayout.EAST);
        sqlPanel.add(sqlNorth, BorderLayout.NORTH);
        sqlPanel.add(new JScrollPane(sqlArea), BorderLayout.CENTER);

        editorTabs.addTab("Builder", builderPanel);
        editorTabs.addTab("SQL", sqlPanel);

        previewTable.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        previewModel.setFormats(context.workspace().displayFormats());
        JPanel previewPanel = new JPanel(new BorderLayout());
        previewPanel.add(new JLabel("Preview (first 50 rows)"), BorderLayout.NORTH);
        previewPanel.add(new JScrollPane(previewTable), BorderLayout.CENTER);
        UiSizing.setPreferredSize(previewPanel, 860, 150);

        UiSizing.setMinimumSize(editorTabs, 400, 220);
        UiSizing.setMinimumSize(previewPanel, 400, 120);
        JSplitPane centerSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, editorTabs, previewPanel);
        centerSplit.setResizeWeight(0.75);
        centerSplit.setContinuousLayout(true);
        UiSizing.setDividerFraction(centerSplit, 0.75);

        previewButton.addActionListener(e -> runPreview());
        saveButton.addActionListener(e -> save());
        cancelButton.addActionListener(e -> dialog.dispose());
        sqlErrorLabel.setBorder(UiSizing.emptyBorder(2, 6, 2, 6));
        sqlErrorLabel.setForeground(ThemeColors.errorForeground());
        statusLabel.setForeground(ThemeColors.mutedForeground());
        JPanel south = new JPanel(new BorderLayout());
        JPanel statusRow = new JPanel(new BorderLayout());
        statusRow.add(sqlErrorLabel, BorderLayout.CENTER);
        statusRow.add(statusLabel, BorderLayout.EAST);
        JPanel buttons = DialogButtons.panel(
                DialogButtons.primary(saveButton),
                DialogButtons.secondary(previewButton),
                DialogButtons.cancel(cancelButton));
        south.add(statusRow, BorderLayout.NORTH);
        south.add(buttons, BorderLayout.SOUTH);

        JPanel content = new JPanel(new BorderLayout());
        content.add(top, BorderLayout.NORTH);
        content.add(centerSplit, BorderLayout.CENTER);
        content.add(south, BorderLayout.SOUTH);
        dialog.setContentPane(content);
    }

    private static DocumentListener simpleListener(Runnable action) {
        return new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                action.run();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                action.run();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                action.run();
            }
        };
    }

    private static void stopEditing(JTable table) {
        if (table.isEditing()) {
            table.getCellEditor().stopCellEditing();
        }
    }

    private void applyModeUi() {
        updatingMode = true;
        try {
            boolean builder = ViewDefinition.MODE_BUILDER.equals(sourceMode);
            modeLabel.setText(builder ? "Builder mode" : "SQL mode (one-way; builder metadata discarded)");
            editorTabs.setEnabledAt(0, builder);
            if (!builder) {
                editorTabs.setSelectedIndex(1);
            }
            baseAliasField.setEnabled(builder);
            sqlArea.setEditable(!builder);
            switchToSqlButton.setVisible(builder);
            switchToSqlButton.setEnabled(builder);
        } finally {
            updatingMode = false;
        }
    }

    private ViewBuilderSpec currentSpec() {
        List<ViewBuilderSpec.Join> joins = joinModel.joins();
        if (!refsByDisplayName.isEmpty()) {
            // resolve join table refs already stored in join rows
        }
        return new ViewBuilderSpec(baseAliasField.getText(), joins, columnModel.columns(), filterModel.filters());
    }

    private void onBuilderPieceChanged() {
        if (updatingMode) {
            return;
        }
        spec = currentSpec();
        if (ViewDefinition.MODE_BUILDER.equals(sourceMode)) {
            refreshGeneratedSql();
        }
        rebuildAvailableColumns();
    }

    private void refreshGeneratedSql() {
        if (!ViewDefinition.MODE_BUILDER.equals(sourceMode)) {
            return;
        }
        try {
            String generated = ViewBuilderSql.generateSql(baseTable, currentSpec());
            lastGeneratedSql = generated;
            sqlErrorLabel.setText(" ");
            syncSqlAreaFromModel();
        } catch (IllegalArgumentException e) {
            String message = e.getMessage() == null ? "Builder specification is incomplete" : e.getMessage();
            sqlErrorLabel.setText("Builder: " + message.replace('\n', ' '));
        }
    }

    private void syncSqlAreaFromModel() {
        updatingSqlArea = true;
        try {
            String desired = ViewDefinition.MODE_SQL.equals(sourceMode) ? lastGeneratedSql : lastGeneratedSql;
            if (!sqlArea.getText().equals(desired)) {
                sqlArea.setText(desired);
            }
        } finally {
            updatingSqlArea = false;
        }
    }

    private void sqlAreaEdited() {
        if (updatingSqlArea || updatingMode) {
            return;
        }
        if (ViewDefinition.MODE_SQL.equals(sourceMode)) {
            lastGeneratedSql = sqlArea.getText();
        }
    }

    private void switchToSqlMode() {
        if (!ViewDefinition.MODE_BUILDER.equals(sourceMode)) {
            return;
        }
        if (!Dialogs.confirmDestructive(dialog, "Switch to SQL Mode",
                "Editing SQL switches this view to SQL mode permanently and discards the builder "
                        + "settings. Continue and switch to SQL mode?", "Switch to SQL Mode")) {
            return;
        }
        sourceMode = ViewDefinition.MODE_SQL;
        lastGeneratedSql = sqlArea.getText();
        applyModeUi();
        sqlErrorLabel.setText("SQL mode: builder settings will be discarded on save");
        Dialogs.focusComponent(sqlArea);
    }

    private void rebuildAvailableColumns() {
        spec = currentSpec();
        DefaultListModel<AvailableColumn> updated = new DefaultListModel<>();
        List<String> aliases = ViewBuilderSql.aliases(spec);
        for (int i = 0; i < aliases.size(); i++) {
            String alias = aliases.get(i);
            TableMeta meta;
            if (i == 0) {
                meta = baseMeta;
            } else {
                ViewBuilderSpec.Join join = spec.joins().get(i - 1);
                String display = schemaDisplay(join.schema(), join.table());
                meta = metas.get(display);
            }
            if (meta == null) {
                continue;
            }
            for (ColumnMeta column : meta.columns()) {
                updated.addElement(new AvailableColumn(alias, column.name()));
            }
        }
        availableModel.clear();
        for (int i = 0; i < updated.size(); i++) {
            availableModel.addElement(updated.getElementAt(i));
        }
    }

    private void addSelectedAvailableColumns() {
        List<AvailableColumn> selected = availableList.getSelectedValuesList();
        if (selected.isEmpty()) {
            return;
        }
        Set<String> aliases = new java.util.HashSet<>();
        for (AvailableColumn column : selected) {
            aliases.add(column.alias());
        }
        // Ensure alias errors do not automatically disappear; validation catches unknown aliases.
        for (AvailableColumn column : selected) {
            showAliasWarningIfMissing(column.alias());
            String output = ViewBuilderSql.uniqueOutputAlias(currentSpec(), column.column());
            columnModel.add(new ViewBuilderSpec.Column(column.alias(), column.column(), output));
        }
        onBuilderPieceChanged();
    }

    private void showAliasWarningIfMissing(String alias) {
        if (!aliasesOf(currentSpec()).contains(alias)) {
            statusLabel.setText("Alias \"" + alias + "\" is not in the current join list");
        }
    }

    private static List<String> aliasesOf(ViewBuilderSpec spec) {
        return ViewBuilderSql.aliases(spec);
    }

    private void moveColumnRow(int delta) {
        int row = columnsTable.getSelectedRow();
        if (columnModel.move(row, delta)) {
            columnsTable.getSelectionModel().setSelectionInterval(row + delta, row + delta);
            onBuilderPieceChanged();
        }
    }

    private String schemaDisplay(String schema, String table) {
        String effectiveSchema = schema == null || schema.isBlank() ? "PUBLIC" : schema;
        return new TableRef(effectiveSchema, table).displayName();
    }

    private void editJoinConditions(int row) {
        ViewBuilderSpec.Join join = joinModel.get(row);
        List<ViewBuilderSpec.Condition> conditions = new ArrayList<>(join.conditions());
        List<String> aliases = new ArrayList<>();
        aliases.add(ViewBuilderSql.effectiveBaseAlias(currentSpec()));
        for (int i = 0; i < joinModel.getRowCount() && i < row; i++) {
            aliases.add(ViewBuilderSql.effectiveJoinAlias(currentSpec(), i));
        }
        aliases.add(ViewBuilderSql.effectiveJoinAlias(currentSpec(), row));
        ConditionModel model = new ConditionModel(conditions);
        JDialog condDialog = Dialogs.modal(dialog, "Join Conditions — " + join.type() + " " + join.table());
        JTable condTable = new JTable(model);
        TableSupport.configure(condTable, true);
        JButton add = new JButton("Add");
        JButton remove = new JButton("Remove");
        add.addActionListener(e -> {
            stopEditing(condTable);
            String left = aliases.isEmpty() ? "" : aliases.get(0);
            String right = aliases.size() > 1 ? aliases.get(aliases.size() - 1) : left;
            model.add(new ViewBuilderSpec.Condition(left, "", right, ""));
            int index = model.getRowCount() - 1;
            condTable.getSelectionModel().setSelectionInterval(index, index);
        });
        remove.addActionListener(e -> {
            stopEditing(condTable);
            int selected = condTable.getSelectedRow();
            if (selected >= 0) {
                model.remove(selected);
            }
        });
        JButton ok = new JButton("OK");
        JButton cancel = new JButton("Cancel");
        final List<ViewBuilderSpec.Condition>[] result = new List[1];
        ok.addActionListener(e -> {
            stopEditing(condTable);
            result[0] = model.conditions();
            condDialog.dispose();
        });
        cancel.addActionListener(e -> condDialog.dispose());
        JLabel hint = new JLabel("<html>Available aliases: " + String.join(", ", aliases)
                + " (non-CROSS joins need at least one equality condition)</html>");
        hint.setBorder(UiSizing.emptyBorder(6, 8, 4, 8));
        JPanel editButtons = new JPanel(new WrapLayout(FlowLayout.LEFT, UiSizing.px(4), UiSizing.px(2)));
        editButtons.add(add);
        editButtons.add(remove);
        JPanel south = new JPanel(new BorderLayout());
        south.add(editButtons, BorderLayout.WEST);
        south.add(DialogButtons.panel(DialogButtons.primary(ok), DialogButtons.cancel(cancel)),
                BorderLayout.EAST);
        JPanel content = new JPanel(new BorderLayout());
        content.add(hint, BorderLayout.NORTH);
        content.add(new JScrollPane(condTable), BorderLayout.CENTER);
        content.add(south, BorderLayout.SOUTH);
        condDialog.setContentPane(content);
        DialogButtons.setDefaultButton(condDialog.getRootPane(), ok);
        Dialogs.installKeyboard(condDialog.getRootPane(), ok, condDialog::dispose);
        UiSizing.fitWindow(condDialog, UiSizing.logicalDimension(520, 240),
                UiSizing.logicalDimension(720, 360));
        Dialogs.firstFocus(condDialog, condTable);
        condDialog.setLocationRelativeTo(dialog);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            condDialog.setVisible(true);
        }
        if (result[0] != null) {
            joinModel.setConditions(row, result[0]);
            onBuilderPieceChanged();
        }
    }

    private void showInlineError(String message) {
        String text = message == null ? "" : message.replace('\n', ' ');
        sqlErrorLabel.setText(text);
        sqlErrorLabel.setToolTipText(message == null ? null : message);
    }

    private void runPreview() {
        stopEditingAll();
        String sql;
        if (ViewDefinition.MODE_BUILDER.equals(sourceMode)) {
            try {
                sql = ViewBuilderSql.generateSql(baseTable, currentSpec());
                lastGeneratedSql = sql;
                syncSqlAreaFromModel();
            } catch (IllegalArgumentException e) {
                showInlineError(e.getMessage());
                return;
            }
        } else {
            sql = sqlArea.getText();
            lastGeneratedSql = sql;
        }
        previewButton.setEnabled(false);
        saveButton.setEnabled(false);
        cancelButton.setEnabled(false);
        statusLabel.setText("Running preview…");
        WaitCursor.push();
        new SwingWorker<ViewValidator.PreviewResult, Void>() {
            @Override
            protected ViewValidator.PreviewResult doInBackground() {
                return ViewValidator.preview(context.workspace(), sql, 50);
            }

            @Override
            protected void done() {
                try {
                    if (disposed) {
                        return;
                    }
                    previewButton.setEnabled(true);
                    saveButton.setEnabled(true);
                    cancelButton.setEnabled(true);
                    try {
                        ViewValidator.PreviewResult result = get();
                        if (!result.valid()) {
                            statusLabel.setText("Preview failed");
                            showInlineError(result.errorMessage());
                            return;
                        }
                        previewModel.setResult(result);
                        statusLabel.setText("Preview: " + result.rows().length + " row(s)");
                    } catch (Exception e) {
                        statusLabel.setText("Preview failed");
                        showInlineError(e.getMessage());
                    }
                } finally {
                    WaitCursor.pop();
                }
            }
        }.execute();
    }

    private void stopEditingAll() {
        stopEditing(joinsTable);
        stopEditing(columnsTable);
        stopEditing(filtersTable);
    }

    private void save() {
        stopEditingAll();
        topForm.clearErrors();
        String name = nameField.getText() == null ? "" : nameField.getText().trim();
        String nameError = ViewDefinition.validateName(name);
        if (nameError != null) {
            topForm.setFieldError("name", nameError);
            topForm.focusFirstInvalid();
            return;
        }
        if (original == null) {
            try {
                for (ViewDefinition existing : context.workspace().listViews(baseTable)) {
                    if (existing.name().equals(name)) {
                        topForm.setFieldError("name",
                                "A view named \"" + name + "\" already exists for this table.");
                        topForm.focusFirstInvalid();
                        return;
                    }
                }
            } catch (RuntimeException ignored) {
                // validation below will surface database errors
            }
        }
        String sql;
        String builderJson = null;
        if (ViewDefinition.MODE_BUILDER.equals(sourceMode)) {
            ViewBuilderSpec currentSpec = currentSpec();
            try {
                sql = ViewBuilderSql.generateSql(baseTable, currentSpec);
                builderJson = ViewBuilderSql.toJson(currentSpec);
            } catch (IllegalArgumentException e) {
                showInlineError(e.getMessage());
                return;
            }
        } else {
            sql = sqlArea.getText() == null ? "" : sqlArea.getText().trim();
            builderJson = null;
        }
        ViewDefinition candidate = new ViewDefinition(baseTable, name, sql,
                ViewDefinition.MODE_BUILDER.equals(sourceMode) ? ViewDefinition.MODE_BUILDER
                        : ViewDefinition.MODE_SQL,
                builderJson, defaultCheck.isSelected());
        saveButton.setEnabled(false);
        previewButton.setEnabled(false);
        cancelButton.setEnabled(false);
        statusLabel.setText("Validating…");
        String finalSql = sql;
        WaitCursor.push();
        new SwingWorker<ViewValidator.PreviewResult, Void>() {
            @Override
            protected ViewValidator.PreviewResult doInBackground() {
                return ViewValidator.preview(context.workspace(), finalSql, 20);
            }

            @Override
            protected void done() {
                try {
                    if (disposed) {
                        return;
                    }
                    try {
                        ViewValidator.PreviewResult preview = get();
                        if (!preview.valid()) {
                            saveButton.setEnabled(true);
                            previewButton.setEnabled(true);
                            cancelButton.setEnabled(true);
                            statusLabel.setText("Validation failed");
                            showInlineError(preview.errorMessage());
                            return;
                        }
                        previewModel.setResult(preview);
                        ViewService.SaveResult saved = original == null
                                ? ViewService.createView(context.workspace(), candidate)
                                : ViewService.updateView(context.workspace(), candidate, null);
                        context.status("View \"" + name + "\" saved");
                        if (context.window() != null) {
                            context.window().refreshPivotTabsForTable(candidate.table());
                            context.window().diffViewChanged(candidate.table(), name);
                            if (original != null && !original.name().equalsIgnoreCase(name)) {
                                context.window().diffViewChanged(candidate.table(), original.name());
                            }
                            context.window().refreshExplorer();
                        }
                        if (saved.reconciliation() != null && saved.reconciliation().changed()) {
                            String warning = saved.reconciliation().warningMessage();
                            if (!warning.isBlank()) {
                                Dialogs.showMessage(dialog, "View Metadata Updated", warning);
                            }
                        }
                        dialog.dispose();
                        if (onSaved != null) {
                            onSaved.run();
                        }
                    } catch (Exception e) {
                        saveButton.setEnabled(true);
                        previewButton.setEnabled(true);
                        cancelButton.setEnabled(true);
                        statusLabel.setText("Save failed");
                        String message = e.getCause() instanceof RuntimeException re
                                ? ViewService.messageOf(re) : (e.getMessage() == null ? e.toString() : e.getMessage());
                        showInlineError(message);
                    }
                } finally {
                    WaitCursor.pop();
                }
            }
        }.execute();
    }

    private final class JoinModel extends AbstractTableModel {
        private final List<ViewBuilderSpec.Join> joins = new ArrayList<>();
        Runnable listener;

        String[] headers = {"Type", "Table", "Alias", "Conditions"};

        void setJoins(List<ViewBuilderSpec.Join> values) {
            joins.clear();
            joins.addAll(values);
            fireTableDataChanged();
        }

        List<ViewBuilderSpec.Join> joins() {
            return List.copyOf(joins);
        }

        ViewBuilderSpec.Join get(int row) {
            return joins.get(row);
        }

        void add(ViewBuilderSpec.Join join) {
            joins.add(join);
            fireTableRowsInserted(joins.size() - 1, joins.size() - 1);
        }

        void remove(int row) {
            joins.remove(row);
            fireTableRowsDeleted(row, row);
        }

        void setConditions(int row, List<ViewBuilderSpec.Condition> conditions) {
            ViewBuilderSpec.Join old = joins.get(row);
            joins.set(row, new ViewBuilderSpec.Join(old.type(), old.schema(), old.table(), old.alias(),
                    conditions));
            fireTableRowsUpdated(row, row);
        }

        @Override
        public int getRowCount() {
            return joins.size();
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
        public Object getValueAt(int rowIndex, int columnIndex) {
            ViewBuilderSpec.Join join = joins.get(rowIndex);
            return switch (columnIndex) {
                case 0 -> join.type();
                case 1 -> schemaDisplay(join.schema(), join.table());
                case 2 -> join.alias() == null ? "" : join.alias();
                case 3 -> join.conditions().size() + " condition(s)";
                default -> "";
            };
        }

        @Override
        public boolean isCellEditable(int rowIndex, int columnIndex) {
            return columnIndex <= 2;
        }

        @Override
        public Class<?> getColumnClass(int columnIndex) {
            return columnIndex == 0 ? ViewBuilderSpec.JoinType.class : String.class;
        }

        @Override
        public void setValueAt(Object aValue, int rowIndex, int columnIndex) {
            ViewBuilderSpec.Join old = joins.get(rowIndex);
            switch (columnIndex) {
                case 0 -> {
                    if (aValue instanceof ViewBuilderSpec.JoinType type) {
                        joins.set(rowIndex, new ViewBuilderSpec.Join(type, old.schema(), old.table(),
                                old.alias(), old.conditions()));
                    }
                }
                case 1 -> {
                    String display = aValue == null ? "" : aValue.toString().trim();
                    TableRef ref = refsByDisplayName.get(display);
                    if (ref == null) {
                        // allow schema.table input
                        int dot = display.indexOf('.');
                        if (dot > 0) {
                            ref = new TableRef(display.substring(0, dot), display.substring(dot + 1));
                        } else if (!display.isBlank()) {
                            ref = new TableRef("PUBLIC", display);
                        }
                    }
                    if (ref != null) {
                        joins.set(rowIndex, new ViewBuilderSpec.Join(old.type(), ref.schema(), ref.name(),
                                old.alias(), old.conditions()));
                    }
                }
                case 2 -> joins.set(rowIndex, new ViewBuilderSpec.Join(old.type(), old.schema(), old.table(),
                        aValue == null ? "" : aValue.toString().trim(), old.conditions()));
                default -> {
                    // read-only
                }
            }
            fireTableRowsUpdated(rowIndex, rowIndex);
            if (listener != null) {
                listener.run();
            }
        }
    }

    private final class ColumnSelectionModel extends AbstractTableModel {
        private final List<ViewBuilderSpec.Column> columns = new ArrayList<>();
        Runnable listener;
        String[] headers = {"Alias", "Column", "Output alias"};

        void setColumns(List<ViewBuilderSpec.Column> values) {
            columns.clear();
            columns.addAll(values);
            fireTableDataChanged();
        }

        List<ViewBuilderSpec.Column> columns() {
            return List.copyOf(columns);
        }

        void add(ViewBuilderSpec.Column column) {
            columns.add(column);
            fireTableRowsInserted(columns.size() - 1, columns.size() - 1);
        }

        void remove(int row) {
            columns.remove(row);
            fireTableRowsDeleted(row, row);
        }

        boolean move(int row, int delta) {
            int target = row + delta;
            if (row < 0 || row >= columns.size() || target < 0 || target >= columns.size()) {
                return false;
            }
            ViewBuilderSpec.Column moved = columns.remove(row);
            columns.add(target, moved);
            fireTableDataChanged();
            return true;
        }

        @Override
        public int getRowCount() {
            return columns.size();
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
        public Object getValueAt(int rowIndex, int columnIndex) {
            ViewBuilderSpec.Column column = columns.get(rowIndex);
            return switch (columnIndex) {
                case 0 -> column.alias() == null ? "" : column.alias();
                case 1 -> column.column() == null ? "" : column.column();
                case 2 -> column.outputAlias() == null ? "" : column.outputAlias();
                default -> "";
            };
        }

        @Override
        public boolean isCellEditable(int rowIndex, int columnIndex) {
            return columnIndex == 2 || columnIndex == 0 || columnIndex == 1;
        }

        @Override
        public void setValueAt(Object aValue, int rowIndex, int columnIndex) {
            ViewBuilderSpec.Column old = columns.get(rowIndex);
            String value = aValue == null ? "" : aValue.toString();
            ViewBuilderSpec.Column updated = switch (columnIndex) {
                case 0 -> new ViewBuilderSpec.Column(value.trim(), old.column(), old.outputAlias());
                case 1 -> new ViewBuilderSpec.Column(old.alias(), value, old.outputAlias());
                case 2 -> new ViewBuilderSpec.Column(old.alias(), old.column(), value);
                default -> old;
            };
            columns.set(rowIndex, updated);
            fireTableRowsUpdated(rowIndex, rowIndex);
            if (listener != null) {
                listener.run();
            }
        }
    }

    private final class FilterModel extends AbstractTableModel {
        private final List<ViewBuilderSpec.Filter> filters = new ArrayList<>();
        Runnable listener;
        String[] headers = {"Alias", "Column", "Operator", "Value 1", "Value 2 (BETWEEN)", "Type"};

        void setFilters(List<ViewBuilderSpec.Filter> values) {
            filters.clear();
            filters.addAll(values);
            fireTableDataChanged();
        }

        List<ViewBuilderSpec.Filter> filters() {
            return List.copyOf(filters);
        }

        void add(ViewBuilderSpec.Filter filter) {
            filters.add(filter);
            fireTableRowsInserted(filters.size() - 1, filters.size() - 1);
        }

        void remove(int row) {
            filters.remove(row);
            fireTableRowsDeleted(row, row);
        }

        @Override
        public int getRowCount() {
            return filters.size();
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
        public Object getValueAt(int rowIndex, int columnIndex) {
            ViewBuilderSpec.Filter filter = filters.get(rowIndex);
            return switch (columnIndex) {
                case 0 -> filter.alias() == null ? "" : filter.alias();
                case 1 -> filter.column() == null ? "" : filter.column();
                case 2 -> filter.operator() == null ? "" : filter.operator();
                case 3 -> filter.literal1() == null ? "" : filter.literal1();
                case 4 -> filter.literal2() == null ? "" : filter.literal2();
                case 5 -> filter.category() == null ? DataCategory.TEXT : filter.category();
                default -> "";
            };
        }

        @Override
        public boolean isCellEditable(int rowIndex, int columnIndex) {
            return true;
        }

        @Override
        public Class<?> getColumnClass(int columnIndex) {
            return columnIndex == 2 ? String.class : (columnIndex == 5 ? DataCategory.class : String.class);
        }

        @Override
        public void setValueAt(Object aValue, int rowIndex, int columnIndex) {
            ViewBuilderSpec.Filter old = filters.get(rowIndex);
            ViewBuilderSpec.Filter updated = switch (columnIndex) {
                case 0 -> new ViewBuilderSpec.Filter(aValue == null ? "" : aValue.toString().trim(),
                        old.column(), old.operator(), old.literal1(), old.literal2(), old.category());
                case 1 -> new ViewBuilderSpec.Filter(old.alias(), aValue == null ? "" : aValue.toString(),
                        old.operator(), old.literal1(), old.literal2(), old.category());
                case 2 -> new ViewBuilderSpec.Filter(old.alias(), old.column(),
                        aValue == null ? "" : aValue.toString(), old.literal1(), old.literal2(),
                        old.category());
                case 3 -> new ViewBuilderSpec.Filter(old.alias(), old.column(), old.operator(),
                        aValue == null ? "" : aValue.toString(), old.literal2(), old.category());
                case 4 -> new ViewBuilderSpec.Filter(old.alias(), old.column(), old.operator(),
                        old.literal1(), aValue == null ? "" : aValue.toString(), old.category());
                case 5 -> new ViewBuilderSpec.Filter(old.alias(), old.column(), old.operator(),
                        old.literal1(), old.literal2(),
                        aValue instanceof DataCategory category ? category : old.category());
                default -> old;
            };
            filters.set(rowIndex, updated);
            fireTableRowsUpdated(rowIndex, rowIndex);
            if (listener != null) {
                listener.run();
            }
        }
    }

    private final class ConditionModel extends AbstractTableModel {
        private final List<ViewBuilderSpec.Condition> conditions = new ArrayList<>();
        String[] headers = {"Left alias", "Left column", "Right alias", "Right column"};

        ConditionModel(List<ViewBuilderSpec.Condition> initial) {
            conditions.addAll(initial);
        }

        List<ViewBuilderSpec.Condition> conditions() {
            return List.copyOf(conditions);
        }

        void add(ViewBuilderSpec.Condition condition) {
            conditions.add(condition);
            fireTableRowsInserted(conditions.size() - 1, conditions.size() - 1);
        }

        void remove(int row) {
            conditions.remove(row);
            fireTableRowsDeleted(row, row);
        }

        @Override
        public int getRowCount() {
            return conditions.size();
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
        public Object getValueAt(int rowIndex, int columnIndex) {
            ViewBuilderSpec.Condition condition = conditions.get(rowIndex);
            return switch (columnIndex) {
                case 0 -> condition.leftAlias() == null ? "" : condition.leftAlias();
                case 1 -> condition.leftColumn() == null ? "" : condition.leftColumn();
                case 2 -> condition.rightAlias() == null ? "" : condition.rightAlias();
                case 3 -> condition.rightColumn() == null ? "" : condition.rightColumn();
                default -> "";
            };
        }

        @Override
        public boolean isCellEditable(int rowIndex, int columnIndex) {
            return true;
        }

        @Override
        public void setValueAt(Object aValue, int rowIndex, int columnIndex) {
            ViewBuilderSpec.Condition old = conditions.get(rowIndex);
            String value = aValue == null ? "" : aValue.toString();
            ViewBuilderSpec.Condition updated = switch (columnIndex) {
                case 0 -> new ViewBuilderSpec.Condition(value.trim(), old.leftColumn(), old.rightAlias(),
                        old.rightColumn());
                case 1 -> new ViewBuilderSpec.Condition(old.leftAlias(), value, old.rightAlias(),
                        old.rightColumn());
                case 2 -> new ViewBuilderSpec.Condition(old.leftAlias(), old.leftColumn(), value.trim(),
                        old.rightColumn());
                case 3 -> new ViewBuilderSpec.Condition(old.leftAlias(), old.leftColumn(), old.rightAlias(),
                        value);
                default -> old;
            };
            conditions.set(rowIndex, updated);
            fireTableRowsUpdated(rowIndex, rowIndex);
        }
    }

    private final class PreviewModel extends AbstractTableModel {
        private List<ColumnMeta> columns = List.of();
        private List<Object[]> rows = List.of();
        private DisplayFormats formats = DisplayFormats.defaults();

        void setFormats(DisplayFormats formats) {
            this.formats = formats == null ? DisplayFormats.defaults() : formats;
        }

        void setResult(ViewValidator.PreviewResult result) {
            columns = result.meta() == null ? List.of() : result.meta().columns();
            rows = List.of(result.rows() == null ? new Object[0][] : result.rows());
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
            return columns.get(column).name();
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            Object[] row = rows.get(rowIndex);
            Object raw = columnIndex < row.length ? row[columnIndex] : null;
            return TypeConverter.formatForDisplay(raw, columns.get(columnIndex), formats);
        }
    }
}
