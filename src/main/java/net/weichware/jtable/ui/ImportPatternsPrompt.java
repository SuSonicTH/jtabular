package net.weichware.jtable.ui;

import net.weichware.jtable.io.FilenamePatterns;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import java.awt.BorderLayout;
import java.awt.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Shared editor for the optional filename-pattern list of an import specification. */
public final class ImportPatternsPrompt {

    private ImportPatternsPrompt() {
    }

    /**
     * Prompts for zero or more filename glob patterns. Returns empty on cancel, otherwise a
     * validated, deduplicated pattern list (which may itself be empty).
     */
    public static Optional<List<String>> prompt(Component parent, List<String> initialPatterns,
                                               String currentFilename) {
        if (java.awt.GraphicsEnvironment.isHeadless()) {
            return Optional.empty();
        }
        JDialog dialog = Dialogs.modal(parent, "Filename Patterns");
        JTextArea area = new JTextArea(String.join("\n", initialPatterns == null ? List.of() : initialPatterns),
                4, 36);
        area.setLineWrap(false);
        javax.swing.JScrollPane scroll = new JScrollPane(area);
        UiSizing.setPreferredSize(scroll, 420, 110);
        JLabel hint = new JLabel("Optional, one glob per line (* and ?). Matches the filename only.");
        hint.setForeground(ThemeColors.mutedForeground());
        FormLayout form = new FormLayout();
        form.setBorder(UiSizing.emptyBorder(10, 10, 4, 10));
        form.addFullRow(new JLabel("Suggest this specification when the filename matches:"));
        form.addFullRow(hint);
        form.addRow("patterns", "Filename patterns:", scroll, null);
        if (currentFilename != null && !currentFilename.isBlank()) {
            JButton useCurrent = new JButton("Add current filename");
            useCurrent.addActionListener(event -> {
                String existing = area.getText().trim();
                if (!existing.isEmpty()) {
                    area.setText(existing + "\n" + currentFilename);
                } else {
                    area.setText(currentFilename);
                }
                area.requestFocusInWindow();
            });
            form.addFullRow(useCurrent);
        }
        JButton ok = new JButton("OK");
        JButton cancel = new JButton("Cancel");
        Optional<List<String>>[] result = new Optional[]{Optional.empty()};
        ok.addActionListener(event -> {
            form.clearErrors();
            List<String> raw = new ArrayList<>();
            for (String line : area.getText().split("\\R")) {
                if (!line.isBlank()) {
                    raw.add(line);
                }
            }
            try {
                result[0] = Optional.of(FilenamePatterns.normalize(raw));
                dialog.dispose();
            } catch (IllegalArgumentException e) {
                form.setFieldError("patterns", e.getMessage());
                form.focusFirstInvalid();
            }
        });
        cancel.addActionListener(event -> dialog.dispose());
        JPanel content = new JPanel(new BorderLayout());
        content.add(form, BorderLayout.CENTER);
        content.add(DialogButtons.panel(DialogButtons.primary(ok), DialogButtons.cancel(cancel)),
                BorderLayout.SOUTH);
        dialog.setContentPane(content);
        DialogButtons.setDefaultButton(dialog.getRootPane(), ok);
        Dialogs.installKeyboard(dialog.getRootPane(), ok, dialog::dispose);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(420, 280),
                UiSizing.logicalDimension(580, 400));
        Dialogs.firstFocus(dialog, area);
        dialog.setLocationRelativeTo(parent);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
        return result[0];
    }
}
