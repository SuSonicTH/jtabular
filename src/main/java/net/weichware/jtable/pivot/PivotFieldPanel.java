package net.weichware.jtable.pivot;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.storage.Workspace;

import net.weichware.jtable.ui.Dialogs;
import net.weichware.jtable.ui.UiSizing;
import net.weichware.jtable.ui.WrapLayout;
import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.DropMode;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.TransferHandler;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Docked pivot field list: searchable source fields, drag-and-drop or button placement into
 * Filters/Columns/Rows/Values, per-field filter and sort actions, and value settings.
 */
public final class PivotFieldPanel extends JPanel {

    private static final String TRANSFER_PREFIX = "pivot-field:";

    private enum Area {
        SOURCE, FILTERS, COLUMNS, ROWS, VALUES
    }

    private record FieldEntry(String name, String type) {
        @Override
        public String toString() {
            return name + "  (" + type + ")";
        }
    }

    private record AreaItem(String field, String text) {
        @Override
        public String toString() {
            return text;
        }
    }

    private record ValueItem(PivotSpec.Value value) {
        @Override
        public String toString() {
            String target = !value.expression().isBlank() ? value.expression() : value.column();
            String base = value.effectiveCaption();
            String mode = value.displayMode() == PivotSpec.DisplayMode.VALUE ? ""
                    : " · " + value.displayMode().displayName();
            if (mode.isEmpty() && target != null && !target.isBlank()
                    && !base.toLowerCase(java.util.Locale.ROOT).contains(target.toLowerCase(java.util.Locale.ROOT))) {
                return base + " (" + target + ")";
            }
            return base + mode;
        }
    }

    private final Workspace workspace;
    private ResolvedSource source;
    private DisplayFormats formats;
    private final Consumer<PivotSpec> onChange;
    private List<ColumnMeta> allColumns;
    private PivotSpec spec;

    private final JTextField searchField = new JTextField();
    private final DefaultListModel<FieldEntry> sourceModel = new DefaultListModel<>();
    private final JList<FieldEntry> sourceList = new JList<>(sourceModel);

    private final DefaultListModel<AreaItem> filtersModel = new DefaultListModel<>();
    private final JList<AreaItem> filtersList = new JList<>(filtersModel);
    private final DefaultListModel<AreaItem> columnsModel = new DefaultListModel<>();
    private final JList<AreaItem> columnsList = new JList<>(columnsModel);
    private final DefaultListModel<AreaItem> rowsModel = new DefaultListModel<>();
    private final JList<AreaItem> rowsList = new JList<>(rowsModel);
    private final DefaultListModel<ValueItem> valuesModel = new DefaultListModel<>();
    private final JList<ValueItem> valuesList = new JList<>(valuesModel);

    private final JButton filtersFilterButton = new JButton("Filter…");
    private final JButton filtersRemoveButton = new JButton("Remove");
    private final JButton columnsFilterButton = new JButton("Filter…");
    private final JButton columnsSortButton = new JButton("Sort…");
    private final JButton columnsUpButton = new JButton("Up");
    private final JButton columnsDownButton = new JButton("Down");
    private final JButton columnsRemoveButton = new JButton("Remove");
    private final JButton rowsFilterButton = new JButton("Filter…");
    private final JButton rowsSortButton = new JButton("Sort…");
    private final JButton rowsUpButton = new JButton("Up");
    private final JButton rowsDownButton = new JButton("Down");
    private final JButton rowsRemoveButton = new JButton("Remove");
    private final JButton valuesAddButton = new JButton("Add…");
    private final JButton valuesEditButton = new JButton("Edit…");
    private final JButton valuesUpButton = new JButton("Up");
    private final JButton valuesDownButton = new JButton("Down");
    private final JButton valuesRemoveButton = new JButton("Remove");

    public PivotFieldPanel(Workspace workspace, ResolvedSource source, PivotSpec spec,
                           DisplayFormats formats, Consumer<PivotSpec> onChange) {
        super(new BorderLayout(0, 6));
        this.workspace = workspace;
        this.source = source;
        this.formats = formats == null ? DisplayFormats.defaults() : formats;
        this.spec = spec == null ? PivotSpec.empty() : spec;
        this.onChange = onChange == null ? s -> { } : onChange;
        this.allColumns = source.meta().columns();
        setBorder(UiSizing.emptyBorder(6, 6, 6, 6));
        UiSizing.setPreferredSize(this, 320, 620);
        UiSizing.setMinimumSize(this, 280, 420);

        buildSourcePanel();
        buildAreaPanels();
        refreshAll();
        wireSourceDnD();
        wireAreaDnD(filtersList, Area.FILTERS);
        wireAreaDnD(columnsList, Area.COLUMNS);
        wireAreaDnD(rowsList, Area.ROWS);
        wireAreaDnD(valuesList, Area.VALUES);
    }

    private void buildSourcePanel() {
        sourceList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            sourceList.setDragEnabled(true);
        }
        sourceList.setVisibleRowCount(6);
        JScrollPane scroll = new JScrollPane(sourceList);
        UiSizing.setPreferredSize(scroll, 260, 130);
        searchField.setToolTipText("Search source fields");
        searchField.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                refreshSourceList();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                refreshSourceList();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                refreshSourceList();
            }
        });
        JPanel addButtons = new JPanel(new GridLayout(2, 2, 4, 4));
        JButton addFilters = new JButton("Add to Filters");
        JButton addColumns = new JButton("Add to Columns");
        JButton addRows = new JButton("Add to Rows");
        JButton addValues = new JButton("Add to Values");
        net.weichware.jtable.ui.DialogButtons.MnemonicAllocator mnemonics =
                new net.weichware.jtable.ui.DialogButtons.MnemonicAllocator();
        mnemonics.assign(addFilters);
        mnemonics.assign(addColumns);
        mnemonics.assign(addRows);
        mnemonics.assign(addValues);
        addFilters.addActionListener(e -> addSelectedSourceField(Area.FILTERS));
        addColumns.addActionListener(e -> addSelectedSourceField(Area.COLUMNS));
        addRows.addActionListener(e -> addSelectedSourceField(Area.ROWS));
        addValues.addActionListener(e -> addSelectedSourceField(Area.VALUES));
        addButtons.add(addFilters);
        addButtons.add(addColumns);
        addButtons.add(addRows);
        addButtons.add(addValues);

        JPanel header = new JPanel(new BorderLayout(4, 4));
        header.add(new JLabel("Source fields"), BorderLayout.NORTH);
        header.add(searchField, BorderLayout.CENTER);
        JPanel top = new JPanel(new BorderLayout(0, 4));
        top.add(header, BorderLayout.NORTH);
        top.add(scroll, BorderLayout.CENTER);
        top.add(addButtons, BorderLayout.SOUTH);
        add(top, BorderLayout.NORTH);
    }

    private void buildAreaPanels() {
        JPanel areas = new JPanel();
        areas.setLayout(new javax.swing.BoxLayout(areas, javax.swing.BoxLayout.Y_AXIS));
        areas.add(areaPanel("Filters (report filters)", filtersList, 65, filtersFilterButton,
                null, null, null, filtersRemoveButton));
        areas.add(javax.swing.Box.createVerticalStrut(4));
        areas.add(areaPanel("Columns", columnsList, 75, columnsFilterButton, columnsSortButton,
                columnsUpButton, columnsDownButton, columnsRemoveButton));
        areas.add(javax.swing.Box.createVerticalStrut(4));
        areas.add(areaPanel("Rows", rowsList, 85, rowsFilterButton, rowsSortButton,
                rowsUpButton, rowsDownButton, rowsRemoveButton));
        areas.add(javax.swing.Box.createVerticalStrut(4));
        areas.add(areaPanel("Values", valuesList, 95, valuesAddButton, valuesEditButton,
                valuesUpButton, valuesDownButton, valuesRemoveButton));

        JScrollPane scroll = new JScrollPane(areas);
        scroll.setBorder(null);
        scroll.setHorizontalScrollBarPolicy(javax.swing.ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        add(scroll, BorderLayout.CENTER);

        filtersList.addListSelectionListener(e -> updateButtons());
        columnsList.addListSelectionListener(e -> updateButtons());
        rowsList.addListSelectionListener(e -> updateButtons());
        valuesList.addListSelectionListener(e -> updateButtons());
        sourceList.addListSelectionListener(e -> updateButtons());

        filtersFilterButton.addActionListener(e -> editFilter(filtersList.getSelectedValue()));
        filtersRemoveButton.addActionListener(e -> removeFromFilters());
        columnsFilterButton.addActionListener(e -> editFilter(columnsList.getSelectedValue()));
        columnsSortButton.addActionListener(e -> editSort(columnsList, true));
        columnsUpButton.addActionListener(e -> moveField(columnsList, true, true));
        columnsDownButton.addActionListener(e -> moveField(columnsList, true, false));
        columnsRemoveButton.addActionListener(e -> removeAxisField(true));
        rowsFilterButton.addActionListener(e -> editFilter(rowsList.getSelectedValue()));
        rowsSortButton.addActionListener(e -> editSort(rowsList, false));
        rowsUpButton.addActionListener(e -> moveField(rowsList, false, true));
        rowsDownButton.addActionListener(e -> moveField(rowsList, false, false));
        rowsRemoveButton.addActionListener(e -> removeAxisField(false));
        valuesAddButton.addActionListener(e -> editValue(null, -1));
        valuesEditButton.addActionListener(e -> {
            int index = valuesList.getSelectedIndex();
            if (index >= 0) {
                editValue(valuesModel.get(index).value(), index);
            }
        });
        valuesList.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 2 && valuesList.getSelectedIndex() >= 0) {
                    int index = valuesList.getSelectedIndex();
                    editValue(valuesModel.get(index).value(), index);
                }
            }
        });
        valuesUpButton.addActionListener(e -> moveValue(true));
        valuesDownButton.addActionListener(e -> moveValue(false));
        valuesRemoveButton.addActionListener(e -> removeValue());
    }

    private JPanel areaPanel(String title, JList<?> list, int height, JButton... buttons) {
        JPanel panel = new JPanel(new BorderLayout(2, 2));
        panel.setBorder(BorderFactory.createTitledBorder(title));
        list.setVisibleRowCount(Math.max(2, height / 20));
        JScrollPane scroll = new JScrollPane(list);
        UiSizing.setPreferredSize(scroll, 270, height);
        panel.add(scroll, BorderLayout.CENTER);
        JPanel buttonPanel = new JPanel(new WrapLayout(FlowLayout.LEFT, UiSizing.px(3), UiSizing.px(2)));
        for (JButton button : buttons) {
            if (button != null) {
                UiSizing.setMargin(button, 1, 5, 1, 5);
                buttonPanel.add(button);
            }
        }
        panel.add(buttonPanel, BorderLayout.SOUTH);
        return panel;
    }

    private void wireSourceDnD() {
        sourceList.setTransferHandler(new TransferHandler() {
            @Override
            protected Transferable createTransferable(javax.swing.JComponent c) {
                FieldEntry entry = sourceList.getSelectedValue();
                return entry == null ? null : new StringSelection(TRANSFER_PREFIX + entry.name());
            }

            @Override
            public int getSourceActions(javax.swing.JComponent c) {
                return COPY;
            }
        });
    }

    private void wireAreaDnD(JList<?> target, Area area) {
        target.setDropMode(DropMode.ON);
        target.setTransferHandler(new TransferHandler() {
            @Override
            public boolean canImport(TransferSupport support) {
                return support.isDataFlavorSupported(DataFlavor.stringFlavor);
            }

            @Override
            public boolean importData(TransferSupport support) {
                if (!canImport(support)) {
                    return false;
                }
                try {
                    String data = (String) support.getTransferable().getTransferData(DataFlavor.stringFlavor);
                    if (data == null || !data.startsWith(TRANSFER_PREFIX)) {
                        return false;
                    }
                    addField(data.substring(TRANSFER_PREFIX.length()), area, null);
                    return true;
                } catch (Exception e) {
                    return false;
                }
            }
        });
    }

    /** Updates the panel spec without firing the change callback. */
    public void updateSpec(PivotSpec newSpec) {
        this.spec = newSpec == null ? PivotSpec.empty() : newSpec;
        refreshAll();
    }

    /** Updates the source columns (after a view/table schema or definition refresh). */
    public void updateSource(ResolvedSource newSource, DisplayFormats newFormats) {
        if (newSource == null) {
            return;
        }
        this.source = newSource;
        this.allColumns = newSource.meta().columns();
        if (newFormats != null) {
            this.formats = newFormats;
        }
        refreshAll();
    }

    public PivotSpec currentSpec() {
        return spec;
    }

    private void refreshAll() {
        refreshSourceList();
        refreshAreas();
        updateButtons();
    }

    private void refreshSourceList() {
        String query = searchField.getText() == null ? "" : searchField.getText().trim().toLowerCase();
        sourceModel.clear();
        for (ColumnMeta column : allColumns) {
            if (query.isEmpty() || column.name().toLowerCase().contains(query)) {
                sourceModel.addElement(new FieldEntry(column.name(), column.displayType()));
            }
        }
    }

    private void refreshAreas() {
        filtersModel.clear();
        for (String field : spec.filters()) {
            filtersModel.addElement(new AreaItem(field, describeField(field)));
        }
        columnsModel.clear();
        for (PivotSpec.AxisField field : spec.columns()) {
            columnsModel.addElement(new AreaItem(field.field(), describeAxis(field)));
        }
        rowsModel.clear();
        for (PivotSpec.AxisField field : spec.rows()) {
            rowsModel.addElement(new AreaItem(field.field(), describeAxis(field)));
        }
        valuesModel.clear();
        for (PivotSpec.Value value : spec.values()) {
            valuesModel.addElement(new ValueItem(value));
        }
    }

    private String describeField(String field) {
        PivotSpec.FieldFilter filter = spec.fieldFilters().get(field);
        if (filter == null || !filter.isActive()) {
            return field;
        }
        return field + "  [filtered]";
    }

    private String describeAxis(PivotSpec.AxisField axis) {
        StringBuilder sb = new StringBuilder(describeField(axis.field()));
        if (axis.measureSort() != null) {
            PivotSpec.Value value = spec.value(axis.measureSort().valueId());
            sb.append("  [by ").append(value == null ? "measure" : value.effectiveCaption())
                    .append(axis.measureSort().descending() ? " ↓" : " ↑").append("]");
        } else {
            sb.append(axis.descending() ? "  [desc]" : "  [asc]");
        }
        return sb.toString();
    }

    private void updateButtons() {
        boolean sourceSelected = sourceList.getSelectedValue() != null;
        boolean filterSelected = filtersList.getSelectedValue() != null;
        boolean colSelected = columnsList.getSelectedValue() != null;
        boolean rowSelected = rowsList.getSelectedValue() != null;
        boolean valueSelected = valuesList.getSelectedValue() != null;
        filtersFilterButton.setEnabled(filterSelected);
        filtersRemoveButton.setEnabled(filterSelected);
        columnsFilterButton.setEnabled(colSelected);
        columnsSortButton.setEnabled(colSelected);
        columnsUpButton.setEnabled(colSelected && columnsList.getSelectedIndex() > 0);
        columnsDownButton.setEnabled(colSelected
                && columnsList.getSelectedIndex() < columnsModel.size() - 1);
        columnsRemoveButton.setEnabled(colSelected);
        rowsFilterButton.setEnabled(rowSelected);
        rowsSortButton.setEnabled(rowSelected);
        rowsUpButton.setEnabled(rowSelected && rowsList.getSelectedIndex() > 0);
        rowsDownButton.setEnabled(rowSelected && rowsList.getSelectedIndex() < rowsModel.size() - 1);
        rowsRemoveButton.setEnabled(rowSelected);
        valuesAddButton.setEnabled(sourceSelected || allColumns.size() > 0);
        valuesEditButton.setEnabled(valueSelected);
        valuesUpButton.setEnabled(valueSelected && valuesList.getSelectedIndex() > 0);
        valuesDownButton.setEnabled(valueSelected && valuesList.getSelectedIndex() < valuesModel.size() - 1);
        valuesRemoveButton.setEnabled(valueSelected);
    }

    private void addSelectedSourceField(Area area) {
        FieldEntry entry = sourceList.getSelectedValue();
        if (entry == null) {
            Dialogs.showMessage(this, "Pivot", "Select a source field first.");
            return;
        }
        addField(entry.name(), area, null);
    }

    private void addField(String field, Area area, String ignored) {
        if (source.meta().column(field) == null) {
            return;
        }
        if (area == Area.VALUES) {
            ColumnMeta column = source.meta().column(field);
            PivotSpec.Aggregation aggregation = column != null && column.category().isNumeric()
                    ? PivotSpec.Aggregation.SUM : PivotSpec.Aggregation.COUNT;
            PivotSpec.Value value = new PivotSpec.Value("v" + UUID.randomUUID().toString().substring(0, 8),
                    "", aggregation, field, "", null, PivotSpec.DisplayMode.VALUE, "", "");
            emit(spec.withValues(append(spec.values(), value)));
            return;
        }
        PivotSpec updated = spec;
        if (area == Area.FILTERS) {
            updated = updated.withRows(removeAxis(updated.rows(), field))
                    .withColumns(removeAxis(updated.columns(), field));
            if (!updated.filters().contains(field)) {
                updated = updated.withFilters(append(updated.filters(), field));
            }
        } else if (area == Area.COLUMNS) {
            updated = updated.withFilters(removeValue(updated.filters(), field))
                    .withRows(removeAxis(updated.rows(), field));
            if (!containsAxis(updated.columns(), field)) {
                updated = updated.withColumns(append(updated.columns(),
                        new PivotSpec.AxisField(field, false, null)));
            }
        } else if (area == Area.ROWS) {
            updated = updated.withFilters(removeValue(updated.filters(), field))
                    .withColumns(removeAxis(updated.columns(), field));
            if (!containsAxis(updated.rows(), field)) {
                updated = updated.withRows(append(updated.rows(), new PivotSpec.AxisField(field, false, null)));
            }
        }
        emit(updated);
    }

    private static List<PivotSpec.AxisField> removeAxis(List<PivotSpec.AxisField> fields, String field) {
        List<PivotSpec.AxisField> copy = new ArrayList<>();
        for (PivotSpec.AxisField axis : fields) {
            if (!axis.field().equals(field)) {
                copy.add(axis);
            }
        }
        return copy;
    }

    private static List<String> removeValue(List<String> values, String field) {
        List<String> copy = new ArrayList<>(values);
        copy.remove(field);
        return copy;
    }

    private static boolean containsAxis(List<PivotSpec.AxisField> fields, String field) {
        for (PivotSpec.AxisField axis : fields) {
            if (axis.field().equals(field)) {
                return true;
            }
        }
        return false;
    }

    private void removeFromFilters() {
        AreaItem item = filtersList.getSelectedValue();
        if (item == null) {
            return;
        }
        List<String> filters = new ArrayList<>(spec.filters());
        filters.remove(item.field());
        Map<String, PivotSpec.FieldFilter> fieldFilters = new LinkedHashMap<>(spec.fieldFilters());
        fieldFilters.remove(item.field());
        emit(spec.withFilters(filters).withFieldFilters(fieldFilters));
    }

    private void removeAxisField(boolean columns) {
        AreaItem item = columns ? columnsList.getSelectedValue() : rowsList.getSelectedValue();
        if (item == null) {
            return;
        }
        List<PivotSpec.AxisField> list = new ArrayList<>(columns ? spec.columns() : spec.rows());
        list.removeIf(axis -> axis.field().equals(item.field()));
        PivotSpec updated = columns ? spec.withColumns(list) : spec.withRows(list);
        Map<String, PivotSpec.FieldFilter> fieldFilters = new LinkedHashMap<>(updated.fieldFilters());
        if (placementOfIn(updated, item.field()) == null) {
            fieldFilters.remove(item.field());
        }
        emit(updated.withFieldFilters(fieldFilters));
    }

    private static String placementOfIn(PivotSpec spec, String field) {
        if (spec.filters().contains(field)) {
            return "Filters";
        }
        if (containsAxis(spec.columns(), field)) {
            return "Columns";
        }
        if (containsAxis(spec.rows(), field)) {
            return "Rows";
        }
        return null;
    }

    private void moveField(JList<AreaItem> list, boolean columns, boolean up) {
        int index = list.getSelectedIndex();
        if (index < 0) {
            return;
        }
        int target = up ? index - 1 : index + 1;
        List<PivotSpec.AxisField> fields = new ArrayList<>(columns ? spec.columns() : spec.rows());
        if (target < 0 || target >= fields.size()) {
            return;
        }
        PivotSpec.AxisField moved = fields.remove(index);
        fields.add(target, moved);
        PivotSpec updated = columns ? spec.withColumns(fields) : spec.withRows(fields);
        emit(updated);
        list.setSelectedIndex(target);
    }

    private void editFilter(AreaItem item) {
        if (item == null) {
            return;
        }
        PivotSpec candidate = spec;
        PivotSpec.FieldFilter updated = PivotFilterDialog.show(this, workspace, source, spec, item.field(),
                formats, filter -> {
                    Map<String, PivotSpec.FieldFilter> map = new LinkedHashMap<>(candidate.fieldFilters());
                    if (filter == null || !filter.isActive()) {
                        map.remove(item.field());
                    } else {
                        map.put(item.field(), filter);
                    }
                    PivotSpec next = candidate.withFieldFilters(map);
                    return PivotValidator.validateSpec(next, source.meta(), formats);
                });
        PivotSpec.FieldFilter previous = spec.fieldFilters().get(item.field());
        if (previous == null) {
            previous = PivotSpec.FieldFilter.inactive(item.field());
        }
        if (java.util.Objects.equals(updated, previous)) {
            return;
        }
        Map<String, PivotSpec.FieldFilter> map = new LinkedHashMap<>(spec.fieldFilters());
        if (updated == null || !updated.isActive()) {
            map.remove(item.field());
        } else {
            map.put(item.field(), updated);
        }
        emit(spec.withFieldFilters(map));
    }

    private void editSort(JList<AreaItem> list, boolean columns) {
        AreaItem item = list.getSelectedValue();
        if (item == null) {
            return;
        }
        List<PivotSpec.AxisField> fields = new ArrayList<>(columns ? spec.columns() : spec.rows());
        int index = -1;
        for (int i = 0; i < fields.size(); i++) {
            if (fields.get(i).field().equals(item.field())) {
                index = i;
                break;
            }
        }
        if (index < 0) {
            return;
        }
        PivotSpec.AxisField updated = PivotAxisSortDialog.show(this, spec, fields.get(index));
        fields.set(index, updated);
        emit(columns ? spec.withColumns(fields) : spec.withRows(fields));
    }

    private void editValue(PivotSpec.Value existing, int index) {
        String defaultColumn = sourceList.getSelectedValue() != null
                ? sourceList.getSelectedValue().name()
                : (existing != null ? existing.column()
                : (allColumns.isEmpty() ? "" : allColumns.get(0).name()));
        PivotSpec[] candidateHolder = {spec};
        PivotSpec.Value result = PivotValueDialog.show(this, source.meta(), spec, existing, defaultColumn,
                formats, value -> {
                    List<PivotSpec.Value> values = new ArrayList<>(candidateHolder[0].values());
                    if (existing == null) {
                        values.add(value);
                    } else {
                        boolean replaced = false;
                        for (int i = 0; i < values.size(); i++) {
                            if (values.get(i).id().equals(existing.id())) {
                                values.set(i, value);
                                replaced = true;
                                break;
                            }
                        }
                        if (!replaced) {
                            values.add(value);
                        }
                    }
                    return PivotValidator.validateSpec(candidateHolder[0].withValues(values), source.meta(),
                            formats);
                });
        if (result == null) {
            return;
        }
        List<PivotSpec.Value> values = new ArrayList<>(spec.values());
        if (existing == null) {
            values.add(result);
        } else {
            int replaceIndex = index >= 0 && index < values.size() ? index : -1;
            if (replaceIndex < 0) {
                for (int i = 0; i < values.size(); i++) {
                    if (values.get(i).id().equals(existing.id())) {
                        replaceIndex = i;
                        break;
                    }
                }
            }
            if (replaceIndex >= 0) {
                values.set(replaceIndex, result);
            } else {
                values.add(result);
            }
        }
        emit(spec.withValues(values));
    }

    private void moveValue(boolean up) {
        int index = valuesList.getSelectedIndex();
        if (index < 0) {
            return;
        }
        int target = up ? index - 1 : index + 1;
        List<PivotSpec.Value> values = new ArrayList<>(spec.values());
        if (target < 0 || target >= values.size()) {
            return;
        }
        PivotSpec.Value moved = values.remove(index);
        values.add(target, moved);
        emit(spec.withValues(values));
        valuesList.setSelectedIndex(target);
    }

    private void removeValue() {
        int index = valuesList.getSelectedIndex();
        if (index < 0) {
            return;
        }
        PivotSpec.Value removed = spec.values().get(index);
        List<PivotSpec.Value> values = new ArrayList<>(spec.values());
        values.remove(index);
        PivotSpec updated = spec.withValues(values);
        // Clear measure sorts that referenced the removed measure.
        List<PivotSpec.AxisField> rows = new ArrayList<>();
        for (PivotSpec.AxisField axis : updated.rows()) {
            rows.add(axis.measureSort() != null && axis.measureSort().valueId().equals(removed.id())
                    ? new PivotSpec.AxisField(axis.field(), axis.descending(), null) : axis);
        }
        List<PivotSpec.AxisField> columns = new ArrayList<>();
        for (PivotSpec.AxisField axis : updated.columns()) {
            columns.add(axis.measureSort() != null && axis.measureSort().valueId().equals(removed.id())
                    ? new PivotSpec.AxisField(axis.field(), axis.descending(), null) : axis);
        }
        emit(updated.withRows(rows).withColumns(columns));
    }

    private void emit(PivotSpec updated) {
        boolean valid = PivotValidator.validateSpec(updated, source.meta(), formats) == null;
        // Even invalid drafts stay in the panel so users can finish a multi-step edit; the owner
        // reports validation errors and keeps the last valid result visible.
        this.spec = updated;
        refreshAreas();
        updateButtons();
        onChange.accept(updated);
    }

    private static <T> List<T> append(List<T> list, T item) {
        List<T> copy = new ArrayList<>(list);
        copy.add(item);
        return copy;
    }
}
