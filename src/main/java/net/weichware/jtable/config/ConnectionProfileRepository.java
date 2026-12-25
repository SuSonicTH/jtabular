package net.weichware.jtable.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import net.weichware.jtable.security.DriverCatalog;
import net.weichware.jtable.security.SecretStore;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

/**
 * CRUD and validation for foreign-database connection profiles in
 * {@code connections.json}. No password material is stored in this document.
 */
public final class ConnectionProfileRepository {

    private static final ReentrantLock MUTATION_LOCK = new ReentrantLock();

    private final SettingsStore store;

    public ConnectionProfileRepository(SettingsStore store) {
        if (store == null) {
            throw new IllegalArgumentException("Settings store is required");
        }
        this.store = store;
    }

    public List<ConnectionProfile> list() {
        ObjectNode root = store.readDocument(SettingsStore.CONNECTIONS_FILE);
        List<ConnectionProfile> profiles = new ArrayList<>();
        JsonNode array = root.path("profiles");
        if (array.isArray()) {
            for (JsonNode node : array) {
                try {
                    profiles.add(read(node));
                } catch (RuntimeException e) {
                    store.recordReadWarning("Ignored malformed connection profile: " + e.getMessage());
                }
            }
        }
        profiles.sort(Comparator.comparing(ConnectionProfile::name, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(ConnectionProfile::id));
        return List.copyOf(profiles);
    }

    public Optional<ConnectionProfile> find(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        String wanted = id.trim();
        return list().stream().filter(profile -> profile.id().equals(wanted)).findFirst();
    }

    public ConnectionProfile save(ConnectionProfile profile) {
        return save(profile, null);
    }

    /**
     * Saves a profile and optionally replaces its remembered password. A null secret keeps
     * an existing secret when remembering is enabled; disabling remembering deletes it.
     */
    public ConnectionProfile save(ConnectionProfile profile, SecretStore.EncryptedSecret secret) {
        if (profile == null) {
            throw new ProfileValidationException("No connection profile supplied");
        }
        List<String> errors = validate(profile, list());
        if (!errors.isEmpty()) {
            throw new ProfileValidationException(String.join("\n", errors));
        }
        ConnectionProfile normalized = profile;
        if (normalized.id().isBlank()) {
            normalized = normalized.withId(UUID.randomUUID().toString());
        }
        String reference = normalized.rememberPassword() ? "password" : null;
        normalized = normalized.withRememberPassword(normalized.rememberPassword(), reference);
        ConnectionProfile toSave = normalized;
        MUTATION_LOCK.lock();
        try {
            if (toSave.rememberPassword() && secret != null) {
                Optional<SecretStore.EncryptedSecret> previous =
                        SecretStore.readEncryptedSecret(store, toSave.id(), toSave.secretRef());
                SecretStore.putEncryptedSecret(store, toSave.id(), toSave.secretRef(), secret);
                try {
                    saveProfileDocument(toSave);
                } catch (RuntimeException e) {
                    try {
                        SecretStore.restoreEncryptedSecret(store, toSave.id(), toSave.secretRef(), previous);
                    } catch (RuntimeException rollbackFailure) {
                        e.addSuppressed(rollbackFailure);
                    }
                    throw e;
                }
            } else {
                ConnectionProfile previous = find(toSave.id()).orElse(null);
                saveProfileDocument(toSave);
                if (!toSave.rememberPassword()) {
                    try {
                        SecretStore.deleteSecretsForProfile(store, toSave.id());
                    } catch (RuntimeException e) {
                        try {
                            restoreProfile(previous, toSave.id());
                        } catch (RuntimeException rollbackFailure) {
                            e.addSuppressed(rollbackFailure);
                        }
                        throw e;
                    }
                }
            }
            return normalized;
        } finally {
            MUTATION_LOCK.unlock();
        }
    }

    private void saveProfileDocument(ConnectionProfile profile) {
        store.updateDocument(SettingsStore.CONNECTIONS_FILE, root -> {
            List<ConnectionProfile> current = readProfiles(root);
            List<String> errors = validate(profile, current);
            if (!errors.isEmpty()) {
                throw new ProfileValidationException(String.join("\n", errors));
            }
            List<ConnectionProfile> updated = new ArrayList<>();
            boolean replaced = false;
            for (ConnectionProfile existing : current) {
                if (existing.id().equals(profile.id())) {
                    updated.add(profile);
                    replaced = true;
                } else {
                    updated.add(existing);
                }
            }
            if (!replaced) {
                updated.add(profile);
            }
            writeProfiles(root, updated);
            return null;
        });
    }

    private void restoreProfile(ConnectionProfile previous, String failedId) {
        store.updateDocument(SettingsStore.CONNECTIONS_FILE, root -> {
            List<ConnectionProfile> current = readProfiles(root);
            List<ConnectionProfile> restored = new ArrayList<>();
            boolean inserted = false;
            for (ConnectionProfile existing : current) {
                if (existing.id().equals(failedId)) {
                    if (previous != null) {
                        restored.add(previous);
                        inserted = true;
                    }
                } else {
                    restored.add(existing);
                }
            }
            if (previous != null && !inserted) {
                restored.add(previous);
            }
            writeProfiles(root, restored);
            return null;
        });
    }

    /**
     * Deletes a profile and any encrypted secrets belonging to it. Returns true when a
     * profile was deleted.
     */
    public boolean delete(String id) {
        if (id == null || id.isBlank()) {
            return false;
        }
        String target = id.trim();
        MUTATION_LOCK.lock();
        try {
            ConnectionProfile previous = find(target).orElse(null);
            if (previous == null) {
                return false;
            }
            store.updateDocument(SettingsStore.CONNECTIONS_FILE, root -> {
                List<ConnectionProfile> kept = new ArrayList<>();
                for (ConnectionProfile existing : readProfiles(root)) {
                    if (!existing.id().equals(target)) {
                        kept.add(existing);
                    }
                }
                writeProfiles(root, kept);
                return null;
            });
            try {
                SecretStore.deleteSecretsForProfile(store, target);
            } catch (RuntimeException e) {
                try {
                    restoreProfile(previous, target);
                } catch (RuntimeException rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
                throw e;
            }
            return true;
        } finally {
            MUTATION_LOCK.unlock();
        }
    }

    private static List<ConnectionProfile> readProfiles(ObjectNode root) {
        List<ConnectionProfile> profiles = new ArrayList<>();
        JsonNode array = root.path("profiles");
        if (array.isArray()) {
            for (JsonNode node : array) {
                profiles.add(read(node));
            }
        }
        return profiles;
    }

    private static void writeProfiles(ObjectNode root, List<ConnectionProfile> profiles) {
        ArrayNode array = root.putArray("profiles");
        for (ConnectionProfile profile : profiles) {
            array.add(write(profile));
        }
    }

    public static List<String> validate(ConnectionProfile profile, List<ConnectionProfile> existing) {
        List<String> errors = new ArrayList<>();
        if (profile.name().isBlank()) {
            errors.add("Connection name is required");
        } else if (profile.name().length() > 200) {
            errors.add("Connection name must be at most 200 characters");
        }
        for (ConnectionProfile other : existing == null ? List.<ConnectionProfile>of() : existing) {
            if (other.name().equalsIgnoreCase(profile.name())
                    && (profile.id().isBlank() || !other.id().equals(profile.id()))) {
                errors.add("A connection profile named \"" + profile.name() + "\" already exists");
                break;
            }
        }
        Optional<DriverCatalog.DriverEntry> entry = DriverCatalog.find(profile.driverId());
        if (entry.isEmpty()) {
            errors.add("Unknown driver: " + (profile.driverId().isBlank() ? "(none)" : profile.driverId()));
        }
        if (!profile.port().isBlank()) {
            try {
                int port = Integer.parseInt(profile.port());
                if (port < 1 || port > 65535) {
                    errors.add("Port must be between 1 and 65535");
                }
            } catch (NumberFormatException e) {
                errors.add("Port must be a number between 1 and 65535");
            }
        }
        if (profile.url().isBlank()) {
            if (profile.database().isBlank()) {
                errors.add("Enter a JDBC URL or a database/path");
            }
            if (entry.isPresent()) {
                DriverCatalog.DatabaseType type = entry.get().databaseType();
                if ((type == DriverCatalog.DatabaseType.POSTGRESQL || type == DriverCatalog.DatabaseType.MARIADB
                        || type == DriverCatalog.DatabaseType.MYSQL
                        || type == DriverCatalog.DatabaseType.SQLSERVER
                        || type == DriverCatalog.DatabaseType.ORACLE
                        || type == DriverCatalog.DatabaseType.DB2
                        || type == DriverCatalog.DatabaseType.SNOWFLAKE
                        || type == DriverCatalog.DatabaseType.FIREBIRD
                        || type == DriverCatalog.DatabaseType.HSQLDB
                        || type == DriverCatalog.DatabaseType.H2)
                        && profile.host().isBlank()
                        && type != DriverCatalog.DatabaseType.H2) {
                    errors.add("Host is required for " + entry.get().displayName());
                }
            }
        }
        return errors;
    }

    private static ConnectionProfile read(JsonNode node) {
        if (!node.isObject()) {
            throw new IllegalArgumentException("Connection profile entry is not an object");
        }
        return new ConnectionProfile(
                required(node, "id"), required(node, "name"), required(node, "driverId"),
                text(node, "host"), text(node, "port"), text(node, "database"), text(node, "url"),
                text(node, "user"), node.path("rememberPassword").asBoolean(false),
                nullableText(node, "secretRef"));
    }

    private static ObjectNode write(ConnectionProfile profile) {
        ObjectNode node = JsonDocumentStore.MAPPER.createObjectNode();
        node.put("id", profile.id());
        node.put("name", profile.name());
        node.put("driverId", profile.driverId());
        node.put("host", profile.host());
        node.put("port", profile.port());
        node.put("database", profile.database());
        node.put("url", profile.url());
        node.put("user", profile.user());
        node.put("rememberPassword", profile.rememberPassword());
        if (profile.secretRef() == null) {
            node.putNull("secretRef");
        } else {
            node.put("secretRef", profile.secretRef());
        }
        return node;
    }

    private static String required(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException("Connection profile is missing " + field);
        }
        return value.asText();
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? "" : value.asText("");
    }

    private static String nullableText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    /** Unchecked profile validation failure with a user-presentable message. */
    public static final class ProfileValidationException extends RuntimeException {
        public ProfileValidationException(String message) {
            super(message);
        }
    }
}
