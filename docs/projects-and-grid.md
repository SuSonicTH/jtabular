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

- Open a table by double-clicking it in the Explorer, or select it and press **Enter**. Press **Shift+F10** for the Explorer context menu. The Explorer is a resizable split pane; drag its divider or use **View → Left Panel** (Alt+E).
- Use the toolbar above the grid for **Add Row**, **Delete Rows**, **Clear Filters**, and
  **Clear Sort**.
- Click a row to select it; the full row is highlighted. Use **Ctrl/Cmd-click** to toggle rows
  and **Shift-click** to extend the selection to a range of rows.
- Press **Insert** to add a row and **Delete** to delete selected rows.
- Edit a cell by double-clicking it, or press **Enter** or **F2** on the active cell.
- While editing, **Tab** moves to the next column, **Shift+Tab** to the previous column, and
  **Enter** commits and moves to the next row. **Esc** cancels the edit.
- Press **Ctrl/Cmd+0** (or use the context menu) to set the active cell to NULL.
- Use **Ctrl/Cmd+C** to copy selected rows as TSV text.
- Hide the Explorer panel with its **×** button or toggle **View → Left Panel** (Alt+E); focus moves back to the grid when hidden.

## Sort and filter

- Click a column header to cycle ascending, descending, and unsorted.
- Shift-click additional headers to add or change multi-column sort priority.
- Click the filter icon on the right side of a header to open the filter popup.
- In the filter popup, search and select values, include or exclude NULL, then apply.
- Search text without wildcards is a case-insensitive contains search. Use `*` for any sequence and `?`
  for one character to match the whole value (for example `A*` or `*son`). A leading `!` excludes
  values matching the pattern; `\*`, `\?`, `\!`, and `\\` match those characters literally. Other
  backslashes are ordinary text, so contains searches for paths still work.
- Numeric, date, and time columns also accept `>`, `>=`, `<`, `<=`, and `!=` followed by a value in
  the column's normal input format, for example `>= 100` or `!= 2024-01-01`. On other columns `!=`
  remains ordinary contains-search text.
- If no value boxes are checked, applying uses the entered pattern or comparison for the whole column,
  even when more than 1,000 matching values exist and the preview list is truncated. If values are
  checked, they are applied and the expression only narrows the list. Use **Clear Filter (All)** to
  remove both the selection and the expression.
- NULL is independent of patterns and comparisons: `!=` and inverted patterns do not include NULL
  unless `(NULL)` is checked.
- Use **Clear Filters** and **Clear Sort** on the toolbar to remove all active filters or sorts.

## Adjust column display

1. Select a column in the grid.
2. Click **Display settings…** in the grid toolbar (or choose **Table → Column Display Settings…**).
3. Edit the label, visibility, order, width, alignment, or format override.
4. Click **Save**.

You can also drag column borders to resize and drag headers to reorder. Changes are persisted to
the project metadata after a short delay and mark the project as modified.

Click **Fit Columns** above the grid to size columns from the current content. The fit measures
formatted headers and samples the first, middle, and last 1,000 rows of the filtered and sorted
grid so very large tables stay responsive.

## Change themes and defaults

- Choose **View → Dark Theme** to switch between light and dark themes.
- Choose **View → Zoom** to select an exact UI scale, or hold Ctrl and scroll the mouse wheel up/down
  (or press Ctrl and numpad +/−). Zoom steps through 50, 67, 75, 80, 90, 100, 110, 125, 150, 175
  and 200%. The selected zoom is remembered across sessions and applies to the whole application,
  including dialogs; it is a UI preference and does not modify the project.
- Choose **File → Settings…** (Ctrl/Cmd+,) to change **Global defaults (new files)** or **This
  file**, including formats, null display, default width/alignment, and default style rules.
  Connections and Drivers are immediate-effect managers under **Tools** (and the Manage… links in
  Settings); their edits apply immediately. The theme control applies and persists immediately
  and Cancel does not revert it.
- Use **Copy global defaults into this file** in Settings to stage the Global defaults tab values
  in **This file** with a pending indicator; they are applied only when you click **Save** and
  discarded on **Cancel**.
- Global preferences are stored as JSON in the configuration directory. Project display overrides
  and style rules are versioned JSON settings inside the project file, so they are committed only
  by the normal atomic Save/Save As flow.

See [pivot tables](pivot-tables.md) for summarizing table data into saved pivots.
