package net.weichware.jtable.diff;

import net.weichware.jtable.ui.Dialogs;
import net.weichware.jtable.ui.DialogButtons;
import net.weichware.jtable.ui.ThemeColors;
import net.weichware.jtable.ui.UiSizing;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JTextArea;
import javax.swing.WindowConstants;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Window;
import java.util.List;

/** Key validation prompt offering redefine, pair duplicates by order, or use all columns. */
public final class KeyFallbackDialog {

    private KeyFallbackDialog() {
    }

    public static void show(Component parent, DiffSetupController controller, DiffKeyProblem problem) {
        JDialog dialog = Dialogs.modal(parent, "Resolve Diff Keys");
        dialog.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        Runnable cancel = () -> {
            dialog.dispose();
            controller.cancelKeyPrompt();
        };
        dialog.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosing(java.awt.event.WindowEvent e) {
                cancel.run();
            }
        });
        StringBuilder text = new StringBuilder();
        if (problem.missingKey()) {
            text.append("No key columns are selected.\n");
        } else {
            text.append("Key values are not unique.\n");
            text.append("Table A: ").append(problem.duplicateRowsA()).append(" row(s) in ")
                    .append(problem.duplicateGroupsA()).append(" duplicate key group(s)\n");
            text.append("Table B: ").append(problem.duplicateRowsB()).append(" row(s) in ")
                    .append(problem.duplicateGroupsB()).append(" duplicate key group(s)\n");
            if (!problem.keyColumnNames().isEmpty()) {
                text.append("Key columns: ").append(String.join(", ", problem.keyColumnNames())).append('\n');
            }
            if (!problem.sampleKeys().isEmpty()) {
                text.append("Sample duplicate keys:\n");
                for (List<String> sample : problem.sampleKeys()) {
                    text.append("  ").append(String.join(" | ", sample)).append('\n');
                }
            }
        }
        if (problem.message() != null && !problem.message().isBlank()) {
            text.append('\n').append(problem.message());
        }
        JTextArea area = Dialogs.copyableText(text.toString());
        area.setBorder(UiSizing.emptyBorder(6, 6, 6, 6));
        javax.swing.JScrollPane areaScroll = new javax.swing.JScrollPane(area);
        UiSizing.setPreferredSize(areaScroll, 520, 180);

        JRadioButton redefine = new JRadioButton("Redefine key columns (return to setup)");
        JRadioButton pair = new JRadioButton("Pair duplicates by order");
        JRadioButton all = new JRadioButton("Use all important mapped columns as key");
        ButtonGroup group = new ButtonGroup();
        group.add(redefine);
        group.add(pair);
        group.add(all);
        boolean hasKeyColumns = !problem.keyColumnNames().isEmpty();
        pair.setEnabled(hasKeyColumns && !problem.missingKey());
        all.setEnabled(controller.canUseAllComparedColumns());
        if (pair.isEnabled()) {
            pair.setSelected(true);
        } else if (all.isEnabled()) {
            all.setSelected(true);
        } else {
            redefine.setSelected(true);
        }
        JPanel options = new JPanel();
        options.setLayout(new BoxLayout(options, BoxLayout.Y_AXIS));
        options.setBorder(UiSizing.emptyBorder(0, 12, 0, 12));
        options.add(redefine);
        options.add(pair);
        options.add(all);
        if (!all.isEnabled()) {
            JLabel hint = new JLabel("  (disabled: no important mapped column pair exists)");
            hint.setForeground(ThemeColors.mutedForeground());
            options.add(hint);
        }
        JButton ok = new JButton("OK");
        JButton cancelButton = new JButton("Cancel");
        ok.addActionListener(e -> {
            dialog.dispose();
            if (redefine.isSelected()) {
                controller.redefineKeys();
            } else if (pair.isSelected()) {
                controller.pairDuplicatesByOrder();
            } else if (all.isSelected()) {
                controller.useAllComparedColumns();
            }
        });
        cancelButton.addActionListener(e -> cancel.run());
        JPanel buttons = DialogButtons.panel(
                DialogButtons.primary(ok), DialogButtons.cancel(cancelButton));
        JPanel content = new JPanel(new BorderLayout());
        content.add(areaScroll, BorderLayout.NORTH);
        content.add(options, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        DialogButtons.setDefaultButton(dialog.getRootPane(), ok);
        Dialogs.installKeyboard(dialog.getRootPane(), ok, cancel);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(480, 340),
                UiSizing.logicalDimension(640, 480));
        Dialogs.firstFocus(dialog, ok);
        dialog.setLocationRelativeTo(parent);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
    }
}
