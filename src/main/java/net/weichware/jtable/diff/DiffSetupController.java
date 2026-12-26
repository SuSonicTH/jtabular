package net.weichware.jtable.diff;

import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.pivot.ResolvedSource;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

/**
 * Headless setup state machine: source resolution, column rules, validation, presets, saved
 * definition identity/modified state and the prepare/key-fallback/complete ownership handoff.
 */
public final class DiffSetupController implements AutoCloseable {

    public interface AsyncRunner {
        Handle submit(String label, DiffCancellation cancellation, Task task, LongConsumer progress,
                      Consumer<Object> onSuccess, Consumer<Throwable> onError);
    }

    public interface Handle {
        void cancel();
    }

    @FunctionalInterface
    public interface Task {
        Object run(DiffCancellation cancel, LongConsumer progress) throws Exception;
    }

    public interface Listener {
        default void onStateChanged() {
        }

        default void onKeyProblem(DiffKeyProblem problem) {
        }

        default void onResultReady(DiffResultSession result) {
        }

        default void onError(String message) {
        }

        default void onCancelled() {
        }

        default void onDefinitionsChanged() {
        }

        default void onDefinitionRenamed(TableRef tableA, String oldName, String newName) {
        }

        default void onDefinitionDeleted(TableRef tableA, String name) {
        }

        default void onRedefineKeyRequested() {
        }
    }

    public static final class RequiresOverwriteException extends RuntimeException {
        public RequiresOverwriteException(String message) {
            super(message);
        }
    }

    private record Identity(TableRef tableA, String name, DiffConfig savedSnapshot) {
    }

    private final Workspace workspace;
    private final SettingsStore settingsStore;
    private final AsyncRunner runner;
    private Listener listener = new Listener() {
    };

    private DiffConfig config;
    private TableMeta metaA;
    private TableMeta metaB;
    private String sourceError;
    private String definitionName = "";
    private Identity loaded;
    private List<String> warnings = new ArrayList<>();
    private String validationError;
    private boolean busy;
    private boolean closed;
    private long operationSeq;
    private Handle activeHandle;
    private DiffCancellation activeCancel;
    private PreparedDiff prepared;
    private DiffKeyProblem keyProblem;

    public DiffSetupController(Workspace workspace, SettingsStore settingsStore, AsyncRunner runner) {
        this.workspace = Objects.requireNonNull(workspace, "workspace");
        this.settingsStore = settingsStore;
        this.runner = Objects.requireNonNull(runner, "runner");
    }

    public void setListener(Listener listener) {
        this.listener = listener == null ? new Listener() {
        } : listener;
    }

    public void startNew(DiffSource sourceA, DiffSource sourceB) {
        supersedeActiveWork();
        loaded = null;
        definitionName = "";
        warnings = new ArrayList<>();
        keyProblem = null;
        List<DiffColumnRule> rules = List.of();
        DiffConfig base = new DiffConfig(sourceA, sourceB, rules, DiffKeyResolution.REQUIRE_UNIQUE,
                DiffConfig.CURRENT_VERSION);
        this.config = base;
        resolveMetasAndDefaultRules(base, false);
        notifyState();
    }

    public void loadDefinition(TableRef tableA, String name) {
        if (busy) {
            throw new IllegalStateException("Cannot load a definition while a comparison is in progress");
        }
        DiffDefinition definition = workspace.withConnection(c -> DiffDefinitionRepository.find(c, tableA, name));
        if (definition == null) {
            throw new IllegalArgumentException("Diff definition \"" + name + "\" no longer exists for "
                    + (tableA == null ? "this project" : tableA.displayName()));
        }
        loadDefinition(definition);
    }

    public void loadDefinition(DiffDefinition definition) {
        if (busy) {
            throw new IllegalStateException("Cannot load a definition while a comparison is in progress");
        }
        supersedeActiveWork();
        this.definitionName = definition.name();
        this.loaded = new Identity(definition.tableA(), definition.name(), definition.config());
        this.warnings = new ArrayList<>();
        this.keyProblem = null;
        this.config = definition.config();
        resolveMetasAndDefaultRules(definition.config(), true);
        notifyState();
    }

    private void resolveMetasAndDefaultRules(DiffConfig base, boolean loadSavedRules) {
        sourceError = null;
        metaA = null;
        metaB = null;
        if (base == null || base.sourceA() == null || base.sourceB() == null) {
            sourceError = "Both Table A and Table B are required";
            return;
        }
        try {
            ResolvedSource a = resolveSource(base.sourceA());
            ResolvedSource b = resolveSource(base.sourceB());
            metaA = a.meta();
            metaB = b.meta();
        } catch (RuntimeException e) {
            sourceError = messageOf(e);
            return;
        }
        if (loadSavedRules) {
            DiffConfig loaded = DiffColumnMatcher.loadDefinition(base, metaA, metaB);
            List<DiffColumnRule> canonical = new ArrayList<>(loaded.rules().size());
            for (DiffColumnRule rule : loaded.rules()) {
                canonical.add(canonicalizeUnmatched(rule));
            }
            config = new DiffConfig(loaded.sourceA(), loaded.sourceB(), canonical,
                    loaded.keyResolution(), loaded.version());
        } else {
            List<DiffColumnRule> rules = DiffColumnMatcher.preselectKeys(metaA, metaB,
                    DiffColumnMatcher.autoMatch(metaA, metaB));
            config = new DiffConfig(base.sourceA(), base.sourceB(), rules, DiffKeyResolution.REQUIRE_UNIQUE,
                    DiffConfig.CURRENT_VERSION);
        }
    }

    private ResolvedSource resolveSource(DiffSource source) {
        return workspace.withConnection(connection ->
                ResolvedSource.resolve(connection, workspace, source.table(), source.viewName()));
    }

    private static String messageOf(Throwable error) {
        String message = error == null ? null : error.getMessage();
        return message == null || message.isBlank() ? String.valueOf(error) : message;
    }

    public DiffConfig config() {
        return config;
    }

    public TableMeta metaA() {
        return metaA;
    }

    public TableMeta metaB() {
        return metaB;
    }

    public String sourceError() {
        return sourceError;
    }

    public String definitionName() {
        return definitionName;
    }

    public void setDefinitionName(String name) {
        this.definitionName = name == null ? "" : name;
        notifyState();
    }

    public boolean isDraft() {
        return loaded == null;
    }

    public boolean isModified() {
        return loaded != null && config != null && !config.sameStructure(loaded.savedSnapshot());
    }

    public boolean loadedTableAChanged() {
        return loaded != null && config != null
                && !sameTable(config.sourceA().table(), loaded.tableA());
    }

    public TableRef loadedTableA() {
        return loaded == null ? null : loaded.tableA();
    }

    public String loadedName() {
        return loaded == null ? null : loaded.name();
    }

    public String title() {
        if (loaded != null) {
            return "Diff: " + loaded.name() + (isModified() ? " *" : "");
        }
        if (config != null && config.sourceA() != null && config.sourceB() != null) {
            return "Diff: " + config.sourceA().displayName() + " vs " + config.sourceB().displayName();
        }
        return "Diff";
    }

    public String tooltip() {
        if (config == null || config.sourceA() == null || config.sourceB() == null) {
            return "Table diff";
        }
        return config.sourceA().displayName() + " vs " + config.sourceB().displayName();
    }

    public List<String> warnings() {
        return List.copyOf(warnings);
    }

    public void clearWarnings() {
        warnings = new ArrayList<>();
    }

    public boolean isBusy() {
        return busy;
    }

    public PreparedDiff prepared() {
        return prepared;
    }

    public DiffKeyProblem keyProblem() {
        return keyProblem;
    }

    public String validationError() {
        return validationError;
    }

    public List<String> unresolvedDescriptions() {
        List<String> result = new ArrayList<>();
        if (sourceError != null) {
            result.add(sourceError);
        }
        if (config != null) {
            if (metaA != null && metaB != null) {
                result.addAll(DiffConfigValidator.unresolvedRules(config, metaA, metaB));
            } else if (config.sourceA() != null && config.sourceB() != null) {
                result.add("A source is missing or unreadable");
            }
        }
        return result;
    }

    public boolean isResolved() {
        return sourceError == null && metaA != null && metaB != null && unresolvedDescriptions().isEmpty();
    }

    /** Validates the current configuration; returns a user-facing error or null. */
    public String validate() {
        validationError = computeValidationError();
        return validationError;
    }

    private String computeValidationError() {
        if (config == null || config.sourceA() == null || config.sourceB() == null) {
            return "Both Table A and Table B are required";
        }
        if (sourceError != null) {
            return sourceError;
        }
        List<String> unresolved = unresolvedDescriptions();
        if (!unresolved.isEmpty()) {
            return "Unresolved columns: " + String.join("; ", unresolved);
        }
        try {
            DiffConfigValidator.normalize(config);
        } catch (RuntimeException e) {
            return messageOf(e);
        }
        return null;
    }

    public boolean canCompare() {
        return !busy && !closed && validate() == null;
    }

    public boolean canSave() {
        if (busy || closed || validate() != null) {
            return false;
        }
        if (loaded != null) {
            return !loadedTableAChanged();
        }
        return DiffDefinition.validateName(definitionName) == null;
    }

    public boolean canSaveAs() {
        return !busy && !closed && validate() == null
                && DiffDefinition.validateName(definitionName) == null;
    }

    public boolean canUseAllComparedColumns() {
        if (config == null) {
            return false;
        }
        for (DiffColumnRule rule : config.rules()) {
            if (rule.mapped() && rule.important()) {
                return true;
            }
        }
        return false;
    }


    /** Snapshot of definition identity and configuration transferred to a diff tab. */
    public record TabState(TableRef anchor, String name, DiffConfig savedSnapshot, DiffConfig config) {
    }

    public TabState tabState() {
        return new TabState(loaded != null ? loaded.tableA() : config.sourceA().table(),
                loaded != null ? loaded.name() : definitionName.trim(), loaded != null ? loaded.savedSnapshot() : null,
                config);
    }

    /** Restores a controller from an existing tab's current config/definition identity (Configure). */
    public void restoreFromTab(TabState state) {
        closePreparedAsync();
        definitionName = state.name() == null ? "" : state.name();
        loaded = state.savedSnapshot() == null ? null
                : new Identity(state.anchor(), definitionName, state.savedSnapshot());
        warnings = new ArrayList<>();
        keyProblem = null;
        this.config = state.config();
        resolveMetasAndDefaultRules(state.config(), true);
        notifyState();
    }

    // ---- sources and rules ----

    public List<TableRef> listTables() {
        return workspace.withConnection(connection -> {
            try {
                return net.weichware.jtable.model.SchemaIntrospector.listTables(connection);
            } catch (java.sql.SQLException e) {
                throw new StorageException("Could not list tables: " + e.getMessage(), e);
            }
        });
    }

    public Map<TableRef, List<net.weichware.jtable.views.ViewDefinition>> viewsByTable() {
        return workspace.withConnection(connection -> {
            try {
                return net.weichware.jtable.views.ViewRepository.listByTable(connection);
            } catch (java.sql.SQLException e) {
                throw new StorageException("Could not list views: " + e.getMessage(), e);
            }
        });
    }

    public List<DiffSource> availableSources() {
        List<DiffSource> result = new ArrayList<>();
        Map<TableRef, List<net.weichware.jtable.views.ViewDefinition>> views = viewsByTable();
        for (TableRef table : listTables()) {
            result.add(DiffSource.table(table));
            for (net.weichware.jtable.views.ViewDefinition view : views.getOrDefault(table, List.of())) {
                result.add(DiffSource.view(table, view.name()));
            }
        }
        return List.copyOf(result);
    }

    public void setSources(DiffSource sourceA, DiffSource sourceB) {
        if (busy) {
            return;
        }
        supersedeActiveWork();
        DiffConfig base = new DiffConfig(sourceA, sourceB, List.of(), DiffKeyResolution.REQUIRE_UNIQUE,
                DiffConfig.CURRENT_VERSION);
        warnings = new ArrayList<>();
        keyProblem = null;
        resolveMetasAndDefaultRules(base, false);
        notifyState();
    }

    public void autoMatch() {
        if (busy) {
            return;
        }
        supersedeActiveWork();
        if (metaA == null || metaB == null || config == null) {
            return;
        }
        List<DiffColumnRule> rules = DiffColumnMatcher.preselectKeys(metaA, metaB,
                DiffColumnMatcher.autoMatch(metaA, metaB));
        config = new DiffConfig(config.sourceA(), config.sourceB(), rules,
                DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION);
        warnings = new ArrayList<>();
        notifyState();
    }

    public void setIgnored(int index, boolean value) {
        updateRule(index, rule -> rule.withIgnored(value));
    }

    public void setUnimportant(int index, boolean value) {
        updateRule(index, rule -> rule.withUnimportant(value));
    }

    public void setKey(int index, boolean value) {
        updateRule(index, rule -> rule.withKey(value));
    }

    public void setMode(int index, DiffMatchMode mode) {
        updateRule(index, rule -> rule.withMode(mode));
    }

    public void setAbsoluteTolerance(int index, BigDecimal value) {
        if (value != null && value.signum() < 0) {
            throw new IllegalArgumentException("Absolute tolerance cannot be negative");
        }
        updateRule(index, rule -> {
            if (value != null && value.signum() != 0 && !rule.mode().numericTolerance()) {
                throw new IllegalArgumentException("Tolerance is only allowed with numeric tolerance mode");
            }
            return rule.withAbsoluteTolerance(value);
        });
    }

    public void setRelativeTolerance(int index, BigDecimal value) {
        if (value != null && value.signum() < 0) {
            throw new IllegalArgumentException("Relative tolerance cannot be negative");
        }
        updateRule(index, rule -> {
            if (value != null && value.signum() != 0 && !rule.mode().numericTolerance()) {
                throw new IllegalArgumentException("Tolerance is only allowed with numeric tolerance mode");
            }
            return rule.withRelativeTolerance(value);
        });
    }

    public void setBlankEqualsNull(int index, boolean value) {
        updateRule(index, rule -> rule.withBlankEqualsNull(value));
    }

    public void remapBColumn(int index, String columnB) {
        updateRules(DiffConfigValidator.remapBColumn(config.rules(), index, columnB));
    }

    public void removeRule(int index) {
        if (index < 0 || index >= config.rules().size()) {
            return;
        }
        List<DiffColumnRule> rules = new ArrayList<>(config.rules());
        rules.remove(index);
        updateRules(rules);
    }

    private void updateRule(int index, java.util.function.UnaryOperator<DiffColumnRule> change) {
        if (config == null || index < 0 || index >= config.rules().size()) {
            return;
        }
        List<DiffColumnRule> rules = new ArrayList<>(config.rules());
        rules.set(index, canonicalizeUnmatched(change.apply(rules.get(index))));
        updateRules(rules);
    }

    private void updateRules(List<DiffColumnRule> rules) {
        List<DiffColumnRule> canonical = new ArrayList<>(rules.size());
        for (DiffColumnRule rule : rules) {
            canonical.add(canonicalizeUnmatched(rule));
        }
        config = new DiffConfig(config.sourceA(), config.sourceB(), canonical, config.keyResolution(),
                config.version());
        notifyState();
    }

    private static DiffColumnRule canonicalizeUnmatched(DiffColumnRule rule) {
        if (rule.mapped()) {
            return rule;
        }
        return new DiffColumnRule(rule.columnA(), rule.columnB(), rule.ignored(), rule.unimportant(), false,
                DiffMatchMode.EXACT, BigDecimal.ZERO, BigDecimal.ZERO, false, rule.newColumn());
    }

    // ---- definitions ----

    public List<DiffDefinition> listDefinitions(TableRef tableA) {
        return workspace.withConnection(c -> DiffDefinitionRepository.listByTableALenient(c, tableA, warning -> {
        }));
    }

    public List<DiffDefinition> listAllDefinitions() {
        return workspace.withConnection(c -> DiffDefinitionRepository.listAllLenient(c, warning -> {
        }));
    }

    public boolean definitionNameInUse(TableRef tableA, String name) {
        return workspace.withConnection(c -> DiffDefinitionRepository.exists(c, tableA, name));
    }

    /**
     * Saves a loaded definition (or a named draft via Save As). Returns false when nothing can
     * be saved. Throws {@link RequiresOverwriteException} when an overwrite confirmation is
     * needed for Save As.
     */
    public boolean saveCurrent(boolean overwrite) {
        if (busy || closed) {
            return false;
        }
        String error = validate();
        if (error != null) {
            lastError(error);
            return false;
        }
        if (loaded != null && !loadedTableAChanged()) {
            DiffConfig normalized = DiffConfigValidator.normalize(config);
            workspace.withConnection(c -> {
                boolean autoCommit = c.getAutoCommit();
                c.setAutoCommit(false);
                try {
                    DiffDefinition existing = DiffDefinitionRepository.find(c, loaded.tableA(), loaded.name());
                    if (existing == null) {
                        throw new IllegalArgumentException("Diff definition \"" + loaded.name()
                                + "\" no longer exists; use Save As");
                    }
                    DiffDefinition saved = new DiffDefinition(loaded.tableA(), existing.name(), normalized);
                    DiffDefinitionRepository.save(c, saved);
                    c.commit();
                    loaded = new Identity(loaded.tableA(), existing.name(), normalized);
                    definitionName = existing.name();
                } catch (Exception e) {
                    try {
                        c.rollback();
                    } catch (Exception ignored) {
                        // best effort
                    }
                    throw e instanceof RuntimeException re ? re
                            : new StorageException("Could not save diff definition: " + e.getMessage(), e);
                } finally {
                    try {
                        c.setAutoCommit(autoCommit);
                    } catch (Exception ignored) {
                        // best effort
                    }
                }
                return null;
            });
            workspace.markDirty();
            workspace.bumpGeneration();
            listener.onDefinitionsChanged();
            notifyState();
            return true;
        }
        return saveAs(definitionName, overwrite);
    }

    public boolean saveAs(String rawName, boolean overwrite) {
        if (busy || closed) {
            return false;
        }
        String nameError = DiffDefinition.validateName(rawName);
        if (nameError != null) {
            lastError(nameError);
            return false;
        }
        String error = validate();
        if (error != null) {
            lastError(error);
            return false;
        }
        String name = rawName.trim();
        TableRef anchor = config.sourceA().table();
        DiffConfig normalized = DiffConfigValidator.normalize(config);
        boolean[] saved = {false};
        try {
            workspace.withConnection(c -> {
                boolean autoCommit = c.getAutoCommit();
                c.setAutoCommit(false);
                try {
                    DiffDefinition existing = DiffDefinitionRepository.find(c, anchor, name);
                    boolean sameIdentity = loaded != null && sameTable(loaded.tableA(), anchor)
                            && loaded.name().equalsIgnoreCase(name) && existing != null;
                    if (existing != null && !overwrite && !sameIdentity) {
                        throw new RequiresOverwriteException("A diff definition named \"" + existing.name()
                                + "\" already exists for " + anchor.displayName());
                    }
                    String finalName = existing != null ? existing.name() : name;
                    DiffDefinition definition = new DiffDefinition(anchor, finalName, normalized);
                    DiffDefinitionRepository.save(c, definition);
                    c.commit();
                    loaded = new Identity(anchor, finalName, normalized);
                    definitionName = finalName;
                    saved[0] = true;
                } catch (Exception e) {
                    try {
                        c.rollback();
                    } catch (Exception ignored) {
                        // best effort
                    }
                    throw e instanceof RuntimeException re ? re
                            : new StorageException("Could not save diff definition: " + e.getMessage(), e);
                } finally {
                    try {
                        c.setAutoCommit(autoCommit);
                    } catch (Exception ignored) {
                        // best effort
                    }
                }
                return null;
            });
        } catch (RequiresOverwriteException e) {
            throw e;
        }
        if (saved[0]) {
            workspace.markDirty();
            workspace.bumpGeneration();
            listener.onDefinitionsChanged();
            notifyState();
        }
        return saved[0];
    }

    public boolean renameLoadedDefinition(String rawName) {
        if (busy || closed || loaded == null) {
            return false;
        }
        String nameError = DiffDefinition.validateName(rawName);
        if (nameError != null) {
            lastError(nameError);
            return false;
        }
        String oldName = loaded.name();
        TableRef tableA = loaded.tableA();
        renameDefinition(tableA, oldName, rawName.trim());
        loaded = new Identity(tableA, rawName.trim(), loaded.savedSnapshot());
        definitionName = rawName.trim();
        notifyState();
        return true;
    }

    public void renameDefinition(TableRef tableA, String oldName, String newName) {
        if (busy) {
            throw new IllegalStateException("Cannot rename a definition while a comparison is in progress");
        }
        String nameError = DiffDefinition.validateName(newName);
        if (nameError != null) {
            throw new IllegalArgumentException(nameError);
        }
        String normalizedNew = newName.trim();
        DiffDefinitionRepository.rename(workspace, tableA, oldName, normalizedNew);
        listener.onDefinitionRenamed(tableA, oldName, normalizedNew);
        listener.onDefinitionsChanged();
    }

    public void deleteDefinition(TableRef tableA, String name) {
        if (busy) {
            throw new IllegalStateException("Cannot delete a definition while a comparison is in progress");
        }
        DiffDefinitionRepository.delete(workspace, tableA, name);
        if (loaded != null && sameTable(loaded.tableA(), tableA)
                && loaded.name().equalsIgnoreCase(name)) {
            loaded = null;
        }
        listener.onDefinitionDeleted(tableA, name);
        listener.onDefinitionsChanged();
        notifyState();
    }

    public boolean deleteLoadedDefinition() {
        if (busy || closed || loaded == null) {
            return false;
        }
        deleteDefinition(loaded.tableA(), loaded.name());
        loaded = null;
        notifyState();
        return true;
    }

    // ---- global presets ----

    public List<DiffPreset> listPresets() {
        return DiffSettingsStore.listPresets(settingsStore);
    }

    public ApplyOutcome applyPreset(String name) {
        if (busy || config == null || metaA == null || metaB == null) {
            return new ApplyOutcome(false, List.of("Both sources must be resolved before applying a preset"));
        }
        Optional<DiffPreset> preset = DiffSettingsStore.findPreset(settingsStore, name);
        if (preset.isEmpty()) {
            return new ApplyOutcome(false, List.of("Diff preset \"" + name + "\" was not found"));
        }
        try {
            DiffSettingsStore.ApplyResult result = DiffSettingsStore.apply(config, preset.get(), metaA, metaB);
            closePreparedAsync();
            config = result.config();
            warnings = new ArrayList<>(result.warnings());
            keyProblem = null;
            notifyState();
            return new ApplyOutcome(true, result.warnings());
        } catch (RuntimeException e) {
            return new ApplyOutcome(false, List.of(messageOf(e)));
        }
    }

    public record ApplyOutcome(boolean applied, List<String> warnings) {
    }

    public boolean savePreset(String rawName, boolean overwrite) {
        if (settingsStore == null || config == null) {
            return false;
        }
        try {
            String name = net.weichware.jtable.io.ImportSettingNames.validate(rawName);
            Optional<DiffPreset> existing = DiffSettingsStore.findPreset(settingsStore, name);
            if (existing.isPresent() && !overwrite) {
                throw new RequiresOverwriteException("A diff preset named \"" + existing.get().name()
                        + "\" already exists");
            }
            DiffPreset preset = DiffPreset.fromRules(name, config.rules());
            DiffSettingsStore.savePreset(settingsStore, preset);
            notifyState();
            return true;
        } catch (RequiresOverwriteException e) {
            throw e;
        } catch (RuntimeException e) {
            lastError(messageOf(e));
            return false;
        }
    }

    public void deletePreset(String name) {
        DiffSettingsStore.deletePreset(settingsStore, name);
        notifyState();
    }

    // ---- prepare / key fallback / complete ----

    public void startCompare() {
        if (busy || closed) {
            return;
        }
        String error = validate();
        if (error != null) {
            lastError(error);
            return;
        }
        closePreparedAsync();
        DiffConfig snapshot = DiffConfigValidator.normalize(config);
        long seq = ++operationSeq;
        busy = true;
        keyProblem = null;
        activeCancel = new DiffCancellation();
        DiffCancellation cancel = activeCancel;
        notifyState();
        activeHandle = runner.submit("Preparing table diff…", cancel,
                (taskCancel, progress) -> DiffEngine.stage(workspace, snapshot, taskCancel, progress),
                null,
                result -> {
                    if (seq != operationSeq || closed) {
                        closeAsync((PreparedDiff) result);
                        return;
                    }
                    PreparedDiff staged = (PreparedDiff) result;
                    if (staged.keyProblem() != null) {
                        prepared = staged;
                        keyProblem = staged.keyProblem();
                        busy = false;
                        activeHandle = null;
                        activeCancel = null;
                        listener.onStateChanged();
                        listener.onKeyProblem(keyProblem);
                        return;
                    }
                    prepared = staged;
                    completePrepared(staged);
                },
                failure -> {
                    if (seq != operationSeq || closed) {
                        return;
                    }
                    busy = false;
                    activeHandle = null;
                    activeCancel = null;
                    if (failure instanceof java.util.concurrent.CancellationException
                            || cancel.isCancelled()) {
                        listener.onCancelled();
                    } else {
                        lastError(messageOf(failure));
                    }
                });
    }

    private void completePrepared(PreparedDiff staged) {
        long seq = ++operationSeq;
        busy = true;
        keyProblem = null;
        activeCancel = new DiffCancellation();
        DiffCancellation cancel = activeCancel;
        notifyState();
        activeHandle = runner.submit("Comparing rows…", cancel,
                (taskCancel, progress) -> staged.complete(taskCancel, progress),
                null,
                result -> {
                    if (seq != operationSeq || closed) {
                        ((DiffResultSession) result).dispose();
                        return;
                    }
                    prepared = null;
                    busy = false;
                    activeHandle = null;
                    activeCancel = null;
                    listener.onResultReady((DiffResultSession) result);
                },
                failure -> {
                    if (prepared == staged) {
                        prepared = null;
                    }
                    closeAsync(staged);
                    if (seq != operationSeq || closed) {
                        return;
                    }
                    busy = false;
                    activeHandle = null;
                    activeCancel = null;
                    if (failure instanceof java.util.concurrent.CancellationException
                            || cancel.isCancelled()) {
                        listener.onCancelled();
                    } else {
                        lastError(messageOf(failure));
                    }
                });
    }

    public void pairDuplicatesByOrder() {
        if (prepared == null || keyProblem == null || busy || closed) {
            return;
        }
        applyKeyResolution(DiffKeyResolution.PAIR_DUPLICATES_BY_ORDER);
    }

    public void useAllComparedColumns() {
        if (prepared == null || keyProblem == null || busy || closed) {
            return;
        }
        if (!canUseAllComparedColumns()) {
            lastError("No important mapped column pair is available to use as a key");
            return;
        }
        applyKeyResolution(DiffKeyResolution.ALL_COMPARED_COLUMNS);
    }

    private void applyKeyResolution(DiffKeyResolution resolution) {
        PreparedDiff staged = prepared;
        DiffConfig next = staged.config().withKeyResolution(resolution);
        long seq = ++operationSeq;
        busy = true;
        keyProblem = null;
        activeCancel = new DiffCancellation();
        DiffCancellation cancel = activeCancel;
        notifyState();
        activeHandle = runner.submit("Updating diff keys…", cancel,
                (taskCancel, progress) -> staged.recomputeKeys(next, taskCancel),
                null,
                result -> {
                    if (seq != operationSeq || closed) {
                        return;
                    }
                    DiffKeyProblem problem = (DiffKeyProblem) result;
                    if (problem != null) {
                        keyProblem = problem;
                        busy = false;
                        activeHandle = null;
                        activeCancel = null;
                        listener.onStateChanged();
                        listener.onKeyProblem(problem);
                        return;
                    }
                    config = staged.config();
                    prepared = staged;
                    completePrepared(staged);
                },
                failure -> {
                    if (staged == prepared) {
                        prepared = null;
                    }
                    closeAsync(staged);
                    if (seq != operationSeq || closed) {
                        return;
                    }
                    busy = false;
                    activeHandle = null;
                    activeCancel = null;
                    if (failure instanceof java.util.concurrent.CancellationException
                            || cancel.isCancelled()) {
                        listener.onCancelled();
                    } else {
                        lastError(messageOf(failure));
                    }
                });
    }

    public void cancelKeyPrompt() {
        supersedeActiveWork();
        keyProblem = null;
        busy = false;
        listener.onCancelled();
        notifyState();
    }

    private void supersedeActiveWork() {
        operationSeq++;
        Handle handle = activeHandle;
        activeHandle = null;
        if (handle != null) {
            handle.cancel();
        }
        DiffCancellation cancel = activeCancel;
        activeCancel = null;
        if (cancel != null) {
            cancel.cancel();
        }
        busy = false;
        closePreparedAsync();
    }

    public void redefineKeys() {
        supersedeActiveWork();
        keyProblem = null;
        busy = false;
        listener.onRedefineKeyRequested();
    }

    public void cancelOperation() {
        operationSeq++;
        Handle handle = activeHandle;
        activeHandle = null;
        DiffCancellation cancel = activeCancel;
        activeCancel = null;
        if (handle != null) {
            handle.cancel();
        }
        if (cancel != null) {
            cancel.cancel();
        }
        boolean wasBusy = busy;
        busy = false;
        if (prepared != null) {
            closePreparedAsync();
        }
        if (wasBusy) {
            listener.onCancelled();
        }
        notifyState();
    }

    private void closePreparedAsync() {
        PreparedDiff current = prepared;
        prepared = null;
        keyProblem = null;
        if (current != null) {
            closeAsync(current);
        }
    }

    private void closeAsync(PreparedDiff toClose) {
        if (toClose == null || toClose.isClosed()) {
            return;
        }
        try {
            DiffCancellation cancel = new DiffCancellation();
            runner.submit("Closing diff session…", cancel, (taskCancel, progress) -> {
                toClose.close();
                return null;
            }, null, result -> {
            }, failure -> {
                if (toClose != null) {
                    toClose.close();
                }
            });
        } catch (RuntimeException e) {
            Thread thread = new Thread(toClose::close, "jt-diff-close");
            thread.setDaemon(true);
            thread.start();
        }
    }

    private void lastError(String message) {
        validationError = message;
        listener.onError(message);
        notifyState();
    }

    private void notifyState() {
        listener.onStateChanged();
    }

    private static boolean sameTable(TableRef a, TableRef b) {
        return a != null && b != null && a.schema().equalsIgnoreCase(b.schema())
                && a.name().equalsIgnoreCase(b.name());
    }

    @Override
    public void close() {
        closed = true;
        operationSeq++;
        Handle handle = activeHandle;
        activeHandle = null;
        if (handle != null) {
            handle.cancel();
        }
        DiffCancellation cancel = activeCancel;
        activeCancel = null;
        if (cancel != null) {
            cancel.cancel();
        }
        busy = false;
        closePreparedAsync();
    }
}
