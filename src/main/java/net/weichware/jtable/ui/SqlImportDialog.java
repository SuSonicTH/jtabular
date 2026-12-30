package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.io.SqlImportService;
import net.weichware.jtable.query.SqlStatementSplitter;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * SQL script import dialog. Executes the script in the working copy, shows statement
 * progress/cancel, and on failure reports the partial execution state. Save remains
 * disabled after partial-state failures until the user continues, discards, or reopens.
 */
public final class SqlImportDialog {

    private SqlImportDialog() {
    }

    public static void show(Component parent, AppContext context, Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            Dialogs.showError(parent, "SQL Import", "SQL script file not found: " + file);
            return;
        }
        String previewText = SqlImportService.readScriptPreview(file, 8000);
        boolean truncated = false;
        try {
            truncated = Files.size(file) > 8000;
        } catch (IOException ignored) {
            // preview is best effort
        }
        JDialog dialog = Dialogs.modal(parent, "Import SQL Script");
        dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);

        JLabel header = new JLabel("<html>Execute \"" + file.getFileName() + "\" in the working copy? The full script "
                + "is split and executed in order on a background thread.</html>");
        JLabel policy = new JLabel("<html>SQL scripts may create or modify tables. DML is rolled back on error, "
                + "but H2 DDL commits implicitly; a failure after earlier statements can leave partial changes. "
                + "The original project file is never modified until Save.</html>");
        JTextArea preview = new JTextArea(truncated ? previewText + "\n…" : previewText);
        preview.setEditable(false);
        preview.setLineWrap(false);
        UiSizing.setMonospacedFont(preview, 12);
        JScrollPane scroll = new JScrollPane(preview);
        scroll.setBorder(BorderFactory.createTitledBorder("Script preview"));

        JProgressBar progressBar = new JProgressBar();
        progressBar.setStringPainted(true);
        progressBar.setString("Ready");
        JButton importButton = new JButton("Import");
        JButton cancelButton = new JButton("Cancel");
        JPanel buttons = DialogButtons.panel(
                DialogButtons.primary(importButton), DialogButtons.cancel(cancelButton));
        JPanel south = new JPanel(new BorderLayout(UiSizing.px(8), UiSizing.px(4)));
        south.setBorder(UiSizing.emptyBorder(6, 8, 8, 8));
        south.add(progressBar, BorderLayout.CENTER);
        south.add(buttons, BorderLayout.EAST);

        JPanel north = new JPanel(new BorderLayout(0, 4));
        north.setBorder(UiSizing.emptyBorder(8, 8, 4, 8));
        north.add(header, BorderLayout.NORTH);
        north.add(policy, BorderLayout.SOUTH);

        dialog.getContentPane().setLayout(new BorderLayout());
        dialog.getContentPane().add(north, BorderLayout.NORTH);
        dialog.getContentPane().add(scroll, BorderLayout.CENTER);
        dialog.getContentPane().add(south, BorderLayout.SOUTH);

        AtomicBoolean cancelled = new AtomicBoolean();
        boolean[] importing = {false};
        importButton.addActionListener(e -> {
            importing[0] = true;
            cancelled.set(false);
            importButton.setEnabled(false);
            cancelButton.setText("Cancel Import");
            progressBar.setIndeterminate(true);
            progressBar.setString("Importing…");
            context.importSqlAsync(file, cancelled::get, rows -> {
                progressBar.setString(rows + " statement(s) executed");
            }, result -> {
                importing[0] = false;
                if (result.success()) {
                    dialog.dispose();
                    return;
                }
                progressBar.setIndeterminate(false);
                progressBar.setString("Failed at statement " + result.failedNumber());
                importButton.setEnabled(true);
                cancelButton.setText("Cancel");
                String detail = result.errorMessage() == null ? "Unknown error" : result.errorMessage();
                String message = "SQL import failed at statement " + result.failedNumber()
                        + " (offset " + result.failedOffset() + "):\n" + detail
                        + "\n\nExecuted statements: " + result.executedCount()
                        + (result.partialState()
                        ? "\nThe working copy may contain partial changes. Save is disabled until you choose:"
                        : "\nNo earlier statements were executed, so the workspace was not changed.");
                if (!result.partialState()) {
                    Dialogs.showError(dialog, "SQL Import Failed", message);
                    return;
                }
                Path original = context.workspace().targetFile().orElse(null);
                boolean canReopen = original != null && Files.isRegularFile(original);
                List<String> options = canReopen
                        ? List.of("Close (keep Save disabled)", "Continue with Partial Import",
                        "Discard Project", "Reopen Original File")
                        : List.of("Close (keep Save disabled)", "Continue with Partial Import",
                        "Discard Project");
                int choice = Dialogs.showChoice(dialog, "SQL Import Partial State", message, options, 0);
                if (choice == 1) {
                    context.resolveSqlImportPartialState();
                    Dialogs.showMessage(dialog, "SQL Import", "Partial import kept in the working copy. "
                            + "Saving is enabled again.");
                    dialog.dispose();
                } else if (choice == 2) {
                    dialog.dispose();
                    context.newProjectAsync(null,
                            error -> context.showNonModalError("Could not create project", error));
                } else if (canReopen && choice == 3) {
                    dialog.dispose();
                    context.openProjectAsync(original, null,
                            error -> context.showNonModalError("Could not reopen original file", error));
                } else {
                    // Keep Save disabled until the user resolves the partial state from a later prompt.
                    dialog.dispose();
                }
            }, error -> {
                importing[0] = false;
                progressBar.setIndeterminate(false);
                progressBar.setString("Import failed");
                importButton.setEnabled(true);
                cancelButton.setText("Cancel");
                Dialogs.showError(dialog, "SQL Import Failed", error);
            });
        });
        cancelButton.addActionListener(e -> {
            if (importing[0]) {
                cancelled.set(true);
                cancelButton.setEnabled(false);
                progressBar.setString("Cancelling…");
            } else {
                dialog.dispose();
            }
        });
        dialog.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosing(java.awt.event.WindowEvent e) {
                if (importing[0]) {
                    cancelled.set(true);
                    progressBar.setString("Cancelling…");
                } else {
                    dialog.dispose();
                }
            }
        });

        DialogButtons.setDefaultButton(dialog.getRootPane(), importButton);
        Runnable escapeOrClose = () -> {
            if (importing[0]) {
                cancelled.set(true);
                cancelButton.setEnabled(false);
                progressBar.setString("Cancelling…");
            } else {
                dialog.dispose();
            }
        };
        Dialogs.installKeyboard(dialog.getRootPane(), importButton, escapeOrClose,
                Dialogs.KeyboardOptions.defaults());
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(560, 400),
                UiSizing.logicalDimension(780, 560));
        Dialogs.firstFocus(dialog, importButton);
        dialog.setLocationRelativeTo(parent);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
    }
}
