package net.weichware.jtable.security;

import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.SettingsStore;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

/**
 * Downloads pinned driver jars from Maven Central into {@code <config>/drivers/}, verifies
 * SHA-256 before atomically installing them, records metadata in state/drivers.json and supports
 * removal. Requires explicit license acceptance. Network/proxy/offline failures surface as
 * clear errors; no secrets are involved.
 */
public final class DriverDownloadManager {

    @FunctionalInterface
    public interface DownloadTransport {
        InputStream open(URL url) throws IOException;

        default InputStream open(URL url, BooleanSupplier cancelled) throws IOException {
            return open(url);
        }
    }

    public record InstalledDriver(String driverId, String coordinates, String version,
                                  String fileName, String sha256, String licenseName,
                                  String licenseUrl, String installedAt) {
    }

    public enum Status {
        BUNDLED, DOWNLOADED, AVAILABLE, HASH_MISMATCH
    }

    public record DriverStatus(DriverCatalog.DriverEntry entry, Status status, Path path, String message) {
    }

    public static class DriverDownloadException extends RuntimeException {
        public DriverDownloadException(String message) {
            super(message);
        }

        public DriverDownloadException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final SettingsStore store;
    private final ConfigLocator config;
    private final DownloadTransport transport;

    public DriverDownloadManager(SettingsStore store, ConfigLocator config) {
        this(store, config, defaultTransport());
    }

    public DriverDownloadManager(SettingsStore store, ConfigLocator config, DownloadTransport transport) {
        this.store = store;
        this.config = config;
        this.transport = transport == null ? defaultTransport() : transport;
    }

    private static DownloadTransport defaultTransport() {
        return new DownloadTransport() {
            @Override
            public InputStream open(URL url) throws IOException {
                return open(url, null);
            }

            @Override
            public InputStream open(URL url, BooleanSupplier cancelled) throws IOException {
                try {
                    HttpClient client = HttpClient.newBuilder()
                            .connectTimeout(Duration.ofSeconds(15))
                            .followRedirects(HttpClient.Redirect.NORMAL)
                            .proxy(ProxySelector.getDefault())
                            .build();
                    HttpRequest request = HttpRequest.newBuilder(URI.create(url.toExternalForm()))
                            .timeout(Duration.ofSeconds(60))
                            .GET()
                            .header("User-Agent", "jtabular-driver-downloader")
                            .build();
                    java.util.concurrent.CompletableFuture<HttpResponse<InputStream>> pending =
                            client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream());
                    while (!pending.isDone()) {
                        if ((cancelled != null && cancelled.getAsBoolean())
                                || Thread.currentThread().isInterrupted()) {
                            pending.cancel(true);
                            throw new IOException("Driver download cancelled");
                        }
                        try {
                            Thread.sleep(50);
                        } catch (InterruptedException e) {
                            pending.cancel(true);
                            Thread.currentThread().interrupt();
                            throw new IOException("Driver download was interrupted", e);
                        }
                    }
                    HttpResponse<InputStream> response = pending.get();
                    if (response.statusCode() / 100 != 2) {
                        response.body().close();
                        throw new IOException("HTTP " + response.statusCode() + " from " + url.getHost());
                    }
                    return response.body();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Driver download was interrupted", e);
                } catch (IOException e) {
                    throw e;
                } catch (Exception e) {
                    throw new IOException(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), e);
                }
            }
        };
    }

    public List<InstalledDriver> listInstalled() {
        com.fasterxml.jackson.databind.JsonNode array = store
                .readDocument(net.weichware.jtable.config.SettingsStore.DRIVERS_FILE).path("installed");
        List<InstalledDriver> list = new ArrayList<>();
        if (array.isArray()) {
            for (com.fasterxml.jackson.databind.JsonNode node : array) {
                try {
                    list.add(new InstalledDriver(node.path("driverId").asText(""),
                            node.path("coordinates").asText(""), node.path("version").asText(""),
                            node.path("fileName").asText(""), node.path("sha256").asText(""),
                            node.path("licenseName").asText(""), node.path("licenseUrl").asText(""),
                            node.path("installedAt").asText("")));
                } catch (RuntimeException ignored) {
                    // Ignore malformed entries rather than hiding valid installed drivers.
                }
            }
        }
        list.sort(java.util.Comparator.comparing(InstalledDriver::driverId));
        return List.copyOf(list);
    }

    public List<DriverStatus> statuses() {
        Map<String, InstalledDriver> installed = new java.util.LinkedHashMap<>();
        try {
            for (InstalledDriver driver : listInstalled()) {
                installed.put(driver.driverId(), driver);
            }
        } catch (RuntimeException ignored) {
            // settings DB unavailable/degraded: report bundled/available only
        }
        List<DriverStatus> result = new ArrayList<>();
        for (DriverCatalog.DriverEntry entry : DriverCatalog.all()) {
            if (entry.bundled()) {
                result.add(new DriverStatus(entry, Status.BUNDLED, null, "Bundled with jtabular"));
                continue;
            }
            Path path = driversDir().resolve(entry.jarFileName());
            InstalledDriver meta = installed.get(entry.id());
            if (Files.isRegularFile(path)) {
                boolean ok;
                try {
                    ok = Sha256.matchesPin(path, entry.sha256());
                } catch (IOException e) {
                    ok = false;
                }
                if (ok) {
                    String version = meta != null ? meta.version() : entry.version();
                    String note = meta != null ? "Downloaded " + version + " (SHA-256 verified)"
                            : "Downloaded " + version + " (SHA-256 verified; metadata missing)";
                    result.add(new DriverStatus(entry, Status.DOWNLOADED, path, note));
                } else {
                    result.add(new DriverStatus(entry, Status.HASH_MISMATCH, path,
                            "Installed jar failed SHA-256 verification; remove and download again"));
                }
            } else if (meta != null) {
                result.add(new DriverStatus(entry, Status.HASH_MISMATCH, path,
                        "Installed driver metadata exists but the jar is missing"));
            } else {
                result.add(new DriverStatus(entry, Status.AVAILABLE, path, "Available for download"));
            }
        }
        return result;
    }

    public Path driversDir() {
        return config.driversDir();
    }

    /** Returns the installed jar path only when its SHA-256 matches the catalog pin. */
    public Path installedJar(DriverCatalog.DriverEntry entry) {
        if (entry.bundled()) {
            throw new DriverDownloadException("Driver " + entry.displayName() + " is bundled");
        }
        Path path = driversDir().resolve(entry.jarFileName());
        if (!Files.isRegularFile(path)) {
            throw new DriverDownloadException("Downloaded driver " + entry.displayName()
                    + " is not installed; download it from Settings → Drivers");
        }
        try {
            if (!Sha256.matchesPin(path, entry.sha256())) {
                throw new DriverDownloadException("Downloaded driver " + entry.displayName()
                        + " failed SHA-256 verification; remove and download it again");
            }
        } catch (IOException e) {
            throw new DriverDownloadException("Could not verify downloaded driver: " + e.getMessage(), e);
        }
        return path;
    }

    /** Downloads, verifies and installs the driver jar; license must be explicitly accepted. */
    public Path download(DriverCatalog.DriverEntry entry, boolean licenseAccepted) {
        return download(entry, licenseAccepted, null, () -> false);
    }

    public Path download(DriverCatalog.DriverEntry entry, boolean licenseAccepted,
                         LongConsumer bytesProgress, BooleanSupplier cancelled) {
        if (entry == null) {
            throw new DriverDownloadException("No driver selected");
        }
        if (entry.bundled()) {
            throw new DriverDownloadException(entry.displayName() + " is already bundled with jtabular");
        }
        if (!licenseAccepted) {
            throw new DriverDownloadException("You must accept the license (" + entry.licenseName()
                    + ") before downloading " + entry.displayName());
        }
        Path dir = driversDir();
        Path target = dir.resolve(entry.jarFileName());
        Path temp = dir.resolve("." + entry.jarFileName() + ".tmp-" + UUID.randomUUID());
        try {
            try {
                Files.createDirectories(dir);
            } catch (IOException e) {
                throw new DriverDownloadException("Could not create driver directory " + dir + ": "
                        + messageOf(e), e);
            }
            URL url = URI.create(entry.mavenUrl()).toURL();
            InputStream opened;
            try {
                opened = transport.open(url, cancelled);
            } catch (IOException e) {
                throw new DriverDownloadException("Could not download " + entry.displayName()
                        + " (offline, proxy, or network error): " + messageOf(e), e);
            }
            if (opened == null) {
                throw new DriverDownloadException("Could not download " + entry.displayName()
                        + ": empty download stream");
            }
            try (InputStream in = opened) {
                OutputStream out;
                try {
                    out = Files.newOutputStream(temp);
                } catch (IOException e) {
                    throw new DriverDownloadException("Could not write driver file in "
                            + dir + ": " + messageOf(e), e);
                }
                try (OutputStream output = out) {
                    byte[] buffer = new byte[8192];
                    long total = 0;
                    while (true) {
                        if ((cancelled != null && cancelled.getAsBoolean())
                                || Thread.currentThread().isInterrupted()) {
                            throw new DriverDownloadException("Driver download cancelled");
                        }
                        int read;
                        try {
                            read = in.read(buffer);
                        } catch (IOException e) {
                            throw new DriverDownloadException("Could not download " + entry.displayName()
                                    + " (offline, proxy, or network error): " + messageOf(e), e);
                        }
                        if (read == -1) {
                            break;
                        }
                        try {
                            output.write(buffer, 0, read);
                        } catch (IOException e) {
                            throw new DriverDownloadException("Could not write downloaded driver to "
                                    + dir + ": " + messageOf(e), e);
                        }
                        total += read;
                        if (bytesProgress != null) {
                            bytesProgress.accept(total);
                        }
                    }
                }
            }
            if ((cancelled != null && cancelled.getAsBoolean())
                    || Thread.currentThread().isInterrupted()) {
                throw new DriverDownloadException("Driver download cancelled");
            }
            String actual = Sha256.hashHex(temp);
            if (!actual.equalsIgnoreCase(entry.sha256())) {
                throw new DriverDownloadException("SHA-256 verification failed for " + entry.displayName()
                        + ": expected " + entry.sha256() + " but downloaded " + actual
                        + ". The download was discarded.");
            }
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            InstalledDriver installed = new InstalledDriver(entry.id(), entry.coordinates(), entry.version(),
                    entry.jarFileName(), entry.sha256(), entry.licenseName(), entry.licenseUrl(),
                    Instant.now().toString());
            try {
                store.updateDocument(net.weichware.jtable.config.SettingsStore.DRIVERS_FILE, root -> {
                    com.fasterxml.jackson.databind.node.ArrayNode installedNodes =
                            com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.arrayNode();
                    com.fasterxml.jackson.databind.JsonNode existing = root.path("installed");
                    if (existing.isArray()) {
                        for (com.fasterxml.jackson.databind.JsonNode node : existing) {
                            if (!node.path("driverId").asText("").equals(installed.driverId())) {
                                installedNodes.add(node);
                            }
                        }
                    }
                    com.fasterxml.jackson.databind.node.ObjectNode node = installedNodes.addObject();
                    node.put("driverId", installed.driverId());
                    node.put("coordinates", installed.coordinates());
                    node.put("version", installed.version());
                    node.put("fileName", installed.fileName());
                    node.put("sha256", installed.sha256());
                    node.put("licenseName", installed.licenseName());
                    node.put("licenseUrl", installed.licenseUrl());
                    node.put("installedAt", installed.installedAt());
                    root.set("installed", installedNodes);
                    return null;
                });
            } catch (RuntimeException e) {
                deleteQuietly(target);
                throw new DriverDownloadException("Could not record installed driver metadata: "
                        + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()), e);
            }
            return target;
        } catch (DriverDownloadException e) {
            deleteQuietly(temp);
            throw e;
        } catch (IOException | RuntimeException e) {
            deleteQuietly(temp);
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            if (e instanceof IOException) {
                throw new DriverDownloadException("Could not download " + entry.displayName()
                        + " (offline, proxy, or network error): " + message, e);
            }
            throw new DriverDownloadException("Could not install " + entry.displayName() + ": " + message, e);
        } finally {
            deleteQuietly(temp);
        }
    }

    /** Removes a downloaded driver jar and its metadata; bundled drivers cannot be removed. */
    public void remove(DriverCatalog.DriverEntry entry) {
        if (entry == null) {
            return;
        }
        if (entry.bundled()) {
            throw new DriverDownloadException(entry.displayName() + " is bundled and cannot be removed");
        }
        Path path = driversDir().resolve(entry.jarFileName());
        store.updateDocument(net.weichware.jtable.config.SettingsStore.DRIVERS_FILE, root -> {
            com.fasterxml.jackson.databind.node.ArrayNode kept =
                    com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.arrayNode();
            com.fasterxml.jackson.databind.JsonNode existing = root.path("installed");
            if (existing.isArray()) {
                for (com.fasterxml.jackson.databind.JsonNode node : existing) {
                    if (!node.path("driverId").asText("").equals(entry.id())) {
                        kept.add(node);
                    }
                }
            }
            root.set("installed", kept);
            return null;
        });
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            throw new DriverDownloadException("Could not delete driver jar " + path + ": " + e.getMessage(), e);
        }
    }

    private static String messageOf(Throwable error) {
        Throwable current = error;
        while (current != null && current.getCause() != null
                && (current.getMessage() == null || current.getMessage().isBlank())) {
            current = current.getCause();
        }
        if (current == null) {
            return "unknown error";
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    private static void deleteQuietly(Path file) {
        try {
            if (file != null) {
                Files.deleteIfExists(file);
            }
        } catch (IOException ignored) {
            // best effort
        }
    }
}
