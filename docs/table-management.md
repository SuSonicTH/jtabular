# Modifying tables and managing indexes

Table changes are applied in the working copy, so the original project file remains untouched
until you save.

## Modify a table

1. Open the base table tab.
2. Choose **Table → Modify Table…**.
3. In the dialog you can:
   - rename the table,
   - add or remove columns,
   - reorder columns with **Up**/**Down**,
   - change column names, types, length/precision, nullable, primary key, and identity settings.
     The type cell opens a selector with a type dropdown and editable length, precision, and scale
     fields (including custom `DECIMAL(p,s)`); arbitrary existing SQL types can be kept through the
     custom-type option.
4. Click **Save Changes**.

Modify Table uses a safe copy-and-swap flow that preserves exact types, constraints, indexes, and
related metadata where possible. Some changes may produce warnings, such as dropping an
incompatible default. If the table is referenced by incoming foreign keys, jtabular blocks the
non-pure modification and explains why.

If an operation fails, the original table is restored and temporary tables are cleaned up. If the
workspace cannot be fully restored, jtabular reports the partial state and offers recovery
options.

## Rename or delete a table

- Choose **Table → Rename Table…** to rename a table.
- Choose **Table → Delete Table…** to remove a table.

Both actions update saved view definitions, display settings, and style rules. Metadata belonging
to removed tables or views is deleted with warnings, while other tables' metadata is preserved.

## Manage indexes

1. Open the base table tab.
2. Choose **Table → Index Manager…**.
3. Review existing indexes, including primary-key and system indexes.
4. Click **Create…** to add an index:
   - enter an index name,
   - optionally check **Unique index**,
   - move columns from **Available columns** to **Index columns** with **Add →**,
   - order columns with **Up**/**Down** and check **Desc** for descending order.
5. Click **Create** to add the index.
6. To remove a user index, select it and click **Drop**. Primary-key and system indexes are
   protected.

Use **Refresh** to reload the index list after changes.
