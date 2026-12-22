package net.weichware.jtable.io;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.model.SchemaIntrospector;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.H2Urls;
import net.weichware.jtable.storage.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CsvImportTest {

    private static List<List<CsvField>> parse(String text, char delimiter, char quote, boolean backslash)
            throws IOException {
        List<List<CsvField>> rows = new ArrayList<>();
        try (CsvReader reader = new CsvReader(new StringReader(text), delimiter, quote, backslash)) {
            List<CsvField> row;
            while ((row = reader.nextRow()) != null) {
                rows.add(row);
            }
        }
        return rows;
    }

    @Test
    void tokenizerHandlesQuotesNewlinesBomEscapesEmptyFieldsAndBlankLines() throws Exception {
        String csv = "\uFEFFid,name,note\r\n1,\"a,b\",\"line1\nline2\"\r\n\r\n2,,\"\"\r\n3,\"say \"\"hi\"\"\",";
        List<List<CsvField>> rows = parse(csv, ',', '"', false);
        assertThat(rows).hasSize(4);
        assertThat(rows.get(0)).extracting(CsvField::value).containsExactly("id", "name", "note");
        assertThat(rows.get(1)).extracting(CsvField::value).containsExactly("1", "a,b", "line1\nline2");
        assertThat(rows.get(2).get(1)).isEqualTo(new CsvField("", false));
        assertThat(rows.get(2).get(2)).isEqualTo(new CsvField("", true));
        assertThat(rows.get(3).get(1).value()).isEqualTo("say \"hi\"");
        assertThat(rows.get(3).get(2)).isEqualTo(new CsvField("", false));

        // Backslash escaping + single quote + semicolon/pipe delimiters.
        List<List<CsvField>> escaped = parse("a;'it\\'s';c\nx;'a;b';y", ';', '\'', true);
        assertThat(escaped).hasSize(2);
        assertThat(escaped.get(0).get(1).value()).isEqualTo("it's");
        assertThat(escaped.get(1).get(1).value()).isEqualTo("a;b");
        List<List<CsvField>> pipe = parse("a|b\n1|2", '|', '"', false);
        assertThat(pipe.get(1)).extracting(CsvField::value).containsExactly("1", "2");

        assertThatThrownBy(() -> parse("a,\"unterminated", ',', '"', false))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("Unterminated");
        assertThatThrownBy(() -> parse("a,\"x\"junk", ',', '"', false))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("Unexpected character");
        assertThat(parse("", ',', '"', false)).isEmpty();
    }

    @Test
    void charsetDetectionPrefersBomOrderThenStrictUtf8ThenDefault() {
        assertThat(CsvCharsetDetector.detect(new byte[]{0, 0, (byte) 0xFE, (byte) 0xFF, 0})
                .charset()).isEqualTo(Charset.forName("UTF-32BE"));
        assertThat(CsvCharsetDetector.detect(new byte[]{(byte) 0xFF, (byte) 0xFE, 0, 0, 0})
                .charset()).isEqualTo(Charset.forName("UTF-32LE"));
        assertThat(CsvCharsetDetector.detect(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF, 'a'})
                .charset()).isEqualTo(StandardCharsets.UTF_8);
        assertThat(CsvCharsetDetector.detect(new byte[]{(byte) 0xFE, (byte) 0xFF, 0, 'a'})
                .charset()).isEqualTo(StandardCharsets.UTF_16BE);
        assertThat(CsvCharsetDetector.detect(new byte[]{(byte) 0xFF, (byte) 0xFE, 'a', 0})
                .charset()).isEqualTo(StandardCharsets.UTF_16LE);
        byte[] valid = "héllo,ü".getBytes(StandardCharsets.UTF_8);
        assertThat(CsvCharsetDetector.detect(valid).charset()).isEqualTo(StandardCharsets.UTF_8);
        byte[] invalid = new byte[]{(byte) 0xFF, (byte) 0xFF, 0x41};
        CsvCharsetDetector.Detection fallback = CsvCharsetDetector.detect(invalid);
        assertThat(fallback.charset()).isEqualTo(Charset.defaultCharset());
        assertThat(fallback.bomLength()).isZero();
        assertThat(CsvCharsetDetector.bomLengthFor(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF},
                StandardCharsets.UTF_8)).isEqualTo(3);
        assertThat(CsvCharsetDetector.bomLengthFor(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF},
                StandardCharsets.UTF_16LE)).isZero();
        // Generic UTF-16 must not have the BOM bytes stripped: its decoder uses the BOM for endianness.
        assertThat(CsvCharsetDetector.bomLengthFor(new byte[]{(byte) 0xFF, (byte) 0xFE, 'a', 0},
                StandardCharsets.UTF_16)).isZero();
        assertThat(CsvCharsetDetector.bomLengthFor(new byte[]{(byte) 0xFE, (byte) 0xFF, 0, 'a'},
                StandardCharsets.UTF_16)).isZero();
    }

    @Test
    void delimiterDetectionAndHeadersWork() throws Exception {
        assertThat(CsvDelimiterDetector.detect("a;b;c\n1;2;3\n4;5;6")).isEqualTo(';');
        assertThat(CsvDelimiterDetector.detect("a\tb\tc\n1\t2\t3")).isEqualTo('\t');
        assertThat(CsvDelimiterDetector.detect("a|b\n1|2")).isEqualTo('|');
        assertThat(CsvDelimiterDetector.detect("a,b,c\n1,2,3")).isEqualTo(',');
        // Commas inside quoted fields should not beat consistent semicolons.
        assertThat(CsvDelimiterDetector.detect("name;desc\nx;\"a,b,c,d\"\ny;\"e,f,g,h\"")).isEqualTo(';');
        assertThat(CsvDelimiterDetector.detect("single column\nline two")).isEqualTo(',');

        assertThat(CsvHeaders.sanitize(List.of(" a ", "", "b", "b", "B", "col_2")))
                .containsExactly("a", "col_2", "b", "col_4", "col_5", "col_6");
        assertThat(CsvHeaders.sanitize(List.of("Col_1", "x")))
                .containsExactly("Col_1", "x");
        assertThat(CsvHeaders.sanitize(List.of("", "Col_1")))
                .containsExactly("col_1", "col_2");
        assertThat(CsvHeaders.sanitize(List.of("  ", "col_1"))).containsExactly("col_1", "col_2");
        assertThat(CsvHeaders.sanitize(List.of("x", " x "))).containsExactly("x", "col_2");

        assertThat(CsvHeaders.looksLikeHeader(parse("id,name\n1,alice", ',', '"', false))).isTrue();
        assertThat(CsvHeaders.looksLikeHeader(parse("id,name\n1,2", ',', '"', false))).isTrue();
        // first row has numeric/date typed value or duplicate -> not a header
        assertThat(CsvHeaders.looksLikeHeader(parse("id,2\n1,2", ',', '"', false))).isFalse();
        assertThat(CsvHeaders.looksLikeHeader(parse("id,2024-01-01\n1,2", ',', '"', false))).isFalse();
        assertThat(CsvHeaders.looksLikeHeader(parse("id,id\n1,2", ',', '"', false))).isFalse();
        assertThat(CsvHeaders.looksLikeHeader(parse("onlyrow", ',', '"', false))).isFalse();
    }

    @Test
    void typeInferenceCoversRulesAndStrictIsoValidation() {
        assertThat(CsvTypeInference.infer(List.of("true", "FALSE", ""), 1000))
                .isEqualTo(CsvTypeSpec.parse("BOOLEAN"));
        assertThat(CsvTypeInference.infer(List.of("1", "-2", "9223372036854775807"), 1000))
                .isEqualTo(CsvTypeSpec.parse("BIGINT"));
        assertThat(CsvTypeInference.infer(List.of("9223372036854775808", "1"), 1000))
                .isEqualTo(CsvTypeSpec.parse("DOUBLE PRECISION"));
        assertThat(CsvTypeInference.infer(List.of("1e3", "2.5"), 1000))
                .isEqualTo(CsvTypeSpec.parse("DOUBLE PRECISION"));
        assertThat(CsvTypeInference.infer(List.of("1", "2.5", "123.456"), 1000))
                .isEqualTo(CsvTypeSpec.parse("DECIMAL(6,3)"));
        assertThat(CsvTypeInference.infer(List.of("1.0", "2.00"), 1000))
                .isEqualTo(CsvTypeSpec.parse("DECIMAL(3,2)"));
        assertThat(CsvTypeInference.infer(List.of(".123456", ".000000"), 1000))
                .isEqualTo(CsvTypeSpec.parse("DECIMAL(7,6)"));
        assertThat(CsvTypeInference.infer(List.of(".123456", "1.02"), 1000))
                .isEqualTo(CsvTypeSpec.parse("DECIMAL(7,6)"));
        assertThat(CsvTypeInference.infer(List.of("2024-01-01", "2024-02-29"), 1000))
                .isEqualTo(CsvTypeSpec.parse("DATE"));
        // Invalid date is not a DATE; mixed with a valid date becomes VARCHAR.
        assertThat(CsvTypeInference.infer(List.of("2024-02-30", "2024-01-01"), 1000))
                .isEqualTo(CsvTypeSpec.parse("VARCHAR"));
        assertThat(CsvTypeInference.infer(List.of("10:11", "10:11:12.123"), 1000))
                .isEqualTo(CsvTypeSpec.parse("TIME"));
        assertThat(CsvTypeInference.infer(List.of("2024-01-01 10:11", "2024-01-01T10:11:12"), 1000))
                .isEqualTo(CsvTypeSpec.parse("TIMESTAMP"));
        assertThat(CsvTypeInference.infer(List.of("2024-01-01", "2024-01-01 10:11"), 1000))
                .isEqualTo(CsvTypeSpec.parse("VARCHAR"));
        assertThat(CsvTypeInference.infer(List.of("true", "1"), 1000))
                .isEqualTo(CsvTypeSpec.parse("VARCHAR"));
        assertThat(CsvTypeInference.infer(List.of("", ""), 1000))
                .isEqualTo(CsvTypeSpec.parse("VARCHAR"));
        assertThat(CsvTypeInference.infer(List.of("yes", "no"), 1000))
                .isEqualTo(CsvTypeSpec.parse("VARCHAR"));
        // Only the first maxRows values are inspected.
        assertThat(CsvTypeInference.infer(List.of("1", "2", "not-a-number"), 2))
                .isEqualTo(CsvTypeSpec.parse("BIGINT"));
    }

    @Test
    void analyzerDetectsUtf8HeaderTypesPreviewAndReanalyzesOptions(@TempDir Path root) throws Exception {
        Path file = root.resolve("people.csv");
        String csv = " id ,name,active,joined,score\n1,Alice,true,2024-01-02,10.5\n2,Bob,false,2024-02-03,20\n3,\"\",TRUE,2024-03-04,\n";
        Files.writeString(file, csv, StandardCharsets.UTF_8);
        CsvAnalysis analysis = CsvAnalyzer.analyze(file);
        assertThat(analysis.charset()).isEqualTo(StandardCharsets.UTF_8);
        assertThat(analysis.delimiter()).isEqualTo(',');
        assertThat(analysis.hasHeader()).isTrue();
        assertThat(analysis.headers()).containsExactly("id", "name", "active", "joined", "score");
        assertThat(analysis.columns()).extracting(c -> c.type().sql())
                .containsExactly("BIGINT", "VARCHAR", "BOOLEAN", "DATE", "DECIMAL(3,1)");
        assertThat(analysis.previewRows()).hasSize(3);
        assertThat(analysis.previewRows().get(2).get(1)).isEqualTo(new CsvField("", true));

        // UTF-16LE with BOM.
        Path utf16 = root.resolve("utf16.csv");
        byte[] bom = {(byte) 0xFF, (byte) 0xFE};
        byte[] body = "name;v\nü;1\n".getBytes(StandardCharsets.UTF_16LE);
        byte[] all = new byte[bom.length + body.length];
        System.arraycopy(bom, 0, all, 0, bom.length);
        System.arraycopy(body, 0, all, bom.length, body.length);
        Files.write(utf16, all);
        CsvAnalysis u = CsvAnalyzer.analyze(utf16);
        assertThat(u.charset()).isEqualTo(StandardCharsets.UTF_16LE);
        assertThat(u.delimiter()).isEqualTo(';');
        assertThat(u.previewRows().get(0).get(0).value()).isEqualTo("ü");

        // Generic UTF-16 selected by the user must decode both LE and BE BOM files correctly.
        Path genLe = root.resolve("gen16le.csv");
        byte[] leBody = "name;v\nü;1\n".getBytes(StandardCharsets.UTF_16LE);
        byte[] leAll = new byte[leBody.length + 2];
        leAll[0] = (byte) 0xFF;
        leAll[1] = (byte) 0xFE;
        System.arraycopy(leBody, 0, leAll, 2, leBody.length);
        Files.write(genLe, leAll);
        CsvAnalysis genLeAnalysis = CsvAnalyzer.analyze(genLe, StandardCharsets.UTF_16, ';', '"', false);
        assertThat(genLeAnalysis.hasHeader()).isTrue();
        assertThat(genLeAnalysis.headers()).containsExactly("name", "v");
        assertThat(genLeAnalysis.previewRows()).hasSize(1);
        assertThat(genLeAnalysis.previewRows().get(0).get(0).value()).isEqualTo("ü");

        Path genBe = root.resolve("gen16be.csv");
        byte[] beBody = "name;v\nü;1\n".getBytes(StandardCharsets.UTF_16BE);
        byte[] beAll = new byte[beBody.length + 2];
        beAll[0] = (byte) 0xFE;
        beAll[1] = (byte) 0xFF;
        System.arraycopy(beBody, 0, beAll, 2, beBody.length);
        Files.write(genBe, beAll);
        CsvAnalysis genBeAnalysis = CsvAnalyzer.analyze(genBe, StandardCharsets.UTF_16, ';', '"', false);
        assertThat(genBeAnalysis.hasHeader()).isTrue();
        assertThat(genBeAnalysis.headers()).containsExactly("name", "v");
        assertThat(genBeAnalysis.previewRows().get(0).get(0).value()).isEqualTo("ü");

        // No header -> generated col_N names and numeric first row becomes data.
        Path noHeader = root.resolve("numbers.csv");
        Files.writeString(noHeader, "1;2024-01-01\n2;2024-01-02\n");
        CsvAnalysis nh = CsvAnalyzer.analyze(noHeader);
        assertThat(nh.hasHeader()).isFalse();
        assertThat(nh.headers()).containsExactly("col_1", "col_2");
        assertThat(nh.columns().get(0).type()).isEqualTo(CsvTypeSpec.parse("BIGINT"));
        assertThat(nh.columns().get(1).type()).isEqualTo(CsvTypeSpec.parse("DATE"));
        assertThat(nh.previewRows()).hasSize(2);

        // Explicit header override on reanalysis puts the first row into preview as data.
        CsvAnalysis forcedNoHeader = CsvAnalyzer.reanalyze(analysis, StandardCharsets.UTF_8, ',', '"',
                false, false);
        assertThat(forcedNoHeader.hasHeader()).isFalse();
        assertThat(forcedNoHeader.headers()).hasSize(5);
        assertThat(forcedNoHeader.previewRows()).hasSize(4);

        // Trim-columns applies before type inference.
        Path padded = root.resolve("padded.csv");
        Files.writeString(padded, "id,day,amt\n 1 , 2024-01-02 , 3.5 \n");
        CsvAnalysis rawPad = CsvAnalyzer.analyze(padded, StandardCharsets.UTF_8, ',', '"', false,
                true, false, false);
        assertThat(rawPad.columns()).extracting(c -> c.type().sql())
                .containsExactly("VARCHAR", "VARCHAR", "VARCHAR");
        CsvAnalysis trimmedPad = CsvAnalyzer.analyze(padded, StandardCharsets.UTF_8, ',', '"', false,
                true, true, false);
        assertThat(trimmedPad.columns().get(0).type().sql()).isEqualTo("BIGINT");
        assertThat(trimmedPad.columns().get(1).type().sql()).isEqualTo("DATE");
        assertThat(trimmedPad.columns().get(2).type().sql()).startsWith("DECIMAL");
        CsvAnalysis reTrimmedPad = CsvAnalyzer.reanalyze(rawPad, StandardCharsets.UTF_8, ',', '"',
                false, true, true, true, false);
        assertThat(reTrimmedPad.columns().get(0).type().sql()).isEqualTo("BIGINT");
        assertThat(reTrimmedPad.columns().get(1).type().sql()).isEqualTo("DATE");

        // Windows-1252 file decodes with explicit charset fallback (no UTF-8 validity).
        Path cp = root.resolve("cp.csv");
        Files.write(cp, new byte[]{'n', ',', 'n', '\n', (byte) 0xE9, ',', '1', '\n'});
        CsvAnalysis cpA = CsvAnalyzer.reanalyze(analysis, Charset.forName("windows-1252"), ',', '"', false, true);
        // reanalyze uses the passed file? It uses base.file() (people.csv), so decode check via direct analyze:
        CsvAnalysis cpB = CsvAnalyzer.analyze(cp);
        assertThat(cpB.charset()).isEqualTo(Charset.defaultCharset()); // invalid UTF-8 fallback
        CsvAnalysis cpC = CsvAnalyzer.analyze(cp, Charset.forName("windows-1252"), ',', '"', false);
        assertThat(cpC.previewRows().get(1).get(0).value()).isEqualTo("é");
    }

    @Test
    void importSuccessQuotedEmptySemanticsTypesUnicodeAndPromotion(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (Workspace ws = Workspace.createInMemory(locator, store)) {
            Path file = root.resolve("data.csv");
            String csv = "flag;num;amount;day;tm;ts;txt\n"
                    + "true;9007199254740991;12.340;2024-01-02;03:04:05;2024-01-02 03:04:05;\"üñïçødé\"\n"
                    + "false;;;2024-02-03;04:05;2024-02-03T04:05:06;\"\"\n"
                    + "true;5;0.5;2024-02-29;23:59:59.5;2024-03-01 00:00:00.123;\n"
                    + "true;7;1;2024-03-01;00:00;2024-03-01T00:00;\"line1\nline2\"\n";
            Files.writeString(file, csv, StandardCharsets.UTF_8);
            List<CsvColumnConfig> cols = List.of(
                    new CsvColumnConfig("flag", CsvTypeSpec.parse("BOOLEAN"), ""),
                    new CsvColumnConfig("num", CsvTypeSpec.parse("BIGINT"), ""),
                    new CsvColumnConfig("amount", CsvTypeSpec.parse("DECIMAL(10,3)"), ""),
                    new CsvColumnConfig("day", CsvTypeSpec.parse("DATE"), ""),
                    new CsvColumnConfig("tm", CsvTypeSpec.parse("TIME"), ""),
                    new CsvColumnConfig("ts", CsvTypeSpec.parse("TIMESTAMP"), ""),
                    new CsvColumnConfig("txt", CsvTypeSpec.parse("VARCHAR"), ""));
            CsvImportConfig config = new CsvImportConfig(file, StandardCharsets.UTF_8, ';', '"', false,
                    true, cols, "imported");
            CsvImportService.ImportResult result = CsvImportService.importCsv(ws, config, null, () -> false);
            assertThat(result.tableName()).isEqualTo("imported");
            assertThat(result.rowCount()).isEqualTo(4);
            assertThat(ws.isMemory()).isFalse(); // promoted before import
            assertThat(ws.isDirty()).isTrue();
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT \"flag\", \"num\", \"amount\", \"day\", \"tm\", \"ts\", \"txt\" FROM "
                             + net.weichware.jtable.storage.SqlIdentifiers.qualified("PUBLIC", "imported")
                             + " ORDER BY \"day\"")) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getBoolean(1)).isTrue();
                    assertThat(rs.getLong(2)).isEqualTo(9007199254740991L);
                    assertThat(rs.getBigDecimal(3)).isEqualByComparingTo("12.340");
                    assertThat(rs.getObject(4, java.time.LocalDate.class)).isEqualTo(java.time.LocalDate.of(2024, 1, 2));
                    assertThat(rs.getObject(5, java.time.LocalTime.class)).isEqualTo(java.time.LocalTime.of(3, 4, 5));
                    assertThat(rs.getObject(6, java.time.LocalDateTime.class))
                            .isEqualTo(java.time.LocalDateTime.of(2024, 1, 2, 3, 4, 5));
                    assertThat(rs.getString(7)).isEqualTo("üñïçødé");
                    // Row 2: unquoted empty -> NULL, quoted empty on text -> ''
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getBoolean(1)).isFalse();
                    assertThat(rs.getObject(2)).isNull();
                    assertThat(rs.getObject(3)).isNull();
                    assertThat(rs.getString(7)).isEqualTo("");
                    // Row 3 quoted empty on text? unquoted empty -> NULL; timestamp fraction
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getObject(7)).isNull();
                    assertThat(rs.getObject(6, java.time.LocalDateTime.class))
                            .isEqualTo(java.time.LocalDateTime.of(2024, 3, 1, 0, 0, 0, 123_000_000));
                    // Missing trailing fields become NULL.
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getString(7)).isEqualTo("line1\nline2");
                    assertThat(rs.next()).isFalse();
                }
                return null;
            });
            // Editing flow can load imported table
            assertThat(ws.listTables()).contains(new TableRef("PUBLIC", "imported"));
        } finally {
            store.close();
        }
    }

    @Test
    void csvImportSupportsCustomDatePatternAndTsvPreset(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (Workspace ws = Workspace.createInMemory(locator, store)) {
            Path file = root.resolve("dates.tsv");
            Files.writeString(file, "day\tamount\n02.01.2024\t1234.50\n", StandardCharsets.UTF_8);
            CsvImportConfig config = new CsvImportConfig(file, StandardCharsets.UTF_8, '\t', '"', false, true,
                    List.of(new CsvColumnConfig("day", CsvTypeSpec.parse("DATE"), "dd.MM.yyyy"),
                            new CsvColumnConfig("amount", CsvTypeSpec.parse("DECIMAL(8,2)"), "")),
                    "dates");
            CsvImportService.importCsv(ws, config, null, () -> false);
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT \"day\", \"amount\" FROM "
                             + net.weichware.jtable.storage.SqlIdentifiers.qualified("PUBLIC", "dates"))) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getObject(1, java.time.LocalDate.class)).isEqualTo(java.time.LocalDate.of(2024, 1, 2));
                    assertThat(rs.getBigDecimal(2)).isEqualByComparingTo("1234.50");
                }
                return null;
            });
            // Conversion error reports row, column, offending value and expected type, and leaves no table.
            Files.writeString(file, "day\tamount\n02.01.2024\t1.00\n31.02.2024\t2.00\n");
            CsvImportConfig bad = new CsvImportConfig(file, StandardCharsets.UTF_8, '\t', '"', false, true,
                    List.of(new CsvColumnConfig("day", CsvTypeSpec.parse("DATE"), "dd.MM.yyyy"),
                            new CsvColumnConfig("amount", CsvTypeSpec.parse("DECIMAL(8,2)"), "")),
                    "bad_dates");
            assertThatThrownBy(() -> CsvImportService.importCsv(ws, bad, null, () -> false))
                    .isInstanceOf(CsvImportException.class)
                    .hasMessageContaining("Row 2")
                    .hasMessageContaining("day")
                    .hasMessageContaining("31.02.2024")
                    .hasMessageContaining("DATE");
            assertThat(ws.listTables()).noneMatch(r -> r.name().equals("bad_dates"));
        } finally {
            store.close();
        }
    }

    @Test
    void importFailureCancelAndConstraintErrorRollbackDropTableAndKeepExistingData(@TempDir Path root)
            throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (Workspace ws = Workspace.createInMemory(locator, store)) {
            CsvImportConfig base = new CsvImportConfig(root.resolve("x.csv"), StandardCharsets.UTF_8, ',', '"',
                    false, true, List.of(
                    new CsvColumnConfig("a", CsvTypeSpec.parse("INTEGER"), ""),
                    new CsvColumnConfig("b", CsvTypeSpec.parse("VARCHAR"), "")), "target");
            Path file = root.resolve("bad.csv");
            Files.writeString(file, "a,b\n1,ok\nnot_int,value\n3,ok\n");
            CsvImportConfig bad = new CsvImportConfig(file, StandardCharsets.UTF_8, ',', '"', false, true,
                    base.columns(), "target");
            assertThatThrownBy(() -> CsvImportService.importCsv(ws, bad, null, () -> false))
                    .isInstanceOf(CsvImportException.class)
                    .hasMessageContaining("Row 2")
                    .hasMessageContaining("a")
                    .hasMessageContaining("not_int")
                    .hasMessageContaining("INTEGER");
            assertThat(ws.listTables()).isEmpty();
            assertThat(ws.isDirty()).isFalse(); // promotion did not mark dirty

            // Cancellation before completion drops table.
            Path big = root.resolve("big.csv");
            StringBuilder sb = new StringBuilder("a,b\n");
            for (int i = 0; i < 100; i++) {
                sb.append(i).append(",v").append(i).append('\n');
            }
            Files.writeString(big, sb.toString());
            AtomicInteger cancellationChecks = new AtomicInteger();
            CsvImportConfig cancelledConfig = new CsvImportConfig(big, StandardCharsets.UTF_8, ',', '"', false,
                    true, base.columns(), "cancelled_target");
            assertThatThrownBy(() -> CsvImportService.importCsv(ws, cancelledConfig, null,
                    () -> cancellationChecks.incrementAndGet() > 5))
                    .isInstanceOf(CsvImportCancelledException.class)
                    .hasMessageContaining("cancelled");
            assertThat(ws.listTables()).noneMatch(r -> r.name().equals("cancelled_target"));

            // Constraint/type error during executeBatch (CHAR overflow) rolls back and drops created table.
            Path longValues = root.resolve("long.csv");
            Files.writeString(longValues, "c\n123456\nabc\n");
            CsvImportConfig overflow = new CsvImportConfig(longValues, StandardCharsets.UTF_8, ',', '"', false,
                    true, List.of(new CsvColumnConfig("c", CsvTypeSpec.parse("CHAR(3)"), "")), "too_long");
            assertThatThrownBy(() -> CsvImportService.importCsv(ws, overflow, null, () -> false))
                    .isInstanceOf(CsvImportException.class)
                    .hasMessageContaining("Row 1")
                    .hasMessageContaining("c")
                    .hasMessageContaining("123456")
                    .hasMessageContaining("CHAR(3)");
            assertThat(ws.listTables()).noneMatch(r -> r.name().equals("too_long"));

            // Bad row field count reports row and leaves no table.
            Path extra = root.resolve("extra.csv");
            Files.writeString(extra, "a,b\n1,2,3\n");
            CsvImportConfig extraConfig = new CsvImportConfig(extra, StandardCharsets.UTF_8, ',', '"', false,
                    true, base.columns(), "extra_fields");
            assertThatThrownBy(() -> CsvImportService.importCsv(ws, extraConfig, null, () -> false))
                    .isInstanceOf(CsvImportException.class)
                    .hasMessageContaining("Row 1")
                    .hasMessageContaining("expected 2");
            assertThat(ws.listTables()).isEmpty();
            // Existing table target validation before starting.
            Files.writeString(file, "a,b\n1,2\n");
            CsvImportConfig good = new CsvImportConfig(file, StandardCharsets.UTF_8, ',', '"', false, true,
                    base.columns(), "existing");
            CsvImportService.importCsv(ws, good, null, () -> false);
            CsvImportConfig duplicate = new CsvImportConfig(file, StandardCharsets.UTF_8, ',', '"', false, true,
                    base.columns(), "existing");
            assertThatThrownBy(() -> CsvImportService.importCsv(ws, duplicate, null, () -> false))
                    .isInstanceOf(CsvImportException.class)
                    .hasMessageContaining("already exists");
            // Existing data remains intact.
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM "
                             + net.weichware.jtable.storage.SqlIdentifiers.qualified("PUBLIC", "existing"))) {
                    rs.next();
                    assertThat(rs.getInt(1)).isEqualTo(1);
                }
                return null;
            });
        } finally {
            store.close();
        }
    }

    @Test
    void headerTrimValueTrimAndUppercaseSnakeOptions(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (Workspace ws = Workspace.createInMemory(locator, store)) {
            Path file = root.resolve("names.csv");
            Files.writeString(file, " First Name , Last Name ,Value\n  Ada  ,  Lovelace , 42 \n",
                    StandardCharsets.UTF_8);

            CsvAnalysis untrimmed = CsvAnalyzer.analyze(file, StandardCharsets.UTF_8, ',', '"', false,
                    false, false);
            assertThat(untrimmed.headers()).containsExactly(" First Name ", " Last Name ", "Value");
            CsvAnalysis trimmedSnake = CsvAnalyzer.analyze(file, StandardCharsets.UTF_8, ',', '"', false,
                    true, true);
            assertThat(trimmedSnake.headers()).containsExactly("FIRST_NAME", "LAST_NAME", "VALUE");

            // Case-insensitive duplicate column names are rejected before DDL.
            List<CsvColumnConfig> dupCaseCols = List.of(
                    new CsvColumnConfig("Name", CsvTypeSpec.parse("VARCHAR"), ""),
                    new CsvColumnConfig("NAME", CsvTypeSpec.parse("VARCHAR"), ""));
            CsvImportConfig dupCaseConfig = new CsvImportConfig(file, StandardCharsets.UTF_8, ',', '"',
                    false, true, dupCaseCols, "dup_case");
            assertThatThrownBy(() -> CsvImportService.validateConfig(ws, dupCaseConfig))
                    .isInstanceOf(CsvImportException.class)
                    .hasMessageContaining("duplicate column name");

            // Default options trim headers, not values, and keep names as-is.
            List<CsvColumnConfig> untrimmedCols = List.of(
                    new CsvColumnConfig(" First Name ", CsvTypeSpec.parse("VARCHAR"), ""),
                    new CsvColumnConfig(" Last Name ", CsvTypeSpec.parse("VARCHAR"), ""),
                    new CsvColumnConfig("Value", CsvTypeSpec.parse("BIGINT"), ""));
            CsvImportConfig rawConfig = new CsvImportConfig(file, StandardCharsets.UTF_8, ',', '"', false,
                    true, untrimmedCols, "raw_table", false, List.of())
                    .withOptions(false, false, false);
            CsvImportService.importCsv(ws, rawConfig, null, () -> false);
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT \" First Name \", \" Last Name \", \"Value\" FROM "
                             + net.weichware.jtable.storage.SqlIdentifiers.qualified("PUBLIC", "raw_table"))) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getString(1)).isEqualTo("  Ada  ");
                    assertThat(rs.getString(2)).isEqualTo("  Lovelace ");
                    assertThat(rs.getLong(3)).isEqualTo(42L);
                    assertThat(rs.next()).isFalse();
                }
                return null;
            });

            // Uppercase snake + trim columns converts table/column names and trims cell values.
            List<CsvColumnConfig> snakeCols = List.of(
                    new CsvColumnConfig(" First Name ", CsvTypeSpec.parse("VARCHAR"), ""),
                    new CsvColumnConfig(" Last Name ", CsvTypeSpec.parse("VARCHAR"), ""),
                    new CsvColumnConfig("Value", CsvTypeSpec.parse("BIGINT"), ""));
            CsvImportConfig snakeConfig = new CsvImportConfig(file, StandardCharsets.UTF_8, ',', '"', false,
                    true, snakeCols, " sales data ", false, List.of())
                    .withOptions(true, true, true);
            CsvImportService.importCsv(ws, snakeConfig, null, () -> false);
            assertThat(ws.listTables()).extracting(TableRef::name).contains("SALES_DATA");
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery(
                             "SELECT \"FIRST_NAME\", \"LAST_NAME\", \"VALUE\" FROM "
                             + net.weichware.jtable.storage.SqlIdentifiers.qualified("PUBLIC", "SALES_DATA"))) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getString(1)).isEqualTo("Ada");
                    assertThat(rs.getString(2)).isEqualTo("Lovelace");
                    assertThat(rs.getLong(3)).isEqualTo(42L);
                    assertThat(rs.next()).isFalse();
                }
                return null;
            });
        } finally {
            store.close();
        }
    }

    @Test
    void tableNameSanitizationAndValidation() {
        assertThat(CsvTableNames.sanitize("123 sales-report (final)")).startsWith("t_").contains("123")
                .doesNotContain("-").doesNotContain(" ");
        assertThat(CsvTableNames.sanitize("_jtabular_data")).doesNotStartWith("_jtabular_");
        assertThat(CsvTableNames.sanitize("!!!")).isEqualTo("table");
        assertThat(CsvTableNames.sanitizeFileName(Path.of("/x/My Sales.csv"))).isEqualTo("My_Sales");
        assertThat(CsvTableNames.sanitize("a".repeat(200))).hasSize(CsvTableNames.MAX_LENGTH);
        assertThatThrownBy(() -> CsvTableNames.validate("_jtabular_x"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("reserved");
        assertThatThrownBy(() -> CsvTableNames.validate(" "))
                .isInstanceOf(IllegalArgumentException.class);
        // CSV column/type parsing validation.
        assertThat(CsvTypeSpec.parse("varchar(12)").sql()).isEqualTo("VARCHAR(12)");
        assertThat(CsvTypeSpec.parse("numeric(8,2)").sql()).isEqualTo("DECIMAL(8,2)");
        assertThat(CsvTypeSpec.parse("double precision").sql()).isEqualTo("DOUBLE PRECISION");
        assertThatThrownBy(() -> CsvTypeSpec.parse("DECIMAL(2,5)"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CsvTypeSpec.parse("DECIMAL(100001,2)"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(CsvTypeSpec.parse("DECIMAL(37,11)").sql()).isEqualTo("DECIMAL(37,11)");
        assertThatThrownBy(() -> CsvTypeSpec.parse("BOGUS"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void numberSeparatorsDriveParsingInferenceAndImport(@TempDir Path root) throws Exception {
        CsvNumberFormat english = CsvNumberFormat.defaults();
        assertThat(english.normalize("1,234.50")).isEqualTo("1234.50");
        assertThat(english.normalize("1234.5")).isEqualTo("1234.5");
        assertThat(english.normalize("-1,000")).isEqualTo("-1000");
        assertThat(english.normalize("1,234.5e2")).isEqualTo("1234.5e2");
        assertThat(english.normalizeOrNull("1,23.50")).isNull();
        assertThat(english.normalizeOrNull("1,234.5.6")).isNull();
        assertThat(english.normalizeOrNull("1,234,56")).isNull();

        CsvNumberFormat german = new CsvNumberFormat(',', '.');
        assertThat(german.normalize("1.234,50")).isEqualTo("1234.50");
        assertThat(german.normalize("1234,5")).isEqualTo("1234.5");
        assertThat(german.normalizeOrNull("1.23,50")).isNull();
        assertThat(german.normalizeOrNull("1.234.567,89")).isEqualTo("1234567.89");

        CsvNumberFormat ungrouped = new CsvNumberFormat('.', CsvNumberFormat.NO_THOUSANDS_SEPARATOR);
        assertThat(ungrouped.normalize("1234.50")).isEqualTo("1234.50");
        assertThat(ungrouped.normalizeOrNull("1,234.50")).isNull();
        CsvNumberFormat space = new CsvNumberFormat(',', ' ');
        assertThat(space.normalize("1 234,50")).isEqualTo("1234.50");
        assertThatThrownBy(() -> new CsvNumberFormat(',', ','))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(CsvTypeInference.infer(List.of("1.234,50", "2,5"), 1000, german))
                .isEqualTo(CsvTypeSpec.parse("DECIMAL(6,2)"));
        assertThat(CsvTypeInference.infer(List.of("1,234.50", "2.5"), 1000, english))
                .isEqualTo(CsvTypeSpec.parse("DECIMAL(6,2)"));
        assertThat(CsvTypeInference.infer(List.of("1,234.50", "2.5"), 1000, ungrouped))
                .isEqualTo(CsvTypeSpec.parse("VARCHAR"));

        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (Workspace ws = Workspace.createInMemory(locator, store)) {
            Path file = root.resolve("german.csv");
            Files.writeString(file, "qty;amount\n1.000;1.234,50\n", StandardCharsets.UTF_8);
            CsvImportConfig config = new CsvImportConfig(file, StandardCharsets.UTF_8, ';', '"', false, true,
                    List.of(new CsvColumnConfig("qty", CsvTypeSpec.parse("BIGINT"), ""),
                            new CsvColumnConfig("amount", CsvTypeSpec.parse("DECIMAL(8,2)"), "")),
                    "localized").withNumberFormat(german);
            CsvImportService.importCsv(ws, config, null, () -> false);
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT \"qty\", \"amount\" FROM "
                             + net.weichware.jtable.storage.SqlIdentifiers.qualified("PUBLIC", "localized"))) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getLong(1)).isEqualTo(1000L);
                    assertThat(rs.getBigDecimal(2)).isEqualByComparingTo("1234.50");
                }
                return null;
            });
        } finally {
            store.close();
        }
    }

    @Test
    void columnConstraintsIdentityAndCustomDecimalImport(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (Workspace ws = Workspace.createInMemory(locator, store)) {
            Path file = root.resolve("constrained.csv");
            Files.writeString(file, "id;code;name;amount\n"
                    + ";A;Alice;1.234,50\n"
                    + "7;B;Bob;2,00\n", StandardCharsets.UTF_8);
            List<CsvColumnConfig> columns = List.of(
                    new CsvColumnConfig("id", CsvTypeSpec.parse("INTEGER"), "")
                            .withConstraints(false, true, true),
                    new CsvColumnConfig("code", CsvTypeSpec.parse("VARCHAR(4)"), "")
                            .withConstraints(false, true, false),
                    new CsvColumnConfig("name", CsvTypeSpec.parse("VARCHAR(40)"), "")
                            .withConstraints(false, false, false),
                    new CsvColumnConfig("amount", CsvTypeSpec.parse("DECIMAL(12,3)"), ""));
            CsvImportConfig config = new CsvImportConfig(file, StandardCharsets.UTF_8, ';', '"', false, true,
                    columns, "constrained").withNumberFormat(new CsvNumberFormat(',', '.'));
            CsvImportService.importCsv(ws, config, null, () -> false);

            TableRef ref = new TableRef("PUBLIC", "constrained");
            var meta = ws.loadTable(ref);
            var id = meta.column("id");
            var code = meta.column("code");
            var name = meta.column("name");
            assertThat(id.identity()).isTrue();
            assertThat(id.primaryKey()).isTrue();
            assertThat(id.nullable()).isFalse();
            assertThat(code.primaryKey()).isTrue();
            assertThat(code.pkPosition()).isEqualTo(2);
            assertThat(name.nullable()).isFalse();
            assertThat(meta.column("amount").size()).isEqualTo(12);
            assertThat(meta.column("amount").decimalDigits()).isEqualTo(3);

            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT \"id\", \"code\", \"name\", \"amount\" FROM "
                             + net.weichware.jtable.storage.SqlIdentifiers.qualified("PUBLIC", "constrained")
                             + " ORDER BY \"id\"")) {
                    assertThat(rs.next()).isTrue();
                    long generated = rs.getLong(1);
                    assertThat(generated).isPositive();
                    assertThat(rs.getString(2)).isEqualTo("A");
                    assertThat(rs.getString(3)).isEqualTo("Alice");
                    assertThat(rs.getBigDecimal(4)).isEqualByComparingTo("1234.500");
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getLong(1)).isEqualTo(7L);
                    assertThat(rs.getString(2)).isEqualTo("B");
                    assertThat(rs.next()).isFalse();
                }
                return null;
            });

            Path appendFile = root.resolve("append_identity.csv");
            Files.writeString(appendFile, "id;code;name;amount\n;C;Carol;3,00\n", StandardCharsets.UTF_8);
            CsvImportConfig appendConfig = new CsvImportConfig(appendFile, StandardCharsets.UTF_8, ';', '"',
                    false, true, List.of(
                            new CsvColumnConfig("id", CsvTypeSpec.parse("INTEGER"), ""),
                            new CsvColumnConfig("code", CsvTypeSpec.parse("VARCHAR"), ""),
                            new CsvColumnConfig("name", CsvTypeSpec.parse("VARCHAR"), ""),
                            new CsvColumnConfig("amount", CsvTypeSpec.parse("DECIMAL(12,3)"), "")),
                    "constrained", true, List.of("id", "code", "name", "amount"))
                    .withNumberFormat(new CsvNumberFormat(',', '.'));
            CsvImportService.importCsv(ws, appendConfig, null, () -> false);
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT \"id\", \"code\", \"name\", \"amount\" FROM "
                             + net.weichware.jtable.storage.SqlIdentifiers.qualified("PUBLIC", "constrained")
                             + " WHERE \"code\" = 'C'")) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getLong(1)).isPositive();
                    assertThat(rs.getString(2)).isEqualTo("C");
                    assertThat(rs.getString(3)).isEqualTo("Carol");
                    assertThat(rs.getBigDecimal(4)).isEqualByComparingTo("3.000");
                }
                return null;
            });

            Path missing = root.resolve("missing_not_null.csv");
            Files.writeString(missing, "id;code;name;amount\n;A;;1,00\n", StandardCharsets.UTF_8);
            CsvImportConfig bad = new CsvImportConfig(missing, StandardCharsets.UTF_8, ';', '"', false, true,
                    columns, "missing_not_null").withNumberFormat(new CsvNumberFormat(',', '.'));
            assertThatThrownBy(() -> CsvImportService.importCsv(ws, bad, null, () -> false))
                    .isInstanceOf(CsvImportException.class)
                    .hasMessageContaining("Row 1")
                    .hasMessageContaining("name")
                    .hasMessageContaining("NOT NULL");
            assertThat(ws.listTables()).noneMatch(r -> r.name().equals("missing_not_null"));

            Path duplicateIdentity = root.resolve("two_identities.csv");
            Files.writeString(duplicateIdentity, "a;b\n1;2\n", StandardCharsets.UTF_8);
            List<CsvColumnConfig> twoIdentities = List.of(
                    new CsvColumnConfig("a", CsvTypeSpec.parse("INTEGER"), "").withIdentity(true),
                    new CsvColumnConfig("b", CsvTypeSpec.parse("INTEGER"), "").withIdentity(true));
            assertThatThrownBy(() -> CsvImportService.importCsv(ws,
                    new CsvImportConfig(duplicateIdentity, StandardCharsets.UTF_8, ';', '"', false, true,
                            twoIdentities, "two_identities"), null, () -> false))
                    .isInstanceOf(CsvImportException.class)
                    .hasMessageContaining("At most one identity");
        } finally {
            store.close();
        }
    }
}
