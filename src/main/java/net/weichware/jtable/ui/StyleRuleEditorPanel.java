package net.weichware.jtable.ui;

import net.weichware.jtable.model.StyleOperator;
import net.weichware.jtable.model.StyleRule;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JColorChooser;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Reusable ordered conditional style rule editor: ordered list with Add/Remove/Up/Down,
 * column selector (or free-text column for DEFAULT rules), operator/value fields, optional
 * foreground/background colors, tri-state bold/italic and a sample preview.
 */
public final class StyleRuleEditorPanel extends JPanel {

    private static final class Draft {
        String column = "";
        String operator = StyleOperator.EQ.name();
        String literal1 = "";
        String literal2 = "";
        Integer fgArgb;
        Integer bgArgb;
        Boolean bold;
        Boolean italic;

        Draft() {
        }

        Draft(StyleRule rule) {
            column = rule.columnName() == null ? "" : rule.columnName();
            operator = rule.operator() == null ? StyleOperator.EQ.name() : rule.operator();
            literal1 = rule.literal1() == null ? "" : rule.literal1();
            literal2 = rule.literal2() == null ? "" : rule.literal2();
            fgArgb = rule.fgArgb();
            bgArgb = rule.bgArgb();
            bold = rule.bold();
            italic = rule.italic();
        }
    }

    private final List<Draft> drafts = new ArrayList<>();
    private final List<String> columnNames;
    private final java.util.Map<String, String> columnLabels;
    private final boolean freeColumnText;
    private final Function<List<StyleRule>, List<String>> validator;
    private final String ownerScope;
    private final String ownerId;

    private final RuleTableModel tableModel = new RuleTableModel();
    private final JTable table = new JTable(tableModel);
    private final JComboBox<String> columnCombo = new JComboBox<>();
    private final JTextField columnField = new JTextField(14);
    private final JComboBox<StyleOperator> operatorCombo = new JComboBox<>(StyleOperator.values());
    private final JTextField literal1Field = new JTextField(14);
    private final JTextField literal2Field = new JTextField(14);
    private final JButton fgChooseButton = new JButton("Choose…");
    private final JButton fgClearButton = new JButton("None");
    private final JButton bgChooseButton = new JButton("Choose…");
    private final JButton bgClearButton = new JButton("None");
    private final JLabel fgSwatch = new JLabel("None");
    private final JLabel bgSwatch = new JLabel("None");
    private final JComboBox<String> boldCombo = new JComboBox<>(new String[]{"Default", "Yes", "No"});
    private final JComboBox<String> italicCombo = new JComboBox<>(new String[]{"Default", "Yes", "No"});
    private final JLabel previewLabel = new JLabel("Sample text");
    private boolean updatingEditor;
    private boolean updatingTable;

    public StyleRuleEditorPanel(List<StyleRule> initialRules, List<String> columnNames,
                                boolean freeColumnText,
                                Function<List<StyleRule>, List<String>> validator,
                                String ownerScope, String ownerId) {
        this(initialRules, columnNames, freeColumnText, validator, ownerScope, ownerId, Map.of());
    }

    public StyleRuleEditorPanel(List<StyleRule> initialRules, List<String> columnNames,
                                boolean freeColumnText,
                                Function<List<StyleRule>, List<String>> validator,
                                String ownerScope, String ownerId,
                                Map<String, String> columnLabels) {
        super(new BorderLayout(6, 6));
        this.columnNames = columnNames == null ? List.of() : List.copyOf(columnNames);
        this.columnLabels = columnLabels == null ? Map.of() : Map.copyOf(columnLabels);
        this.freeColumnText = freeColumnText;
        this.validator = validator == null ? rules -> List.of() : validator;
        this.ownerScope = ownerScope;
        this.ownerId = ownerId;
        for (String name : this.columnNames) {
            columnCombo.addItem(name);
        }
        if (!this.columnLabels.isEmpty()) {
            columnCombo.setRenderer(new DefaultListCellRenderer() {
                @Override
                public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                              boolean isSelected, boolean cellHasFocus) {
                    return super.getListCellRendererComponent(list,
                            labelFor(value == null ? null : value.toString()), index, isSelected, cellHasFocus);
                }
            });
        }
        if (initialRules != null) {
            for (StyleRule rule : initialRules) {
                if (rule != null) {
                    drafts.add(new Draft(rule));
                }
            }
        }
        buildUi();
        if (!drafts.isEmpty()) {
            table.getSelectionModel().setSelectionInterval(0, 0);
        }
        loadEditorFromSelection();
    }

    private void buildUi() {
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowHeight(Math.max(24, table.getRowHeight() + 4));
        table.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && !updatingTable) {
                loadEditorFromSelection();
            }
        });
        tableModel.fireTableDataChanged();

        JButton add = new JButton("Add");
        JButton remove = new JButton("Remove");
        JButton up = new JButton("Up");
        JButton down = new JButton("Down");
        add.addActionListener(e -> {
            Draft draft = new Draft();
            if (!columnNames.isEmpty()) {
                draft.column = columnNames.get(0);
            }
            drafts.add(draft);
            int row = drafts.size() - 1;
            tableModel.fireTableDataChanged();
            table.getSelectionModel().setSelectionInterval(row, row);
            loadEditorFromSelection();
        });
        remove.addActionListener(e -> {
            int row = table.getSelectedRow();
            if (row >= 0 && row < drafts.size()) {
                drafts.remove(row);
                tableModel.fireTableDataChanged();
                int next = Math.min(Math.max(0, row), drafts.size() - 1);
                if (next >= 0) {
                    table.getSelectionModel().setSelectionInterval(next, next);
                }
                loadEditorFromSelection();
            }
        });
        up.addActionListener(e -> moveSelected(-1));
        down.addActionListener(e -> moveSelected(1));
        JPanel side = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        side.add(add);
        side.add(remove);
        side.add(up);
        side.add(down);
        JPanel listPanel = new JPanel(new BorderLayout());
        listPanel.add(new JScrollPane(table), BorderLayout.CENTER);
        listPanel.add(side, BorderLayout.SOUTH);

        JPanel editor = new JPanel(new GridBagLayout());
        editor.setBorder(BorderFactory.createTitledBorder("Selected rule"));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(2, 4, 2, 4);
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;
        int row = 0;
        addRow(editor, c, row++, "Column", freeColumnText ? columnField : columnCombo);
        addRow(editor, c, row++, "Operator", operatorCombo);
        addRow(editor, c, row++, "Value 1", literal1Field);
        addRow(editor, c, row++, "Value 2 (BETWEEN)", literal2Field);
        JPanel fgPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
        fgPanel.add(fgChooseButton);
        fgPanel.add(fgClearButton);
        fgPanel.add(fgSwatch);
        addRow(editor, c, row++, "Foreground", fgPanel);
        JPanel bgPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
        bgPanel.add(bgChooseButton);
        bgPanel.add(bgClearButton);
        bgPanel.add(bgSwatch);
        addRow(editor, c, row++, "Background", bgPanel);
        addRow(editor, c, row++, "Bold", boldCombo);
        addRow(editor, c, row++, "Italic", italicCombo);
        JPanel previewPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 4));
        previewLabel.setOpaque(true);
        previewLabel.setBorder(BorderFactory.createEmptyBorder(4, 10, 4, 10));
        previewPanel.add(new JLabel("Preview:"));
        previewPanel.add(previewLabel);
        c.gridx = 0;
        c.gridy = row;
        c.gridwidth = 2;
        editor.add(previewPanel, c);

        columnCombo.addActionListener(e -> editorChanged());
        operatorCombo.addActionListener(e -> editorChanged());
        DocumentListener textListener = new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                editorChanged();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                editorChanged();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                editorChanged();
            }
        };
        columnField.getDocument().addDocumentListener(textListener);
        literal1Field.getDocument().addDocumentListener(textListener);
        literal2Field.getDocument().addDocumentListener(textListener);
        boldCombo.addActionListener(e -> editorChanged());
        italicCombo.addActionListener(e -> editorChanged());
        operatorCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                          boolean isSelected, boolean cellHasFocus) {
                return super.getListCellRendererComponent(list, value == null ? "" : value.toString(),
                        index, isSelected, cellHasFocus);
            }
        });
        fgChooseButton.addActionListener(e -> chooseColor(true));
        bgChooseButton.addActionListener(e -> chooseColor(false));
        fgClearButton.addActionListener(e -> setColor(true, null));
        bgClearButton.addActionListener(e -> setColor(false, null));

        JPanel center = new JPanel(new BorderLayout(6, 0));
        center.add(listPanel, BorderLayout.CENTER);
        center.add(editor, BorderLayout.EAST);
        add(center, BorderLayout.CENTER);
        setPreferredSize(new Dimension(880, 420));
        updateOperatorFields();
        updatePreview();
    }

    private static void addRow(JPanel panel, GridBagConstraints c, int row, String label, Component field) {
        c.gridwidth = 1;
        c.gridx = 0;
        c.gridy = row;
        c.weightx = 0;
        panel.add(new JLabel(label), c);
        c.gridx = 1;
        c.weightx = 1;
        panel.add(field, c);
    }

    private void moveSelected(int delta) {
        int row = table.getSelectedRow();
        int target = row + delta;
        if (row < 0 || row >= drafts.size() || target < 0 || target >= drafts.size()) {
            return;
        }
        Draft moved = drafts.remove(row);
        drafts.add(target, moved);
        tableModel.fireTableDataChanged();
        table.getSelectionModel().setSelectionInterval(target, target);
        loadEditorFromSelection();
    }

    private void loadEditorFromSelection() {
        int row = table.getSelectedRow();
        updatingEditor = true;
        try {
            if (row < 0 || row >= drafts.size()) {
                columnCombo.setEnabled(false);
                columnField.setEnabled(false);
                operatorCombo.setEnabled(false);
                literal1Field.setEnabled(false);
                literal2Field.setEnabled(false);
                fgChooseButton.setEnabled(false);
                fgClearButton.setEnabled(false);
                bgChooseButton.setEnabled(false);
                bgClearButton.setEnabled(false);
                boldCombo.setEnabled(false);
                italicCombo.setEnabled(false);
                return;
            }
            Draft draft = drafts.get(row);
            columnCombo.setEnabled(!freeColumnText);
            columnField.setEnabled(freeColumnText);
            columnField.setText(freeColumnText ? draft.column : "");
            if (!freeColumnText) {
                if (columnCombo.getItemCount() == 0) {
                    columnCombo.addItem(draft.column);
                }
                columnCombo.setSelectedItem(draft.column);
            }
            StyleOperator operator;
            try {
                operator = StyleOperator.parse(draft.operator);
            } catch (IllegalArgumentException e) {
                operator = StyleOperator.EQ;
            }
            operatorCombo.setEnabled(true);
            operatorCombo.setSelectedItem(operator);
            literal1Field.setEnabled(operator.usesLiteral1());
            literal1Field.setText(draft.literal1 == null ? "" : draft.literal1);
            literal2Field.setEnabled(operator.usesLiteral2());
            literal2Field.setText(draft.literal2 == null ? "" : draft.literal2);
            boldCombo.setEnabled(true);
            italicCombo.setEnabled(true);
            boldCombo.setSelectedItem(boolLabel(draft.bold));
            italicCombo.setSelectedItem(boolLabel(draft.italic));
            fgChooseButton.setEnabled(true);
            fgClearButton.setEnabled(true);
            bgChooseButton.setEnabled(true);
            bgClearButton.setEnabled(true);
            updateSwatches();
        } finally {
            updatingEditor = false;
        }
        updatePreview();
    }

    private void editorChanged() {
        if (updatingEditor) {
            return;
        }
        int row = table.getSelectedRow();
        if (row < 0 || row >= drafts.size()) {
            updatePreview();
            return;
        }
        Draft draft = drafts.get(row);
        if (freeColumnText) {
            draft.column = columnField.getText();
        } else {
            Object selected = columnCombo.getSelectedItem();
            draft.column = selected == null ? "" : selected.toString();
        }
        StyleOperator operator = operatorCombo.getSelectedItem() instanceof StyleOperator op
                ? op : StyleOperator.EQ;
        draft.operator = operator.name();
        draft.literal1 = literal1Field.getText();
        draft.literal2 = literal2Field.getText();
        draft.bold = parseBool((String) boldCombo.getSelectedItem());
        draft.italic = parseBool((String) italicCombo.getSelectedItem());
        updateOperatorFields();
        updateSwatches();
        updatingTable = true;
        try {
            tableModel.fireTableRowsUpdated(row, row);
        } finally {
            updatingTable = false;
        }
        updatePreview();
    }

    private void updateOperatorFields() {
        StyleOperator operator = operatorCombo.getSelectedItem() instanceof StyleOperator op
                ? op : StyleOperator.EQ;
        literal1Field.setEnabled(operator.usesLiteral1());
        literal2Field.setEnabled(operator.usesLiteral2());
    }

    private void chooseColor(boolean foreground) {
        int row = table.getSelectedRow();
        if (row < 0 || row >= drafts.size()) {
            return;
        }
        Draft draft = drafts.get(row);
        Integer current = foreground ? draft.fgArgb : draft.bgArgb;
        Color initial = current == null ? Color.WHITE : new Color(current, true);
        Color chosen = JColorChooser.showDialog(this, foreground ? "Choose foreground color" : "Choose background color",
                initial);
        if (chosen != null) {
            setColor(foreground, chosen.getRGB());
        }
    }

    private void setColor(boolean foreground, Integer argb) {
        int row = table.getSelectedRow();
        if (row < 0 || row >= drafts.size()) {
            return;
        }
        Draft draft = drafts.get(row);
        if (foreground) {
            draft.fgArgb = argb;
        } else {
            draft.bgArgb = argb;
        }
        updateSwatches();
        updatingTable = true;
        try {
            tableModel.fireTableRowsUpdated(row, row);
        } finally {
            updatingTable = false;
        }
        updatePreview();
    }

    private void updateSwatches() {
        int row = table.getSelectedRow();
        if (row < 0 || row >= drafts.size()) {
            return;
        }
        Draft draft = drafts.get(row);
        styleSwatch(fgSwatch, draft.fgArgb);
        styleSwatch(bgSwatch, draft.bgArgb);
    }

    private static void styleSwatch(JLabel label, Integer argb) {
        if (argb == null) {
            label.setText("None");
            label.setOpaque(false);
            label.setForeground(label.getParent() == null ? Color.GRAY : label.getParent().getForeground());
        } else {
            Color color = new Color(argb, true);
            label.setText(String.format("#%08X", argb));
            label.setOpaque(true);
            label.setBackground(color);
            int luminance = (color.getRed() * 299 + color.getGreen() * 587 + color.getBlue() * 114) / 1000;
            label.setForeground(luminance > 140 ? Color.BLACK : Color.WHITE);
        }
    }

    private void updatePreview() {
        int row = table.getSelectedRow();
        int fontStyle = Font.PLAIN;
        Color fg = new Color(30, 30, 30);
        Color bg = new Color(245, 245, 245);
        if (row >= 0 && row < drafts.size()) {
            Draft draft = drafts.get(row);
            if (draft.fgArgb != null) {
                fg = new Color(draft.fgArgb, true);
            }
            if (draft.bgArgb != null) {
                bg = new Color(draft.bgArgb, true);
            }
            if (Boolean.TRUE.equals(draft.bold)) {
                fontStyle |= Font.BOLD;
            }
            if (Boolean.TRUE.equals(draft.italic)) {
                fontStyle |= Font.ITALIC;
            }
        }
        previewLabel.setForeground(fg);
        previewLabel.setBackground(bg);
        previewLabel.setFont(previewLabel.getFont().deriveFont(fontStyle));
    }

    private static String boolLabel(Boolean value) {
        if (value == null) {
            return "Default";
        }
        return value ? "Yes" : "No";
    }

    private static Boolean parseBool(String text) {
        if ("Yes".equals(text)) {
            return Boolean.TRUE;
        }
        if ("No".equals(text)) {
            return Boolean.FALSE;
        }
        return null;
    }

    public List<StyleRule> getRules() {
        List<StyleRule> result = new ArrayList<>();
        for (int i = 0; i < drafts.size(); i++) {
            Draft draft = drafts.get(i);
            boolean uses1 = true;
            boolean uses2 = false;
            try {
                StyleOperator op = StyleOperator.parse(draft.operator);
                uses1 = op.usesLiteral1();
                uses2 = op.usesLiteral2();
            } catch (IllegalArgumentException ignored) {
                // keep values for validation to report
            }
            result.add(new StyleRule(ownerScope, ownerId, i, draft.column, draft.operator,
                    uses1 ? draft.literal1 : null, uses2 ? draft.literal2 : null,
                    draft.fgArgb, draft.bgArgb, draft.bold, draft.italic));
        }
        return result;
    }

    public List<String> validationErrors() {
        return validator.apply(getRules());
    }

    private String labelFor(String columnName) {
        if (columnName == null) {
            return "";
        }
        return columnLabels.getOrDefault(columnName, columnName);
    }

    private final class RuleTableModel extends AbstractTableModel {
        private final String[] headers = {"#", "Column", "Operator", "Value 1", "Value 2",
                "Foreground", "Background", "Bold", "Italic"};

        @Override
        public int getRowCount() {
            return drafts.size();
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
            Draft draft = drafts.get(rowIndex);
            return switch (columnIndex) {
                case 0 -> rowIndex + 1;
                case 1 -> labelFor(draft.column);
                case 2 -> draft.operator;
                case 3 -> draft.literal1;
                case 4 -> draft.literal2;
                case 5 -> draft.fgArgb == null ? "default" : String.format("#%08X", draft.fgArgb);
                case 6 -> draft.bgArgb == null ? "default" : String.format("#%08X", draft.bgArgb);
                case 7 -> draft.bold == null ? "default" : (draft.bold ? "yes" : "no");
                case 8 -> draft.italic == null ? "default" : (draft.italic ? "yes" : "no");
                default -> "";
            };
        }
    }
}
