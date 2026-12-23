package net.weichware.jtable.security;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Built-in driver catalog. Bundled drivers ship in the shaded jar; downloadable drivers
 * are fetched from Maven Central only by app release with pinned coordinates, versions and
 * SHA-256 digests. Licenses are displayed and must be accepted before downloads.
 */
public final class DriverCatalog {

    public enum DatabaseType {
        H2, POSTGRESQL, SQLITE, MARIADB, MYSQL, SQLSERVER, DUCKDB,
        ORACLE, DB2, SNOWFLAKE, FIREBIRD, HSQLDB
    }

    public record DriverEntry(
            String id,
            String displayName,
            String groupId,
            String artifactId,
            String version,
            String sha256,
            String driverClass,
            String jdbcUrlTemplate,
            int defaultPort,
            DatabaseType databaseType,
            String licenseName,
            String licenseUrl,
            boolean bundled) {

        public DriverEntry {
            id = require(id, "id");
            displayName = require(displayName, "displayName");
            groupId = require(groupId, "groupId");
            artifactId = require(artifactId, "artifactId");
            version = require(version, "version");
            sha256 = require(sha256, "sha256").toLowerCase(Locale.ROOT);
            driverClass = require(driverClass, "driverClass");
            databaseType = databaseType == null ? DatabaseType.H2 : databaseType;
            licenseName = require(licenseName, "licenseName");
            licenseUrl = licenseUrl == null ? "" : licenseUrl;
        }

        private static String require(String value, String name) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("Driver catalog entry requires " + name);
            }
            return value.trim();
        }

        public String jarFileName() {
            return artifactId + "-" + version + ".jar";
        }

        public String coordinates() {
            return groupId + ":" + artifactId + ":" + version;
        }

        public String mavenUrl() {
            return "https://repo1.maven.org/maven2/" + groupId.replace('.', '/') + "/"
                    + artifactId + "/" + version + "/" + jarFileName();
        }
    }

    private static final List<DriverEntry> ENTRIES = List.of(
            new DriverEntry("h2", "H2 Database Engine", "com.h2database", "h2", "2.6.260",
                    "f56d88d44918981255857ae400f0df7f81cc4b085dd93b0aedccd76f76b9dbc7",
                    "org.h2.Driver", "jdbc:h2:{database}", 0, DatabaseType.H2,
                    "MPL 2.0 or EPL 1.0", "https://h2database.com/html/license.html", true),
            new DriverEntry("postgresql", "PostgreSQL JDBC Driver", "org.postgresql", "postgresql",
                    "42.7.15", "9776fca62dfc84f312d5c1aff9791f6f3cf56d518a8eca4a3a8dca7a95ef8881",
                    "org.postgresql.Driver", "jdbc:postgresql://{host}:{port}/{database}", 5432,
                    DatabaseType.POSTGRESQL, "BSD 2-Clause", "https://jdbc.postgresql.org/about/license.html",
                    true),
            new DriverEntry("sqlite", "SQLite JDBC Driver", "org.xerial", "sqlite-jdbc", "3.55.0.0",
                    "e3c658125a6faf6399baa84bb4418c739f4eab8266be9648c0c1a0df97ec2c0f",
                    "org.sqlite.JDBC", "jdbc:sqlite:{database}", 0, DatabaseType.SQLITE,
                    "Apache License 2.0", "https://github.com/xerial/sqlite-jdbc", true),
            new DriverEntry("mariadb", "MariaDB Connector/J (MySQL-compatible)", "org.mariadb.jdbc",
                    "mariadb-java-client", "4.0.0",
                    "bb1211dac59ef4c54b7a8ad4755a913d36d2e81b34ca1d4cb9ffa9d5633df01f",
                    "org.mariadb.jdbc.Driver", "jdbc:mariadb://{host}:{port}/{database}", 3306,
                    DatabaseType.MARIADB, "GNU LGPL 2.1 or later",
                    "https://mariadb.com/kb/en/mariadb-connector-j/", false),
            new DriverEntry("mysql", "MySQL Connector/J", "com.mysql", "mysql-connector-j", "26.10.0",
                    "cef70caf532833c9ab8f41f74773ce22c08bf503fad215c9c2ee1e9db87e759e",
                    "com.mysql.cj.jdbc.Driver", "jdbc:mysql://{host}:{port}/{database}", 3306,
                    DatabaseType.MYSQL, "GPLv2 with Universal FOSS Exception",
                    "https://www.mysql.com/about/legal/licensing/foss-exception/", false),
            new DriverEntry("sqlserver", "Microsoft SQL Server JDBC", "com.microsoft.sqlserver", "mssql-jdbc",
                    "13.6.3.jre11", "68d62bf746aebd53379d85d98dcf52f71c1ea959341f3e649bd15eedd43964a6",
                    "com.microsoft.sqlserver.jdbc.SQLServerDriver",
                    "jdbc:sqlserver://{host}:{port};databaseName={database};encrypt=true;trustServerCertificate=false",
                    1433, DatabaseType.SQLSERVER, "MIT License", "https://github.com/microsoft/mssql-jdbc", false),
            new DriverEntry("duckdb", "DuckDB JDBC Driver", "org.duckdb", "duckdb_jdbc", "2.0.1.0",
                    "3f55cea5cac918c8b4f0519be019f2323fffbdc482dfcd5f73f54189ba9ad5ce",
                    "org.duckdb.DuckDBDriver", "jdbc:duckdb:{database}", 0,
                    DatabaseType.DUCKDB, "MIT License", "https://github.com/duckdb/duckdb-java", false),
            new DriverEntry("oracle", "Oracle JDBC Driver (Thin)", "com.oracle.database.jdbc", "ojdbc11",
                    "23.26.4.0.0",
                    "df977e9291499cd4ceee7d577462c285987dd2ad0216637c0865eb98956a9e6e",
                    "oracle.jdbc.OracleDriver", "jdbc:oracle:thin:@//{host}:{port}/{database}", 1521,
                    DatabaseType.ORACLE, "Oracle Free Use Terms and Conditions (FUTC)",
                    "https://www.oracle.com/downloads/licenses/oracle-free-license.html", false),
            new DriverEntry("db2", "IBM Db2 JDBC Driver", "com.ibm.db2", "jcc", "12.1.5.0",
                    "04150111a29370247d162c3f05b8e938bf1314f19a63ad9a5302d88dd478e8e8",
                    "com.ibm.db2.jcc.DB2Driver", "jdbc:db2://{host}:{port}/{database}", 50000,
                    DatabaseType.DB2, "International Program License Agreement (IPLA)",
                    "https://www.ibm.com/support/customer/csol/terms/?ref=L-HJHH-A2W6TH-01-06-2026-zz-en", false),
            new DriverEntry("snowflake", "Snowflake JDBC Driver", "net.snowflake", "snowflake-jdbc", "4.4.2",
                    "8dcc192a7d5452f29c49a21d2f4e347ec3591fb138345ce9a00f15cafb67d2f8",
                    "net.snowflake.client.jdbc.SnowflakeDriver", "jdbc:snowflake://{host}/?db={database}", 443,
                    DatabaseType.SNOWFLAKE, "The Apache Software License, Version 2.0",
                    "https://www.apache.org/licenses/LICENSE-2.0.txt", false),
            new DriverEntry("firebird", "Firebird Jaybird JDBC Driver", "org.firebirdsql.jdbc", "jaybird",
                    "6.0.7", "c0186747e4d56c6083095b722a6da2ae513735c9e6f53c17e48a42f4c4a12158",
                    "org.firebirdsql.jdbc.FBDriver", "jdbc:firebirdsql://{host}:{port}/{database}", 3050,
                    DatabaseType.FIREBIRD, "GNU Lesser General Public License",
                    "https://www.gnu.org/copyleft/lesser.html", false),
            new DriverEntry("hsqldb", "HSQLDB JDBC Driver", "org.hsqldb", "hsqldb", "2.7.4",
                    "5fab2bb4384ac06b762638c8fa2740c944b8d080e4796c0c6c2af8b90dd4e5ad",
                    "org.hsqldb.jdbc.JDBCDriver", "jdbc:hsqldb:hsql://{host}:{port}/{database}", 9001,
                    DatabaseType.HSQLDB, "HSQLDB License (BSD-style)",
                    "http://hsqldb.org/web/hsqlLicense.html", false)
    );

    private static final Map<String, DriverEntry> BY_ID = new LinkedHashMap<>();

    static {
        for (DriverEntry entry : ENTRIES) {
            BY_ID.put(entry.id(), entry);
        }
    }

    private DriverCatalog() {
    }

    public static List<DriverEntry> all() {
        return ENTRIES;
    }

    public static List<DriverEntry> bundled() {
        return ENTRIES.stream().filter(DriverEntry::bundled).toList();
    }

    public static List<DriverEntry> downloadable() {
        return ENTRIES.stream().filter(e -> !e.bundled()).toList();
    }

    public static Optional<DriverEntry> find(String id) {
        if (id == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_ID.get(id.trim().toLowerCase(Locale.ROOT)));
    }

    /** Builds the JDBC URL from the profile fields or the explicit URL override. */
    public static String buildUrl(DriverEntry entry, String url, String host, String port, String database) {
        if (url != null && !url.isBlank()) {
            return url.trim();
        }
        String h = host == null ? "" : host.trim();
        String p = port == null || port.isBlank() ? (entry.defaultPort() > 0
                ? Integer.toString(entry.defaultPort()) : "") : port.trim();
        String db = database == null ? "" : database.trim();
        String result = entry.jdbcUrlTemplate().replace("{host}", h).replace("{port}", p)
                .replace("{database}", db);
        if (result.contains("://:")) {
            result = result.replace("://:", "://" + h);
        }
        return result;
    }

    /** Maps a database product name/URL to a catalog entry id when possible. */
    public static Optional<DriverEntry> findByProduct(String productName) {
        if (productName == null) {
            return Optional.empty();
        }
        String lower = productName.toLowerCase(Locale.ROOT);
        if (lower.contains("h2")) {
            return find("h2");
        }
        if (lower.contains("postgres")) {
            return find("postgresql");
        }
        if (lower.contains("sqlite")) {
            return find("sqlite");
        }
        if (lower.contains("mariadb") || lower.contains("mysql")) {
            return lower.contains("mysql") ? find("mysql") : find("mariadb");
        }
        if (lower.contains("sql server") || lower.contains("sqlserver")) {
            return find("sqlserver");
        }
        if (lower.contains("duckdb")) {
            return find("duckdb");
        }
        if (lower.contains("oracle")) {
            return find("oracle");
        }
        if (lower.contains("db2")) {
            return find("db2");
        }
        if (lower.contains("snowflake")) {
            return find("snowflake");
        }
        if (lower.contains("firebird")) {
            return find("firebird");
        }
        if (lower.contains("hsql")) {
            return find("hsqldb");
        }
        return Optional.empty();
    }

    static List<DriverEntry> copy(DriverEntry... entries) {
        List<DriverEntry> list = new ArrayList<>();
        for (DriverEntry entry : entries) {
            list.add(entry);
        }
        return list;
    }
}
