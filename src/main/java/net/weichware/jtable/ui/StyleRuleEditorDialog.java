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
        JDialog dialog = Dialogs.modal(parent, title);
        StyleRuleEditorPanel panel = new StyleRuleEditorPanel(initialRules, List.of(), true, validator,
                ownerScope, ownerId);
        JLabel hint = new JLabel("<html>These default rules apply to any table or view whose own rule list is "
                + "empty. Rules are evaluated in order; first match wins. Column is matched by source name or "
                + "display label; literal values are parsed using the target column type.</html>");
        hint.setBorder(UiSizing.emptyBorder(8, 8, 4, 8));
        hint.setForeground(ThemeColors.mutedForeground());
        JButton ok = new JButton("OK");
        JButton cancel = new JButton("Cancel");
        JLabel errorLabel = new JLabel(" ");
        errorLabel.setForeground(ThemeColors.errorForeground());
        errorLabel.setVisible(false);
        errorLabel.setBorder(UiSizing.emptyBorder(2, 8, 2, 8));
        final List<StyleRule>[] result = new List[1];
        ok.addActionListener(e -> {
            List<String> errors = panel.validationErrors();
            if (!errors.isEmpty()) {
                errorLabel.setText("<html>" + String.join("<br>", errors.stream()
                        .map(msg -> msg.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")).toList())
                        + "</html>");
                errorLabel.setVisible(true);
                Dialogs.focusComponent(panel);
                return;
            }
            result[0] = panel.getRules();
            dialog.dispose();
        });
        cancel.addActionListener(e -> dialog.dispose());
        JPanel buttons = DialogButtons.panel(
                DialogButtons.primary(ok), DialogButtons.cancel(cancel));
        JPanel north = new JPanel(new BorderLayout());
        north.add(hint, BorderLayout.NORTH);
        north.add(errorLabel, BorderLayout.SOUTH);
        JPanel content = new JPanel(new BorderLayout());
        content.add(north, BorderLayout.NORTH);
        content.add(panel, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        DialogButtons.setDefaultButton(dialog.getRootPane(), ok);
        Dialogs.installKeyboard(dialog.getRootPane(), ok, dialog::dispose);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(680, 420),
                UiSizing.logicalDimension(960, 640));
        Dialogs.firstFocus(dialog, panel);
        dialog.setLocationRelativeTo(parent);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
        return Optional.ofNullable(result[0]);
    }
}
