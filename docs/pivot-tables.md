# Pivot tables

Pivot tables summarize a base table or a saved view into a read-only, Excel-like crosstab.
Saved pivots are stored in the project working copy per table; edits mark the project dirty
and are committed to the original file only on **Save**.

## Create or open a pivot

1. Open a base table or a saved view tab.
2. Click **Pivot…** in the grid toolbar (or use **Pivot → New Pivot…** / **New Pivot…** in the
   toolbar popup).
3. The pivot tab opens with a searchable **Source fields** list on the left and a live pivot
   grid on the right.
4. Add fields to **Filters**, **Columns**, **Rows** and **Values** by dragging from the source
   list or selecting a field and using the add buttons.
5. Click **Save…** on a new pivot and choose a unique name for the table. Saved pivots open
   from the **Pivot** menu, the toolbar **Pivot…** popup, or **Manage Pivots…**.

`Pivot → Manage Pivots…` lists the table's saved pivots and supports **Open**, **Duplicate**,
**Rename**, **Change Source…** and **Delete**. Deleting or renaming a pivot removes or rekeys
its display settings and conditional style rules. Opening a pivot that is already open
focuses its tab.

## Fields and areas

- A source field can occupy at most one of **Filters**, **Columns**, **Rows**; adding it to
  another area moves it. Fields may be used any number of times in **Values**.
- **Rows** and **Columns** nest in list order. Use **Up**/**Down** to reorder; the first field
  is outermost.
- The **Filters** area holds report filters. Every placed field can also have a field filter
  via **Filter…**.
- Numeric fields default to **Sum** when added to Values; other types default to **Count**.

## Aggregations and expressions

Value fields support:

- **Count** (non-NULL values), **Count Rows**, **Count Distinct**
- **Sum**, **Average**, **Min**, **Max**
- **Std Dev Pop/Sample** and **Variance Pop/Sample**
- **Median**, **Percentile (continuous)** and **Percentile (discrete)** with a 0–100 percentile
  argument
- Custom expressions over source columns in the **Expression** field.

Custom expressions accept source column names (quote names containing spaces or punctuation
with double quotes), numeric literals, `+ - * /`, parentheses, and the scalar functions
`ABS`, `ROUND`, `COALESCE`, `NULLIF`, `UPPER`, `LOWER`, `TRIM`, `LENGTH`, `CEIL`, `FLOOR`,
and `CAST`. Subqueries, other functions, comments and multiple statements are rejected.
Example: `QTY * PRICE` with Sum gives total revenue.

Double-click a value entry (or select it and click **Edit…**) to change its caption,
aggregation, expression, percentile, number format, or **Show values as** mode.

## Layout, totals, sorting and collapse

- **Tabular** layout repeats group labels on every row; **Compact** layout uses indented
  single-label rows.
- Grand totals are always shown for rows and columns. Nested row and column fields show a
  subtotal row/column for each group.
- Click the `[-]` / `[+]` control on a row subtotal/collapsed row, or a column group's header
  cell, to collapse or expand that group. Collapse state is per open tab and survives
  refreshes, but is not saved to the project.
- Use **Sort…** on a row/column field to sort by member value or by a measure. Clicking a
  measure column header toggles sorting row groups by that measure (using each group's total
  across columns); clicking a row-label header toggles sorting by that field's member values.
- **Show values as** supports:
  - Percent of grand total, row total, column total
  - Percent of parent total (choose a base row or column field)
  - Running total across columns (base column field) and running total down rows (base row
    field). Running totals accumulate displayed values in order within each parent group.

## Filters

Each field filter combines optional value selection and an optional condition:

- Value selection: **All values**, **Include selected values**, or **Exclude selected values**,
  with search, `(NULL)`, Select All and Select None.
- Conditions: `=`, `<>`, `>`, `>=`, `<`, `<=`, `BETWEEN`, `CONTAINS`, `STARTS WITH`, `IS NULL`.
  `CONTAINS` and `STARTS WITH` apply to text fields.

Filters are applied to source rows before aggregation. Distinct-value lists reflect other
fields' active filters. Filter state is saved with the pivot definition.

## Drill-down

Double-click any aggregate (or subtotal/grand total) cell to open a read-only **Result** tab
containing the source rows that contribute to that cell. The detail query applies the pivot's
filters plus the clicked cell's row/column members. The detail tab is a snapshot; use
**Refresh** on the pivot tab after changing source data.

## Refresh and source changes

Pivot tabs refresh automatically after inline grid edits, row additions/deletions, imports,
SQL changes that reload table tabs, and explicit **Refresh**. Filters, sorting, layout and
collapse state are preserved when possible. Pivots built on a saved view re-validate and read
the view's current columns; if a field is missing the grid shows a validation error while the
field panel lets you remove or replace it. If a saved source view is deleted, reopen after
choosing another source with **Manage Pivots… → Change Source…**.

## Display settings and conditional styles

**Display settings…** opens per-pivot column settings and conditional styles once the pivot
has been saved:

- label override (header display label), visibility, order, width, alignment
- number format override for measures (e.g. `0.00%`), blank to inherit the value field format
- ordered conditional style rules (`EQ`, `NE`, `GT`, `GE`, `LT`, `LE`, `BETWEEN`, `CONTAINS`,
  `STARTS_WITH`, `IS_NULL` with colors/bold/italic)

Settings are keyed by stable generated column keys. When a layout/data change removes output
columns, their settings and rules are removed and new columns are appended with a notice.

## Copy and export

- Select cells and press **Ctrl/Cmd+C** or click **Copy** to copy the displayed cells as TSV.
- **Export…** exports the currently visible pivot layout (including collapsed/expanded state,
  subtotals and grand totals) to CSV, TSV, JSON, NDJSON, XLSX or SQL. Column headers are joined
  with ` / ` (for example `East / Books / Sum of QTY`), and formatted export applies number and
  percent formats. Raw export writes the underlying numeric values (percent values as
  fractions). The pivot export dialog uses the same format tabs and options as regular table
  export, including delimiter/quote choices, NUL delimiters, and LF/CRLF line endings.
