package net.weichware.jtable.diff;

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
        Window owner = parent == null ? null : javax.swing.SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = new JDialog(owner, "Resolve Diff Keys", JDialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        dialog.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosing(java.awt.event.WindowEvent e) {
                dialog.dispose();
                controller.cancelKeyPrompt();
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
        JTextArea area = new JTextArea(text.toString());
        area.setEditable(false);
        area.setOpaque(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setBorder(UiSizing.emptyBorder(10, 10, 6, 10));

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
            hint.setForeground(java.awt.Color.GRAY);
            options.add(hint);
        }
        JButton ok = new JButton("OK");
        JButton cancel = new JButton("Cancel");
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
        cancel.addActionListener(e -> {
            dialog.dispose();
            controller.cancelKeyPrompt();
        });
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 4));
        buttons.add(cancel);
        buttons.add(ok);
        JPanel content = new JPanel(new BorderLayout());
        content.add(area, BorderLayout.NORTH);
        content.add(options, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        UiSizing.setWindowPreferredSize(dialog, 560, 300);
        dialog.pack();
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
    }
}
