package net.weichware.jtable.grid;

import org.junit.jupiter.api.Test;

import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.table.DefaultTableModel;
import java.awt.event.ActionEvent;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GridEditingTest {

    @Test
    void gridTableStartsEditingOnlyOnDoubleClick() {
        GridTable table = new GridTable(new DefaultTableModel(new Object[][]{{"a", "b"}}, new Object[]{"A", "B"}));
        table.setDefaultEditor(Object.class, new javax.swing.DefaultCellEditor(new JTextField()));
        table.setCellSelectionEnabled(true);
        MouseEvent single = new MouseEvent(table, MouseEvent.MOUSE_PRESSED, 0L, 0, 1, 1, 1, false);
        assertThat(table.editCellAt(0, 0, single)).isFalse();
        assertThat(table.isEditing()).isFalse();
        MouseEvent doubleClick = new MouseEvent(table, MouseEvent.MOUSE_PRESSED, 0L, 0, 1, 1, 2, false);
        assertThat(table.editCellAt(0, 0, doubleClick)).isTrue();
        assertThat(table.isEditing()).isTrue();
        table.getCellEditor().cancelCellEditing();

        // Programmatic starts remain available for Enter/F2/toolbar actions.
        assertThat(table.editCellAt(0, 1)).isTrue();
        assertThat(table.isEditing()).isTrue();
    }

    @Test
    void editorNavigationKeysCommitAndReportMovement() {
        List<int[]> moves = new ArrayList<>();
        GridCellEditor editor = new GridCellEditor(message -> {
        });
        editor.setNavigation((rowDelta, columnDelta) -> moves.add(new int[]{rowDelta, columnDelta}));
        JTable table = new JTable(new DefaultTableModel(new Object[][]{{"a", "b"}}, new Object[]{"A", "B"}));
        JTextField field = (JTextField) editor.getTableCellEditorComponent(table, "a", true, 0, 0);
        assertThat(field).isNotNull();
        assertThat(field.getFocusTraversalKeysEnabled()).isFalse();

        field.getActionMap().get("jtabEditNextColumn")
                .actionPerformed(new ActionEvent(field, ActionEvent.ACTION_PERFORMED, "tab"));
        field.getActionMap().get("jtabEditPreviousColumn")
                .actionPerformed(new ActionEvent(field, ActionEvent.ACTION_PERFORMED, "shift-tab"));
        field.getActionMap().get("jtabEditNextRow")
                .actionPerformed(new ActionEvent(field, ActionEvent.ACTION_PERFORMED, "enter"));
        assertThat(moves).extracting(m -> m[0] + "," + m[1])
                .containsExactly("0,1", "0,-1", "1,0");
        assertThat(editor.isCellEditable(null)).isTrue();
    }


}
