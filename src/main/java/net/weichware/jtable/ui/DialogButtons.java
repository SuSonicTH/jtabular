package net.weichware.jtable.ui;

import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JRootPane;
import javax.swing.KeyStroke;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Shared factory for dialog button rows. Ordering follows the host operating system:
 * macOS places Cancel before the primary action while Windows/Linux place the primary
 * action first and Cancel rightmost. The platform is injectable for tests.
 */
public final class DialogButtons {

    /** Host platform family used to decide button order. */
    public enum Platform {
        MAC, WINDOWS, LINUX;

        /** Detects the host platform from {@code os.name}. */
        public static Platform detect() {
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            if (os.contains("mac") || os.contains("darwin")) {
                return MAC;
            }
            if (os.contains("win")) {
                return WINDOWS;
            }
            return LINUX;
        }
    }

    /** Semantic role used for ordering, default selection and styling. */
    public enum Role {
        PRIMARY, SECONDARY, DESTRUCTIVE, CANCEL
    }

    /** One button and its semantic role. */
    public record ButtonSpec(AbstractButton button, Role role) {
        public ButtonSpec {
            if (button == null) {
                throw new IllegalArgumentException("button must not be null");
            }
            if (role == null) {
                role = Role.SECONDARY;
            }
        }
    }

    private DialogButtons() {
    }

    public static ButtonSpec primary(AbstractButton button) {
        return new ButtonSpec(button, Role.PRIMARY);
    }

    public static ButtonSpec secondary(AbstractButton button) {
        return new ButtonSpec(button, Role.SECONDARY);
    }

    public static ButtonSpec destructive(AbstractButton button) {
        styleDestructive(button);
        return new ButtonSpec(button, Role.DESTRUCTIVE);
    }

    public static ButtonSpec cancel(AbstractButton button) {
        return new ButtonSpec(button, Role.CANCEL);
    }

    /** Returns the buttons in platform-appropriate visual order (left to right). */
    public static List<ButtonSpec> order(Platform platform, List<ButtonSpec> specs) {
        List<ButtonSpec> actions = new ArrayList<>();
        List<ButtonSpec> middle = new ArrayList<>();
        List<ButtonSpec> cancels = new ArrayList<>();
        for (ButtonSpec spec : specs) {
            if (spec.role() == Role.PRIMARY || spec.role() == Role.DESTRUCTIVE) {
                actions.add(spec);
            } else if (spec.role() == Role.CANCEL) {
                cancels.add(spec);
            } else {
                middle.add(spec);
            }
        }
        List<ButtonSpec> result = new ArrayList<>(specs.size());
        if (platform == Platform.MAC) {
            result.addAll(middle);
            result.addAll(cancels);
            result.addAll(actions);
        } else {
            result.addAll(actions);
            result.addAll(middle);
            result.addAll(cancels);
        }
        return result;
    }

    /** Builds a right-aligned button row for the current platform. */
    public static JPanel panel(ButtonSpec... specs) {
        return panel(Platform.detect(), specs);
    }

    /** Builds a right-aligned button row for an explicit platform. */
    public static JPanel panel(Platform platform, ButtonSpec... specs) {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.RIGHT, UiSizing.px(8), UiSizing.px(4)));
        List<ButtonSpec> ordered = order(platform == null ? Platform.detect() : platform, List.of(specs));
        List<AbstractButton> buttons = new ArrayList<>(ordered.size());
        for (ButtonSpec spec : ordered) {
            buttons.add(spec.button());
        }
        assignUniqueMnemonics(buttons);
        for (ButtonSpec spec : ordered) {
            panel.add(spec.button());
        }
        return panel;
    }

    /** True when the platform expects the primary action at the right edge. */
    public static boolean primaryRightmost(Platform platform) {
        return (platform == null ? Platform.detect() : platform) == Platform.MAC;
    }

    /** Marks a button as destructive and applies a theme-aware warning/error foreground. */
    public static void styleDestructive(AbstractButton button) {
        if (button == null) {
            return;
        }
        button.putClientProperty("DialogButtons.destructive", Boolean.TRUE);
        button.setForeground(ThemeColors.errorForeground());
    }

    /** Installs the dialog's default button (a button or {@code null}). */
    public static void setDefaultButton(JRootPane root, AbstractButton button) {
        if (root == null) {
            return;
        }
        if (button instanceof JButton jButton) {
            root.setDefaultButton(jButton);
        } else if (button != null) {
            root.setDefaultButton(null);
            button.putClientProperty("DialogButtons.default", Boolean.TRUE);
        }
    }

    /**
     * Assigns unique mnemonics to buttons that do not have one yet and resolves duplicates.
     * Explicit, non-duplicate mnemonics are preserved.
     */
    public static Set<Integer> assignUniqueMnemonics(AbstractButton... buttons) {
        return assignUniqueMnemonics(List.of(buttons));
    }

    public static Set<Integer> assignUniqueMnemonics(List<? extends AbstractButton> buttons) {
        Set<Integer> used = new HashSet<>();
        List<AbstractButton> missing = new ArrayList<>();
        for (AbstractButton button : buttons) {
            if (button == null) {
                continue;
            }
            int mnemonic = button.getMnemonic();
            if (mnemonic != 0 && used.add(mnemonic)) {
                continue;
            }
            if (mnemonic != 0) {
                button.setMnemonic(0);
            }
            missing.add(button);
        }
        MnemonicAllocator allocator = new MnemonicAllocator(used);
        for (AbstractButton button : missing) {
            int allocated = allocator.allocate(button.getText());
            if (allocated != 0) {
                button.setMnemonic(allocated);
            }
        }
        return used;
    }

    /**
     * Allocates unique mnemonics within one dialog from button/label text. Explicit
     * mnemonics can be reserved with {@link #reserve(int)}.
     */
    public static final class MnemonicAllocator {
        private final Set<Integer> used = new HashSet<>();

        public MnemonicAllocator() {
        }

        public MnemonicAllocator(Set<Integer> used) {
            if (used != null) {
                this.used.addAll(used);
            }
        }

        public boolean reserve(int keyCode) {
            return keyCode != 0 && used.add(keyCode);
        }

        public boolean isUsed(int keyCode) {
            return used.contains(keyCode);
        }

        public int allocate(String text) {
            return allocate(text, 0);
        }

        public int allocate(String text, int preferredKeyCode) {
            if (preferredKeyCode != 0 && used.add(preferredKeyCode)) {
                return preferredKeyCode;
            }
            if (text == null) {
                return 0;
            }
            String plain = text.replace("&", "").replace("…", "").trim().toUpperCase(Locale.ROOT);
            for (int i = 0; i < plain.length(); i++) {
                char c = plain.charAt(i);
                if (c < 'A' || c > 'Z') {
                    continue;
                }
                int keyCode = java.awt.event.KeyEvent.getExtendedKeyCodeForChar(c);
                if (used.add(keyCode)) {
                    return keyCode;
                }
            }
            for (int keyCode = java.awt.event.KeyEvent.VK_A;
                 keyCode <= java.awt.event.KeyEvent.VK_Z; keyCode++) {
                if (used.add(keyCode)) {
                    return keyCode;
                }
            }
            return 0;
        }

        /** Assigns an unused mnemonic to the component's text if not already set. */
        public void assign(AbstractButton component) {
            if (component == null) {
                return;
            }
            int existing = component.getMnemonic();
            if (existing != 0 && used.add(existing)) {
                return;
            }
            int allocated = allocate(component.getText());
            if (allocated != 0) {
                component.setMnemonic(allocated);
            }
        }

        /** Assigns an unused mnemonic to a label and sets its label-for target. */
        public void assign(javax.swing.JLabel label, JComponent target) {
            if (label == null) {
                return;
            }
            if (target != null) {
                label.setLabelFor(target);
                if (target.getAccessibleContext() != null
                        && target.getAccessibleContext().getAccessibleName() == null) {
                    target.getAccessibleContext().setAccessibleName(stripAmp(label.getText()));
                }
            }
            int existing = label.getDisplayedMnemonic();
            if (existing != 0 && used.add(existing)) {
                return;
            }
            int allocated = allocate(label.getText());
            if (allocated != 0) {
                label.setDisplayedMnemonic(allocated);
                label.setDisplayedMnemonicIndex(firstMnemonicIndex(label.getText(), allocated));
            }
        }

        private static int firstMnemonicIndex(String text, int keyCode) {
            if (text == null) {
                return -1;
            }
            String upper = text.replace("&", "").toUpperCase(Locale.ROOT);
            char c = (char) keyCode;
            int index = upper.indexOf(c);
            return index;
        }

        private static String stripAmp(String text) {
            return text == null ? null : text.replace("&", "");
        }
    }

    /** Registers a component-level mnemonic binding without requiring a button. */
    public static void bindMnemonic(JComponent target, int keyCode, Runnable action) {
        if (target == null || keyCode == 0 || action == null) {
            return;
        }
        KeyStroke stroke = KeyStroke.getKeyStroke(keyCode, java.awt.event.InputEvent.ALT_DOWN_MASK);
        String key = "mnemonic." + keyCode;
        target.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(stroke, key);
        target.getActionMap().put(key, new javax.swing.AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                action.run();
            }
        });
    }
}
