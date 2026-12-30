package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.config.ColumnDisplay;
import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.grid.TableTab;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DisplayFormatValidator;
import net.weichware.jtable.model.StyleRule;
import net.weichware.jtable.model.StyleRuleValidator;
import net.weichware.jtable.model.TableMeta;

import net.weichware.jtable.ui.UiSizing;
import javax.swing.BorderFactory;
import javax.swing.DefaultCellEditor;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;

/**
 * Column display settings dialog for a base table or view: label, visibility, order,
 * width px, alignment override, format override and owner conditional style rules.
 * Validation happens in headless models before metadata is written.
 */
public final class ColumnDisplaySettingsDialog {

    private ColumnDisplaySettingsDialog() {
    }

    /** Headless editable model backing the dialog table. */
    public static final class ColumnModel extends AbstractTableModel {

        public static final int COL_COLUMN = 0;
        public static final int COL_LABEL = 1;
        public static final int COL_VISIBLE = 2;
        public static final int COL_ORDER = 3;
        public static final int COL_WIDTH = 4;
        public static final int COL_ALIGNMENT = 5;
        public static final int COL_FORMAT = 6;
        private static final String[] HEADERS = {
                "Column", "Label", "Visible", "Order", "Width (px)", "Alignment", "Format override"
        };

        private static final class Row {
            final ColumnMeta column;
            String label;
            boolean visible;
            String order;
            String width;
            ColumnDisplay.Alignment alignment;
            String format;

            Row(ColumnMeta column, ColumnDisplay display) {
                this.column = column;
                this.label = display.label();
                this.visible = display.visible();
                this.order = Integer.toString(display.order());
                this.width = Integer.toString(display.width());
                this.alignment = display.alignment();
                this.format = display.formatOverride();
            }
        }

        private final List<Row> rows = new ArrayList<>();

        public ColumnModel(TableMeta meta, ColumnDisplayLayout layout) {
            for (int i = 0; i < meta.columns().size(); i++) {
                ColumnMeta column = meta.columns().get(i);
                ColumnDisplay display = layout == null
                        ? new ColumnDisplay(column.name(), column.name(), true, i,
                        ColumnDisplay.DEFAULT_WIDTH, ColumnDisplay.Alignment.DEFAULT, "")
                        : layout.display(column.name());
                rows.add(new Row(column, display));
            }
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return HEADERS.length;
        }

        @Override
        public String getColumnName(int column) {
            return HEADERS[column];
        }

        @Override
        public Class<?> getColumnClass(int columnIndex) {
            return columnIndex == COL_VISIBLE ? Boolean.class : String.class;
        }

        @Override
        public boolean isCellEditable(int rowIndex, int columnIndex) {
            return columnIndex != COL_COLUMN;
        }

        public ColumnMeta columnAt(int rowIndex) {
            return rows.get(rowIndex).column;
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            Row row = rows.get(rowIndex);
            return switch (columnIndex) {
                case COL_COLUMN -> row.column.name();
                case COL_LABEL -> row.label;
                case COL_VISIBLE -> row.visible;
                case COL_ORDER -> row.order;
                case COL_WIDTH -> row.width;
                case COL_ALIGNMENT -> row.alignment;
                case COL_FORMAT -> row.format;
                default -> null;
            };
        }

        @Override
        public void setValueAt(Object aValue, int rowIndex, int columnIndex) {
            Row row = rows.get(rowIndex);
            switch (columnIndex) {
                case COL_LABEL -> row.label = aValue == null ? "" : aValue.toString();
                case COL_VISIBLE -> row.visible = Boolean.TRUE.equals(aValue);
                case COL_ORDER -> row.order = aValue == null ? "" : aValue.toString();
                case COL_WIDTH -> row.width = aValue == null ? "" : aValue.toString();
                case COL_ALIGNMENT -> row.alignment = aValue instanceof ColumnDisplay.Alignment alignment
                        ? alignment : ColumnDisplay.Alignment.parse(aValue == null ? null : aValue.toString());
                case COL_FORMAT -> row.format = aValue == null ? "" : aValue.toString();
                default -> {
                    // read-only column name
                }
            }
            fireTableCellUpdated(rowIndex, columnIndex);
        }

        public List<String> validationErrors() {
            List<String> errors = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                Row row = rows.get(i);
                String label = row.column.name();
                int order = parseInt(row.order);
                if (order < 0) {
                    errors.add(label + ": order must be an integer 0 or greater");
                }
                int width = parseInt(row.width);
                if (width < ColumnDisplay.MIN_WIDTH || width > ColumnDisplay.MAX_WIDTH) {
                    errors.add(label + ": width must be an integer between " + ColumnDisplay.MIN_WIDTH
                            + " and " + ColumnDisplay.MAX_WIDTH + " px");
                }
                DisplayFormatValidator.validate(row.column.category(), row.format)
                        .ifPresent(error -> errors.add(label + ": " + error));
            }
            return errors;
        }

        /** Builds displays; call only after {@link #validationErrors()} is empty. */
        public List<ColumnDisplay> toDisplays() {
            List<ColumnDisplay> displays = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                Row row = rows.get(i);
                int order = parseInt(row.order);
                int width = parseInt(row.width);
                String label = row.label == null || row.label.isBlank() ? row.column.name() : row.label.trim();
                displays.add(new ColumnDisplay(row.column.name(), label, row.visible,
                        order < 0 ? i : order,
                        width <= 0 ? ColumnDisplay.DEFAULT_WIDTH : width,
                        row.alignment == null ? ColumnDisplay.Alignment.DEFAULT : row.alignment,
                        row.format == null ? "" : row.format));
            }
            return displays;
        }

        private static int parseInt(String text) {
            if (text == null || text.isBlank()) {
                return -1;
            }
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException e) {
                return -1;
            }
        }
    }

    /** Shared table configuration for column display settings table (table and pivot). */
    public static JTable configureDisplayTable(ColumnModel model, String selectedColumnName) {
        JTable table = new JTable(model);
        TableSupport.configure(table, true);
        UiSizing.setFontBasedRowHeight(table, 24, 4);
        JComboBox<ColumnDisplay.Alignment> alignmentCombo =
                new JComboBox<>(ColumnDisplay.Alignment.values());
        table.getColumnModel().getColumn(ColumnModel.COL_ALIGNMENT)
                .setCellEditor(new DefaultCellEditor(alignmentCombo));
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(ColumnModel.COL_LABEL), 140);
        UiSizing.setColumnPreferredWidth(table.getColumnModel().getColumn(ColumnModel.COL_FORMAT), 150);
        if (selectedColumnName != null) {
            for (int i = 0; i < model.getRowCount(); i++) {
                if (model.columnAt(i).name().equals(selectedColumnName)) {
                    table.getSelectionModel().setSelectionInterval(i, i);
                    break;
                }
            }
        }
        return table;
    }

    private static String escapeHtml(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    public static void show(Component parent, AppContext context, TableTab tab, String selectedColumnName) {
        if (tab == null || !tab.isDisplaySettingsEditable()) {
            return;
        }
        TableMeta meta = tab.meta();
        ColumnDisplayLayout layout = tab.displayLayout();
        ColumnModel model = new ColumnModel(meta, layout);
        boolean viewMode = tab.currentView() != null;
        String title = viewMode
                ? "Display Settings — View \"" + tab.currentView().name() + "\" on " + tab.ref().displayName()
                : "Display Settings — " + tab.ref().displayName();
        JDialog dialog = Dialogs.modal(parent, title);

        JTable table = configureDisplayTable(model, selectedColumnName);

        JLabel hint = new JLabel("<html>Order is a 0-based sort index; hidden columns stay defined. Format override "
                + "applies to numeric and date/time columns (blank = inherited default).</html>");
        hint.setBorder(UiSizing.emptyBorder(6, 8, 6, 8));
        JLabel errorLabel = new JLabel(" ");
        errorLabel.setForeground(ThemeColors.errorForeground());
        errorLabel.setVisible(false);
        errorLabel.setBorder(UiSizing.emptyBorder(2, 8, 2, 8));
        JPanel columnsPanel = new JPanel(new BorderLayout());
        columnsPanel.add(hint, BorderLayout.NORTH);
        columnsPanel.add(new JScrollPane(table), BorderLayout.CENTER);

        List<String> columnNames = meta.columns().stream().map(ColumnMeta::name).toList();
        StyleRuleEditorPanel stylePanel = new StyleRuleEditorPanel(tab.ownStyleRules(), columnNames, false,
                rules -> StyleRuleValidator.validate(rules, meta, layout, tab.formats()),
                tab.styleOwnerScope(), tab.styleOwnerId());
        JTabbedPane tabbed = new JTabbedPane();
        tabbed.addTab("Columns", columnsPanel);
        tabbed.addTab("Conditional Styles", stylePanel);

        JButton save = new JButton("Save");
        JButton cancel = new JButton("Cancel");
        JPanel buttons = DialogButtons.panel(
                DialogButtons.primary(save), DialogButtons.cancel(cancel));

        cancel.addActionListener(e -> dialog.dispose());
        save.addActionListener(e -> {
            if (table.isEditing() && !table.getCellEditor().stopCellEditing()) {
                return;
            }
            List<String> errors = new ArrayList<>(model.validationErrors());
            if (!errors.isEmpty()) {
                errorLabel.setText("<html>" + String.join("<br>", errors.stream().map(ColumnDisplaySettingsDialog::escapeHtml).toList()) + "</html>");
                errorLabel.setVisible(true);
                Dialogs.focusComponent(table);
                return;
            }
            List<String> saveErrors = tab.saveDisplayAndStyleSettings(model.toDisplays(), stylePanel.getRules());
            if (!saveErrors.isEmpty()) {
                errorLabel.setText("<html>" + String.join("<br>", saveErrors.stream().map(ColumnDisplaySettingsDialog::escapeHtml).toList()) + "</html>");
                errorLabel.setVisible(true);
                return;
            }
            dialog.dispose();
        });

        JPanel southPanel = new JPanel(new BorderLayout());
        southPanel.add(errorLabel, BorderLayout.NORTH);
        southPanel.add(buttons, BorderLayout.SOUTH);
        JPanel content = new JPanel(new BorderLayout());
        content.add(tabbed, BorderLayout.CENTER);
        content.add(southPanel, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        DialogButtons.setDefaultButton(dialog.getRootPane(), save);
        Dialogs.installKeyboard(dialog.getRootPane(), save, dialog::dispose);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(680, 420),
                UiSizing.logicalDimension(980, 620));
        Dialogs.firstFocus(dialog, table);
        dialog.setLocationRelativeTo(parent);
        context.status("Editing display settings for " + tab.ref().displayName());
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
    }

}
