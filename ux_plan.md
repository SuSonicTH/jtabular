# jtabular UX / UI Improvement Plan

Status: agreed plan, amended after review, ready for implementation
Scope: Swing/FlatLaf desktop UI under `src/main/java/net/weichware/jtable` (`app`, `ui`, `grid`, `views`, `pivot`, `diff`, `query`, `config`)

## Goals

- Make every dialog and workspace surface fully keyboard-operable and accessible.
- Fix concrete layout, sizing, alignment and zoom bugs.
- Establish one internal UI kit so dialogs behave and look consistent.
- Clarify Settings semantics by separating immediate-effect managers (Connections, Drivers).
- Unify the import wizard family behind one shared shell.
- Make the Explorer and SQL dock resizable, persisted split panes.
- Eliminate theme-breaking hard-coded colors and replace validation-via-JOptionPane with inline feedback.
- Keep the existing domain invariants (working-copy model, atomic save, locks, credentials handling) untouched.

## Agreed design decisions

1. **Button order**: OS-aware via a shared `DialogButtons` helper.
   - macOS: `Cancel` then primary (primary rightmost).
   - Windows/Linux: primary then `Cancel` (Cancel rightmost). Linux is grouped with Windows
     per this decision; the platform flag is injectable so per-desktop ordering can be added later.
   - Destructive confirmations always use an explicit verb (`Delete`, `Replace`, `Discard`) and default to the safe choice (`Cancel`/`No`).
2. **Settings tabs**: `SettingsDialog` keeps only `Global defaults (new files)` and `This file`. Connections and Drivers move to separate manager dialogs (`ConnectionsManagerDialog`, `DriversManagerDialog`) with `Close` only because their edits apply immediately.
   - **Copy global defaults into this file** is staged into the `This file` tab as a pending snapshot and applied only on `Save`; `Cancel` discards it. The dialog shows a clear pending indicator while staged; no immediate workspace mutation occurs from this action.
3. **Theme control**: keep both View → Dark Theme and the Settings theme control; keep them in sync. Changing theme in Settings applies and persists immediately, matching View → Dark Theme, and is outside the Settings
   Save/Cancel scope (Cancel applies only to the two tabs and does not revert the theme). The control is labeled accordingly.
4. **Explorer**: convert from fixed `BorderLayout.WEST` width to a resizable `JSplitPane` with a persisted divider fraction.
5. **Import wizards**: merge behind one shared import dialog shell; remove the dead XLSX branch in `StructuredImportWizardDialog`. The migration is staged (controllers extracted first, then CSV/TSV + JSON/NDJSON, then XLSX + fixed-width, then foreign DB) and preserves async loading, progress and cancellation semantics per format.
6. Minor decisions:
   - Add a **Tools** menu with `Connections…` and `Drivers…`; keep small "Manage…" links in Settings for discoverability. `Table` already uses mnemonic `T`, so Tools uses a non-conflicting mnemonic (e.g. `Too&ls` with `L`); place it after `View` and before `Help`.
   - Persist explorer split as `ui.explorer.fraction` (default ~0.18–0.20), clamped so the left panel keeps its minimum and the grid keeps usable width. Persistence semantics are defined under `UiSizing.setDividerFraction` in Phase 0.
   - Persist the SQL dock divider as a new UI state key (e.g. `ui.sqlDock.fraction`), using the same split-pane semantics.
   - Import shell uses per-format panels with extracted state/controllers; existing `*WizardDialog.show(...)` signatures stay stable (thin adapters where needed).
   - Filter unification extracts a shared presentation/control with adapters for the two distinct filter models (grid vs pivot; see Phase 2); it must preserve existing grid pattern/comparison behavior.

## Audit findings (baseline)

### Keyboard and accessibility
- Only 4 dialogs set a default button: `RequiredValuesDialog`, `NewTableDialog`, `SqlTypeDialog`, `SaveResultAsViewDialog`.
- Only `RequiredValuesDialog` binds Escape to cancel in application dialogs.
- No mnemonics on buttons/labels; only top-level menus and `ImportMenu`.
- Zero `setLabelFor`/accessible names in the codebase.
- Tab close buttons are `setFocusable(false)` (`MainWindow:981, 1374, 1738`); the side-panel close button also has this (`MainWindow:572`).
- Explorer is mouse-only: double-click open, mouse-only popup (`MainWindow:620-647`).
- Grid context menu and header filter funnel are mouse-only (`TableTab:2095-2158`, `HeaderRenderer`); `FilterPopup` itself has no default button or Escape binding and uses dynamic `setWindowSize`.
- No Ctrl/Cmd+W, no Enter-to-open in View/Pivot manager lists, no keyboard route to filter popup.
- Rename/source prompts use `JOptionPane.showInputDialog` with no validation loop (`PivotManagerDialog:148,182`); new table/diff name prompts do the same (`MainWindow:1229, 2783`).
- Busy/progress dialogs (`SqlImportDialog`, workbook export, credential background work, driver download) have custom close/cancel semantics that Escape handling must not bypass.

### Dialog sizing and layout bugs
- `WorkbookExportDialog:293-294`: `pack()` immediately after `setWindowSize`.
- `WorkbookExportDialog:118-121`: list action buttons in `BorderLayout.WEST` with `FlowLayout`.
- `CsvWizardDialog:260-273`: "Quote:" label on row 2 while the quote combo is on row 1, column 4; options grid hard to scan.
- `FixedWidthImportWizardDialog:157,191`: raw `new Dimension(600, 230)` / `(600, 140)`, not zoom-aware; raw table row/column sizes in the mapping table.
- `FixedWidthSpecEditDialog:79`: raw `Dimension(300, 48)`; dialog fixed 900×650 without a minimum.
- `XlsxImportWizardDialog:269`: raw divider `setDividerLocation(450)`; raw sheet-table column widths `:216-219`; dead `VK_SPACE` key listener `:341-349`.
- `PivotFieldPanel:125,250,252`: fixed 310×620 panel, fixed list heights, up to 5 `FlowLayout` buttons per area that wrap/clip.
- `DiffSetupDialog:171,303`: raw insets and column widths (summing ~1100px in a 1050px dialog); two dense button rows.
- 16 `setWindowSize` call sites across ~15 classes (including `FilterPopup`, `PivotExportDialog`, `ConnectionsPanel`'s profile dialog and `IndexManagerDialog`'s create-index dialog) generally have no minimum size and stay resizable, so content can clip; `SettingsDialog` uses raw `pack()` and will shrink substantially once two tabs are removed.
- Many raw `setPreferredSize`/`setRowHeight`/`setColumnPreferredWidth`/`setInsets` calls bypass `UiSizing`.
- `DocumentationPanel:925`: saved sidebar divider fraction applied once in `invokeLater`; lost if split width is 0.

### Main window / workspace
- Explorer fixed preferred width 220 in `BorderLayout.WEST` (`MainWindow:541-547`); cannot be widened; long names truncate.
- SQL dock divider reset to 0.72 on every show (`MainWindow:504-521`); height not persisted; one-touch expand off.
- `SqlConsolePanel:238-242`: long error text is a non-wrapping label, full text only in tooltip; the dock layout must accommodate wrapping/copyable error display.
- `TableTab:329-355` and `PivotTab:320-328`: one `FlowLayout` toolbar with ~12 controls; buttons appear/disappear between tab types; wraps and clips at 800px or high zoom.
- Status bar (`MainWindow:722-729, 782-784`): full config path on the right crowds status/state text.
- Window restore clamps to primary screen only (`MainWindow:755`), breaking multi-monitor layouts.
- About dialog includes internal milestone text "(M6)" (`MainWindow:455-457`).
- Destructive `showConfirmDialog(..., YES_NO_OPTION)` defaults to Yes across the app; `SqlImportDialog:126-132` defaults to "Continue with Partial Import" in a 4-button row.
- `ViewManagerDialog:176-192` deletes without confirmation while pivot delete confirms (`PivotManagerDialog:202-215`).

### Consistency and theming
- Inconsistent insets, button order (`KeyFallbackDialog` Cancel→OK, `DiffSetupDialog` Cancel→Compare), labels/verbs, dialog titles ("Import fixed width" lowercase; "Save as View" vs "Save Result as View").
- `SettingsDialog`: Connections/Drivers tabs apply immediately but are covered by Save/Cancel; "Copy global defaults into this file" mutates the workspace immediately (`SettingsDialog:180-215`); theme only persists on Save.
- Hard-coded colors break dark theme: `DiffSetupDialog:199`, `FilterPopup:109`, `PivotFilterDialog:78`, `PivotTab:299-301`, `KeyFallbackDialog:92`; plus fallback-only colors in `HeaderRenderer:101-108`, `MainWindow:590,780`, `TableTab:2807`, `PivotTab:1452`, `StyleRuleEditorPanel:393,436,443` and `DocumentationPanel:573,661-662`. Intentional user-style preview colors (`StyleRuleEditorPanel:450-451` default draft bg/fg, `DiffPalette`) are not theme-breaking chrome and must not be flattened into theme colors.
- `CredentialPrompts`: JOptionPane loops wipe typed passwords on validation errors; change-master-password forces retyping all three fields; no show/hide toggle.
- `ConnectionsPanel` profile dialog (`620×410`) has raw layout and JOptionPane validation; migrate it with the Connections manager.
- Import wizards have divergent layouts/sizes/button placement; `StructuredImportWizardDialog` contains a dead XLSX branch (routing delegates XLSX to `XlsxImportWizardDialog:76-79`).
- Two different filter UXs with overlapping but different models: `FilterPopup` now has a searchable multi-value checklist with NULL, whole-column pattern/comparison expressions, Select All/None, truncation hints and async loading (`ColumnFilter`/`FilterCondition.Pattern`); `PivotFilterDialog` has an include/exclude mode combo, value checklist/NULL, and a `StyleOperator` condition row (`PivotSpec.FieldFilter`), with different wording and sizing.
- Validation only on Save via modal `JOptionPane` with newline-joined error lists; no inline errors, no focus on first invalid field.
- `ColumnDisplaySettingsDialog` and `PivotDisplaySettingsDialog` are near-duplicates.

## Phase 0 — Internal UI kit (foundation)

Add helpers in `net.weichware.jtable.ui`:

1. **`Dialogs`**
   - `modal(owner, title)` creating a clamped dialog with sensible minimum size and logical preferred size via `UiSizing`; clamp to the owner/current `GraphicsConfiguration`.
   - Keyboard behavior lives in a testable `installKeyboard(JRootPane, ...)` helper (operable headlessly on `JRootPane`/`JPanel`), with `modal(...)` as a thin JDialog shell: Escape → cancel/close; Enter → default button; opt-outs for multiline editors (Enter inserts newline), busy/progress dialogs, and dialogs with custom `windowClosing`/cancellation flows (`SqlImportDialog`, credential background work, driver downloads) where close must cancel or be ignored.
   - `firstFocus(component)` focusing/selecting the first input on show.
   - `promptText(owner, title, label, initial, validator)` validated text prompt with inline error message and focus retention; used by `PivotManagerDialog` rename/source, `MainWindow` new table/diff names and similar prompts.
   - `showValidation(...)` / `showError(...)` with scrollable, copyable details and consistent guidance text; helper to reveal/scroll to and focus the first invalid field.
   - Safe-confirm helper with explicit destructive verb and Cancel/No as default; result helpers for confirm/three-way choices.
2. **`DialogButtons`**
   - Platform-aware ordering (macOS vs Windows/Linux), right alignment, standard gaps, default button registration, destructive styling; injectable platform flag for tests.
   - Mnemonics with a per-dialog uniqueness strategy (explicit mnemonics plus duplicate detection, or an allocator).
   - All dialogs migrate to it, including `KeyFallbackDialog`, `DiffSetupDialog` and `FilterPopup`.
3. **`FormLayout`**
   - GridBag wrapper with logical insets, `label.setLabelFor(field)`, accessible names, helper text, optional inline error label.
   - Shared validation contract (`ValidationResult` / field-error binding, `focusFirstInvalid`) introduced here so migrated dialogs apply inline validation in one pass instead of a later retrofit.
   - Replaces repeated `addRow`/`addLabeled` code in `SettingsDialog`, `ConnectionsPanel`, `PivotValueDialog`, `CsvWizardDialog`, `FixedWidthSpecEditDialog`, `SaveResultAsViewDialog`, etc.
4. **`ThemeColors`**
   - `errorForeground()`, `warningForeground()`, `successForeground()` derived from FlatLaf/UIManager keys (e.g. `Actions.Red`/`Actions.Green`/`Actions.Yellow`) with readable fallbacks and contrast checked in light/dark.
   - Refresh on appearance changes (reuse/extend the `installAppearanceRefresh` pattern in `DocumentationWindow`).
   - Replace all hard-coded chrome colors listed in the audit; leave intentional user-style preview colors and `DiffPalette` semantics intact.
5. **`TableSupport`**
   - Consistent font-based row heights via `UiSizing`, header defaults, `UiSizing` column widths, `terminateEditOnFocusLost`, selection defaults.
6. **`UiSizing` additions**
   - `fitWindow(window, minLogical, preferredLogical)` — sets min/preferred, registers for zoom refresh and clamps to the current/owner screen; callers must not call `pack()` after it. Clamp using the target window's `GraphicsConfiguration`, not the default screen.
   - `setDividerFraction(splitPane, fraction)` — applies the fraction once when the split first has a valid width and re-applies on zoom; preserves the current on-screen fraction across ordinary window resizes; clamps against both sides' minimum sizes; remembers and reapplies the stored fraction after hide/show or zero-width layout; never overrides a user drag during layout. Provide a small debounced persistence hook (save on drag release/short timer, not on every continuous-layout event).

Acceptance: new dialogs can be built with only the helper classes and validation contract; keyboard/divider/window-fit behavior is covered by headless tests; headless test suite passes.

## Phase 1 — Bug fixes and keyboard blockers

1. `WorkbookExportDialog`: remove stray `pack()` after `setWindowSize`; move list buttons to a toolbar row above/below the table; use `DialogButtons`.
2. `CsvWizardDialog` options grid: rebuild with `FormLayout`; group encoding/delimiter/quote/decimal/thousands; give target table and append mode their own section.
3. `FixedWidth*`: replace raw `Dimension` with `UiSizing.dimension`; scale table rows/columns; convert fixed preview/target sizes to resizable split panes with minimums.
4. `XlsxImportWizardDialog`: fraction-based divider (~0.34); remove dead `VK_SPACE` listener; zoom-scale sheet columns.
5. `PivotFieldPanel`: overflow-safe button bars instead of fixed `FlowLayout` rows; `UiSizing` list/panel sizes; verify layout at 310 logical px.
6. `DiffSetupDialog`: split top controls into Definition and Preset sections; group Save/Load/Rename/Delete with Saved combo; allow horizontal table scroll; `FormLayout` insets; theme-aware warning label.
7. Keyboard pass (split into per-package reviewable changes—imports, diff, pivot/views, main window—so each change is independently verifiable):
   - Escape, default buttons, mnemonics, `labelFor` and accessible names in every dialog, respecting busy/progress/custom-close opt-outs.
   - `FilterPopup`: default button, Escape cancels, keyboard access to filter fields/values, disabled-state tooltips.
   - Validated prompts via `Dialogs.promptText` for pivot rename/source and new table/diff names.
   - Explorer: Enter opens selection; Shift+F10 opens popup via `setComponentPopupMenu`; move focus out of the Explorer when it is hidden.
   - Grid: install context menu via `setComponentPopupMenu`; keyboard route to filter (e.g. Alt+Down or Ctrl/Cmd+Shift+F on the active column/header); verify the funnel hit zone and painting remain zoom-scaled.
   - Tab close: focusable close controls with accessible names ("Close <title>") and/or Ctrl/Cmd+W; Enter in View/Pivot managers triggers Open/Edit.
8. Destructive confirmations: Cancel/No default everywhere via the safe-confirm helper; add confirmation to View delete; replace the 4-button SQL partial-import option row with a radio/detail dialog defaulting to the safe choice.
9. **Settings split**:
   - `SettingsDialog`: only `Global defaults (new files)` and `This file` tabs; Save/Cancel apply only to those; migrate to `fitWindow` tiers instead of `pack()`.
   - Copy-global stages the snapshot into `This file` with a pending indicator and applies only on Save; Cancel discards.
   - Theme control applies and persists immediately and stays in sync with View → Dark Theme; Cancel does not revert it; label the control as immediate.
   - New `ConnectionsManagerDialog` and `DriversManagerDialog` built from existing panels; `Close` only; Escape closes (with protection against closing the Drivers manager while a download is in flight); nested profile dialog follows kit conventions.
   - Add Tools menu after View/before Help with non-conflicting mnemonic (`L`), containing `Connections…` and `Drivers…`; keep small "Manage…" links in Settings.
10. **Explorer and SQL dock splits**:
    - Explorer: horizontal `JSplitPane`, min ~180 logical px plus grid minimum, persisted `ui.explorer.fraction`, synchronized with Alt+E toggle, remember fraction while hidden, one-touch expand/collapse, focus moved out when hidden, persisted on drag release/debounce.
    - SQL dock: persist divider fraction under a new UI state key with the same split semantics, one-touch expand, wrapping/copyable error display with layout/height handled in the dock.
    - Fix `DocumentationPanel` stored divider retry using `UiSizing.setDividerFraction` (apply once realized; do not clobber user drags).
11. `About`: remove "(M6)"; user-facing version text only.

Acceptance: all modal dialogs operable keyboard-only (Tab/Shift+Tab, Enter, Escape, Alt+mnemonics), with intentional opt-outs for busy flows; destructive actions default to Cancel; bug list verified at 100% and 200% zoom, light and dark.

## Phase 2 — Dialog consistency migration

1. Define logical size tiers (form 480×360, list/table 760×520, editor 960×640, workspace 1100×720), derived from content preferred size, with minimum and screen clamp; wrap long forms in scroll panes. Migrate all 16 `setWindowSize` call sites (including `FilterPopup`, `PivotExportDialog`, `ConnectionsPanel`'s profile dialog and `IndexManagerDialog`'s create-index dialog) plus raw-`pack()` dialogs.
2. Migrate dialogs in order:
   - Table management: `NewTableDialog`, `TableModificationDialog`, `IndexManagerDialog` + create index, `SqlTypeDialog`, `RequiredValuesDialog`.
   - Settings/connections/drivers forms, including `ConnectionsPanel` profile dialog and `Edit` forms.
   - Display/style: `ColumnDisplaySettingsDialog`, `PivotDisplaySettingsDialog` (deduplicate shared code), `StyleRuleEditorPanel` and dialog.
   - Views/pivots/diff: `ViewBuilderDialog` + join conditions, `ViewManagerDialog`, `PivotManagerDialog`, `PivotValueDialog`, `PivotFilterDialog`, `PivotAxisSortDialog`, `PivotExportDialog`, `DiffSetupDialog`, `KeyFallbackDialog`.
   - Export: `ExportDialog`, `WorkbookExportDialog`, `ExportOptionsTabs`, `FixedWidthSpecEditDialog`.
3. Terminology sweep: one verb per action, sentence-style titles with consistent casing, ellipsis only when a dialog follows; align window titles with menu labels.
4. Unify filter UX as a shared presentation/control with format adapters (not by replacing the richer grid UX with the pivot UX):
   - Extract the shared searchable value list, NULL entry, Select All/None/Clear, truncation/empty-state hints, keyboard/default handling and Apply/Cancel footer.
   - Keep adapters for the distinct backing models: grid `ColumnFilter`/`FilterCondition.Pattern` (search + whole-column pattern/comparison expressions) vs pivot `PivotSpec.FieldFilter` (include/exclude mode + `StyleOperator`). Preserve grid pattern/comparison behavior with regression tests before/while unifying.
5. `ViewBuilderDialog`: explicit "Edit SQL (switches to SQL mode)…" action instead of modal-on-first-keystroke; join-condition dialog uses `DialogButtons`, Escape/Enter, inline validation; reassess nested split panes.
6. `KeyFallbackDialog`: scrollable text for long duplicate samples; theme-aware hint; button order via helper.
7. `CredentialPrompts`: reusable password dialog with inline validation, show/hide toggle, values preserved on error, and existing `SecretStore` clearing semantics (char[] clearing on close/cancel/success; never convert secrets to strings).

## Phase 3 — Main window, toolbar, workspace polish

1. `TableTab` and `PivotTab` toolbars: grouped sections with separators; stable positions across Table/View/Result tabs (disable with explanatory tooltip rather than hide where appropriate); overflow handling (wrap-friendly layout or overflow menu).
2. Status bar: prioritize status message; ellipsize config path with full-path tooltip; avoid center collision.
3. Multi-monitor restore: validate/restore bounds against all screens and the current window `GraphicsConfiguration`; fall back to primary only when needed; apply the same review to the Documentation window's bounds clamping.
4. Tab management: choose `SCROLL_TAB_LAYOUT` or wrap behavior; Ctrl/Cmd+W; tab context menu (Close, Close Others); make dirty/unsaved indicators consistent and clearly visible.
5. Empty states: verify workspace/explorer/pivot/diff empty states give actionable next steps.

## Phase 4 — Import/export unification

1. Extract shared per-format state/controllers from the existing wizards (`CsvWizardDialog`, `StructuredImportWizardDialog`, `XlsxImportWizardDialog`, `FixedWidthImportWizardDialog`, `ForeignImportWizardDialog`) before building the shared shell; preserve each format's async loading, progress, cancellation and settings/history behavior.
2. Shared import shell:
   - Top: file/format + target table + header option in consistent positions.
   - Center: preview above column mapping with fraction-based vertical split and minimums.
   - Bottom: progress left; `Save settings…`/`Load settings…` left; `Import`/`Cancel` right via `DialogButtons`.
   - Consistent title casing and sizing across formats.
3. Per-format panels using extracted models: CSV/TSV, JSON/NDJSON, XLSX (multi-sheet list + per-sheet detail), fixed-width (existing spec editor/preview), foreign DB (profile connection + table/column editors). Stage migration: CSV/TSV + JSON/NDJSON first, then XLSX + fixed-width, then foreign DB; keep the `show(...)` adapters throughout.
4. Remove dead XLSX branch from `StructuredImportWizardDialog`; route via the shell; preserve `show(...)` signatures used by `MainWindow`/auto-detect.
5. Inline validation in wizards using the Phase 0 validation contract (near columns table/hint area), readable wrapping hints, standard buttons/defaults in "Apply suggested settings" and "Load settings" dialogs; verify progress/cancel parity with the previous wizards.
6. Export: remember last format/directory; default output file name `<table>.<ext>`; overwrite default Cancel; append extension; shared progress dialogs clamped to screen.
7. File chooser helper: shared title/filter/extension/default-directory/last-directory handling; avoid double overwrite prompts.

## Phase 5 — Validation, feedback, accessibility

1. Complete the inline-validation sweep on remaining flows not already converted during migration; focus first invalid field; keep dialog open; replace one-off validation `JOptionPane` warnings where an inline field error is appropriate.
2. Long errors scrollable/copyable; theme-aware colors via `ThemeColors`; confirm no residual raw chrome colors.
3. Accessible names/relations for fields, icon buttons, custom headers, progress bars; verify focus traversal matches visual order.
4. Update `README.md` keyboard shortcut table (add existing grid shortcuts and new shortcuts) and affected `docs/*.md`.

## Phase 6 — Tests and QA

- Headless unit tests without constructing `JDialog` (operate on `JPanel`/`JRootPane`/`JComponent` and pure functions):
  - `DialogButtons` order, mnemonic uniqueness and destructive-default logic (platform-injectable).
  - `Dialogs` keyboard behavior on `JRootPane`: Escape, Enter/default, multiline and busy/custom-close opt-outs; validated prompt logic.
  - `ThemeColors` fallbacks and contrast on light/dark UI values; appearance refresh.
  - `UiSizing.fitWindow` clamping per `GraphicsConfiguration`; `setDividerFraction` first-layout retry, hidden/zero-width handling, preserve-on-resize vs user drag, zoom refresh and minimum clamping.
  - `FormLayout` label/field association, mnemonics, validation bindings and focus-first-invalid helper.
  - Extracted validation and filter-state logic, including grid/pivot filter parity and pattern/comparison regression coverage.
  - Headless layout tests at 100%/200% zoom (`UIScale.setZoomFactor`, as in `UiSizingTest`) over panels such as `PivotFieldPanel`, `FormLayout` screens and import shell panels.
- Mandatory convention test (with an allowlist for intentional exceptions such as style previews/`DiffPalette`) for raw `new Dimension(`, `setRowHeight(`, chrome `new Color(` and unintended `JOptionPane.showConfirmDialog`/`showInputDialog` in UI packages.
- Manual visual QA matrix: OS (Linux/Windows/macOS) × zoom (50/100/150/200%) × light/dark × screens (1366×768, 1920×1080) × keyboard-only pass across main window, all dialogs, wizards, settings, managers, docs window, SQL console.
- Manual checks for high-DPI, multi-monitor restore, and screen-reader smoke test (Orca/NVDA/VoiceOver).

## Implementation order

1. Foundation: `Dialogs` (with testable keyboard helper + validated prompt), `DialogButtons`, `FormLayout` + validation contract, `TableSupport`, `ThemeColors`, `UiSizing` helpers + tests.
2. Bug fixes and keyboard/accessibility/destructive-confirm pass, sliced by package for reviewability.
3. Settings split (Connections/Drivers managers, Tools menu, immediate theme semantics, staged copy-global, `fitWindow` sizing).
4. Explorer/SQL dock split panes and documentation divider fix.
5. Dialog consistency migration (including Connections profile dialog, filter control extraction with adapters).
6. Import controllers extraction, import shell and wizard consolidation (staged by format); export polish.
7. Remaining validation/accessibility sweep, docs/README, mandatory convention check, QA matrix.

## Key file references

- `app/MainWindow.java` — menus (including Tools), dialogs/new-name prompts, tabs, explorer, status bar, SQL dock, bounds restore, About.
- `ui/UiSizing.java` — scaling helpers and new window/divider helpers.
- `ui/CsvWizardDialog.java`, `ui/XlsxImportWizardDialog.java`, `ui/StructuredImportWizardDialog.java`, `ui/FixedWidthImportWizardDialog.java`, `ui/FixedWidthSpecEditDialog.java`, `ui/ForeignImportWizardDialog.java` — import shell consolidation.
- `ui/WorkbookExportDialog.java`, `ui/ExportDialog.java`, `ui/ExportOptionsTabs.java` — sizing/layout bugs and export polish.
- `ui/SettingsDialog.java`, `ui/ConnectionsPanel.java`, `ui/DriversPanel.java` — settings split, staged copy-global, profile dialog migration.
- `ui/RequiredValuesDialog.java` — existing baseline for default-button/Escape handling.
- `ui/SqlImportDialog.java` — partial-import choice dialog and custom close/cancel flow.
- `grid/TableTab.java`, `grid/FilterPopup.java`, `grid/HeaderRenderer.java`, `query/SqlConsolePanel.java` — toolbar, filter, status, keyboard.
- `pivot/PivotFieldPanel.java`, `pivot/PivotFilterDialog.java`, `pivot/PivotTab.java`, `pivot/PivotManagerDialog.java`, `pivot/PivotExportDialog.java` — pivot layout/keyboard/filter unification.
- `views/ViewBuilderDialog.java`, `views/ViewManagerDialog.java`, `views/SaveResultAsViewDialog.java` — view dialogs.
- `diff/DiffSetupDialog.java`, `diff/KeyFallbackDialog.java`, `diff/DiffPalette.java` — diff dialogs and theme palette pattern.
- `ui/DocumentationPanel.java`, `ui/DocumentationWindow.java` — divider persistence and appearance refresh.
- `ui/StyleRuleEditorPanel.java`, `ui/ColumnDisplaySettingsDialog.java` — shared display/style editor and intentional style-preview colors.
- `ui/CredentialPrompts.java` — password dialog redesign.
