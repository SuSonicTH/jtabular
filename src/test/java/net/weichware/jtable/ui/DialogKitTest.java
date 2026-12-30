package net.weichware.jtable.ui;

import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRootPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DialogKitTest {

    @Test
    void buttonOrderFollowsPlatform() {
        JButton primary = new JButton("Apply");
        JButton cancel = new JButton("Cancel");
        List<DialogButtons.ButtonSpec> specs = List.of(
                DialogButtons.primary(primary), DialogButtons.cancel(cancel));

        List<DialogButtons.ButtonSpec> mac = DialogButtons.order(DialogButtons.Platform.MAC, specs);
        assertThat(mac).extracting(s -> s.button().getText()).containsExactly("Cancel", "Apply");

        List<DialogButtons.ButtonSpec> windows = DialogButtons.order(DialogButtons.Platform.WINDOWS, specs);
        assertThat(windows).extracting(s -> s.button().getText()).containsExactly("Apply", "Cancel");

        List<DialogButtons.ButtonSpec> linux = DialogButtons.order(DialogButtons.Platform.LINUX, specs);
        assertThat(linux).extracting(s -> s.button().getText()).containsExactly("Apply", "Cancel");
        assertThat(DialogButtons.primaryRightmost(DialogButtons.Platform.MAC)).isTrue();
        assertThat(DialogButtons.primaryRightmost(DialogButtons.Platform.LINUX)).isFalse();
    }

    @Test
    void mnemonicsAreUniqueAndExplicitPreserved() {
        JButton first = new JButton("Save");
        JButton second = new JButton("Save As");
        JButton third = new JButton("Cancel");
        third.setMnemonic(KeyEvent.VK_S);
        DialogButtons.assignUniqueMnemonics(first, second, third);
        assertThat(third.getMnemonic()).isEqualTo(KeyEvent.VK_S);
        assertThat(first.getMnemonic()).isNotZero();
        assertThat(second.getMnemonic()).isNotZero();
        assertThat(java.util.Set.of(first.getMnemonic(), second.getMnemonic(), third.getMnemonic()))
                .hasSize(3);
    }

    @Test
    void destructiveConfirmDefaultsToSafeChoice() {
        assertThat(Dialogs.defaultsToSafeChoice(DialogButtons.Role.DESTRUCTIVE)).isTrue();
        assertThat(Dialogs.defaultsToSafeChoice(DialogButtons.Role.PRIMARY)).isFalse();
        JButton delete = new JButton("Delete");
        DialogButtons.styleDestructive(delete);
        assertThat(delete.getClientProperty("DialogButtons.destructive")).isEqualTo(Boolean.TRUE);
    }

    @Test
    void keyboardInstallationEscEnterAndOptOuts() {
        JRootPane root = new JRootPane();
        JButton ok = new JButton("OK");
        int[] clicks = {0};
        int[] cancels = {0};
        ok.addActionListener(e -> clicks[0]++);
        Dialogs.installKeyboard(root, ok, () -> cancels[0]++);

        Object cancelKey = root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                .get(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0));
        Object enterKey = root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                .get(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0));
        assertThat(cancelKey).isNotNull();
        assertThat(enterKey).isNotNull();
        root.getActionMap().get(cancelKey).actionPerformed(
                new ActionEvent(root, ActionEvent.ACTION_PERFORMED, "cancel"));
        root.getActionMap().get(enterKey).actionPerformed(
                new ActionEvent(root, ActionEvent.ACTION_PERFORMED, "enter"));
        assertThat(cancels[0]).isEqualTo(1);
        assertThat(clicks[0]).isEqualTo(1);
        assertThat(root.getDefaultButton()).isSameAs(ok);

        Dialogs.KeyboardOptions busy = Dialogs.KeyboardOptions.forBusy();
        Dialogs.installKeyboard(root, ok, () -> cancels[0]++, busy);
        assertThat(root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                .get(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0))).isNull();
        assertThat(root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                .get(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0))).isNull();
        assertThat(root.getDefaultButton()).isNull();

        Dialogs.KeyboardOptions custom = Dialogs.KeyboardOptions.forCustomClose();
        Dialogs.installKeyboard(root, ok, () -> cancels[0]++, custom);
        assertThat(root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                .get(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0))).isNull();
        assertThat(Dialogs.shouldIgnoreEnter(new JTextArea())).isTrue();
        JTextField text = new JTextField();
        assertThat(Dialogs.shouldIgnoreEnter(text)).isFalse();
        Dialogs.optOutEnter(text);
        assertThat(Dialogs.shouldIgnoreEnter(text)).isTrue();
    }

    @Test
    void promptValidationTrimsAndSurfacesErrors() {
        assertThat(Dialogs.validatePrompt("  name  ", value -> null)).isNull();
        assertThat(Dialogs.validatePrompt("   ", value -> value.isBlank() ? "required" : null))
                .isEqualTo("required");
    }

    @Test
    void formLayoutBindsLabelsAccessibilityAndErrors() {
        FormLayout form = new FormLayout();
        JTextField name = new JTextField();
        JTextField width = new JTextField();
        form.addRow("name", "Name:", name, "Helper");
        form.addRow("width", "Width:", width, null);
        assertThat(name.getAccessibleContext().getAccessibleName()).isEqualTo("Name:");
        boolean labelForFound = false;
        for (java.awt.Component component : form.getComponents()) {
            if (component instanceof JLabel label && label.getLabelFor() == name) {
                labelForFound = true;
            }
        }
        assertThat(labelForFound).isTrue();
        form.setFieldError("width", "must be positive");
        assertThat(form.hasErrors()).isTrue();
        assertThat(width.getClientProperty("validation.invalid")).isEqualTo(Boolean.TRUE);
        assertThat(form.focusFirstInvalid()).isTrue();
        form.clearErrors();
        assertThat(form.hasErrors()).isFalse();
    }

    @Test
    void focusFirstInvalidFindsNestedMarkedField() {
        JPanel parent = new JPanel();
        JPanel nested = new JPanel();
        JTextField first = new JTextField();
        JTextField second = new JTextField();
        first.putClientProperty("validation.invalid", Boolean.TRUE);
        second.putClientProperty("validation.invalid", Boolean.TRUE);
        nested.add(second);
        parent.add(first);
        parent.add(nested);
        assertThat(Dialogs.findFirstInvalid(parent)).isSameAs(first);
    }

    @Test
    void themeColorsHaveContrastInLightAndDark() {
        java.awt.Color background = ThemeColors.panelBackground();
        for (java.awt.Color color : List.of(ThemeColors.errorForeground(),
                ThemeColors.warningForeground(), ThemeColors.successForeground())) {
            assertThat(ThemeColors.contrastRatio(color, background)).isGreaterThanOrEqualTo(4.5);
        }
        java.awt.Color lightBg = new java.awt.Color(0xF2, 0xF2, 0xF2);
        java.awt.Color darkBg = new java.awt.Color(0x2B, 0x2D, 0x30);
        assertThat(ThemeColors.contrastRatio(ThemeColors.ensureContrast(
                new java.awt.Color(0x88, 0x88, 0x88), lightBg, 4.5), lightBg)).isGreaterThanOrEqualTo(4.5);
        assertThat(ThemeColors.contrastRatio(ThemeColors.ensureContrast(
                new java.awt.Color(0x88, 0x88, 0x88), darkBg, 4.5), darkBg)).isGreaterThanOrEqualTo(4.5);
    }

    @Test
    void clearingMultipleFieldErrorsDoesNotThrow() {
        FormLayout form = new FormLayout();
        JTextField first = new JTextField();
        JTextField second = new JTextField();
        form.addRow("a", "A:", first, null);
        form.addRow("b", "B:", second, null);
        form.setFieldError("a", "first error");
        form.setFieldError("b", "second error");
        assertThat(form.hasErrors()).isTrue();
        form.clearErrors();
        assertThat(form.hasErrors()).isFalse();
        assertThat(first.getClientProperty("validation.invalid")).isEqualTo(Boolean.FALSE);
        assertThat(second.getClientProperty("validation.invalid")).isEqualTo(Boolean.FALSE);
    }

    @Test
    void headlessHelpersFailClosedWithoutDialogs() {
        assertThat(Dialogs.promptText(null, "Title", "Label", "", value -> null)).isEmpty();
        assertThat(ImportPatternsPrompt.prompt(null, List.of(), null)).isEmpty();
        assertThat(PasswordDialog.prompt(null, "Password", List.of(new PasswordDialog.Field("p", "P:", null)),
                "OK", null, values -> null)).isFalse();
        assertThat(CredentialPrompts.runBackground(null, "Title", "Message", () -> 42)).isEqualTo(42);
    }

    @Test
    void themeContrastHoldsForExplicitLightAndDarkUiDefaults() {
        java.awt.Color oldPanel = javax.swing.UIManager.getColor("Panel.background");
        java.awt.Color oldRed = javax.swing.UIManager.getColor("Actions.Red");
        try {
            for (java.awt.Color background : List.of(
                    new java.awt.Color(0xF2, 0xF2, 0xF2), new java.awt.Color(0x2B, 0x2D, 0x30))) {
                javax.swing.UIManager.put("Panel.background", background);
                javax.swing.UIManager.put("Actions.Red", new java.awt.Color(0xCC, 0x33, 0x33));
                assertThat(sdk(ThemeColors.errorForeground(), background)).isGreaterThanOrEqualTo(4.5);
                assertThat(sdk(ThemeColors.warningForeground(), background)).isGreaterThanOrEqualTo(4.5);
                assertThat(sdk(ThemeColors.successForeground(), background)).isGreaterThanOrEqualTo(4.5);
            }
        } finally {
            if (oldPanel == null) {
                javax.swing.UIManager.put("Panel.background", null);
            } else {
                javax.swing.UIManager.put("Panel.background", oldPanel);
            }
            if (oldRed == null) {
                javax.swing.UIManager.put("Actions.Red", null);
            } else {
                javax.swing.UIManager.put("Actions.Red", oldRed);
            }
        }
    }

    private static double sdk(java.awt.Color color, java.awt.Color background) {
        return ThemeColors.contrastRatio(color, background);
    }
}
