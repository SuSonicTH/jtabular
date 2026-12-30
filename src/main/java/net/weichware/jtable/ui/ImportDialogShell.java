package net.weichware.jtable.ui;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JSplitPane;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;

/**
 * Shared import wizard shell pieces: consistent top options, preview-above-mapping split
 * with minimums, progress + Save/Load + Import/Cancel footer, and dialog keyboard/sizing
 * wiring. Per-format wizards keep their own state/controllers and plug them into this shell.
 */
public final class ImportDialogShell {

    private ImportDialogShell() {
    }

    /** Preview above column mapping with fraction-based divider and zoom-aware minimums. */
    public static JSplitPane previewMappingSplit(JComponent preview, JComponent mapping, double fraction) {
        UiSizing.setMinimumSize(preview, 320, 140);
        UiSizing.setMinimumSize(mapping, 320, 120);
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, preview, mapping);
        split.setContinuousLayout(true);
        split.setResizeWeight(fraction);
        UiSizing.setDividerFraction(split, fraction);
        return split;
    }

    /** Footer with progress on top, settings actions left and Import/Cancel right. */
    public static JPanel footer(JProgressBar progress, JComponent leftActions,
                                JButton importButton, JButton cancelButton) {
        progress.setStringPainted(true);
        progress.getAccessibleContext().setAccessibleName("Import progress");
        JPanel row = new JPanel(new BorderLayout());
        if (leftActions != null) {
            row.add(leftActions, BorderLayout.WEST);
        }
        row.add(DialogButtons.panel(
                DialogButtons.primary(importButton), DialogButtons.cancel(cancelButton)), BorderLayout.EAST);
        JPanel south = new JPanel(new BorderLayout(UiSizing.px(8), UiSizing.px(4)));
        south.setBorder(UiSizing.emptyBorder(6, 8, 8, 8));
        south.add(progress, BorderLayout.NORTH);
        south.add(row, BorderLayout.CENTER);
        return south;
    }

    /** Left-aligned Save/Load settings button strip for the footer. */
    public static JPanel settingsActions(JButton... buttons) {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, UiSizing.px(6), 0));
        for (JButton button : buttons) {
            if (button != null) {
                panel.add(button);
            }
        }
        return panel;
    }

    /** Applies standard dialog sizing, default button, Escape handling and initial focus. */
    public static void configureDialog(JDialog dialog, JButton importButton, Runnable escapeOrClose,
                                       Component firstFocus) {
        DialogButtons.setDefaultButton(dialog.getRootPane(), importButton);
        Dialogs.installKeyboard(dialog.getRootPane(), importButton, escapeOrClose,
                Dialogs.KeyboardOptions.defaults());
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(760, 540),
                UiSizing.logicalDimension(1040, 740));
        if (firstFocus != null) {
            Dialogs.firstFocus(dialog, firstFocus);
        }
    }

    /** Complete standard layout for per-format panels. */
    public static JPanel layout(JComponent options, JComponent preview, JComponent mapping,
                                double previewFraction, JProgressBar progress,
                                JComponent leftActions, JButton importButton, JButton cancelButton) {
        JPanel root = new JPanel(new BorderLayout());
        root.add(options, BorderLayout.NORTH);
        root.add(previewMappingSplit(preview, mapping, previewFraction), BorderLayout.CENTER);
        root.add(footer(progress, leftActions, importButton, cancelButton), BorderLayout.SOUTH);
        return root;
    }
}
