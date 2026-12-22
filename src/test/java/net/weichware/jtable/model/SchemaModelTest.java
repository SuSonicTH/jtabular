package net.weichware.jtable.model;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.DisplayDefaults;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.storage.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SchemaModelTest {

    @Test
    void tableDdlValidatesAndCreatesAllM1TypesWithIdentityAndCompositePk(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (Workspace ws = Workspace.createInMemory(locator, store)) {
            List<TableDdl.NewColumn> columns = List.of(
                    new TableDdl.NewColumn("id", TableDdl.NewColumnType.INTEGER, 0, 0, 0, false, true, true),
                    new TableDdl.NewColumn("code", TableDdl.NewColumnType.VARCHAR, 20, 0, 0, false, true, false),
                    new TableDdl.NewColumn("ch", TableDdl.NewColumnType.CHAR, 5, 0, 0, true, false, false),
                    new TableDdl.NewColumn("big", TableDdl.NewColumnType.BIGINT, 0, 0, 0, true, false, false),
                    new TableDdl.NewColumn("small", TableDdl.NewColumnType.SMALLINT, 0, 0, 0, true, false, false),
                    new TableDdl.NewColumn("flag", TableDdl.NewColumnType.BOOLEAN, 0, 0, 0, true, false, false),
                    new TableDdl.NewColumn("amount", TableDdl.NewColumnType.DECIMAL, 0, 12, 3, true, false, false),
                    new TableDdl.NewColumn("dbl", TableDdl.NewColumnType.DOUBLE_PRECISION, 0, 0, 0, true, false, false),
                    new TableDdl.NewColumn("d", TableDdl.NewColumnType.DATE, 0, 0, 0, true, false, false),
                    new TableDdl.NewColumn("tm", TableDdl.NewColumnType.TIME, 0, 0, 0, true, false, false),
                    new TableDdl.NewColumn("ts", TableDdl.NewColumnType.TIMESTAMP, 0, 0, 0, true, false, false),
                    new TableDdl.NewColumn("cl", TableDdl.NewColumnType.CLOB, 0, 0, 0, true, false, false),
                    new TableDdl.NewColumn("bl", TableDdl.NewColumnType.BLOB, 0, 0, 0, true, false, false));
            TableDdl.NewTableSpec spec = new TableDdl.NewTableSpec("all_types", columns);
            assertThat(TableDdl.validate(spec)).isEmpty();
            ws.withConnection(c -> {
                TableDdl.createTable(c, spec);
                return null;
            });
            TableMeta meta = ws.loadTable(new TableRef("PUBLIC", "all_types"));
            assertThat(meta.columns()).hasSize(13);
            assertThat(meta.primaryKeyColumns()).extracting(ColumnMeta::name).containsExactly("id", "code");
            ColumnMeta id = meta.column("id");
            assertThat(id.identity()).isTrue();
            assertThat(id.nullable()).isFalse();
            assertThat(id.category()).isEqualTo(DataCategory.INTEGER);
            assertThat(meta.column("amount").category()).isEqualTo(DataCategory.DECIMAL);
            assertThat(meta.column("amount").size()).isEqualTo(12);
            assertThat(meta.column("amount").decimalDigits()).isEqualTo(3);
            assertThat(meta.column("cl").category()).isEqualTo(DataCategory.LOB);
            assertThat(meta.column("cl").isClob()).isTrue();
            assertThat(meta.column("bl").isBlob()).isTrue();
            assertThat(meta.column("bl").isEditable()).isFalse();
            assertThat(meta.column("cl").isEditable()).isFalse();
            assertThat(meta.column("id").isEditable()).isFalse(); // identity
            assertThat(meta.column("code").isEditable()).isTrue();
            // identity auto-generated on insert
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("INSERT INTO " + net.weichware.jtable.storage.SqlIdentifiers.qualified("PUBLIC", "all_types") + "(\"code\") VALUES ('x')");
                }
                return null;
            });
            int generatedId = ws.withConnection(c -> {
                try (Statement st = c.createStatement();
                     var rs = st.executeQuery("SELECT \"id\" FROM " + net.weichware.jtable.storage.SqlIdentifiers.qualified("PUBLIC", "all_types"))) {
                    rs.next();
                    return rs.getInt(1);
                }
            });
            assertThat(generatedId).isEqualTo(1);
        } finally {
            store.close();
        }
    }

    @Test
    void tableDdlRejectsInvalidSpecsReservedExistingAndUnicodeQuotedNamesWork(@TempDir Path root) throws Exception {
        TableDdl.NewTableSpec bad = new TableDdl.NewTableSpec(" ", List.of(
                new TableDdl.NewColumn("a", TableDdl.NewColumnType.VARCHAR, 0, 0, 0, true, true, false),
                new TableDdl.NewColumn("a", TableDdl.NewColumnType.DECIMAL, 0, 3, 4, true, false, true)));
        assertThat(TableDdl.validate(bad)).anyMatch(e -> e.contains("Table name"))
                .anyMatch(e -> e.contains("duplicate"))
                .anyMatch(e -> e.contains("scale"))
                .anyMatch(e -> e.contains("identity requires"))
                .anyMatch(e -> e.contains("primary key columns must be NOT NULL"));
        assertThat(TableDdl.validate(new TableDdl.NewTableSpec("t", List.of(
                TableDdl.NewColumn.simple("A", TableDdl.NewColumnType.INTEGER, true),
                TableDdl.NewColumn.simple("a", TableDdl.NewColumnType.INTEGER, true)))))
                .anyMatch(e -> e.contains("duplicate column name"));
        assertThat(TableDdl.validate(new TableDdl.NewTableSpec("_jtabular_x",
                List.of(TableDdl.NewColumn.simple("c", TableDdl.NewColumnType.INTEGER, true)))))
                .anyMatch(e -> e.contains("reserved"));
        assertThat(TableDdl.validate(new TableDdl.NewTableSpec("t", List.of(
                new TableDdl.NewColumn("id1", TableDdl.NewColumnType.INTEGER, 0, 0, 0, false, true, true),
                new TableDdl.NewColumn("id2", TableDdl.NewColumnType.BIGINT, 0, 0, 0, false, true, true)))))
                .anyMatch(e -> e.contains("At most one identity"));
        assertThat(TableDdl.validate(new TableDdl.NewTableSpec("t", List.of(
                new TableDdl.NewColumn("c", TableDdl.NewColumnType.VARCHAR, 0, 0, 0, true, false, false)))))
                .anyMatch(e -> e.contains("length must be positive"));
        assertThat(TableDdl.validate(new TableDdl.NewTableSpec("t", List.of(
                new TableDdl.NewColumn("doc", TableDdl.NewColumnType.BLOB, 0, 0, 0, false, false, false)))))
                .anyMatch(e -> e.contains("NOT NULL BLOB"));
        assertThat(TableDdl.validate(new TableDdl.NewTableSpec("t", List.of(
                new TableDdl.NewColumn("doc", TableDdl.NewColumnType.CLOB, 0, 0, 0, false, false, false)))))
                .isEmpty();

        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (Workspace ws = Workspace.createInMemory(locator, store)) {
            String tableName = "Mixed Case \"Quote\" ü表";
            List<TableDdl.NewColumn> cols = List.of(
                    new TableDdl.NewColumn("id col", TableDdl.NewColumnType.BIGINT, 0, 0, 0, false, true, false),
                    new TableDdl.NewColumn("äöü", TableDdl.NewColumnType.VARCHAR, 42, 0, 0, true, false, false),
                    new TableDdl.NewColumn("a\"b", TableDdl.NewColumnType.DECIMAL, 0, 8, 2, true, false, false));
            TableDdl.NewTableSpec spec = new TableDdl.NewTableSpec(tableName, cols);
            ws.withConnection(c -> {
                TableDdl.createTable(c, spec);
                assertThatThrownBy(() -> TableDdl.createTable(c, spec))
                        .isInstanceOf(java.sql.SQLException.class)
                        .hasMessageContaining("already exists");
                try (Statement st = c.createStatement()) {
                    st.execute("INSERT INTO " + net.weichware.jtable.storage.SqlIdentifiers.qualified("PUBLIC", tableName)
                            + " VALUES (7, 'üñïçødé', 12.34)");
                    st.execute("CREATE SCHEMA \"SCHEMA2\"");
                    st.execute("CREATE TABLE \"SCHEMA2\".\"other table\"(x INT)");
                    st.execute("CREATE TABLE \"SCHEMA2\".\"_jtabular_hidden\"(x INT)");
                }
                return null;
            });
            TableMeta meta = ws.loadTable(new TableRef("PUBLIC", tableName));
            assertThat(meta.columns()).extracting(ColumnMeta::name)
                    .containsExactly("id col", "äöü", "a\"b");
            assertThat(meta.column("id col").primaryKey()).isTrue();
            assertThat(meta.column("äöü").size()).isEqualTo(42);
            assertThat(ws.listTables()).contains(new TableRef("SCHEMA2", "other table"))
                    .doesNotContain(new TableRef("SCHEMA2", "_jtabular_hidden"));
            assertThat(ws.listTables()).noneMatch(r -> r.schema().equalsIgnoreCase("INFORMATION_SCHEMA"));
            // Internal metadata tables are hidden.
            assertThat(ws.listTables()).noneMatch(r -> SchemaIntrospector.isInternalName(r.name()));
            // Generated/computed columns are read-only.
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE computed(sm INT, doubled INT GENERATED ALWAYS AS (sm * 2))");
                }
                return null;
            });
            TableMeta computed = ws.loadTable(new TableRef("PUBLIC", "COMPUTED"));
            assertThat(computed.column("DOUBLED").generated()).isTrue();
            assertThat(computed.column("DOUBLED").isEditable()).isFalse();
        } finally {
            store.close();
        }
    }

    @Test
    void metadataWildcardCharactersInTableNamesDoNotPullSiblingColumns(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (Workspace ws = Workspace.createInMemory(locator, store)) {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE \"a_b\"(x INT PRIMARY KEY)");
                    st.execute("CREATE TABLE \"aXb\"(y VARCHAR(10))");
                    st.execute("CREATE TABLE \"a%b\"(z INT)");
                }
                return null;
            });
            TableMeta underscore = ws.loadTable(new TableRef("PUBLIC", "a_b"));
            assertThat(underscore.columns()).extracting(ColumnMeta::name).containsExactly("X");
            TableMeta x = ws.loadTable(new TableRef("PUBLIC", "aXb"));
            assertThat(x.columns()).extracting(ColumnMeta::name).containsExactly("Y");
            TableMeta percent = ws.loadTable(new TableRef("PUBLIC", "a%b"));
            assertThat(percent.columns()).extracting(ColumnMeta::name).containsExactly("Z");
        } finally {
            store.close();
        }
    }

    @Test
    void typeConverterParsesTypedValuesFormatsDisplayAndRejectsInvalidInput() {
        DisplayFormats formats = new DisplayFormats(Map.of(), Locale.US);
        ColumnMeta text = col("t", DataCategory.TEXT);
        ColumnMeta integer = col("i", DataCategory.INTEGER);
        ColumnMeta decimal = col("d", DataCategory.DECIMAL);
        ColumnMeta bool = col("b", DataCategory.BOOLEAN);
        ColumnMeta date = col("dt", DataCategory.DATE);
        ColumnMeta time = col("tm", DataCategory.TIME);
        ColumnMeta ts = col("ts", DataCategory.TIMESTAMP);
        ColumnMeta tz = col("tz", DataCategory.TIMESTAMP_TZ);

        assertThat(TypeConverter.parseForColumn("", text, formats)).isEqualTo("");
        assertThat(TypeConverter.parseForColumn(" hi ", text, formats)).isEqualTo(" hi ");
        assertThat(TypeConverter.parseForColumn("", integer, formats)).isNull();
        assertThat(TypeConverter.parseForColumn("42", integer, formats)).isEqualTo(42L);
        assertThat(TypeConverter.parseForColumn("1,234", decimal, formats)).isEqualTo(new BigDecimal("1234"));
        assertThat(TypeConverter.parseForColumn("12.50", decimal, formats)).isEqualTo(new BigDecimal("12.50"));
        assertThat(TypeConverter.parseForColumn("yes", bool, formats)).isEqualTo(Boolean.TRUE);
        assertThat(TypeConverter.parseForColumn("0", bool, formats)).isEqualTo(Boolean.FALSE);
        assertThat(TypeConverter.parseForColumn("2024-02-29", date, formats)).isEqualTo(LocalDate.of(2024, 2, 29));
        assertThat(TypeConverter.parseForColumn("13:45:30", time, formats)).isEqualTo(LocalTime.of(13, 45, 30));
        assertThat(TypeConverter.parseForColumn("2024-01-02 03:04:05", ts, formats))
                .isEqualTo(LocalDateTime.of(2024, 1, 2, 3, 4, 5));
        assertThat(TypeConverter.parseForColumn("2024-01-02T03:04:05+02:00", tz, formats))
                .isEqualTo(OffsetDateTime.of(2024, 1, 2, 3, 4, 5, 0, ZoneOffset.ofHours(2)));

        // Configured display patterns are accepted for parsing and formatting.
        DisplayFormats custom = new DisplayFormats(Map.of(
                DisplayDefaults.KEY_DATE_FORMAT, "dd.MM.yyyy",
                DisplayDefaults.KEY_TIME_FORMAT, "HH.mm",
                DisplayDefaults.KEY_TIMESTAMP_FORMAT, "dd.MM.yyyy HH.mm",
                DisplayDefaults.KEY_TIMESTAMP_TZ_FORMAT, "dd.MM.yyyy HH.mm XXX",
                DisplayDefaults.KEY_DECIMAL_FORMAT, "#,##0.00",
                DisplayDefaults.KEY_BOOLEAN_TRUE, "ja",
                DisplayDefaults.KEY_BOOLEAN_FALSE, "nein",
                DisplayDefaults.KEY_NULL_DISPLAY, "(null)"), Locale.GERMANY);
        assertThat(TypeConverter.parseForColumn("02.01.2024", date, custom)).isEqualTo(LocalDate.of(2024, 1, 2));
        assertThat(TypeConverter.parseForColumn("03.04", time, custom)).isEqualTo(LocalTime.of(3, 4));
        assertThat(TypeConverter.parseForColumn("02.01.2024 03.04", ts, custom))
                .isEqualTo(LocalDateTime.of(2024, 1, 2, 3, 4));
        assertThat(TypeConverter.formatForDisplay(Boolean.TRUE, bool, custom)).isEqualTo("ja");
        assertThat(TypeConverter.formatForDisplay(Boolean.FALSE, bool, custom)).isEqualTo("nein");
        assertThat(TypeConverter.formatForDisplay(null, text, custom)).isEqualTo("(null)");
        assertThat(TypeConverter.formatForDisplay(new BigDecimal("1234.5"), decimal, custom)).isEqualTo("1.234,50");
        assertThat(TypeConverter.formatForDisplay(LocalDate.of(2024, 1, 2), date, custom)).isEqualTo("02.01.2024");

        assertThatThrownBy(() -> TypeConverter.parseForColumn("2024-02-30", date, formats))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TypeConverter.parseForColumn("12.5", integer, formats))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TypeConverter.parseForColumn("maybe", bool, formats))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TypeConverter.parseForColumn("abc", decimal, formats))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TypeConverter.parseForColumn("x", col("x", DataCategory.LOB), formats))
                .isInstanceOf(IllegalArgumentException.class);

        // LOB/binary summaries and JDBC temporal normalization.
        ColumnMeta clob = col("c", DataCategory.LOB);
        ColumnMeta blob = col("b", DataCategory.BINARY);
        assertThat(TypeConverter.formatForDisplay(42L, new ColumnMeta("c", 2005, "CHARACTER LARGE OBJECT",
                0, 0, true, 1, null, false, 0, false, false, DataCategory.LOB), formats))
                .isEqualTo("[CLOB 42 chars]");
        assertThat(TypeConverter.formatForDisplay(7L, blob, formats)).isEqualTo("[BINARY 7 bytes]");
        assertThat(TypeConverter.normalize(java.sql.Date.valueOf("2024-01-02"))).isEqualTo(LocalDate.of(2024, 1, 2));
        assertThat(TypeConverter.normalize(java.sql.Time.valueOf("10:11:12"))).isEqualTo(LocalTime.of(10, 11, 12));
        assertThat(TypeConverter.canonicalKey(new BigDecimal("1.00")))
                .isEqualTo(TypeConverter.canonicalKey(new BigDecimal("1")));
        assertThat(TypeConverter.formatForDisplay(null, integer, formats)).isEmpty();
        // Read-only categories are rejected for inline editing.
        for (DataCategory category : List.of(DataCategory.BINARY, DataCategory.LOB, DataCategory.JSON,
                DataCategory.OTHER)) {
            assertThat(category.isEditable()).isFalse();
        }
    }

    private static ColumnMeta col(String name, DataCategory category) {
        String typeName = switch (category) {
            case TEXT -> "CHARACTER VARYING";
            case INTEGER -> "INTEGER";
            case DECIMAL -> "DECIMAL";
            case BOOLEAN -> "BOOLEAN";
            case DATE -> "DATE";
            case TIME -> "TIME";
            case TIMESTAMP -> "TIMESTAMP";
            case TIMESTAMP_TZ -> "TIMESTAMP WITH TIME ZONE";
            case FLOAT -> "DOUBLE PRECISION";
            case BINARY -> "BINARY VARYING";
            case LOB -> "BINARY LARGE OBJECT";
            default -> "OTHER";
        };
        return new ColumnMeta(name, java.sql.Types.OTHER, typeName, 0, 0, true, 1, null,
                false, 0, false, false, category);
    }
}
