package net.weichware.jtable.ui;

import net.weichware.jtable.model.TableDdl;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class NewTableDialogModelTest {

    @Test
    void invalidNumericCellsAreReportedAndPreservedUntilFixed() {
        NewTableDialog.ColumnTableModel model = new NewTableDialog.ColumnTableModel();
        // Default VARCHAR: Length is applicable, Precision/Scale are not.
        model.setValueAt("", 0, 2); // empty Length
        model.setValueAt("abc", 0, 3); // ignored while VARCHAR
        assertThat(model.validationErrors()).hasSize(1)
                .anyMatch(e -> e.contains("Length"));
        assertThat(model.getValueAt(0, 2)).isEqualTo("");
        // Switching to DECIMAL clears the now-irrelevant Length error and uses Precision/Scale.
        model.setValueAt(TableDdl.NewColumnType.DECIMAL, 0, 1);
        assertThat(model.validationErrors()).isEmpty();
        model.setValueAt("abc", 0, 3); // invalid Precision
        model.setValueAt("-2", 0, 4); // valid int now, fails TableDdl later
        assertThat(model.validationErrors()).hasSize(1)
                .anyMatch(e -> e.contains("Precision"));
        assertThat(model.getValueAt(0, 3)).isEqualTo("abc");
        model.setValueAt("120", 0, 2);
        model.setValueAt("9", 0, 3);
        assertThat(model.validationErrors()).isEmpty();
        assertThat(model.toColumns().get(0).length()).isEqualTo(120);
        assertThat(model.toColumns().get(0).precision()).isEqualTo(9);
        assertThat(model.toColumns().get(0).scale()).isEqualTo(-2);
    }

    @Test
    void typeChangeClearsErrorsForUnusedNumericFields() {
        NewTableDialog.ColumnTableModel model = new NewTableDialog.ColumnTableModel();
        model.setValueAt("abc", 0, 2); // invalid Length on VARCHAR
        assertThat(model.validationErrors()).hasSize(1);
        model.setValueAt(TableDdl.NewColumnType.INTEGER, 0, 1);
        assertThat(model.validationErrors()).isEmpty();
        model.setValueAt(TableDdl.NewColumnType.DECIMAL, 0, 1);
        model.setValueAt("not-a-number", 0, 3); // invalid Precision on DECIMAL
        assertThat(model.validationErrors()).hasSize(1);
        model.setValueAt(TableDdl.NewColumnType.VARCHAR, 0, 1);
        assertThat(model.validationErrors()).isEmpty();
        model.setValueAt(TableDdl.NewColumnType.INTEGER, 0, 1);
        model.setValueAt("nope", 0, 4); // stale invalid Scale on INTEGER is ignored/cleared on type change
        model.setValueAt(TableDdl.NewColumnType.DECIMAL, 0, 1);
        // Changing back to DECIMAL kept the earlier valid precision and does not resurrect old text.
        assertThat(model.validationErrors()).isEmpty();
    }

    @Test
    void identityClearsOnNonIntegerAndInvalidIdentityAttemptIsReported() {
        NewTableDialog.ColumnTableModel model = new NewTableDialog.ColumnTableModel();
        model.setValueAt(TableDdl.NewColumnType.VARCHAR, 0, 1);
        model.setValueAt(true, 0, 7);
        assertThat(model.validationErrors()).anyMatch(e -> e.contains("identity requires an integer type"));
        assertThat(model.toColumns().get(0).identity()).isFalse();

        model.setValueAt(TableDdl.NewColumnType.INTEGER, 0, 1);
        assertThat(model.validationErrors()).isEmpty();
        model.setValueAt(true, 0, 7);
        assertThat(model.validationErrors()).isEmpty();
        assertThat(model.toColumns().get(0).identity()).isTrue();
        assertThat(model.toColumns().get(0).nullable()).isFalse();

        model.setValueAt(TableDdl.NewColumnType.VARCHAR, 0, 1);
        assertThat(model.toColumns().get(0).identity()).isFalse();
        assertThat(model.validationErrors()).isEmpty();
    }
}
