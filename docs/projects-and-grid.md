# Projects and the grid

This guide covers creating a project, working with tables in the grid, and saving your changes.

## Create or open a project

1. Start jtabular.
2. Choose **File → New Project** to start with an empty in-memory project, or **File → Open…**
   to open an existing `<name>.jtab.mv.db` file.
3. Use **File → Open Recent** to reopen a recently used project.

Projects use a working-copy model: edits are applied to a private workspace copy. Nothing changes
in the original `.jtab` file until you save.

## Create a table

1. Choose **Table → New Table…** (or right-click in the Explorer and choose **New Table…**).
2. Enter the table name and add columns.
3. For each column choose a type, and optionally set nullable, primary key, or identity.
4. Confirm to create the table in the working copy.

You can also create tables by importing a file; see [Importing and exporting data](import-and-export.md).

## Save your work

- **File → Save** (Ctrl/Cmd+S) atomically replaces the project file.
- **File → Save As…** (Ctrl/Cmd+Shift+S) writes to a new project file.
- **File → Close Project** discards unsaved changes after prompting.
- The window title shows `*` while the project has unsaved changes.

## Browse and edit rows

- Open a table by double-clicking it in the Explorer.
- Use the toolbar above the grid for **Add Row**, **Delete Rows**, **Clear Filters**, and
  **Clear Sort**.
- Press **Insert** to add a row and **Delete** to delete selected rows.
- Edit a cell by double-clicking it or pressing **Enter** or **F2**.
- Press **Enter** to commit an edit and **Esc** to cancel it.
- Press **Ctrl/Cmd+0** (or use the context menu) to set the selected cell to NULL.
- Use **Ctrl/Cmd+C** to copy selected cells as TSV text.

## Sort and filter

- Click a column header to cycle ascending, descending, and unsorted.
- Shift-click additional headers to add or change multi-column sort priority.
- Click the filter icon on the right side of a header to open the filter popup.
- In the filter popup, search and select values, include or exclude NULL, then apply.
- Use **Clear Filters** and **Clear Sort** on the toolbar to remove all active filters or sorts.

## Adjust column display

1. Select a column in the grid.
2. Click **Display settings…** in the grid toolbar (or choose **Table → Column Display Settings…**).
3. Edit the label, visibility, order, width, alignment, or format override.
4. Click **Save**.

You can also drag column borders to resize and drag headers to reorder. Changes are persisted to
the project metadata after a short delay and mark the project as modified.

## Change themes and defaults

- Choose **View → Dark Theme** to switch between light and dark themes.
- Choose **File → Settings…** (Ctrl/Cmd+,) to change global defaults for new files or defaults for
  the current file, including formats, null display, default width/alignment, and default style
  rules.
- Use **Copy global defaults into this file** in Settings to apply the Global defaults tab values
  to the current project.

See [pivot tables](pivot-tables.md) for summarizing table data into saved pivots.
