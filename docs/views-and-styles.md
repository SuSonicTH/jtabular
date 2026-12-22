# Saved views and conditional styles

Saved views let you keep a reusable query, join, or filtered projection alongside a base table
without creating extra database objects.

## Open the view manager

1. Open the base table tab.
2. Choose **Table → Manage Views…** or click **Views…** in the grid toolbar.

The view manager lists the saved views for the current table and lets you create, edit, duplicate,
delete, and set a default view.

## Create a SQL view

1. In the view manager, click **New…**.
2. Enter a unique view name.
3. Switch to the **SQL** tab and enter a single `SELECT` or `WITH` query without `?` parameters.
4. Use **Preview** to check the first rows and validate the query.
5. Optionally enable **Default view for this table**.
6. Click **Save**.

If the query returns duplicate output labels or fails validation, fix the SQL and preview again.

### Save a SQL result as a view

Run a `SELECT` in the SQL console, then click **Save as View…** on its result tab. Enter a unique
view name, choose the base table the view should be listed under, and click **Save**. The view
saves the exact `SELECT` statement and opens read-only from that table's **View** picker. SQL that
is not a single `SELECT`/`WITH` query, or that fails view validation (for example duplicate output
labels), is rejected with an error.

## Build a view visually

1. In the view manager, click **New…**.
2. On the **Builder** tab, choose the base table alias and add joins:
   - Click **Add Join** to add a table and choose `INNER`, `LEFT`, `RIGHT`, `FULL`, or `CROSS`.
   - Use **Conditions…** to edit join conditions.
3. Move columns from **Available columns** to **Selected output columns** with **Add →**, then
   reorder them with **Up**/**Down** and optionally edit output aliases.
4. Add optional AND-ed filters with **Add Filter**.
5. Click **Preview**, then **Save**.

Editing the generated SQL in the **SQL** tab switches the view to SQL mode permanently and
discards the builder definition; jtabular warns before doing this.

## Use views in the grid

- The **View** picker in the grid toolbar lists **Table** and all saved views for the table.
- Selecting a view loads it as a read-only result with the same sorting, filtering, distinct-value
  search, and TSV copy behavior as a table.
- A default view opens automatically when the table tab is opened. If it becomes invalid,
  jtabular falls back to **Table** with a notice.
- If a saved view breaks, the tab shows an error panel with **Edit view…** and **Close Tab**.

## Configure view display settings

1. Open the view tab.
2. Click **Display settings…** in the grid toolbar (or **Table → Column Display Settings…**).
3. Edit column labels, visibility, order, width, alignment, and format overrides for the view.
4. Click **Save**.

View display settings are keyed by output labels and take precedence over the file defaults.
When the view SQL changes its output columns, stale display and style metadata is removed with a
warning, and new output labels are added at the end of the current order.

## Add conditional styles

1. Open **Display settings…** for a table or view.
2. Switch to the **Conditional Styles** tab.
3. Add rules with **Add** and configure each rule:
   - column,
   - operator (`EQ`, `NE`, `GT`, `GE`, `LT`, `LE`, `BETWEEN`, `CONTAINS`, `STARTS_WITH`,
     `IS_NULL`),
   - value or range,
   - optional foreground/background colors,
   - optional bold/italic.
4. Reorder rules with **Up**/**Down**; the first matching rule wins.
5. Review the sample preview and click **Save**.

Default style rules for new files and the current file are edited from **File → Settings…** using
**Default style rules…**. A table or view with its own non-empty rule list replaces the default
rules rather than combining with them.

Saved views can also be used as inputs to [pivot tables](pivot-tables.md).
