package net.weichware.jtable.query;

import net.weichware.jtable.app.AppContext;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rsyntaxtextarea.SyntaxConstants;

import net.weichware.jtable.ui.ThemeColors;
import net.weichware.jtable.ui.UiSizing;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

/**
 * Bottom SQL console dock: monospace editor, Run / Run Selection / Cancel / Clear,
 * history dropdown with Clear History, transaction-safe stop-on-first-error execution
 * status (statement numbers/offsets, update counts, row counts, timing).
 */
public final class SqlConsolePanel extends JPanel {

    /** Host callback executing SQL on the workspace long-op executor; callbacks arrive on EDT. */
    @FunctionalInterface
    public interface Executor {
        void execute(String sql, BooleanSupplier cancelled, LongConsumer rowsProgress,
                     Consumer<SqlExecutionService.ExecutionResult> onResult, Consumer<String> onError);
    }

    private record HistoryItem(String sql, String label) {
        @Override
        public String toString() {
            return label;
        }
    }

    private final AppContext context;
    private final Executor executor;
    private final RSyntaxTextArea editor = new RSyntaxTextArea(8, 80);
    private final JButton runButton = new JButton("Run");
    private final JButton runSelectionButton = new JButton("Run Selection");
    private final JButton cancelButton = new JButton("Cancel");
    private final JButton clearButton = new JButton("Clear");
    private final JButton clearHistoryButton = new JButton("Clear History");
    private final JButton closeButton = new JButton("×");
    private final JComboBox<HistoryItem> historyCombo = new JComboBox<>();
    private final JLabel statusLabel = new JLabel("Ready");
    private final JTextArea errorArea = new JTextArea();
    private final JScrollPane errorScroll = new JScrollPane(errorArea);
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private boolean historyLoaded;
    private Runnable closeAction = () -> {
    };

    public SqlConsolePanel(AppContext context, Executor executor) {
        super(new BorderLayout());
        this.context = context;
        this.executor = executor;
        setName("sqlConsole");
        setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, javax.swing.UIManager.getColor("Component.borderColor")));

        UiSizing.setMonospacedFont(editor, 12);
        editor.setSyntaxEditingStyle(SyntaxConstants.SYNTAX_STYLE_SQL);
        editor.setLineWrap(false);
        editor.setTabsEmulated(true);
        editor.setTabSize(4);
        editor.setHighlightCurrentLine(false);
        editor.setToolTipText("SQL script (Ctrl+Enter run all, Ctrl+Shift+Enter run selection)");
        refreshEditorTheme();

        JPanel toolbar = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        toolbar.add(runButton);
        toolbar.add(runSelectionButton);
        toolbar.add(cancelButton);
        toolbar.add(clearButton);
        toolbar.add(new JLabel("History:"));
        historyCombo.setPrototypeDisplayValue(new HistoryItem("", "(history)"));
        Dimension historySize = historyCombo.getPreferredSize();
        UiSizing.setPreferredSize(historyCombo,
                UiSizing.logicalPixels(historySize.width * 3),
                UiSizing.logicalPixels(historySize.height));
        historyCombo.setMaximumRowCount(12);
        toolbar.add(historyCombo);
        toolbar.add(clearHistoryButton);

        JLabel titleLabel = new JLabel("SQL Console");
        titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD));
        closeButton.setToolTipText("Hide SQL Console");
        closeButton.setFocusable(true);
        if (closeButton.getAccessibleContext() != null) {
            closeButton.getAccessibleContext().setAccessibleName("Hide SQL Console");
        }
        closeButton.setBorder(UiSizing.emptyBorder(0, 4, 0, 4));
        closeButton.setContentAreaFilled(false);
        closeButton.setOpaque(false);
        UiSizing.setMargin(closeButton, 0, 0, 0, 0);
        closeButton.addActionListener(e -> closeAction.run());
        JPanel header = new JPanel(new BorderLayout());
        header.setBorder(UiSizing.emptyBorder(2, 6, 0, 4));
        header.add(titleLabel, BorderLayout.CENTER);
        header.add(closeButton, BorderLayout.EAST);

        errorArea.setEditable(false);
        errorArea.setLineWrap(true);
        errorArea.setWrapStyleWord(true);
        errorArea.setForeground(ThemeColors.errorForeground());
        errorArea.setOpaque(false);
        errorArea.setBorder(UiSizing.emptyBorder(2, 6, 2, 6));
        errorArea.getAccessibleContext().setAccessibleName("SQL error details");
        errorScroll.setBorder(null);
        errorScroll.setVisible(false);
        UiSizing.setPreferredSize(errorScroll, 500, 72);

        JPanel statusArea = new JPanel(new BorderLayout());
        statusLabel.setBorder(UiSizing.emptyBorder(2, 6, 2, 6));
        statusArea.add(statusLabel, BorderLayout.NORTH);
        statusArea.add(errorScroll, BorderLayout.CENTER);

        JPanel north = new JPanel(new BorderLayout());
        north.add(header, BorderLayout.NORTH);
        north.add(toolbar, BorderLayout.CENTER);
        north.add(statusArea, BorderLayout.SOUTH);

        add(north, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(editor);
        UiSizing.setPreferredSize(scroll, 600, 170);
        add(scroll, BorderLayout.CENTER);

        runButton.setToolTipText("Execute all statements (Ctrl+Enter)");
        runSelectionButton.setToolTipText("Execute selected text, or all when nothing is selected (Ctrl+Shift+Enter)");
        cancelButton.setEnabled(false);
        clearButton.addActionListener(e -> editor.setText(""));
        cancelButton.addActionListener(e -> {
            if (running.get()) {
                cancelled.set(true);
                statusLabel.setText("Cancelling…");
            }
        });
        runButton.addActionListener(e -> runText(editor.getText()));
        runSelectionButton.addActionListener(e -> runSelection());
        clearHistoryButton.addActionListener(e -> {
            SqlHistory.clear(context.settingsStore());
            historyCombo.setModel(new DefaultComboBoxModel<>());
            statusLabel.setText("SQL history cleared");
        });
        historyCombo.addActionListener(e -> {
            if (historyCombo.getSelectedItem() instanceof HistoryItem item && !item.sql().isBlank()) {
                editor.setText(item.sql());
                editor.setCaretPosition(0);
            }
        });

        installShortcuts();
        updateButtons();
    }

    /** Callback invoked when the panel's close button is clicked. */
    public void setCloseAction(Runnable closeAction) {
        this.closeAction = closeAction == null ? () -> {
        } : closeAction;
    }

    /**
     * History is read lazily so the hidden SQL dock does not hit settings storage during startup
     * (and a visible dock does not delay showing the main window).
     */
    @Override
    public void setVisible(boolean visible) {
        super.setVisible(visible);
        if (visible && !historyLoaded) {
            SwingUtilities.invokeLater(this::ensureHistoryLoaded);
        }
    }

    private void ensureHistoryLoaded() {
        if (!historyLoaded && isVisible()) {
            reloadHistory();
        }
    }

    private void installShortcuts() {
        int menuMask;
        try {
            menuMask = java.awt.Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
        } catch (RuntimeException e) {
            menuMask = java.awt.event.InputEvent.CTRL_DOWN_MASK;
        }
        javax.swing.InputMap input = editor.getInputMap(JComponent.WHEN_FOCUSED);
        javax.swing.ActionMap actions = editor.getActionMap();
        input.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, menuMask), "jtabSqlRunAll");
        actions.put("jtabSqlRunAll", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                runText(editor.getText());
            }
        });
        input.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, menuMask | java.awt.event.InputEvent.SHIFT_DOWN_MASK),
                "jtabSqlRunSelection");
        actions.put("jtabSqlRunSelection", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                runSelection();
            }
        });
    }

    private void runSelection() {
        runText(textForRunSelection(editor.getSelectedText(), editor.getText()));
    }

    /** Run Selection uses only selected text when a selection exists (even whitespace-only). */
    static String textForRunSelection(String selectedText, String editorText) {
        return selectedText == null ? (editorText == null ? "" : editorText) : selectedText;
    }

    private void runText(String sql) {
        if (running.get() || context.isLifecycleBusy()) {
            if (context.isLifecycleBusy()) {
                statusLabel.setText("Another project operation is in progress");
            }
            return;
        }
        if (sql == null || sql.isBlank()) {
            statusLabel.setText("Nothing to execute");
            return;
        }
        cancelled.set(false);
        running.set(true);
        updateButtons();
        clearErrorDisplay();
        statusLabel.setText("Executing…");
        editor.requestFocusInWindow();
        executor.execute(sql, cancelled::get, rows -> SwingUtilities.invokeLater(() ->
                statusLabel.setText("Materializing result… " + rows + " row(s)")),
                result -> {
                    running.set(false);
                    updateButtons();
                    String status = formatStatus(result);
                    statusLabel.setText(status);
                    statusLabel.setToolTipText(formatDetailedStatus(result));
                    if (!result.success() && !result.empty()) {
                        showErrorDetails(status);
                    } else {
                        clearErrorDisplay();
                    }
                    reloadHistory();
                }, error -> {
                    running.set(false);
                    updateButtons();
                    statusLabel.setText("Error — see details in the SQL console");
                    statusLabel.setToolTipText(error);
                    showErrorDetails(error == null ? "SQL execution failed" : error);
                    updateButtons();
                });
    }

    private void updateButtons() {
        boolean isRunning = running.get();
        runButton.setEnabled(!isRunning && !context.isLifecycleBusy());
        runSelectionButton.setEnabled(!isRunning && !context.isLifecycleBusy());
        cancelButton.setEnabled(isRunning);
        clearButton.setEnabled(!isRunning);
        clearHistoryButton.setEnabled(!isRunning);
        historyCombo.setEnabled(!isRunning);
    }

    private void showErrorDetails(String error) {
        String text = error == null ? "" : error;
        errorArea.setText(text);
        errorArea.setCaretPosition(0);
        errorScroll.setVisible(true);
        int lineHeight = errorArea.getFontMetrics(errorArea.getFont()).getHeight();
        int rows = Math.max(2, Math.min(6, text.lines().count() > 0
                ? (int) text.lines().count() + text.length() / 90 : 2));
        UiSizing.setPreferredSize(errorScroll, 500, Math.max(44, rows * Math.max(12, lineHeight / Math.max(1, UiSizing.px(1))) + 10));
        errorScroll.revalidate();
        revalidate();
    }

    private void clearErrorDisplay() {
        if (errorScroll.isVisible()) {
            errorScroll.setVisible(false);
            errorArea.setText("");
            revalidate();
        }
    }

    /** Called by the main window when lifecycle busy state changes. */
    public void refreshEnabledState() {
        updateButtons();
    }

    /** Reapplies the SQL editor theme after the application light/dark theme switches. */
    public void refreshEditorTheme() {
        SqlEditorTheme.apply(editor);
        errorArea.setForeground(ThemeColors.errorForeground());
        errorArea.repaint();
    }

    private void reloadHistory() {
        historyLoaded = true;
        List<HistoryItem> items = new ArrayList<>();
        for (String sql : SqlHistory.load(context.settingsStore())) {
            items.add(new HistoryItem(sql, summarizeHistory(sql)));
        }
        historyCombo.setModel(new DefaultComboBoxModel<>(items.toArray(new HistoryItem[0])));
        historyCombo.setSelectedIndex(-1);
    }

    static String summarizeHistory(String sql) {
        if (sql == null) {
            return "";
        }
        String firstLine = sql.lines().findFirst().orElse("").strip();
        if (firstLine.length() > 90) {
            firstLine = firstLine.substring(0, 89) + "…";
        }
        return firstLine.isEmpty() ? "(whitespace)" : firstLine;
    }

    /** One-line status with timing/error for the console status label. */
    public static String formatStatus(SqlExecutionService.ExecutionResult result) {
        if (result == null) {
            return "Ready";
        }
        if (result.empty()) {
            return "No SQL statements to execute";
        }
        if (!result.success()) {
            String error = result.errorMessage() == null ? "SQL error" : result.errorMessage();
            if (result.failedStatementNumber() > 0 && !error.startsWith("Statement ")) {
                error = "Error at statement " + result.failedStatementNumber() + " (offset "
                        + result.failedOffset() + "): " + error;
            }
            return error + " (" + result.totalMillis() + " ms)";
        }
        int statements = result.outcomes().size();
        int results = result.results().size();
        StringBuilder sb = new StringBuilder("Executed ").append(statements).append(" statement")
                .append(statements == 1 ? "" : "s");
        if (results > 0) {
            sb.append(", ").append(results).append(" result").append(results == 1 ? "" : "s");
        }
        sb.append(" in ").append(result.totalMillis()).append(" ms");
        StringBuilder details = new StringBuilder();
        for (int i = 0; i < result.outcomes().size(); i++) {
            SqlExecutionService.StatementOutcome outcome = result.outcomes().get(i);
            if (details.length() > 0) {
                details.append("; ");
            }
            details.append("S").append(outcome.statementNumber()).append(": ").append(switch (outcome.kind()) {
                case RESULT -> outcome.resultRows() + " row(s) result";
                case UPDATE -> outcome.updateCount() + " row(s) affected";
                case OK -> "OK";
                case ERROR -> "error";
                case CANCELLED -> "cancelled";
            });
        }
        if (details.length() > 0) {
            sb.append(" — ").append(details);
        }
        return sb.toString();
    }

    public static String formatDetailedStatus(SqlExecutionService.ExecutionResult result) {
        if (result == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder("<html>");
        for (SqlExecutionService.StatementOutcome outcome : result.outcomes()) {
            sb.append("<b>Statement ").append(outcome.statementNumber()).append("</b> (offset ")
                    .append(outcome.offset()).append("): ");
            switch (outcome.kind()) {
                case RESULT -> sb.append("result, ").append(outcome.resultRows()).append(" row(s), ")
                        .append(outcome.elapsedMillis()).append(" ms");
                case UPDATE -> sb.append(outcome.updateCount()).append(" row(s) affected, ")
                        .append(outcome.elapsedMillis()).append(" ms");
                case OK -> sb.append("OK, ").append(outcome.elapsedMillis()).append(" ms");
                case ERROR -> sb.append("error — ").append(escapeHtml(outcome.errorMessage()));
                case CANCELLED -> sb.append(outcome.errorMessage() == null ? "cancelled"
                        : escapeHtml(outcome.errorMessage()));
            }
            sb.append("<br>");
        }
        sb.append("Total: ").append(result.totalMillis()).append(" ms</html>");
        return sb.toString();
    }

    private static String escapeHtml(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
