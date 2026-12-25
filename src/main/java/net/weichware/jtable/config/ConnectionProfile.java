package net.weichware.jtable.config;

/**
 * Saved foreign-database connection profile stored in connections.json. Passwords are never
 * part of this value; remembered passwords live encrypted in {@code _jtabular_secret_}.
 */
public record ConnectionProfile(
        String id,
        String name,
        String driverId,
        String host,
        String port,
        String database,
        String url,
        String user,
        boolean rememberPassword,
        String secretRef) {

    public ConnectionProfile {
        id = id == null ? "" : id.trim();
        name = name == null ? "" : name.trim();
        driverId = driverId == null ? "" : driverId.trim();
        host = host == null ? "" : host.trim();
        port = port == null ? "" : port.trim();
        database = database == null ? "" : database.trim();
        url = url == null ? "" : url.trim();
        user = user == null ? "" : user.trim();
        secretRef = rememberPassword ? (secretRef == null || secretRef.isBlank() ? "password"
                : secretRef.trim()) : null;
    }

    public ConnectionProfile withId(String newId) {
        return new ConnectionProfile(newId, name, driverId, host, port, database, url, user,
                rememberPassword, secretRef);
    }

    public ConnectionProfile withRememberPassword(boolean remember, String reference) {
        return new ConnectionProfile(id, name, driverId, host, port, database, url, user, remember, reference);
    }

    public boolean hasSavedSecret() {
        return rememberPassword && secretRef != null && !secretRef.isBlank();
    }
}
