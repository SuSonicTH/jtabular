package net.weichware.jtable.app;

import net.weichware.jtable.io.WorkbookSheet;
import net.weichware.jtable.model.TableRef;

/**
 * One candidate row in the workbook export dialog. Saved tables/views/pivots are resolved
 * on the export long-op thread unless an open tab captured its current state on the EDT
 * ({@link #capturedSheet()} non-null).
 */
public record WorkbookExportEntry(
        String id,
        Kind kind,
        String sourceLabel,
        String status,
        String suggestedSheetName,
        TableRef table,
        String viewName,
        String pivotName,
        WorkbookSheet capturedSheet) {

    public enum Kind {
        TABLE, VIEW, RESULT, PIVOT
    }

    public WorkbookExportEntry {
        id = id == null ? "" : id;
        sourceLabel = sourceLabel == null ? "" : sourceLabel;
        status = status == null ? "" : status;
        suggestedSheetName = suggestedSheetName == null ? "" : suggestedSheetName;
    }

    public boolean openTab() {
        return capturedSheet != null;
    }

    public WorkbookExportEntry withCaptured(WorkbookSheet sheet, String newStatus) {
        return new WorkbookExportEntry(id, kind, sourceLabel, newStatus, suggestedSheetName, table,
                viewName, pivotName, sheet);
    }

    public WorkbookExportEntry withSuggestedSheetName(String name) {
        WorkbookSheet captured = capturedSheet == null ? null : capturedSheet.withName(name);
        return new WorkbookExportEntry(id, kind, sourceLabel, status, name, table, viewName,
                pivotName, captured);
    }
}
