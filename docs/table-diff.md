# Comparing tables (Table Diff)

**Table → Compare Tables…** compares any two project sources in the current working copy:
base tables and saved views (resolved through the same view SQL machinery as pivots). Left is
**Table A** and right is **Table B**. Ad-hoc SQL result tabs are not diff sources.

The comparison is a read-only snapshot stored in session-local temporary tables. It never marks
the project dirty. Use **Refresh** to recompute the current tab configuration from the working
copy, or **Configure…** to change sources, column rules, keys and comparison modes. Refresh and
Configure keep the previous result visible until the new comparison succeeds; cancelling or an
error keeps the old result.

## Column rules and comparison modes

Columns are auto-paired case-insensitively by name (A order, then B-only columns in B order).
When both sources have primary keys and the mapped PK pairs correspond exactly, those pairs are
preselected as keys; otherwise no key is preselected.

Each rule is mapped (`columnA`/`columnB`), A-unmatched, or B-unmatched. **Ignored** columns are
hidden on both sides and excluded from fetching/comparison/keys. **Unimportant** columns are
displayed and compared (differing cells are blue) but differences do not make a matched row
Changed. Unmatched columns are important by default, show a structural placeholder on the missing
side, and can be marked unimportant or ignored. Ignored/unimportant/key flags are mutually
exclusive. Key rules must be mapped, important, and cannot use numeric tolerance; choosing
numeric tolerance on a key clears Key. Unmatched rules cannot be keys and always use EXACT.

Modes:

- **EXACT** — compares canonical untyped text (numeric `1` equals text `"1"` and numeric `1.00`,
  but not text `"1.00"` or `" 1 "`); NULL matches only NULL.
- **TRIM** — strips surrounding whitespace on text values.
- **CASE_INSENSITIVE** — Locale.ROOT case folding on text values.
- **TRIM_CASE_INSENSITIVE** — both.
- **NUMERIC_TOLERANCE** — parses plain decimal numbers (exponent allowed) from stripped text and
  compares `|a-b| <= absTol + relTol*max(|a|,|b|)`. Non-numeric values fall back to EXACT
  canonical comparison; special values `NaN`, `Infinity`, `-Infinity` match only themselves.
  Tolerances default to zero (exact numeric equality) and are hidden/rejected for other modes.

`Blank = NULL` applies to non-exact modes (forced off for EXACT), including key normalization.
Number canonicalization uses plain decimals without exponent or trailing fractional zeros;
temporal values normalize to one UTC instant for offset timestamps and ISO local forms otherwise;
binary values use standard Base64.

## Row states, ordering and filters

- **EQUAL** — matched with no important differences (including minor-only rows).
- **CHANGED** — matched with at least one important difference.
- **ADDED** — only in Table B (green).
- **REMOVED** — only in Table A (red).

Rows are interleaved in ascending normalized key order (NULL components first, UTF-8 bytewise
comparison); ties order matched, removed, then added, then duplicate pair index and source order.
**Summary** always shows global unfiltered Equal, Added, Removed, Changed, Total and “Equal with
only unimportant differences”. Filters are All, Added, Removed, Changed (important only) and
Non-matching (Added + Removed); minor-only Equal rows appear only under All.

## Keys, duplicates and fallback choices

Compare validates keys. If no key is selected or key values are not unique, a prompt shows
per-side duplicate row/group counts and sample keys and offers:

1. **Redefine key columns** — returns to setup.
2. **Pair duplicates by order** — available when at least one key column exists. Each side is
   streamed deterministically (base tables by PK order or `_ROWID_`, views in their returned
   order); within each key group rows are ordered by remaining mapped non-key columns and then
   source order, and the Nth rows are paired with leftovers Added/Removed.
3. **Use all important mapped columns as key** — switches key resolution to
   `ALL_COMPARED_COLUMNS` (unimportant columns excluded). Tolerance-mode key columns compare
   exact canonical numeric equality, not tolerance. Duplicate pairing then uses the same
   ordering; ties resolve by source order.

## Saved definitions and global presets

Saved definitions are stored inside the project metadata table `_JTABULAR_DIFF_` anchored to
Table A and a unique name (trimmed, nonblank, at most 200 characters, no `_JTABULAR_` prefix,
case-insensitive uniqueness per Table A). They live in the working copy and follow the normal
Save lifecycle; comparing never writes project metadata.

- Setup is a draft until saved. Save/Save As, Rename and Delete are available in setup and the
  explorer (`Diff: <name>` nodes under Table A). Save is disabled while rules are unresolved or
  Table A differs from the loaded anchor (use Save As).
- Loading a saved definition adds new source columns as unmatched important EXACT rules marked
  “New column” and retains missing saved rules as unresolved visible rows.
- Double-clicking a saved definition prepares it directly, focusing an already open tab with the
  same anchor and name (including a modified tab). Schema drift shows an explicit error with a
  **Configure…** action and never silently opens setup or rewrites the definition.
- Closing a modified tab asks Save / Discard / Cancel. Lifecycle closure discards unsaved
  definition edits silently; saved definitions remain untouched.
- Deleting a definition turns open tabs with that identity into drafts, keeping their results.
  Deleting Table A removes its definitions; deleting Table B keeps definitions and warns that
  they need reconfiguring. Renaming a table updates anchors and config references; saved-view
  update/delete closes tabs referencing that view while definitions remain.
- Refresh after schema drift reports the error and offers Configure.

Global presets live in `<config>/formats/diff/<name>.json`. They store only named mapped column
pairs with flags/mode/tolerances/blank option and key pair names — no table refs, definition
names or duplicate-key policy; unmatched rules are not stored. Malformed files and newer format
versions are skipped with read warnings. Applying a preset is always explicit: it resets to
fresh auto-match defaults and no keys, maps matching columns (skipping missing/conflicting pairs
with warnings), preserves unmatched current columns as default important, resets key resolution
to `REQUIRE_UNIQUE`, and clears all keys if any preset key pair was skipped.

## Integrations

Entry points: **Table → Compare Tables…**, explorer table/view context **Compare with…**,
table/view tab toolbar **Compare with…** and context menu (preselecting that source as Table A),
and saved diff nodes in the explorer. Diff tabs repair in dark theme, are closed on
lifecycle/schema changes, and cancel/close session-local statements off the EDT. The Compare with… entry on a view preselects `table / view` as Table A.
