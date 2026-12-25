package net.weichware.jtable.pivot;

import net.weichware.jtable.config.ColumnDisplay;
import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.grid.QueryCancel;
import net.weichware.jtable.io.ExportCancelledException;
import net.weichware.jtable.io.ExportException;
import net.weichware.jtable.io.ExportSource;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.Workspace;

import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * Shared pivot export descriptor builder for open pivot tabs and headless resolution of
 * saved pivots (e.g. multi-sheet workbook export).
 */
public final class PivotExportService {

    public record PivotExport(ExportSource source, ColumnDisplayLayout layout, DisplayFormats formats) {
    }

    private PivotExportService() {
    }

    /** Builds a descriptor from the current visible state of an open pivot tab. */
    public static PivotExport forTab(PivotTab tab) {
        if (tab == null || tab.result() == null || tab.result().isEmpty()) {
            throw new ExportException("There is no pivot result to export.");
        }
        return build(tab.result(), tab.visibleColumns(), tab.pivotName(), tab.formats());
    }

    /**
     * Resolves a saved pivot without opening a tab: executes its query, applies default
     * saved display layout and workspace display formats, and builds the visible export
     * columns (fully expanded).
     */
    public static PivotExport forSaved(Workspace workspace, PivotDefinition definition,
                                       BooleanSupplier cancelled) {
        checkCancelled(cancelled);
        if (definition == null) {
            throw new ExportException("Saved pivot definition is required");
        }
        DisplayFormats formats;
        try {
            formats = workspace.displayFormats();
        } catch (RuntimeException e) {
            formats = DisplayFormats.defaults();
        }
        ResolvedSource source;
        try {
            source = ResolvedSource.resolve(workspace, definition.table(), definition.sourceView());
        } catch (RuntimeException e) {
            throw new ExportException("Could not resolve pivot \"" + definition.name() + "\" source: "
                    + messageOf(e), e);
        }
        String validation = PivotValidator.validateSpec(definition.spec(), source.meta(), formats);
        if (validation != null) {
            throw new ExportException("Pivot \"" + definition.name() + "\" cannot be exported: " + validation);
        }
        checkCancelled(cancelled);
        PivotDataset dataset;
        try {
            dataset = PivotLoader.load(workspace, source, definition.spec(), formats,
                    new QueryCancel(cancelled));
        } catch (java.util.concurrent.CancellationException e) {
            throw new ExportCancelledException();
        } catch (RuntimeException e) {
            if (cancelled != null && cancelled.getAsBoolean()) {
                throw new ExportCancelledException();
            }
            throw new ExportException("Could not load pivot \"" + definition.name() + "\": "
                    + messageOf(e), e);
        }
        checkCancelled(cancelled);
        PivotResult result;
        try {
            result = PivotEngine.build(dataset, source, definition.spec(), formats, new PivotViewState());
        } catch (RuntimeException e) {
            throw new ExportException("Could not build pivot \"" + definition.name() + "\": "
                    + messageOf(e), e);
        }
        if (result == null || result.isEmpty()) {
            throw new ExportException("Pivot \"" + definition.name() + "\" has no rows to export");
        }
        List<ColumnMeta> displayColumns = new ArrayList<>();
        for (PivotResult.Column column : result.columns()) {
            displayColumns.add(column.meta());
        }
        TableMeta displayMeta = new TableMeta(new TableRef("RESULT", "PIVOT"), displayColumns);
        ColumnDisplayLayout savedLayout = workspace.loadPivotColumnLayout(definition.table(),
                definition.name(), displayMeta);
        List<PivotTab.DisplayColumn> visible = PivotDisplay.columns(result, savedLayout, formats);
        return build(result, visible, definition.name(), formats);
    }

    static PivotExport build(PivotResult result, List<PivotTab.DisplayColumn> visible, String pivotName,
                             DisplayFormats formats) {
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
                return pivotName == null || pivotName.isBlank() ? "pivot" : pivotName;
            }

            @Override
            public void stream(Workspace workspace, BooleanSupplier cancelled, RowConsumer consumer)
                    throws Exception {
                for (int r = 0; r < pinnedResult.rows().size(); r++) {
                    if ((cancelled != null && cancelled.getAsBoolean())
                            || Thread.currentThread().isInterrupted()) {
                        throw new ExportCancelledException();
                    }
                    Object[] values = new Object[exportOrder.size()];
                    for (int c = 0; c < exportOrder.size(); c++) {
                        values[c] = pinnedResult.cell(r, exportOrder.get(c).originalIndex());
                    }
                    consumer.accept(values);
                }
            }
        };
        return new PivotExport(source, layout, formats);
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if ((cancelled != null && cancelled.getAsBoolean()) || Thread.currentThread().isInterrupted()) {
            throw new ExportCancelledException();
        }
    }

    private static String messageOf(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && (current.getMessage() == null || current.getMessage().isBlank())) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }
}
