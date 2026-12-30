package net.weichware.jtable.ui;

import net.weichware.jtable.io.CsvHeaders;
import net.weichware.jtable.io.CsvTypeSpec;
import net.weichware.jtable.io.FixedWidthAlignment;
import net.weichware.jtable.io.FixedWidthCharset;
import net.weichware.jtable.io.FixedWidthColumn;
import net.weichware.jtable.io.FixedWidthLineTerminator;
import net.weichware.jtable.io.FixedWidthMarker;
import net.weichware.jtable.io.FixedWidthOverlongPolicy;
import net.weichware.jtable.io.FixedWidthPadding;
import net.weichware.jtable.io.FixedWidthSpec;

import javax.swing.BorderFactory;
import javax.swing.DefaultCellEditor;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Reusable fixed-width specification editor: global format options and the ordered column table.
 * No widths or types are inferred; every column is entered manually.
 */
public final class FixedWidthSpecEditorPanel extends JPanel {

    private final JComboBox<FixedWidthCharset> charsetCombo = new JComboBox<>();
    private final JComboBox<FixedWidthMarker> markerCombo = new JComboBox<>(FixedWidthMarker.values());
    private final JComboBox<FixedWidthPadding.Mode> paddingModeCombo =
            new JComboBox<>(FixedWidthPadding.Mode.values());
    private final JTextField customPaddingField = new JTextField(4);
    private final JComboBox<FixedWidthLineTerminator.Kind> terminatorCombo =
            new JComboBox<>(FixedWidthLineTerminator.Kind.values());
    private final JTextField customTerminatorField = new JTextField(10);
    private final JComboBox<FixedWidthOverlongPolicy> overlongCombo =
            new JComboBox<>(FixedWidthOverlongPolicy.values());
    private final ColumnModel columnModel = new ColumnModel();
    private final JTable columnsTable = new JTable(columnModel);
    private final JButton addColumnButton = new JButton("Add column");
    private final JButton removeColumnButton = new JButton("Remove column");
    private final List<Runnable> changeListeners = new ArrayList<>();
    private Consumer<String> hintHandler = message -> {
    };
    private boolean updating;

    public FixedWidthSpecEditorPanel() {
        super(new BorderLayout(0, 6));
        for (FixedWidthCharset charset : FixedWidthCharset.available()) {
            charsetCombo.addItem(charset);
        }
        if (charsetCombo.getItemCount() == 0) {
            charsetCombo.addItem(FixedWidthCharset.UTF_8);
        }
        paddingModeCombo.setSelectedItem(FixedWidthPadding.Mode.SPACE);
        terminatorCombo.setSelectedItem(FixedWidthLineTerminator.Kind.LF);
        overlongCombo.setSelectedItem(FixedWidthOverlongPolicy.ERROR);
        customPaddingField.setText("00");
        customTerminatorField.setText("0D 0A");

        JPanel options = new JPanel(new GridBagLayout());
        options.setBorder(BorderFactory.createTitledBorder("Fixed-width format"));
        GridBagConstraints gc = new GridBagConstraints();
        UiSizing.setInsets(gc, 2, 4, 2, 4);
        gc.anchor = GridBagConstraints.WEST;
        gc.fill = GridBagConstraints.HORIZONTAL;
        int row = 0;
        addRow(options, gc, row++, "Character set:", charsetCombo);
        addRow(options, gc, row++, "NUL marker:", markerCombo);
        JPanel paddingPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        paddingPanel.add(paddingModeCombo);
        paddingPanel.add(new JLabel("Hex byte:"));
        paddingPanel.add(customPaddingField);
        addRow(options, gc, row++, "Padding:", paddingPanel);
        JPanel terminatorPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        terminatorPanel.add(terminatorCombo);
        terminatorPanel.add(new JLabel("Hex bytes:"));
        terminatorPanel.add(customTerminatorField);
        addRow(options, gc, row++, "Line terminator:", terminatorPanel);
        addRow(options, gc, row, "Overlong values:", overlongCombo);

        TableSupport.configure(columnsTable, false);
        UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(0), 130);
        UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(1), 70);
        UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(2), 140);
        UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(3), 150);
        UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(4), 75);
        UiSizing.setColumnPreferredWidth(columnsTable.getColumnModel().getColumn(5), 85);
        columnsTable.getColumnModel().getColumn(2).setCellEditor(new SqlTypeCellEditor(false));
        columnsTable.getColumnModel().getColumn(4)
                .setCellEditor(new DefaultCellEditor(new JComboBox<>(FixedWidthAlignment.values())));
        JScrollPane scroll = new JScrollPane(columnsTable);
        scroll.setBorder(BorderFactory.createTitledBorder(
                "Columns in record order (manual names, byte widths, types, patterns, alignment)"));

        JPanel columnButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        columnButtons.add(addColumnButton);
        columnButtons.add(removeColumnButton);
        setLayout(new BorderLayout(0, 6));
        add(options, BorderLayout.NORTH);
        add(scroll, BorderLayout.CENTER);
        add(columnButtons, BorderLayout.SOUTH);

        addColumnButton.addActionListener(e -> {
            columnModel.addColumn();
            fireChanged();
        });
        removeColumnButton.addActionListener(e -> {
            int[] selected = columnsTable.getSelectedRows();
            columnModel.removeRows(selected);
            fireChanged();
        });
        columnModel.setChangeHandler(this::fireChanged);

        charsetCombo.addActionListener(e -> {
            if (!updating) {
                fireChanged();
            }
        });
        markerCombo.addActionListener(e -> {
            if (!updating) {
                fireChanged();
            }
        });
        paddingModeCombo.addActionListener(e -> {
            updateCustomFieldState();
            if (!updating) {
                fireChanged();
            }
        });
        terminatorCombo.addActionListener(e -> {
            updateCustomFieldState();
            if (!updating) {
                fireChanged();
            }
        });
        overlongCombo.addActionListener(e -> {
            if (!updating) {
                fireChanged();
            }
        });
        DocumentListener docListener = new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                if (!updating) {
                    fireChanged();
                }
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                if (!updating) {
                    fireChanged();
                }
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                if (!updating) {
                    fireChanged();
                }
            }
        };
        customPaddingField.getDocument().addDocumentListener(docListener);
        customTerminatorField.getDocument().addDocumentListener(docListener);
        updateCustomFieldState();
    }

    private static void addRow(JPanel panel, GridBagConstraints gc, int row, String label,
                               java.awt.Component field) {
        gc.gridy = row;
        gc.gridx = 0;
        gc.gridwidth = 1;
        panel.add(new JLabel(label), gc);
        gc.gridx = 1;
        gc.gridwidth = 1;
        panel.add(field, gc);
    }

    public void setHintHandler(Consumer<String> handler) {
        this.hintHandler = handler == null ? message -> {
        } : handler;
    }

    public void addChangeListener(Runnable listener) {
        if (listener != null) {
            changeListeners.add(listener);
        }
    }

    private void fireChanged() {
        for (Runnable listener : changeListeners) {
            listener.run();
        }
    }

    private void updateCustomFieldState() {
        customPaddingField.setEnabled(paddingModeCombo.getSelectedItem() == FixedWidthPadding.Mode.CUSTOM);
        customTerminatorField.setEnabled(terminatorCombo.getSelectedItem()
                == FixedWidthLineTerminator.Kind.CUSTOM);
    }

    public void stopEditing() {
        if (columnsTable.isEditing()) {
            columnsTable.getCellEditor().stopCellEditing();
        }
    }

    public void setEditable(boolean editable) {
        charsetCombo.setEnabled(editable);
        markerCombo.setEnabled(editable);
        paddingModeCombo.setEnabled(editable);
        terminatorCombo.setEnabled(editable);
        overlongCombo.setEnabled(editable);
        customPaddingField.setEnabled(editable && paddingModeCombo.getSelectedItem()
                == FixedWidthPadding.Mode.CUSTOM);
        customTerminatorField.setEnabled(editable && terminatorCombo.getSelectedItem()
                == FixedWidthLineTerminator.Kind.CUSTOM);
        columnsTable.setEnabled(editable);
        addColumnButton.setEnabled(editable);
        removeColumnButton.setEnabled(editable);
    }

    public void clear() {
        updating = true;
        try {
            columnModel.setRows(List.of());
            customPaddingField.setText("00");
            customTerminatorField.setText("0D 0A");
            paddingModeCombo.setSelectedItem(FixedWidthPadding.Mode.SPACE);
            terminatorCombo.setSelectedItem(FixedWidthLineTerminator.Kind.LF);
            if (charsetCombo.getItemCount() > 0) {
                charsetCombo.setSelectedIndex(0);
            }
            markerCombo.setSelectedItem(FixedWidthMarker.NONE);
            overlongCombo.setSelectedItem(FixedWidthOverlongPolicy.ERROR);
            updateCustomFieldState();
        } finally {
            updating = false;
        }
        fireChanged();
    }

    public void setSpec(FixedWidthSpec spec) {
        if (spec == null) {
            clear();
            return;
        }
        updating = true;
        try {
            charsetCombo.setSelectedItem(spec.charset());
            markerCombo.setSelectedItem(spec.marker());
            paddingModeCombo.setSelectedItem(spec.padding().mode());
            customPaddingField.setText(spec.padding().mode() == FixedWidthPadding.Mode.CUSTOM
                    ? spec.padding().hex() : "00");
            terminatorCombo.setSelectedItem(spec.lineTerminator().kind());
            customTerminatorField.setText(spec.lineTerminator().kind() == FixedWidthLineTerminator.Kind.CUSTOM
                    ? spec.lineTerminator().hex() : "0D 0A");
            overlongCombo.setSelectedItem(spec.overlongPolicy());
            List<Row> rows = new ArrayList<>();
            for (FixedWidthColumn column : spec.columns()) {
                rows.add(new Row(column.name(), String.valueOf(column.width()), column.type().sql(),
                        column.formatPattern(), column.alignment(), column.emptyAsNull()));
            }
            columnModel.setRows(rows);
            updateCustomFieldState();
        } finally {
            updating = false;
        }
        fireChanged();
    }

    public FixedWidthSpec getSpec() {
        stopEditing();
        FixedWidthCharset charset = (FixedWidthCharset) charsetCombo.getSelectedItem();
        if (charset == null) {
            throw new IllegalArgumentException("Choose a fixed-width character set");
        }
        FixedWidthMarker marker = (FixedWidthMarker) markerCombo.getSelectedItem();
        FixedWidthPadding padding;
        if (paddingModeCombo.getSelectedItem() == FixedWidthPadding.Mode.CUSTOM) {
            try {
                padding = FixedWidthPadding.custom(FixedWidthPadding.parseHexByte(customPaddingField.getText()));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Padding: " + e.getMessage());
            }
        } else if (paddingModeCombo.getSelectedItem() == FixedWidthPadding.Mode.ZERO) {
            padding = FixedWidthPadding.zero();
        } else {
            padding = FixedWidthPadding.space();
        }
        FixedWidthLineTerminator terminator;
        FixedWidthLineTerminator.Kind kind = (FixedWidthLineTerminator.Kind) terminatorCombo.getSelectedItem();
        if (kind == FixedWidthLineTerminator.Kind.CUSTOM) {
            try {
                terminator = FixedWidthLineTerminator.custom(
                        FixedWidthLineTerminator.parseHex(customTerminatorField.getText()));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Line terminator: " + e.getMessage());
            }
        } else {
            terminator = switch (kind) {
                case NONE -> FixedWidthLineTerminator.none();
                case CRLF -> FixedWidthLineTerminator.crlf();
                default -> FixedWidthLineTerminator.lf();
            };
        }
        FixedWidthOverlongPolicy policy = (FixedWidthOverlongPolicy) overlongCombo.getSelectedItem();
        List<FixedWidthColumn> columns = new ArrayList<>();
        List<Row> rows = columnModel.rows();
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("At least one fixed-width column is required");
        }
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            int width;
            try {
                width = Integer.parseInt(row.width.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Column " + (i + 1) + " (" + row.name
                        + "): width must be a positive integer byte count");
            }
            try {
                CsvTypeSpec type = CsvTypeSpec.parse(row.type);
                columns.add(new FixedWidthColumn(row.name, width, type, row.pattern, row.alignment,
                        row.emptyAsNull));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Column " + (i + 1) + " (\"" + row.name + "\"): "
                        + e.getMessage());
            }
        }
        try {
            return new FixedWidthSpec(charset, marker, padding, terminator, policy, columns);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(e.getMessage());
        }
    }

    private static final class Row {
        String name;
        String width;
        String type;
        String pattern;
        FixedWidthAlignment alignment;
        boolean emptyAsNull;

        Row(String name, String width, String type, String pattern, FixedWidthAlignment alignment,
            boolean emptyAsNull) {
            this.name = name == null ? "" : name;
            this.width = width == null ? "" : width;
            this.type = type == null || type.isBlank() ? "VARCHAR" : type;
            this.pattern = pattern == null ? "" : pattern;
            this.alignment = alignment == null ? FixedWidthAlignment.LEFT : alignment;
            this.emptyAsNull = emptyAsNull;
        }
    }

    private static final class ColumnModel extends AbstractTableModel {
        private static final String[] COLUMNS = {"Name", "Width (bytes)", "Type", "Format pattern",
                "Alignment", "Empty -> NULL"};
        private final List<Row> rows = new ArrayList<>();
        private Runnable changeHandler = () -> {
        };

        void setChangeHandler(Runnable handler) {
            this.changeHandler = handler == null ? () -> {
            } : handler;
        }

        void setRows(List<Row> newRows) {
            rows.clear();
            rows.addAll(newRows == null ? List.of() : newRows);
            fireTableDataChanged();
        }

        List<Row> rows() {
            return List.copyOf(rows);
        }

        void addColumn() {
            Set<String> names = new HashSet<>();
            for (Row row : rows) {
                names.add(CsvHeaders.identifierKey(row.name));
            }
            int index = rows.size() + 1;
            String name = "COL" + index;
            while (names.contains(CsvHeaders.identifierKey(name))) {
                name = "COL" + (++index);
            }
            rows.add(new Row(name, "10", "VARCHAR", "", FixedWidthAlignment.LEFT, true));
            fireTableRowsInserted(rows.size() - 1, rows.size() - 1);
        }

        void removeRows(int[] selected) {
            List<Integer> indexes = new ArrayList<>();
            for (int i : selected) {
                if (i >= 0 && i < rows.size() && !indexes.contains(i)) {
                    indexes.add(i);
                }
            }
            indexes.sort(java.util.Comparator.reverseOrder());
            for (int index : indexes) {
                rows.remove(index);
            }
            if (!indexes.isEmpty()) {
                fireTableDataChanged();
                changeHandler.run();
            }
        }

        @Override
        public int getRowCount() {
            return rows.size();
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
            return switch (columnIndex) {
                case 4 -> FixedWidthAlignment.class;
                case 5 -> Boolean.class;
                default -> String.class;
            };
        }

        @Override
        public boolean isCellEditable(int rowIndex, int columnIndex) {
            return true;
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            Row row = rows.get(rowIndex);
            return switch (columnIndex) {
                case 0 -> row.name;
                case 1 -> row.width;
                case 2 -> row.type;
                case 3 -> row.pattern;
                case 4 -> row.alignment;
                default -> row.emptyAsNull;
            };
        }

        @Override
        public void setValueAt(Object value, int rowIndex, int columnIndex) {
            if (rowIndex < 0 || rowIndex >= rows.size()) {
                return;
            }
            Row row = rows.get(rowIndex);
            switch (columnIndex) {
                case 0 -> row.name = value == null ? "" : value.toString().trim();
                case 1 -> row.width = value == null ? "" : value.toString().trim();
                case 2 -> row.type = value == null ? "" : value.toString().trim();
                case 3 -> row.pattern = value == null ? "" : value.toString().trim();
                case 4 -> row.alignment = value instanceof FixedWidthAlignment a ? a : row.alignment;
                case 5 -> row.emptyAsNull = Boolean.TRUE.equals(value);
                default -> {
                }
            }
            fireTableCellUpdated(rowIndex, columnIndex);
            changeHandler.run();
        }
    }
}
