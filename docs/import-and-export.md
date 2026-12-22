# Importing and exporting data

This guide shows how to bring tabular files into a project and write grid data back out.

## Import a CSV or TSV file

1. Choose **File → Import CSV/TSV…**.
2. Select the file in the file chooser.
3. In the import wizard, review the detected charset, delimiter, quote character, header row,
   and trimming options.
4. Preview the first rows and adjust column names, types, and date/time patterns as needed.
5. Choose a target table name, or enable **Append to existing table** to add rows to an existing
   table with column mapping.
6. Click **Import**.

Import runs as a single transaction for a new table. If it fails or is cancelled, the partial
table is removed. Appending to an existing table rolls back on failure and leaves the existing
table intact.

## Import JSON or NDJSON

1. Choose **File → Import JSON/NDJSON…**.
2. Select the file and follow the wizard.
3. Review the detected columns, types, and preview. Missing keys become NULL; nested values are
   imported as JSON text.
4. Choose the target table and confirm the import.

## Import XLSX

1. Choose **File → Import XLSX…**.
2. Select the workbook and choose the worksheet to import.
3. Review the header detection, preview, and inferred column types.
4. Edit column names or types if needed, then confirm the import.

## Import a SQL script

1. Choose **File → Import SQL Script…**.
2. Select the `.sql` file.
3. Review the statements and choose how to run them.
4. If a statement fails, use the offered recovery actions:
   - **Continue** to keep the statements already applied,
   - **Discard** to abandon the partial import, or
   - **Reopen** to reopen the original project file.

While a partial-state failure is unresolved, **Save** remains disabled until you choose how to
proceed.

## Import from another database

See [Working with foreign databases](foreign-databases.md) for configuring a connection and
importing tables.

## Export the active table, view, or result

1. Open the table, view, or SQL result tab you want to export.
2. Choose **File → Export…**.
3. Choose the format: CSV, TSV, JSON array, NDJSON, XLSX, or H2 SQL script.
4. Choose whether to export the current filtered/sorted state or the raw data.
5. Set format options such as header row, delimiter, quote character, encoding, NULL text, and
   whether to use formatted display values.
6. Choose the output file and click **Export**.

Exports write to a temporary file and atomically replace the target on success. If you cancel or
an error occurs, the existing target file is preserved.
