package net.weichware.jtable.app;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.grid.TableTab;
import net.weichware.jtable.io.WorkbookSheet;
import net.weichware.jtable.io.WorkbookSheetNames;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.pivot.PivotDefinition;
import net.weichware.jtable.pivot.PivotExportService;
import net.weichware.jtable.pivot.PivotService;
import net.weichware.jtable.pivot.PivotTab;
import net.weichware.jtable.storage.Workspace;
import net.weichware.jtable.views.ViewDefinition;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Builds the workbook export candidate list from project tables/views/saved pivots plus
 * open tab state captured on the EDT. Merges open table/view/pivot tabs with their saved
 * entries so a source appears only once.
 */
public final class WorkbookExportCatalog {

    private WorkbookExportCatalog() {
    }

    /** Captures open tab candidates on the EDT without doing database work. */
    public static List<WorkbookExportEntry> captureOpenTabs(MainWindow window) {
        if (window == null) {
            return List.of();
        }
        List<WorkbookExportEntry> entries = new ArrayList<>();
        int resultIndex = 0;
        int pivotIndex = 0;
        for (TableTab tab : window.openTableTabsForExport()) {
            if (!tab.canExport()) {
                continue;
            }
            boolean isView = tab.currentView() != null;
            String viewName = isView ? tab.currentView().name() : null;
            TableRef table = tab.ref();
            String suggested = isView ? viewName : table.displayName();
            String label = isView ? table.displayName() + " / " + viewName : table.displayName();
            String id = isView ? viewKey(table, viewName) : tableKey(table);
            WorkbookSheet captured = new WorkbookSheet(suggested, tab.exportSource(true),
                    tab.displayLayout(), tab.formats());
            entries.add(new WorkbookExportEntry(id, isView ? WorkbookExportEntry.Kind.VIEW
                    : WorkbookExportEntry.Kind.TABLE, label, openStatus(tab), suggested, table,
                    viewName, null, captured));
        }
        for (TableTab tab : window.openResultTabsForExport()) {
            if (!tab.canExport()) {
                continue;
            }
            resultIndex++;
            String title = tab.ref().name();
            String suggested = title;
            String label = "Result: " + title;
            WorkbookSheet captured = new WorkbookSheet(suggested, tab.exportSource(true),
                    tab.displayLayout(), tab.formats());
            entries.add(new WorkbookExportEntry("result:" + resultIndex, WorkbookExportEntry.Kind.RESULT,
                    label, openStatus(tab), suggested, tab.ref(), null, null, captured));
        }
        for (PivotTab tab : window.openPivotTabsForExport()) {
            if (tab.result() == null || tab.result().isEmpty()) {
                continue;
            }
            pivotIndex++;
            PivotExportService.PivotExport export = PivotExportService.forTab(tab);
            String pivotName = tab.pivotName();
            TableRef table = tab.tableRef();
            String suggested = pivotName == null || pivotName.isBlank()
                    ? table.displayName() + " Pivot" : pivotName;
            String label = pivotName == null || pivotName.isBlank()
                    ? "Pivot: new pivot on " + table.displayName()
                    : "Pivot: " + pivotName + " on " + table.displayName();
            String id = pivotName == null || pivotName.isBlank()
                    ? "pivot-open:" + pivotIndex : pivotKey(table, pivotName);
            WorkbookSheet captured = new WorkbookSheet(suggested, export.source(), export.layout(),
                    export.formats());
            entries.add(new WorkbookExportEntry(id, WorkbookExportEntry.Kind.PIVOT, label,
                    "Open tab", suggested, table, null, pivotName, captured));
        }
        return List.copyOf(entries);
    }

    /**
     * Loads saved tables, views and pivots on a background/long-op thread and merges the
     * captured open-tab entries so each base table, saved view and saved pivot has one row;
     * open result/unsaved pivot entries are appended.
     */
    public static List<WorkbookExportEntry> build(Workspace workspace, List<WorkbookExportEntry> openEntries) {
        List<WorkbookExportEntry> captured = openEntries == null ? List.of() : openEntries;
        Map<String, WorkbookExportEntry> openById = new LinkedHashMap<>();
        for (WorkbookExportEntry entry : captured) {
            openById.put(entry.id(), entry);
        }
        Set<String> consumed = new HashSet<>();
        List<WorkbookExportEntry> report = new ArrayList<>();
        List<TableRef> tables = workspace.listTables();
        Map<TableRef, List<ViewDefinition>> viewsByTable = workspace.viewsByTable();
        Map<TableRef, List<PivotDefinition>> pivotsByTable;
        try {
            pivotsByTable = PivotService.listByTable(workspace);
        } catch (RuntimeException e) {
            pivotsByTable = Map.of();
        }
        for (TableRef table : tables) {
            addMerged(report, openById, consumed, tableKey(table), WorkbookExportEntry.Kind.TABLE,
                    table.displayName(), "Table", table.displayName(), table, null, null);
            for (ViewDefinition view : viewsByTable.getOrDefault(table, List.of())) {
                String id = viewKey(table, view.name());
                addMerged(report, openById, consumed, id, WorkbookExportEntry.Kind.VIEW,
                        table.displayName() + " / " + view.name(), "Saved view", view.name(),
                        table, view.name(), null);
            }
            for (PivotDefinition pivot : pivotsByTable.getOrDefault(table, List.of())) {
                String id = pivotKey(table, pivot.name());
                addMerged(report, openById, consumed, id, WorkbookExportEntry.Kind.PIVOT,
                        "Pivot: " + pivot.name() + " on " + table.displayName(), "Saved pivot",
                        pivot.name(), table, null, pivot.name());
            }
        }
        // Open entries whose saved source no longer exists (or is an open result/unsaved pivot).
        for (WorkbookExportEntry entry : captured) {
            if (!consumed.contains(entry.id())) {
                report.add(entry);
            }
        }
        List<String> rawNames = new ArrayList<>(report.size());
        for (WorkbookExportEntry entry : report) {
            rawNames.add(entry.suggestedSheetName());
        }
        List<String> uniqueNames = WorkbookSheetNames.sanitizeAndDeduplicate(rawNames);
        List<WorkbookExportEntry> result = new ArrayList<>(report.size());
        for (int i = 0; i < report.size(); i++) {
            result.add(report.get(i).withSuggestedSheetName(uniqueNames.get(i)));
        }
        return List.copyOf(result);
    }

    private static void addMerged(List<WorkbookExportEntry> report,
                                  Map<String, WorkbookExportEntry> openById, Set<String> consumed,
                                  String id, WorkbookExportEntry.Kind kind, String label,
                                  String defaultStatus, String suggested, TableRef table,
                                  String viewName, String pivotName) {
        WorkbookExportEntry open = openById.get(id);
        if (open != null) {
            consumed.add(id);
            report.add(new WorkbookExportEntry(id, kind, label, open.status(), suggested, table,
                    viewName, pivotName, open.capturedSheet()));
            return;
        }
        report.add(new WorkbookExportEntry(id, kind, label, defaultStatus, suggested, table,
                viewName, pivotName, null));
    }

    /** Validates the dialog selection: non-empty, unique names case-insensitively, no blanks. */
    public static String validateSelection(boolean[] selected, List<String> sheetNames) {
        if (selected == null || selected.length == 0) {
            return "Select at least one sheet to export";
        }
        int count = 0;
        Set<String> used = new HashSet<>();
        for (int i = 0; i < selected.length; i++) {
            if (!selected[i]) {
                continue;
            }
            count++;
            String name = sheetNames != null && i < sheetNames.size() && sheetNames.get(i) != null
                    ? sheetNames.get(i).trim() : "";
            if (name.isEmpty()) {
                return "Sheet name is required for every selected sheet";
            }
            String key = name.toLowerCase(Locale.ROOT);
            if (!used.add(key)) {
                return "Sheet names must be unique (case-insensitive): \"" + name + "\"";
            }
        }
        if (count == 0) {
            return "Select at least one sheet to export";
        }
        return null;
    }

    private static String openStatus(TableTab tab) {
        boolean filtered = !tab.filters().isEmpty();
        boolean sorted = !tab.sortState().isEmpty();
        if (filtered && sorted) {
            return "Open tab — filtered/sorted";
        }
        if (filtered) {
            return "Open tab — filtered";
        }
        if (sorted) {
            return "Open tab — sorted";
        }
        return "Open tab";
    }

    static String tableKey(TableRef table) {
        return "table:" + keyPart(table.schema()) + "." + keyPart(table.name());
    }

    static String viewKey(TableRef table, String viewName) {
        return "view:" + keyPart(table.schema()) + "." + keyPart(table.name()) + "/"
                + keyPart(viewName);
    }

    static String pivotKey(TableRef table, String pivotName) {
        return "pivot:" + keyPart(table.schema()) + "." + keyPart(table.name()) + "/"
                + keyPart(pivotName);
    }

    private static String keyPart(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    /** Exposed for display-format-independent callers that need a default sheet name. */
    static String safeSheetName(String raw) {
        return WorkbookSheetNames.sanitize(raw);
    }

    /** DisplayFormats import kept here for callers passing tab captures. */
    static DisplayFormats formatsOrDefaults(DisplayFormats formats) {
        return formats == null ? DisplayFormats.defaults() : formats;
    }
}
