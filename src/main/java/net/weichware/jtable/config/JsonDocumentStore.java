package net.weichware.jtable.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import net.weichware.jtable.config.SettingsStore.SettingsException;
import net.weichware.jtable.storage.StorageFiles;
import net.weichware.jtable.storage.StorageOperations;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Small crash-safe JSON document store rooted at the configuration directory.
 *
 * <p>Documents are versioned object nodes. Writes take an in-process lock and an
 * operating-system file lock, reread the current document for read-modify-write updates,
 * then replace the file via a fsynced temporary file and atomic rename. Corrupt documents
 * and documents from newer application versions are never overwritten.</p>
 */
public final class JsonDocumentStore {

    public static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ConcurrentHashMap<Path, ReentrantLock> JVM_LOCKS = new ConcurrentHashMap<>();

    private final Path root;
    private final ReentrantLock jvmLock;

    public JsonDocumentStore(Path root) {
        this.root = root.toAbsolutePath().normalize();
        this.jvmLock = JVM_LOCKS.computeIfAbsent(this.root, ignored -> new ReentrantLock());
    }

    public Path root() {
        return root;
    }

    /** Ensures the root directory exists. */
    public void initialize() {
        try {
            Files.createDirectories(root);
        } catch (IOException e) {
            throw new SettingsException("Cannot create configuration directory " + root + ": " + e.getMessage(), e);
        }
    }

    public Path resolve(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            throw new IllegalArgumentException("Document path is required");
        }
        Path relative = Path.of(relativePath);
        if (relative.isAbsolute()) {
            throw new IllegalArgumentException("Document path must be relative: " + relativePath);
        }
        Path resolved = root.resolve(relative).normalize();
        if (!resolved.startsWith(root) || resolved.equals(root)) {
            throw new IllegalArgumentException("Document path escapes the configuration directory: " + relativePath);
        }
        return resolved;
    }

    /** Reads a document, validating its schema version. Missing documents return empty. */
    public Optional<ObjectNode> read(String relativePath, int supportedVersion) {
        Path path = resolve(relativePath);
        Path readable = Files.exists(path) ? path : backupPath(path);
        if (!Files.exists(readable)) {
            return Optional.empty();
        }
        try {
            String raw = Files.readString(readable, StandardCharsets.UTF_8);
            JsonNode parsed;
            try {
                parsed = MAPPER.readTree(raw);
            } catch (IOException e) {
                throw new SettingsException("Settings document is not valid JSON: " + relativePath
                        + " (" + e.getMessage() + ")", e);
            }
            if (parsed == null || !parsed.isObject()) {
                throw new SettingsException("Settings document must contain a JSON object: " + relativePath);
            }
            ObjectNode object = (ObjectNode) parsed;
            int version = object.path("schemaVersion").asInt(-1);
            if (version < 0) {
                throw new SettingsException("Settings document has no schema version: " + relativePath);
            }
            if (version > supportedVersion) {
                throw new SettingsException("Settings document " + relativePath
                        + " was created by a newer jtabular (schema version " + version
                        + ", supported " + supportedVersion + ")");
            }
            if (version != supportedVersion) {
                throw new SettingsException("Unsupported settings document version " + version
                        + " in " + relativePath + " (expected " + supportedVersion + ")");
            }
            return Optional.of(object);
        } catch (IOException e) {
            throw new SettingsException("Cannot read settings document " + relativePath + ": " + e.getMessage(), e);
        }
    }

    /** Reads a document or returns a fresh versioned object when it does not exist. */
    public ObjectNode readOrNew(String relativePath, int supportedVersion) {
        return read(relativePath, supportedVersion)
                .orElseGet(() -> MAPPER.createObjectNode().put("schemaVersion", supportedVersion));
    }

    /** Writes a complete versioned document through a temporary file and atomic replacement. */
    public void write(String relativePath, ObjectNode document) {
        if (document == null) {
            throw new IllegalArgumentException("Settings document is required");
        }
        validateVersion(document, relativePath);
        Path path = resolve(relativePath);
        jvmLock.lock();
        try {
            Files.createDirectories(path.getParent());
            try (FileChannel ignored = FileChannel.open(lockFile(),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock ignoredLock = ignored.lock()) {
                if (Files.exists(path) || Files.exists(backupPath(path))) {
                    // Never replace an unreadable document or one from a newer application version.
                    read(relativePath, document.path("schemaVersion").asInt(-1));
                }
                writeUnlocked(path, document);
                Files.deleteIfExists(backupPath(path));
            }
        } catch (IOException e) {
            throw new SettingsException("Cannot write settings document " + relativePath + ": " + e.getMessage(), e);
        } finally {
            jvmLock.unlock();
        }
    }

    /**
     * Atomically updates a document under the configuration lock. The update function receives
     * the freshly reread document (or a new empty versioned object), so concurrent writers do
     * not lose one another's changes. Returning {@code null} deletes the document.
     */
    public <T> T update(String relativePath, int supportedVersion, Function<ObjectNode, T> update) {
        Path path = resolve(relativePath);
        jvmLock.lock();
        try {
            Files.createDirectories(root);
            Files.createDirectories(path.getParent());
            try (FileChannel channel = FileChannel.open(lockFile(),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock ignored = channel.lock()) {
                ObjectNode current = read(relativePath, supportedVersion)
                        .orElseGet(() -> MAPPER.createObjectNode().put("schemaVersion", supportedVersion));
                T result = update.apply(current);
                validateVersion(current, relativePath);
                writeUnlocked(path, current);
                Files.deleteIfExists(backupPath(path));
                return result;
            }
        } catch (IOException e) {
            throw new SettingsException("Cannot update settings document " + relativePath + ": " + e.getMessage(), e);
        } finally {
            jvmLock.unlock();
        }
    }

    /** Lists versioned JSON objects directly below a relative directory, sorted by filename. */
    public List<ObjectNode> list(String relativeDirectory, int supportedVersion) {
        List<ObjectNode> result = new ArrayList<>();
        for (String relative : documentNames(relativeDirectory)) {
            read(relative, supportedVersion).ifPresent(result::add);
        }
        return List.copyOf(result);
    }

    /** Lists documents, reporting malformed/newer files instead of hiding valid siblings. */
    public List<ObjectNode> listLenient(String relativeDirectory, int supportedVersion,
                                        java.util.function.Consumer<SettingsException> warning) {
        List<ObjectNode> result = new ArrayList<>();
        for (String relative : documentNames(relativeDirectory)) {
            try {
                read(relative, supportedVersion).ifPresent(result::add);
            } catch (SettingsException e) {
                if (warning != null) {
                    warning.accept(e);
                }
            }
        }
        return List.copyOf(result);
    }

    /**
     * Returns primary documents plus backup-only documents left by an interrupted fallback
     * replace. When both exist the primary is authoritative and appears once.
     */
    private List<String> documentNames(String relativeDirectory) {
        Path directory = resolve(relativeDirectory);
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        java.util.TreeSet<String> names = new java.util.TreeSet<>();
        try (Stream<Path> files = Files.list(directory)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String filename = file.getFileName().toString();
                if (filename.startsWith(".")) {
                    continue;
                }
                String documentName;
                if (filename.endsWith(".json.bak")) {
                    documentName = filename.substring(0, filename.length() - ".bak".length());
                } else if (filename.endsWith(".json")) {
                    documentName = filename;
                } else {
                    continue;
                }
                names.add(documentName);
            }
        } catch (IOException e) {
            throw new SettingsException("Cannot list settings documents in " + relativeDirectory
                    + ": " + e.getMessage(), e);
        }
        List<String> result = new ArrayList<>();
        String prefix = relativeDirectory.replace('\\', '/');
        for (String name : names) {
            result.add(prefix + "/" + name);
        }
        return List.copyOf(result);
    }

    /** Deletes a document if present. */
    public boolean delete(String relativePath) {
        Path path = resolve(relativePath);
        jvmLock.lock();
        try {
            Files.createDirectories(root);
            try (FileChannel ignored = FileChannel.open(lockFile(),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock ignoredLock = ignored.lock()) {
                boolean deleted = Files.deleteIfExists(path);
                boolean backupDeleted = Files.deleteIfExists(backupPath(path));
                return deleted || backupDeleted;
            }
        } catch (IOException e) {
            throw new SettingsException("Cannot delete settings document " + relativePath + ": " + e.getMessage(), e);
        } finally {
            jvmLock.unlock();
        }
    }

    private Path lockFile() {
        return root.resolve(".settings.lock");
    }

    private static Path backupPath(Path path) {
        return path.resolveSibling(path.getFileName() + ".bak");
    }

    private void writeUnlocked(Path path, ObjectNode document) throws IOException {
        byte[] bytes = (MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(document) + "\n")
                .getBytes(StandardCharsets.UTF_8);
        Path temporary = Files.createTempFile(path.getParent(), "." + path.getFileName() + ".", ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            restrictPermissions(temporary);
            StorageFiles.replaceWithFallback(StorageOperations.defaults(), temporary, path);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void restrictPermissions(Path path) {
        try {
            if (Files.getFileStore(path).supportsFileAttributeView("posix")) {
                Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
            }
        } catch (IOException | UnsupportedOperationException ignored) {
            // Best effort on filesystems without POSIX permissions.
        }
    }

    private static void validateVersion(ObjectNode document, String relativePath) {
        int version = document.path("schemaVersion").asInt(-1);
        if (version != SettingsStore.SCHEMA_VERSION) {
            throw new SettingsException("Refusing to write settings document " + relativePath
                    + " with unsupported schema version " + version);
        }
    }
}
