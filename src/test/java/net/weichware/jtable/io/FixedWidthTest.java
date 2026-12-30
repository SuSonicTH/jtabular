package net.weichware.jtable.io;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.grid.FilterSet;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FixedWidthTest {

    private static FixedWidthColumn col(String name, int width, String type, String pattern,
                                        FixedWidthAlignment alignment, boolean emptyAsNull) {
        return new FixedWidthColumn(name, width, CsvTypeSpec.parse(type), pattern, alignment, emptyAsNull);
    }

    private static FixedWidthColumn text(String name, int width, FixedWidthAlignment alignment) {
        return col(name, width, "VARCHAR", "", alignment, true);
    }

    private static FixedWidthSpec spec(FixedWidthMarker marker, FixedWidthPadding padding,
                                       FixedWidthOverlongPolicy policy, List<FixedWidthColumn> columns) {
        return new FixedWidthSpec(FixedWidthCharset.UTF_8, marker, padding, FixedWidthLineTerminator.lf(),
                policy, columns);
    }

    private static byte[] encode(FixedWidthSpec spec, List<FixedWidthValue>... rows) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        List<FixedWidthTruncation> warnings = new ArrayList<>();
        FixedWidthRecordWriter writer = new FixedWidthRecordWriter(out, spec, warnings::add);
        for (List<FixedWidthValue> row : rows) {
            writer.writeRecord(row);
        }
        writer.flush();
        return out.toByteArray();
    }

    private static List<FixedWidthRecord> decode(FixedWidthSpec spec, byte[] bytes) throws Exception {
        List<FixedWidthRecord> records = new ArrayList<>();
        try (FixedWidthRecordReader reader = new FixedWidthRecordReader(new ByteArrayInputStream(bytes), spec)) {
            FixedWidthRecord record;
            while ((record = reader.nextRecord()) != null) {
                records.add(record);
            }
        }
        return records;
    }

    private static byte[] fieldBytes(byte[] content, int width, FixedWidthMarker marker,
                                     FixedWidthAlignment alignment, byte padding) {
        int storage = width + (marker == FixedWidthMarker.OUTSIDE ? 1 : 0);
        byte[] field = new byte[storage];
        Arrays.fill(field, padding);
        if (marker == FixedWidthMarker.NONE) {
            if (alignment == FixedWidthAlignment.LEFT) {
                System.arraycopy(content, 0, field, 0, content.length);
            } else {
                System.arraycopy(content, 0, field, width - content.length, content.length);
            }
        } else if (marker == FixedWidthMarker.INSIDE) {
            if (alignment == FixedWidthAlignment.LEFT) {
                System.arraycopy(content, 0, field, 0, content.length);
                field[content.length] = 0;
            } else {
                int pad = width - 1 - content.length;
                System.arraycopy(content, 0, field, pad, content.length);
                field[width - 1] = 0;
            }
        } else {
            if (alignment == FixedWidthAlignment.LEFT) {
                System.arraycopy(content, 0, field, 0, content.length);
            } else {
                System.arraycopy(content, 0, field, width - content.length, content.length);
            }
            field[width] = 0;
        }
        return field;
    }

    @Test
    void everyMarkerAlignmentPaddingArrangementHasExactLayoutAndRoundTrips() throws Exception {
        byte[] content = {'a', 'b'};
        for (FixedWidthMarker marker : FixedWidthMarker.values()) {
            for (FixedWidthAlignment alignment : FixedWidthAlignment.values()) {
                for (FixedWidthPadding padding : List.of(FixedWidthPadding.space(), FixedWidthPadding.zero(),
                        FixedWidthPadding.custom(0x2A))) {
                    FixedWidthSpec spec = spec(marker, padding, FixedWidthOverlongPolicy.ERROR,
                            List.of(new FixedWidthColumn("A", 6, CsvTypeSpec.parse("VARCHAR"), "", alignment, true)));
                    FixedWidthLayout layout = new FixedWidthLayout(spec);
                    int expectedFieldLength = 6 + (marker == FixedWidthMarker.OUTSIDE ? 1 : 0);
                    assertThat(layout.dataLength()).isEqualTo(expectedFieldLength);
                    assertThat(layout.recordLength()).isEqualTo(expectedFieldLength + 1);
                    assertThat(layout.contentCapacity(0)).isEqualTo(marker == FixedWidthMarker.INSIDE ? 5 : 6);

                    byte[] actual = encode(spec, List.of(FixedWidthValue.text("ab")));
                    byte[] expectedField = fieldBytes(content, 6, marker, alignment,
                            (byte) padding.byteValue(StandardCharsets.UTF_8));
                    byte[] expected = new byte[expectedFieldLength + 1];
                    System.arraycopy(expectedField, 0, expected, 0, expectedFieldLength);
                    expected[expectedFieldLength] = '\n';
                    assertThat(actual).as(marker + "/" + alignment + "/" + padding.mode()).isEqualTo(expected);

                    List<FixedWidthRecord> records = decode(spec, actual);
                    assertThat(records).hasSize(1);
                    assertThat(records.get(0).fields().get(0).text()).isEqualTo("ab");
                }
            }
        }
    }

    @Test
    void terminatorVariantsAndRecordLengthAreCalculatedAndChecked() throws Exception {
        List<FixedWidthColumn> columns = List.of(text("A", 2, FixedWidthAlignment.LEFT),
                text("B", 3, FixedWidthAlignment.RIGHT));
        FixedWidthSpec none = new FixedWidthSpec(FixedWidthCharset.UTF_8, FixedWidthMarker.OUTSIDE,
                FixedWidthPadding.space(), FixedWidthLineTerminator.none(), FixedWidthOverlongPolicy.ERROR, columns);
        assertThat(new FixedWidthLayout(none).dataLength()).isEqualTo(2 + 1 + 3 + 1);
        assertThat(new FixedWidthLayout(none).recordLength()).isEqualTo(7);

        FixedWidthSpec custom = new FixedWidthSpec(FixedWidthCharset.UTF_8, FixedWidthMarker.NONE,
                FixedWidthPadding.space(), FixedWidthLineTerminator.custom(new byte[]{'|', '!'}),
                FixedWidthOverlongPolicy.ERROR, columns);
        assertThat(new FixedWidthLayout(custom).recordLength()).isEqualTo(2 + 3 + 2);
        byte[] bytes = encode(custom, List.of(FixedWidthValue.text("x"), FixedWidthValue.text("y")));
        assertThat(bytes).hasSize(7);
        assertThat(bytes[5]).isEqualTo((byte) '|');
        assertThat(bytes[6]).isEqualTo((byte) '!');

        FixedWidthSpec huge = new FixedWidthSpec(FixedWidthCharset.UTF_8, FixedWidthMarker.NONE,
                FixedWidthPadding.space(), FixedWidthLineTerminator.lf(), FixedWidthOverlongPolicy.ERROR,
                List.of(text("A", FixedWidthLayout.MAX_RECORD_BYTES - 1, FixedWidthAlignment.LEFT)));
        assertThat(new FixedWidthLayout(huge).recordLength()).isEqualTo(FixedWidthLayout.MAX_RECORD_BYTES);
        assertThatThrownBy(() -> new FixedWidthSpec(FixedWidthCharset.UTF_8, FixedWidthMarker.NONE,
                FixedWidthPadding.space(), FixedWidthLineTerminator.lf(), FixedWidthOverlongPolicy.ERROR,
                List.of(text("A", FixedWidthLayout.MAX_RECORD_BYTES, FixedWidthAlignment.LEFT),
                        text("B", 1, FixedWidthAlignment.LEFT))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maximum");
    }

    @Test
    void multibyteTextEbcicAndAllOverlongPoliciesBehaveCorrectly() throws Exception {
        FixedWidthSpec utf8Error = spec(FixedWidthMarker.NONE, FixedWidthPadding.space(),
                FixedWidthOverlongPolicy.ERROR,
                List.of(col("TXT", 5, "VARCHAR", "", FixedWidthAlignment.LEFT, true)));
        assertThatThrownBy(() -> encode(utf8Error, List.of(FixedWidthValue.text("ééé"))))
                .isInstanceOf(FixedWidthException.class)
                .hasMessageContaining("TXT")
                .hasMessageContaining("Row 1")
                .hasMessageContaining("6")
                .hasMessageContaining("5");

        List<FixedWidthTruncation> warnings = new ArrayList<>();
        FixedWidthSpec warnSpec = spec(FixedWidthMarker.NONE, FixedWidthPadding.space(),
                FixedWidthOverlongPolicy.TRUNCATE_WARN,
                List.of(col("TXT", 5, "VARCHAR", "", FixedWidthAlignment.LEFT, true)));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        FixedWidthRecordWriter writer = new FixedWidthRecordWriter(out, warnSpec, warnings::add);
        writer.writeRecord(List.of(FixedWidthValue.text("ééé")));
        writer.flush();
        assertThat(warnings).containsExactly(new FixedWidthTruncation("TXT", 1, 6, 4));
        assertThat(decode(warnSpec, out.toByteArray()).get(0).fields().get(0).text()).isEqualTo("éé");

        List<FixedWidthTruncation> silentWarnings = new ArrayList<>();
        FixedWidthSpec silentSpec = spec(FixedWidthMarker.NONE, FixedWidthPadding.space(),
                FixedWidthOverlongPolicy.TRUNCATE_SILENT,
                List.of(col("TXT", 5, "VARCHAR", "", FixedWidthAlignment.LEFT, true)));
        ByteArrayOutputStream silentOut = new ByteArrayOutputStream();
        new FixedWidthRecordWriter(silentOut, silentSpec, silentWarnings::add)
                .writeRecord(List.of(FixedWidthValue.text("ééé")));
        assertThat(silentWarnings).isEmpty();
        assertThat(decode(silentSpec, silentOut.toByteArray()).get(0).fields().get(0).text()).isEqualTo("éé");

        // Shift-JIS multibyte character is cut back to the last complete character.
        FixedWidthSpec sjis = new FixedWidthSpec(FixedWidthCharset.SHIFT_JIS, FixedWidthMarker.NONE,
                FixedWidthPadding.space(), FixedWidthLineTerminator.lf(), FixedWidthOverlongPolicy.TRUNCATE_WARN,
                List.of(text("JP", 3, FixedWidthAlignment.LEFT)));
        List<FixedWidthTruncation> sjisWarnings = new ArrayList<>();
        ByteArrayOutputStream sjisOut = new ByteArrayOutputStream();
        new FixedWidthRecordWriter(sjisOut, sjis, sjisWarnings::add)
                .writeRecord(List.of(FixedWidthValue.text("日本")));
        assertThat(sjisWarnings).singleElement()
                .extracting(FixedWidthTruncation::emittedBytes).isEqualTo(2);
        assertThat(decode(sjis, sjisOut.toByteArray()).get(0).fields().get(0).text()).isEqualTo("日");

        // EBCDIC uses its single-byte space as padding.
        FixedWidthSpec ebcdic = new FixedWidthSpec(FixedWidthCharset.IBM_037, FixedWidthMarker.NONE,
                FixedWidthPadding.space(), FixedWidthLineTerminator.lf(), FixedWidthOverlongPolicy.ERROR,
                List.of(text("E", 5, FixedWidthAlignment.LEFT)));
        byte[] ebcdicBytes = encode(ebcdic, List.of(FixedWidthValue.text("ABC")));
        Charset ibm037 = Charset.forName("IBM037");
        byte[] abc = "ABC".getBytes(ibm037);
        assertThat(Arrays.copyOf(ebcdicBytes, 3)).containsExactly(abc);
        assertThat(ebcdicBytes[3]).isEqualTo((byte) 0x40);
        assertThat(decode(ebcdic, ebcdicBytes).get(0).fields().get(0).text()).isEqualTo("ABC");
    }

    @Test
    void readerHandlesFinalTerminatorEmbeddedTerminatorsAndRejectsMalformedRecords() throws Exception {
        FixedWidthSpec crlf = new FixedWidthSpec(FixedWidthCharset.UTF_8, FixedWidthMarker.NONE,
                FixedWidthPadding.space(), FixedWidthLineTerminator.crlf(), FixedWidthOverlongPolicy.ERROR,
                List.of(text("A", 4, FixedWidthAlignment.LEFT)));
        // Exact final record without terminator is accepted.
        assertThat(decode(crlf, "abcd".getBytes(StandardCharsets.UTF_8))).hasSize(1);
        // Partial or wrong terminator fails with record and byte offset.
        assertThatThrownBy(() -> decode(crlf, "abcd\r".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(FixedWidthException.class)
                .hasMessageContaining("Record 1")
                .hasMessageContaining("byte offset 4");
        assertThatThrownBy(() -> decode(crlf, "abcd\n\n".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(FixedWidthException.class)
                .hasMessageContaining("wrong line terminator");
        // Short record and trailing bytes fail.
        assertThatThrownBy(() -> decode(crlf, "abc".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(FixedWidthException.class)
                .hasMessageContaining("Record 1")
                .hasMessageContaining("byte offset 3");
        assertThatThrownBy(() -> decode(crlf, "abcd\r\ne".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(FixedWidthException.class)
                .hasMessageContaining("Record 2")
                .hasMessageContaining("byte offset 7");

        // Embedded LF inside field content is never split because records use computed length.
        FixedWidthSpec lf = spec(FixedWidthMarker.NONE, FixedWidthPadding.space(), FixedWidthOverlongPolicy.ERROR,
                List.of(text("A", 3, FixedWidthAlignment.LEFT)));
        byte[] embedded = encode(lf, List.of(FixedWidthValue.text("a\nb")), List.of(FixedWidthValue.text("xyz")));
        List<FixedWidthRecord> records = decode(lf, embedded);
        assertThat(records).hasSize(2);
        assertThat(records.get(0).fields().get(0).text()).isEqualTo("a\nb");

        // Wrong marker placement and invalid encoded bytes are reported.
        FixedWidthSpec outside = spec(FixedWidthMarker.OUTSIDE, FixedWidthPadding.space(),
                FixedWidthOverlongPolicy.ERROR, List.of(text("A", 3, FixedWidthAlignment.LEFT)));
        byte[] badMarker = {'a', 'b', 'c', 'X', '\n'};
        assertThatThrownBy(() -> decode(outside, badMarker))
                .isInstanceOf(FixedWidthException.class)
                .hasMessageContaining("NUL marker after the field width")
                .hasMessageContaining("Record 1");
        FixedWidthSpec inside = spec(FixedWidthMarker.INSIDE, FixedWidthPadding.space(),
                FixedWidthOverlongPolicy.ERROR, List.of(text("A", 4, FixedWidthAlignment.LEFT)));
        byte[] missingMarker = {'a', 'b', ' ', ' ', '\n'};
        assertThatThrownBy(() -> decode(inside, missingMarker))
                .isInstanceOf(FixedWidthException.class)
                .hasMessageContaining("missing NUL marker");

        FixedWidthSpec utf8 = spec(FixedWidthMarker.NONE, FixedWidthPadding.space(),
                FixedWidthOverlongPolicy.ERROR, List.of(text("A", 2, FixedWidthAlignment.LEFT)));
        assertThatThrownBy(() -> decode(utf8, new byte[]{(byte) 0xC3, 0x28, '\n'}))
                .isInstanceOf(FixedWidthException.class)
                .hasMessageContaining("invalid UTF-8 encoded input")
                .hasMessageContaining("Record 1");
    }

    @Test
    void zeroByteMarkerConflictsFailButZeroPaddingAndMarkerOffAllowZeroContent() throws Exception {
        for (FixedWidthMarker marker : List.of(FixedWidthMarker.INSIDE, FixedWidthMarker.OUTSIDE)) {
            FixedWidthSpec spec = spec(marker, FixedWidthPadding.space(), FixedWidthOverlongPolicy.ERROR,
                    List.of(col("BIN", 4, "BLOB", "", FixedWidthAlignment.LEFT, true)));
            assertThatThrownBy(() -> encode(spec, List.of(FixedWidthValue.binary(new byte[]{1, 0, 2}))))
                    .isInstanceOf(FixedWidthException.class)
                    .hasMessageContaining("NUL byte");
        }
        FixedWidthSpec none = spec(FixedWidthMarker.NONE, FixedWidthPadding.zero(),
                FixedWidthOverlongPolicy.ERROR,
                List.of(col("BIN", 4, "BLOB", "", FixedWidthAlignment.LEFT, true)));
        byte[] bytes = encode(none, List.of(FixedWidthValue.binary(new byte[]{1, 0, 2, 0})));
        // Zero padding consumes a trailing zero content byte on import, but internal zeros survive.
        assertThat(decode(none, bytes).get(0).fields().get(0).content()).containsExactly(1, 0, 2);
    }

    @Test
    void emptyNullAndPaddingAmbiguityRulesAreApplied() throws Exception {
        FixedWidthSpec leftSpace = spec(FixedWidthMarker.NONE, FixedWidthPadding.space(),
                FixedWidthOverlongPolicy.ERROR, List.of(text("A", 4, FixedWidthAlignment.LEFT)));
        assertThat(decode(leftSpace, encode(leftSpace,
                List.of(FixedWidthValue.text("a ")))).get(0).fields().get(0).text()).isEqualTo("a");

        FixedWidthSpec insideLeft = spec(FixedWidthMarker.INSIDE, FixedWidthPadding.space(),
                FixedWidthOverlongPolicy.ERROR, List.of(text("A", 4, FixedWidthAlignment.LEFT)));
        assertThat(decode(insideLeft, encode(insideLeft,
                List.of(FixedWidthValue.text("a ")))).get(0).fields().get(0).text()).isEqualTo("a ");

        FixedWidthSpec rightSpace = spec(FixedWidthMarker.NONE, FixedWidthPadding.space(),
                FixedWidthOverlongPolicy.ERROR, List.of(text("A", 4, FixedWidthAlignment.RIGHT)));
        assertThat(decode(rightSpace, encode(rightSpace,
                List.of(FixedWidthValue.text(" a")))).get(0).fields().get(0).text()).isEqualTo("a");
    }

    @Test
    void importsNewTableWithEmptyNullClobAndBlobValues(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        Path file = root.resolve("data.dat");
        FixedWidthSpec spec = new FixedWidthSpec(FixedWidthCharset.UTF_8, FixedWidthMarker.NONE,
                FixedWidthPadding.space(), FixedWidthLineTerminator.lf(), FixedWidthOverlongPolicy.ERROR,
                List.of(col("A", 3, "VARCHAR", "", FixedWidthAlignment.LEFT, true),
                        col("B", 3, "VARCHAR", "", FixedWidthAlignment.LEFT, false),
                        col("C", 5, "CLOB", "", FixedWidthAlignment.LEFT, true),
                        col("D", 4, "BLOB", "", FixedWidthAlignment.LEFT, true)));
        byte[] bytes = encode(spec, List.of(
                FixedWidthValue.text(""), FixedWidthValue.text(""), FixedWidthValue.text("hello"),
                FixedWidthValue.binary(new byte[]{1, 2, 0, 3})));
        Files.write(file, bytes);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = Workspace.createInMemory(locator, store)) {
            store.initialize();
            CsvImportService.ImportResult result = FixedWidthImportService.importFixedWidth(ws,
                    new FixedWidthImportConfig(file, spec, "FW_DATA"), null, () -> false);
            assertThat(result.rowCount()).isEqualTo(1);
            assertThat(ws.isDirty()).isTrue();
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT A, B, C, D FROM fw_data")) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getString(1)).isNull();
                    assertThat(rs.getString(2)).isEqualTo("");
                    assertThat(rs.getString(3)).isEqualTo("hello");
                    assertThat(rs.getBytes(4)).containsExactly(1, 2, 0, 3);
                }
                return null;
            });
        }
    }

    @Test
    void importsIntoExistingTableMappingSkippedFieldsAndRollsBackLateFailures(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        Path file = root.resolve("people.dat");
        FixedWidthSpec spec = new FixedWidthSpec(FixedWidthCharset.UTF_8, FixedWidthMarker.NONE,
                FixedWidthPadding.space(), FixedWidthLineTerminator.lf(), FixedWidthOverlongPolicy.ERROR,
                List.of(col("id", 4, "INTEGER", "", FixedWidthAlignment.RIGHT, true),
                        col("name", 6, "VARCHAR", "", FixedWidthAlignment.LEFT, true),
                        col("note", 4, "VARCHAR", "", FixedWidthAlignment.LEFT, true)));
        Files.write(file, encode(spec,
                List.of(FixedWidthValue.text("1"), FixedWidthValue.text("Alice"), FixedWidthValue.text("x")),
                List.of(FixedWidthValue.text("2"), FixedWidthValue.text("Bob"), FixedWidthValue.text("y"))));
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = Workspace.createInMemory(locator, store)) {
            store.initialize();
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE dest(id INT, name VARCHAR(20), extra VARCHAR(10) DEFAULT 'keep', "
                            + "untouched INT)");
                }
                return null;
            });
            CsvImportService.ImportResult result = FixedWidthImportService.importFixedWidth(ws,
                    new FixedWidthImportConfig(file, spec, "dest", true, List.of("id", "name", "")),
                    null, () -> false);
            assertThat(result.rowCount()).isEqualTo(2);
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT id, name, extra, untouched FROM dest ORDER BY id")) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getInt(1)).isEqualTo(1);
                    assertThat(rs.getString(2)).isEqualTo("Alice");
                    assertThat(rs.getString(3)).isEqualTo("keep");
                    assertThat(rs.getObject(4)).isNull();
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getString(2)).isEqualTo("Bob");
                }
                return null;
            });

            // Late type-conversion failure rolls back the existing table and drops a newly created one.
            Path badFile = root.resolve("bad.dat");
            FixedWidthSpec badSpec = new FixedWidthSpec(FixedWidthCharset.UTF_8, FixedWidthMarker.NONE,
                    FixedWidthPadding.space(), FixedWidthLineTerminator.lf(), FixedWidthOverlongPolicy.ERROR,
                    List.of(col("ID", 4, "INTEGER", "", FixedWidthAlignment.RIGHT, true),
                            col("NAME", 3, "VARCHAR", "", FixedWidthAlignment.LEFT, true)));
            Files.write(badFile, encode(badSpec,
                    List.of(FixedWidthValue.text("1"), FixedWidthValue.text("ok")),
                    List.of(FixedWidthValue.text("oops"), FixedWidthValue.text("no"))));
            assertThatThrownBy(() -> FixedWidthImportService.importFixedWidth(ws,
                    new FixedWidthImportConfig(badFile, badSpec, "new_table"), null, () -> false))
                    .isInstanceOf(CsvImportException.class)
                    .hasMessageContaining("Row 2");
            assertThat(ws.listTables()).extracting(TableRef::name).doesNotContain("NEW_TABLE");

            assertThatThrownBy(() -> FixedWidthImportService.importFixedWidth(ws,
                    new FixedWidthImportConfig(badFile, badSpec, "dest", true, List.of("id", "name")),
                    null, () -> false))
                    .isInstanceOf(CsvImportException.class)
                    .hasMessageContaining("Row 2");
            ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM dest")) {
                    rs.next();
                    assertThat(rs.getInt(1)).isEqualTo(2);
                }
                return null;
            });
        }
    }

    @Test
    void exportBindsByNameOrderingFormatsWarnsAndCleansPartialOutputs(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = Workspace.createInMemory(locator, store)) {
            store.initialize();
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE src(B VARCHAR(20), A INT, D DATE, BIN BLOB)");
                    st.execute("INSERT INTO src VALUES ('hello', 42, DATE '2024-03-04', X'01020304')");
                    st.execute("INSERT INTO src VALUES ('abcdef', 7, DATE '2025-05-06', X'0506')");
                }
                return null;
            });
            ExportSource source = ExportSource.baseTable(ws, ws.loadTable(new TableRef("PUBLIC", "SRC")),
                    FilterSet.empty(), List.of());
            FixedWidthSpec spec = new FixedWidthSpec(FixedWidthCharset.UTF_8, FixedWidthMarker.NONE,
                    FixedWidthPadding.space(), FixedWidthLineTerminator.lf(), FixedWidthOverlongPolicy.ERROR,
                    List.of(col("a", 4, "INTEGER", "", FixedWidthAlignment.RIGHT, true),
                            col("b", 6, "VARCHAR", "", FixedWidthAlignment.LEFT, true),
                            col("d", 10, "DATE", "dd.MM.uuuu", FixedWidthAlignment.LEFT, true),
                            col("bin", 4, "BLOB", "", FixedWidthAlignment.LEFT, true)));
            Path out = root.resolve("out.dat");
            ExportRequest request = ExportRequest.of(out, ExportFormat.FIXED_WIDTH, source).withFixedWidthSpec(spec);
            ExportService.export(ws, request.withFixedWidthSpec(spec), null, () -> false);
            List<FixedWidthRecord> rawRecords = decode(spec, Files.readAllBytes(out));
            assertThat(rawRecords).hasSize(2);
            assertThat(rawRecords.get(0).fields().get(0).text()).isEqualTo("42");
            assertThat(rawRecords.get(0).fields().get(1).text()).isEqualTo("hello");
            assertThat(rawRecords.get(0).fields().get(2).text()).isEqualTo("04.03.2024");
            assertThat(rawRecords.get(0).fields().get(3).content()).containsExactly(1, 2, 3, 4);
            assertThat(rawRecords.get(1).fields().get(0).text()).isEqualTo("7");

            ExportRequest formatted = new ExportRequest(out, ExportFormat.FIXED_WIDTH, source, false,
                    StandardCharsets.UTF_8, ',', '"', "", true, "Export", null, null,
                    ExportLineEnding.LF, spec);
            ExportService.export(ws, formatted, null, () -> false);
            List<FixedWidthRecord> formattedRecords = decode(spec, Files.readAllBytes(out));
            assertThat(formattedRecords.get(0).fields().get(2).text()).isEqualTo("04.03.2024");
            assertThat(formattedRecords.get(0).fields().get(2).text()).isEqualTo("04.03.2024");

            // Truncation warning reports column, row and emitted byte count; silent does not.
            FixedWidthSpec warnSpec = new FixedWidthSpec(FixedWidthCharset.UTF_8, FixedWidthMarker.NONE,
                    FixedWidthPadding.space(), FixedWidthLineTerminator.lf(),
                    FixedWidthOverlongPolicy.TRUNCATE_WARN,
                    List.of(col("b", 3, "VARCHAR", "", FixedWidthAlignment.LEFT, true)));
            ExportService.ExportResult warned = ExportService.export(ws,
                    new ExportRequest(out, ExportFormat.FIXED_WIDTH, source, false, StandardCharsets.UTF_8,
                            ',', '"', "", false, "Export", null, null, ExportLineEnding.LF, warnSpec),
                    null, () -> false);
            assertThat(warned.hasWarnings()).isTrue();
            assertThat(warned.warningSummary()).contains("Column \"b\"", "row 1", "emitted 3 byte(s)");
            assertThat(decode(warnSpec, Files.readAllBytes(out))).extracting(r -> r.fields().get(0).text())
                    .containsExactly("hel", "abc");

            FixedWidthSpec silentSpec = new FixedWidthSpec(FixedWidthCharset.UTF_8, FixedWidthMarker.NONE,
                    FixedWidthPadding.space(), FixedWidthLineTerminator.lf(),
                    FixedWidthOverlongPolicy.TRUNCATE_SILENT,
                    List.of(col("b", 3, "VARCHAR", "", FixedWidthAlignment.LEFT, true)));
            ExportService.ExportResult silent = ExportService.export(ws,
                    new ExportRequest(out, ExportFormat.FIXED_WIDTH, source, false, StandardCharsets.UTF_8,
                            ',', '"', "", false, "Export", null, null, ExportLineEnding.LF, silentSpec),
                    null, () -> false);
            assertThat(silent.hasWarnings()).isFalse();

            // Missing spec column fails before creating output.
            Path existing = root.resolve("existing.dat");
            Files.writeString(existing, "old-content");
            Path absent = root.resolve("absent.dat");
            FixedWidthSpec missingSpec = new FixedWidthSpec(FixedWidthCharset.UTF_8, FixedWidthMarker.NONE,
                    FixedWidthPadding.space(), FixedWidthLineTerminator.lf(), FixedWidthOverlongPolicy.ERROR,
                    List.of(col("NOPE", 3, "VARCHAR", "", FixedWidthAlignment.LEFT, true)));
            assertThatThrownBy(() -> ExportService.export(ws,
                    new ExportRequest(existing, ExportFormat.FIXED_WIDTH, source, false, StandardCharsets.UTF_8,
                            ',', '"', "", false, "Export", null, null, ExportLineEnding.LF, missingSpec),
                    null, () -> false))
                    .isInstanceOf(ExportException.class)
                    .hasMessageContaining("NOPE");
            assertThat(Files.readString(existing)).isEqualTo("old-content");
            assertThat(absent).doesNotExist();

            // Late overlong error discards the partial temp output and preserves an existing target.
            FixedWidthSpec errorSpec = new FixedWidthSpec(FixedWidthCharset.UTF_8, FixedWidthMarker.NONE,
                    FixedWidthPadding.space(), FixedWidthLineTerminator.lf(), FixedWidthOverlongPolicy.ERROR,
                    List.of(col("b", 3, "VARCHAR", "", FixedWidthAlignment.LEFT, true)));
            assertThatThrownBy(() -> ExportService.export(ws,
                    new ExportRequest(existing, ExportFormat.FIXED_WIDTH, source, false, StandardCharsets.UTF_8,
                            ',', '"', "", false, "Export", null, null, ExportLineEnding.LF, errorSpec),
                    null, () -> false))
                    .isInstanceOf(ExportException.class)
                    .hasMessageContaining("b")
                    .hasMessageContaining("Row 1");
            assertThat(Files.readString(existing)).isEqualTo("old-content");
            assertThatThrownBy(() -> ExportService.export(ws,
                    new ExportRequest(absent, ExportFormat.FIXED_WIDTH, source, false, StandardCharsets.UTF_8,
                            ',', '"', "", false, "Export", null, null, ExportLineEnding.LF, errorSpec),
                    null, () -> false))
                    .isInstanceOf(ExportException.class);
            assertThat(absent).doesNotExist();
            try (var stream = Files.list(root)) {
                assertThat(stream.map(p -> p.getFileName().toString())
                        .filter(name -> name.contains(".tmp-"))).isEmpty();
            }
        }
    }

    @Test
    void formattedExportUsesSpecTypePatternsAndFailsTypeConversion(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = Workspace.createInMemory(locator, store)) {
            store.initialize();
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE fmt(t VARCHAR(20), ts VARCHAR(30), n VARCHAR(20), bad VARCHAR(20))");
                    st.execute("INSERT INTO fmt VALUES ('14:30:00', '04.03.2024 14:30:00', '42', 'nope')");
                }
                return null;
            });
            ExportSource source = ExportSource.baseTable(ws, ws.loadTable(new TableRef("PUBLIC", "FMT")),
                    FilterSet.empty(), List.of());
            FixedWidthSpec formattedSpec = new FixedWidthSpec(FixedWidthCharset.UTF_8, FixedWidthMarker.NONE,
                    FixedWidthPadding.space(), FixedWidthLineTerminator.lf(), FixedWidthOverlongPolicy.ERROR,
                    List.of(col("t", 8, "TIME", "HH:mm:ss", FixedWidthAlignment.LEFT, true),
                            col("ts", 19, "TIMESTAMP", "dd.MM.uuuu HH:mm:ss", FixedWidthAlignment.LEFT, true),
                            col("n", 4, "INTEGER", "", FixedWidthAlignment.RIGHT, true)));
            Path out = root.resolve("formatted.dat");
            ExportService.export(ws, new ExportRequest(out, ExportFormat.FIXED_WIDTH, source, false,
                    StandardCharsets.UTF_8, ',', '"', "", true, "Export", null, null,
                    ExportLineEnding.LF, formattedSpec), null, () -> false);
            List<FixedWidthRecord> records = decode(formattedSpec, Files.readAllBytes(out));
            assertThat(records.get(0).fields().get(0).text()).isEqualTo("14:30:00");
            assertThat(records.get(0).fields().get(1).text()).isEqualTo("04.03.2024 14:30:00");
            assertThat(records.get(0).fields().get(2).text()).isEqualTo("42");

            FixedWidthSpec badSpec = new FixedWidthSpec(FixedWidthCharset.UTF_8, FixedWidthMarker.NONE,
                    FixedWidthPadding.space(), FixedWidthLineTerminator.lf(), FixedWidthOverlongPolicy.ERROR,
                    List.of(col("bad", 4, "INTEGER", "", FixedWidthAlignment.RIGHT, true)));
            assertThatThrownBy(() -> ExportService.export(ws,
                    new ExportRequest(out, ExportFormat.FIXED_WIDTH, source, false, StandardCharsets.UTF_8,
                            ',', '"', "", true, "Export", null, null, ExportLineEnding.LF, badSpec),
                    null, () -> false))
                    .isInstanceOf(ExportException.class)
                    .hasMessageContaining("bad")
                    .hasMessageContaining("valid number");
        }
    }

    @Test
    void savedIctEdrSpecRoundTripsSampleFile(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        Path specSource = Path.of("src/test/resources/fixedwidth/ICT.EDR.json");
        Path specDir = locator.configDir().resolve(FixedWidthSpecStore.GLOBAL_DIRECTORY);
        Files.createDirectories(specDir);
        Files.copy(specSource, specDir.resolve("ICT.EDR.json"));
        Path input = Path.of("src/test/resources/fixedwidth/"
                + "INT_I_TMPS2_H3A_IN_TMA_TMPS_261230063400_007422.EDR");
        byte[] expected = Files.readAllBytes(input);
        try (SettingsStore store = new SettingsStore(locator);
             Workspace ws = Workspace.createInMemory(locator, store)) {
            store.initialize();
            FixedWidthSpec spec = FixedWidthSpecStore.findGlobal(store, "ICT.EDR")
                    .orElseThrow().spec();
            FixedWidthImportService.importFixedWidth(ws,
                    new FixedWidthImportConfig(input, spec, "EDR_DATA"), null, () -> false);
            ExportSource source = ExportSource.baseTable(ws,
                    ws.loadTable(new TableRef("PUBLIC", "EDR_DATA")), FilterSet.empty(), List.of());
            Path out = root.resolve("roundtrip.EDR");
            ExportRequest request = ExportRequest.of(out, ExportFormat.FIXED_WIDTH, source)
                    .withFixedWidthSpec(spec);
            ExportService.export(ws, request, null, () -> false);
            assertThat(Files.readAllBytes(out)).isEqualTo(expected);
        }
    }

    @Test
    void cancellationRollsBackImportAndDiscardsExport(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        Path file = root.resolve("cancel.dat");
        FixedWidthSpec spec = new FixedWidthSpec(FixedWidthCharset.UTF_8, FixedWidthMarker.NONE,
                FixedWidthPadding.space(), FixedWidthLineTerminator.lf(), FixedWidthOverlongPolicy.ERROR,
                List.of(col("ID", 3, "INTEGER", "", FixedWidthAlignment.RIGHT, true)));
        Files.write(file, encode(spec, List.of(FixedWidthValue.text("1")), List.of(FixedWidthValue.text("2")),
                List.of(FixedWidthValue.text("3"))));
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = Workspace.createInMemory(locator, store)) {
            store.initialize();
            assertThatThrownBy(() -> FixedWidthImportService.importFixedWidth(ws,
                    new FixedWidthImportConfig(file, spec, "CANCELLED"), null, () -> true))
                    .isInstanceOf(CsvImportCancelledException.class);
            assertThat(ws.listTables()).extracting(TableRef::name).doesNotContain("CANCELLED");

            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE cancel_src(ID INT)");
                    st.execute("INSERT INTO cancel_src VALUES (1)");
                }
                return null;
            });
            Path exportFile = root.resolve("cancelled.dat");
            ExportSource source = ExportSource.baseTable(ws,
                    ws.loadTable(new TableRef("PUBLIC", "CANCEL_SRC")), FilterSet.empty(), List.of());
            assertThatThrownBy(() -> ExportService.export(ws,
                    new ExportRequest(exportFile, ExportFormat.FIXED_WIDTH, source, false,
                            StandardCharsets.UTF_8, ',', '"', "", false, "Export", null, null,
                            ExportLineEnding.LF, spec), null, () -> true))
                    .isInstanceOf(ExportCancelledException.class);
            assertThat(exportFile).doesNotExist();
        }
    }

    @Test
    void appContextFixedWidthAsyncImportAndExportDeliverResultWarningsOnEdt(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        net.weichware.jtable.app.AppContext context = net.weichware.jtable.app.AppContext.start(locator);
        try {
            Path file = root.resolve("async.dat");
            FixedWidthSpec importSpec = new FixedWidthSpec(FixedWidthCharset.UTF_8, FixedWidthMarker.NONE,
                    FixedWidthPadding.space(), FixedWidthLineTerminator.lf(), FixedWidthOverlongPolicy.ERROR,
                    List.of(col("ID", 3, "INTEGER", "", FixedWidthAlignment.RIGHT, true),
                            col("NAME", 5, "VARCHAR", "", FixedWidthAlignment.LEFT, true)));
            Files.write(file, encode(importSpec, List.of(FixedWidthValue.text("1"), FixedWidthValue.text("Alice")),
                    List.of(FixedWidthValue.text("2"), FixedWidthValue.text("Bob"))));
            CountDownLatch importDone = new CountDownLatch(1);
            AtomicReference<String> importError = new AtomicReference<>();
            context.importFixedWidthAsync(new FixedWidthImportConfig(file, importSpec, "ASYNC_FW"), () -> false,
                    null, importDone::countDown, error -> {
                        importError.set(error);
                        importDone.countDown();
                    });
            assertThat(importDone.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(importError.get()).isNull();
            assertThat(context.workspace().listTables()).extracting(TableRef::name).contains("ASYNC_FW");

            FixedWidthSpec exportSpec = new FixedWidthSpec(FixedWidthCharset.UTF_8, FixedWidthMarker.NONE,
                    FixedWidthPadding.space(), FixedWidthLineTerminator.lf(),
                    FixedWidthOverlongPolicy.TRUNCATE_WARN,
                    List.of(col("NAME", 3, "VARCHAR", "", FixedWidthAlignment.LEFT, true)));
            ExportSource source = ExportSource.baseTable(context.workspace(),
                    context.workspace().loadTable(new TableRef("PUBLIC", "ASYNC_FW")), FilterSet.empty(),
                    List.of());
            Path out = root.resolve("async-out.dat");
            CountDownLatch exportDone = new CountDownLatch(1);
            AtomicReference<ExportService.ExportResult> exportResult = new AtomicReference<>();
            AtomicReference<String> exportError = new AtomicReference<>();
            context.exportAsync(new ExportRequest(out, ExportFormat.FIXED_WIDTH, source, false,
                            StandardCharsets.UTF_8, ',', '"', "", false, "Export", null, null,
                            ExportLineEnding.LF, exportSpec), () -> false, null, result -> {
                                exportResult.set(result);
                                exportDone.countDown();
                            }, error -> {
                                exportError.set(error);
                                exportDone.countDown();
                            });
            assertThat(exportDone.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(exportError.get()).isNull();
            assertThat(exportResult.get().hasWarnings()).isTrue();
            assertThat(exportResult.get().warningSummary()).contains("Column \"NAME\"", "row 1");
            assertThat(Files.exists(out)).isTrue();
        } finally {
            context.workspace().close();
            context.settingsStore().close();
        }
    }

    @Test
    void projectAndGlobalStoresAllowDuplicateNamesPatternPrecedenceAndExplicitOverride(@TempDir Path root)
            throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        try (SettingsStore store = new SettingsStore(locator); Workspace ws = Workspace.createInMemory(locator, store)) {
            store.initialize();
            FixedWidthSpec projectSpec = spec(FixedWidthMarker.NONE, FixedWidthPadding.space(),
                    FixedWidthOverlongPolicy.ERROR,
                    List.of(text("P", 4, FixedWidthAlignment.LEFT)));
            FixedWidthSpec globalSpec = spec(FixedWidthMarker.NONE, FixedWidthPadding.space(),
                    FixedWidthOverlongPolicy.ERROR,
                    List.of(text("G", 4, FixedWidthAlignment.LEFT)));
            FixedWidthSpecStore.saveProject(ws, "Shared", List.of("*.dat"), projectSpec);
            FixedWidthSpecStore.saveGlobal(store, "Shared", List.of("data.dat"), globalSpec);
            assertThat(locator.configDir().resolve("formats/fixedwidth/Shared.json")).exists();
            assertThat(FixedWidthSpecStore.listAll(ws, store)).extracting(FixedWidthSpecStore.SavedSpec::label)
                    .containsExactly("Shared (project)", "Shared (global)");
            assertThat(ws.isDirty()).isTrue();

            Path data = root.resolve("data.dat");
            // Project beats global even when the global pattern is more specific.
            assertThat(FixedWidthSpecStore.matchingForFile(ws, store, data))
                    .extracting(spec -> spec.scope()).containsExactly(
                            FixedWidthSpecStore.Scope.PROJECT, FixedWidthSpecStore.Scope.GLOBAL);
            assertThat(FixedWidthSpecStore.findMatchingForFile(ws, store, data))
                    .get().extracting(spec -> spec.spec().columns().get(0).name()).isEqualTo("P");

            // Pattern specificity ranks within a scope; patterns only select for import.
            FixedWidthSpecStore.saveGlobal(store, "Generic", List.of("*.dat"), globalSpec);
            FixedWidthSpecStore.saveGlobal(store, "Exact", List.of("data.dat"), globalSpec);
            assertThat(FixedWidthSpecStore.matchingForFile(ws, store, data))
                    .extracting(FixedWidthSpecStore.SavedSpec::label).containsExactly(
                            "Shared (project)", "Exact (global)", "Shared (global)", "Generic (global)");
            assertThat(FixedWidthSpecStore.findMatchingForFile(ws, store, root.resolve("other.dat")))
                    .get().extracting(FixedWidthSpecStore.SavedSpec::scope)
                    .isEqualTo(FixedWidthSpecStore.Scope.PROJECT);

            // Implicit resolution prefers a matching spec; an explicit choice always wins.
            Path csv = root.resolve("report.csv");
            FixedWidthSpecStore.saveProject(ws, "CsvSpec", List.of("report.csv"), projectSpec);
            assertThat(ImportFormat.resolveImplicit(csv, ws, store)).isEqualTo(ImportFormat.FIXED_WIDTH);
            assertThat(ImportFormat.resolve(csv, ImportFormat.JSON, ws, store)).isEqualTo(ImportFormat.JSON);
            assertThat(ImportFormat.fromFileName("report.csv")).isEqualTo(ImportFormat.CSV);

            // Validation on save and malformed on-disk entries.
            assertThatThrownBy(() -> FixedWidthSpecStore.saveProject(ws, "bad/name", projectSpec))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> FixedWidthSpecStore.saveGlobal(store, "BadSpec",
                    new FixedWidthSpec(FixedWidthCharset.UTF_8, FixedWidthMarker.NONE,
                            FixedWidthPadding.space(), null, FixedWidthOverlongPolicy.ERROR,
                            List.of(text("A", 2, FixedWidthAlignment.LEFT)))))
                    .isInstanceOf(IllegalArgumentException.class);
            Path dir = locator.configDir().resolve("formats/fixedwidth");
            Files.writeString(dir.resolve("broken.json"), "{not json");
            assertThat(FixedWidthSpecStore.listGlobal(store))
                    .extracting(FixedWidthSpecStore.SavedSpec::name)
                    .contains("Shared", "Generic", "Exact");
            assertThat(store.drainReadWarning()).isPresent();

            FixedWidthSpecStore.deleteProject(ws, "shared");
            FixedWidthSpecStore.deleteGlobal(store, "shared");
            assertThat(FixedWidthSpecStore.listAll(ws, store)).extracting(FixedWidthSpecStore.SavedSpec::name)
                    .contains("CsvSpec", "Generic", "Exact").doesNotContain("Shared");
        }
    }
}
