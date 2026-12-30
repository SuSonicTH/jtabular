package net.weichware.jtable.grid;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.storage.Workspace;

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
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.util.function.Consumer;

/**
 * Modal header-filter popup: searchable multi-value checkbox list with NULL entry,
 * truncation/search hints, Select All/None, Clear Filter and Apply/Cancel.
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
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = new JDialog(owner, "Filter: "
                + (columnLabel == null || columnLabel.isBlank() ? columnName : columnLabel),
                JDialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);

        FilterPopupState state = new FilterPopupState(columnName, currentFilters.filter(columnName));
        java.util.concurrent.atomic.AtomicLong requestSeq = new java.util.concurrent.atomic.AtomicLong();
        java.util.concurrent.atomic.AtomicReference<java.util.concurrent.Future<?>> activeFuture =
                new java.util.concurrent.atomic.AtomicReference<>();

        JTextField searchField = new JTextField();
        searchField.setEnabled(column.isListable());
        JPanel top = new JPanel(new BorderLayout(6, 0));
        top.setBorder(UiSizing.emptyBorder(8, 8, 4, 8));
        top.add(new JLabel("Search:"), BorderLayout.WEST);
        top.add(searchField, BorderLayout.CENTER);

        JPanel listPanel = new JPanel();
        listPanel.setLayout(new BoxLayout(listPanel, BoxLayout.Y_AXIS));
        JScrollPane scroll = new JScrollPane(listPanel);
        UiSizing.setPreferredSize(scroll, 340, 260);

        JLabel hintLabel = new JLabel(" ");
        JLabel messageLabel = new JLabel(" ");
        messageLabel.setForeground(new java.awt.Color(180, 60, 40));
        JPanel footerInfo = new JPanel();
        footerInfo.setLayout(new BoxLayout(footerInfo, BoxLayout.Y_AXIS));
        footerInfo.setBorder(UiSizing.emptyBorder(4, 8, 4, 8));
        footerInfo.add(hintLabel);
        footerInfo.add(messageLabel);

        JButton selectAll = new JButton("Select All");
        JButton selectNone = new JButton("Select None");
        JButton clear = new JButton("Clear Filter (All)");
        JButton cancel = new JButton("Cancel");
        JButton apply = new JButton("Apply");
        JPanel selectRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        selectRow.add(selectAll);
        selectRow.add(selectNone);
        JPanel actionRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        actionRow.add(clear);
        actionRow.add(cancel);
        actionRow.add(apply);
        JPanel buttons = new JPanel(new BorderLayout());
        buttons.setBorder(UiSizing.emptyBorder(2, 8, 8, 8));
        buttons.add(selectRow, BorderLayout.WEST);
        buttons.add(actionRow, BorderLayout.EAST);

        Runnable updateFooter = () -> {
            StringBuilder hint = new StringBuilder("<html>");
            if (!column.isListable()) {
                hint.append("This type cannot be listed; use (All) / (NULL) only.");
            } else {
                hint.append("Values are filtered by other columns' active filters.");
                if (state.truncated()) {
                    hint.append("<br><b>List truncated at ")
                            .append(GridTuning.FILTER_VALUE_DISPLAY_LIMIT)
                            .append(" values; refine the search to narrow it.</b>");
                }
                if (state.selectedNotInLoadedList() > 0) {
                    hint.append("<br>").append(state.hiddenSelectionNote());
                }
            }
            hint.append("</html>");
            hintLabel.setText(hint.toString());
            messageLabel.setText(state.message().isEmpty() ? " " : state.message());
            selectAll.setEnabled(state.selectAllEnabled());
            selectAll.setToolTipText(state.truncated() ? "Refine the search; Select All is disabled for truncated lists" : null);
        };

        Runnable rebuildList = () -> {
            listPanel.removeAll();
            if (!column.isListable()) {
                JLabel note = new JLabel("<html>No value list is available for " + column.displayType()
                        + " columns. Only (All) and (NULL) can be chosen.</html>");
                note.setBorder(UiSizing.emptyBorder(4, 4, 4, 4));
                listPanel.add(note);
            }
            if (state.hasNull()) {
                JCheckBox nullBox = new JCheckBox("(NULL)", state.isNullSelected());
                nullBox.addActionListener(e -> {
                    state.toggleNull();
                    updateFooter.run();
                });
                listPanel.add(nullBox);
            }
            for (DistinctValuesService.FilterValue value : state.listed()) {
                JCheckBox box = new JCheckBox(value.displayText(), state.isSelected(value.key()));
                box.setToolTipText(value.displayText());
                box.addActionListener(e -> {
                    if (!state.toggleValue(value.key(), value.value())) {
                        box.setSelected(state.isSelected(value.key()));
                    }
                    updateFooter.run();
                });
                listPanel.add(box);
            }
            if (state.listed().isEmpty() && !state.hasNull() && column.isListable()) {
                listPanel.add(new JLabel("No values match the current filters/search."));
            }
            listPanel.add(Box.createVerticalGlue());
            listPanel.revalidate();
            listPanel.repaint();
            updateFooter.run();
        };

        Runnable reload = () -> {
            java.util.concurrent.Future<?> previous = activeFuture.getAndSet(null);
            if (previous != null) {
                previous.cancel(false);
            }
            long request = requestSeq.incrementAndGet();
            String search = searchField.getText();
            hintLabel.setText("Loading values…");
            try {
                java.util.concurrent.Future<?> future = workspace.submitFetch(() -> {
                    try {
                        DistinctValuesService.DistinctValuesResult result = loader.fetch(
                                columnName, currentFilters, search, formats);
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
                                    hintLabel.setText("<html>Could not load values: "
                                            + escapeHtml(e.getMessage()) + "</html>");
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

        Timer debounce = new Timer(250, e -> reload.run());
        debounce.setRepeats(false);
        searchField.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                debounce.restart();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                debounce.restart();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                debounce.restart();
            }
        });

        selectAll.addActionListener(e -> {
            if (state.selectAllVisible()) {
                rebuildList.run();
            } else {
                updateFooter.run();
            }
        });
        selectNone.addActionListener(e -> {
            state.selectNone();
            rebuildList.run();
        });
        clear.addActionListener(e -> {
            onApply.accept(state.clearFilter());
            dialog.dispose();
        });
        cancel.addActionListener(e -> dialog.dispose());
        apply.addActionListener(e -> {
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
        content.add(scroll, BorderLayout.CENTER);
        JPanel south = new JPanel(new BorderLayout());
        south.add(footerInfo, BorderLayout.NORTH);
        south.add(buttons, BorderLayout.SOUTH);
        content.add(south, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        UiSizing.setWindowSize(dialog, 390, 480);
        dialog.setLocationRelativeTo(parent);
        rebuildList.run();
        reload.run();
        dialog.setVisible(true);
    }

    private static String escapeHtml(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
