# Using the SQL console

The SQL console lets you run ad-hoc SQL against the current project workspace and inspect results
in read-only tabs.

## Open the console

- Choose **View → SQL Console** (Alt+S), or
- Press **Alt+S**.

The console opens as a dock below the table area. Toggle it again to hide it, or click its
top-right **×** button to hide it.

## Run statements

1. Type one or more SQL statements in the editor. SQL keywords, strings, quoted identifiers,
   numbers, operators, and comments are syntax-highlighted, matching the light or dark theme.
2. Run all statements with **Ctrl/Cmd+Enter**, or click **Run**.
3. To run only part of the script, select the text and press **Ctrl/Cmd+Shift+Enter** (or click
   **Run Selection**). If nothing is selected, Run Selection runs the whole editor content.

Execution stops at the first error by default. The status area shows statement results, update
counts, timing, and error position. Transaction-control statements are rejected.

Use **Cancel** to interrupt a running statement or result streaming, and **Clear** to clear the
editor. The history dropdown lists recent SQL without duplicates; re-running an older
statement moves it to the top. **Clear History** removes it.

Dollar-quoted blocks (`$$...$$`) and nested block comments are still recognized when splitting
and executing statements, but the editor's built-in SQL lexer may not color their bodies as
special tokens.

## Work with result tabs

- Each `SELECT` result opens in a new read-only **Result N** tab.
- Result tabs support sorting, header filtering, distinct-value search, and TSV copy.
- Click **Save as View…** on a result tab to save that `SELECT` as a named read-only view on a
  chosen base table. Enter a view name, choose the base table, and click **Save**.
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

The SQL console dock is a resizable split pane; its divider position is remembered between sessions, and long error details are shown in a wrapping, copyable area inside the dock.
