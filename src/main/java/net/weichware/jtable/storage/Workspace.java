package net.weichware.jtable.storage;

import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.config.GlobalSettings;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.model.SchemaIntrospector;
import net.weichware.jtable.model.StyleRule;
import net.weichware.jtable.model.StyleRuleValidator;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.stream.Stream;

/**
 * Owns one project's working-copy database and its lifecycle: in-memory new projects,
 * promotion to a file workspace, opening a copy of a {@code .jtab} file, Save/Save As,
 * discard/cleanup, sidecar target locks, free-space checks and dirty/generation tracking.
 *
 * <p>Connections are never shared between threads: short-lived operations use
 * {@link #withConnection(SqlFunction)} and long-lived materializations use
 * {@link #openSession()} which is tracked and closed on lifecycle operations.</p>
 */
public final class Workspace implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(Workspace.class);
    private static final AtomicInteger FETCH_THREAD_SEQ = new AtomicInteger();
    private static final AtomicInteger LONGOP_THREAD_SEQ = new AtomicInteger();
    private static final AtomicInteger SESSION_SEQ = new AtomicInteger();

    public record SaveResult(Path target, long generation) {
    }

    @FunctionalInterface
    public interface SqlFunction<T> {
        T apply(Connection connection) throws SQLException;
    }

    private final ConfigLocator config;
    private final SettingsStore settingsStore;
    private final StorageOperations ops;
    private final ReentrantReadWriteLock lifecycleLock = new ReentrantReadWriteLock();

    private final ExecutorService fetcherPool;
    private final ExecutorService longOpPool;
    private final java.util.Set<Future<?>> fetchFutures = ConcurrentHashMap.newKeySet();
    private final java.util.Set<Session> sessions = ConcurrentHashMap.newKeySet();
    private final AtomicLong generation = new AtomicLong();

    private Path workspaceDir;
    private Path workspaceFile;
    private String dbUrl;
    private boolean memory;
    private WorkspaceLock appLock;
    private Path targetFile;
    private SidecarLock targetLock;
    private volatile boolean dirty;
    private volatile boolean closed;
    private volatile Map<String, String> rememberedSnapshot = Map.of();
    private volatile List<StyleRule> rememberedDefaultRules = List.of();

    private Workspace(ConfigLocator config,
                      SettingsStore settingsStore,
                      StorageOperations ops,
                      Path workspaceDir,
                      Path workspaceFile,
                      String dbUrl,
                      boolean memory,
                      WorkspaceLock appLock) {
        this.config = config;
        this.settingsStore = settingsStore;
        this.ops = ops == null ? StorageOperations.defaults() : ops;
        this.workspaceDir = workspaceDir;
        this.workspaceFile = workspaceFile;
        this.dbUrl = dbUrl;
        this.memory = memory;
        this.appLock = appLock;
        ThreadFactory fetchFactory = r -> {
            Thread t = new Thread(r, "jt-fetch-" + FETCH_THREAD_SEQ.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
        this.fetcherPool = Executors.newFixedThreadPool(4, fetchFactory);
        ThreadFactory longFactory = r -> {
            Thread t = new Thread(r, "jt-longop-" + LONGOP_THREAD_SEQ.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
        this.longOpPool = Executors.newSingleThreadExecutor(longFactory);
    }

    /** Creates a new in-memory project workspace and initializes metadata + snapshot. */
    public static Workspace createInMemory(ConfigLocator config, SettingsStore settingsStore) {
        return createInMemory(config, settingsStore, StorageOperations.defaults());
    }

    /** Creates an in-memory workspace using already-loaded global defaults/rules. */
    public static Workspace createInMemory(ConfigLocator config, SettingsStore settingsStore,
                                           GlobalSettings global, List<StyleRule> defaultRules) {
        return createInMemory(config, settingsStore, StorageOperations.defaults(), global, defaultRules);
    }

    public static Workspace createInMemory(ConfigLocator config, SettingsStore settingsStore,
                                           StorageOperations ops) {
        GlobalSettings.Loaded loaded = GlobalSettings.loadWithDefaultRules(settingsStore);
        return createInMemory(config, settingsStore, ops, loaded.settings(), loaded.defaultRules());
    }

    public static Workspace createInMemory(ConfigLocator config, SettingsStore settingsStore,
                                           StorageOperations ops, GlobalSettings global,
                                           List<StyleRule> defaultRules) {
        StorageOperations operations = ops == null ? StorageOperations.defaults() : ops;
        Path workspaceDir = null;
        WorkspaceLock lock = null;
        try {
            Path root = config.workspaceCacheDir();
            Files.createDirectories(root);
            workspaceDir = root.resolve("ws-" + UUID.randomUUID());
            lock = WorkspaceLock.acquire(workspaceDir);
            String url = H2Urls.memoryUrl("ws_" + UUID.randomUUID().toString().replace('-', '_'));
            Workspace workspace = new Workspace(config, settingsStore, operations, workspaceDir,
                    workspaceDir.resolve("workspace.mv.db"), url, true, lock);
            lock = null; // ownership transferred
            try (Connection connection = DriverManager.getConnection(url, "sa", "")) {
                MetadataSchema.initialize(connection, global.defaults(), defaultRules);
                workspace.refreshRememberedMemory(connection);
            } catch (SQLException | RuntimeException e) {
                workspace.forceCleanupAfterFailedInit();
                throw new StorageException("Could not initialize new project workspace: " + e.getMessage(), e);
            }
            return workspace;
        } catch (IOException e) {
            closeQuietly(lock);
            deleteQuietly(workspaceDir);
            throw new StorageException("Could not create project workspace: " + e.getMessage(), e);
        } catch (RuntimeException e) {
            closeQuietly(lock);
            deleteQuietly(workspaceDir);
            throw e;
        }
    }

    /** Opens a copy of an existing project file into a new workspace. */
    public static Workspace open(ConfigLocator config, SettingsStore settingsStore, Path input) {
        return open(config, settingsStore, input, StorageOperations.defaults());
    }

    public static Workspace open(ConfigLocator config, SettingsStore settingsStore, Path input,
                                 StorageOperations ops) {
        StorageOperations operations = ops == null ? StorageOperations.defaults() : ops;
        Path physical = ProjectFiles.physicalPath(input);
        SidecarLock sidecar;
        try {
            sidecar = SidecarLock.acquire(physical);
        } catch (IOException e) {
            throw new StorageException(e.getMessage(), e);
        }
        Path workspaceDir = null;
        WorkspaceLock lock = null;
        try {
            // Hold the sidecar lock while recovering: another instance may be mid-Save and
            // must not have its newly installed target overwritten by stale recovery.
            recoverInterruptedReplace(physical);
            if (!Files.isRegularFile(physical)) {
                throw new StorageException("Project file not found: " + physical);
            }
            long sourceSize = Files.size(physical);
            Path root = config.workspaceCacheDir();
            Files.createDirectories(root);
            workspaceDir = root.resolve("ws-" + UUID.randomUUID());
            lock = WorkspaceLock.acquire(workspaceDir);
            StorageFiles.ensureFreeSpace(operations, workspaceDir, sourceSize);
            Path workspaceFile = workspaceDir.resolve("workspace.mv.db");
            operations.copy(physical, workspaceFile);
            assertNoCaseCollidingIdentifiers(workspaceFile, physical);
            String url = H2Urls.workspaceFileUrl(workspaceFile, true);
            Workspace workspace = new Workspace(config, settingsStore, operations, workspaceDir,
                    workspaceFile, url, false, lock);
            lock = null; // transferred
            workspace.targetFile = physical;
            workspace.targetLock = sidecar;
            sidecar = null; // transferred
            try (Connection connection = DriverManager.getConnection(url, "sa", "")) {
                GlobalSettings.Loaded loaded = GlobalSettings.loadWithDefaultRules(settingsStore);
                MetadataSchema.initialize(connection, loaded.settings().defaults(), loaded.defaultRules());
                workspace.refreshRememberedMemory(connection);
            } catch (StorageException e) {
                workspace.forceCleanupAfterFailedInit();
                throw e;
            } catch (SQLException | RuntimeException e) {
                workspace.forceCleanupAfterFailedInit();
                throw new StorageException("Cannot open project file " + physical + ": "
                        + describeOpenError(e), e);
            }
            return workspace;
        } catch (IOException e) {
            closeQuietly(lock);
            closeQuietly(sidecar);
            deleteQuietly(workspaceDir);
            throw new StorageException("Cannot open project file " + physical + ": " + e.getMessage(), e);
        } catch (RuntimeException e) {
            closeQuietly(lock);
            closeQuietly(sidecar);
            deleteQuietly(workspaceDir);
            throw e;
        }
    }

    /**
     * Restores the portable-replace backup when a previous Save crashed after moving the
     * original target aside but before installing the new file.
     */
    private static void recoverInterruptedReplace(Path physical) {
        if (Files.isRegularFile(physical)) {
            return;
        }
        Path backup = StorageFiles.backupPath(physical);
        if (!Files.isRegularFile(backup)) {
            return;
        }
        try {
            Files.move(backup, physical, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            LOG.warn("Recovered interrupted save backup {} -> {}", backup, physical);
        } catch (IOException e) {
            throw new StorageException("Could not recover interrupted save backup " + backup + ": "
                    + e.getMessage(), e);
        }
    }

    private static void assertNoCaseCollidingIdentifiers(Path workspaceFile, Path physical) {
        List<String> collisions = new ArrayList<>();
        try (Connection connection = DriverManager.getConnection(
                H2Urls.caseSensitiveFileUrl(workspaceFile, true), "sa", "")) {
            findCaseCollisions(connection, collisions, "table",
                    "SELECT TABLE_SCHEMA, TABLE_NAME FROM INFORMATION_SCHEMA.TABLES");
            findCaseCollisions(connection, collisions, "column",
                    "SELECT TABLE_SCHEMA, TABLE_NAME, COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS");
            findCaseCollisions(connection, collisions, "index",
                    "SELECT INDEX_SCHEMA, INDEX_NAME FROM INFORMATION_SCHEMA.INDEXES");
            findCaseCollisions(connection, collisions, "sequence",
                    "SELECT SEQUENCE_SCHEMA, SEQUENCE_NAME FROM INFORMATION_SCHEMA.SEQUENCES");
            findCaseCollisions(connection, collisions, "constraint",
                    "SELECT CONSTRAINT_SCHEMA, CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS");
            findCaseCollisions(connection, collisions, "trigger",
                    "SELECT TRIGGER_SCHEMA, TRIGGER_NAME FROM INFORMATION_SCHEMA.TRIGGERS");
            findCaseCollisions(connection, collisions, "synonym",
                    "SELECT SYNONYM_SCHEMA, SYNONYM_NAME FROM INFORMATION_SCHEMA.SYNONYMS");
            findCaseCollisions(connection, collisions, "domain",
                    "SELECT DOMAIN_SCHEMA, DOMAIN_NAME FROM INFORMATION_SCHEMA.DOMAINS");
        } catch (SQLException e) {
            throw new StorageException("Cannot inspect project file " + physical + ": "
                    + describeOpenError(e), e);
        }
        if (!collisions.isEmpty()) {
            throw new StorageException("Project file " + physical
                    + " contains objects whose names differ only by letter case ("
                    + String.join("; ", collisions)
                    + "). This version uses case-insensitive identifiers; rename the conflicting "
                    + "objects before opening.");
        }
    }

    private static void findCaseCollisions(Connection connection, List<String> collisions, String kind,
                                           String sql) throws SQLException {
        Map<String, String> seen = new LinkedHashMap<>();
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            int columnCount = rs.getMetaData().getColumnCount();
            while (rs.next()) {
                if (rs.getString(1).equalsIgnoreCase("INFORMATION_SCHEMA")) {
                    continue;
                }
                StringBuilder display = new StringBuilder();
                StringBuilder key = new StringBuilder();
                for (int i = 1; i <= columnCount; i++) {
                    String value = rs.getString(i);
                    if (i > 1) {
                        display.append('.');
                        key.append('\u0000');
                    }
                    display.append(value);
                    key.append(value.toUpperCase(Locale.ROOT));
                }
                String normalized = key.toString();
                String previous = seen.putIfAbsent(normalized, display.toString());
                if (previous != null) {
                    collisions.add(kind + " " + previous + " / " + display);
                }
            }
        }
    }

    private static String describeOpenError(Throwable error) {
        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            return error.getClass().getSimpleName();
        }
        String lower = message.toLowerCase();
        if (lower.contains("file version") || lower.contains("unsupported") || lower.contains("corrupt")) {
            return "Not a valid H2/jtabular database file or unsupported file version: " + message;
        }
        if (lower.contains("file header") || lower.contains("not a database") || lower.contains("error while reading")) {
            return "Not a valid H2/jtabular database file: " + message;
        }
        return message;
    }

    private void forceCleanupAfterFailedInit() {
        closed = true;
        closeAllSessions();
        shutdownDatabaseQuietly();
        closeQuietly(targetLock);
        targetLock = null;
        closeQuietly(appLock);
        appLock = null;
        deleteQuietly(workspaceDir);
        fetcherPool.shutdownNow();
        longOpPool.shutdownNow();
    }

    public ConfigLocator config() {
        return config;
    }

    public SettingsStore settingsStore() {
        return settingsStore;
    }

    public boolean isMemory() {
        return memory;
    }

    public boolean isDirty() {
        return dirty;
    }

    public Optional<Path> targetFile() {
        return Optional.ofNullable(targetFile);
    }

    public String displayName() {
        return targetFile == null ? "Untitled" : ProjectFiles.displayName(targetFile);
    }

    public Path workspaceDir() {
        return workspaceDir;
    }

    public Path workspaceFile() {
        return workspaceFile;
    }

    public long generation() {
        return generation.get();
    }

    public long bumpGeneration() {
        return generation.incrementAndGet();
    }

    public void markDirty() {
        dirty = true;
    }

    /** Marks clean only for tests/internal lifecycle code; user changes use {@link #markDirty()}. */
    void setDirtyForTests(boolean value) {
        dirty = value;
    }

    public ExecutorService longOpPool() {
        return longOpPool;
    }

    public <T> Future<T> submitLong(Callable<T> task) {
        checkOpen();
        return longOpPool.submit(task);
    }

    /**
     * Submits a fetcher task and tracks it so lifecycle operations can cancel and await it.
     * Cancellation never interrupts a running fetch: H2's MVStore shares one FileChannel per
     * workspace, and interrupting a thread during its file I/O closes that channel, breaking
     * all subsequent queries and the background writer. Callers therefore ignore stale
     * results instead of relying on thread interruption; queued tasks are still cancelled.
     */
    public <T> Future<T> submitFetch(Callable<T> task) {
        checkOpen();
        FutureTask<T> future = new FutureTask<>(task) {
            @Override
            public boolean cancel(boolean mayInterruptIfRunning) {
                return super.cancel(false);
            }
        };
        fetchFutures.add(future);
        try {
            fetcherPool.execute(() -> {
                try {
                    future.run();
                } finally {
                    // Remove only after the task actually finishes; cancel() on a running
                    // FutureTask may complete its future state while the body is still executing.
                    fetchFutures.remove(future);
                }
            });
        } catch (RejectedExecutionException e) {
            fetchFutures.remove(future);
            throw new StorageException("Workspace is closed", e);
        }
        return future;
    }

    public void cancelFetches() {
        for (Future<?> future : new ArrayList<>(fetchFutures)) {
            future.cancel(false);
        }
    }

    public void cancelFetchesAndAwait() {
        cancelFetches();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!fetchFutures.isEmpty() && System.nanoTime() < deadline) {
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    public <T> T withConnection(SqlFunction<T> function) {
        checkOpen();
        try {
            lifecycleLock.readLock().lockInterruptibly();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StorageException("Database operation was cancelled while waiting for the workspace");
        }
        try {
            checkOpen();
            try (Connection connection = DriverManager.getConnection(dbUrl, "sa", "")) {
                return function.apply(connection);
            } catch (SQLException e) {
                throw new StorageException("Database operation failed: " + e.getMessage(), e);
            }
        } finally {
            lifecycleLock.readLock().unlock();
        }
    }

    /** Opens a dedicated tracked session connection (used for local temp materializations). */
    public Session openSession() {
        checkOpen();
        try {
            lifecycleLock.readLock().lockInterruptibly();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StorageException("Session open was cancelled while waiting for the workspace");
        }
        try {
            checkOpen();
            Connection connection = DriverManager.getConnection(dbUrl, "sa", "");
            Session session = new Session(connection);
            sessions.add(session);
            return session;
        } catch (SQLException e) {
            throw new StorageException("Could not open workspace session: " + e.getMessage(), e);
        } finally {
            lifecycleLock.readLock().unlock();
        }
    }

    public void closeAllSessions() {
        for (Session session : new ArrayList<>(sessions)) {
            session.close();
        }
        sessions.clear();
    }

    public int activeSessionCount() {
        return sessions.size();
    }

    public List<TableRef> listTables() {
        return withConnection(SchemaIntrospector::listTables);
    }

    public TableMeta loadTable(TableRef ref) {
        return withConnection(connection -> SchemaIntrospector.loadTable(connection, ref));
    }

    public DisplayFormats displayFormats() {
        return withConnection(FileSettings::loadFormats);
    }

    public String effectiveSetting(TableRef table, String columnName, String settingName) {
        return withConnection(connection -> FileSettings.resolve(connection, table, columnName, settingName));
    }

    /** In-memory copy of the file display snapshot used to recover dropped metadata. */
    public Map<String, String> rememberedSnapshot() {
        return rememberedSnapshot;
    }

    /** In-memory copy of the file default style rules used to recover dropped metadata. */
    public List<StyleRule> rememberedDefaultRules() {
        return rememberedDefaultRules;
    }

    /** Re-reads the remembered snapshot from the working DB (diagnostics/tests). */
    public void refreshRememberedMetadata() {
        withConnection(connection -> {
            refreshRememberedMemory(connection);
            return null;
        });
    }

    private void refreshRememberedMemory(Connection connection) throws SQLException {
        rememberedSnapshot = java.util.Collections.unmodifiableMap(
                new LinkedHashMap<>(MetadataSchema.readFileSettings(connection)));
        rememberedDefaultRules = List.copyOf(MetadataSchema.readDefaultRules(connection));
    }

    /**
     * Replaces the FILE-scope display snapshot in the working copy, updates the in-memory
     * copy used for destructive-SQL recovery and marks the workspace dirty.
     */
    public void applyFileSnapshot(Map<String, String> values) {
        applyFileSnapshot(values, rememberedDefaultRules);
    }

    /**
     * Replaces this file's FILE-scope display snapshot and DEFAULT style rules together in
     * one transaction and marks the workspace dirty.
     */
    public void applyFileSnapshot(Map<String, String> values, List<StyleRule> defaultRules) {
        Map<String, String> snapshot = values == null ? Map.of() : java.util.Collections.unmodifiableMap(
                new LinkedHashMap<>(values));
        List<StyleRule> rules = java.util.Collections.unmodifiableList(
                net.weichware.jtable.model.StyleRuleValidator.normalize("DEFAULT", "DEFAULT", defaultRules));
        withConnection(connection -> {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                MetadataSchema.writeFileSettings(connection, snapshot);
                MetadataSchema.replaceRules(connection, "DEFAULT", "DEFAULT", rules);
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
                throw e;
            } finally {
                try {
                    connection.setAutoCommit(autoCommit);
                } catch (SQLException ignored) {
                    // best effort
                }
            }
            return null;
        });
        rememberedSnapshot = snapshot;
        rememberedDefaultRules = rules;
        markDirty();
    }

    /** Replaces this file's DEFAULT style rule list while preserving the display snapshot. */
    public void applyFileDefaultRules(List<StyleRule> rules) {
        applyFileSnapshot(rememberedSnapshot, rules);
    }

    public List<StyleRule> effectiveStyleRules(String ownerScope, String ownerId) {
        return withConnection(connection -> MetadataSchema.readEffectiveRules(connection, ownerScope, ownerId));
    }

    public List<StyleRule> ownStyleRules(String ownerScope, String ownerId) {
        return withConnection(connection -> MetadataSchema.readRules(connection, ownerScope, ownerId));
    }

    /** Replaces one owner's ordered style rule list transactionally and marks dirty. */
    public void replaceStyleRules(String ownerScope, String ownerId, List<StyleRule> rules) {
        List<StyleRule> normalized = net.weichware.jtable.model.StyleRuleValidator.normalize(
                ownerScope, ownerId, rules);
        withConnection(connection -> {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                MetadataSchema.replaceRules(connection, ownerScope, ownerId, normalized);
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
                throw e;
            } finally {
                try {
                    connection.setAutoCommit(autoCommit);
                } catch (SQLException ignored) {
                    // best effort
                }
            }
            return null;
        });
        markDirty();
    }

    public List<net.weichware.jtable.views.ViewDefinition> listViews(TableRef table) {
        return withConnection(connection -> net.weichware.jtable.views.ViewRepository.list(connection, table));
    }

    public List<net.weichware.jtable.views.ViewDefinition> listAllViews() {
        return withConnection(net.weichware.jtable.views.ViewRepository::listAll);
    }

    public Map<TableRef, List<net.weichware.jtable.views.ViewDefinition>> viewsByTable() {
        return withConnection(net.weichware.jtable.views.ViewRepository::listByTable);
    }

    public net.weichware.jtable.views.ViewDefinition findView(TableRef table, String viewName) {
        return withConnection(connection -> net.weichware.jtable.views.ViewRepository.find(connection, table,
                viewName));
    }

    /** Loads the effective column display layout for a base table. */
    public net.weichware.jtable.config.ColumnDisplayLayout loadColumnLayout(TableRef ref, TableMeta meta) {
        return withConnection(connection -> FileSettings.loadColumnLayout(connection, ref, meta));
    }

    /** Loads the effective column display layout for a view. */
    public net.weichware.jtable.config.ColumnDisplayLayout loadViewColumnLayout(TableRef ref, String viewName,
                                                                                TableMeta meta) {
        return withConnection(connection -> FileSettings.loadViewColumnLayout(connection, ref, viewName, meta));
    }

    /** Loads the effective column display layout for a saved pivot's generated columns. */
    public net.weichware.jtable.config.ColumnDisplayLayout loadPivotColumnLayout(TableRef ref, String pivotName,
                                                                                 TableMeta meta) {
        return withConnection(connection -> FileSettings.loadPivotColumnLayout(connection, ref, pivotName, meta));
    }

    /** Writes pivot column display settings and PIVOT-scope style rules in one transaction. */
    public void updatePivotColumnSettingsAndStyleRules(TableRef ref, String pivotName,
                                                       Map<String, Map<String, String>> columnSettings,
                                                       List<StyleRule> rules) {
        Map<String, Map<String, String>> settings = columnSettings == null ? Map.of() : columnSettings;
        List<StyleRule> normalized = net.weichware.jtable.model.StyleRuleValidator.normalize(
                StyleRuleValidator.SCOPE_PIVOT, FileSettings.pivotOwner(ref, pivotName), rules);
        withConnection(connection -> {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                for (Map.Entry<String, Map<String, String>> columnEntry : settings.entrySet()) {
                    String owner = FileSettings.pivotColumnOwner(ref, pivotName, columnEntry.getKey());
                    for (Map.Entry<String, String> setting : columnEntry.getValue().entrySet()) {
                        if (setting.getValue() == null) {
                            FileSettings.deleteSetting(connection, FileSettings.SCOPE_COLUMN, owner,
                                    setting.getKey());
                        } else {
                            FileSettings.putSetting(connection, FileSettings.SCOPE_COLUMN, owner,
                                    setting.getKey(), setting.getValue());
                        }
                    }
                }
                MetadataSchema.replaceRules(connection, StyleRuleValidator.SCOPE_PIVOT,
                        FileSettings.pivotOwner(ref, pivotName), normalized);
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
                throw e;
            } finally {
                try {
                    connection.setAutoCommit(autoCommit);
                } catch (SQLException ignored) {
                    // best effort
                }
            }
            return null;
        });
        markDirty();
    }

    /**
     * Writes per-column display settings for a view in one transaction (null value deletes an
     * override) and marks the workspace dirty without bumping the data generation.
     */
    public void updateViewColumnSettings(TableRef ref, String viewName,
                                         Map<String, Map<String, String>> columnSettings) {
        if (columnSettings == null || columnSettings.isEmpty()) {
            return;
        }
        withConnection(connection -> {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                for (Map.Entry<String, Map<String, String>> columnEntry : columnSettings.entrySet()) {
                    String owner = FileSettings.viewColumnOwner(ref, viewName, columnEntry.getKey());
                    for (Map.Entry<String, String> setting : columnEntry.getValue().entrySet()) {
                        if (setting.getValue() == null) {
                            FileSettings.deleteSetting(connection, FileSettings.SCOPE_COLUMN, owner,
                                    setting.getKey());
                        } else {
                            FileSettings.putSetting(connection, FileSettings.SCOPE_COLUMN, owner,
                                    setting.getKey(), setting.getValue());
                        }
                    }
                }
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
                throw e;
            } finally {
                try {
                    connection.setAutoCommit(autoCommit);
                } catch (SQLException ignored) {
                    // best effort
                }
            }
            return null;
        });
        markDirty();
    }

    /**
     * Writes per-column display settings in one transaction (null value deletes an override)
     * and marks the workspace dirty. Does not bump the data generation (no row data changed).
     */
    public void updateColumnSettings(TableRef ref, Map<String, Map<String, String>> columnSettings) {
        if (columnSettings == null || columnSettings.isEmpty()) {
            return;
        }
        withConnection(connection -> {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                for (Map.Entry<String, Map<String, String>> columnEntry : columnSettings.entrySet()) {
                    String owner = FileSettings.columnOwner(ref, columnEntry.getKey());
                    for (Map.Entry<String, String> setting : columnEntry.getValue().entrySet()) {
                        if (setting.getValue() == null) {
                            FileSettings.deleteSetting(connection, FileSettings.SCOPE_COLUMN, owner,
                                    setting.getKey());
                        } else {
                            FileSettings.putSetting(connection, FileSettings.SCOPE_COLUMN, owner,
                                    setting.getKey(), setting.getValue());
                        }
                    }
                }
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
                throw e;
            } finally {
                try {
                    connection.setAutoCommit(autoCommit);
                } catch (SQLException ignored) {
                    // best effort
                }
            }
            return null;
        });
        markDirty();
    }

    /**
     * Writes column display settings for a table or view and an owner's style rule list in
     * one transaction, then marks the workspace dirty without bumping the data generation.
     */
    public void updateColumnSettingsAndStyleRules(TableRef ref, String viewName,
                                                  Map<String, Map<String, String>> columnSettings,
                                                  String ruleScope, String ruleOwnerId,
                                                  List<StyleRule> rules) {
        Map<String, Map<String, String>> settings = columnSettings == null ? Map.of() : columnSettings;
        List<StyleRule> normalized = net.weichware.jtable.model.StyleRuleValidator.normalize(
                ruleScope, ruleOwnerId, rules);
        withConnection(connection -> {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                for (Map.Entry<String, Map<String, String>> columnEntry : settings.entrySet()) {
                    String owner = viewName != null
                            ? FileSettings.viewColumnOwner(ref, viewName, columnEntry.getKey())
                            : FileSettings.columnOwner(ref, columnEntry.getKey());
                    for (Map.Entry<String, String> setting : columnEntry.getValue().entrySet()) {
                        if (setting.getValue() == null) {
                            FileSettings.deleteSetting(connection, FileSettings.SCOPE_COLUMN, owner,
                                    setting.getKey());
                        } else {
                            FileSettings.putSetting(connection, FileSettings.SCOPE_COLUMN, owner,
                                    setting.getKey(), setting.getValue());
                        }
                    }
                }
                MetadataSchema.replaceRules(connection, ruleScope, ruleOwnerId, normalized);
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
                throw e;
            } finally {
                try {
                    connection.setAutoCommit(autoCommit);
                } catch (SQLException ignored) {
                    // best effort
                }
            }
            return null;
        });
        markDirty();
    }

    /** Result of checking/recovering workspace health after a SQL console statement. */
    public record SqlRecovery(boolean reopenedAfterShutdown, boolean recreatedWorkspace,
                              boolean metadataRecreated, boolean viewsLost, boolean promotedToFile) {
        public static final SqlRecovery NONE = new SqlRecovery(false, false, false, false, false);

        public SqlRecovery(boolean reopenedAfterShutdown, boolean recreatedWorkspace,
                           boolean metadataRecreated, boolean viewsLost) {
            this(reopenedAfterShutdown, recreatedWorkspace, metadataRecreated, viewsLost, false);
        }

        public boolean changed() {
            return reopenedAfterShutdown || recreatedWorkspace || metadataRecreated || viewsLost
                    || promotedToFile;
        }

        public SqlRecovery merge(SqlRecovery other) {
            if (other == null) {
                return this;
            }
            return new SqlRecovery(reopenedAfterShutdown || other.reopenedAfterShutdown,
                    recreatedWorkspace || other.recreatedWorkspace,
                    metadataRecreated || other.metadataRecreated,
                    viewsLost || other.viewsLost,
                    promotedToFile || other.promotedToFile);
        }
    }

    /**
     * Checks database/metadata health after a SQL console statement and repairs destructive
     * statements: SHUTDOWN reopens the existing DB (keeping data); missing/deleted database
     * files are recreated fresh; dropped internal metadata tables are recreated and the
     * remembered FILE snapshot/default rules restored (views cannot be restored).
     */
    public SqlRecovery recoverAfterSql() {
        return recoverAfterSql(false);
    }

    public SqlRecovery recoverAfterSql(boolean forceReopen) {
        return recoverAfterSql(forceReopen, false);
    }

    public SqlRecovery recoverAfterSql(boolean forceReopen, boolean forceFileRecreate) {
        boolean probeFailed = false;
        if (!forceReopen && !forceFileRecreate) {
            try {
                lifecycleLock.readLock().lockInterruptibly();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new StorageException("Workspace recovery was cancelled while waiting for the workspace");
            }
            try {
                checkOpen();
                try (Connection probe = DriverManager.getConnection(dbUrl, "sa", "")) {
                    if (MetadataSchema.hasAllTables(probe)) {
                        return SqlRecovery.NONE;
                    }
                } catch (SQLException | RuntimeException ignored) {
                    probeFailed = true;
                    // fall through to recovery
                }
                // Metadata was missing while the connection probe succeeded; recover below.
            } finally {
                lifecycleLock.readLock().unlock();
            }
        } else {
            checkOpen();
        }
        cancelFetchesAndAwait();
        lifecycleLock.writeLock().lock();
        try {
            checkOpen();
            boolean reopened = false;
            // Recovery is required: sessions may hold connections to the closed/deleted DB.
            closeAllSessions();
            Connection connection = null;
            boolean metadataRecreated = false;
            boolean recreatedWorkspace = forceFileRecreate;
            try {
                if (forceFileRecreate) {
                    if (!memory) {
                        recreateDatabaseFile();
                    }
                    String createUrl = memory ? dbUrl : H2Urls.workspaceFileUrl(workspaceFile, false);
                    connection = DriverManager.getConnection(createUrl, "sa", "");
                } else {
                    try {
                        connection = DriverManager.getConnection(dbUrl, "sa", "");
                        if (forceReopen || probeFailed) {
                            reopened = true;
                        }
                    } catch (SQLException openFailure) {
                        if (!memory) {
                            recreateDatabaseFile();
                            recreatedWorkspace = true;
                        }
                        String createUrl = memory ? dbUrl : H2Urls.workspaceFileUrl(workspaceFile, false);
                        connection = DriverManager.getConnection(createUrl, "sa", "");
                        recreatedWorkspace = true;
                    }
                }
                boolean metadataPresent = MetadataSchema.hasAllTables(connection);
                if (!metadataPresent) {
                    if (memory && (forceReopen || probeFailed)) {
                        recreatedWorkspace = true;
                    }
                    MetadataSchema.createTables(connection);
                    String version = MetadataSchema.getMeta(connection, "format_version");
                    if (version == null) {
                        MetadataSchema.initialize(connection, rememberedSnapshot, rememberedDefaultRules);
                    } else {
                        MetadataSchema.restoreSnapshot(connection, rememberedSnapshot, rememberedDefaultRules);
                    }
                    metadataRecreated = true;
                }
                return new SqlRecovery(reopened, recreatedWorkspace, metadataRecreated,
                        metadataRecreated || recreatedWorkspace);
            } catch (SQLException | IOException | RuntimeException e) {
                if (e instanceof StorageException se) {
                    throw se;
                }
                throw new StorageException("Could not restore the project workspace after SQL recovery: "
                        + e.getMessage(), e);
            } finally {
                closeQuietly(connection);
                bumpGeneration();
            }
        } finally {
            lifecycleLock.writeLock().unlock();
        }
    }

    private void recreateDatabaseFile() throws IOException {
        // A persistent workspace database keeps its file open until SHUTDOWN, even when no
        // JDBC connection is currently checked out.
        shutdownDatabaseQuietly();
        Files.deleteIfExists(workspaceFile);
        Path trace = workspaceFile.resolveSibling(workspaceFile.getFileName().toString()
                .replace(".mv.db", ".trace.db"));
        Files.deleteIfExists(trace);
    }

    /**
     * Promotes an in-memory workspace to a file-backed workspace via SCRIPT TO/RUNSCRIPT FROM,
     * validates row counts, shuts down the memory DB and swaps workspaces. Failure leaves the
     * original memory workspace intact and usable.
     */
    public void promoteToFile() {
        cancelFetchesAndAwait();
        lifecycleLock.writeLock().lock();
        try {
            checkOpen();
            if (!memory) {
                return;
            }
            cancelFetchesAndAwait();
            closeAllSessions();

            Path root = config.workspaceCacheDir();
            Path candidateDir = null;
            WorkspaceLock candidateLock = null;
            Path candidateFile = null;
            String candidateUrl = null;
            Path dump = null;
            try {
                Files.createDirectories(root);
                candidateDir = root.resolve("ws-" + UUID.randomUUID());
                candidateLock = WorkspaceLock.acquire(candidateDir);
                dump = candidateDir.resolve("promotion.sql");

                Map<String, Long> beforeCounts;
                try (Connection old = DriverManager.getConnection(dbUrl, "sa", "")) {
                    beforeCounts = tableRowCounts(old);
                    try (Statement st = old.createStatement()) {
                        st.execute("SCRIPT TO '" + sqlLiteral(dump.toAbsolutePath().toString()) + "'");
                    }
                }

                StorageFiles.ensureFreeSpace(ops, candidateDir, Files.size(dump));
                candidateFile = candidateDir.resolve("workspace.mv.db");
                // File-backed workspaces keep their database open across short-lived connections
                // until an explicit SHUTDOWN (before replacement, recovery or close).
                candidateUrl = H2Urls.workspaceFileUrl(candidateFile, false);
                try (Connection candidate = DriverManager.getConnection(candidateUrl, "sa", "")) {
                    try (Statement st = candidate.createStatement()) {
                        st.execute("RUNSCRIPT FROM '" + sqlLiteral(dump.toAbsolutePath().toString()) + "'");
                        // SCRIPT output from the in-memory DB already sets DB_CLOSE_DELAY -1;
                        // keep it explicit for promoted file workspaces.
                        st.execute("SET DB_CLOSE_DELAY -1");
                    }
                    String version = MetadataSchema.getMeta(candidate, "format_version");
                    if (!Integer.toString(MetadataSchema.FORMAT_VERSION).equals(version)) {
                        throw new StorageException("Promotion validation failed: metadata format version is "
                                + version);
                    }
                    Map<String, Long> afterCounts = tableRowCounts(candidate);
                    if (!beforeCounts.equals(afterCounts)) {
                        throw new StorageException("Promotion validation failed: row counts changed ("
                                + beforeCounts + " -> " + afterCounts + ")");
                    }
                }
                // Close the candidate database explicitly now that validation succeeded; it is
                // reopened lazily through the persistent workspace URL after the swap.
                shutdownDatabaseQuietly(candidateUrl);

                // Shut down the memory DB only after the candidate has been fully validated.
                try (Connection old = DriverManager.getConnection(dbUrl, "sa", "");
                     Statement st = old.createStatement()) {
                    st.execute("SHUTDOWN");
                }

                Path oldDir = workspaceDir;
                WorkspaceLock oldLock = appLock;
                workspaceDir = candidateDir;
                workspaceFile = candidateFile;
                dbUrl = candidateUrl;
                memory = false;
                appLock = candidateLock;
                candidateLock = null; // transferred
                candidateDir = null;

                Files.deleteIfExists(dump);
                closeQuietly(oldLock);
                deleteQuietly(oldDir);
                bumpGeneration();
            } catch (IOException | SQLException | RuntimeException e) {
                shutdownDatabaseQuietly(candidateUrl);
                closeQuietly(candidateLock);
                deleteQuietly(candidateDir);
                if (e instanceof StorageException se) {
                    throw se;
                }
                throw new StorageException("Could not convert project to a file workspace: " + e.getMessage(), e);
            }
        } finally {
            lifecycleLock.writeLock().unlock();
        }
    }

    private static Map<String, Long> tableRowCounts(Connection connection) throws SQLException {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (TableRef ref : SchemaIntrospector.listTables(connection)) {
            String sql = "SELECT COUNT(*) FROM " + SqlIdentifiers.qualified(ref.schema(), ref.name());
            try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                rs.next();
                counts.put(ref.schema() + "." + ref.name(), rs.getLong(1));
            }
        }
        return counts;
    }

    /** Saves to the current target; a new project must use {@link #saveAs(Path)}. */
    public SaveResult save() {
        Path target = targetFile;
        if (target == null) {
            throw new StorageException("No file name selected for Save; use Save As");
        }
        return saveAs(target);
    }

    /**
     * Saves the working copy over the requested target atomically. On any failure the
     * original target remains intact, the workspace is reopened/usable and dirty stays true.
     */
    public SaveResult saveAs(Path requestedTarget) {
        Path target = ProjectFiles.physicalPath(requestedTarget);
        cancelFetchesAndAwait();
        lifecycleLock.writeLock().lock();
        SidecarLock newTargetLock = null;
        Path temp = null;
        boolean success = false;
        try {
            checkOpen();
            cancelFetchesAndAwait();
            closeAllSessions();

            boolean sameTarget = targetFile != null && target.equals(targetFile);
            if (!sameTarget) {
                try {
                    newTargetLock = SidecarLock.acquire(target);
                } catch (IOException e) {
                    throw new StorageException(e.getMessage(), e);
                }
            }

            if (memory) {
                promoteToFile();
            }
            Path source = workspaceFile;
            Path parent = target.getParent();
            try {
                long sourceSize = Files.size(source);
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                StorageFiles.ensureFreeSpace(ops, parent == null ? Path.of(".") : parent, sourceSize);
            } catch (IOException e) {
                throw new StorageException("Save failed for " + target + ": " + e.getMessage(), e);
            }

            try {
                shutdownDatabase();
            } catch (SQLException e) {
                restoreWorkspaceAfterFailedSave();
                throw new StorageException("Save failed during database shutdown for " + target + ": "
                        + e.getMessage(), e);
            }

            temp = target.resolveSibling("." + target.getFileName() + ".tmp-" + UUID.randomUUID());
            try {
                ops.copy(source, temp);
                ops.forceFile(temp);
                // Reopen/verify the private workspace before replacing the user's target: a
                // failure here must leave the original project file untouched.
                verifyWorkspaceOpen();
                StorageFiles.replaceWithFallback(ops, temp, target);
                temp = null;
                SidecarLock oldLock = targetLock;
                Path oldTarget = targetFile;
                targetFile = target;
                if (!sameTarget) {
                    targetLock = newTargetLock;
                    newTargetLock = null; // transferred
                    closeQuietly(oldLock);
                }
                dirty = false;
                success = true;
                bumpGeneration();
                return new SaveResult(target, generation.get());
            } catch (IOException | RuntimeException e) {
                if (temp != null) {
                    try {
                        Files.deleteIfExists(temp);
                    } catch (IOException deleteFailure) {
                        e.addSuppressed(deleteFailure);
                    }
                }
                restoreWorkspaceAfterFailedSave();
                throw new StorageException("Save failed for target " + target + " (temp " + temp
                        + "): " + e.getMessage(), e);
            }
        } finally {
            if (!success) {
                closeQuietly(newTargetLock);
            }
            lifecycleLock.writeLock().unlock();
        }
    }

    private void shutdownDatabase() throws SQLException {
        shutdownDatabase(dbUrl);
    }

    private static void shutdownDatabase(String url) throws SQLException {
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("SHUTDOWN");
        }
    }

    private void shutdownDatabaseQuietly() {
        try {
            shutdownDatabase();
        } catch (SQLException | RuntimeException e) {
            LOG.debug("Workspace database shutdown reported: {}", e.getMessage());
        }
    }

    private static void shutdownDatabaseQuietly(String url) {
        if (url == null) {
            return;
        }
        try {
            shutdownDatabase(url);
        } catch (SQLException | RuntimeException e) {
            LOG.debug("Workspace database shutdown reported: {}", e.getMessage());
        }
    }

    private void restoreWorkspaceAfterFailedSave() {
        try {
            verifyWorkspaceOpen();
        } catch (IOException | RuntimeException e) {
            LOG.warn("Workspace reopen check after failed Save reported: {}", e.getMessage());
        }
    }

    private void verifyWorkspaceOpen() throws IOException {
        try (Connection connection = DriverManager.getConnection(dbUrl, "sa", "");
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT 1")) {
            if (!rs.next()) {
                throw new IOException("workspace database did not answer");
            }
        } catch (SQLException e) {
            throw new IOException("workspace database could not be reopened: " + e.getMessage(), e);
        }
    }

    private static String sqlLiteral(String value) {
        return value.replace("'", "''");
    }

    /** Discards the workspace (original files untouched) and releases all resources/locks. */
    @Override
    public void close() {
        cancelFetchesAndAwait();
        lifecycleLock.writeLock().lock();
        try {
            if (closed) {
                return;
            }
            cancelFetchesAndAwait();
            closeAllSessions();
            try (Connection connection = DriverManager.getConnection(dbUrl, "sa", "");
                 Statement statement = connection.createStatement()) {
                statement.execute("SHUTDOWN");
            } catch (SQLException | RuntimeException e) {
                LOG.debug("Workspace shutdown during discard reported: {}", e.getMessage());
            }
            closed = true;
            bumpGeneration();
            closeQuietly(targetLock);
            targetLock = null;
            closeQuietly(appLock);
            appLock = null;
            deleteQuietly(workspaceDir);
            // Release the destination directory after locks are gone (important on Windows).
            fetcherPool.shutdownNow();
            longOpPool.shutdownNow();
            if (Thread.currentThread().getName().startsWith("jt-longop-")) {
                // Closing the workspace from its own serialized long-op task interrupts that
                // thread via shutdownNow; clear the flag so follow-up work (for example opening
                // a replacement workspace) can use JDBC/settings normally.
                Thread.interrupted();
            }
        } finally {
            lifecycleLock.writeLock().unlock();
        }
    }

    private void checkOpen() {
        if (closed) {
            throw new StorageException("Project workspace is closed");
        }
    }

    /**
     * Startup cleanup: removes workspace directories whose app liveness lock can be acquired.
     * Live workspaces (locked in this or another JVM) are skipped. Best-effort.
     */
    public static List<Path> cleanupStaleWorkspaces(ConfigLocator config) {
        List<Path> deleted = new ArrayList<>();
        Path root = config.workspaceCacheDir();
        if (!Files.isDirectory(root)) {
            return deleted;
        }
        try (Stream<Path> stream = Files.list(root)) {
            for (Path dir : stream.filter(Files::isDirectory).toList()) {
                if (!dir.getFileName().toString().startsWith("ws-")) {
                    continue;
                }
                Path lockFile = dir.resolve("app.lock");
                if (!Files.isRegularFile(lockFile)) {
                    continue;
                }
                boolean stale = false;
                try (FileChannel channel = FileChannel.open(lockFile,
                        StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
                    FileLock lock;
                    try {
                        lock = channel.tryLock();
                    } catch (OverlappingFileLockException e) {
                        continue; // live in this JVM
                    }
                    if (lock == null) {
                        continue; // live in another JVM
                    }
                    try (lock) {
                        stale = true;
                    }
                }
                if (stale) {
                    try {
                        ProjectFiles.deleteRecursively(dir);
                        deleted.add(dir);
                    } catch (IOException e) {
                        LOG.debug("Could not delete stale workspace {}: {}", dir, e.getMessage());
                    }
                }
            }
        } catch (IOException e) {
            LOG.debug("Could not scan workspace cache {}: {}", root, e.getMessage());
        }
        return deleted;
    }

    /**
     * Dedicated session connection wrapper. All use goes through {@link #execute(SqlFunction)}
     * so only one thread touches the JDBC connection at a time; closing waits for any active
     * operation and removes the session from lifecycle tracking.
     */
    public final class Session implements AutoCloseable {
        private final Connection connection;
        private final int id = SESSION_SEQ.incrementAndGet();
        private final java.util.concurrent.locks.ReentrantLock useLock = new java.util.concurrent.locks.ReentrantLock();
        private volatile boolean sessionClosed;

        private Session(Connection connection) {
            this.connection = connection;
        }

        public <T> T execute(SqlFunction<T> function) {
            useLock.lock();
            try {
                if (sessionClosed) {
                    throw new StorageException("Materialization session is closed");
                }
                return function.apply(connection);
            } catch (SQLException e) {
                throw new StorageException("Session database operation failed: " + e.getMessage(), e);
            } finally {
                useLock.unlock();
            }
        }

        public int id() {
            return id;
        }

        public boolean isClosed() {
            if (sessionClosed) {
                return true;
            }
            try {
                return connection.isClosed();
            } catch (SQLException e) {
                return true;
            }
        }

        @Override
        public void close() {
            useLock.lock();
            try {
                if (sessionClosed) {
                    return;
                }
                sessionClosed = true;
                sessions.remove(this);
                try {
                    connection.close();
                } catch (SQLException ignored) {
                    // best effort
                }
            } finally {
                useLock.unlock();
            }
        }
    }

    private static final class WorkspaceLock implements AutoCloseable {
        private final FileChannel channel;
        private final FileLock lock;
        private final Path dir;

        private WorkspaceLock(FileChannel channel, FileLock lock, Path dir) {
            this.channel = channel;
            this.lock = lock;
            this.dir = dir;
        }

        static WorkspaceLock acquire(Path dir) throws IOException {
            Files.createDirectories(dir);
            FileChannel channel = FileChannel.open(dir.resolve("app.lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            FileLock lock;
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException e) {
                channel.close();
                throw new IOException("Workspace is already locked: " + dir, e);
            }
            if (lock == null) {
                channel.close();
                throw new IOException("Workspace is already locked: " + dir);
            }
            try {
                String marker = "pid=" + ProcessHandle.current().pid() + "\nstarted=" + Instant.now() + "\n";
                Files.writeString(dir.resolve("marker"), marker,
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            } catch (IOException e) {
                try {
                    lock.release();
                } catch (IOException ignored) {
                    // ignore
                }
                channel.close();
                throw e;
            }
            return new WorkspaceLock(channel, lock, dir);
        }

        @Override
        public void close() {
            try {
                if (lock != null && lock.isValid()) {
                    lock.release();
                }
            } catch (IOException ignored) {
                // best effort
            }
            try {
                channel.close();
            } catch (IOException ignored) {
                // best effort
            }
        }
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (Exception ignored) {
            // best effort
        }
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null) {
            return;
        }
        try {
            ProjectFiles.deleteRecursively(dir);
        } catch (IOException ignored) {
            // startup cleanup retries stale workspace dirs
        }
    }
}
