package net.weichware.jtable.ui;

import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.io.ExportFormat;
import net.weichware.jtable.io.ExportLineEnding;
import net.weichware.jtable.io.ExportRequest;
import net.weichware.jtable.io.ExportSource;

import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import java.awt.Component;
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
        for (ExportFormat format : ExportFormat.values()) {
            FormatOptions options = new FormatOptions(format, headerLabel, formattedByDefault, defaultSheetName);
            optionsByFormat.put(format, options);
            addTab(format.displayName(), options);
        }
    }

    public ExportFormat selectedFormat() {
        return ((FormatOptions) getSelectedComponent()).format;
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
        private final JCheckBox headerCheck;
        private final JComboBox<Delimiter> delimiterCombo = new JComboBox<>(Delimiter.values());
        private final JComboBox<Quote> quoteCombo = new JComboBox<>(Quote.values());
        private final JComboBox<ExportLineEnding> lineEndingCombo = new JComboBox<>(ExportLineEnding.values());
        private final JComboBox<String> charsetCombo = new JComboBox<>(new String[]{"UTF-8", "UTF-16",
                "ISO-8859-1", "windows-1252"});
        private final JTextField nullField = new JTextField("", 10);
        private final JCheckBox formattedCheck = new JCheckBox("Formatted values (display formats)");
        private final JTextField sheetField;

        FormatOptions(ExportFormat format, String headerLabel, boolean formattedByDefault,
                      String defaultSheetName) {
            super(new GridBagLayout());
            this.format = format;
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
            }
            formattedCheck.setToolTipText(
                    "Off: raw ISO/numeric values for fidelity. On: effective display formats.");
        }

        ExportRequest buildRequest(Path file, ExportSource source, ColumnDisplayLayout layout,
                                   DisplayFormats formats) {
            char delimiter = delimiterCombo.getSelectedItem() instanceof Delimiter d
                    ? d.character() : format.defaultDelimiter();
            char quote = quoteCombo.getSelectedItem() instanceof Quote q ? q.character() : '"';
            Charset charset = Charset.forName((String) charsetCombo.getSelectedItem());
            ExportLineEnding lineEnding = (ExportLineEnding) lineEndingCombo.getSelectedItem();
            boolean formatted = format != ExportFormat.SQL && formattedCheck.isSelected();
            return new ExportRequest(file, format, source, headerCheck.isSelected(), charset,
                    delimiter, quote, nullField.getText(), formatted, sheetField.getText(),
                    layout, formats, lineEnding);
        }
    }
}
