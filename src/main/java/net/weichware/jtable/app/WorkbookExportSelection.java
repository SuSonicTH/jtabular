package net.weichware.jtable.app;

/** One selected workbook sheet: resolved sheet name and its candidate entry. */
public record WorkbookExportSelection(String sheetName, WorkbookExportEntry entry) {

    public WorkbookExportSelection {
        sheetName = sheetName == null ? "" : sheetName.trim();
    }
}
