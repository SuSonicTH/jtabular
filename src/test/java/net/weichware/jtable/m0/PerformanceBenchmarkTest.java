package net.weichware.jtable.m0;

import net.weichware.jtable.security.Sha256;
import net.weichware.jtable.storage.H2Urls;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Heavy M0 benchmark/prototype run (1-2M rows, 1 GB Save copy, 1M-row CSV import).
 * Run explicitly with: {@code ./mvnw -Dtest=PerformanceBenchmarkTest -Djtabular.bench=true test}
 */
@EnabledIfSystemProperty(named = "jtabular.bench", matches = "true")
class PerformanceBenchmarkTest {

    private static final int BIG_ROWS = 2_000_000;
    private static final int DIST_ROWS = 1_000_000;

    @Test
    void benchmarkLargeTableViewAndCsvAndSaveCopy() throws Exception {
        Path benchDir = Path.of("target", "m0-bench").toAbsolutePath();
        deleteRecursively(benchDir);
        Files.createDirectories(benchDir);
        StringBuilder report = new StringBuilder();
        try {
            benchmarkQueries(benchDir, report);
            benchmarkSaveCopy(benchDir, report);
            benchmarkCsvImport(benchDir, report);
        } finally {
            M0Reports.write("benchmark.txt", report.toString());
            deleteRecursively(benchDir);
        }
    }

    private void benchmarkQueries(Path benchDir, StringBuilder report) throws Exception {
        Path workspaceDir = benchDir.resolve("ws");
        Files.createDirectories(workspaceDir);
        Path dbFile = workspaceDir.resolve("workspace.mv.db");
        String url = H2Urls.fileUrl(dbFile, false);

        long seedStart = System.nanoTime();
        try (Connection c = DriverManager.getConnection(url, "sa", "");
             Statement st = c.createStatement()) {
            st.execute("""
                    CREATE TABLE big (
                      id INT PRIMARY KEY,
                      grp INT,
                      name VARCHAR(40),
                      amount DECIMAL(12,2),
                      created DATE,
                      note VARCHAR(60)
                    )""");
            st.execute("""
                    INSERT INTO big
                    SELECT X,
                           MOD(X * 7919, 20000),
                           'name-' || X,
                           CAST(MOD(X * 37, 1000000) / 100.0 AS DECIMAL(12,2)),
                           DATEADD('DAY', MOD(X, 3650), DATE '2015-01-01'),
                           'note-' || MOD(X * 104729, 5000000)
                    FROM SYSTEM_RANGE(1, %d)
                    """.formatted(BIG_ROWS));
            st.execute("CREATE TABLE grp_labels(grp INT PRIMARY KEY, label VARCHAR(20))");
            st.execute("INSERT INTO grp_labels SELECT X, 'label-' || X FROM SYSTEM_RANGE(0, 19999)");
            st.execute("CREATE TABLE dist(id INT, c INT)");
            st.execute("INSERT INTO dist SELECT X, MOD(X * 31, 500000) FROM SYSTEM_RANGE(1, %d)"
                    .formatted(DIST_ROWS));
        }
        long seedMs = (System.nanoTime() - seedStart) / 1_000_000;
        report.append("== Dataset ==\n");
        report.append("big rows=").append(BIG_ROWS).append(" (PK id; unindexed grp/name/amount/created/note), ")
                .append("dist rows=").append(DIST_ROWS).append(" (unindexed c, 500k distinct)\n");
        report.append("seed time ms=").append(seedMs).append(", db file bytes=").append(Files.size(dbFile)).append('\n');

        // Connection open overhead on a fresh file connection.
        long openStart = System.nanoTime();
        try (Connection ignored = DriverManager.getConnection(H2Urls.fileUrl(dbFile, true), "sa", "")) {
            // open only
        }
        report.append(String.format("connection open ms=%d%n", (System.nanoTime() - openStart) / 1_000_000));

        report.append("\n== Query timings (ms) ==\n");
        try (Connection c = DriverManager.getConnection(H2Urls.fileUrl(dbFile, true), "sa", "")) {
            report.append(row("COUNT(*) big", measure(() -> scalar(c, "SELECT COUNT(*) FROM big"))));
            report.append(row("direct first page (ORDER BY id LIMIT 256 OFFSET 0)", measure(() ->
                    fetchCount(c, "SELECT id,grp,name,amount,created,note FROM big ORDER BY id LIMIT 256 OFFSET 0"))));
            report.append(row("deep OFFSET 500k (ORDER BY id LIMIT 256 OFFSET 500000)", measure(() ->
                    fetchCount(c, "SELECT id,grp,name,amount,created,note FROM big ORDER BY id LIMIT 256 OFFSET 500000"))));
            report.append(row("unindexed sort first page (ORDER BY grp LIMIT 256 OFFSET 0)", measure(() ->
                    fetchCount(c, "SELECT id,grp,name,amount,created,note FROM big ORDER BY grp LIMIT 256 OFFSET 0"))));
            report.append(row("unindexed sort deep (ORDER BY grp LIMIT 256 OFFSET 500000)", measure(() ->
                    fetchCount(c, "SELECT id,grp,name,amount,created,note FROM big ORDER BY grp LIMIT 256 OFFSET 500000"))));
            report.append(row("unindexed sort+filter (WHERE grp=1234 ORDER BY name LIMIT 256)", measure(() ->
                    fetchCount(c, "SELECT id,grp,name,amount,created,note FROM big WHERE grp=1234 ORDER BY name LIMIT 256"))));

            // Materialized ordered-key temp table for expensive unindexed sort.
            try (Connection session = DriverManager.getConnection(H2Urls.fileUrl(dbFile, true), "sa", "");
                 Statement st = session.createStatement()) {
                long keysMs;
                long start = System.nanoTime();
                st.execute("CREATE LOCAL TEMPORARY TABLE mat_keys(pos BIGINT PRIMARY KEY, id INT)");
                st.execute("""
                        INSERT INTO mat_keys(pos, id)
                        SELECT ROW_NUMBER() OVER (ORDER BY grp, id), id
                        FROM big ORDER BY grp, id""");
                keysMs = (System.nanoTime() - start) / 1_000_000;
                report.append(row("materialize ordered keys (unindexed grp,id; 2M rows)", new Timing(keysMs, 0)));
                report.append(row("materialized chunk first (pos 1..256 join back)", measure(() ->
                        fetchCount(session, """
                                SELECT b.id,b.grp,b.name,b.amount,b.created,b.note
                                FROM mat_keys k JOIN big b ON b.id=k.id
                                WHERE k.pos BETWEEN 1 AND 256 ORDER BY k.pos"""))));
                report.append(row("materialized chunk deep (pos 500001..500256 join back)", measure(() ->
                        fetchCount(session, """
                                SELECT b.id,b.grp,b.name,b.amount,b.created,b.note
                                FROM mat_keys k JOIN big b ON b.id=k.id
                                WHERE k.pos BETWEEN 500001 AND 500256 ORDER BY k.pos"""))));

                long joinMs;
                start = System.nanoTime();
                st.execute("""
                        CREATE LOCAL TEMPORARY TABLE mat_join(
                          pos BIGINT PRIMARY KEY, c1 INT, c2 INT, c3 VARCHAR, c4 DECIMAL(12,2), c5 DATE
                        )""");
                st.execute("""
                        INSERT INTO mat_join(pos, c1, c2, c3, c4, c5)
                        SELECT ROW_NUMBER() OVER (ORDER BY b.id), b.id, b.grp, g.label, b.amount, b.created
                        FROM big b JOIN grp_labels g ON g.grp = b.grp
                        ORDER BY b.id""");
                joinMs = (System.nanoTime() - start) / 1_000_000;
                report.append(row("materialize full join result (2M rows, 6 cols)", new Timing(joinMs, 0)));
                try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM mat_join")) {
                    rs.next();
                    report.append("  mat_join row count=").append(rs.getInt(1)).append('\n');
                }
                report.append(row("materialized join chunk (pos 900001..900256)", measure(() ->
                        fetchCount(session,
                                "SELECT c1,c2,c3,c4,c5 FROM mat_join WHERE pos BETWEEN 900001 AND 900256 ORDER BY pos"))));
            }

            report.append(row("DISTINCT list 500k distinct values (LIMIT 1001)", measure(() ->
                    fetchCount(c, "SELECT DISTINCT c FROM dist ORDER BY c LIMIT 1001"))));
            report.append(row("DISTINCT list count only (2M-col high cardinality check, LIMIT 1001)", measure(() ->
                    fetchCount(c, "SELECT DISTINCT name FROM big ORDER BY name LIMIT 1001"))));
            report.append(row("filter value search LIKE %12345% on 2M names (LIMIT 1001)", measure(() -> {
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT DISTINCT name FROM big WHERE LOWER(CAST(name AS VARCHAR)) LIKE ? ESCAPE '\\' "
                                + "ORDER BY name LIMIT 1001")) {
                    ps.setString(1, "%12345%");
                    int n = 0;
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            n++;
                        }
                    }
                    return n;
                }
            })));
            report.append(row("filtered distinct list: DISTINCT name WHERE grp=1234 LIMIT 1001", measure(() ->
                    fetchCount(c, "SELECT DISTINCT name FROM big WHERE grp = 1234 ORDER BY name LIMIT 1001"))));
        }
        benchmarkScaleSweep(dbFile, report);
    }

    private void benchmarkScaleSweep(Path dbFile, StringBuilder report) throws Exception {
        report.append("\n== Unindexed sort/materialization scale sweep (reproducible threshold evidence) ==\n");
        report.append("rows | direct sort first page ms | materialize ordered keys ms\n");
        try (Connection c = DriverManager.getConnection(H2Urls.fileUrl(dbFile, true), "sa", "");
             Statement st = c.createStatement()) {
            for (int rows : new int[]{10_000, 50_000, 100_000, 200_000, 500_000, 1_000_000}) {
                String table = "sweep_" + rows;
                try {
                    st.execute("CREATE TABLE " + table + " AS SELECT * FROM big WHERE id <= " + rows);
                    Timing sort = measure(() -> fetchCount(c,
                            "SELECT id,grp,name,amount,created,note FROM " + table
                                    + " ORDER BY grp LIMIT 256 OFFSET 0"));
                    Timing materialize;
                    try (Connection session = DriverManager.getConnection(H2Urls.fileUrl(dbFile, true), "sa", "");
                         Statement sst = session.createStatement()) {
                        materialize = measure(() -> {
                            sst.execute("CREATE LOCAL TEMPORARY TABLE mk(pos BIGINT PRIMARY KEY, id INT)");
                            sst.execute("INSERT INTO mk SELECT ROW_NUMBER() OVER (ORDER BY grp, id), id FROM "
                                    + table + " ORDER BY grp, id");
                            return scalar(session, "SELECT COUNT(*) FROM mk");
                        });
                    }
                    report.append(String.format("%6d | %6d | %6d%n", rows, sort.ms(), materialize.ms()));
                } finally {
                    st.execute("DROP TABLE IF EXISTS " + table);
                }
            }
        }
    }

    private void benchmarkSaveCopy(Path benchDir, StringBuilder report) throws Exception {
        long oneGb = 1024L * 1024 * 1024;
        Path targetDir = benchDir.resolve("save-target");
        Files.createDirectories(targetDir);
        Path workspaceFile = benchDir.resolve("workspace-1gb.mv.db");
        // Create a 1 GB file with non-zero content on the /home filesystem (NVMe in this env).
        ByteBuffer chunk = ByteBuffer.allocate(1024 * 1024);
        for (int i = 0; i < chunk.capacity(); i++) {
            chunk.put(i, (byte) (i * 31 + 7));
        }
        long start = System.nanoTime();
        try (FileChannel out = FileChannel.open(workspaceFile,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            long remaining = oneGb;
            while (remaining > 0) {
                ByteBuffer slice = chunk.duplicate();
                slice.position(0).limit((int) Math.min(chunk.capacity(), remaining));
                while (slice.hasRemaining()) {
                    out.write(slice);
                }
                remaining -= slice.limit();
            }
            out.force(true);
        }
        long createMs = (System.nanoTime() - start) / 1_000_000;

        Path target = targetDir.resolve("big.jtab.mv.db");
        Path temp = targetDir.resolve(".big.jtab.mv.db.tmp-" + UUID.randomUUID());
        start = System.nanoTime();
        Files.copy(workspaceFile, temp, StandardCopyOption.REPLACE_EXISTING);
        long copyMs = (System.nanoTime() - start) / 1_000_000;
        start = System.nanoTime();
        try (FileChannel ch = FileChannel.open(temp, StandardOpenOption.WRITE)) {
            ch.force(true);
        }
        long fsyncMs = (System.nanoTime() - start) / 1_000_000;
        start = System.nanoTime();
        Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        try (FileChannel dirChannel = FileChannel.open(targetDir, StandardOpenOption.READ)) {
            dirChannel.force(true);
        } catch (IOException ignored) {
            // best effort
        }
        long moveMs = (System.nanoTime() - start) / 1_000_000;
        long totalMs = createMs + copyMs + fsyncMs + moveMs;
        long usable = Files.getFileStore(targetDir).getUsableSpace();
        report.append("\n== 1 GB working-copy Save prototype ==\n");
        report.append("file bytes=").append(Files.size(workspaceFile)).append(", sha256=")
                .append(Sha256.hashHex(target).substring(0, 16)).append("...\n");
        report.append(String.format("create source ms=%d, copy to temp ms=%d (%.0f MB/s), fsync temp ms=%d, "
                        + "atomic move+dir fsync ms=%d, total copy+fsync+move ms=%d%n",
                createMs, copyMs, 1024.0 / Math.max(1, copyMs) * 1000, fsyncMs, moveMs,
                copyMs + fsyncMs + moveMs));
        report.append("free space check: usable=").append(usable).append(" bytes, required for 1GB source=")
                .append(1024L * 1024 * 1024 + (long) Math.ceil(1024.0 * 1024 * 1024 * 0.10)).append(" -> ")
                .append(usable >= 1024L * 1024 * 1024 + (long) Math.ceil(1024.0 * 1024 * 1024 * 0.10) ? "OK" : "INSUFFICIENT").append('\n');
    }

    private void benchmarkCsvImport(Path benchDir, StringBuilder report) throws Exception {
        Path csvFile = benchDir.resolve("million.csv");
        long start = System.nanoTime();
        try (BufferedWriter w = Files.newBufferedWriter(csvFile, StandardCharsets.UTF_8)) {
            w.write("id,name,amount,flag\n");
            for (int i = 1; i <= 1_000_000; i++) {
                w.write(Integer.toString(i));
                w.write(",name-");
                w.write(Integer.toString(i));
                w.write(",123.45,true\n");
            }
        }
        long genMs = (System.nanoTime() - start) / 1_000_000;

        String url = "jdbc:h2:mem:csvbench;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE";
        try (Connection c = DriverManager.getConnection(url, "sa", "")) {
            start = System.nanoTime();
            int rows = 0;
            try (Reader reader = Files.newBufferedReader(csvFile, StandardCharsets.UTF_8);
                 CsvPrototype.CsvReader csv = new CsvPrototype.CsvReader(reader, ',', false);
                 Statement st = c.createStatement()) {
                List<CsvPrototype.Field> header = csv.nextRow();
                assert header != null;
                st.execute("CREATE TABLE imported(id BIGINT, name VARCHAR, amount DECIMAL(12,2), flag BOOLEAN)");
                c.setAutoCommit(false);
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO imported VALUES (?,?,?,?)")) {
                    List<CsvPrototype.Field> row;
                    while ((row = csv.nextRow()) != null) {
                        ps.setLong(1, Long.parseLong(row.get(0).value()));
                        ps.setString(2, row.get(1).value());
                        ps.setBigDecimal(3, new java.math.BigDecimal(row.get(2).value()));
                        ps.setBoolean(4, Boolean.parseBoolean(row.get(3).value()));
                        ps.addBatch();
                        if (++rows % 5000 == 0) {
                            ps.executeBatch();
                        }
                    }
                    ps.executeBatch();
                    c.commit();
                }
            }
            long importMs = (System.nanoTime() - start) / 1_000_000;
            long count;
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM imported")) {
                rs.next();
                count = rs.getLong(1);
            }
            report.append("\n== CSV 1M-row import prototype (in-memory H2, batch 5000) ==\n");
            report.append("generate csv ms=").append(genMs).append(", csv bytes=").append(Files.size(csvFile)).append('\n');
            report.append("parse + insert + commit ms=").append(importMs).append(", rows=").append(count).append('\n');

            // Failure path: error at row 100,000 rolls back and drops the created table.
            start = System.nanoTime();
            int parsed = 0;
            boolean failed = false;
            try (Reader reader = Files.newBufferedReader(csvFile, StandardCharsets.UTF_8);
                 CsvPrototype.CsvReader csv = new CsvPrototype.CsvReader(reader, ',', false);
                 Statement st = c.createStatement()) {
                csv.nextRow();
                st.execute("CREATE TABLE failed_import(id BIGINT, name VARCHAR, amount DECIMAL(12,2), flag BOOLEAN)");
                c.setAutoCommit(false);
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO failed_import VALUES (?,?,?,?)")) {
                    List<CsvPrototype.Field> row;
                    while ((row = csv.nextRow()) != null) {
                        try {
                            ps.setLong(1, Long.parseLong(row.get(0).value()));
                            ps.setBoolean(4, Boolean.parseBoolean(row.get(3).value()));
                        } catch (NumberFormatException e) {
                            throw e;
                        }
                        if (parsed == 100_000) {
                            // Simulate a conversion failure after 100k rows were batched in the transaction.
                            throw new SQLException("simulated conversion error at row 100001");
                        }
                        ps.setString(2, row.get(1).value());
                        ps.setBigDecimal(3, new java.math.BigDecimal(row.get(2).value()));
                        ps.addBatch();
                        if (++parsed % 5000 == 0) {
                            ps.executeBatch();
                        }
                        if (parsed >= 200_000) {
                            break;
                        }
                    }
                    ps.executeBatch();
                    c.commit();
                }
            } catch (Exception e) {
                failed = true;
                c.rollback();
                try (Statement st = c.createStatement()) {
                    // H2 DDL commits implicitly, so rollback alone leaves the empty created table;
                    // failure handling must explicitly drop it to satisfy "no partial table".
                    st.execute("DROP TABLE IF EXISTS failed_import");
                }
            }
            long failMs = (System.nanoTime() - start) / 1_000_000;
            boolean tableAbsent;
            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM information_schema.tables "
                         + "WHERE table_name = 'FAILED_IMPORT'")) {
                rs.next();
                tableAbsent = rs.getInt(1) == 0;
            }
            report.append("simulated failure at row 100001: failed=").append(failed)
                    .append(", elapsed ms=").append(failMs)
                    .append(", failed_import table absent=").append(tableAbsent).append('\n');
        }
    }

    private record Timing(long ms, long value) {
    }

    private interface Measured {
        long run() throws Exception;
    }

    private static Timing measure(Measured measured) throws Exception {
        long start = System.nanoTime();
        long value = measured.run();
        return new Timing((System.nanoTime() - start) / 1_000_000, value);
    }

    private static String row(String name, Timing timing) {
        return String.format("%-70s %6d ms (result=%d)%n", name, timing.ms(), timing.value());
    }

    private static long scalar(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static long fetchCount(Connection c, String sql) throws SQLException {
        long n = 0;
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            ResultSetMetaData md = rs.getMetaData();
            while (rs.next()) {
                for (int i = 1; i <= md.getColumnCount(); i++) {
                    rs.getObject(i);
                }
                n++;
            }
        }
        return n;
    }

    private static void deleteRecursively(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted((a, b) -> b.getNameCount() - a.getNameCount()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException ignored) {
        }
    }
}
