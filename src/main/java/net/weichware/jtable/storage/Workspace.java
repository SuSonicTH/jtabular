package net.weichware.jtable.storage;

import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.config.GlobalSettings;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.model.SchemaIntrospector;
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

    public static Workspace createInMemory(ConfigLocator config, SettingsStore settingsStore,
                                           StorageOperations ops) {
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
                GlobalSettings global = GlobalSettings.load(settingsStore);
                MetadataSchema.initialize(connection, global.defaults(),
                        GlobalSettings.loadDefaultRules(settingsStore));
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
        if (!Files.isRegularFile(physical)) {
            throw new StorageException("Project file not found: " + physical);
        }
        SidecarLock sidecar;
        try {
            sidecar = SidecarLock.acquire(physical);
        } catch (IOException e) {
            throw new StorageException(e.getMessage(), e);
        }
        Path workspaceDir = null;
        WorkspaceLock lock = null;
        try {
            long sourceSize = Files.size(physical);
            Path root = config.workspaceCacheDir();
            Files.createDirectories(root);
            workspaceDir = root.resolve("ws-" + UUID.randomUUID());
            lock = WorkspaceLock.acquire(workspaceDir);
            StorageFiles.ensureFreeSpace(operations, workspaceDir, sourceSize);
            Path workspaceFile = workspaceDir.resolve("workspace.mv.db");
            operations.copy(physical, workspaceFile);
            String url = H2Urls.fileUrl(workspaceFile, true);
            Workspace workspace = new Workspace(config, settingsStore, operations, workspaceDir,
                    workspaceFile, url, false, lock);
            lock = null; // transferred
            workspace.targetFile = physical;
            workspace.targetLock = sidecar;
            sidecar = null; // transferred
            try (Connection connection = DriverManager.getConnection(url, "sa", "")) {
                GlobalSettings global = GlobalSettings.load(settingsStore);
                MetadataSchema.initialize(connection, global.defaults(),
                        GlobalSettings.loadDefaultRules(settingsStore));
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

    /** Submits a fetcher task and tracks it so lifecycle operations can cancel and await it. */
    public <T> Future<T> submitFetch(Callable<T> task) {
        checkOpen();
        FutureTask<T> future = new FutureTask<>(task) {
            @Override
            protected void done() {
                fetchFutures.remove(this);
            }
        };
        fetchFutures.add(future);
        try {
            fetcherPool.execute(future);
        } catch (RejectedExecutionException e) {
            fetchFutures.remove(future);
            throw new StorageException("Workspace is closed", e);
        }
        return future;
    }

    public void cancelFetches() {
        for (Future<?> future : new ArrayList<>(fetchFutures)) {
            future.cancel(true);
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
                candidateUrl = H2Urls.fileUrl(candidateFile, false);
                try (Connection candidate = DriverManager.getConnection(candidateUrl, "sa", "")) {
                    try (Statement st = candidate.createStatement()) {
                        st.execute("RUNSCRIPT FROM '" + sqlLiteral(dump.toAbsolutePath().toString()) + "'");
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
                StorageFiles.replaceWithFallback(ops, temp, target);
                ops.forceDirectory(parent);
                verifyWorkspaceOpen();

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
        try (Connection connection = DriverManager.getConnection(dbUrl, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("SHUTDOWN");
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
