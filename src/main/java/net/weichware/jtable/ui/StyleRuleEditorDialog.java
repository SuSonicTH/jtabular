package net.weichware.jtable.ui;

import net.weichware.jtable.model.StyleRule;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Window;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/** Modal dialog wrapping {@link StyleRuleEditorPanel} for DEFAULT style rule lists. */
public final class StyleRuleEditorDialog {

    private StyleRuleEditorDialog() {
    }

    public static Optional<List<StyleRule>> showDefaultRules(Component parent, String title,
                                                            List<StyleRule> initialRules,
                                                            Function<List<StyleRule>, List<String>> validator,
                                                            String ownerScope, String ownerId) {
        Window owner = parent == null ? null : javax.swing.SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = new JDialog(owner, title, JDialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        StyleRuleEditorPanel panel = new StyleRuleEditorPanel(initialRules, List.of(), true, validator,
                ownerScope, ownerId);
        JLabel hint = new JLabel("<html>These default rules apply to any table or view whose own rule list is "
                + "empty. Rules are evaluated in order; first match wins. Column is matched by source name or "
                + "display label; literal values are parsed using the target column type.</html>");
        hint.setBorder(BorderFactory.createEmptyBorder(8, 8, 4, 8));
        JButton ok = new JButton("OK");
        JButton cancel = new JButton("Cancel");
        final List<StyleRule>[] result = new List[1];
        ok.addActionListener(e -> {
            List<String> errors = panel.validationErrors();
            if (!errors.isEmpty()) {
                JOptionPane.showMessageDialog(dialog, String.join("\n", errors),
                        "Invalid style rules", JOptionPane.WARNING_MESSAGE);
                return;
            }
            result[0] = panel.getRules();
            dialog.dispose();
        });
        cancel.addActionListener(e -> dialog.dispose());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 4));
        buttons.add(ok);
        buttons.add(cancel);
        JPanel content = new JPanel(new BorderLayout());
        content.add(hint, BorderLayout.NORTH);
        content.add(panel, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        dialog.pack();
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
        return Optional.ofNullable(result[0]);
    }
}
