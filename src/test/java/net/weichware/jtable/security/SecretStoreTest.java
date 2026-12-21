package net.weichware.jtable.security;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.ConnectionProfile;
import net.weichware.jtable.config.ConnectionProfileRepository;
import net.weichware.jtable.config.SettingsStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.util.Arrays;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecretStoreTest {

    private static SettingsStore initialized(Path root) {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        return store;
    }

    @Test
    void masterPasswordMetadataVerifierAndUnlockRetries(@TempDir Path root) {
        try (SettingsStore store = initialized(root)) {
            SecretStore secrets = new SecretStore(store, 2000);
            assertThat(secrets.hasMasterPassword()).isFalse();
            assertThat(secrets.isUnlocked()).isFalse();
            assertThatThrownBy(() -> secrets.createMasterPassword("short".toCharArray()))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("8");
            assertThatThrownBy(() -> secrets.storeSecret("p1", "password", "pw".toCharArray()))
                    .isInstanceOf(SecretStore.SecretStoreLockedException.class);
            char[] pwd = "correct horse".toCharArray();
            secrets.createMasterPassword(pwd);
            assertThat(pwd).containsOnly('\0'); // cleared after use
            assertThat(secrets.hasMasterPassword()).isTrue();
            assertThat(secrets.isUnlocked()).isTrue();
            assertThat(store.getMeta("kdf_algorithm")).contains(SecretStore.KDF_ALGORITHM);
            assertThat(store.getMeta("kdf_version")).contains("1");
            assertThat(store.getMeta("kdf_iterations")).contains("2000");
            assertThat(store.getMeta("secret_store_version")).contains("1");
            byte[] salt = Base64.getDecoder().decode(store.getMeta("kdf_salt").orElseThrow());
            assertThat(salt).hasSize(SecretStore.SALT_BYTES);
            assertThat(store.getMeta("verifier_ciphertext").orElseThrow()).isNotEqualTo("jtabular-verifier-v1");
            assertThatThrownBy(() -> secrets.createMasterPassword("another password".toCharArray()))
                    .isInstanceOf(IllegalStateException.class);

            secrets.lock();
            assertThat(secrets.isUnlocked()).isFalse();
            char[] wrong = "wrong password".toCharArray();
            assertThatThrownBy(() -> secrets.unlock(wrong))
                    .isInstanceOf(SecretStore.WrongMasterPasswordException.class)
                    .hasMessageContaining("Wrong master password");
            assertThat(wrong).containsOnly('\0');
            assertThat(secrets.isUnlocked()).isFalse();
            char[] right = "correct horse".toCharArray();
            secrets.unlock(right);
            assertThat(right).containsOnly('\0');
            assertThat(secrets.isUnlocked()).isTrue();
        }
    }

    @Test
    void secretsUseUniqueIvAndAadAndChangeMasterPasswordReencrypts(@TempDir Path root) {
        try (SettingsStore store = initialized(root)) {
            SecretStore secrets = new SecretStore(store, 1500);
            secrets.createMasterPassword("master-one".toCharArray());
            char[] secretA = "s3cr3t-A".toCharArray();
            secrets.storeSecret("profile-a", "password", secretA);
            assertThat(secretA).containsOnly('\0');
            char[] secretB = "s3cr3t-A".toCharArray();
            secrets.storeSecret("profile-b", "password", secretB);
            char[] readA = secrets.readSecret("profile-a", "password").orElseThrow();
            assertThat(new String(readA)).isEqualTo("s3cr3t-A");
            Arrays.fill(readA, '\0');
            assertThat(secrets.hasSecret("profile-b", "password")).isTrue();
            assertThat(secrets.readSecret("missing", "password")).isEmpty();
            String[] ivs = new String[2];
            String[] ciphers = new String[2];
            store.query(connection -> {
                try (var ps = connection.prepareStatement(
                        "SELECT profile_id, iv, ciphertext FROM _jtabular_secret_ ORDER BY profile_id")) {
                    try (ResultSet rs = ps.executeQuery()) {
                        int i = 0;
                        while (rs.next()) {
                            ivs[i] = rs.getString(2);
                            ciphers[i] = rs.getString(3);
                            assertThat(ciphers[i]).doesNotContain("s3cr3t-A");
                            i++;
                        }
                    }
                }
                return null;
            });
            assertThat(ivs[0]).isNotEqualTo(ivs[1]);
            assertThat(ciphers[0]).isNotEqualTo(ciphers[1]);

            // Moving ciphertext to another profile breaks AAD binding.
            store.query(connection -> {
                try (var ps = connection.prepareStatement(
                        "UPDATE _jtabular_secret_ SET profile_id = 'profile-c' WHERE profile_id = 'profile-a'")) {
                    ps.executeUpdate();
                }
                return null;
            });
            assertThatThrownBy(() -> secrets.readSecret("profile-c", "password"))
                    .isInstanceOf(SecretStore.SecretStoreException.class)
                    .hasMessageContaining("decrypt");
            // Restore row for subsequent tests.
            store.query(connection -> {
                try (var ps = connection.prepareStatement(
                        "UPDATE _jtabular_secret_ SET profile_id = 'profile-a' WHERE profile_id = 'profile-c'")) {
                    ps.executeUpdate();
                }
                return null;
            });

            // Wrong old master password leaves secrets unchanged.
            assertThatThrownBy(() -> secrets.changeMasterPassword("bad-old-pass".toCharArray(),
                    "master-two".toCharArray()))
                    .isInstanceOf(SecretStore.WrongMasterPasswordException.class);
            assertThat(new String(secrets.readSecret("profile-a", "password").orElseThrow()))
                    .isEqualTo("s3cr3t-A");

            String saltBefore = store.getMeta("kdf_salt").orElseThrow();
            String verifierBefore = store.getMeta("verifier_ciphertext").orElseThrow();
            secrets.changeMasterPassword("master-one".toCharArray(), "master-two".toCharArray());
            assertThat(store.getMeta("kdf_salt").orElseThrow()).isNotEqualTo(saltBefore);
            assertThat(store.getMeta("verifier_ciphertext").orElseThrow()).isNotEqualTo(verifierBefore);
            assertThat(secrets.isUnlocked()).isTrue();
            assertThat(new String(secrets.readSecret("profile-a", "password").orElseThrow()))
                    .isEqualTo("s3cr3t-A");
            char[] readB = secrets.readSecret("profile-b", "password").orElseThrow();
            assertThat(new String(readB)).isEqualTo("s3cr3t-A");
            Arrays.fill(readB, '\0');
            secrets.lock();
            assertThatThrownBy(() -> secrets.unlock("master-one".toCharArray()))
                    .isInstanceOf(SecretStore.WrongMasterPasswordException.class);
            secrets.unlock("master-two".toCharArray());
            assertThat(secrets.isUnlocked()).isTrue();
            assertThat(secrets.readSecret("missing", "password")).isEmpty();
        }
    }

    @Test
    void changeMasterPasswordFailureLeavesOldStoreIntact(@TempDir Path root) {
        try (SettingsStore store = initialized(root)) {
            SecretStore secrets = new SecretStore(store, 1000);
            secrets.createMasterPassword("old-master".toCharArray());
            secrets.storeSecret("p1", "password", "secret-value".toCharArray());
            String saltBefore = store.getMeta("kdf_salt").orElseThrow();
            String verifierBefore = store.getMeta("verifier_ciphertext").orElseThrow();
            // Tamper one ciphertext so re-encryption fails mid-change.
            store.query(connection -> {
                try (var ps = connection.prepareStatement(
                        "UPDATE _jtabular_secret_ SET ciphertext = 'AAAA' WHERE profile_id = 'p1'")) {
                    ps.executeUpdate();
                }
                return null;
            });
            assertThatThrownBy(() -> secrets.changeMasterPassword("old-master".toCharArray(),
                    "new-master".toCharArray()))
                    .isInstanceOf(SecretStore.SecretStoreException.class);
            assertThat(store.getMeta("kdf_salt").orElseThrow()).isEqualTo(saltBefore);
            assertThat(store.getMeta("verifier_ciphertext").orElseThrow()).isEqualTo(verifierBefore);
            secrets.lock();
            secrets.unlock("old-master".toCharArray());
            assertThat(secrets.isUnlocked()).isTrue();
        }
    }

    @Test
    void defaultIterationsResetDeletesSecretsAndClearsRememberFlags(@TempDir Path root) throws Exception {
        try (SettingsStore store = initialized(root)) {
            SecretStore secrets = new SecretStore(store);
            secrets.createMasterPassword("master-pass".toCharArray());
            assertThat(store.getMeta("kdf_iterations"))
                    .contains(Integer.toString(SecretStore.INITIAL_ITERATIONS));
            secrets.storeSecret("p1", "password", "db-pass".toCharArray());
            ConnectionProfileRepository repo = new ConnectionProfileRepository(store);
            ConnectionProfile saved = repo.save(new ConnectionProfile("", "Test", "h2", "", "", "",
                    "jdbc:h2:mem:test", "sa", true, null));
            assertThat(saved.secretRef()).isEqualTo("password");
            secrets.storeSecret(saved.id(), "password", "db-pass".toCharArray());
            secrets.deleteAllSecrets();
            assertThat(secrets.hasMasterPassword()).isFalse();
            assertThat(secrets.isUnlocked()).isFalse();
            assertThat(secrets.hasSecret("p1", "password")).isFalse();
            assertThat(repo.find(saved.id()).orElseThrow().rememberPassword()).isFalse();
            assertThat(repo.find(saved.id()).orElseThrow().secretRef()).isNull();
            // Can create a fresh master password after reset.
            secrets.createMasterPassword("new-master".toCharArray());
            assertThat(secrets.hasMasterPassword()).isTrue();
        }
    }
}
