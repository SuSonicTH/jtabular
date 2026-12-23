package net.weichware.jtable.security;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.ConnectionProfile;
import net.weichware.jtable.config.ConnectionProfileRepository;
import net.weichware.jtable.config.SettingsStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DriverAndConnectionTest {

    private static Path buildFixtureDriverJar(Path tempDir) throws Exception {
        Path src = tempDir.resolve("src/fixture/FixtureDriver.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, """
                package fixture;
                import java.lang.reflect.Proxy;
                import java.sql.*;
                import java.util.Properties;
                import java.util.logging.Logger;
                public class FixtureDriver implements Driver {
                    public Connection connect(String url, Properties info) throws SQLException {
                        if (!acceptsURL(url)) return null;
                        return (Connection) Proxy.newProxyInstance(FixtureDriver.class.getClassLoader(),
                                new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                                    switch (method.getName()) {
                                        case "getCatalog": return "fixture-ok";
                                        case "toString": return "FixtureConnection";
                                        case "hashCode": return System.identityHashCode(proxy);
                                        case "equals": return proxy == args[0];
                                        case "isClosed": return false;
                                        case "close": return null;
                                        default: throw new UnsupportedOperationException(method.getName());
                                    }
                                });
                    }
                    public boolean acceptsURL(String url) { return url != null && url.startsWith("jdbc:fixture:"); }
                    public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) { return new DriverPropertyInfo[0]; }
                    public int getMajorVersion() { return 1; }
                    public int getMinorVersion() { return 0; }
                    public boolean jdbcCompliant() { return false; }
                    public Logger getParentLogger() { return Logger.getGlobal(); }
                }
                """);
        Path classes = tempDir.resolve("classes");
        Files.createDirectories(classes);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler).isNotNull();
        assertThat(compiler.run(null, null, null, "-d", classes.toString(), src.toString())).isZero();
        Path jar = tempDir.resolve("fixture-driver.jar");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), manifest)) {
            try (Stream<Path> walk = Files.walk(classes)) {
                for (Path file : walk.filter(Files::isRegularFile).toList()) {
                    String name = classes.relativize(file).toString().replace('\\', '/');
                    out.putNextEntry(new JarEntry(name));
                    out.write(Files.readAllBytes(file));
                    out.closeEntry();
                }
            }
        }
        return jar;
    }

    @Test
    void catalogPinsCoordinatesLicensesAndBuildsUrls() {
        assertThat(DriverCatalog.bundled()).extracting(DriverCatalog.DriverEntry::id)
                .containsExactly("h2", "postgresql", "sqlite");
        assertThat(DriverCatalog.downloadable()).extracting(DriverCatalog.DriverEntry::id)
                .contains("mariadb", "mysql", "sqlserver", "duckdb", "oracle", "db2", "snowflake",
                        "firebird", "hsqldb");
        for (DriverCatalog.DriverEntry entry : DriverCatalog.all()) {
            assertThat(entry.sha256()).matches("[0-9a-f]{64}");
            assertThat(entry.licenseName()).isNotBlank();
            assertThat(entry.coordinates()).contains(entry.artifactId() + ":" + entry.version());
            assertThat(entry.mavenUrl()).startsWith("https://repo1.maven.org/maven2/");
        }
        assertThat(DriverCatalog.find("mysql").orElseThrow().bundled()).isFalse();
        DriverCatalog.DriverEntry postgres = DriverCatalog.find("postgresql").orElseThrow();
        assertThat(DriverCatalog.buildUrl(postgres, "", "db.example", "", "app"))
                .isEqualTo("jdbc:postgresql://db.example:5432/app");
        assertThat(DriverCatalog.buildUrl(postgres, "", "db.example", "15432", "app"))
                .isEqualTo("jdbc:postgresql://db.example:15432/app");
        assertThat(DriverCatalog.buildUrl(postgres, "jdbc:postgresql://custom/db", "x", "1", "y"))
                .isEqualTo("jdbc:postgresql://custom/db");
        assertThat(DriverCatalog.buildUrl(DriverCatalog.find("sqlite").orElseThrow(), "", "", "", "/tmp/a.db"))
                .isEqualTo("jdbc:sqlite:/tmp/a.db");
        assertThat(DriverCatalog.buildUrl(DriverCatalog.find("sqlserver").orElseThrow(), "", "host", "", "db"))
                .contains("jdbc:sqlserver://host:1433;databaseName=db");
        assertThat(DriverCatalog.findByProduct("PostgreSQL 16")).isPresent();
        assertThat(DriverCatalog.findByProduct("MySQL")).isPresent();
        assertThat(DriverCatalog.findByProduct("Oracle Database 23ai")).hasValueSatisfying(
                entry -> assertThat(entry.id()).isEqualTo("oracle"));
        assertThat(DriverCatalog.findByProduct("DB2/LINUXX8664")).hasValueSatisfying(
                entry -> assertThat(entry.id()).isEqualTo("db2"));
        assertThat(DriverCatalog.findByProduct("Snowflake")).hasValueSatisfying(
                entry -> assertThat(entry.id()).isEqualTo("snowflake"));
        assertThat(DriverCatalog.findByProduct("Firebird 5.0")).hasValueSatisfying(
                entry -> assertThat(entry.id()).isEqualTo("firebird"));
        assertThat(DriverCatalog.findByProduct("HSQL Database Engine")).hasValueSatisfying(
                entry -> assertThat(entry.id()).isEqualTo("hsqldb"));
        assertThat(DriverCatalog.findByProduct("unknown")).isEmpty();

        DriverCatalog.DriverEntry oracle = DriverCatalog.find("oracle").orElseThrow();
        assertThat(DriverCatalog.buildUrl(oracle, "", "db.example", "", "orcl"))
                .isEqualTo("jdbc:oracle:thin:@//db.example:1521/orcl");
        assertThat(oracle.driverClass()).isEqualTo("oracle.jdbc.OracleDriver");
        assertThat(oracle.bundled()).isFalse();
        assertThat(DriverCatalog.find("mariadb").orElseThrow().bundled()).isFalse();
        assertThat(DriverCatalog.buildUrl(DriverCatalog.find("db2").orElseThrow(), "", "h", "", "d"))
                .isEqualTo("jdbc:db2://h:50000/d");
        assertThat(DriverCatalog.buildUrl(DriverCatalog.find("snowflake").orElseThrow(), "", "acct", "", "d"))
                .isEqualTo("jdbc:snowflake://acct/?db=d");
        assertThat(DriverCatalog.buildUrl(DriverCatalog.find("firebird").orElseThrow(), "", "h", "", "d"))
                .isEqualTo("jdbc:firebirdsql://h:3050/d");
        assertThat(DriverCatalog.buildUrl(DriverCatalog.find("hsqldb").orElseThrow(), "", "h", "", "d"))
                .isEqualTo("jdbc:hsqldb:hsql://h:9001/d");
    }

    @Test
    void downloadsVerifiesHashRecordsMetadataRemovesAndHandlesErrors(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            Path fixtureJar = buildFixtureDriverJar(root.resolve("fixture"));
            byte[] jarBytes = Files.readAllBytes(fixtureJar);
            String sha = Sha256.hashHex(jarBytes);
            DriverCatalog.DriverEntry entry = new DriverCatalog.DriverEntry("fixture", "Fixture Driver",
                    "fixture", "fixture-driver", "1.0", sha, "fixture.FixtureDriver", "jdbc:fixture:{database}",
                    0, DriverCatalog.DatabaseType.POSTGRESQL, "MIT", "https://example.invalid/mit", false);
            DriverDownloadManager manager = new DriverDownloadManager(store, locator,
                    url -> new java.io.ByteArrayInputStream(jarBytes));
            assertThatThrownBy(() -> manager.download(entry, false))
                    .isInstanceOf(DriverDownloadManager.DriverDownloadException.class)
                    .hasMessageContaining("license");
            Path installed = manager.download(entry, true);
            assertThat(installed).isEqualTo(locator.driversDir().resolve(entry.jarFileName()));
            assertThat(Sha256.hashHex(installed)).isEqualTo(sha);
            List<DriverDownloadManager.InstalledDriver> metadata = manager.listInstalled();
            assertThat(metadata).extracting(DriverDownloadManager.InstalledDriver::driverId).contains("fixture");
            assertThat(manager.installedJar(entry)).isEqualTo(installed);

            // Catalog statuses show bundled and available downloadable entries.
            List<DriverDownloadManager.DriverStatus> statuses = manager.statuses();
            assertThat(statuses).anyMatch(s -> s.entry().id().equals("h2")
                    && s.status() == DriverDownloadManager.Status.BUNDLED);
            assertThat(statuses).anyMatch(s -> s.entry().id().equals("mysql")
                    && s.status() == DriverDownloadManager.Status.AVAILABLE);

            // Tampering breaks verification; mismatch download is discarded without installing.
            Files.write(installed, "tampered".getBytes(StandardCharsets.UTF_8));
            assertThatThrownBy(() -> manager.installedJar(entry))
                    .isInstanceOf(DriverDownloadManager.DriverDownloadException.class)
                    .hasMessageContaining("SHA-256");
            Path leftover = locator.driversDir().resolve(entry.jarFileName());
            Files.deleteIfExists(leftover);
            DriverDownloadManager badManager = new DriverDownloadManager(store, locator,
                    url -> new java.io.ByteArrayInputStream("wrong".getBytes(StandardCharsets.UTF_8)));
            assertThatThrownBy(() -> badManager.download(entry, true))
                    .isInstanceOf(DriverDownloadManager.DriverDownloadException.class)
                    .hasMessageContaining("SHA-256 verification failed");
            assertThat(leftover).doesNotExist();
            assertThat(locator.driversDir().toFile().listFiles())
                    .allMatch(f -> !f.getName().contains(".tmp-"));

            DriverDownloadManager offline = new DriverDownloadManager(store, locator, url -> {
                throw new IOException("connection refused");
            });
            assertThatThrownBy(() -> offline.download(entry, true))
                    .isInstanceOf(DriverDownloadManager.DriverDownloadException.class)
                    .hasMessageContaining("offline, proxy, or network error");
            // Cancellation before/during download removes temporaries and installs nothing.
            AtomicBooleanFlag cancelFlag = new AtomicBooleanFlag();
            DriverDownloadManager cancelManager = new DriverDownloadManager(store, locator,
                    url -> new java.io.ByteArrayInputStream(jarBytes));
            cancelFlag.value = true;
            assertThatThrownBy(() -> cancelManager.download(entry, true, null, () -> cancelFlag.value))
                    .isInstanceOf(DriverDownloadManager.DriverDownloadException.class)
                    .hasMessageContaining("cancelled");
            assertThat(leftover).doesNotExist();
            assertThatThrownBy(() -> manager.remove(DriverCatalog.find("h2").orElseThrow()))
                    .isInstanceOf(DriverDownloadManager.DriverDownloadException.class)
                    .hasMessageContaining("bundled");
            manager.remove(entry);
            assertThat(installed).doesNotExist();
            assertThat(manager.listInstalled()).isEmpty();
        }
    }

    @Test
    void connectionProfilesValidatePersistSecretRefsAndDeleteSecrets(@TempDir Path root) {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            ConnectionProfileRepository repo = new ConnectionProfileRepository(store);
            ConnectionProfile saved = repo.save(new ConnectionProfile("", "Local", "sqlite", "", "", "/tmp/db.sqlite",
                    "", "", false, null));
            assertThat(saved.id()).isNotBlank();
            assertThat(saved.secretRef()).isNull();
            assertThat(repo.list()).hasSize(1);
            assertThatThrownBy(() -> repo.save(new ConnectionProfile("", "local", "h2", "", "", "",
                    "jdbc:h2:mem:x", "sa", false, null)))
                    .isInstanceOf(ConnectionProfileRepository.ProfileValidationException.class)
                    .hasMessageContaining("already exists");
            assertThatThrownBy(() -> repo.save(new ConnectionProfile("", "Bad", "unknown", "", "", "",
                    "", "", false, null))).hasMessageContaining("Unknown driver");
            assertThatThrownBy(() -> repo.save(new ConnectionProfile("", "Bad Port", "postgresql", "h", "99999",
                    "db", "", "u", false, null))).hasMessageContaining("Port");
            assertThatThrownBy(() -> repo.save(new ConnectionProfile("", "Missing Host", "postgresql", "",
                    "", "db", "", "u", false, null))).hasMessageContaining("Host");
            assertThatThrownBy(() -> repo.save(new ConnectionProfile("", "No DB", "postgresql", "h", "",
                    "", "", "u", false, null))).hasMessageContaining("database");

            ConnectionProfile remembered = repo.save(saved.withRememberPassword(true, null));
            assertThat(remembered.rememberPassword()).isTrue();
            assertThat(remembered.secretRef()).isEqualTo("password");
            SecretStore secrets = new SecretStore(store, 1000);
            secrets.createMasterPassword("master-pass".toCharArray());
            secrets.storeSecret(remembered.id(), "password", "db-password".toCharArray());
            assertThat(secrets.hasSecret(remembered.id(), "password")).isTrue();
            SecretStore.EncryptedSecret encrypted = secrets.encryptSecret(remembered.id(), "password",
                    "new-db-password".toCharArray());
            ConnectionProfile savedWithSecret = repo.save(remembered, encrypted);
            assertThat(savedWithSecret.rememberPassword()).isTrue();
            char[] readBack = secrets.readSecret(remembered.id(), "password").orElseThrow();
            assertThat(new String(readBack)).isEqualTo("new-db-password");
            java.util.Arrays.fill(readBack, '\0');
            ConnectionProfile disabled = repo.save(remembered.withRememberPassword(false, null));
            assertThat(disabled.rememberPassword()).isFalse();
            assertThat(secrets.hasSecret(remembered.id(), "password")).isFalse();
            repo.save(remembered);
            secrets.storeSecret(remembered.id(), "password", "db-password".toCharArray());
            assertThat(secrets.hasSecret(remembered.id(), "password")).isTrue();
            assertThat(repo.delete(remembered.id())).isTrue();
            assertThat(repo.list()).isEmpty();
            assertThat(secrets.hasSecret(remembered.id(), "password")).isFalse();
        }
    }

    @Test
    void newerSettingsSchemaIsRejectedBeforeAnyDdl(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        Files.createDirectories(locator.configDir());
        String url = net.weichware.jtable.storage.H2Urls.fileUrl(locator.settingsDbBasePath(), false);
        try (Connection c = java.sql.DriverManager.getConnection(url, "sa", "");
             java.sql.Statement st = c.createStatement()) {
            st.executeUpdate(net.weichware.jtable.storage.MetadataSchema.CREATE_META);
            st.executeUpdate("INSERT INTO _jtabular_meta_ VALUES ('schema_version', '99')");
        }
        try (SettingsStore store = new SettingsStore(locator)) {
            assertThatThrownBy(store::initialize).isInstanceOf(SettingsStore.SettingsException.class)
                    .hasMessageContaining("newer jtabular");
        }
        try (Connection c = java.sql.DriverManager.getConnection(url, "sa", "");
             java.sql.Statement st = c.createStatement();
             java.sql.ResultSet rs = st.executeQuery(
                     "SELECT table_name FROM information_schema.tables WHERE table_schema='PUBLIC' "
                             + "ORDER BY table_name")) {
            java.util.List<String> names = new java.util.ArrayList<>();
            while (rs.next()) {
                names.add(rs.getString(1));
            }
            assertThat(names).containsExactly("_JTABULAR_META_");
        }
    }

    @Test
    void settingsSchemaV2MigratesInPlaceToV3WithConnectionSecretAndDriverTables(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        java.nio.file.Files.createDirectories(locator.configDir());
        String url = net.weichware.jtable.storage.H2Urls.fileUrl(locator.settingsDbBasePath(), false);
        try (Connection c = java.sql.DriverManager.getConnection(url, "sa", "");
             java.sql.Statement st = c.createStatement()) {
            st.executeUpdate(net.weichware.jtable.storage.MetadataSchema.CREATE_META);
            st.executeUpdate(net.weichware.jtable.storage.MetadataSchema.CREATE_SETTING);
            st.executeUpdate(net.weichware.jtable.storage.MetadataSchema.CREATE_STYLE_RULE);
            st.executeUpdate("INSERT INTO _jtabular_meta_ VALUES ('schema_version', '2')");
            st.executeUpdate("INSERT INTO _jtabular_meta_ VALUES ('app_version', '0.1.0')");
        }
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            assertThat(store.getMeta("schema_version")).contains("3");
            store.query(c -> {
                try (java.sql.ResultSet rs = c.createStatement().executeQuery(
                        "SELECT table_name FROM information_schema.tables WHERE table_schema='PUBLIC' "
                                + "ORDER BY table_name")) {
                    java.util.List<String> names = new java.util.ArrayList<>();
                    while (rs.next()) {
                        names.add(rs.getString(1));
                    }
                    assertThat(names).contains("_JTABULAR_CONNECTION_", "_JTABULAR_SECRET_",
                            "_JTABULAR_DRIVER_", "_JTABULAR_META_", "_JTABULAR_SETTING_",
                            "_JTABULAR_STYLE_RULE_");
                }
                return null;
            });
            // Newer schema still rejected.
            store.putMeta("schema_version", "99");
        }
        try (SettingsStore newer = new SettingsStore(locator)) {
            assertThatThrownBy(newer::initialize).isInstanceOf(SettingsStore.SettingsException.class)
                    .hasMessageContaining("newer jtabular");
        }
    }

    @Test
    void jdbcConnectionFactoryLoadsDownloadedFixtureDriverAndTestsBundledH2(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator)) {
            store.initialize();
            Path fixtureJar = buildFixtureDriverJar(root.resolve("fixture"));
            byte[] jarBytes = Files.readAllBytes(fixtureJar);
            String sha = Sha256.hashHex(jarBytes);
            DriverCatalog.DriverEntry entry = new DriverCatalog.DriverEntry("fixture", "Fixture Driver",
                    "fixture", "fixture-driver", "1.0", sha, "fixture.FixtureDriver", "jdbc:fixture:{database}",
                    0, DriverCatalog.DatabaseType.POSTGRESQL, "MIT", "https://example.invalid/mit", false);
            DriverDownloadManager downloads = new DriverDownloadManager(store, locator,
                    url -> new java.io.ByteArrayInputStream(jarBytes));
            downloads.download(entry, true);
            JdbcConnectionFactory factory = new JdbcConnectionFactory(store, downloads);
            ConnectionProfile fixtureProfile = new ConnectionProfile("p1", "Fixture", "fixture", "", "", "test",
                    "", "", false, null);
            // The fixture entry is not in the static catalog, so direct factory use requires a catalog entry;
            // verify the catalog-resolved bundled H2 path and child-loader mechanics via installed jar.
            ConnectionProfile h2Profile = new ConnectionProfile("p2", "H2", "h2", "", "", "",
                    "jdbc:h2:mem:factory_test;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE", "sa", false, null);
            char[] password = "secret".toCharArray();
            try (Connection connection = factory.connect(h2Profile, password)) {
                assertThat(connection.isValid(2)).isTrue();
                assertThat(password).containsOnly('\0');
            }
            ConnectionProfile h2TestProfile = new ConnectionProfile("p3", "H2 Test", "h2", "", "", "",
                    "jdbc:h2:mem:factory_test_tc;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE", "sa", false, null);
            char[] testPassword = "another".toCharArray();
            JdbcConnectionFactory.ConnectionInfo info = factory.testConnection(h2TestProfile, testPassword, 5);
            assertThat(info.productName()).containsIgnoringCase("H2");
            assertThat(testPassword).containsOnly('\0');
            assertThat(downloads.installedJar(entry)).exists();
            char[] fixturePassword = "fixture-pass".toCharArray();
            try (Connection fixtureConnection = factory.connect(entry, "jdbc:fixture:test", "u", fixturePassword)) {
                assertThat(fixtureConnection.getCatalog()).isEqualTo("fixture-ok");
                assertThat(fixturePassword).containsOnly('\0');
            }
            // Hash mismatch blocks loading downloaded drivers.
            Files.write(downloads.installedJar(entry), "corrupt".getBytes(StandardCharsets.UTF_8));
            factory.clearDriverCache();
            assertThatThrownBy(() -> factory.connect(entry, "jdbc:fixture:test", "u", null))
                    .isInstanceOf(DriverDownloadManager.DriverDownloadException.class);
            // Re-download, load, then clear cache before removal so Windows jars are unlocked.
            downloads.download(entry, true);
            try (Connection again = factory.connect(entry, "jdbc:fixture:test", "u", null)) {
                assertThat(again.getCatalog()).isEqualTo("fixture-ok");
            }
            factory.clearDriverCache();
            downloads.remove(entry);
            assertThatThrownBy(() -> factory.connect(entry, "jdbc:fixture:test", "u", null))
                    .isInstanceOf(DriverDownloadManager.DriverDownloadException.class);
            factory.close();
        }
    }

    private static final class AtomicBooleanFlag {
        boolean value;
    }
}
