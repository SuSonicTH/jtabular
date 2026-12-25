package net.weichware.jtable.pivot;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.config.ColumnDisplay;
import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.io.ExportFormat;
import net.weichware.jtable.io.ExportRequest;
import net.weichware.jtable.io.ExportSource;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.Workspace;

import net.weichware.jtable.ui.ExportOptionsTabs;
import net.weichware.jtable.ui.UiSizing;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.GridBagConstraints;
import java.awt.FlowLayout;
import java.awt.GridBagLayout;
import java.awt.Window;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Export the currently visible pivot layout (collapsed groups and totals included). */
public final class PivotExportDialog {

    private PivotExportDialog() {
    }

    public static void show(Component parent, AppContext context, PivotTab tab) {
        if (tab == null || tab.result() == null || tab.result().isEmpty()) {
            JOptionPane.showMessageDialog(parent, "There is no pivot result to export.", "Export",
                    JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = new JDialog(owner, "Export Pivot", JDialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);

        JTextField fileField = new JTextField(32);
        JButton browseButton = new JButton("Browse…");
        ExportOptionsTabs formatTabs = new ExportOptionsTabs(
                "Include visible pivot header row(s)", true, "Pivot");
        JLabel hintLabel = new JLabel("Exports visible rows and columns, including subtotals/grand totals and "
                + "expanded/collapsed state.");

        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(UiSizing.emptyBorder(10, 10, 6, 10));
        GridBagConstraints gc = new GridBagConstraints();
        UiSizing.setInsets(gc, 3, 4, 3, 4);
        gc.anchor = GridBagConstraints.WEST;
        gc.fill = GridBagConstraints.HORIZONTAL;
        JPanel filePanel = new JPanel(new BorderLayout(4, 0));
        filePanel.add(fileField, BorderLayout.CENTER);
        filePanel.add(browseButton, BorderLayout.EAST);
        gc.gridx = 0;
        gc.gridy = 0;
        gc.gridwidth = 1;
        gc.weightx = 0;
        panel.add(new JLabel("Output file:"), gc);
        gc.gridx = 1;
        gc.weightx = 1;
        panel.add(filePanel, gc);
        gc.gridx = 0;
        gc.gridy = 1;
        gc.gridwidth = 2;
        gc.weightx = 1;
        gc.weighty = 1;
        gc.fill = GridBagConstraints.BOTH;
        panel.add(formatTabs, gc);
        gc.gridy = 2;
        gc.weighty = 0;
        gc.fill = GridBagConstraints.HORIZONTAL;
        panel.add(hintLabel, gc);

        browseButton.addActionListener(e -> {
            ExportFormat format = formatTabs.selectedFormat();
            JFileChooser chooser = new JFileChooser();
            chooser.setDialogTitle("Export Pivot to File");
            chooser.setFileFilter(new FileNameExtensionFilter(format.displayName() + " (*"
                    + format.extension() + ")", format.extension().substring(1)));
            if (!fileField.getText().isBlank()) {
                File current = new File(fileField.getText().trim());
                if (current.getParentFile() != null) {
                    chooser.setCurrentDirectory(current.getParentFile());
                }
                chooser.setSelectedFile(current);
            }
            if (chooser.showSaveDialog(dialog) == JFileChooser.APPROVE_OPTION) {
                fileField.setText(chooser.getSelectedFile().getPath());
            }
        });

        JButton exportButton = new JButton("Export");
        JButton cancelButton = new JButton("Cancel");
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 4));
        buttons.add(exportButton);
        buttons.add(cancelButton);
        cancelButton.addActionListener(e -> dialog.dispose());
        exportButton.addActionListener(e -> {
            ExportFormat format = formatTabs.selectedFormat();
            String pathText = fileField.getText() == null ? "" : fileField.getText().trim();
            if (pathText.isEmpty()) {
                JOptionPane.showMessageDialog(dialog, "Choose an output file.", "Export",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }
            Path file = Path.of(pathText);
            if (!file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(format.extension())) {
                file = Path.of(file + format.extension());
            }
            if (Files.exists(file)) {
                int confirm = JOptionPane.showConfirmDialog(dialog,
                        "Replace existing file?\n" + file, "Confirm export overwrite",
                        JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
                if (confirm != JOptionPane.YES_OPTION) {
                    return;
                }
            }
            PivotExport export = buildExport(tab);
            ExportRequest request = formatTabs.buildRequest(file, export.source(), export.layout(),
                    tab.formats());
            dialog.dispose();
            if (context == null) {
                return;
            }
            final Path exportedFile = file;
            context.exportAsync(request, () -> false, null,
                    () -> JOptionPane.showMessageDialog(parent, "Exported pivot to " + exportedFile, "Export",
                            JOptionPane.INFORMATION_MESSAGE),
                    error -> JOptionPane.showMessageDialog(parent, error, "Export failed",
                            JOptionPane.ERROR_MESSAGE));
        });

        JPanel content = new JPanel(new BorderLayout());
        content.add(panel, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        UiSizing.setWindowSize(dialog, 620, 380);
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
    }

    record PivotExport(ExportSource source, ColumnDisplayLayout layout) {
    }

    static PivotExport buildExport(PivotTab tab) {
        PivotResult result = tab.result();
        List<PivotTab.DisplayColumn> visible = tab.visibleColumns();
        Map<String, Integer> usedHeaders = new LinkedHashMap<>();
        List<ColumnMeta> columns = new ArrayList<>();
        List<ColumnDisplay> displays = new ArrayList<>();
        List<PivotTab.DisplayColumn> exportOrder = new ArrayList<>();
        int singleMeasure = result.spec().values().size();
        for (int i = 0; i < visible.size(); i++) {
            PivotTab.DisplayColumn dc = visible.get(i);
            String header;
            if (dc.column().kind() == PivotResult.ColumnKind.ROW_LABEL) {
                header = dc.label();
            } else {
                StringBuilder sb = new StringBuilder();
                for (String part : dc.headerLabels()) {
                    if (part != null && !part.isBlank()) {
                        if (sb.length() > 0) {
                            sb.append(" / ");
                        }
                        sb.append(part.trim());
                    }
                }
                if (singleMeasure == 1 && result.spec().columns().size() > 0
                        && dc.column().value() != null && !dc.labelOverridden()) {
                    if (sb.length() > 0) {
                        sb.append(" / ");
                    }
                    sb.append(dc.column().value().effectiveCaption());
                }
                header = sb.toString();
            }
            if (header == null || header.isBlank()) {
                header = "Column " + (i + 1);
            }
            int suffix = usedHeaders.getOrDefault(header, 0);
            usedHeaders.put(header, suffix + 1);
            String unique = suffix == 0 ? header : header + " (" + (suffix + 1) + ")";
            boolean measure = dc.column().kind() == PivotResult.ColumnKind.MEASURE;
            ColumnMeta valueMeta = dc.column().meta();
            ColumnMeta meta = measure
                    ? new ColumnMeta(unique, valueMeta.jdbcType(), valueMeta.typeName(), valueMeta.size(),
                            valueMeta.decimalDigits(), true, i + 1, null, false, 0, false, false,
                            valueMeta.category())
                    : new ColumnMeta(unique, Types.VARCHAR, "VARCHAR", 0, 0, true, i + 1, null,
                            false, 0, false, false, DataCategory.TEXT);
            columns.add(meta);
            displays.add(new ColumnDisplay(unique, unique, true, i, dc.width(), dc.alignment(),
                    measure ? dc.numberFormat() : ""));
            exportOrder.add(dc);
        }
        TableMeta meta = new TableMeta(new TableRef("RESULT", "PIVOT"), columns);
        ColumnDisplayLayout layout = new ColumnDisplayLayout(meta, displays);
        PivotResult pinnedResult = result;
        ExportSource source = new ExportSource() {
            @Override
            public List<ColumnMeta> columns() {
                return columns;
            }

            @Override
            public String suggestedTableName() {
                return tab.pivotName() == null || tab.pivotName().isBlank() ? "pivot" : tab.pivotName();
            }

            @Override
            public void stream(Workspace workspace, BooleanSupplier cancelled, RowConsumer consumer)
                    throws Exception {
                for (int r = 0; r < pinnedResult.rows().size(); r++) {
                    if (cancelled != null && cancelled.getAsBoolean()) {
                        throw new net.weichware.jtable.io.ExportCancelledException();
                    }
                    Object[] values = new Object[exportOrder.size()];
                    for (int c = 0; c < exportOrder.size(); c++) {
                        values[c] = pinnedResult.cell(r, exportOrder.get(c).originalIndex());
                    }
                    consumer.accept(values);
                }
            }
        };
        return new PivotExport(source, layout);
    }
}
