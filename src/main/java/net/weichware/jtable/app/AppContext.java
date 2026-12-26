package net.weichware.jtable.app;

import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.ConnectionProfile;
import net.weichware.jtable.config.ConnectionProfileRepository;
import net.weichware.jtable.config.DisplayDefaults;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.config.DisplaySettingsValidator;
import net.weichware.jtable.config.GlobalSettings;
import net.weichware.jtable.config.RecentFiles;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.grid.TableSource;
import net.weichware.jtable.grid.TableTab;
import net.weichware.jtable.io.CsvImportConfig;
import net.weichware.jtable.io.CsvImportService;
import net.weichware.jtable.io.ExportCancelledException;
import net.weichware.jtable.io.ExportException;
import net.weichware.jtable.io.ExportRequest;
import net.weichware.jtable.io.ExportService;
import net.weichware.jtable.io.FixedWidthImportConfig;
import net.weichware.jtable.io.FixedWidthImportService;
import net.weichware.jtable.io.WorkbookExportRequest;
import net.weichware.jtable.io.WorkbookSheet;
import net.weichware.jtable.io.SqlImportService;
import net.weichware.jtable.io.TabularImportConfig;
import net.weichware.jtable.io.TabularImportService;
import net.weichware.jtable.foreign.ForeignImportConfig;
import net.weichware.jtable.foreign.ForeignImportService;
import net.weichware.jtable.security.DriverDownloadManager;
import net.weichware.jtable.security.JdbcConnectionFactory;
import net.weichware.jtable.security.SecretStore;
import net.weichware.jtable.model.IndexService;
import net.weichware.jtable.model.StyleRule;
import net.weichware.jtable.model.StyleRuleValidator;
import net.weichware.jtable.model.TableAdminService;
import net.weichware.jtable.model.TableAlterService;
import net.weichware.jtable.model.TableDdl;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.query.SqlExecutionService;
import net.weichware.jtable.query.SqlHistory;
import net.weichware.jtable.storage.ProjectFiles;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;
import net.weichware.jtable.ui.UiZoom;
import net.weichware.jtable.ui.WaitCursor;
import net.weichware.jtable.views.ViewDefinition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.SwingUtilities;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

/**
 * Manual composition root: owns configuration/settings, the current project workspace and
 * the main window, and marshals long operations onto the workspace's serialized long-op
 * executor with EDT callbacks and lifecycle-busy guards.
 */
public final class AppContext {

    private static final Logger LOG = LoggerFactory.getLogger(AppContext.class);

    private final ConfigLocator config;
    private final SettingsStore settingsStore;
    private volatile GlobalSettings globalSettings;
    private volatile List<StyleRule> globalDefaultRules = List.of();
    private final AtomicBoolean lifecycleBusy = new AtomicBoolean();
    private final AtomicBoolean lifecycleWaitCursor = new AtomicBoolean();
    private volatile Workspace workspace;
    private volatile DisplayFormats displayFormats;
    private volatile MainWindow window;
    private final List<Path> recentFiles = new ArrayList<>();
    private final Map<String, String> uiSettings;
    private String startupWarning;
    private volatile boolean sqlImportPartialStateBlocking;
    private final SecretStore secretStore;
    private final ConnectionProfileRepository connectionProfiles;
    private final DriverDownloadManager driverDownloads;
    private final JdbcConnectionFactory jdbcConnections;
    private final UiZoom zoom;

    private AppContext(ConfigLocator config, SettingsStore settingsStore, GlobalSettings globalSettings,
                       List<StyleRule> globalDefaultRules, Workspace workspace,
                       Map<String, String> uiStateSnapshot, String initialWarning) {
        this.config = config;
        this.settingsStore = settingsStore;
        this.globalSettings = globalSettings;
        this.workspace = workspace;
        this.globalDefaultRules = List.copyOf(globalDefaultRules);
        this.uiSettings = new ConcurrentHashMap<>(uiStateSnapshot);
        this.displayFormats = workspace.displayFormats();
        this.recentFiles.addAll(RecentFiles.load(settingsStore));
        this.secretStore = new SecretStore(settingsStore);
        this.connectionProfiles = new ConnectionProfileRepository(settingsStore);
        this.driverDownloads = new DriverDownloadManager(settingsStore, config);
        this.jdbcConnections = new JdbcConnectionFactory(settingsStore, driverDownloads);
        this.zoom = new UiZoom(this);
        String readWarning = settingsStore.drainReadWarning().orElse(null);
        this.startupWarning = initialWarning != null ? initialWarning : readWarning;
    }

    /** Initializes settings, cleans stale workspaces and creates the initial empty project. */
    public static AppContext start(ConfigLocator config) {
        SettingsStore store = new SettingsStore(config);
        String initWarning = null;
        try {
            store.initialize();
        } catch (SettingsStore.SettingsException e) {
            String message = e.getMessage() == null ? "" : e.getMessage();
            if (message.contains("newer jtabular")) {
                throw e; // schema newer than this app: explicit error, never silently ignored
            }
            store.markDegraded(message);
            initWarning = "Settings unavailable; using built-in defaults (" + message + ")";
        }
        GlobalSettings.Loaded globals = GlobalSettings.loadWithDefaultRules(store);
        Map<String, String> uiState = store.loadUiState();
        Workspace.cleanupStaleWorkspaces(config);
        Workspace workspace = Workspace.createInMemory(config, store,
                globals.settings(), globals.defaultRules());
        return new AppContext(config, store, globals.settings(), globals.defaultRules(),
                workspace, uiState, initWarning);
    }

    public ConfigLocator config() {
        return config;
    }

    public SettingsStore settingsStore() {
        return settingsStore;
    }

    public GlobalSettings globalSettings() {
        return globalSettings;
    }

    public Workspace workspace() {
        return workspace;
    }

    public DisplayFormats displayFormats() {
        return displayFormats;
    }

    public SecretStore secretStore() {
        return secretStore;
    }

    public ConnectionProfileRepository connectionProfiles() {
        return connectionProfiles;
    }

    public DriverDownloadManager driverDownloads() {
        return driverDownloads;
    }

    public JdbcConnectionFactory jdbcConnections() {
        return jdbcConnections;
    }

    public UiZoom zoom() {
        return zoom;
    }

    public MainWindow window() {
        return window;
    }

    void attachWindow(MainWindow window) {
        this.window = window;
    }

    public boolean isLifecycleBusy() {
        return lifecycleBusy.get();
    }

    /** Shows the process-wide wait cursor for a background operation. */
    public void pushWaitCursor() {
        WaitCursor.push();
    }

    /** Releases a wait cursor request made with {@link #pushWaitCursor()}. */
    public void popWaitCursor() {
        WaitCursor.pop();
    }

    public String startupWarning() {
        String warning = startupWarning;
        startupWarning = null;
        return warning;
    }

    public String uiState(String key, String fallback) {
        String value = uiSettings.get(key);
        return value != null ? value : fallback;
    }

    public void saveUiState(String key, String value) {
        if (value == null) {
            uiSettings.remove(key);
        } else {
            uiSettings.put(key, value);
        }
        settingsStore.putUiBestEffort(key, value);
    }

    public List<Path> recentFiles() {
        return List.copyOf(recentFiles);
    }

    /** Persists global display defaults to settings.json (new files / foreign opens only). */
    public void saveGlobalDefaults(Map<String, String> values) {
        Map<String, String> complete = new LinkedHashMap<>(DisplayDefaults.completeSnapshot(values));
        List<String> errors = DisplaySettingsValidator.validate(complete);
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException(String.join("\n", errors));
        }
        GlobalSettings.write(settingsStore, complete);
        globalSettings = GlobalSettings.load(settingsStore);
    }

    /** Replaces this file's FILE-scope display snapshot in the working copy and marks dirty. */
    public void applyFileSnapshot(Map<String, String> values) {
        applyFileSnapshot(values, workspace.rememberedDefaultRules());
    }

    /** Replaces this file's display snapshot and DEFAULT style rules together and marks dirty. */
    public void applyFileSnapshot(Map<String, String> values, List<StyleRule> defaultRules) {
        Map<String, String> complete = new LinkedHashMap<>(DisplayDefaults.completeSnapshot(values));
        List<String> errors = new ArrayList<>(DisplaySettingsValidator.validate(complete));
        errors.addAll(StyleRuleValidator.validateUnbound(defaultRules));
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException(String.join("\n", errors));
        }
        workspace.applyFileSnapshot(complete, defaultRules);
        displayFormats = workspace.displayFormats();
        workspaceStateChanged();
    }

    public List<StyleRule> globalDefaultRules() {
        return globalDefaultRules;
    }

    /** Persists global DEFAULT conditional style rules into settings.json. */
    public void saveGlobalDefaultRules(List<StyleRule> rules) {
        List<String> errors = StyleRuleValidator.validateUnbound(rules);
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException(String.join("\n", errors));
        }
        GlobalSettings.writeDefaultRules(settingsStore, rules);
        globalDefaultRules = List.copyOf(GlobalSettings.loadDefaultRules(settingsStore));
    }

    /** Replaces this file's DEFAULT style rules (preserving the display snapshot) and marks dirty. */
    public void applyFileDefaultRules(List<StyleRule> rules) {
        List<String> errors = StyleRuleValidator.validateUnbound(rules);
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException(String.join("\n", errors));
        }
        workspace.applyFileDefaultRules(rules);
        workspaceStateChanged();
    }

    /** Copies current global defaults into this file's snapshot; returns true if it changed. */
    public boolean copyGlobalDefaultsToFile() {
        Map<String, String> global = new LinkedHashMap<>(DisplayDefaults.completeSnapshot(
                globalSettings.defaults()));
        Map<String, String> current = new LinkedHashMap<>(DisplayDefaults.completeSnapshot(
                workspace.rememberedSnapshot()));
        List<StyleRule> globalRules = globalDefaultRules;
        List<StyleRule> currentRules = workspace.rememberedDefaultRules();
        if (current.equals(global) && StyleRuleValidator.sameRules(currentRules, globalRules)) {
            return false;
        }
        workspace.applyFileSnapshot(global, globalRules);
        displayFormats = workspace.displayFormats();
        workspaceStateChanged();
        return true;
    }

    /**
     * Executes a SQL console script on the workspace long-op executor. Callbacks run on the
     * EDT; SQL text is written to settings history and never logged.
     */
    public void executeSqlAsync(String script, BooleanSupplier cancelled, LongConsumer rowsProgress,
                                Consumer<SqlExecutionService.ExecutionResult> onResult,
                                Consumer<String> onError) {
        if (lifecycleBusy.getAndSet(true)) {
            SwingUtilities.invokeLater(() -> onError.accept("Another project operation is in progress"));
            return;
        }
        MainWindow currentWindow = window;
        if (currentWindow != null) {
            Runnable closeDiffs = currentWindow::closeDiffTabsForLifecycle;
            if (SwingUtilities.isEventDispatchThread()) {
                closeDiffs.run();
            } else {
                SwingUtilities.invokeLater(closeDiffs);
            }
        }
        Workspace ws = workspace;
        setLifecycleBusy(true);
        status("Executing SQL…");
        try {
            ws.submitLong(() -> {
                SqlExecutionService.ExecutionResult execution = null;
                String error = null;
                try {
                    SqlHistory.record(settingsStore, script);
                    execution = SqlExecutionService.execute(ws, script, cancelled, rows -> {
                        if (rowsProgress != null) {
                            SwingUtilities.invokeLater(() -> {
                                if (ws == workspace) {
                                    rowsProgress.accept(rows);
                                }
                            });
                        }
                    });
                } catch (Throwable e) {
                    error = messageOf(e);
                }
                final SqlExecutionService.ExecutionResult result = execution;
                final String failure = error;
                SwingUtilities.invokeLater(() -> {
                    setLifecycleBusy(false);
                    MainWindow current = window;
                    if (ws != workspace) {
                        if (failure != null) {
                            onError.accept(failure);
                        }
                        return;
                    }
                    if (failure != null) {
                        status(failure);
                        onError.accept(failure);
                    } else {
                        if (onResult != null) {
                            onResult.accept(result);
                        }
                    }
                });
                return null;
            });
        } catch (RuntimeException e) {
            setLifecycleBusy(false);
            String message = messageOf(e);
            SwingUtilities.invokeLater(() -> onError.accept(message));
        }
    }

    public void status(String message) {
        MainWindow current = window;
        if (current == null) {
            return;
        }
        if (SwingUtilities.isEventDispatchThread()) {
            current.setStatusMessage(message);
        } else {
            SwingUtilities.invokeLater(() -> current.setStatusMessage(message));
        }
    }

    public void actionsChanged() {
        MainWindow current = window;
        if (current == null) {
            return;
        }
        if (SwingUtilities.isEventDispatchThread()) {
            current.updateActions();
        } else {
            SwingUtilities.invokeLater(current::updateActions);
        }
    }

    /** Refreshes title dirty marker and action enablement after data changes. */
    public void workspaceStateChanged() {
        MainWindow current = window;
        if (current == null) {
            return;
        }
        Runnable update = () -> {
            current.updateTitle();
            current.updateActions();
        };
        if (SwingUtilities.isEventDispatchThread()) {
            update.run();
        } else {
            SwingUtilities.invokeLater(update);
        }
    }

    /** Notifies open pivot tabs that source rows may have changed (inline edits, row add/delete). */
    public void dataChanged() {
        MainWindow current = window;
        if (current == null) {
            return;
        }
        if (SwingUtilities.isEventDispatchThread()) {
            current.refreshPivotTabs();
        } else {
            SwingUtilities.invokeLater(current::refreshPivotTabs);
        }
    }

    /** Opens a new unsaved pivot tab for the given base table/view source (background metadata load). */
    public void openNewPivot(TableRef table, String sourceView) {
        if (lifecycleBusy.get()) {
            return;
        }
        MainWindow current = window;
        if (current != null && current.focusNewPivotTab(table, sourceView)) {
            return;
        }
        Workspace ws = workspace;
        try {
            ws.submitFetch(() -> {
                try {
                    net.weichware.jtable.pivot.ResolvedSource source =
                            net.weichware.jtable.pivot.ResolvedSource.resolve(ws, table, sourceView);
                    SwingUtilities.invokeLater(() -> {
                        if (ws != workspace) {
                            return;
                        }
                        MainWindow w = window;
                        if (w != null) {
                            w.showPivotTab(source, null);
                        }
                    });
                } catch (RuntimeException e) {
                    SwingUtilities.invokeLater(() -> {
                        if (ws == workspace) {
                            showNonModalError("Could not start pivot",
                                    "Could not start pivot on " + table.displayName() + ": " + messageOf(e));
                        }
                    });
                }
                return null;
            });
        } catch (RuntimeException e) {
            showNonModalError("Could not start pivot", messageOf(e));
        }
    }

    /** Opens a saved pivot tab, focusing an existing open tab for the same definition. */
    public void openPivot(TableRef table, String pivotName) {
        if (lifecycleBusy.get()) {
            return;
        }
        MainWindow current = window;
        if (current != null && current.focusPivotTab(table, pivotName)) {
            return;
        }
        Workspace ws = workspace;
        try {
            ws.submitFetch(() -> {
                try {
                    net.weichware.jtable.pivot.PivotDefinition definition = ws.withConnection(c ->
                            net.weichware.jtable.pivot.PivotRepository.find(c, table, pivotName));
                    if (definition == null) {
                        SwingUtilities.invokeLater(() -> {
                            if (ws == workspace) {
                                showNonModalError("Pivot not found",
                                        "Pivot \"" + pivotName + "\" no longer exists for " + table.displayName());
                            }
                        });
                        return null;
                    }
                    net.weichware.jtable.pivot.ResolvedSource source =
                            net.weichware.jtable.pivot.ResolvedSource.resolve(ws, table,
                                    definition.sourceView());
                    SwingUtilities.invokeLater(() -> {
                        if (ws != workspace) {
                            return;
                        }
                        MainWindow w = window;
                        if (w != null) {
                            w.showPivotTab(source, definition);
                        }
                    });
                } catch (RuntimeException e) {
                    SwingUtilities.invokeLater(() -> {
                        if (ws == workspace) {
                            showNonModalError("Could not open pivot",
                                    "Could not open pivot \"" + pivotName + "\" on " + table.displayName()
                                            + ": " + messageOf(e));
                        }
                    });
                }
                return null;
            });
        } catch (RuntimeException e) {
            showNonModalError("Could not open pivot", messageOf(e));
        }
    }

    public void tableStateChanged(TableTab tab, boolean loading, int rowCount, String error) {
        MainWindow current = window;
        if (current == null) {
            return;
        }
        if (SwingUtilities.isEventDispatchThread()) {
            current.onTableStateChanged(tab, loading, rowCount, error);
        } else {
            SwingUtilities.invokeLater(() -> current.onTableStateChanged(tab, loading, rowCount, error));
        }
    }

    public void showNonModalError(String title, String message) {
        MainWindow current = window;
        if (current == null) {
            return;
        }
        if (SwingUtilities.isEventDispatchThread()) {
            current.showNonModalError(title, message);
        } else {
            SwingUtilities.invokeLater(() -> current.showNonModalError(title, message));
        }
    }

    private void setLifecycleBusy(boolean busy) {
        lifecycleBusy.set(busy);
        if (busy) {
            if (lifecycleWaitCursor.compareAndSet(false, true)) {
                WaitCursor.push();
            }
        } else if (lifecycleWaitCursor.compareAndSet(true, false)) {
            WaitCursor.pop();
        }
        MainWindow current = window;
        if (current != null) {
            if (SwingUtilities.isEventDispatchThread()) {
                current.onLifecycleBusyChanged();
            } else {
                SwingUtilities.invokeLater(current::onLifecycleBusyChanged);
            }
        }
    }

    /** Refreshes explorer and opens/focuses a table tab (metadata loaded off the EDT). */
    public void openTable(TableRef ref) {
        openTable(ref, null);
    }

    /** Opens/focuses a table tab, optionally selecting a specific view by name. */
    public void openTable(TableRef ref, String viewName) {
        if (lifecycleBusy.get()) {
            return;
        }
        MainWindow current = window;
        if (current != null && current.focusTableTab(ref)) {
            if (viewName != null) {
                current.selectViewForTable(ref, viewName);
            }
            return;
        }
        Workspace ws = workspace;
        try {
            ws.submitFetch(() -> {
                try {
                    TableSource source = TableSource.load(ws, ref);
                    DisplayFormats formats = ws.displayFormats();
                    ColumnDisplayLayout layout = ws.loadColumnLayout(ref, source.meta());
                    List<ViewDefinition> views = ws.listViews(ref);
                    SwingUtilities.invokeLater(() -> {
                        if (ws != workspace) {
                            return;
                        }
                        MainWindow w = window;
                        if (w != null) {
                            w.showTableTab(source, formats, layout, views, viewName);
                        }
                    });
                } catch (RuntimeException e) {
                    SwingUtilities.invokeLater(() -> showNonModalError("Could not open table",
                            "Could not open table " + ref.displayName() + ": " + messageOf(e)));
                }
                return null;
            });
        } catch (RuntimeException e) {
            showNonModalError("Could not open table", messageOf(e));
        }
    }

    /** Executes New Table DDL on the long-op executor; callbacks are invoked on the EDT. */
    public void createTable(TableDdl.NewTableSpec spec, Consumer<String> onError, Runnable onSuccess) {
        if (lifecycleBusy.getAndSet(true)) {
            onError.accept("Another project operation is in progress");
            return;
        }
        Workspace ws = workspace;
        setLifecycleBusy(true);
        try {
            ws.submitLong(() -> {
                String error = null;
                try {
                    ws.withConnection(connection -> {
                        TableDdl.createTable(connection, spec);
                        return null;
                    });
                    ws.markDirty();
                    ws.bumpGeneration();
                } catch (Throwable e) {
                    error = messageOf(e);
                }
                final String failure = error;
                SwingUtilities.invokeLater(() -> {
                    if (ws != workspace) {
                        setLifecycleBusy(false);
                        return;
                    }
                    setLifecycleBusy(false);
                    if (failure != null) {
                        onError.accept(failure);
                    } else {
                        MainWindow current = window;
                        if (current != null) {
                            current.refreshExplorer();
                            current.updateTitle();
                        }
                        TableRef ref = new TableRef("PUBLIC", spec.tableName());
                        openTable(ref);
                        status("Table \"" + spec.tableName() + "\" created");
                        if (onSuccess != null) {
                            onSuccess.run();
                        }
                    }
                });
                return null;
            });
        } catch (RuntimeException e) {
            setLifecycleBusy(false);
            onError.accept(messageOf(e));
        }
    }

    /** Saves/Save As on the long-op executor; the workspace stays usable on failure. */
    public void saveAsync(Path target, Runnable onSuccess, Consumer<String> onError) {
        if (lifecycleBusy.getAndSet(true)) {
            onError.accept("Another project operation is in progress");
            return;
        }
        closeResultTabsBeforeLifecycle();
        Workspace ws = workspace;
        setLifecycleBusy(true);
        status("Saving…");
        try {
            ws.submitLong(() -> {
                Workspace.SaveResult result = null;
                DisplayFormats formats = null;
                String error = null;
                try {
                    result = ws.saveAs(target);
                    formats = ws.displayFormats();
                } catch (Throwable e) {
                    error = messageOf(e);
                    try {
                        formats = ws.displayFormats();
                    } catch (RuntimeException ignored) {
                        // keep previous formats
                    }
                }
                final Workspace.SaveResult saved = result;
                final DisplayFormats reloadedFormats = formats;
                final String failure = error;
                SwingUtilities.invokeLater(() -> {
                    setLifecycleBusy(false);
                    MainWindow current = window;
                    if (ws != workspace) {
                        return;
                    }
                    if (failure != null) {
                        if (reloadedFormats != null) {
                            displayFormats = reloadedFormats;
                        }
                        if (current != null) {
                            current.onSaveOrLifecycleFinished(false);
                        }
                        status(failure);
                        onError.accept(failure);
                    } else {
                        if (reloadedFormats != null) {
                            displayFormats = reloadedFormats;
                        }
                        recentFiles.clear();
                        recentFiles.addAll(RecentFiles.load(settingsStore));
                        RecentFiles.add(settingsStore, saved.target(), recentFiles);
                        recentFiles.clear();
                        recentFiles.addAll(RecentFiles.load(settingsStore));
                        if (current != null) {
                            current.onSaved(saved.target(), displayFormats);
                        }
                        status("Saved " + saved.target());
                        if (onSuccess != null) {
                            onSuccess.run();
                        }
                    }
                });
                return null;
            });
        } catch (RuntimeException e) {
            setLifecycleBusy(false);
            onError.accept(messageOf(e));
        }
    }

    /** Creates a fresh in-memory project and closes/discards the old workspace. */
    public void newProjectAsync(Runnable onSuccess, Consumer<String> onError) {
        if (lifecycleBusy.getAndSet(true)) {
            onError.accept("Another project operation is in progress");
            return;
        }
        closeResultTabsBeforeLifecycle();
        Workspace old = workspace;
        setLifecycleBusy(true);
        try {
            old.submitLong(() -> {
                Workspace created = null;
                String error = null;
                try {
                    created = Workspace.createInMemory(config, settingsStore);
                    // Release the previous workspace's target lock/workspace before reporting
                    // success so an immediate Open of the same file cannot race the old lock.
                    closeOldWorkspace(old);
                } catch (Throwable e) {
                    error = messageOf(e);
                }
                final Workspace next = created;
                final String failure = error;
                SwingUtilities.invokeLater(() -> {
                    if (failure != null) {
                        setLifecycleBusy(false);
                        if (old == workspace) {
                            MainWindow current = window;
                            if (current != null) {
                                current.onSaveOrLifecycleFinished(false);
                            }
                        }
                        onError.accept(failure);
                        return;
                    }
                    workspace = next;
                    sqlImportPartialStateBlocking = false;
                    displayFormats = next.displayFormats();
                    MainWindow current = window;
                    if (current != null) {
                        current.onWorkspaceReplaced();
                    }
                    setLifecycleBusy(false);
                    if (current != null) {
                        current.onLifecycleBusyChanged();
                        current.updateTitle();
                    }
                    status("New project");
                    if (onSuccess != null) {
                        onSuccess.run();
                    }
                });
                return null;
            });
        } catch (RuntimeException e) {
            setLifecycleBusy(false);
            onError.accept(messageOf(e));
        }
    }

    /** Opens a project file (copy-on-open) and replaces the current workspace on success. */
    public void openProjectAsync(Path file, Runnable onSuccess, Consumer<String> onError) {
        if (lifecycleBusy.getAndSet(true)) {
            onError.accept("Another project operation is in progress");
            return;
        }
        closeResultTabsBeforeLifecycle();
        Workspace old = workspace;
        setLifecycleBusy(true);
        status("Opening " + file + "…");
        try {
            old.submitLong(() -> {
                Workspace opened = null;
                Workspace recovery = null;
                DisplayFormats formats = null;
                String error = null;
                Path physical = ProjectFiles.physicalPath(file);
                boolean oldClosed = false;
                try {
                    // Re-opening the file that is currently open would otherwise collide with
                    // our own sidecar lock; close the old workspace first and recover with a
                    // fresh memory project if the reopen fails.
                    if (old.targetFile().map(p -> p.equals(physical)).orElse(false)) {
                        closeOldWorkspace(old);
                        oldClosed = true;
                    }
                    opened = Workspace.open(config, settingsStore, file);
                    formats = opened.displayFormats();
                    if (!oldClosed) {
                        closeOldWorkspace(old);
                    }
                } catch (Throwable e) {
                    error = messageOf(e);
                    if (oldClosed) {
                        try {
                            recovery = Workspace.createInMemory(config, settingsStore);
                            formats = recovery.displayFormats();
                        } catch (Throwable recoveryFailure) {
                            error = error + "; could not create recovery workspace: "
                                    + messageOf(recoveryFailure);
                        }
                    }
                }
                final Workspace next = opened;
                final Workspace recoveryWorkspace = recovery;
                final DisplayFormats nextFormats = formats;
                final String failure = error;
                SwingUtilities.invokeLater(() -> {
                    if (failure != null) {
                        if (recoveryWorkspace != null) {
                            workspace = recoveryWorkspace;
                            displayFormats = nextFormats;
                            MainWindow current = window;
                            if (current != null) {
                                current.onWorkspaceReplaced();
                            }
                        }
                        setLifecycleBusy(false);
                        MainWindow current = window;
                        if (current != null) {
                            if (recoveryWorkspace == null) {
                                current.onSaveOrLifecycleFinished(false);
                            }
                            current.onLifecycleBusyChanged();
                        }
                        status(failure);
                        onError.accept(failure);
                        return;
                    }
                    workspace = next;
                    sqlImportPartialStateBlocking = false;
                    displayFormats = nextFormats;
                    recentFiles.clear();
                    recentFiles.addAll(RecentFiles.load(settingsStore));
                    RecentFiles.add(settingsStore, next.targetFile().orElse(ProjectFiles.physicalPath(file)),
                            recentFiles);
                    recentFiles.clear();
                    recentFiles.addAll(RecentFiles.load(settingsStore));
                    MainWindow current = window;
                    if (current != null) {
                        current.onWorkspaceReplaced();
                    }
                    setLifecycleBusy(false);
                    if (current != null) {
                        current.onLifecycleBusyChanged();
                        current.updateTitle();
                    }
                    status("Opened " + next.targetFile().orElse(next.workspaceFile()));
                    if (onSuccess != null) {
                        onSuccess.run();
                    }
                });
                return null;
            });
        } catch (RuntimeException e) {
            setLifecycleBusy(false);
            onError.accept(messageOf(e));
        }
    }

    /** Runs CSV import on the long-op executor with progress/cancel and EDT callbacks. */
    public void importCsvAsync(CsvImportConfig config, BooleanSupplier cancelled,
                               LongConsumer progress, Runnable onSuccess, Consumer<String> onError) {
        if (lifecycleBusy.getAndSet(true)) {
            onError.accept("Another project operation is in progress");
            return;
        }
        closeResultTabsBeforeLifecycle();
        Workspace ws = workspace;
        setLifecycleBusy(true);
        status("Importing CSV…");
        try {
            ws.submitLong(() -> {
                CsvImportService.ImportResult result = null;
                String error = null;
                try {
                    result = CsvImportService.importCsv(ws, config, rows ->
                            SwingUtilities.invokeLater(() -> {
                                if (ws == workspace) {
                                    progress.accept(rows);
                                }
                            }), cancelled);
                } catch (Throwable e) {
                    error = messageOf(e);
                }
                final CsvImportService.ImportResult imported = result;
                final String failure = error;
                SwingUtilities.invokeLater(() -> {
                    setLifecycleBusy(false);
                    MainWindow current = window;
                    if (ws != workspace) {
                        if (failure != null) {
                            onError.accept(failure);
                        }
                        return;
                    }
                    if (current != null) {
                        current.refreshTabsAfterLifecycle();
                        current.refreshExplorer();
                        current.updateTitle();
                    }
                    if (failure != null) {
                        status(failure);
                        onError.accept(failure);
                    } else {
                        status("Imported " + imported.rowCount() + " row(s) into \"" + imported.tableName() + "\"");
                        if (current != null) {
                            current.updateTitle();
                        }
                        if (onSuccess != null) {
                            onSuccess.run();
                        }
                        openTable(new TableRef("PUBLIC", imported.tableName()));
                    }
                });
                return null;
            });
        } catch (RuntimeException e) {
            setLifecycleBusy(false);
            onError.accept(messageOf(e));
        }
    }

    /** Runs fixed-width import on the long-op executor with progress/cancel and EDT callbacks. */
    public void importFixedWidthAsync(FixedWidthImportConfig config, BooleanSupplier cancelled,
                                      LongConsumer progress, Runnable onSuccess, Consumer<String> onError) {
        if (lifecycleBusy.getAndSet(true)) {
            onError.accept("Another project operation is in progress");
            return;
        }
        closeResultTabsBeforeLifecycle();
        Workspace ws = workspace;
        setLifecycleBusy(true);
        status("Importing fixed width…");
        try {
            ws.submitLong(() -> {
                CsvImportService.ImportResult result = null;
                String error = null;
                try {
                    result = FixedWidthImportService.importFixedWidth(ws, config, rows -> {
                        if (progress != null) {
                            SwingUtilities.invokeLater(() -> {
                                if (ws == workspace) {
                                    progress.accept(rows);
                                }
                            });
                        }
                    }, cancelled);
                } catch (Throwable e) {
                    error = messageOf(e);
                }
                final CsvImportService.ImportResult imported = result;
                final String failure = error;
                SwingUtilities.invokeLater(() -> {
                    setLifecycleBusy(false);
                    MainWindow current = window;
                    if (ws != workspace) {
                        if (failure != null) {
                            onError.accept(failure);
                        }
                        return;
                    }
                    if (current != null) {
                        current.refreshTabsAfterLifecycle();
                        current.refreshExplorer();
                        current.updateTitle();
                        current.updateActions();
                    }
                    if (failure != null) {
                        status(failure);
                        onError.accept(failure);
                    } else {
                        status("Imported " + imported.rowCount() + " row(s) into \"" + imported.tableName() + "\"");
                        if (current != null) {
                            current.updateTitle();
                        }
                        if (onSuccess != null) {
                            onSuccess.run();
                        }
                        openTable(new TableRef("PUBLIC", imported.tableName()));
                    }
                });
                return null;
            });
        } catch (RuntimeException e) {
            setLifecycleBusy(false);
            onError.accept(messageOf(e));
        }
    }

    /** True after a failed SQL-script import left partial state until the user resolves it. */
    public boolean isSqlImportPartialStateBlocking() {
        return sqlImportPartialStateBlocking;
    }

    public void setSqlImportPartialStateBlocking(boolean blocking) {
        sqlImportPartialStateBlocking = blocking;
        workspaceStateChanged();
    }

    public void resolveSqlImportPartialState() {
        sqlImportPartialStateBlocking = false;
        workspaceStateChanged();
    }

    /** Runs a streaming export on the long-op executor with progress/cancel and EDT callbacks. */
    public void exportAsync(ExportRequest request, BooleanSupplier cancelled, LongConsumer progress,
                            Runnable onSuccess, Consumer<String> onError) {
        exportAsync(request, cancelled, progress, result -> {
            if (onSuccess != null) {
                onSuccess.run();
            }
        }, onError);
    }

    /** Streaming export overload that hands the completed result (including truncation warnings) to the EDT. */
    public void exportAsync(ExportRequest request, BooleanSupplier cancelled, LongConsumer progress,
                            Consumer<ExportService.ExportResult> onSuccess, Consumer<String> onError) {
        if (lifecycleBusy.getAndSet(true)) {
            onError.accept("Another project operation is in progress");
            return;
        }
        Workspace ws = workspace;
        setLifecycleBusy(true);
        status("Exporting…");
        try {
            ws.submitLong(() -> {
                ExportService.ExportResult result = null;
                String error = null;
                try {
                    result = ExportService.export(ws, request, rows -> {
                        if (progress != null) {
                            SwingUtilities.invokeLater(() -> {
                                if (ws == workspace) {
                                    progress.accept(rows);
                                }
                            });
                        }
                    }, cancelled);
                } catch (Throwable e) {
                    error = messageOf(e);
                }
                final ExportService.ExportResult exported = result;
                final String failure = error;
                SwingUtilities.invokeLater(() -> {
                    setLifecycleBusy(false);
                    MainWindow current = window;
                    if (current != null) {
                        current.onLifecycleBusyChanged();
                    }
                    if (ws != workspace) {
                        if (failure != null) {
                            onError.accept(failure);
                        }
                        return;
                    }
                    if (failure != null) {
                        status(failure.toLowerCase(java.util.Locale.ROOT).contains("cancel")
                                ? "Export cancelled" : failure);
                        onError.accept(failure);
                    } else {
                        String warning = exported.hasWarnings()
                                ? " (" + exported.truncations().size() + " truncation warning(s))" : "";
                        status("Exported " + exported.rowCount() + " row(s) to " + exported.file() + warning);
                        if (onSuccess != null) {
                            onSuccess.accept(exported);
                        }
                    }
                });
                return null;
            });
        } catch (RuntimeException e) {
            setLifecycleBusy(false);
            onError.accept(messageOf(e));
        }
    }

    /** Renders a text export on the long-op executor for clipboard use; callbacks run on EDT. */
    public void exportTextAsync(ExportRequest request, BooleanSupplier cancelled, LongConsumer progress,
                                Consumer<ExportService.TextExportResult> onSuccess,
                                Consumer<String> onError) {
        if (lifecycleBusy.getAndSet(true)) {
            onError.accept("Another project operation is in progress");
            return;
        }
        Workspace ws = workspace;
        setLifecycleBusy(true);
        status("Preparing clipboard export…");
        try {
            ws.submitLong(() -> {
                ExportService.TextExportResult result = null;
                String error = null;
                try {
                    result = ExportService.exportText(ws, request, rows -> {
                        if (progress != null) {
                            SwingUtilities.invokeLater(() -> {
                                if (ws == workspace) {
                                    progress.accept(rows);
                                }
                            });
                        }
                    }, cancelled);
                } catch (Throwable e) {
                    error = messageOf(e);
                }
                final ExportService.TextExportResult exported = result;
                final String failure = error;
                SwingUtilities.invokeLater(() -> {
                    setLifecycleBusy(false);
                    MainWindow current = window;
                    if (current != null) {
                        current.onLifecycleBusyChanged();
                    }
                    if (ws != workspace) {
                        if (failure != null) {
                            onError.accept(failure);
                        }
                        return;
                    }
                    if (failure != null) {
                        status(failure.toLowerCase(java.util.Locale.ROOT).contains("cancel")
                                ? "Export cancelled" : failure);
                        onError.accept(failure);
                    } else {
                        status("Prepared " + exported.rowCount() + " row(s) for clipboard");
                        if (onSuccess != null) {
                            onSuccess.accept(exported);
                        }
                    }
                });
                return null;
            });
        } catch (RuntimeException e) {
            setLifecycleBusy(false);
            onError.accept(messageOf(e));
        }
    }

    /**
     * Runs a multi-sheet workbook export on the long-op executor: resolves unopened
     * table/view/saved-pivot sources on that thread, writes one workbook atomically, and
     * reports progress/callbacks on the EDT. Open result/view sessions are preserved.
     */
    public void exportWorkbookAsync(Path file, List<WorkbookExportSelection> selections,
                                    boolean includeHeader, boolean formattedValues,
                                    BooleanSupplier cancelled,
                                    ExportService.WorkbookProgressListener progress,
                                    Consumer<ExportService.WorkbookExportResult> onSuccess,
                                    Consumer<String> onError) {
        if (lifecycleBusy.getAndSet(true)) {
            onError.accept("Another project operation is in progress");
            return;
        }
        Workspace ws = workspace;
        setLifecycleBusy(true);
        status("Exporting workbook…");
        try {
            ws.submitLong(() -> {
                ExportService.WorkbookExportResult result = null;
                String error = null;
                try {
                    List<WorkbookExportSelection> choices = selections == null ? List.of() : selections;
                    List<WorkbookSheet> resolved = new ArrayList<>();
                    boolean handedOff = false;
                    try {
                        for (WorkbookExportSelection choice : choices) {
                            if (choice == null || choice.entry() == null) {
                                throw new ExportException("Workbook export selection is missing");
                            }
                            try {
                                resolved.add(WorkbookExportResolver.resolve(ws, choice.entry(),
                                        choice.sheetName(), cancelled));
                            } catch (ExportCancelledException e) {
                                throw e;
                            } catch (Throwable e) {
                                throw new ExportException("Could not prepare sheet \""
                                        + choice.sheetName() + "\" (" + choice.entry().sourceLabel()
                                        + "): " + messageOf(e), e);
                            }
                        }
                        WorkbookExportRequest request = new WorkbookExportRequest(file, resolved,
                                includeHeader, formattedValues);
                        handedOff = true;
                        result = ExportService.exportWorkbook(ws, request,
                                progress == null ? null : (sheetIndex, sheetCount, sheetName,
                                        sheetRows, totalRows) -> SwingUtilities.invokeLater(() -> {
                                    if (ws == workspace) {
                                        progress.onProgress(sheetIndex, sheetCount, sheetName,
                                                sheetRows, totalRows);
                                    }
                                }), cancelled);
                    } finally {
                        if (!handedOff) {
                            closeResolvedSheetsQuietly(resolved);
                        }
                    }
                } catch (Throwable e) {
                    error = messageOf(e);
                }
                final ExportService.WorkbookExportResult exported = result;
                final String failure = error;
                SwingUtilities.invokeLater(() -> {
                    setLifecycleBusy(false);
                    MainWindow current = window;
                    if (current != null) {
                        current.onLifecycleBusyChanged();
                    }
                    if (ws != workspace) {
                        if (failure != null) {
                            onError.accept(failure);
                        }
                        return;
                    }
                    if (failure != null) {
                        status(failure.toLowerCase(java.util.Locale.ROOT).contains("cancel")
                                ? "Export cancelled" : failure);
                        onError.accept(failure);
                    } else {
                        status("Exported " + exported.sheetCount() + " sheet(s), "
                                + exported.rowCount() + " row(s) to " + exported.file());
                        if (onSuccess != null) {
                            onSuccess.accept(exported);
                        }
                    }
                });
                return null;
            });
        } catch (RuntimeException e) {
            setLifecycleBusy(false);
            onError.accept(messageOf(e));
        }
    }

    private static void closeResolvedSheetsQuietly(List<WorkbookSheet> sheets) {
        for (WorkbookSheet sheet : sheets) {
            if (sheet != null && sheet.source() != null) {
                try {
                    sheet.source().close();
                } catch (RuntimeException ignored) {
                    // best effort cleanup of partially resolved sheet sources
                }
            }
        }
    }

    /** Runs JSON/NDJSON/XLSX import on the long-op executor with progress/cancel. */
    public void importTableAsync(TabularImportConfig config, BooleanSupplier cancelled,
                                 LongConsumer progress, Runnable onSuccess, Consumer<String> onError) {
        if (lifecycleBusy.getAndSet(true)) {
            onError.accept("Another project operation is in progress");
            return;
        }
        closeResultTabsBeforeLifecycle();
        Workspace ws = workspace;
        setLifecycleBusy(true);
        status("Importing " + config.format().displayName() + "…");
        try {
            ws.submitLong(() -> {
                CsvImportService.ImportResult result = null;
                String error = null;
                try {
                    result = TabularImportService.importTable(ws, config, rows -> {
                        if (progress != null) {
                            SwingUtilities.invokeLater(() -> {
                                if (ws == workspace) {
                                    progress.accept(rows);
                                }
                            });
                        }
                    }, cancelled);
                } catch (Throwable e) {
                    error = messageOf(e);
                }
                final CsvImportService.ImportResult imported = result;
                final String failure = error;
                SwingUtilities.invokeLater(() -> {
                    setLifecycleBusy(false);
                    MainWindow current = window;
                    if (ws != workspace) {
                        if (failure != null) {
                            onError.accept(failure);
                        }
                        return;
                    }
                    if (current != null) {
                        current.refreshTabsAfterLifecycle();
                        current.refreshExplorer();
                        current.updateTitle();
                        current.updateActions();
                    }
                    if (failure != null) {
                        status(failure);
                        onError.accept(failure);
                    } else {
                        status("Imported " + imported.rowCount() + " row(s) into \"" + imported.tableName() + "\"");
                        if (current != null) {
                            current.updateTitle();
                        }
                        if (onSuccess != null) {
                            onSuccess.run();
                        }
                        openTable(new TableRef("PUBLIC", imported.tableName()));
                    }
                });
                return null;
            });
        } catch (RuntimeException e) {
            setLifecycleBusy(false);
            onError.accept(messageOf(e));
        }
    }

    /**
     * Runs a multi-sheet XLSX workbook import on the long-op executor with progress/cancel
     * and all-or-nothing cleanup semantics. Refreshes UI state on success or failure
     * (including partial cleanup failures) and opens the first imported table on success.
     */
    public void importWorkbookAsync(List<TabularImportConfig> configs, BooleanSupplier cancelled,
                                    TabularImportService.WorkbookProgressListener progress,
                                    Consumer<TabularImportService.WorkbookImportResult> onSuccess,
                                    Consumer<String> onError) {
        if (lifecycleBusy.getAndSet(true)) {
            onError.accept("Another project operation is in progress");
            return;
        }
        closeResultTabsBeforeLifecycle();
        Workspace ws = workspace;
        setLifecycleBusy(true);
        status("Importing workbook…");
        try {
            ws.submitLong(() -> {
                TabularImportService.WorkbookImportResult result = null;
                String error = null;
                try {
                    result = TabularImportService.importWorkbook(ws, configs,
                            (sheetIndex, sheetCount, tableName, sheetRows, totalRows) -> {
                                if (progress != null) {
                                    SwingUtilities.invokeLater(() -> {
                                        if (ws == workspace) {
                                            status("Importing sheet " + (sheetIndex + 1) + "/" + sheetCount
                                                    + " into \"" + tableName + "\": " + totalRows
                                                    + " row(s)");
                                            progress.onProgress(sheetIndex, sheetCount, tableName,
                                                    sheetRows, totalRows);
                                        }
                                    });
                                }
                            }, cancelled);
                } catch (Throwable e) {
                    error = messageOf(e);
                }
                final TabularImportService.WorkbookImportResult imported = result;
                final String failure = error;
                SwingUtilities.invokeLater(() -> {
                    setLifecycleBusy(false);
                    MainWindow current = window;
                    if (ws != workspace) {
                        if (failure != null) {
                            onError.accept(failure);
                        }
                        return;
                    }
                    if (current != null) {
                        current.refreshTabsAfterLifecycle();
                        current.refreshExplorer();
                        current.updateTitle();
                        current.updateActions();
                    }
                    if (failure != null) {
                        status(failure);
                        onError.accept(failure);
                    } else {
                        StringBuilder message = new StringBuilder("Imported ")
                                .append(imported.sheetCount()).append(" sheet(s), ")
                                .append(imported.totalRows()).append(" row(s)");
                        if (!imported.sheets().isEmpty()) {
                            message.append(": ");
                            for (int i = 0; i < imported.sheets().size(); i++) {
                                if (i > 0) {
                                    message.append(", ");
                                }
                                CsvImportService.ImportResult sheet = imported.sheets().get(i);
                                message.append(sheet.tableName()).append(" (").append(sheet.rowCount())
                                        .append(")");
                            }
                        }
                        status(message.toString());
                        if (onSuccess != null) {
                            onSuccess.accept(imported);
                        }
                        if (!imported.sheets().isEmpty()) {
                            openTable(new TableRef("PUBLIC", imported.sheets().get(0).tableName()));
                        }
                    }
                });
                return null;
            });
        } catch (RuntimeException e) {
            setLifecycleBusy(false);
            onError.accept(messageOf(e));
        }
    }

    /**
     * Reads and executes an H2 SQL script on the long-op executor. The final result
     * (including partial-state information on failure) is delivered on the EDT.
     */
    public void importSqlAsync(Path file, BooleanSupplier cancelled, LongConsumer progress,
                               Consumer<SqlImportService.ImportResult> onResult,
                               Consumer<String> onError) {
        if (lifecycleBusy.getAndSet(true)) {
            onError.accept("Another project operation is in progress");
            return;
        }
        closeResultTabsBeforeLifecycle();
        Workspace ws = workspace;
        setLifecycleBusy(true);
        status("Importing SQL script…");
        try {
            ws.submitLong(() -> {
                SqlImportService.ImportResult result = null;
                String error = null;
                try {
                    String script = SqlImportService.readScript(file);
                    result = SqlImportService.execute(ws, script, rows -> {
                        if (progress != null) {
                            SwingUtilities.invokeLater(() -> {
                                if (ws == workspace) {
                                    progress.accept(rows);
                                }
                            });
                        }
                    }, cancelled);
                } catch (Throwable e) {
                    error = messageOf(e);
                }
                final SqlImportService.ImportResult imported = result;
                final String failure = error;
                SwingUtilities.invokeLater(() -> {
                    setLifecycleBusy(false);
                    MainWindow current = window;
                    if (ws != workspace) {
                        if (failure != null) {
                            onError.accept(failure);
                        }
                        return;
                    }
                    if (failure != null) {
                        if (current != null) {
                            current.refreshTabsAfterLifecycle();
                            current.refreshExplorer();
                            current.updateTitle();
                            current.updateActions();
                        }
                        status(failure);
                        onError.accept(failure);
                        return;
                    }
                    if (imported.partialState()) {
                        sqlImportPartialStateBlocking = true;
                    }
                    String notice = null;
                    if (imported.recovery().changed()) {
                        net.weichware.jtable.storage.Workspace.SqlRecovery recovery = imported.recovery();
                        if (recovery.metadataRecreated() || recovery.recreatedWorkspace()) {
                            if (current != null) {
                                current.onWorkspaceReplaced();
                            }
                            notice = "Project workspace recovered after destructive SQL; "
                                    + (recovery.recreatedWorkspace() ? "database file recreated"
                                    : "internal metadata schema recreated")
                                    + "; file display defaults restored; views and saved diff definitions are gone";
                        } else if (current != null) {
                            current.closeResultTabs();
                            current.closeDiffTabsForLifecycle();
                            current.refreshTabsAfterLifecycle();
                        }
                    }
                    if (current != null && (imported.executedCount() > 0 || imported.recovery().changed())) {
                        current.refreshTabsAfterLifecycle();
                        current.refreshExplorer();
                        current.updateTitle();
                    }
                    if (imported.success()) {
                        status(notice != null ? notice
                                : "SQL script imported: " + imported.executedCount() + " statement(s)");
                    } else {
                        String message = "SQL import failed at statement " + imported.failedNumber()
                                + " (offset " + imported.failedOffset() + "): " + imported.errorMessage();
                        status(message);
                    }
                    if (current != null) {
                        current.updateActions();
                    }
                    if (notice != null) {
                        showNonModalError("Project workspace recovered", notice);
                    }
                    if (onResult != null) {
                        onResult.accept(imported);
                    }
                });
                return null;
            });
        } catch (RuntimeException e) {
            setLifecycleBusy(false);
            onError.accept(messageOf(e));
        }
    }

    /**
     * Async runner for diff setup/tab background work using the workspace serialized long-op
     * executor with cancellation handles, progress callbacks and EDT result delivery.
     */
    public net.weichware.jtable.diff.DiffSetupController.AsyncRunner diffAsyncRunner() {
        return (label, cancellation, task, progress, onSuccess, onError) -> {
            Workspace ws = workspace;
            java.util.concurrent.Future<?>[] future = new java.util.concurrent.Future<?>[1];
            try {
                future[0] = ws.submitLong(() -> {
                    try {
                        Object result = task.run(cancellation, rows -> {
                            if (progress != null) {
                                SwingUtilities.invokeLater(() -> {
                                    if (ws == workspace) {
                                        progress.accept(rows);
                                    }
                                });
                            }
                        });
                        SwingUtilities.invokeLater(() -> {
                            if (ws != workspace) {
                                if (result instanceof net.weichware.jtable.diff.DiffResultSession session) {
                                    session.dispose();
                                } else if (result instanceof AutoCloseable closeable) {
                                    try {
                                        closeable.close();
                                    } catch (Exception ignored) {
                                        // best effort
                                    }
                                }
                                return;
                            }
                            if (onSuccess != null) {
                                onSuccess.accept(result);
                            }
                        });
                    } catch (Throwable e) {
                        SwingUtilities.invokeLater(() -> {
                            if (ws == workspace && onError != null) {
                                onError.accept(e);
                            }
                        });
                    }
                    return null;
                });
            } catch (RuntimeException e) {
                if (onError != null) {
                    onError.accept(e);
                }
            }
            return () -> {
                cancellation.cancel();
                java.util.concurrent.Future<?> f = future[0];
                if (f != null) {
                    f.cancel(false);
                }
            };
        };
    }

    @FunctionalInterface
    public interface WorkspaceTask<T> {
        T run(Workspace workspace) throws Exception;
    }

    /** Failure delivered to schema-task callers with partial-workspace information. */
    public record SchemaTaskFailure(String message, boolean partialState) {
    }

    /**
     * Runs a schema-management task (table alter/rename/delete or index create/drop) on the
     * serialized long-op executor with EDT callbacks and lifecycle-busy guards.
     */
    public <T> void runSchemaTaskAsync(String busyMessage, WorkspaceTask<T> task,
                                       java.util.function.Consumer<T> onSuccess,
                                       Consumer<SchemaTaskFailure> onError) {
        if (lifecycleBusy.getAndSet(true)) {
            onError.accept(new SchemaTaskFailure("Another project operation is in progress", false));
            return;
        }
        Workspace ws = workspace;
        setLifecycleBusy(true);
        status(busyMessage == null ? "Working…" : busyMessage);
        try {
            ws.submitLong(() -> {
                T result = null;
                String error = null;
                boolean[] partialFailure = {false};
                try {
                    ws.cancelFetchesAndAwait();
                    result = task.run(ws);
                } catch (Throwable e) {
                    error = messageOf(e);
                    partialFailure[0] = schemaPartialState(e);
                }
                final T value = result;
                final String failure = error;
                final boolean partial = partialFailure[0];
                SwingUtilities.invokeLater(() -> {
                    setLifecycleBusy(false);
                    MainWindow current = window;
                    if (ws != workspace) {
                        if (failure != null) {
                            onError.accept(new SchemaTaskFailure(failure, partial));
                        }
                        return;
                    }
                    if (failure != null) {
                        if (current != null) {
                            current.onSchemaTaskFailed(partial);
                        }
                        status(failure);
                        onError.accept(new SchemaTaskFailure(failure, partial));
                        return;
                    }
                    if (current != null) {
                        current.refreshExplorer();
                        current.updateTitle();
                        current.updateActions();
                    }
                    String done = busyMessage == null ? "Done" : busyMessage;
                    if (done.endsWith("…")) {
                        done = done.substring(0, done.length() - 1).trim() + " completed";
                    }
                    status(done);
                    if (onSuccess != null) {
                        onSuccess.accept(value);
                    }
                });
                return null;
            });
        } catch (RuntimeException e) {
            setLifecycleBusy(false);
            onError.accept(new SchemaTaskFailure(messageOf(e), false));
        }
    }

    private static boolean schemaPartialState(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof TableAlterService.AlterException ae) {
                return ae.partialState();
            }
            if (current instanceof TableAdminService.TableAdminException tae) {
                return tae.partialState();
            }
            if (current instanceof IndexService.IndexException ie) {
                return ie.partialState();
            }
            current = current.getCause();
        }
        return false;
    }

    /** Runs a foreign-database import on the long-op executor with progress/cancel and EDT callbacks. */
    public void importForeignAsync(ConnectionProfile profile, char[] password, ForeignImportConfig config,
                                   BooleanSupplier cancelled, LongConsumer progress,
                                   Consumer<ForeignImportService.ImportResult> onResult,
                                   Consumer<String> onError) {
        if (lifecycleBusy.getAndSet(true)) {
            SecretStore.clear(password);
            onError.accept("Another project operation is in progress");
            return;
        }
        closeResultTabsBeforeLifecycle();
        Workspace ws = workspace;
        setLifecycleBusy(true);
        status("Importing from " + profile.name() + "…");
        try {
            ws.submitLong(() -> {
                ForeignImportService.ImportResult result = null;
                String error = null;
                try {
                    result = ForeignImportService.importTables(ws, jdbcConnections, profile, password, config,
                            (total, target) -> {
                                if (progress != null) {
                                    SwingUtilities.invokeLater(() -> {
                                        if (ws == workspace) {
                                            progress.accept(total);
                                        }
                                    });
                                }
                            }, cancelled);
                } catch (Throwable e) {
                    error = messageOf(e);
                }
                final ForeignImportService.ImportResult imported = result;
                final String failure = error;
                SwingUtilities.invokeLater(() -> {
                    setLifecycleBusy(false);
                    MainWindow current = window;
                    if (ws != workspace) {
                        if (failure != null) {
                            onError.accept(failure);
                        }
                        return;
                    }
                    if (current != null) {
                        current.refreshTabsAfterLifecycle();
                        current.refreshExplorer();
                        current.updateTitle();
                        current.updateActions();
                    }
                    if (failure != null) {
                        status(failure);
                        onError.accept(failure);
                        return;
                    }
                    if (imported.success()) {
                        status("Imported " + imported.totalRows() + " row(s) from " + profile.name());
                    } else if (imported.cancelled()) {
                        status("Import cancelled");
                    } else {
                        status(imported.errorMessage() == null ? "Foreign import failed" : imported.errorMessage());
                    }
                    if (current != null) {
                        current.updateTitle();
                    }
                    if (onResult != null) {
                        onResult.accept(imported);
                    }
                });
                return null;
            });
        } catch (RuntimeException e) {
            SecretStore.clear(password);
            setLifecycleBusy(false);
            onError.accept(messageOf(e));
        }
    }

    /** Discards/closes the workspace and exits after persisting UI state. */
    public void shutdownAndExit() {
        MainWindow current = window;
        if (current != null) {
            current.saveUiState();
        }
        closeResultTabsBeforeLifecycle();
        Workspace ws = workspace;
        lifecycleBusy.set(true);
        Runnable finish = () -> {
            if (current != null) {
                current.dispose();
            }
            System.exit(0);
        };
        try {
            // Queue close behind any already-submitted long operations (edit writes, save,
            // import) on the serialized executor instead of racing them from a new thread.
            ws.submitLong(() -> {
                try {
                    ws.close();
                } catch (RuntimeException e) {
                    LOG.warn("Workspace close reported: {}", e.getMessage());
                } finally {
                    SwingUtilities.invokeLater(finish);
                }
                return null;
            });
        } catch (RuntimeException e) {
            Thread closer = new Thread(() -> {
                try {
                    ws.close();
                } catch (RuntimeException closeFailure) {
                    LOG.warn("Workspace close reported: {}", closeFailure.getMessage());
                } finally {
                    SwingUtilities.invokeLater(finish);
                }
            }, "jt-shutdown");
            closer.setDaemon(false);
            closer.start();
        }
    }

    private void closeResultTabsBeforeLifecycle() {
        MainWindow current = window;
        if (current == null) {
            return;
        }
        if (SwingUtilities.isEventDispatchThread()) {
            current.closeResultTabs();
            current.closeDiffTabsForLifecycle();
        } else {
            SwingUtilities.invokeLater(() -> {
                current.closeResultTabs();
                current.closeDiffTabsForLifecycle();
            });
        }
    }

    private static void closeOldWorkspace(Workspace workspace) {
        if (workspace == null) {
            return;
        }
        try {
            workspace.close();
        } catch (RuntimeException e) {
            LOG.debug("Old workspace close reported: {}", e.getMessage());
        }
    }

    /** Convenience for opening a file chooser result while preserving the old project on error. */
    public void openProjectFromUi(Path file) {
        openProjectAsync(file, null, error -> {
            MainWindow current = window;
            if (current != null) {
                current.showNonModalError("Could not open project", error);
            }
        });
    }

    public static String messageOf(Throwable error) {
        Throwable current = error;
        while (current instanceof StorageException && current.getCause() != null
                && (current.getMessage() == null || current.getMessage().isBlank())) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }
}
