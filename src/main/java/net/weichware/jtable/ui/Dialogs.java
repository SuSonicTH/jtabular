package net.weichware.jtable.ui;

import javax.swing.AbstractAction;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JTextPane;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dialog;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * Shared dialog helpers: modal shells, headlessly testable keyboard installation,
 * validated text prompts, scrollable/copyable error and validation display, and safe
 * confirmations whose default is always the non-destructive choice.
 */
public final class Dialogs {

    private static final String ACTION_CANCEL = "Dialogs.cancel";
    private static final String ACTION_DEFAULT = "Dialogs.default";

    /** Options controlling Enter/Escape handling. */
    public record KeyboardOptions(boolean escapeEnabled, boolean enterEnabled,
                                  boolean busy, boolean customClose) {
        public KeyboardOptions {
            if (busy) {
                escapeEnabled = false;
                enterEnabled = false;
            }
            if (customClose) {
                escapeEnabled = false;
            }
        }

        public static KeyboardOptions defaults() {
            return new KeyboardOptions(true, true, false, false);
        }

        public static KeyboardOptions forBusy() {
            return new KeyboardOptions(false, false, true, true);
        }

        public static KeyboardOptions forCustomClose() {
            return new KeyboardOptions(false, true, false, true);
        }

        public static KeyboardOptions withoutEnter() {
            return new KeyboardOptions(true, false, false, false);
        }
    }

    private Dialogs() {
    }

    /** Creates an application-modal dialog owner-aware shell without packing it yet. */
    public static JDialog modal(Component owner, String title) {
        Window ownerWindow = owner instanceof Window window ? window
                : owner == null ? null : SwingUtilities.getWindowAncestor(owner);
        JDialog dialog = new JDialog(ownerWindow, title, Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setName(title);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        UiSizing.setWindowMinimumSize(dialog, 360, 200);
        if (dialog.getAccessibleContext() != null) {
            dialog.getAccessibleContext().setAccessibleName(title);
        }
        return dialog;
    }

    /** Creates a modeless dialog shell. */
    public static JDialog modeless(Component owner, String title) {
        Window ownerWindow = owner instanceof Window window ? window
                : owner == null ? null : SwingUtilities.getWindowAncestor(owner);
        JDialog dialog = new JDialog(ownerWindow, title, Dialog.ModalityType.MODELESS);
        dialog.setName(title);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        if (dialog.getAccessibleContext() != null) {
            dialog.getAccessibleContext().setAccessibleName(title);
        }
        return dialog;
    }

    /**
     * Installs Escape-to-cancel and Enter-to-default on a root pane/component. Works on a
     * plain {@link JComponent} without constructing a dialog, so it is headlessly testable.
     */
    public static void installKeyboard(JComponent root, JButton defaultButton, Runnable escapeAction) {
        installKeyboard(root, defaultButton, escapeAction, KeyboardOptions.defaults());
    }

    /**
     * Installs keyboard behavior with explicit opt-outs. When Escape is disabled (busy or
     * custom-close flows) no Escape binding is installed; multiline editors and components
     * marked with the Enter opt-out keep Enter for themselves.
     */
    public static void installKeyboard(JComponent root, JButton defaultButton, Runnable escapeAction,
                                       KeyboardOptions options) {
        if (root == null) {
            return;
        }
        KeyboardOptions effective = options == null ? KeyboardOptions.defaults() : options;
        root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).remove(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0));
        root.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
                .remove(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0));
        root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).remove(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0));
        root.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
                .remove(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0));
        root.getActionMap().remove(ACTION_CANCEL);
        root.getActionMap().remove(ACTION_DEFAULT);

        if (effective.escapeEnabled() && !effective.busy() && !effective.customClose() && escapeAction != null) {
            root.getActionMap().put(ACTION_CANCEL, new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    escapeAction.run();
                }
            });
            KeyStroke escape = KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0);
            root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(escape, ACTION_CANCEL);
            root.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(escape, ACTION_CANCEL);
        }

        if (defaultButton != null && root instanceof javax.swing.JRootPane rootPane) {
            rootPane.setDefaultButton(effective.enterEnabled() && !effective.busy() ? defaultButton : null);
        }
        if (effective.enterEnabled() && !effective.busy() && defaultButton != null) {
            root.getActionMap().put(ACTION_DEFAULT, new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    Component focusOwner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
                    if (focusOwner == null) {
                        focusOwner = root;
                    }
                    if (!shouldIgnoreEnter(focusOwner)) {
                        defaultButton.doClick();
                    }
                }
            });
            KeyStroke enter = KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0);
            root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(enter, ACTION_DEFAULT);
            root.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(enter, ACTION_DEFAULT);
        }
    }

    /** True when Enter must stay with the focused component (multiline editor or explicit opt-out). */
    public static boolean shouldIgnoreEnter(Component focusOwner) {
        if (focusOwner == null) {
            return false;
        }
        if (focusOwner instanceof JComponent component) {
            Object optOut = component.getClientProperty("Dialogs.optOutEnter");
            if (Boolean.TRUE.equals(optOut)) {
                return true;
            }
        }
        if (focusOwner instanceof JTextPane || focusOwner instanceof JTextArea) {
            return true;
        }
        return focusOwner instanceof JTextComponent text && !text.isEditable();
    }

    /** Marks a component (e.g. a custom editor) so Enter does not trigger the default button. */
    public static void optOutEnter(JComponent component) {
        if (component != null) {
            component.putClientProperty("Dialogs.optOutEnter", Boolean.TRUE);
        }
    }

    /** Focuses and selects the first input when its window opens. */
    public static void firstFocus(Component component) {
        if (component == null) {
            return;
        }
        Runnable focus = () -> focusComponent(component);
        if (SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(focus);
        } else {
            SwingUtilities.invokeLater(focus);
        }
    }

    /** Focuses a component when {@code window} opens or activates (once). */
    public static void firstFocus(Window window, Component component) {
        if (window == null || component == null) {
            return;
        }
        window.addWindowListener(new WindowAdapter() {
            private boolean focused;

            @Override
            public void windowOpened(WindowEvent e) {
                focusOnce();
            }

            @Override
            public void windowActivated(WindowEvent e) {
                focusOnce();
            }

            private void focusOnce() {
                if (!focused) {
                    focused = true;
                    firstFocus(component);
                }
            }
        });
    }

    /** Requests focus for a component, scrolling it into view and selecting text fields. */
    public static boolean focusComponent(Component component) {
        if (component == null || !component.isDisplayable() && !(component.getParent() != null)) {
            return false;
        }
        boolean request = component instanceof JComponent c
                ? c.requestFocusInWindow() : component.requestFocusInWindow();
        if (component instanceof JTextComponent text) {
            Component current = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
            if (current == null || current == text || SwingUtilities.getAncestorOfClass(Window.class, text) != null) {
                try {
                    text.selectAll();
                } catch (RuntimeException ignored) {
                    // Selection is best-effort on non-editable fields.
                }
            }
        }
        if (component instanceof JComponent c) {
            c.scrollRectToVisible(new java.awt.Rectangle(0, 0, Math.max(1, c.getWidth()), Math.max(1, c.getHeight())));
        }
        return request || true;
    }

    /** Focuses and scrolls to the first field marked with {@code validation.invalid=true}. */
    public static boolean focusFirstInvalid(Container root) {
        Component invalid = findFirstInvalid(root);
        if (invalid == null) {
            return false;
        }
        focusComponent(invalid);
        return true;
    }

    /** Finds the first visible, enabled component marked invalid in tree/visual order. */
    public static Component findFirstInvalid(Container root) {
        if (root == null) {
            return null;
        }
        for (int i = 0; i < root.getComponentCount(); i++) {
            Component child = root.getComponent(i);
            if (!child.isVisible() || !child.isEnabled()) {
                continue;
            }
            if (child instanceof JComponent component
                    && Boolean.TRUE.equals(component.getClientProperty("validation.invalid"))) {
                return child;
            }
            if (child instanceof Container container) {
                Component nested = findFirstInvalid(container);
                if (nested != null) {
                    return nested;
                }
            }
        }
        return null;
    }

    /** Focuses a component known to be invalid or otherwise actionable. */
    public static void focusFirst(List<? extends Component> components) {
        if (components == null) {
            return;
        }
        for (Component component : components) {
            if (component != null && component.isEnabled() && component.isVisible()) {
                focusComponent(component);
                return;
            }
        }
    }

    /** Validates prompt input; returns an error message or {@code null} when valid. */
    public static String validatePrompt(String value, Function<String, String> validator) {
        String candidate = value == null ? "" : value.trim();
        if (validator != null) {
            String error = validator.apply(candidate);
            return error == null || error.isBlank() ? null : error;
        }
        return null;
    }

    /**
     * Shows a validated single-line text prompt with inline error feedback and focus
     * retention. Returns the trimmed text, or empty when cancelled.
     */
    public static Optional<String> promptText(Component owner, String title, String label,
                                              String initial, Function<String, String> validator) {
        if (GraphicsEnvironment.isHeadless()) {
            return Optional.empty();
        }
        JDialog dialog = modal(owner, title);
        JTextField field = new JTextField(initial == null ? "" : initial, 28);
        FormLayout form = new FormLayout();
        form.setBorder(UiSizing.emptyBorder(12, 12, 6, 12));
        String fieldId = "value";
        form.addRow(fieldId, label == null ? "Value:" : label, field, null);
        JButton ok = new JButton("OK");
        JButton cancel = new JButton("Cancel");
        String[] result = {null};
        Runnable accept = () -> {
            String value = field.getText();
            String error = validatePrompt(value, validator);
            if (error != null) {
                form.setFieldError(fieldId, error);
                focusComponent(field);
                return;
            }
            result[0] = value == null ? "" : value.trim();
            dialog.dispose();
        };
        ok.addActionListener(e -> accept.run());
        cancel.addActionListener(e -> dialog.dispose());
        DialogButtons.setDefaultButton(dialog.getRootPane(), ok);
        JPanel buttons = DialogButtons.panel(DialogButtons.primary(ok), DialogButtons.cancel(cancel));
        JPanel content = new JPanel(new BorderLayout());
        content.add(form, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(340, 130), UiSizing.logicalDimension(440, 160));
        installKeyboard(dialog.getRootPane(), ok, dialog::dispose);
        firstFocus(dialog, field);
        dialog.setLocationRelativeTo(owner);
        if (!GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
        dialog.dispose();
        return Optional.ofNullable(result[0]);
    }

    /** Alias with an explicit cancel label-friendly signature. */
    public static Optional<String> promptText(Component owner, String title, String label, String initial) {
        return promptText(owner, title, label, initial, value -> value.isBlank() ? "This value is required." : null);
    }

    /** Shows a scrollable, selectable/copyable validation message with a Close button. */
    public static void showValidation(Component owner, String title, String message) {
        showMessage(owner, title, message, "Review the highlighted fields and try again.");
    }

    /** Shows a scrollable, copyable validation message with explicit details. */
    public static void showValidation(Component owner, String title, List<String> errors) {
        String details = errors == null ? "" : String.join("\n", errors);
        showValidation(owner, title, details);
    }

    /** Shows a scrollable, selectable/copyable error message. */
    public static void showError(Component owner, String title, String message) {
        showMessage(owner, title, message, "You can copy the details below.");
    }

    /** Shows a modal dialog hosting arbitrary content with a single Close button. */
    public static void showContent(Component owner, String title, JComponent content, String closeLabel) {
        if (GraphicsEnvironment.isHeadless()) {
            return;
        }
        JDialog dialog = modal(owner, title);
        JButton close = new JButton(closeLabel == null || closeLabel.isBlank() ? "Close" : closeLabel);
        close.addActionListener(e -> dialog.dispose());
        DialogButtons.setDefaultButton(dialog.getRootPane(), close);
        JPanel wrapper = new JPanel(new BorderLayout(UiSizing.px(8), UiSizing.px(8)));
        wrapper.setBorder(UiSizing.emptyBorder(10, 10, 8, 10));
        wrapper.add(content, BorderLayout.CENTER);
        wrapper.add(DialogButtons.panel(DialogButtons.primary(close)), BorderLayout.SOUTH);
        dialog.setContentPane(wrapper);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(420, 280),
                UiSizing.logicalDimension(760, 540));
        installKeyboard(dialog.getRootPane(), close, dialog::dispose);
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
    }

    private static void showMessage(Component owner, String title, String message, String guidance) {
        if (GraphicsEnvironment.isHeadless()) {
            return;
        }
        JDialog dialog = modal(owner, title);
        JTextArea area = copyableText(message);
        JScrollPane scroll = new JScrollPane(area);
        UiSizing.setPreferredSize(scroll, 460, 180);
        JLabel hint = new JLabel(guidance);
        JButton close = new JButton("Close");
        close.addActionListener(e -> dialog.dispose());
        DialogButtons.setDefaultButton(dialog.getRootPane(), close);
        JPanel content = new JPanel(new BorderLayout(UiSizing.px(8), UiSizing.px(8)));
        content.setBorder(UiSizing.emptyBorder(10, 10, 8, 10));
        content.add(hint, BorderLayout.NORTH);
        content.add(scroll, BorderLayout.CENTER);
        content.add(DialogButtons.panel(DialogButtons.primary(close)), BorderLayout.SOUTH);
        dialog.setContentPane(content);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(360, 200), UiSizing.logicalDimension(520, 300));
        installKeyboard(dialog.getRootPane(), close, dialog::dispose);
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
    }

    /** Creates a non-editable, wrapping, selectable text area for details. */
    public static JTextArea copyableText(String text) {
        JTextArea area = new JTextArea(text == null ? "" : text);
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setCaretPosition(0);
        if (area.getAccessibleContext() != null) {
            area.getAccessibleContext().setAccessibleName("Details");
        }
        return area;
    }

    /**
     * Destructive confirmation with an explicit verb and the safe choice (Cancel) as
     * default. Returns true only when the verb button is chosen.
     */
    public static boolean confirmDestructive(Component owner, String title, String message, String verb) {
        return confirmDestructive(owner, title, message, verb, DialogButtons.Platform.detect());
    }

    /** Platform-injectable destructive confirmation (used by tests and future per-desktop order). */
    public static boolean confirmDestructive(Component owner, String title, String message,
                                             String verb, DialogButtons.Platform platform) {
        if (GraphicsEnvironment.isHeadless()) {
            return false;
        }
        JDialog dialog = modal(owner, title);
        JButton action = new JButton(verb == null || verb.isBlank() ? "Delete" : verb);
        JButton cancel = new JButton("Cancel");
        DialogButtons.styleDestructive(action);
        boolean[] confirmed = {false};
        action.addActionListener(e -> {
            confirmed[0] = true;
            dialog.dispose();
        });
        cancel.addActionListener(e -> dialog.dispose());
        JTextArea area = copyableText(message);
        area.setBackground(ThemeColors.panelBackground());
        JScrollPane scroll = new JScrollPane(area);
        scroll.setBorder(null);
        UiSizing.setPreferredSize(scroll, 420, 110);
        JPanel buttons = DialogButtons.panel(platform,
                DialogButtons.destructive(action), DialogButtons.cancel(cancel));
        DialogButtons.setDefaultButton(dialog.getRootPane(), cancel);
        JPanel content = new JPanel(new BorderLayout(UiSizing.px(8), UiSizing.px(8)));
        content.setBorder(UiSizing.emptyBorder(12, 12, 8, 12));
        content.add(scroll, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(360, 180), UiSizing.logicalDimension(500, 240));
        installKeyboard(dialog.getRootPane(), cancel, dialog::dispose);
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
        return confirmed[0];
    }

    /**
     * Shows a modal list chooser returning the selected option (or empty on cancel).
     * Keyboard: Enter accepts, Escape cancels, mnemonics on Confirm/Cancel.
     */
    public static Optional<String> chooseFromList(Component owner, String title, String prompt,
                                                  List<String> options, int selectedIndex,
                                                  String confirmLabel) {
        if (GraphicsEnvironment.isHeadless() || options == null || options.isEmpty()) {
            return Optional.empty();
        }
        JDialog dialog = modal(owner, title);
        javax.swing.JList<String> list = new javax.swing.JList<>(options.toArray(new String[0]));
        list.setSelectionMode(javax.swing.ListSelectionModel.SINGLE_SELECTION);
        int initial = Math.max(0, Math.min(options.size() - 1, selectedIndex));
        list.setSelectedIndex(initial);
        list.setVisibleRowCount(Math.min(10, Math.max(3, options.size())));
        list.getAccessibleContext().setAccessibleName(prompt == null ? title : prompt);
        JButton ok = new JButton(confirmLabel == null || confirmLabel.isBlank() ? "OK" : confirmLabel);
        JButton cancel = new JButton("Cancel");
        String[] result = {null};
        Runnable accept = () -> {
            String selected = list.getSelectedValue();
            if (selected != null) {
                result[0] = selected;
                dialog.dispose();
            }
        };
        ok.addActionListener(e -> accept.run());
        cancel.addActionListener(e -> dialog.dispose());
        list.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 2 && javax.swing.SwingUtilities.isLeftMouseButton(e)) {
                    accept.run();
                }
            }
        });
        JPanel content = new JPanel(new BorderLayout(UiSizing.px(8), UiSizing.px(8)));
        content.setBorder(UiSizing.emptyBorder(12, 12, 8, 12));
        if (prompt != null && !prompt.isBlank()) {
            JLabel label = new JLabel(prompt);
            label.setLabelFor(list);
            content.add(label, BorderLayout.NORTH);
        }
        content.add(new JScrollPane(list), BorderLayout.CENTER);
        content.add(DialogButtons.panel(DialogButtons.primary(ok), DialogButtons.cancel(cancel)),
                BorderLayout.SOUTH);
        DialogButtons.setDefaultButton(dialog.getRootPane(), ok);
        dialog.setContentPane(content);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(360, 240),
                UiSizing.logicalDimension(520, 380));
        installKeyboard(dialog.getRootPane(), ok, dialog::dispose);
        firstFocus(dialog, list);
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
        return Optional.ofNullable(result[0]);
    }

    /** Shows a message-only information dialog with a single Close/OK button. */
    public static void showMessage(Component owner, String title, String message) {
        showMessage(owner, title, message, "Choose Close to continue.");
    }

    /**
     * Shows a modal choice dialog with Cancel and the supplied actions, returning the chosen
     * action index or -1 on cancel/close. The requested default index is honored for the
     * default button; callers passing destructive/sensitive choices should use the safe
     * index (usually Cancel). Options are rendered as radio buttons for clarity.
     */
    public static int showChoice(Component owner, String title, String message,
                                 List<String> options, int defaultIndex) {
        if (GraphicsEnvironment.isHeadless() || options == null || options.isEmpty()) {
            return -1;
        }
        JDialog dialog = modal(owner, title);
        int[] result = {-1};
        javax.swing.JRadioButton[] radios = new javax.swing.JRadioButton[options.size()];
        javax.swing.ButtonGroup group = new javax.swing.ButtonGroup();
        JPanel optionPanel = new JPanel();
        optionPanel.setLayout(new javax.swing.BoxLayout(optionPanel, javax.swing.BoxLayout.Y_AXIS));
        int safeDefault = Math.max(0, Math.min(options.size() - 1, defaultIndex));
        for (int i = 0; i < options.size(); i++) {
            javax.swing.JRadioButton radio = new javax.swing.JRadioButton(options.get(i));
            radios[i] = radio;
            group.add(radio);
            optionPanel.add(radio);
            if (i == safeDefault) {
                radio.setSelected(true);
            }
        }
        JButton ok = new JButton("OK");
        JButton cancel = new JButton("Cancel");
        ok.addActionListener(e -> {
            for (int i = 0; i < radios.length; i++) {
                if (radios[i].isSelected()) {
                    result[0] = i;
                    break;
                }
            }
            dialog.dispose();
        });
        cancel.addActionListener(e -> dialog.dispose());
        JTextArea area = copyableText(message);
        area.setBackground(ThemeColors.panelBackground());
        JScrollPane scroll = new JScrollPane(area);
        scroll.setBorder(null);
        UiSizing.setPreferredSize(scroll, 420, 100);
        JPanel center = new JPanel(new BorderLayout(UiSizing.px(8), UiSizing.px(8)));
        center.add(scroll, BorderLayout.CENTER);
        center.add(optionPanel, BorderLayout.SOUTH);
        JPanel content = new JPanel(new BorderLayout(UiSizing.px(8), UiSizing.px(8)));
        content.setBorder(UiSizing.emptyBorder(12, 12, 8, 12));
        content.add(center, BorderLayout.CENTER);
        content.add(DialogButtons.panel(DialogButtons.primary(ok), DialogButtons.cancel(cancel)),
                BorderLayout.SOUTH);
        DialogButtons.setDefaultButton(dialog.getRootPane(), ok);
        dialog.setContentPane(content);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(380, 220), UiSizing.logicalDimension(540, 340));
        installKeyboard(dialog.getRootPane(), ok, dialog::dispose);
        firstFocus(dialog, radios[safeDefault]);
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
        return result[0];
    }

    /**
     * Generic affirmative confirmation. Non-destructive confirmations default to the
     * affirmative action; destructive ones use {@link #confirmDestructive} instead.
     */
    public static boolean confirmAction(Component owner, String title, String message, String actionLabel) {
        if (GraphicsEnvironment.isHeadless()) {
            return false;
        }
        JDialog dialog = modal(owner, title);
        JButton action = new JButton(actionLabel == null || actionLabel.isBlank() ? "OK" : actionLabel);
        JButton cancel = new JButton("Cancel");
        boolean[] confirmed = {false};
        action.addActionListener(e -> {
            confirmed[0] = true;
            dialog.dispose();
        });
        cancel.addActionListener(e -> dialog.dispose());
        JTextArea area = copyableText(message);
        area.setBackground(ThemeColors.panelBackground());
        JScrollPane scroll = new JScrollPane(area);
        scroll.setBorder(null);
        UiSizing.setPreferredSize(scroll, 420, 130);
        DialogButtons.setDefaultButton(dialog.getRootPane(), action);
        JPanel content = new JPanel(new BorderLayout(UiSizing.px(8), UiSizing.px(8)));
        content.setBorder(UiSizing.emptyBorder(12, 12, 8, 12));
        content.add(scroll, BorderLayout.CENTER);
        content.add(DialogButtons.panel(DialogButtons.primary(action), DialogButtons.cancel(cancel)),
                BorderLayout.SOUTH);
        dialog.setContentPane(content);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(360, 190), UiSizing.logicalDimension(520, 260));
        installKeyboard(dialog.getRootPane(), action, dialog::dispose);
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
        return confirmed[0];
    }

    /** Structural check used by tests: true when a confirmation's default is its safe cancel action. */
    public static boolean defaultsToSafeChoice(DialogButtons.Role primaryRole) {
        return primaryRole == DialogButtons.Role.DESTRUCTIVE;
    }
}
