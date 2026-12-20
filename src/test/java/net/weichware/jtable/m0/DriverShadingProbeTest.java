package net.weichware.jtable.m0;

import net.weichware.jtable.security.Sha256;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.ServiceLoader;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** M0 checklist item 11: SHA-256 pins, fixture driver child classloader, shaded jar services. */
class DriverShadingProbeTest {

    @Test
    void bundledDriverServicesAreVisibleOnTestClasspath() {
        List<String> names = ServiceLoader.load(Driver.class).stream()
                .map(p -> p.type().getName())
                .toList();
        assertThat(names).contains(
                "org.h2.Driver",
                "org.postgresql.Driver",
                "org.sqlite.JDBC",
                "org.mariadb.jdbc.Driver");
    }

    @Test
    void sha256KnownVectorAndPinMatching(@TempDir Path tempDir) throws Exception {
        assertThat(Sha256.hashHex("abc".getBytes(StandardCharsets.UTF_8)))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        Path file = tempDir.resolve("blob.bin");
        Files.writeString(file, "content");
        String pin = Sha256.hashHex(file);
        assertThat(Sha256.matchesPin(file, pin)).isTrue();
        assertThat(Sha256.matchesPin(file, pin.toUpperCase())).isTrue();
        assertThat(Sha256.matchesPin(file, "0".repeat(64))).isFalse();
        assertThat(Sha256.matchesPin(file, "not-a-pin")).isFalse();
        assertThat(Sha256.matchesPin(file, null)).isFalse();
        assertThat(Sha256.matchesPin("content".getBytes(StandardCharsets.UTF_8), pin)).isTrue();
    }

    @Test
    void fixtureDriverJarLoadsViaChildClassLoaderAndDirectConnect(@TempDir Path tempDir) throws Exception {
        Path jar = buildFixtureDriverJar(tempDir);
        String pin = Sha256.hashHex(jar);
        assertThat(Sha256.matchesPin(jar, pin)).isTrue();
        assertThat(Sha256.matchesPin(jar, "f".repeat(64))).isFalse();

        // DriverManager does not discover drivers from a child URLClassLoader.
        assertThatThrownBy(() -> DriverManager.getConnection("jdbc:fixture:test"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("No suitable driver");

        try (URLClassLoader loader = new URLClassLoader(new URL[]{jar.toUri().toURL()},
                ClassLoader.getPlatformClassLoader())) {
            Class<?> driverClass = Class.forName("fixture.FixtureDriver", true, loader);
            Driver driver = (Driver) driverClass.getDeclaredConstructor().newInstance();
            assertThat(driver.acceptsURL("jdbc:fixture:test")).isTrue();
            assertThat(driver.acceptsURL("jdbc:other:test")).isFalse();
            try (Connection connection = driver.connect("jdbc:fixture:test", new Properties())) {
                assertThat(connection).isNotNull();
                assertThat(connection.getCatalog()).isEqualTo("fixture-ok");
            }
        }
        M0Reports.write("driver-fixture-probe.txt", """
                fixture driver jar built and pinned: sha256=%s
                DriverManager discovery: rejected (No suitable driver) as expected
                child URLClassLoader + direct Driver.connect: connected, getCatalog()=fixture-ok
                """.formatted(pin));
    }

    @Test
    void shadedJarContainsMergedServicesAndRunsFromPathWithSpaces(@TempDir Path tempDir) throws Exception {
        Path jarPath = Path.of("target", "jtabular.jar").toAbsolutePath();
        Assumptions.assumeTrue(Files.isRegularFile(jarPath),
                "target/jtabular.jar not built yet; run ./mvnw package first");

        try (ZipFile zip = new ZipFile(jarPath.toFile())) {
            ZipEntry manifestEntry = zip.getEntry("META-INF/MANIFEST.MF");
            assertThat(manifestEntry).isNotNull();
            Manifest manifest = new Manifest(zip.getInputStream(manifestEntry));
            Attributes attrs = manifest.getMainAttributes();
            assertThat(attrs.getValue("Main-Class")).isEqualTo("net.weichware.jtable.app.Main");
            assertThat(attrs.getValue("Multi-Release")).isEqualTo("true");

            ZipEntry services = zip.getEntry("META-INF/services/java.sql.Driver");
            assertThat(services).isNotNull();
            List<String> drivers;
            try (var in = zip.getInputStream(services)) {
                drivers = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines()
                        .map(String::trim).filter(s -> !s.isEmpty()).toList();
            }
            assertThat(drivers).containsExactlyInAnyOrder(
                    "org.h2.Driver", "org.postgresql.Driver", "org.sqlite.JDBC", "org.mariadb.jdbc.Driver");

            List<String> entries = zip.stream().map(ZipEntry::getName).toList();
            assertThat(entries).noneMatch(n -> n.startsWith("META-INF/") && (n.endsWith(".SF")
                    || n.endsWith(".DSA") || n.endsWith(".RSA")));
            assertThat(entries).anyMatch(n -> n.startsWith("META-INF/versions/") && n.endsWith(".class"));
        }

        // Copy to a directory with spaces and run H2/SQLite/driver lookups from the shaded jar.
        Path spacedDir = tempDir.resolve("path with spaces");
        Files.createDirectories(spacedDir);
        Path spacedJar = spacedDir.resolve("jtabular shaded.jar");
        Files.copy(jarPath, spacedJar);
        String testClasses = Path.of("target", "test-classes").toAbsolutePath().toString();
        String cp = spacedJar + java.io.File.pathSeparator + testClasses;
        ProcessRunner.Result result = ProcessRunner.run(List.of(
                ProcessRunner.javaExecutable(), "-Djava.awt.headless=true", "-cp", cp,
                ShadedJarProbeMain.class.getName()), 60);
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output())
                .contains("driver.h2=org.h2.Driver")
                .contains("driver.pg=org.postgresql.Driver")
                .contains("driver.sqlite=org.sqlite.JDBC")
                .contains("driver.mariadb=org.mariadb.jdbc.Driver")
                .contains("h2.result=42")
                .contains("sqlite.version=");
        M0Reports.write("shaded-jar-probe.txt", result.output());
    }

    private static Path buildFixtureDriverJar(Path tempDir) throws IOException {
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
        assertThat(compiler).as("JDK compiler available").isNotNull();
        int rc = compiler.run(null, null, null, "-d", classes.toString(), src.toString());
        assertThat(rc).isZero();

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
            out.putNextEntry(new JarEntry("META-INF/services/java.sql.Driver"));
            out.write("fixture.FixtureDriver\n".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return jar;
    }
}
