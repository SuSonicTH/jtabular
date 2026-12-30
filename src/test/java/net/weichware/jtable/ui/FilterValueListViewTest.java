package net.weichware.jtable.ui;

import org.junit.jupiter.api.Test;

import javax.swing.JCheckBox;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class FilterValueListViewTest {

    @Test
    void sharedChecklistRendersNullValuesAndSelectAllNoneAcrossModels() throws Exception {
        Set<String> selected = new LinkedHashSet<>();
        boolean[] nullSelected = {false};
        List<FilterValueListView.ValueItem> items = List.of(
                new FilterValueListView.ValueItem("a", "A", "Alpha"),
                new FilterValueListView.ValueItem("b", "B", "Beta"));
        boolean[] listEnabled = {true};
        FilterValueListView.Adapter adapter = new FilterValueListView.Adapter() {
            @Override public boolean listable() { return true; }
            @Override public boolean truncated() { return false; }
            @Override public boolean listEnabled() { return listEnabled[0]; }
            @Override public boolean hasNull() { return true; }
            @Override public boolean nullSelected() { return nullSelected[0]; }
            @Override public boolean nullEnabled() { return listEnabled[0]; }
            @Override public List<FilterValueListView.ValueItem> values() { return items; }
            @Override public boolean isSelected(String key) { return selected.contains(key); }
            @Override public void toggleNull() { nullSelected[0] = !nullSelected[0]; }
            @Override public boolean toggleValue(String key, Object typedValue) {
                if (!selected.add(key)) {
                    selected.remove(key);
                    return false;
                }
                return true;
            }
            @Override public void selectAll() { selected.addAll(List.of("a", "b")); }
            @Override public void selectNone() { selected.clear(); nullSelected[0] = false; }
        };
        SwingUtilities.invokeAndWait(() -> {
            FilterValueListView view = new FilterValueListView(adapter, () -> { });
            view.rebuild();
            List<JCheckBox> boxes = new ArrayList<>();
            collectCheckBoxes(view, boxes);
            assertThat(boxes).hasSize(3);
            assertThat(boxes.get(0).getText()).isEqualTo("(NULL)");
            boxes.get(1).doClick();
            assertThat(selected).contains("a");
            ((javax.swing.JButton) view.selectionBar().getComponent(0)).doClick(); // Select All
            view.rebuild();
            assertThat(selected).containsExactly("a", "b");
            ((javax.swing.JButton) view.selectionBar().getComponent(1)).doClick(); // Select None
            view.rebuild();
            assertThat(selected).isEmpty();
            assertThat(nullSelected[0]).isFalse();
        });
    }

    private static void collectCheckBoxes(java.awt.Container root, List<JCheckBox> out) {
        for (java.awt.Component child : root.getComponents()) {
            if (child instanceof JCheckBox box) {
                out.add(box);
            } else if (child instanceof java.awt.Container container) {
                collectCheckBoxes(container, out);
            }
        }
    }
}
