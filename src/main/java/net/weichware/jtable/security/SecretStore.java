package net.weichware.jtable.security;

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
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Master-password protected secret store in {@code settings.db}. Derives a 256-bit key
 * with PBKDF2-HMAC-SHA256 (initial 600,000 iterations, stored in metadata), stores a
 * verifier record encrypted with AES-256-GCM (AAD {@code "verifier"}) and encrypts each
 * connection-profile secret with AES-256-GCM using a fresh 12-byte IV and AAD binding the
 * format version, profile id and field name. Password char arrays are cleared after use;
 * plaintext passwords are never logged or written to the project file.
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

    /** Test/format-version constructor; production uses {@link #INITIAL_ITERATIONS}. */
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

    /** True when a master password/verifier has been initialized in settings.db. */
    public boolean hasMasterPassword() {
        return store.getMeta(META_KDF_SALT).filter(v -> !v.isBlank()).isPresent()
                && store.getMeta(META_VERIFIER_CIPHERTEXT).filter(v -> !v.isBlank()).isPresent();
    }

    public boolean isUnlocked() {
        return sessionKey != null;
    }

    /**
     * Creates the master password/key and verifier. The password must be at least 8 chars.
     * The input char array is cleared before returning.
     */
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
            store.query(connection -> {
                boolean autoCommit = connection.getAutoCommit();
                connection.setAutoCommit(false);
                try {
                    try (PreparedStatement ps = connection.prepareStatement(
                            "SELECT COUNT(*) FROM _jtabular_meta_ WHERE meta_key IN (?, ?)")) {
                        ps.setString(1, META_KDF_SALT);
                        ps.setString(2, META_VERIFIER_CIPHERTEXT);
                        try (ResultSet rs = ps.executeQuery()) {
                            rs.next();
                            if (rs.getInt(1) > 0) {
                                throw new IllegalStateException(
                                        "A master password is already set; use change master password");
                            }
                        }
                    }
                    putMeta(connection, META_VERSION, Integer.toString(SECRET_FORMAT_VERSION));
                    putMeta(connection, META_KDF_VERSION, Integer.toString(KDF_VERSION));
                    putMeta(connection, META_KDF_ALGORITHM, KDF_ALGORITHM);
                    putMeta(connection, META_KDF_ITERATIONS, Integer.toString(useIterations));
                    putMeta(connection, META_KDF_SALT, b64(salt));
                    putMeta(connection, META_VERIFIER_IV, b64(iv));
                    putMeta(connection, META_VERIFIER_CIPHERTEXT, b64(ciphertext));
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
            sessionKey = key;
        } finally {
            clear(password);
        }
    }

    /**
     * Verifies the master password against the stored verifier and caches the derived
     * session key. The input char array is cleared before returning.
     *
     * @throws WrongMasterPasswordException when the password does not match
     */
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

    /** Forgets the cached session key (no stored data is modified). */
    public void lock() {
        sessionKey = null;
    }

    /**
     * Verifies the old master password, derives a new key with a fresh salt and re-encrypts
     * every stored secret plus the verifier atomically in settings.db. Both char arrays are
     * cleared before returning.
     */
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
            // Read/decrypt everything with the old key before touching the store.
            List<SecretRow> oldRows = store.query(SecretStore::readSecretRows);
            List<SecretRow> decrypted = new ArrayList<>();
            try {
                for (SecretRow row : oldRows) {
                    byte[] plain = decryptRaw(oldKey, unb64(row.iv()), aad(row.profileId(), row.fieldName()),
                            unb64(row.ciphertext()));
                    decrypted.add(new SecretRow(row.profileId(), row.fieldName(), null, null, plain));
                }
            } catch (RuntimeException e) {
                for (SecretRow row : decrypted) {
                    if (row.plain() != null) {
                        Arrays.fill(row.plain(), (byte) 0);
                    }
                }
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
                for (SecretRow row : decrypted) {
                    if (row.plain() != null) {
                        Arrays.fill(row.plain(), (byte) 0);
                    }
                }
            }
            byte[] newVerifierIv = randomBytes(IV_BYTES);
            byte[] newVerifier = encryptRaw(newKey, newVerifierIv, AAD_VERIFIER,
                    VERIFIER_PLAINTEXT.getBytes(StandardCharsets.UTF_8));
            store.query(connection -> {
                boolean autoCommit = connection.getAutoCommit();
                connection.setAutoCommit(false);
                try {
                    try (PreparedStatement ps = connection.prepareStatement("DELETE FROM _jtabular_secret_")) {
                        ps.executeUpdate();
                    }
                    try (PreparedStatement ps = connection.prepareStatement(
                            "INSERT INTO _jtabular_secret_ (profile_id, field_name, format_version, iv, ciphertext) "
                                    + "VALUES (?, ?, ?, ?, ?)")) {
                        for (SecretRow row : encryptedRows) {
                            ps.setString(1, row.profileId());
                            ps.setString(2, row.fieldName());
                            ps.setInt(3, SECRET_FORMAT_VERSION);
                            ps.setString(4, row.iv());
                            ps.setString(5, row.ciphertext());
                            ps.addBatch();
                        }
                        ps.executeBatch();
                    }
                    putMeta(connection, META_VERSION, Integer.toString(SECRET_FORMAT_VERSION));
                    putMeta(connection, META_KDF_VERSION, Integer.toString(KDF_VERSION));
                    putMeta(connection, META_KDF_ALGORITHM, KDF_ALGORITHM);
                    putMeta(connection, META_KDF_ITERATIONS, Integer.toString(useIterations));
                    putMeta(connection, META_KDF_SALT, b64(newSalt));
                    putMeta(connection, META_VERIFIER_IV, b64(newVerifierIv));
                    putMeta(connection, META_VERIFIER_CIPHERTEXT, b64(newVerifier));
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
            sessionKey = newKey;
        } finally {
            clear(oldPassword);
            clear(newPassword);
        }
    }

    /** Encrypts and stores (or replaces) one secret; input char array is cleared. */
    public void storeSecret(String profileId, String fieldName, char[] secret) {
        if (profileId == null || profileId.isBlank()) {
            throw new IllegalArgumentException("Profile id is required");
        }
        if (fieldName == null || fieldName.isBlank()) {
            throw new IllegalArgumentException("Secret field name is required");
        }
        if (secret == null) {
            throw new IllegalArgumentException("Secret value is required");
        }
        try {
            SecretKey key = requireUnlocked();
            byte[] iv = randomBytes(IV_BYTES);
            byte[] plain = charsToUtf8(secret);
            byte[] cipher;
            try {
                cipher = encryptRaw(key, iv, aad(profileId, fieldName), plain);
            } finally {
                Arrays.fill(plain, (byte) 0);
            }
            store.query(connection -> {
                try (PreparedStatement ps = connection.prepareStatement(
                        "MERGE INTO _jtabular_secret_ (profile_id, field_name, format_version, iv, ciphertext) "
                                + "KEY (profile_id, field_name) VALUES (?, ?, ?, ?, ?)")) {
                    ps.setString(1, profileId);
                    ps.setString(2, fieldName);
                    ps.setInt(3, SECRET_FORMAT_VERSION);
                    ps.setString(4, b64(iv));
                    ps.setString(5, b64(cipher));
                    ps.executeUpdate();
                }
                return null;
            });
        } finally {
            clear(secret);
        }
    }

    /** Decrypts a stored secret, or returns empty when it does not exist. */
    public Optional<char[]> readSecret(String profileId, String fieldName) {
        SecretKey key = requireUnlocked();
        SecretRow row = store.query(connection -> readSecretRow(connection, profileId, fieldName));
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
        return store.query(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT 1 FROM _jtabular_secret_ WHERE profile_id = ? AND field_name = ?")) {
                ps.setString(1, profileId);
                ps.setString(2, fieldName);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next();
                }
            }
        });
    }

    public void deleteSecret(String profileId, String fieldName) {
        store.query(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM _jtabular_secret_ WHERE profile_id = ? AND field_name = ?")) {
                ps.setString(1, profileId);
                ps.setString(2, fieldName);
                ps.executeUpdate();
            }
            return null;
        });
    }

    /**
     * Deletes all remembered secrets, verifier/KDF metadata and clears remember flags on
     * connection profiles (forgotten master password reset). The cached key is cleared.
     */
    public void deleteAllSecrets() {
        try {
            store.query(connection -> {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                try (java.sql.Statement st = connection.createStatement()) {
                    st.executeUpdate("DELETE FROM _jtabular_secret_");
                    st.executeUpdate("DELETE FROM _jtabular_meta_ WHERE meta_key IN ('" + META_VERSION
                            + "', '" + META_KDF_VERSION + "', '" + META_KDF_ALGORITHM + "', '"
                            + META_KDF_ITERATIONS + "', '" + META_KDF_SALT + "', '" + META_VERIFIER_IV
                            + "', '" + META_VERIFIER_CIPHERTEXT + "')");
                }
                try (java.sql.Statement st = connection.createStatement()) {
                    st.executeUpdate("UPDATE _jtabular_connection_ SET remember_password = FALSE, "
                            + "secret_ref = NULL");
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
        } finally {
            sessionKey = null;
        }
    }

    private SecretKey requireUnlocked() {
        SecretKey key = sessionKey;
        if (key == null) {
            throw new SecretStoreLockedException("Master password is locked; unlock credentials first");
        }
        return key;
    }

    private VerifierParams loadVerifierParams() {
        String kdfVersion = store.getMeta(META_KDF_VERSION)
                .orElseThrow(() -> new SecretStoreException("No master password is set"));
        if (!Integer.toString(KDF_VERSION).equals(kdfVersion)) {
            throw new SecretStoreException("Unsupported secret store KDF version: " + kdfVersion);
        }
        String algorithm = store.getMeta(META_KDF_ALGORITHM)
                .orElseThrow(() -> new SecretStoreException("Missing KDF algorithm metadata"));
        if (!KDF_ALGORITHM.equals(algorithm)) {
            throw new SecretStoreException("Unsupported KDF algorithm: " + algorithm);
        }
        int useIterations;
        try {
            useIterations = Integer.parseInt(store.getMeta(META_KDF_ITERATIONS)
                    .orElseThrow(() -> new SecretStoreException("Missing KDF iterations metadata")));
        } catch (NumberFormatException e) {
            throw new SecretStoreException("Invalid KDF iterations metadata", e);
        }
        if (useIterations <= 0) {
            throw new SecretStoreException("Invalid KDF iterations metadata: " + useIterations);
        }
        byte[] salt = parseMeta(store.getMeta(META_KDF_SALT), "KDF salt");
        byte[] iv = parseMeta(store.getMeta(META_VERIFIER_IV), "verifier IV");
        byte[] cipher = parseMeta(store.getMeta(META_VERIFIER_CIPHERTEXT), "verifier ciphertext");
        return new VerifierParams(salt, iv, cipher, useIterations);
    }

    private int configuredIterations() {
        // Store the fixed initial iteration count; future format migrations may adjust it.
        return iterations;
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
        // Length-prefixed components keep the AAD unambiguous even if ids contain delimiters.
        return "v" + SECRET_FORMAT_VERSION + "|" + profileId.length() + ":" + profileId
                + "|" + fieldName.length() + ":" + fieldName;
    }

    /** Encrypted secret payload for callers storing profile+secret in one repository transaction. */
    public record EncryptedSecret(int formatVersion, String iv, String ciphertext) {
    }

    /**
     * Encrypts a secret without persisting it (caller must be unlocked and owns the char[]
     * array/clears it after use). Intended for atomic profile+secret repository saves.
     */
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

    private static void putMeta(Connection connection, String key, String value) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "MERGE INTO _jtabular_meta_ (meta_key, meta_value) KEY (meta_key) VALUES (?, ?)")) {
            ps.setString(1, key);
            ps.setString(2, value);
            ps.executeUpdate();
        }
    }

    private record VerifierParams(byte[] salt, byte[] iv, byte[] ciphertext, int iterations) {
    }

    private record SecretRow(String profileId, String fieldName, String iv, String ciphertext, byte[] plain) {
    }

    private static List<SecretRow> readSecretRows(Connection connection) throws SQLException {
        List<SecretRow> rows = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT profile_id, field_name, format_version, iv, ciphertext FROM _jtabular_secret_ "
                        + "ORDER BY profile_id, field_name");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                int version = rs.getInt(3);
                if (version != SECRET_FORMAT_VERSION) {
                    throw new SecretStoreException("Unsupported secret format version: " + version);
                }
                rows.add(new SecretRow(rs.getString(1), rs.getString(2), rs.getString(4),
                        rs.getString(5), null));
            }
        }
        return rows;
    }

    private static SecretRow readSecretRow(Connection connection, String profileId, String fieldName)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT format_version, iv, ciphertext FROM _jtabular_secret_ "
                        + "WHERE profile_id = ? AND field_name = ?")) {
            ps.setString(1, profileId);
            ps.setString(2, fieldName);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                int version = rs.getInt(1);
                if (version != SECRET_FORMAT_VERSION) {
                    throw new SecretStoreException("Unsupported secret format version: " + version);
                }
                return new SecretRow(profileId, fieldName, rs.getString(2), rs.getString(3), null);
            }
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
