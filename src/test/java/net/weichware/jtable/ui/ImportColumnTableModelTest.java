package net.weichware.jtable.ui;

import net.weichware.jtable.io.CsvColumnConfig;
import net.weichware.jtable.io.CsvTypeSpec;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class ImportColumnTableModelTest {

    @Test
    void exposesConstraintsAndSharedValidationBehavior() {
        ImportColumnTableModel model = new ImportColumnTableModel();
        AtomicReference<String> hint = new AtomicReference<>("");
        int[] valuesChanges = {0};
        int[] structureChanges = {0};
        model.setHintHandler(hint::set);
        model.setPreviewCallbacks(() -> structureChanges[0]++, () -> valuesChanges[0]++);
        model.setColumns(List.of(
                new CsvColumnConfig("id", CsvTypeSpec.parse("INTEGER"), ""),
                new CsvColumnConfig("name", CsvTypeSpec.parse("VARCHAR(20)"), "")));
        assertThat(model.getColumnCount()).isEqualTo(6);
        assertThat(model.getColumnName(5)).contains("Format pattern");
        assertThat(model.validationErrors()).isEmpty();

        // Type validation rejects malformed types and records the invalid value.
        model.setValueAt("NOT_A_TYPE(", 0, 1);
        assertThat(model.validationErrors()).singleElement().asString().contains("invalid type");
        assertThat(hint.get()).contains("Invalid type");
        model.setValueAt("BIGINT", 0, 1);
        assertThat(model.validationErrors()).isEmpty();
        assertThat(valuesChanges[0]).isEqualTo(1);

        // Primary key forces NOT NULL; identity requires integer types.
        model.setValueAt(Boolean.TRUE, 0, 3);
        assertThat(model.columns().get(0).nullable()).isFalse();
        assertThat(model.columns().get(0).primaryKey()).isTrue();
        model.setValueAt(Boolean.TRUE, 1, 4);
        assertThat(hint.get()).contains("Identity requires SMALLINT, INTEGER or BIGINT");
        assertThat(model.columns().get(1).identity()).isFalse();
        model.setValueAt(Boolean.TRUE, 0, 4);
        assertThat(model.columns().get(0).identity()).isTrue();

        // Name edits notify the preview structure callback.
        model.setValueAt("key", 0, 0);
        assertThat(structureChanges[0]).isEqualTo(1);
        assertThat(model.columns().get(0).name()).isEqualTo("key");

        // Append mode adds the target mapping column and supports mapping selection.
        model.setAppendMode(true);
        model.setTargetColumns(List.of("ID", "NAME"));
        model.setTargetMappings(List.of("ID", "(skip)"));
        assertThat(model.getColumnCount()).isEqualTo(7);
        assertThat(model.targetColumns()).containsExactly("ID", "");
        model.setTargetMappings(List.of("ID", "NAME"));
        assertThat(model.targetColumns()).containsExactly("ID", "NAME");
        assertThat(model.isCellEditable(0, 6)).isTrue();
        assertThat(model.isCellEditable(0, 2)).isFalse();
    }
}
