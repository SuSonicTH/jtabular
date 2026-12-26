package net.weichware.jtable.ui;

import net.weichware.jtable.io.ExportFormat;
import net.weichware.jtable.io.ExportLineEnding;
import net.weichware.jtable.io.ExportRequest;
import net.weichware.jtable.io.ExportSource;
import net.weichware.jtable.model.ColumnMeta;
import org.junit.jupiter.api.Test;

import javax.swing.JComboBox;
import javax.swing.JTextField;
import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

class ExportOptionsTabsTest {

    private static final ExportSource EMPTY_SOURCE = new ExportSource() {
        @Override
        public List<ColumnMeta> columns() {
            return List.of();
        }

        @Override
        public String suggestedTableName() {
            return "DATA";
        }

        @Override
        public void stream(net.weichware.jtable.storage.Workspace workspace, BooleanSupplier cancelled,
                           RowConsumer consumer) {
        }
    };

    @Test
    void offersFormatTabsWithRelevantControlsAndPreservesEachTabsOptions() {
        ExportOptionsTabs tabs = new ExportOptionsTabs("Include header row", false, "Export");
        assertThat(tabs.getTabCount()).isEqualTo(ExportFormat.values().length);
        assertThat(tabs.selectedFormat()).isEqualTo(ExportFormat.CSV);

        Component csv = tabs.getComponentAt(ExportFormat.CSV.ordinal());
        assertThat(find(csv, JComboBox.class)).hasSize(4);
        selectByLabel(csv, "NUL (0x00)");
        selectByLabel(csv, "Single quote (')");
        selectByLabel(csv, "CRLF (Windows)");

        ExportRequest csvRequest = tabs.buildRequest(Path.of("out.csv"), EMPTY_SOURCE, null, null);
        assertThat(csvRequest.format()).isEqualTo(ExportFormat.CSV);
        assertThat(csvRequest.delimiter()).isEqualTo('\0');
        assertThat(csvRequest.quote()).isEqualTo('\'');
        assertThat(csvRequest.lineEnding()).isEqualTo(ExportLineEnding.CRLF);
        assertThat(csvRequest.includeHeader()).isTrue();
        assertThat(csvRequest.formattedValues()).isFalse();

        tabs.setSelectedIndex(ExportFormat.JSON.ordinal());
        assertThat(tabs.selectedFormat()).isEqualTo(ExportFormat.JSON);
        Component json = tabs.getComponentAt(ExportFormat.JSON.ordinal());
        assertThat(find(json, JComboBox.class)).isEmpty();
        ExportRequest jsonRequest = tabs.buildRequest(Path.of("out.json"), EMPTY_SOURCE, null, null);
        assertThat(jsonRequest.format()).isEqualTo(ExportFormat.JSON);
        assertThat(jsonRequest.formattedValues()).isFalse();

        tabs.setSelectedIndex(ExportFormat.XLSX.ordinal());
        Component xlsx = tabs.getComponentAt(ExportFormat.XLSX.ordinal());
        assertThat(find(xlsx, JComboBox.class)).isEmpty();
        ExportRequest xlsxRequest = tabs.buildRequest(Path.of("out.xlsx"), EMPTY_SOURCE, null, null);
        assertThat(xlsxRequest.format()).isEqualTo(ExportFormat.XLSX);
        assertThat(xlsxRequest.xlsxSheetName()).isEqualTo("Export");

        tabs.setSelectedIndex(ExportFormat.SQL.ordinal());
        Component sql = tabs.getComponentAt(ExportFormat.SQL.ordinal());
        assertThat(find(sql, JComboBox.class)).isEmpty();
        assertThat(find(sql, JTextField.class)).isEmpty();
        ExportRequest sqlRequest = tabs.buildRequest(Path.of("out.sql"), EMPTY_SOURCE, null, null);
        assertThat(sqlRequest.format()).isEqualTo(ExportFormat.SQL);
        assertThat(sqlRequest.formattedValues()).isFalse();

        // Returning to CSV preserves the options chosen on that tab.
        tabs.setSelectedIndex(ExportFormat.CSV.ordinal());
        ExportRequest again = tabs.buildRequest(Path.of("again.csv"), EMPTY_SOURCE, null, null);
        assertThat(again.delimiter()).isEqualTo('\0');
        assertThat(again.quote()).isEqualTo('\'');
        assertThat(again.lineEnding()).isEqualTo(ExportLineEnding.CRLF);
    }

    @Test
    void tsvDefaultsToTabAndSqlNeverRequestsFormattedValues() {
        ExportOptionsTabs tabs = new ExportOptionsTabs("Include visible pivot header row(s)", true, "Pivot");
        tabs.setSelectedIndex(ExportFormat.TSV.ordinal());
        ExportRequest tsv = tabs.buildRequest(Path.of("out.tsv"), EMPTY_SOURCE, null, null);
        assertThat(tsv.delimiter()).isEqualTo('\t');
        assertThat(tsv.includeHeader()).isTrue();
        assertThat(tsv.formattedValues()).isTrue();

        tabs.setSelectedIndex(ExportFormat.SQL.ordinal());
        ExportRequest sql = tabs.buildRequest(Path.of("out.sql"), EMPTY_SOURCE, null, null);
        assertThat(sql.formattedValues()).isFalse();

        tabs.setSelectedIndex(ExportFormat.XLSX.ordinal());
        ExportRequest xlsx = tabs.buildRequest(Path.of("out.xlsx"), EMPTY_SOURCE, null, null);
        assertThat(xlsx.xlsxSheetName()).isEqualTo("Pivot");
        assertThat(xlsx.formattedValues()).isTrue();
    }

    @Test
    void clipboardIsAvailableForTextFormatsOnly() {
        assertThat(ExportDialog.clipboardAvailable(ExportFormat.CSV)).isTrue();
        assertThat(ExportDialog.clipboardAvailable(ExportFormat.TSV)).isTrue();
        assertThat(ExportDialog.clipboardAvailable(ExportFormat.JSON)).isTrue();
        assertThat(ExportDialog.clipboardAvailable(ExportFormat.NDJSON)).isTrue();
        assertThat(ExportDialog.clipboardAvailable(ExportFormat.SQL)).isTrue();
        assertThat(ExportDialog.clipboardAvailable(ExportFormat.XLSX)).isFalse();
        assertThat(ExportDialog.clipboardAvailable(ExportFormat.FIXED_WIDTH)).isFalse();
    }

    @SuppressWarnings("unchecked")
    static void selectByLabel(Component root, String label) {
        for (JComboBox<?> combo : find(root, JComboBox.class)) {
            for (int i = 0; i < combo.getItemCount(); i++) {
                Object item = combo.getItemAt(i);
                if (label.equals(String.valueOf(item))) {
                    ((JComboBox<Object>) combo).setSelectedItem(item);
                    return;
                }
            }
        }
        throw new AssertionError("No combo box item labelled: " + label);
    }

    static <T extends Component> List<T> find(Component root, Class<T> type) {
        List<T> result = new ArrayList<>();
        collect(root, type, result);
        return result;
    }

    private static <T extends Component> void collect(Component component, Class<T> type, List<T> result) {
        if (type.isInstance(component)) {
            result.add(type.cast(component));
        }
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                collect(child, type, result);
            }
        }
    }
}
