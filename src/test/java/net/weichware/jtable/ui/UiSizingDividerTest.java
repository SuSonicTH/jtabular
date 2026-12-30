package net.weichware.jtable.ui;

import com.formdev.flatlaf.util.UIScale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.swing.JPanel;
import javax.swing.JSplitPane;
import java.awt.Dimension;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class UiSizingDividerTest {

    @AfterEach
    void resetZoom() {
        UIScale.setZoomFactor(1f);
        UiSizing.refreshAll();
    }

    @Test
    void dividerFractionAppliesOnLayoutClampsAndSurvivesHideShow() throws Exception {
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            JPanel left = new JPanel();
            JPanel right = new JPanel();
            left.setMinimumSize(new Dimension(100, 0));
            right.setMinimumSize(new Dimension(200, 0));
            JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right);
            split.setDividerSize(4);
            AtomicReference<Double> persisted = new AtomicReference<>();
            UiSizing.setDividerFraction(split, 0.25, persisted::set);
            split.setSize(1000, 300);
            split.doLayout();
            UiSizing.setDividerFraction(split, 0.25);
            assertThat(split.getDividerLocation()).isBetween(240, 250);
            double fraction = UiSizing.dividerFraction(split);
            assertThat(fraction).isBetween(0.22, 0.28);

            split.setSize(500, 300);
            split.doLayout();
            UiSizing.setDividerFraction(split, 0.25);
            assertThat(split.getDividerLocation()).isLessThanOrEqualTo(296);

            UiSizing.setDividerFraction(split, 0.4);
            split.setSize(1000, 300);
            split.doLayout();
            UiSizing.setDividerFraction(split, 0.4);
            assertThat(UiSizing.dividerFraction(split)).isBetween(0.37, 0.43);

            split.setVisible(false);
            split.setSize(1200, 300);
            split.doLayout();
            split.setVisible(true);
            split.setSize(1200, 300);
            split.doLayout();
            UiSizing.setDividerFraction(split, 0.4);
            assertThat(UiSizing.dividerFraction(split)).isBetween(0.37, 0.43);

            UIScale.setZoomFactor(2f);
            UiSizing.refreshAll();
            assertThat(split.getDividerLocation()).isGreaterThan(0);
        });
    }

    @Test
    void userDragUpdatesPersistedFractionAndSurvivesResize() throws Exception {
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            JPanel left = new JPanel();
            JPanel right = new JPanel();
            left.setMinimumSize(new Dimension(100, 0));
            right.setMinimumSize(new Dimension(100, 0));
            JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right);
            split.setDividerSize(4);
            AtomicReference<Double> persisted = new AtomicReference<>();
            UiSizing.setDividerFraction(split, 0.25, persisted::set);
            split.setSize(1000, 300);
            split.doLayout();
            UiSizing.setDividerFraction(split, 0.25, persisted::set);
            // Simulate a user drag to 40%.
            split.setDividerLocation(398);
            UiSizing.flushDividerPersistence(split);
            assertThat(persisted.get()).isBetween(0.38, 0.42);
            // Ordinary resize/zoom refresh preserves the dragged fraction.
            split.setSize(800, 300);
            split.doLayout();
            UiSizing.refreshAll();
            assertThat(UiSizing.dividerFraction(split)).isBetween(0.37, 0.43);

            // Zero-width first layout retries when the split receives a width.
            JSplitPane fresh = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, new JPanel(), new JPanel());
            fresh.setDividerSize(4);
            UiSizing.setDividerFraction(fresh, 0.3);
            fresh.setSize(0, 0);
            UiSizing.setDividerFraction(fresh, 0.3);
            fresh.setSize(1000, 300);
            fresh.doLayout();
            UiSizing.setDividerFraction(fresh, 0.3);
            assertThat(UiSizing.dividerFraction(fresh)).isBetween(0.27, 0.33);
        });
    }
}
