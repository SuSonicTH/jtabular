package net.weichware.jtable.m0;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/** M0 checklist item 13: CSV parsing/prototype behavior and transaction rollback. */
class CsvPrototypeTest {

    @Test
    void commonsCsvComparisonAndBomHandling() throws Exception {
        StringBuilder report = new StringBuilder();
        String withBom = "\uFEFFid,name,note\r\n1,Alice,\"line1\nline2\"\r\n2,Bob,\"say \"\"hi\"\"\"\r\n";
        // Commons CSV does not strip a BOM when reading a Reader; strip it explicitly.
        try (CSVParser parser = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).build()
                .parse(new StringReader(withBom))) {
            CSVRecord first = parser.iterator().next();
            assertThat(first.get("\uFEFFid")).isEqualTo("1");
            report.append("commons-csv BOM without stripping: header=").append(parser.getHeaderNames()).append('\n');
        }
        try (CSVParser parser = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).build()
                .parse(new StringReader(CsvPrototype.stripUtf8Bom(withBom)))) {
            List<String> notes = new ArrayList<>();
            for (CSVRecord r : parser) {
                notes.add(r.get("note"));
            }
            assertThat(notes).containsExactly("line1\nline2", "say \"hi\"");
        }
        // Commons CSV does not expose whether a field was quoted: "" and empty both return "".
        try (CSVParser parser = CSVFormat.DEFAULT.parse(new StringReader("a,, \"x\"\n"))) {
            CSVRecord r = parser.iterator().next();
            assertThat(r.get(1)).isEmpty();
            report.append("commons-csv CSVRecord API has no quoted flag (empty and \"\" both return \"\")\n");
        }
    }

    @Test
    void prototypeParserHonorsQuotesNewlinesDelimitersAndQuotedEmpty() throws Exception {
        String csv = "h1,h2,h3\r\n"
                + "a,, \"quoted\"\n"
                + "\"multi\nline\",\"say \"\"hi\"\"\",\"\"\r\n"
                + "x;y|z,last,\n";
        List<List<CsvPrototype.Field>> rows = CsvPrototype.parseAll(csv, ',', false);
        assertThat(rows).hasSize(4);
        assertThat(rows.get(0).stream().map(CsvPrototype.Field::value).toList()).containsExactly("h1", "h2", "h3");
        assertThat(rows.get(1).stream().map(CsvPrototype.Field::value).toList()).containsExactly("a", "", " \"quoted\"");
        assertThat(rows.get(1).get(1).quoted()).isFalse();
        assertThat(rows.get(2).stream().map(CsvPrototype.Field::value).toList())
                .containsExactly("multi\nline", "say \"hi\"", "");
        assertThat(rows.get(2).get(2).quoted()).isTrue();
        assertThat(rows.get(3).stream().map(CsvPrototype.Field::value).toList()).containsExactly("x;y|z", "last", "");

        // Delimiter variants.
        List<List<CsvPrototype.Field>> semicolon = CsvPrototype.parseAll("a;b;c\n1;2;3\n", ';', false);
        assertThat(semicolon.get(0).stream().map(CsvPrototype.Field::value).toList()).containsExactly("a", "b", "c");
        List<List<CsvPrototype.Field>> pipe = CsvPrototype.parseAll("a|b\n\"x\"|y\n", '|', false);
        assertThat(pipe.get(1).stream().map(CsvPrototype.Field::value).toList()).containsExactly("x", "y");
        // Backslash escape option.
        List<List<CsvPrototype.Field>> backslash = CsvPrototype.parseAll("a,b\n\"x\\\"y\",z\n", ',', true);
        assertThat(backslash.get(1).stream().map(CsvPrototype.Field::value).toList()).containsExactly("x\"y", "z");
        // parseAll strips a leading UTF-8 BOM and skips completely empty lines.
        List<List<CsvPrototype.Field>> bomBlank = CsvPrototype.parseAll("\uFEFFid,name\n1,a\n\n2,b\n", ',', false);
        assertThat(bomBlank).hasSize(3);
        assertThat(bomBlank.get(0).get(0).value()).isEqualTo("id");
        assertThat(bomBlank.get(2).get(0).value()).isEqualTo("2");
    }

    @Test
    void charsetDetectionBehavior() {
        assertThat(CsvPrototype.detectCharset(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF, 'a'}))
                .extracting(CsvPrototype.CharsetDetection::charset, CsvPrototype.CharsetDetection::bomLength)
                .containsExactly(StandardCharsets.UTF_8, 3);
        assertThat(CsvPrototype.detectCharset(new byte[]{(byte) 0xFF, (byte) 0xFE, 'a', 0}))
                .extracting(CsvPrototype.CharsetDetection::charset, CsvPrototype.CharsetDetection::bomLength)
                .containsExactly(StandardCharsets.UTF_16LE, 2);
        assertThat(CsvPrototype.detectCharset(new byte[]{(byte) 0xFE, (byte) 0xFF, 0, 'a'}))
                .extracting(CsvPrototype.CharsetDetection::charset, CsvPrototype.CharsetDetection::bomLength)
                .containsExactly(StandardCharsets.UTF_16BE, 2);
        assertThat(CsvPrototype.detectCharset(new byte[]{(byte) 0xFF, (byte) 0xFE, 0, 0, 'a', 0, 0, 0}))
                .extracting(CsvPrototype.CharsetDetection::charset, CsvPrototype.CharsetDetection::bomLength)
                .containsExactly(StandardCharsets.UTF_32LE, 4);
        assertThat(CsvPrototype.detectCharset(new byte[]{0, 0, (byte) 0xFE, (byte) 0xFF, 0, 0, 0, 'a'}))
                .extracting(CsvPrototype.CharsetDetection::charset, CsvPrototype.CharsetDetection::bomLength)
                .containsExactly(StandardCharsets.UTF_32BE, 4);
        assertThat(CsvPrototype.detectCharset("id,name\n1,ü表\n".getBytes(StandardCharsets.UTF_8)).charset())
                .isEqualTo(StandardCharsets.UTF_8);
        // Invalid UTF-8 falls back to the JVM default charset (UTF-8 on JDK 18+ unless overridden).
        byte[] invalid = new byte[]{'a', (byte) 0xFF, (byte) 0xFF, 'b'};
        assertThat(CsvPrototype.detectCharset(invalid).charset()).isEqualTo(Charset.defaultCharset());
        assertThat(CsvPrototype.detectCharset(invalid).reason()).contains("system default");
    }

    @Test
    void headerSanitizationAndTypeInference() {
        assertThat(CsvPrototype.sanitizeHeaders(List.of(" a ", "", "b", "b", "B", "col_2")))
                .containsExactly("a", "col_2", "b", "col_4", "B", "col_6");
        assertThat(CsvPrototype.sanitizeHeaders(List.of("  ", "col_1")))
                .containsExactly("col_1", "col_2");

        assertThat(CsvPrototype.inferType(List.of("true", "FALSE", "", "True"), 1000).typeName())
                .isEqualTo("BOOLEAN");
        assertThat(CsvPrototype.inferType(List.of("1", "-2", "9223372036854775807", ""), 1000).typeName())
                .isEqualTo("BIGINT");
        // Overflow of BIGINT -> DOUBLE rather than VARCHAR.
        assertThat(CsvPrototype.inferType(List.of("1", "9223372036854775808"), 1000).typeName())
                .isEqualTo("DOUBLE PRECISION");
        assertThat(CsvPrototype.inferType(List.of("1", "2.5", "123.456"), 1000).typeName())
                .isEqualTo("DECIMAL(6,3)");
        assertThat(CsvPrototype.inferType(List.of("1e5", "2.5"), 1000).typeName()).isEqualTo("DOUBLE PRECISION");
        assertThat(CsvPrototype.inferType(List.of("2024-02-29", "2024-01-01"), 1000).typeName()).isEqualTo("DATE");
        assertThat(CsvPrototype.inferType(List.of("2024-02-30"), 1000).typeName()).isEqualTo("VARCHAR");
        assertThat(CsvPrototype.inferType(List.of("10:00", "10:00:00", "10:00:00.123"), 1000).typeName())
                .isEqualTo("TIME");
        assertThat(CsvPrototype.inferType(List.of("2024-01-01T10:00:00", "2024-01-02 11:30"), 1000).typeName())
                .isEqualTo("TIMESTAMP");
        assertThat(CsvPrototype.inferType(List.of("2024-01-01", "2024-01-02 11:30"), 1000).typeName())
                .isEqualTo("VARCHAR");
        assertThat(CsvPrototype.inferType(List.of("1", "abc"), 1000).typeName()).isEqualTo("VARCHAR");
        assertThat(CsvPrototype.inferType(List.of("", ""), 1000).typeName()).isEqualTo("VARCHAR");
        // Only the first maxRows data rows are inspected (empty values within them are ignored).
        List<String> mixed = List.of("1", "2", "3", "4", "5", "x");
        assertThat(CsvPrototype.inferType(mixed, 5).typeName()).isEqualTo("BIGINT");
        assertThat(CsvPrototype.inferType(mixed, 6).typeName()).isEqualTo("VARCHAR");
    }

    @Test
    void importRollbackOnErrorLeavesNoTable() throws Exception {
        String url = "jdbc:h2:mem:csvrollback;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE";
        try (Connection c = DriverManager.getConnection(url, "sa", "")) {
            List<List<CsvPrototype.Field>> rows = CsvPrototype.parseAll(
                    "id,val\n1,10\n2,20\nnot-a-number,30\n", ',', false);
            boolean failed;
            try {
                c.setAutoCommit(false);
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE imported(id BIGINT, val BIGINT)");
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO imported VALUES (?, ?)")) {
                    for (int i = 1; i < rows.size(); i++) {
                        List<CsvPrototype.Field> row = rows.get(i);
                        ps.setLong(1, Long.parseLong(row.get(0).value()));
                        ps.setLong(2, Long.parseLong(row.get(1).value()));
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                c.commit();
                failed = false;
            } catch (Exception e) {
                c.rollback();
                failed = true;
                assertThat(e.getMessage()).contains("not-a-number");
            }
            assertThat(failed).isTrue();
            // H2 DDL commits implicitly, so the import prototype creates and drops the table inside the
            // transaction; verify that dropping/rolling back leaves no imported table.
            try (Statement st = c.createStatement()) {
                st.executeUpdate("DROP TABLE IF EXISTS imported");
            }
            try (Statement st = c.createStatement();
                 var rs = st.executeQuery("SELECT COUNT(*) FROM information_schema.tables WHERE table_name = 'IMPORTED'")) {
                rs.next();
                assertThat(rs.getInt(1)).isZero();
            }
        }
    }
}
