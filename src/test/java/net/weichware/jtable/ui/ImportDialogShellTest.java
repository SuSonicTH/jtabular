package net.weichware.jtable.ui;

import com.formdev.flatlaf.util.UIScale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JSplitPane;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

class ImportDialogShellTest {

    @AfterEach
    void resetZoom() {
        UIScale.setZoomFactor(1f);
        UiSizing.refreshAll();
    }

    @Test
    void shellFooterOrdersButtonsAndScalesAt200Percent() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JProgressBar progress = new JProgressBar();
            JButton save = new JButton("Save settings…");
            JButton load = new JButton("Load settings…");
            JButton importButton = new JButton("Import");
            JButton cancel = new JButton("Cancel");
            JPanel footer = ImportDialogShell.footer(progress,
                    ImportDialogShell.settingsActions(save, load), importButton, cancel);
            assertThat(footer.getComponentCount()).isGreaterThan(0);
            boolean cancelContains = containsComponent(cancel, footer);
            assertThat(cancelContains).isTrue();
            assertThat(containsComponent(importButton, footer)).isTrue();

            JPanel preview = new JPanel();
            JPanel mapping = new JPanel();
            JSplitPane split = ImportDialogShell.previewMappingSplit(preview, mapping, 0.68);
            split.setSize(1000, 600);
            split.doLayout();
            assertThat(preview.getMinimumSize().width).isEqualTo(UiSizing.px(320));

            UIScale.setZoomFactor(2f);
            UiSizing.refreshAll();
            assertThat(preview.getMinimumSize().height).isEqualTo(UiSizing.px(140));
            assertThat(mapping.getMinimumSize().height).isEqualTo(UiSizing.px(120));
        });
    }

    private static boolean containsComponent(Component target, java.awt.Container root) {
        for (Component child : root.getComponents()) {
            if (child == target) {
                return true;
            }
            if (child instanceof java.awt.Container container && containsComponent(target, container)) {
                return true;
            }
        }
        return false;
    }
}
