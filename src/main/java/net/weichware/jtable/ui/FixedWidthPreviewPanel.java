package net.weichware.jtable.ui;

import net.weichware.jtable.io.FixedWidthColumn;
import net.weichware.jtable.io.FixedWidthField;
import net.weichware.jtable.io.FixedWidthLayout;
import net.weichware.jtable.io.FixedWidthRecord;
import net.weichware.jtable.io.FixedWidthRecordReader;
import net.weichware.jtable.io.FixedWidthSpec;

import javax.swing.BorderFactory;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Font;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

/** Byte-aware sample preview showing field byte boundaries and decoded sample fields. */
public final class FixedWidthPreviewPanel extends JPanel {

    private static final int MAX_PREVIEW_ROWS = 20;

    private final JTextArea boundaryArea = new JTextArea(8, 60);
    private final PreviewModel previewModel = new PreviewModel();
    private final JTable previewTable = new JTable(previewModel);

    public FixedWidthPreviewPanel() {
        super(new BorderLayout(0, 4));
        boundaryArea.setEditable(false);
        boundaryArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        boundaryArea.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
        previewTable.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        UiSizing.setRowHeight(previewTable, 22);
        JScrollPane boundaryScroll = new JScrollPane(boundaryArea);
        boundaryScroll.setBorder(BorderFactory.createTitledBorder("Byte boundaries and sample records"));
        JScrollPane tableScroll = new JScrollPane(previewTable);
        tableScroll.setBorder(BorderFactory.createTitledBorder("Decoded sample fields"));
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, boundaryScroll, tableScroll);
        split.setResizeWeight(0.55);
        add(split, BorderLayout.CENTER);
    }

    public void clear(String message) {
        boundaryArea.setText(message == null ? "" : message);
        previewModel.setData(List.of(), List.of());
    }

    public void setSpec(byte[] sample, FixedWidthSpec spec) {
        setSpec(sample, false, spec);
    }

    public void setSpec(byte[] sample, boolean sampleComplete, FixedWidthSpec spec) {
        if (spec == null) {
            clear("Enter at least one column to preview byte boundaries.");
            return;
        }
        FixedWidthLayout layout;
        try {
            layout = new FixedWidthLayout(spec);
        } catch (RuntimeException e) {
            clear("Invalid specification: " + e.getMessage());
            return;
        }
        StringBuilder text = new StringBuilder();
        text.append("Record length: ").append(layout.recordLength()).append(" byte(s) = fields ")
                .append(layout.dataLength()).append(" + terminator ")
                .append(layout.terminatorLength()).append('\n');
        text.append(boundaryTemplate(spec, layout));
        text.append("Byte offsets: ");
        List<String> ranges = new ArrayList<>();
        for (int i = 0; i < spec.columns().size(); i++) {
            int start = layout.fieldOffset(i);
            int end = start + layout.fieldStorageLength(i);
            ranges.add(spec.columns().get(i).name() + " [" + start + ".." + end + ")");
        }
        int dataEnd = layout.dataLength();
        if (layout.terminatorLength() > 0) {
            ranges.add("terminator [" + dataEnd + ".." + layout.recordLength() + ")");
        }
        text.append(String.join("  ", ranges)).append('\n');
        if (sample == null || sample.length == 0) {
            text.append("\n(no sample data)");
            previewModel.setData(List.of(), spec.columns());
            boundaryArea.setText(text.toString());
            return;
        }

        List<FixedWidthRecord> records = new ArrayList<>();
        String error = null;
        int usableLength = sampleComplete
                ? sample.length
                : (sample.length / layout.recordLength()) * layout.recordLength();
        if (usableLength > 0) {
            try (FixedWidthRecordReader reader = new FixedWidthRecordReader(
                    new ByteArrayInputStream(Arrays.copyOf(sample, usableLength)), spec, layout)) {
                FixedWidthRecord record;
                while (records.size() < MAX_PREVIEW_ROWS && (record = reader.nextRecord()) != null) {
                    records.add(record);
                    text.append("\nRecord ").append(record.number()).append(" (byte offset ")
                            .append(record.byteOffset()).append("): ");
                    List<String> pieces = new ArrayList<>();
                    for (int i = 0; i < record.fields().size(); i++) {
                        FixedWidthColumn column = spec.columns().get(i);
                        pieces.add(column.name() + "=" + display(record.fields().get(i), column));
                    }
                    text.append(String.join(" | ", pieces));
                }
            } catch (Exception e) {
                error = e.getMessage();
            }
        }
        if (error != null) {
            text.append("\nPreview error: ").append(error);
        } else if (records.isEmpty()) {
            text.append("\n(sample is shorter than one record)");
        }
        boundaryArea.setText(text.toString());
        boundaryArea.setCaretPosition(0);
        previewModel.setData(records, spec.columns());
    }

    private static String boundaryTemplate(FixedWidthSpec spec, FixedWidthLayout layout) {
        StringBuilder top = new StringBuilder("+");
        StringBuilder names = new StringBuilder("|");
        StringBuilder widths = new StringBuilder("|");
        List<FixedWidthColumn> columns = spec.columns();
        for (int i = 0; i < columns.size(); i++) {
            FixedWidthColumn column = columns.get(i);
            int cells = Math.max(4, Math.min(24, layout.fieldStorageLength(i)));
            String name = column.name();
            String widthLabel = column.width() + "B";
            top.append("-".repeat(cells + 2)).append('+');
            names.append(' ').append(pad(name, cells)).append(" |");
            widths.append(' ').append(pad(widthLabel, cells)).append(" |");
        }
        return top + "\n" + names + "\n" + widths + "\n" + top + "\n";
    }

    private static String pad(String value, int width) {
        String trimmed = value.length() <= width ? value : value.substring(0, width);
        return trimmed + " ".repeat(Math.max(0, width - trimmed.length()));
    }

    private static String display(FixedWidthField field, FixedWidthColumn column) {
        if (field.empty()) {
            return column.emptyAsNull() ? "NULL" : "\"\"";
        }
        if (column.binary()) {
            return "[BLOB " + field.byteLength() + " bytes: "
                    + HexFormat.of().formatHex(Arrays.copyOf(field.content(), Math.min(8, field.byteLength())))
                    + (field.byteLength() > 8 ? "…" : "") + "]";
        }
        return "\"" + field.text().replace("\r", "\\r").replace("\n", "\\n").replace("\0", "\\0") + "\"";
    }

    private final class PreviewModel extends AbstractTableModel {
        private List<FixedWidthRecord> records = List.of();
        private List<FixedWidthColumn> columns = List.of();

        void setData(List<FixedWidthRecord> newRecords, List<FixedWidthColumn> newColumns) {
            records = newRecords == null ? List.of() : List.copyOf(newRecords);
            columns = newColumns == null ? List.of() : List.copyOf(newColumns);
            fireTableStructureChanged();
            for (int i = 0; i < columns.size(); i++) {
                if (i < getColumnCount()) {
                    previewTable.getColumnModel().getColumn(i).setPreferredWidth(
                            Math.max(70, Math.min(240, columns.get(i).width() * 10 + 20)));
                }
            }
        }

        @Override
        public int getRowCount() {
            return records.size();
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
            if (rowIndex >= records.size() || columnIndex >= columns.size()) {
                return "";
            }
            FixedWidthField field = records.get(rowIndex).fields().get(columnIndex);
            return display(field, columns.get(columnIndex));
        }

        @Override
        public boolean isCellEditable(int rowIndex, int columnIndex) {
            return false;
        }
    }
}
