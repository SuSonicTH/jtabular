package net.weichware.jtable.app;

import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.grid.FilterSet;
import net.weichware.jtable.io.ExportCancelledException;
import net.weichware.jtable.io.ExportException;
import net.weichware.jtable.io.ExportSource;
import net.weichware.jtable.io.WorkbookSheet;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.pivot.PivotDefinition;
import net.weichware.jtable.pivot.PivotExportService;
import net.weichware.jtable.pivot.PivotService;
import net.weichware.jtable.query.ResultMaterializer;
import net.weichware.jtable.storage.Workspace;
import net.weichware.jtable.views.ViewDefinition;
import net.weichware.jtable.views.ViewMaterializer;
import net.weichware.jtable.views.ViewSource;

import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Resolves a workbook export candidate into a concrete {@link WorkbookSheet} on the export
 * long-op thread. Open-tab entries return their EDT-captured source/layout/formats; unopened
 * tables/views/saved pivots perform database work here. Unopened saved views materialize a
 * temporary source that is closed when the sheet source is closed.
 */
public final class WorkbookExportResolver {

    private WorkbookExportResolver() {
    }

    public static WorkbookSheet resolve(Workspace workspace, WorkbookExportEntry entry, String sheetName,
                                        BooleanSupplier cancelled) {
        if (entry == null) {
            throw new ExportException("No workbook export entry");
        }
        String name = sheetName == null ? "" : sheetName.trim();
        if (name.isEmpty()) {
            throw new ExportException("Sheet name is required for " + entry.sourceLabel());
        }
        checkCancelled(cancelled);
        if (entry.capturedSheet() != null) {
            return entry.capturedSheet().withName(name);
        }
        checkCancelled(cancelled);
        WorkbookSheet sheet = switch (entry.kind()) {
            case TABLE -> resolveTable(workspace, entry, name, cancelled);
            case VIEW -> resolveView(workspace, entry, name, cancelled);
            case PIVOT -> resolveSavedPivot(workspace, entry, name, cancelled);
            case RESULT -> throw new ExportException("Result tab \"" + entry.sourceLabel()
                    + "\" is no longer open and cannot be exported");
        };
        try {
            checkCancelled(cancelled);
        } catch (RuntimeException e) {
            if (sheet != null && sheet.source() != null) {
                try {
                    sheet.source().close();
                } catch (RuntimeException closeError) {
                    e.addSuppressed(closeError);
                }
            }
            throw e;
        }
        return sheet;
    }

    private static WorkbookSheet resolveTable(Workspace workspace, WorkbookExportEntry entry, String name,
                                              BooleanSupplier cancelled) {
        TableRef table = entry.table();
        if (table == null) {
            throw new ExportException("Table reference is missing for " + entry.sourceLabel());
        }
        checkCancelled(cancelled);
        TableMeta meta = workspace.loadTable(table);
        checkCancelled(cancelled);
        // Re-read display formats and layout on the long-op thread; full default table data.
        DisplayFormats formats = workspace.displayFormats();
        ColumnDisplayLayout layout = workspace.loadColumnLayout(table, meta);
        ExportSource source = ExportSource.baseTable(workspace, meta, FilterSet.empty(), List.of());
        return new WorkbookSheet(name, source, layout, formats);
    }

    private static WorkbookSheet resolveView(Workspace workspace, WorkbookExportEntry entry, String name,
                                             BooleanSupplier cancelled) {
        TableRef table = entry.table();
        String viewName = entry.viewName();
        if (table == null || viewName == null || viewName.isBlank()) {
            throw new ExportException("Saved view reference is missing for " + entry.sourceLabel());
        }
        checkCancelled(cancelled);
        ViewDefinition definition = workspace.findView(table, viewName);
        if (definition == null) {
            throw new ExportException("Saved view \"" + viewName + "\" no longer exists for "
                    + table.displayName());
        }
        checkCancelled(cancelled);
        ViewSource viewSource;
        try {
            viewSource = ViewMaterializer.materialize(workspace, table, definition, cancelled, null);
        } catch (ResultMaterializer.CancelledException e) {
            throw new ExportCancelledException();
        } catch (RuntimeException e) {
            if (cancelled != null && cancelled.getAsBoolean()) {
                throw new ExportCancelledException();
            }
            throw e;
        }
        try {
            checkCancelled(cancelled);
            CheckedLayout layout = loadViewLayout(workspace, table, viewName, viewSource);
            ExportSource source = new ClosingExportSource(
                    ExportSource.materialized(viewSource.materialized(), FilterSet.empty(), List.of()),
                    viewSource);
            return new WorkbookSheet(name, source, layout.layout(), layout.formats());
        } catch (RuntimeException e) {
            viewSource.close();
            throw e;
        }
    }

    private record CheckedLayout(ColumnDisplayLayout layout, DisplayFormats formats) {
    }

    private static CheckedLayout loadViewLayout(Workspace workspace, TableRef table, String viewName,
                                                ViewSource viewSource) {
        DisplayFormats formats = workspace.displayFormats();
        ColumnDisplayLayout layout = workspace.loadViewColumnLayout(table, viewName, viewSource.meta());
        return new CheckedLayout(layout, formats);
    }

    private static WorkbookSheet resolveSavedPivot(Workspace workspace, WorkbookExportEntry entry,
                                                   String name, BooleanSupplier cancelled) {
        TableRef table = entry.table();
        String pivotName = entry.pivotName();
        if (table == null || pivotName == null || pivotName.isBlank()) {
            throw new ExportException("Saved pivot reference is missing for " + entry.sourceLabel());
        }
        checkCancelled(cancelled);
        PivotDefinition definition = PivotService.find(workspace, table, pivotName);
        if (definition == null) {
            throw new ExportException("Saved pivot \"" + pivotName + "\" no longer exists for "
                    + table.displayName());
        }
        checkCancelled(cancelled);
        PivotExportService.PivotExport export = PivotExportService.forSaved(workspace, definition,
                cancelled);
        return new WorkbookSheet(name, export.source(), export.layout(), export.formats());
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if ((cancelled != null && cancelled.getAsBoolean()) || Thread.currentThread().isInterrupted()) {
            throw new ExportCancelledException();
        }
    }

    private static final class ClosingExportSource implements ExportSource {
        private final ExportSource delegate;
        private final AutoCloseable resource;

        ClosingExportSource(ExportSource delegate, AutoCloseable resource) {
            this.delegate = delegate;
            this.resource = resource;
        }

        @Override
        public List<net.weichware.jtable.model.ColumnMeta> columns() {
            return delegate.columns();
        }

        @Override
        public String suggestedTableName() {
            return delegate.suggestedTableName();
        }

        @Override
        public void stream(Workspace workspace, BooleanSupplier cancelled, RowConsumer consumer)
                throws Exception {
            delegate.stream(workspace, cancelled, consumer);
        }

        @Override
        public void close() {
            try {
                resource.close();
            } catch (Exception ignored) {
                // Best effort release of temporary materialized result sessions.
            } finally {
                delegate.close();
            }
        }
    }
}
