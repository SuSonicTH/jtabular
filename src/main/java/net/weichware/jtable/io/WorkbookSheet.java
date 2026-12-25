package net.weichware.jtable.io;

import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.DisplayFormats;

/**
 * One resolved sheet of a multi-sheet workbook export: editable sheet name, row source and
 * the display layout/formats used for ordered columns and formatted values.
 */
public record WorkbookSheet(
        String name,
        ExportSource source,
        ColumnDisplayLayout layout,
        DisplayFormats formats) {

    public WorkbookSheet withName(String newName) {
        return new WorkbookSheet(newName, source, layout, formats);
    }
}
