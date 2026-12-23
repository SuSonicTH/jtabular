package net.weichware.jtable.ui;

import com.formdev.flatlaf.util.UIScale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.border.Border;
import javax.swing.table.TableColumn;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.Insets;

import static org.assertj.core.api.Assertions.assertThat;

class UiSizingTest {

    @AfterEach
    void resetZoom() {
        UIScale.setZoomFactor(1f);
        UiSizing.refreshAll();
    }

    @Test
    void registeredDimensionsFontsRowsColumnsAndInsetsFollowZoom() {
        JPanel panel = new JPanel();
        JTable table = new JTable();
        JLabel label = new JLabel();
        JButton button = new JButton();
        JPanel bordered = new JPanel();
        Border border = UiSizing.emptyBorder(2, 4, 6, 8);
        bordered.setBorder(border);
        TableColumn column = new TableColumn(0);
        GridBagConstraints constraints = new GridBagConstraints();
        GridBagConstraints secondConstraints = new GridBagConstraints();
        ui(() -> {
            UiSizing.setPreferredSize(panel, 100, 40);
            UiSizing.setRowHeight(table, 24);
            UiSizing.setMonospacedFont(label, 12);
            UiSizing.setMargin(button, 1, 2, 3, 4);
            UiSizing.setInsets(constraints, 3, 4, 3, 4);
            UiSizing.setInsets(secondConstraints, 3, 4, 3, 4);
            UiSizing.setColumnPreferredWidth(column, 120);
        });
        GridBagConstraints layoutClone = (GridBagConstraints) constraints.clone();

        UIScale.setZoomFactor(2f);
        UiSizing.refreshAll();

        assertThat(panel.getPreferredSize()).isEqualTo(new Dimension(UiSizing.px(100), UiSizing.px(40)));
        assertThat(table.getRowHeight()).isEqualTo(UiSizing.px(24));
        assertThat(label.getFont().getSize()).isEqualTo(24);
        assertThat(button.getMargin()).isEqualTo(UiSizing.insets(1, 2, 3, 4));
        assertInsetFields(layoutClone.insets, UiSizing.insets(3, 4, 3, 4));
        assertInsetFields(secondConstraints.insets, UiSizing.insets(3, 4, 3, 4));
        assertThat(column.getPreferredWidth()).isEqualTo(UiSizing.px(120));
        assertThat(bordered.getBorder()).isSameAs(border);
        ui(() -> javax.swing.SwingUtilities.updateComponentTreeUI(bordered));
        assertThat(bordered.getBorder()).isSameAs(border);
        Insets borderInsets = border.getBorderInsets(bordered);
        assertInsetFields(borderInsets, UiSizing.insets(2, 4, 6, 8));

        UIScale.setZoomFactor(0.5f);
        UiSizing.refreshAll();
        assertThat(panel.getPreferredSize()).isEqualTo(new Dimension(UiSizing.px(100), UiSizing.px(40)));
        assertThat(table.getRowHeight()).isEqualTo(UiSizing.px(24));
        assertThat(label.getFont().getSize()).isEqualTo(6);
        assertThat(column.getPreferredWidth()).isEqualTo(UiSizing.px(120));
    }

    @Test
    void viewToLogicalRoundTripDoesNotAccumulateDrift() {
        for (float zoom : new float[]{0.5f, 0.67f, 0.75f, 1.25f, 1.5f, 2f}) {
            UIScale.setZoomFactor(zoom);
            for (int logical : new int[]{20, 55, 100, 160, 320}) {
                // Integer view pixels can lose at most one logical pixel at aggressive scale-downs.
                assertThat(UiSizing.logicalPixels(UiSizing.px(logical))).isBetween(logical - 1, logical + 1);
            }
        }
    }

    private static void assertInsetFields(Insets actual, Insets expected) {
        assertThat(new Insets(actual.top, actual.left, actual.bottom, actual.right)).isEqualTo(expected);
    }

    private static void ui(Runnable runnable) {
        try {
            javax.swing.SwingUtilities.invokeAndWait(runnable::run);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }
}
