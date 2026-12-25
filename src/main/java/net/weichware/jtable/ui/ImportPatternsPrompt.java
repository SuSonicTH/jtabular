package net.weichware.jtable.ui;

import net.weichware.jtable.io.FilenamePatterns;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.GridLayout;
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
        JTextArea area = new JTextArea(String.join("\n", initialPatterns == null ? List.of() : initialPatterns),
                4, 36);
        area.setLineWrap(false);
        JLabel hint = new JLabel("Optional, one glob per line (* and ?). Matches the filename only.");
        JPanel panel = new JPanel(new BorderLayout(0, 6));
        JPanel top = new JPanel(new GridLayout(0, 1, 0, 4));
        top.add(new JLabel("Suggest this specification when the filename matches:"));
        top.add(hint);
        panel.add(top, BorderLayout.NORTH);
        panel.add(new JScrollPane(area), BorderLayout.CENTER);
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
            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
            buttons.setBorder(BorderFactory.createEmptyBorder(6, 0, 0, 0));
            buttons.add(useCurrent);
            panel.add(buttons, BorderLayout.SOUTH);
        }
        while (true) {
            int choice = JOptionPane.showConfirmDialog(parent, panel, "Filename patterns",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            if (choice != JOptionPane.OK_OPTION) {
                return Optional.empty();
            }
            List<String> raw = new ArrayList<>();
            for (String line : area.getText().split("\\R")) {
                if (!line.isBlank()) {
                    raw.add(line);
                }
            }
            try {
                return Optional.of(FilenamePatterns.normalize(raw));
            } catch (IllegalArgumentException e) {
                JOptionPane.showMessageDialog(parent, e.getMessage(), "Invalid filename pattern",
                        JOptionPane.WARNING_MESSAGE);
            }
        }
    }
}
