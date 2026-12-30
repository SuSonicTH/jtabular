package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.io.ExportFormat;
import net.weichware.jtable.io.ExportLineEnding;
import net.weichware.jtable.io.ExportRequest;
import net.weichware.jtable.io.ExportSource;
import net.weichware.jtable.io.FixedWidthSpec;
import net.weichware.jtable.io.FixedWidthSpecStore;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;

/**
 * Format tabs and their relevant options for file exports. Each tab keeps its own options and
 * only displays controls that affect that output format.
 */
public final class ExportOptionsTabs extends JTabbedPane {

    private final Map<ExportFormat, FormatOptions> optionsByFormat = new EnumMap<>(ExportFormat.class);

    public ExportOptionsTabs(String headerLabel, boolean formattedByDefault, String defaultSheetName) {
        this(headerLabel, formattedByDefault, defaultSheetName, null);
    }

    public ExportOptionsTabs(String headerLabel, boolean formattedByDefault, String defaultSheetName,
                             AppContext context) {
        for (ExportFormat format : ExportFormat.values()) {
            FormatOptions options = new FormatOptions(format, headerLabel, formattedByDefault, defaultSheetName,
                    context);
            optionsByFormat.put(format, options);
            addTab(format.displayName(), options);
        }
        addChangeListener(e -> {
            Component selected = getSelectedComponent();
            if (selected instanceof FormatOptions options) {
                options.onShown();
            }
        });
    }

    public ExportFormat selectedFormat() {
        return ((FormatOptions) getSelectedComponent()).format;
    }

    /** Selects the tab for a saved export format; unknown values are ignored. */
    public void selectFormat(ExportFormat format) {
        FormatOptions options = optionsByFormat.get(format);
        if (options != null) {
            setSelectedComponent(options);
        }
    }

    public ExportRequest buildRequest(Path file, ExportSource source, ColumnDisplayLayout layout,
                                      DisplayFormats formats) {
        FormatOptions options = (FormatOptions) getSelectedComponent();
        return options.buildRequest(file, source, layout, formats);
    }

    private static void addRow(JPanel panel, GridBagConstraints gc, int row, String label,
                               Component field) {
        gc.gridy = row;
        gc.gridx = 0;
        gc.gridwidth = 1;
        panel.add(new JLabel(label), gc);
        gc.gridx = 1;
        gc.gridwidth = 1;
        panel.add(field, gc);
    }

    private static void addWide(JPanel panel, GridBagConstraints gc, int row, Component field) {
        gc.gridy = row;
        gc.gridx = 0;
        gc.gridwidth = 2;
        gc.fill = GridBagConstraints.HORIZONTAL;
        panel.add(field, gc);
        gc.gridwidth = 1;
    }

    private enum Delimiter {
        COMMA("Comma (,)", ','),
        SEMICOLON("Semicolon (;)", ';'),
        TAB("Tab", '\t'),
        PIPE("Pipe (|)", '|'),
        NUL("NUL (0x00)", '\0');

        private final String displayName;
        private final char character;

        Delimiter(String displayName, char character) {
            this.displayName = displayName;
            this.character = character;
        }

        char character() {
            return character;
        }

        @Override
        public String toString() {
            return displayName;
        }
    }

    private enum Quote {
        DOUBLE("Double quote (\")", '"'),
        SINGLE("Single quote (')", '\'');

        private final String displayName;
        private final char character;

        Quote(String displayName, char character) {
            this.displayName = displayName;
            this.character = character;
        }

        char character() {
            return character;
        }

        @Override
        public String toString() {
            return displayName;
        }
    }

    private static final class FormatOptions extends JPanel {
        private final ExportFormat format;
        private final AppContext context;
        private final JCheckBox headerCheck;
        private final JComboBox<Delimiter> delimiterCombo = new JComboBox<>(Delimiter.values());
        private final JComboBox<Quote> quoteCombo = new JComboBox<>(Quote.values());
        private final JComboBox<ExportLineEnding> lineEndingCombo = new JComboBox<>(ExportLineEnding.values());
        private final JComboBox<String> charsetCombo = new JComboBox<>(new String[]{"UTF-8", "ISO-8859-1",
                "windows-1252", "IBM037", "UTF-16"});
        private final JTextField nullField = new JTextField("", 10);
        private final JCheckBox formattedCheck = new JCheckBox("Formatted values (display formats)");
        private final JTextField sheetField;
        private final JComboBox<FixedWidthSpecStore.SavedSpec> fixedSpecCombo = new JComboBox<>();

        FormatOptions(ExportFormat format, String headerLabel, boolean formattedByDefault,
                      String defaultSheetName, AppContext context) {
            super(new GridBagLayout());
            this.format = format;
            this.context = context;
            this.headerCheck = new JCheckBox(headerLabel, true);
            this.formattedCheck.setSelected(formattedByDefault);
            this.sheetField = new JTextField(defaultSheetName, 16);
            setBorder(UiSizing.emptyBorder(10, 10, 6, 10));
            GridBagConstraints gc = new GridBagConstraints();
            UiSizing.setInsets(gc, 3, 4, 3, 4);
            gc.anchor = GridBagConstraints.WEST;
            gc.fill = GridBagConstraints.HORIZONTAL;
            int row = 0;
            switch (format) {
                case CSV, TSV -> {
                    delimiterCombo.setSelectedItem(format == ExportFormat.TSV ? Delimiter.TAB : Delimiter.COMMA);
                    addRow(this, gc, row++, "Delimiter:", delimiterCombo);
                    addRow(this, gc, row++, "Quote:", quoteCombo);
                    addRow(this, gc, row++, "Line ending:", lineEndingCombo);
                    addRow(this, gc, row++, "Encoding:", charsetCombo);
                    addRow(this, gc, row++, "NULL text:", nullField);
                    addWide(this, gc, row++, headerCheck);
                    addWide(this, gc, row, formattedCheck);
                }
                case JSON, NDJSON -> addWide(this, gc, row, formattedCheck);
                case XLSX -> {
                    addRow(this, gc, row++, "Sheet name:", sheetField);
                    addWide(this, gc, row++, headerCheck);
                    addWide(this, gc, row, formattedCheck);
                }
                case SQL -> addWide(this, gc, row, new JLabel(
                        "SQL scripts are written as UTF-8 with raw values."));
                case FIXED_WIDTH -> {
                    JButton editButton = new JButton("New/Edit…");
                    editButton.setEnabled(context != null);
                    editButton.addActionListener(e -> editSpec());
                    JPanel specPanel = new JPanel(new BorderLayout(4, 0));
                    specPanel.add(fixedSpecCombo, BorderLayout.CENTER);
                    specPanel.add(editButton, BorderLayout.EAST);
                    addRow(this, gc, row++, "Specification:", specPanel);
                    addWide(this, gc, row++, new JLabel(
                            "Project and global specifications are listed with their scope; columns bind by name."));
                    addWide(this, gc, row, formattedCheck);
                    refreshFixedSpecs(null);
                }
            }
            formattedCheck.setToolTipText(
                    "Off: raw ISO/numeric values for fidelity. On: effective display formats"
                            + (format == ExportFormat.FIXED_WIDTH ? " using the spec type and pattern." : "."));
        }

        void onShown() {
            if (format == ExportFormat.FIXED_WIDTH) {
                refreshFixedSpecs(fixedSpecCombo.getSelectedItem() instanceof FixedWidthSpecStore.SavedSpec spec
                        ? spec : null);
            }
        }

        private void refreshFixedSpecs(FixedWidthSpecStore.SavedSpec select) {
            Object previous = fixedSpecCombo.getSelectedItem();
            fixedSpecCombo.removeAllItems();
            if (context == null) {
                return;
            }
            for (FixedWidthSpecStore.SavedSpec spec : FixedWidthSpecStore.listAll(
                    context.workspace(), context.settingsStore())) {
                fixedSpecCombo.addItem(spec);
            }
            if (select != null) {
                selectSaved(select);
            } else if (previous instanceof FixedWidthSpecStore.SavedSpec previousSpec) {
                selectSaved(previousSpec);
            } else if (fixedSpecCombo.getItemCount() > 0) {
                fixedSpecCombo.setSelectedIndex(0);
            }
        }

        private void selectSaved(FixedWidthSpecStore.SavedSpec wanted) {
            for (int i = 0; i < fixedSpecCombo.getItemCount(); i++) {
                FixedWidthSpecStore.SavedSpec item = fixedSpecCombo.getItemAt(i);
                if (item.scope() == wanted.scope() && item.name().equalsIgnoreCase(wanted.name())) {
                    fixedSpecCombo.setSelectedIndex(i);
                    return;
                }
            }
        }

        private void editSpec() {
            FixedWidthSpecStore.SavedSpec initial =
                    fixedSpecCombo.getSelectedItem() instanceof FixedWidthSpecStore.SavedSpec spec ? spec : null;
            FixedWidthSpecStore.SavedSpec saved = FixedWidthSpecEditDialog.show(this, context, initial);
            if (saved != null) {
                refreshFixedSpecs(saved);
            }
        }

        ExportRequest buildRequest(Path file, ExportSource source, ColumnDisplayLayout layout,
                                   DisplayFormats formats) {
            char delimiter = delimiterCombo.getSelectedItem() instanceof Delimiter d
                    ? d.character() : format.defaultDelimiter();
            char quote = quoteCombo.getSelectedItem() instanceof Quote q ? q.character() : '"';
            Charset charset = Charset.forName((String) charsetCombo.getSelectedItem());
            ExportLineEnding lineEnding = (ExportLineEnding) lineEndingCombo.getSelectedItem();
            boolean formatted = format != ExportFormat.SQL && formattedCheck.isSelected();
            FixedWidthSpec fixedSpec = null;
            if (format == ExportFormat.FIXED_WIDTH) {
                if (!(fixedSpecCombo.getSelectedItem() instanceof FixedWidthSpecStore.SavedSpec saved)) {
                    throw new IllegalArgumentException("Choose or create a fixed-width specification");
                }
                fixedSpec = saved.spec();
            }
            return new ExportRequest(file, format, source, headerCheck.isSelected(), charset,
                    delimiter, quote, nullField.getText(), formatted, sheetField.getText(),
                    layout, formats, lineEnding, fixedSpec);
        }
    }
}
