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
            assertThat(meta(store, "kdf_algorithm")).contains(SecretStore.KDF_ALGORITHM);
            assertThat(meta(store, "kdf_version")).contains("1");
            assertThat(meta(store, "kdf_iterations")).contains("2000");
            assertThat(meta(store, "secret_store_version")).contains("1");
            byte[] salt = Base64.getDecoder().decode(meta(store, "kdf_salt").orElseThrow());
            assertThat(salt).hasSize(SecretStore.SALT_BYTES);
            assertThat(meta(store, "verifier_ciphertext").orElseThrow()).isNotEqualTo("jtabular-verifier-v1");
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
            var secretsNode = store.readDocument(SettingsStore.SECRETS_FILE).path("secrets");
            int index = 0;
            for (String profile : java.util.List.of("profile-a", "profile-b")) {
                var entry = secretsNode.path(profile).path("password");
                ivs[index] = entry.path("iv").asText();
                ciphers[index] = entry.path("ciphertext").asText();
                assertThat(ciphers[index]).doesNotContain("s3cr3t-A");
                index++;
            }
            assertThat(ivs[0]).isNotEqualTo(ivs[1]);
            assertThat(ciphers[0]).isNotEqualTo(ciphers[1]);

            // Moving ciphertext to another profile breaks AAD binding.
            store.updateDocument(SettingsStore.SECRETS_FILE, doc -> {
                var nodes = doc.withObject("/secrets");
                nodes.set("profile-c", nodes.get("profile-a"));
                nodes.remove("profile-a");
                return null;
            });
            assertThatThrownBy(() -> secrets.readSecret("profile-c", "password"))
                    .isInstanceOf(SecretStore.SecretStoreException.class)
                    .hasMessageContaining("decrypt");
            // Restore entry for subsequent assertions.
            store.updateDocument(SettingsStore.SECRETS_FILE, doc -> {
                var nodes = doc.withObject("/secrets");
                nodes.set("profile-a", nodes.get("profile-c"));
                nodes.remove("profile-c");
                return null;
            });

            // Wrong old master password leaves secrets unchanged.
            assertThatThrownBy(() -> secrets.changeMasterPassword("bad-old-pass".toCharArray(),
                    "master-two".toCharArray()))
                    .isInstanceOf(SecretStore.WrongMasterPasswordException.class);
            assertThat(new String(secrets.readSecret("profile-a", "password").orElseThrow()))
                    .isEqualTo("s3cr3t-A");

            String saltBefore = meta(store, "kdf_salt").orElseThrow();
            String verifierBefore = meta(store, "verifier_ciphertext").orElseThrow();
            secrets.changeMasterPassword("master-one".toCharArray(), "master-two".toCharArray());
            assertThat(meta(store, "kdf_salt").orElseThrow()).isNotEqualTo(saltBefore);
            assertThat(meta(store, "verifier_ciphertext").orElseThrow()).isNotEqualTo(verifierBefore);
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
            String saltBefore = meta(store, "kdf_salt").orElseThrow();
            String verifierBefore = meta(store, "verifier_ciphertext").orElseThrow();
            // Tamper one ciphertext so re-encryption fails mid-change.
            store.updateDocument(SettingsStore.SECRETS_FILE, doc -> {
                ((com.fasterxml.jackson.databind.node.ObjectNode) doc.path("secrets").path("p1")
                        .path("password")).put("ciphertext", "AAAA");
                return null;
            });
            assertThatThrownBy(() -> secrets.changeMasterPassword("old-master".toCharArray(),
                    "new-master".toCharArray()))
                    .isInstanceOf(SecretStore.SecretStoreException.class);
            assertThat(meta(store, "kdf_salt").orElseThrow()).isEqualTo(saltBefore);
            assertThat(meta(store, "verifier_ciphertext").orElseThrow()).isEqualTo(verifierBefore);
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
            assertThat(meta(store, "kdf_iterations"))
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

    private static java.util.Optional<String> meta(SettingsStore store, String key) {
        com.fasterxml.jackson.databind.JsonNode node = store.readDocument(SettingsStore.SECRETS_FILE)
                .path("meta").path(key);
        return node.isTextual() ? java.util.Optional.of(node.asText()) : java.util.Optional.empty();
    }
}
