package net.weichware.jtable.grid;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.storage.Workspace;

import net.weichware.jtable.ui.Dialogs;
import net.weichware.jtable.ui.FilterValueListView;
import net.weichware.jtable.ui.DialogButtons;
import net.weichware.jtable.ui.ThemeColors;
import net.weichware.jtable.ui.UiSizing;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.UIManager;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.FontMetrics;
import java.awt.Window;
import java.util.List;
import java.util.function.Consumer;

/**
 * Modal header-filter popup: searchable multi-value checkbox list with NULL entry,
 * whole-column patterns/comparisons, truncation hints, Select All/None, Clear Filter and Apply/Cancel.
 */
public final class FilterPopup {

    /** Pluggable distinct-value loader so base tables and materialized results share the popup. */
    public interface ValueLoader {
        DistinctValuesService.DistinctValuesResult fetch(String columnName, FilterSet filters,
                                                         String search, DisplayFormats formats);
    }

    private FilterPopup() {
    }

    public static void show(Component parent, Workspace workspace, TableMeta meta, String columnName,
                            FilterSet currentFilters, DisplayFormats formats, Consumer<ColumnFilter> onApply) {
        showWithLoader(parent, workspace, meta, columnName, columnName,
                (col, filters, search, effectiveFormats) -> DistinctValuesService.fetch(
                        workspace, meta, col, filters, search, effectiveFormats),
                currentFilters, formats, onApply);
    }

    public static void showForSource(Component parent, Workspace workspace, ResultSource source,
                                     String columnName, FilterSet currentFilters, DisplayFormats formats,
                                     Consumer<ColumnFilter> onApply) {
        showWithLoader(parent, workspace, source.meta(), columnName, columnName,
                (col, filters, search, effectiveFormats) -> source.fetchDistinctValues(
                        col, filters, search, effectiveFormats),
                currentFilters, formats, onApply);
    }

    public static void showWithLoader(Component parent, Workspace workspace, TableMeta meta, String columnName,
                                      String columnLabel, ValueLoader loader, FilterSet currentFilters,
                                      DisplayFormats formats, Consumer<ColumnFilter> onApply) {
        ColumnMeta column = meta.column(columnName);
        if (column == null) {
            return;
        }
        DisplayFormats effectiveFormats = formats == null ? DisplayFormats.defaults() : formats;
        String title = "Filter: "
                + (columnLabel == null || columnLabel.isBlank() ? columnName : columnLabel);
        JDialog dialog = Dialogs.modal(parent, title);

        FilterPopupState state = new FilterPopupState(columnName, currentFilters.filter(columnName));
        java.util.concurrent.atomic.AtomicLong requestSeq = new java.util.concurrent.atomic.AtomicLong();
        java.util.concurrent.atomic.AtomicReference<java.util.concurrent.Future<?>> activeFuture =
                new java.util.concurrent.atomic.AtomicReference<>();

        JTextField searchField = new JTextField(state.conditionExpression());
        searchField.setEnabled(column.isListable());
        searchField.setToolTipText(syntaxHint(column));
        searchField.getAccessibleContext().setAccessibleName("Search or filter " + columnName);
        JLabel searchLabel = new JLabel("Search or filter:");
        searchLabel.setLabelFor(searchField);
        searchLabel.setDisplayedMnemonic(java.awt.event.KeyEvent.VK_S);
        JPanel searchRow = new JPanel(new BorderLayout(UiSizing.px(6), 0));
        searchRow.add(searchLabel, BorderLayout.WEST);
        searchRow.add(searchField, BorderLayout.CENTER);
        JLabel syntaxLabel = new JLabel(syntaxHint(column));
        syntaxLabel.setForeground(UIManager.getColor("Label.disabledForeground"));
        JPanel top = new JPanel();
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        top.setBorder(UiSizing.emptyBorder(8, 8, 4, 8));
        top.add(searchRow);
        syntaxLabel.setBorder(UiSizing.emptyBorder(3, 0, 0, 0));
        syntaxLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        searchRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        top.add(syntaxLabel);

        JTextArea hintLabel = infoArea();
        JTextArea messageLabel = infoArea();
        messageLabel.setForeground(ThemeColors.errorForeground());
        JPanel footerInfo = new JPanel();
        footerInfo.setLayout(new BoxLayout(footerInfo, BoxLayout.Y_AXIS));
        footerInfo.setBorder(UiSizing.emptyBorder(4, 8, 4, 8));
        hintLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        messageLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        footerInfo.add(hintLabel);
        footerInfo.add(messageLabel);

        JButton clear = new JButton("Clear Filter (All)");
        JButton cancel = new JButton("Cancel");
        JButton apply = new JButton("Apply");
        clear.setMnemonic(java.awt.event.KeyEvent.VK_F);
        apply.setMnemonic(java.awt.event.KeyEvent.VK_P);
        cancel.setMnemonic(java.awt.event.KeyEvent.VK_C);
        Runnable[] viewRefresh = new Runnable[1];
        FilterValueListView view = new FilterValueListView(new FilterValueListView.Adapter() {
            @Override
            public boolean listable() {
                return column.isListable();
            }

            @Override
            public boolean truncated() {
                return state.truncated();
            }

            @Override
            public boolean listEnabled() {
                return true;
            }

            @Override
            public boolean hasNull() {
                return state.hasNull();
            }

            @Override
            public boolean nullSelected() {
                return state.isNullSelected();
            }

            @Override
            public boolean nullEnabled() {
                return true;
            }

            @Override
            public List<FilterValueListView.ValueItem> values() {
                return state.listed().stream()
                        .map(value -> new FilterValueListView.ValueItem(value.key(), value.value(),
                                value.displayText()))
                        .toList();
            }

            @Override
            public boolean isSelected(String key) {
                return state.isSelected(key);
            }

            @Override
            public void toggleNull() {
                state.toggleNull();
            }

            @Override
            public boolean toggleValue(String key, Object typedValue) {
                return state.toggleValue(key, typedValue);
            }

            @Override
            public void selectAll() {
                state.selectAllVisible();
            }

            @Override
            public void selectNone() {
                state.selectNone();
            }

            @Override
            public String unavailableMessage() {
                return "No value list is available for " + column.displayType()
                        + " columns. Only (All) and (NULL) can be chosen.";
            }
        }, () -> {
            if (viewRefresh[0] != null) {
                viewRefresh[0].run();
            }
        });
        JPanel selectRow = new JPanel(new BorderLayout(UiSizing.px(8), 0));
        selectRow.setBorder(UiSizing.emptyBorder(2, 8, 4, 8));
        selectRow.add(view.selectionBar(), BorderLayout.WEST);
        JPanel actionRow = DialogButtons.panel(
                DialogButtons.primary(apply),
                DialogButtons.secondary(clear),
                DialogButtons.cancel(cancel));
        actionRow.setBorder(UiSizing.emptyBorder(2, 8, 8, 8));
        selectRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        actionRow.setAlignmentX(Component.LEFT_ALIGNMENT);

        Runnable updateFooter = () -> {
            StringBuilder hint = new StringBuilder();
            if (!column.isListable()) {
                hint.append("This type cannot be listed; use (All) / (NULL) only.");
            } else {
                hint.append("Values are filtered by other columns' active filters.");
                if (state.truncated()) {
                    hint.append("\nList truncated at ").append(GridTuning.FILTER_VALUE_DISPLAY_LIMIT)
                            .append(" values; ");
                    if (state.usesCondition()) {
                        hint.append("Apply filters every matching row, not only the displayed values.");
                    } else {
                        hint.append("refine the search to narrow it.");
                    }
                }
                if (state.usesCondition()) {
                    hint.append("\nNo values checked: Apply filters the whole column by: ")
                            .append(state.condition().expression());
                } else if (!state.selectedValues().isEmpty() && state.condition() != null) {
                    hint.append("\nThe expression only narrows this list; checked values are applied.");
                }
                if (state.selectedNotInLoadedList() > 0) {
                    hint.append("\n").append(state.hiddenSelectionNote());
                }
            }
            setWrappedInfo(hintLabel, hint.toString(), dialog);
            String validation = state.validationMessage();
            setWrappedInfo(messageLabel, validation.isEmpty()
                    ? (state.message().isEmpty() ? " " : state.message())
                    : validation, dialog);
            apply.setEnabled(state.isConditionValid());
            apply.setToolTipText(state.isConditionValid() ? null
                    : "Fix the filter expression before applying");
            if (state.usesCondition()) {
                apply.setText(state.condition() instanceof FilterCondition.Pattern ? "Apply Pattern" : "Apply Filter");
            } else {
                apply.setText("Apply");
            }
            fitFooter(dialog);
        };
        viewRefresh[0] = updateFooter;

        Runnable rebuildList = () -> {
            view.rebuild();
            updateFooter.run();
        };

        Runnable reload = () -> {
            java.util.concurrent.Future<?> previous = activeFuture.getAndSet(null);
            if (previous != null) {
                previous.cancel(false);
            }
            long request = requestSeq.incrementAndGet();
            if (!state.isConditionValid()) {
                hintLabel.setText("Fix the filter expression to reload values.");
                return;
            }
            String search = searchField.getText();
            hintLabel.setText("Loading values…");
            try {
                java.util.concurrent.Future<?> future = workspace.submitFetch(() -> {
                    try {
                        DistinctValuesService.DistinctValuesResult result = loader.fetch(
                                columnName, currentFilters, search, effectiveFormats);
                        SwingUtilities.invokeLater(() -> {
                            if (!dialog.isDisplayable() || request != requestSeq.get()) {
                                return;
                            }
                            state.setLoadedList(result, search);
                            rebuildList.run();
                        });
                    } catch (RuntimeException e) {
                        if (!Thread.currentThread().isInterrupted()) {
                            SwingUtilities.invokeLater(() -> {
                                if (dialog.isDisplayable() && request == requestSeq.get()) {
                                    hintLabel.setText("Could not load values: " + e.getMessage());
                                }
                            });
                        }
                    }
                    return null;
                });
                activeFuture.set(future);
            } catch (RuntimeException e) {
                hintLabel.setText("Could not load values: " + e.getMessage());
            }
        };

        Runnable refreshCondition = () -> {
            try {
                state.setCondition(FilterCondition.parse(searchField.getText(), column, effectiveFormats));
            } catch (IllegalArgumentException e) {
                state.setInvalidCondition(e.getMessage());
                java.util.concurrent.Future<?> previous = activeFuture.getAndSet(null);
                if (previous != null) {
                    previous.cancel(false);
                }
                requestSeq.incrementAndGet();
            }
            updateFooter.run();
        };

        Timer debounce = new Timer(250, e -> reload.run());
        debounce.setRepeats(false);
        searchField.getDocument().addDocumentListener(new DocumentListener() {
            private void changed() {
                refreshCondition.run();
                if (state.isConditionValid()) {
                    debounce.restart();
                } else {
                    debounce.stop();
                }
            }

            @Override
            public void insertUpdate(DocumentEvent e) {
                changed();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                changed();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                changed();
            }
        });

        clear.addActionListener(e -> {
            onApply.accept(state.clearFilter());
            dialog.dispose();
        });
        cancel.addActionListener(e -> dialog.dispose());
        apply.addActionListener(e -> {
            if (!state.isConditionValid()) {
                return;
            }
            onApply.accept(state.applyFilter());
            dialog.dispose();
        });
        dialog.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent e) {
                requestSeq.incrementAndGet();
                debounce.stop();
                java.util.concurrent.Future<?> future = activeFuture.getAndSet(null);
                if (future != null) {
                    future.cancel(false);
                }
            }
        });

        JPanel content = new JPanel(new BorderLayout());
        content.add(top, BorderLayout.NORTH);
        content.add(view, BorderLayout.CENTER);
        JPanel south = new JPanel();
        south.setLayout(new BoxLayout(south, BoxLayout.Y_AXIS));
        south.add(selectRow);
        south.add(footerInfo);
        south.add(actionRow);
        content.add(south, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        dialog.setResizable(true);
        DialogButtons.setDefaultButton(dialog.getRootPane(), apply);
        Dialogs.installKeyboard(dialog.getRootPane(), apply, dialog::dispose);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(380, 340),
                UiSizing.logicalDimension(480, 520));
        dialog.setLocationRelativeTo(parent);
        rebuildList.run();
        reload.run();
        Dialogs.firstFocus(dialog, searchField);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
    }

    private static JTextArea infoArea() {
        JTextArea area = new JTextArea(1, 38);
        area.setEditable(false);
        area.setFocusable(false);
        area.setOpaque(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setBorder(BorderFactory.createEmptyBorder());
        area.setFont(UIManager.getFont("Label.font"));
        return area;
    }

    /**
     * Sets wrapped footer text and sizes the text area so no line is clipped. The conservative
     * character-width estimate is preferable to undercounting and hiding an Apply explanation.
     */
    private static void setWrappedInfo(JTextArea area, String text, JDialog dialog) {
        area.setText(text);
        FontMetrics metrics = area.getFontMetrics(area.getFont());
        int available = area.getWidth() > 0 ? area.getWidth() : UiSizing.px(440) - 16;
        int charWidth = Math.max(1, metrics.charWidth('m'));
        int charsPerLine = Math.max(8, available / charWidth);
        int rows = 0;
        for (String line : text.split("\n", -1)) {
            rows += Math.max(1, (line.length() + charsPerLine - 1) / charsPerLine);
        }
        area.setRows(Math.max(1, rows));
    }

    private static void fitFooter(JDialog dialog) {
        if (!dialog.isDisplayable()) {
            return;
        }
        int needed = dialog.getPreferredSize().height;
        if (needed > dialog.getHeight()) {
            dialog.setSize(dialog.getWidth(), needed);
            UiSizing.clampToScreen(dialog);
        }
    }

    private static String syntaxHint(ColumnMeta column) {
        if (column.category().isNumeric()) {
            return "Contains search, or > >= < <= != with a number (e.g. >= 10). Leading ! excludes a pattern.";
        }
        if (column.category().isTemporal()) {
            return "Contains search, or > >= < <= != with a date/time (e.g. >= 2024-01-01). Leading ! excludes a pattern.";
        }
        return "Contains search; use * and ? for a pattern (e.g. A*). Leading ! excludes it; \\* \\? \\! are literal.";
    }
}
