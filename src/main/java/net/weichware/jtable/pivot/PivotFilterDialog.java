package net.weichware.jtable.pivot;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.grid.GridTuning;
import net.weichware.jtable.model.StyleOperator;
import net.weichware.jtable.storage.Workspace;

import net.weichware.jtable.ui.UiSizing;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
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
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * Modal pivot field filter editor: include/exclude value checklist with search and NULL,
 * plus an optional condition predicate. Values load asynchronously from the pivot source.
 */
public final class PivotFilterDialog {

    private static final String NONE_OPERATOR = "(none)";

    private PivotFilterDialog() {
    }

    public static PivotSpec.FieldFilter show(Component parent, Workspace workspace, ResolvedSource source,
                                             PivotSpec spec, String field, DisplayFormats formats,
                                             Function<PivotSpec.FieldFilter, String> validator) {
        PivotSpec.FieldFilter initial = spec.fieldFilters().getOrDefault(field,
                PivotSpec.FieldFilter.inactive(field));
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = new JDialog(owner, "Filter: " + field, JDialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);

        JComboBox<String> modeCombo = new JComboBox<>(new String[]{"All values", "Include selected values",
                "Exclude selected values"});
        if (initial.selectionActive()) {
            modeCombo.setSelectedIndex(initial.exclude() ? 2 : 1);
        }
        JTextField searchField = new JTextField();
        JPanel listPanel = new JPanel();
        listPanel.setLayout(new BoxLayout(listPanel, BoxLayout.Y_AXIS));
        JScrollPane scroll = new JScrollPane(listPanel);
        UiSizing.setPreferredSize(scroll, 340, 230);

        JLabel hintLabel = new JLabel(" ");
        JLabel messageLabel = new JLabel(" ");
        messageLabel.setForeground(new java.awt.Color(180, 60, 40));

        Set<String> selectedKeys = new LinkedHashSet<>();
        if (initial.selectionActive()) {
            selectedKeys.addAll(initial.selectedValues());
        }
        boolean[] nullSelected = {initial.includeNull()};
        Map<String, PivotDistinctService.ValueItem> known = new LinkedHashMap<>();
        boolean[] truncated = {false};
        boolean[] hasNull = {false};
        boolean[] listable = {true};

        JButton selectAll = new JButton("Select All");
        JButton selectNone = new JButton("Select None");
        JButton clear = new JButton("Clear Filter");
        JButton cancel = new JButton("Cancel");
        JButton apply = new JButton("Apply");

        JComboBox<String> operatorCombo = new JComboBox<>();
        operatorCombo.addItem(NONE_OPERATOR);
        for (StyleOperator operator : StyleOperator.values()) {
            operatorCombo.addItem(operator.name());
        }
        JTextField literal1 = new JTextField(12);
        JTextField literal2 = new JTextField(12);
        PivotSpec.Condition initialCondition = initial.condition();
        if (initialCondition != null && initialCondition.operator() != null) {
            operatorCombo.setSelectedItem(initialCondition.operator().name());
            literal1.setText(initialCondition.literal1());
            literal2.setText(initialCondition.literal2());
        }
        Runnable updateConditionFields = () -> {
            Object selected = operatorCombo.getSelectedItem();
            StyleOperator operator = NONE_OPERATOR.equals(selected) ? null
                    : StyleOperator.valueOf(selected.toString());
            boolean uses1 = operator != null && operator.usesLiteral1();
            boolean uses2 = operator != null && operator.usesLiteral2();
            literal1.setEnabled(uses1);
            literal2.setEnabled(uses2);
        };
        operatorCombo.addActionListener(e -> updateConditionFields.run());
        updateConditionFields.run();

        Runnable updateFooter = () -> {
            int mode = modeCombo.getSelectedIndex();
            boolean listEnabled = mode != 0;
            searchField.setEnabled(listEnabled && listable[0]);
            selectAll.setEnabled(listEnabled && listable[0] && !truncated[0]);
            selectNone.setEnabled(listEnabled && listable[0]);
            StringBuilder hint = new StringBuilder("<html>");
            if (!listable[0]) {
                hint.append("This type cannot be listed; only conditions and NULL filtering are available.");
            } else {
                hint.append("Values are filtered by other fields' active filters.");
                if (truncated[0]) {
                    hint.append("<br><b>List truncated at ").append(GridTuning.FILTER_VALUE_DISPLAY_LIMIT)
                            .append(" values; refine the search to narrow it.</b>");
                }
                int hidden = 0;
                for (String key : selectedKeys) {
                    if (!known.containsKey(key)) {
                        hidden++;
                    }
                }
                if (listEnabled && hidden > 0) {
                    hint.append("<br>").append(hidden).append(" selected value(s) not in the loaded list.");
                }
            }
            hint.append("</html>");
            hintLabel.setText(hint.toString());
            messageLabel.setText(" ");
        };

        Runnable rebuildList = () -> {
            listPanel.removeAll();
            boolean listEnabled = modeCombo.getSelectedIndex() != 0;
            if (!listable[0]) {
                listPanel.add(new JLabel("No value list is available for this column type."));
            }
            if (hasNull[0]) {
                JCheckBox nullBox = new JCheckBox("(NULL)", nullSelected[0]);
                nullBox.setEnabled(listEnabled || operatorSelectedIsNull(operatorCombo));
                nullBox.addActionListener(e -> {
                    nullSelected[0] = nullBox.isSelected();
                    updateFooter.run();
                });
                listPanel.add(nullBox);
            }
            for (PivotDistinctService.ValueItem item : known.values()) {
                JCheckBox box = new JCheckBox(item.displayText(), selectedKeys.contains(item.key()));
                box.setEnabled(listEnabled);
                box.setToolTipText(item.displayText());
                box.addActionListener(e -> {
                    if (box.isSelected()) {
                        selectedKeys.add(item.key());
                    } else {
                        selectedKeys.remove(item.key());
                    }
                    updateFooter.run();
                });
                listPanel.add(box);
            }
            if (known.isEmpty() && !hasNull[0] && listable[0]) {
                listPanel.add(new JLabel("No values match the current filters/search."));
            }
            listPanel.add(Box.createVerticalGlue());
            listPanel.revalidate();
            listPanel.repaint();
            updateFooter.run();
        };

        AtomicLong requestSeq = new AtomicLong();
        AtomicReference<Future<?>> activeFuture = new AtomicReference<>();
        Runnable reload = () -> {
            Future<?> previous = activeFuture.getAndSet(null);
            if (previous != null) {
                previous.cancel(false);
            }
            long request = requestSeq.incrementAndGet();
            String search = searchField.getText();
            hintLabel.setText("Loading values…");
            try {
                Future<?> future = workspace.submitFetch(() -> {
                    try {
                        PivotDistinctService.Result result = PivotDistinctService.fetch(workspace, source, spec,
                                field, formats, search);
                        SwingUtilities.invokeLater(() -> {
                            if (!dialog.isDisplayable() || request != requestSeq.get()) {
                                return;
                            }
                            known.clear();
                            for (PivotDistinctService.ValueItem item : result.values()) {
                                known.put(item.key(), item);
                            }
                            truncated[0] = result.truncated();
                            hasNull[0] = result.hasNull();
                            listable[0] = result.listable();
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
        modeCombo.addActionListener(e -> {
            if (modeCombo.getSelectedIndex() == 0) {
                // Remember existing selection but it is ignored while "All values" is active.
            }
            rebuildList.run();
        });
        selectAll.addActionListener(e -> {
            selectedKeys.addAll(known.keySet());
            rebuildList.run();
        });
        selectNone.addActionListener(e -> {
            selectedKeys.clear();
            nullSelected[0] = false;
            rebuildList.run();
        });
        clear.addActionListener(e -> {
            selectedKeys.clear();
            nullSelected[0] = false;
            modeCombo.setSelectedIndex(0);
            operatorCombo.setSelectedItem(NONE_OPERATOR);
            literal1.setText("");
            literal2.setText("");
            updateConditionFields.run();
            rebuildList.run();
        });
        cancel.addActionListener(e -> dialog.dispose());
        apply.addActionListener(e -> {
            int mode = modeCombo.getSelectedIndex();
            boolean selectionActive = mode != 0;
            boolean exclude = mode == 2;
            StyleOperator operator = NONE_OPERATOR.equals(operatorCombo.getSelectedItem()) ? null
                    : StyleOperator.valueOf(operatorCombo.getSelectedItem().toString());
            PivotSpec.Condition condition = operator == null ? null
                    : new PivotSpec.Condition(operator, literal1.getText(), literal2.getText());
            List<String> selected = selectionActive ? new ArrayList<>(selectedKeys) : List.of();
            PivotSpec.FieldFilter filter = new PivotSpec.FieldFilter(field, selectionActive, exclude,
                    selected, selectionActive && nullSelected[0], condition);
            String error = validator == null ? null : validator.apply(filter);
            if (error != null) {
                messageLabel.setText(error);
                JOptionPane.showMessageDialog(dialog, error, "Invalid filter", JOptionPane.WARNING_MESSAGE);
                return;
            }
            dialog.getRootPane().putClientProperty("filter", filter);
            dialog.getRootPane().putClientProperty("applied", Boolean.TRUE);
            dialog.dispose();
        });

        JPanel conditionPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        conditionPanel.add(new JLabel("Condition:"));
        conditionPanel.add(operatorCombo);
        conditionPanel.add(new JLabel("Value:"));
        conditionPanel.add(literal1);
        conditionPanel.add(new JLabel("And:"));
        conditionPanel.add(literal2);

        JPanel top = new JPanel(new GridBagLayout());
        top.setBorder(UiSizing.emptyBorder(8, 8, 4, 8));
        GridBagConstraints gc = new GridBagConstraints();
        UiSizing.setInsets(gc, 2, 4, 2, 4);
        gc.anchor = GridBagConstraints.WEST;
        gc.fill = GridBagConstraints.HORIZONTAL;
        gc.gridx = 0;
        gc.gridy = 0;
        top.add(new JLabel("Values:"), gc);
        gc.gridx = 1;
        gc.weightx = 1;
        top.add(modeCombo, gc);
        gc.gridx = 0;
        gc.gridy = 1;
        gc.weightx = 0;
        top.add(new JLabel("Search:"), gc);
        gc.gridx = 1;
        gc.weightx = 1;
        top.add(searchField, gc);
        gc.gridx = 0;
        gc.gridy = 2;
        gc.gridwidth = 2;
        top.add(conditionPanel, gc);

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

        JPanel info = new JPanel();
        info.setLayout(new BoxLayout(info, BoxLayout.Y_AXIS));
        info.setBorder(UiSizing.emptyBorder(2, 8, 2, 8));
        info.add(hintLabel);
        info.add(messageLabel);

        JPanel content = new JPanel(new BorderLayout());
        content.add(top, BorderLayout.NORTH);
        content.add(scroll, BorderLayout.CENTER);
        JPanel south = new JPanel(new BorderLayout());
        south.add(info, BorderLayout.NORTH);
        south.add(buttons, BorderLayout.SOUTH);
        content.add(south, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        dialog.pack();
        dialog.setLocationRelativeTo(parent);
        dialog.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent e) {
                Future<?> future = activeFuture.getAndSet(null);
                if (future != null) {
                    future.cancel(false);
                }
                debounce.stop();
            }
        });

        reload.run();
        dialog.setVisible(true);
        if (Boolean.TRUE.equals(dialog.getRootPane().getClientProperty("applied"))) {
            Object result = dialog.getRootPane().getClientProperty("filter");
            if (result instanceof PivotSpec.FieldFilter filter) {
                return filter;
            }
            return PivotSpec.FieldFilter.inactive(field);
        }
        return initial;
    }

    private static boolean operatorSelectedIsNull(JComboBox<String> operatorCombo) {
        return StyleOperator.IS_NULL.name().equals(operatorCombo.getSelectedItem());
    }
}
