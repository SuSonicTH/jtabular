# Using the SQL console

The SQL console lets you run ad-hoc SQL against the current project workspace and inspect results
in read-only tabs.

## Open the console

- Choose **View → SQL Console**, or
- Press **Ctrl/Cmd+Backquote**.

The console opens as a dock below the table area. Toggle it again to hide it.

## Run statements

1. Type one or more SQL statements in the editor.
2. Run all statements with **Ctrl/Cmd+Enter**, or click **Run**.
3. To run only part of the script, select the text and press **Ctrl/Cmd+Shift+Enter** (or click
   **Run Selection**). If nothing is selected, Run Selection runs the whole editor content.

Execution stops at the first error by default. The status area shows statement results, update
counts, timing, and error position. Transaction-control statements are rejected.

Use **Cancel** to interrupt a running statement or result streaming, and **Clear** to clear the
editor. The history dropdown lists recent SQL; **Clear History** removes it.

## Work with result tabs

- Each `SELECT` result opens in a new read-only **Result N** tab.
- Result tabs support sorting, header filtering, distinct-value search, and TSV copy.
- Result tabs disable row editing, Add Row, Delete Rows, and Display settings.
- Close a result tab with its **×** tab button.

## Recovery after destructive SQL

The console detects destructive statements such as `SHUTDOWN`, `DROP ALL OBJECTS`, or dropped
`_jtabular_*` metadata. If needed, jtabular:

- promotes an unsaved in-memory project to a file workspace before `SHUTDOWN`,
- reopens or recreates the workspace,
- rebuilds internal metadata and restores the remembered file display snapshot and default rules,
- refreshes or marks open tabs unavailable,
- notifies you that saved views were lost.

If workspace recovery fails, jtabular offers to discard the project or reopen the original file.
