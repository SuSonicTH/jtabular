package net.weichware.jtable.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import net.weichware.jtable.config.JsonDocumentStore;
import net.weichware.jtable.config.SettingsStore;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

/**
 * Master-password protected encrypted credential vault in {@code secrets.json}. Only
 * ciphertext, IVs, KDF metadata and AAD-bound profile/field identifiers are stored; plaintext
 * passwords never enter the general settings document and are never logged.
 */
public final class SecretStore implements AutoCloseable {

    public static final String KDF_ALGORITHM = "PBKDF2WithHmacSHA256";
    public static final int INITIAL_ITERATIONS = 600_000;
    public static final int SALT_BYTES = 16;
    public static final int IV_BYTES = 12;
    public static final int TAG_BITS = 128;
    public static final int KDF_VERSION = 1;
    public static final int SECRET_FORMAT_VERSION = 1;
    public static final int MIN_PASSWORD_LENGTH = 8;
    public static final String PASSWORD_FIELD = "password";
    private static final String AES_TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String VERIFIER_PLAINTEXT = "jtabular-verifier-v1";
    private static final String AAD_VERIFIER = "verifier";

    private static final String META_VERSION = "secret_store_version";
    private static final String META_KDF_VERSION = "kdf_version";
    private static final String META_KDF_ALGORITHM = "kdf_algorithm";
    private static final String META_KDF_ITERATIONS = "kdf_iterations";
    private static final String META_KDF_SALT = "kdf_salt";
    private static final String META_VERIFIER_IV = "verifier_iv";
    private static final String META_VERIFIER_CIPHERTEXT = "verifier_ciphertext";

    private final SettingsStore store;
    private final SecureRandom random = new SecureRandom();
    private final int iterations;

    private volatile SecretKey sessionKey;

    public SecretStore(SettingsStore store) {
        this(store, INITIAL_ITERATIONS);
    }

    SecretStore(SettingsStore store, int iterations) {
        if (store == null) {
            throw new IllegalArgumentException("Settings store is required");
        }
        if (iterations <= 0) {
            throw new IllegalArgumentException("KDF iterations must be positive");
        }
        this.store = store;
        this.iterations = iterations;
    }

    public boolean hasMasterPassword() {
        ObjectNode root = Vault.read(store);
        return hasText(root.path("meta"), META_KDF_SALT)
                && hasText(root.path("meta"), META_VERIFIER_CIPHERTEXT);
    }

    public boolean isUnlocked() {
        return sessionKey != null;
    }

    public void createMasterPassword(char[] password) {
        if (password == null) {
            throw new IllegalArgumentException("Master password is required");
        }
        try {
            validateMasterPassword(password);
            if (hasMasterPassword()) {
                throw new IllegalStateException("A master password is already set; use change master password");
            }
            byte[] salt = randomBytes(SALT_BYTES);
            int useIterations = configuredIterations();
            SecretKey key = deriveKey(password, salt, useIterations);
            byte[] iv = randomBytes(IV_BYTES);
            byte[] ciphertext = encryptRaw(key, iv, AAD_VERIFIER,
                    VERIFIER_PLAINTEXT.getBytes(StandardCharsets.UTF_8));
            Vault.update(store, root -> {
                ObjectNode meta = root.putObject("meta");
                if (meta.hasNonNull(META_KDF_SALT) && !meta.path(META_KDF_SALT).asText("").isBlank()) {
                    throw new IllegalStateException(
                            "A master password is already set; use change master password");
                }
                putMeta(meta, META_VERSION, Integer.toString(SECRET_FORMAT_VERSION));
                putMeta(meta, META_KDF_VERSION, Integer.toString(KDF_VERSION));
                putMeta(meta, META_KDF_ALGORITHM, KDF_ALGORITHM);
                putMeta(meta, META_KDF_ITERATIONS, Integer.toString(useIterations));
                putMeta(meta, META_KDF_SALT, b64(salt));
                putMeta(meta, META_VERIFIER_IV, b64(iv));
                putMeta(meta, META_VERIFIER_CIPHERTEXT, b64(ciphertext));
                return null;
            });
            sessionKey = key;
        } finally {
            clear(password);
        }
    }

    public void unlock(char[] password) {
        if (password == null) {
            throw new IllegalArgumentException("Master password is required");
        }
        try {
            VerifierParams params = loadVerifierParams();
            SecretKey key = deriveKey(password, params.salt(), params.iterations());
            try {
                byte[] plain = decryptRaw(key, params.iv(), AAD_VERIFIER, params.ciphertext());
                if (!MessageDigest.isEqual(plain, VERIFIER_PLAINTEXT.getBytes(StandardCharsets.UTF_8))) {
                    throw new WrongMasterPasswordException("Wrong master password");
                }
            } catch (WrongMasterPasswordException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new WrongMasterPasswordException("Wrong master password", e);
            }
            sessionKey = key;
        } finally {
            clear(password);
        }
    }

    public void lock() {
        sessionKey = null;
    }

    public void changeMasterPassword(char[] oldPassword, char[] newPassword) {
        if (oldPassword == null || newPassword == null) {
            throw new IllegalArgumentException("Old and new master passwords are required");
        }
        try {
            VerifierParams params = loadVerifierParams();
            SecretKey oldKey = deriveKey(oldPassword, params.salt(), params.iterations());
            try {
                byte[] plain = decryptRaw(oldKey, params.iv(), AAD_VERIFIER, params.ciphertext());
                if (!MessageDigest.isEqual(plain, VERIFIER_PLAINTEXT.getBytes(StandardCharsets.UTF_8))) {
                    throw new WrongMasterPasswordException("Wrong master password");
                }
            } catch (WrongMasterPasswordException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new WrongMasterPasswordException("Wrong master password", e);
            }
            validateMasterPassword(newPassword);
            ObjectNode snapshot = Vault.read(store).deepCopy();
            List<SecretRow> oldRows = Vault.rowsFrom(snapshot.path("secrets"));
            List<SecretRow> decrypted = new ArrayList<>();
            try {
                for (SecretRow row : oldRows) {
                    byte[] plain = decryptRaw(oldKey, unb64(row.iv()), aad(row.profileId(), row.fieldName()),
                            unb64(row.ciphertext()));
                    decrypted.add(new SecretRow(row.profileId(), row.fieldName(), null, null, plain));
                }
            } catch (RuntimeException e) {
                clearRows(decrypted);
                throw e;
            }
            byte[] newSalt = randomBytes(SALT_BYTES);
            int useIterations = params.iterations();
            SecretKey newKey = deriveKey(newPassword, newSalt, useIterations);
            List<SecretRow> encryptedRows = new ArrayList<>();
            try {
                for (SecretRow row : decrypted) {
                    byte[] newIv = randomBytes(IV_BYTES);
                    byte[] cipher = encryptRaw(newKey, newIv, aad(row.profileId(), row.fieldName()),
                            row.plain());
                    encryptedRows.add(new SecretRow(row.profileId(), row.fieldName(), b64(newIv), b64(cipher), null));
                }
            } finally {
                clearRows(decrypted);
            }
            byte[] newVerifierIv = randomBytes(IV_BYTES);
            byte[] newVerifier = encryptRaw(newKey, newVerifierIv, AAD_VERIFIER,
                    VERIFIER_PLAINTEXT.getBytes(StandardCharsets.UTF_8));
            List<SecretRow> finalRows = List.copyOf(encryptedRows);
            Vault.update(store, root -> {
                if (!root.path("meta").equals(snapshot.path("meta"))
                        || !root.path("secrets").equals(snapshot.path("secrets"))) {
                    throw new SecretStoreException(
                            "Credential vault changed while changing the master password; try again");
                }
                ObjectNode meta = root.putObject("meta");
                putMeta(meta, META_VERSION, Integer.toString(SECRET_FORMAT_VERSION));
                putMeta(meta, META_KDF_VERSION, Integer.toString(KDF_VERSION));
                putMeta(meta, META_KDF_ALGORITHM, KDF_ALGORITHM);
                putMeta(meta, META_KDF_ITERATIONS, Integer.toString(useIterations));
                putMeta(meta, META_KDF_SALT, b64(newSalt));
                putMeta(meta, META_VERIFIER_IV, b64(newVerifierIv));
                putMeta(meta, META_VERIFIER_CIPHERTEXT, b64(newVerifier));
                ObjectNode secrets = root.putObject("secrets");
                for (SecretRow row : finalRows) {
                    writeRow(secrets, row);
                }
                return null;
            });
            sessionKey = newKey;
        } finally {
            clear(oldPassword);
            clear(newPassword);
        }
    }

    public void storeSecret(String profileId, String fieldName, char[] secret) {
        if (secret == null) {
            throw new IllegalArgumentException("Secret value is required");
        }
        try {
            EncryptedSecret encrypted = encryptSecret(profileId, fieldName, secret);
            putEncryptedSecret(store, profileId, fieldName, encrypted);
        } finally {
            clear(secret);
        }
    }

    public Optional<char[]> readSecret(String profileId, String fieldName) {
        SecretKey key = requireUnlocked();
        SecretRow row = Vault.readRow(store, profileId, fieldName);
        if (row == null) {
            return Optional.empty();
        }
        try {
            byte[] plain = decryptRaw(key, unb64(row.iv()), aad(profileId, fieldName), unb64(row.ciphertext()));
            char[] chars = utf8ToChars(plain);
            Arrays.fill(plain, (byte) 0);
            return Optional.of(chars);
        } catch (RuntimeException e) {
            throw new SecretStoreException("Could not decrypt stored secret for profile "
                    + profileId + " (wrong master password or corrupted secret store)", e);
        }
    }

    public boolean hasSecret(String profileId, String fieldName) {
        return Vault.readRow(store, profileId, fieldName) != null;
    }

    public void deleteSecret(String profileId, String fieldName) {
        Vault.update(store, root -> {
            JsonNode secretsNode = root.get("secrets");
            if (secretsNode instanceof ObjectNode secrets) {
                JsonNode profileNode = secrets.get(profileId);
                if (profileNode instanceof ObjectNode profile) {
                    profile.remove(fieldName);
                    if (profile.isEmpty()) {
                        secrets.remove(profileId);
                    }
                }
            }
            return null;
        });
    }

    /** Deletes all remembered secrets, verifier/KDF metadata and clears remember flags. */
    public void deleteAllSecrets() {
        try {
            Vault.update(store, root -> {
                root.putObject("meta");
                root.putObject("secrets");
                return null;
            });
            store.updateDocument(SettingsStore.CONNECTIONS_FILE, root -> {
                JsonNode profiles = root.get("profiles");
                if (profiles != null && profiles.isArray()) {
                    for (JsonNode profile : profiles) {
                        if (profile instanceof ObjectNode node) {
                            node.put("rememberPassword", false);
                            node.putNull("secretRef");
                        }
                    }
                }
                return null;
            });
        } finally {
            sessionKey = null;
        }
    }

    /** Persists an already-encrypted secret without exposing plaintext to the vault document. */
    public static void putEncryptedSecret(SettingsStore store, String profileId, String fieldName,
                                         EncryptedSecret encrypted) {
        if (profileId == null || profileId.isBlank() || fieldName == null || fieldName.isBlank()) {
            throw new IllegalArgumentException("Profile id and field name are required");
        }
        if (encrypted == null) {
            throw new IllegalArgumentException("Encrypted secret is required");
        }
        if (encrypted.formatVersion() != SECRET_FORMAT_VERSION) {
            throw new SecretStoreException("Unsupported secret format version: " + encrypted.formatVersion());
        }
        Vault.update(store, root -> {
            writeRow(root.withObject("/secrets"), new SecretRow(profileId, fieldName,
                    encrypted.iv(), encrypted.ciphertext(), null));
            return null;
        });
    }

    /** Returns the stored encrypted payload without decrypting it (used for rollback-safe updates). */
    public static Optional<EncryptedSecret> readEncryptedSecret(SettingsStore store, String profileId,
                                                               String fieldName) {
        SecretRow row = Vault.readRow(store, profileId, fieldName);
        return row == null ? Optional.empty()
                : Optional.of(new EncryptedSecret(SECRET_FORMAT_VERSION, row.iv(), row.ciphertext()));
    }

    /** Restores a previously stored encrypted payload, or removes the field when absent. */
    public static void restoreEncryptedSecret(SettingsStore store, String profileId, String fieldName,
                                              Optional<EncryptedSecret> previous) {
        if (previous.isPresent()) {
            putEncryptedSecret(store, profileId, fieldName, previous.get());
            return;
        }
        if (store.findDocument(SettingsStore.SECRETS_FILE).isEmpty()) {
            return;
        }
        Vault.update(store, root -> {
            JsonNode secrets = root.get("secrets");
            if (secrets instanceof ObjectNode object && object.get(profileId) instanceof ObjectNode profile) {
                profile.remove(fieldName);
                if (profile.isEmpty()) {
                    object.remove(profileId);
                }
            }
            return null;
        });
    }

    /** Deletes every encrypted field belonging to one connection profile. */
    public static void deleteSecretsForProfile(SettingsStore store, String profileId) {
        if (profileId == null || profileId.isBlank()) {
            return;
        }
        if (store.findDocument(SettingsStore.SECRETS_FILE).isEmpty()) {
            return;
        }
        Vault.update(store, root -> {
            JsonNode secrets = root.get("secrets");
            if (secrets instanceof ObjectNode object) {
                object.remove(profileId);
            }
            return null;
        });
    }

    private SecretKey requireUnlocked() {
        SecretKey key = sessionKey;
        if (key == null) {
            throw new SecretStoreLockedException("Master password is locked; unlock credentials first");
        }
        return key;
    }

    private VerifierParams loadVerifierParams() {
        ObjectNode root = Vault.read(store);
        JsonNode meta = root.path("meta");
        String kdfVersion = metaText(meta, META_KDF_VERSION)
                .orElseThrow(() -> new SecretStoreException("No master password is set"));
        if (!Integer.toString(KDF_VERSION).equals(kdfVersion)) {
            throw new SecretStoreException("Unsupported secret store KDF version: " + kdfVersion);
        }
        String algorithm = metaText(meta, META_KDF_ALGORITHM)
                .orElseThrow(() -> new SecretStoreException("Missing KDF algorithm metadata"));
        if (!KDF_ALGORITHM.equals(algorithm)) {
            throw new SecretStoreException("Unsupported KDF algorithm: " + algorithm);
        }
        int useIterations;
        try {
            useIterations = Integer.parseInt(metaText(meta, META_KDF_ITERATIONS)
                    .orElseThrow(() -> new SecretStoreException("Missing KDF iterations metadata")));
        } catch (NumberFormatException e) {
            throw new SecretStoreException("Invalid KDF iterations metadata", e);
        }
        if (useIterations <= 0) {
            throw new SecretStoreException("Invalid KDF iterations metadata: " + useIterations);
        }
        byte[] salt = parseMeta(metaText(meta, META_KDF_SALT), "KDF salt");
        byte[] iv = parseMeta(metaText(meta, META_VERIFIER_IV), "verifier IV");
        byte[] cipher = parseMeta(metaText(meta, META_VERIFIER_CIPHERTEXT), "verifier ciphertext");
        return new VerifierParams(salt, iv, cipher, useIterations);
    }

    private int configuredIterations() {
        return iterations;
    }

    private static Optional<String> metaText(JsonNode meta, String key) {
        JsonNode value = meta.get(key);
        return value != null && value.isTextual() && !value.asText().isBlank()
                ? Optional.of(value.asText()) : Optional.empty();
    }

    private static boolean hasText(JsonNode meta, String key) {
        return metaText(meta, key).isPresent();
    }

    private static byte[] parseMeta(Optional<String> value, String label) {
        String text = value.orElseThrow(() -> new SecretStoreException("Missing " + label + " metadata"));
        try {
            return unb64(text);
        } catch (RuntimeException e) {
            throw new SecretStoreException("Invalid " + label + " metadata", e);
        }
    }

    private static void validateMasterPassword(char[] password) {
        if (password.length < MIN_PASSWORD_LENGTH) {
            throw new IllegalArgumentException("Master password must be at least "
                    + MIN_PASSWORD_LENGTH + " characters");
        }
    }

    private static SecretKey deriveKey(char[] password, byte[] salt, int useIterations) {
        PBEKeySpec spec = new PBEKeySpec(password, salt, useIterations, 256);
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance(KDF_ALGORITHM);
            byte[] encoded = factory.generateSecret(spec).getEncoded();
            try {
                return new SecretKeySpec(encoded, "AES");
            } finally {
                Arrays.fill(encoded, (byte) 0);
            }
        } catch (GeneralSecurityException e) {
            throw new SecretStoreException("Master password key derivation failed: " + e.getMessage(), e);
        } finally {
            spec.clearPassword();
        }
    }

    private static byte[] encryptRaw(SecretKey key, byte[] iv, String aad, byte[] plaintext) {
        try {
            Cipher cipher = Cipher.getInstance(AES_TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(plaintext);
        } catch (GeneralSecurityException e) {
            throw new SecretStoreException("Could not encrypt secret: " + e.getMessage(), e);
        }
    }

    private static byte[] decryptRaw(SecretKey key, byte[] iv, String aad, byte[] ciphertext) {
        try {
            Cipher cipher = Cipher.getInstance(AES_TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(ciphertext);
        } catch (GeneralSecurityException e) {
            throw new WrongMasterPasswordException("Wrong master password or invalid secret", e);
        }
    }

    private static String aad(String profileId, String fieldName) {
        return "v" + SECRET_FORMAT_VERSION + "|" + profileId.length() + ":" + profileId
                + "|" + fieldName.length() + ":" + fieldName;
    }

    public record EncryptedSecret(int formatVersion, String iv, String ciphertext) {
    }

    public EncryptedSecret encryptSecret(String profileId, String fieldName, char[] secret) {
        if (profileId == null || profileId.isBlank()) {
            throw new IllegalArgumentException("Profile id is required");
        }
        if (fieldName == null || fieldName.isBlank()) {
            throw new IllegalArgumentException("Secret field name is required");
        }
        if (secret == null) {
            throw new IllegalArgumentException("Secret value is required");
        }
        SecretKey key = requireUnlocked();
        byte[] iv = randomBytes(IV_BYTES);
        byte[] plain = charsToUtf8(secret);
        byte[] cipher;
        try {
            cipher = encryptRaw(key, iv, aad(profileId, fieldName), plain);
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
        return new EncryptedSecret(SECRET_FORMAT_VERSION, b64(iv), b64(cipher));
    }

    private byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        random.nextBytes(bytes);
        return bytes;
    }

    private static String b64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static byte[] unb64(String text) {
        return Base64.getDecoder().decode(text);
    }

    private static byte[] charsToUtf8(char[] chars) {
        java.nio.ByteBuffer buffer = StandardCharsets.UTF_8.encode(java.nio.CharBuffer.wrap(chars));
        byte[] out = new byte[buffer.remaining()];
        buffer.get(out);
        if (buffer.hasArray()) {
            Arrays.fill(buffer.array(), (byte) 0);
        }
        return out;
    }

    private static char[] utf8ToChars(byte[] bytes) {
        java.nio.CharBuffer buffer = StandardCharsets.UTF_8.decode(java.nio.ByteBuffer.wrap(bytes));
        char[] out = new char[buffer.remaining()];
        buffer.get(out);
        if (buffer.hasArray()) {
            Arrays.fill(buffer.array(), '\0');
        }
        return out;
    }

    public static void clear(char[] value) {
        if (value != null) {
            Arrays.fill(value, '\0');
        }
    }

    private static void clearRows(List<SecretRow> rows) {
        for (SecretRow row : rows) {
            if (row.plain() != null) {
                Arrays.fill(row.plain(), (byte) 0);
            }
        }
    }

    private static void putMeta(ObjectNode meta, String key, String value) {
        meta.put(key, value);
    }

    private static void writeRow(ObjectNode secrets, SecretRow row) {
        JsonNode existingProfile = secrets.get(row.profileId());
        ObjectNode profile = existingProfile instanceof ObjectNode object
                ? object : secrets.putObject(row.profileId());
        JsonNode existingField = profile.get(row.fieldName());
        ObjectNode entry = existingField instanceof ObjectNode object
                ? object : profile.putObject(row.fieldName());
        entry.put("formatVersion", SECRET_FORMAT_VERSION);
        entry.put("iv", row.iv());
        entry.put("ciphertext", row.ciphertext());
    }

    private record VerifierParams(byte[] salt, byte[] iv, byte[] ciphertext, int iterations) {
    }

    private record SecretRow(String profileId, String fieldName, String iv, String ciphertext, byte[] plain) {
    }

    /** JSON access helpers for the encrypted vault document. */
    private static final class Vault {
        private Vault() {
        }

        static ObjectNode read(SettingsStore store) {
            return store.readDocument(SettingsStore.SECRETS_FILE);
        }

        static <T> T update(SettingsStore store, java.util.function.Function<ObjectNode, T> update) {
            return store.updateDocument(SettingsStore.SECRETS_FILE, update);
        }

        static List<SecretRow> readRows(SettingsStore store) {
            return rowsFrom(read(store).path("secrets"));
        }

        static List<SecretRow> rowsFrom(JsonNode secrets) {
            List<SecretRow> rows = new ArrayList<>();
            if (!secrets.isObject()) {
                return List.copyOf(rows);
            }
            var profiles = secrets.fields();
            while (profiles.hasNext()) {
                var profile = profiles.next();
                if (!profile.getValue().isObject()) {
                    throw new SecretStoreException("Malformed encrypted vault profile entry");
                }
                var fields = profile.getValue().fields();
                while (fields.hasNext()) {
                    var field = fields.next();
                    JsonNode entry = field.getValue();
                    int version = entry.path("formatVersion").asInt(-1);
                    if (version != SECRET_FORMAT_VERSION) {
                        throw new SecretStoreException("Unsupported secret format version: " + version);
                    }
                    String iv = entry.path("iv").asText("");
                    String ciphertext = entry.path("ciphertext").asText("");
                    if (iv.isBlank() || ciphertext.isBlank()) {
                        throw new SecretStoreException("Malformed encrypted vault entry");
                    }
                    rows.add(new SecretRow(profile.getKey(), field.getKey(), iv, ciphertext, null));
                }
            }
            return List.copyOf(rows);
        }

        static SecretRow readRow(SettingsStore store, String profileId, String fieldName) {
            JsonNode entry = read(store).path("secrets").path(profileId).path(fieldName);
            if (!entry.isObject()) {
                return null;
            }
            int version = entry.path("formatVersion").asInt(-1);
            if (version != SECRET_FORMAT_VERSION) {
                throw new SecretStoreException("Unsupported secret format version: " + version);
            }
            String iv = entry.path("iv").asText("");
            String ciphertext = entry.path("ciphertext").asText("");
            if (iv.isBlank() || ciphertext.isBlank()) {
                throw new SecretStoreException("Malformed encrypted vault entry");
            }
            return new SecretRow(profileId, fieldName, iv, ciphertext, null);
        }
    }

    @Override
    public void close() {
        lock();
    }

    public static class SecretStoreException extends RuntimeException {
        public SecretStoreException(String message) {
            super(message);
        }

        public SecretStoreException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public static final class SecretStoreLockedException extends SecretStoreException {
        public SecretStoreLockedException(String message) {
            super(message);
        }
    }

    public static final class WrongMasterPasswordException extends SecretStoreException {
        public WrongMasterPasswordException(String message) {
            super(message);
        }

        public WrongMasterPasswordException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
