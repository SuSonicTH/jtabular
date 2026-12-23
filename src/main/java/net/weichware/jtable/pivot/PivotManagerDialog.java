package net.weichware.jtable.pivot;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.app.MainWindow;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.Workspace;

import net.weichware.jtable.ui.UiSizing;
import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.util.List;

/** Saved pivot manager for one table: list, open, new, duplicate, rename, delete. */
public final class PivotManagerDialog {

    private PivotManagerDialog() {
    }

    public static void show(Component parent, AppContext context, TableRef table, String sourceView) {
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = new JDialog(owner, "Pivots — " + table.displayName(),
                JDialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        Workspace workspace = context.workspace();

        DefaultListModel<PivotDefinition> model = new DefaultListModel<>();
        JList<PivotDefinition> list = new JList<>(model);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                          boolean isSelected, boolean cellHasFocus) {
                String text = value instanceof PivotDefinition def
                        ? def.name() + "  — source: " + (def.usesView() ? "view \"" + def.sourceView() + "\""
                        : "table") : String.valueOf(value);
                return super.getListCellRendererComponent(list, text, index, isSelected, cellHasFocus);
            }
        });
        JLabel hint = new JLabel("<html>Saved pivots live in this project's working copy; changes are written "
                + "to the project on Save. Double-click a pivot to open it.</html>");
        hint.setBorder(UiSizing.emptyBorder(6, 8, 4, 8));

        Runnable refresh = () -> {
            try {
                List<PivotDefinition> pivots = PivotService.list(workspace, table);
                model.clear();
                for (PivotDefinition pivot : pivots) {
                    model.addElement(pivot);
                }
            } catch (RuntimeException e) {
                JOptionPane.showMessageDialog(dialog, e.getMessage(), "Could not list pivots",
                        JOptionPane.WARNING_MESSAGE);
            }
        };
        refresh.run();

        JButton newButton = new JButton("New Pivot…");
        JButton openButton = new JButton("Open");
        JButton duplicateButton = new JButton("Duplicate");
        JButton sourceButton = new JButton("Change Source…");
        JButton renameButton = new JButton("Rename…");
        JButton deleteButton = new JButton("Delete");
        JButton closeButton = new JButton("Close");

        Runnable updateButtons = () -> {
            boolean selected = list.getSelectedValue() != null;
            openButton.setEnabled(selected);
            duplicateButton.setEnabled(selected);
            sourceButton.setEnabled(selected);
            renameButton.setEnabled(selected);
            deleteButton.setEnabled(selected);
        };
        list.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                updateButtons.run();
            }
        });
        updateButtons.run();

        newButton.addActionListener(e -> {
            dialog.dispose();
            context.openNewPivot(table, sourceView);
        });
        openButton.addActionListener(e -> openSelected(dialog, context, list.getSelectedValue()));
        list.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 2 && list.getSelectedValue() != null) {
                    openSelected(dialog, context, list.getSelectedValue());
                }
            }
        });
        duplicateButton.addActionListener(e -> {
            PivotDefinition selected = list.getSelectedValue();
            if (selected == null) {
                return;
            }
            if (!flushPending(dialog, context, table)) {
                return;
            }
            try {
                PivotDefinition copy = PivotService.duplicate(workspace, table, selected.name());
                refresh.run();
                selectByName(list, model, copy.name());
                context.status("Duplicated pivot \"" + selected.name() + "\" as \"" + copy.name() + "\"");
                notifyWindow(context);
            } catch (PivotService.PivotException ex) {
                JOptionPane.showMessageDialog(dialog, ex.getMessage(), "Could not duplicate pivot",
                        JOptionPane.WARNING_MESSAGE);
            }
        });
        sourceButton.addActionListener(e -> {
            PivotDefinition selected = list.getSelectedValue();
            if (selected == null) {
                return;
            }
            if (!flushPending(dialog, context, table)) {
                return;
            }
            java.util.List<String> options = new java.util.ArrayList<>();
            options.add("Base table");
            try {
                for (net.weichware.jtable.views.ViewDefinition view
                        : workspace.listViews(table)) {
                    options.add("View: " + view.name());
                }
            } catch (RuntimeException ex) {
                JOptionPane.showMessageDialog(dialog, ex.getMessage(), "Could not list views",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }
            String current = selected.usesView() ? "View: " + selected.sourceView() : "Base table";
            String choice = (String) JOptionPane.showInputDialog(dialog, "Pivot source:",
                    "Change Pivot Source", JOptionPane.PLAIN_MESSAGE, null,
                    options.toArray(new String[0]), current);
            if (choice == null) {
                return;
            }
            String newView = "Base table".equals(choice) ? null
                    : choice.startsWith("View: ") ? choice.substring("View: ".length()) : null;
            if (java.util.Objects.equals(newView, selected.sourceView())) {
                return;
            }
            try {
                PivotService.repairSource(workspace, table, selected.name(), newView);
                MainWindow window = context.window();
                if (window != null) {
                    window.pivotSourceChanged(table, selected.name());
                }
                refresh.run();
                selectByName(list, model, selected.name());
                context.workspaceStateChanged();
                context.status("Changed source for pivot \"" + selected.name() + "\"");
            } catch (PivotService.PivotException ex) {
                JOptionPane.showMessageDialog(dialog, ex.getMessage(), "Could not change pivot source",
                        JOptionPane.WARNING_MESSAGE);
            }
        });
        renameButton.addActionListener(e -> {
            PivotDefinition selected = list.getSelectedValue();
            if (selected == null) {
                return;
            }
            if (!flushPending(dialog, context, table)) {
                return;
            }
            String input = (String) JOptionPane.showInputDialog(dialog, "New pivot name:",
                    "Rename Pivot", JOptionPane.PLAIN_MESSAGE, null, null, selected.name());
            if (input == null || input.trim().equals(selected.name())) {
                return;
            }
            try {
                PivotDefinition renamed = PivotService.rename(workspace, table, selected.name(), input.trim());
                MainWindow window = context.window();
                if (window != null) {
                    window.pivotRenamed(table, selected.name(), renamed.name());
                }
                refresh.run();
                selectByName(list, model, renamed.name());
                context.status("Renamed pivot \"" + selected.name() + "\" to \"" + renamed.name() + "\"");
                notifyWindow(context);
            } catch (PivotService.PivotException ex) {
                JOptionPane.showMessageDialog(dialog, ex.getMessage(), "Could not rename pivot",
                        JOptionPane.WARNING_MESSAGE);
            }
        });
        deleteButton.addActionListener(e -> {
            PivotDefinition selected = list.getSelectedValue();
            if (selected == null) {
                return;
            }
            if (!flushPending(dialog, context, table)) {
                return;
            }
            int confirm = JOptionPane.showConfirmDialog(dialog,
                    "Delete pivot \"" + selected.name() + "\" and its display settings/conditional rules?\n"
                            + "The original project file is unchanged until Save.",
                    "Delete Pivot", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if (confirm != JOptionPane.YES_OPTION) {
                return;
            }
            try {
                PivotService.delete(workspace, table, selected.name());
                MainWindow window = context.window();
                if (window != null) {
                    window.pivotDeleted(table, selected.name());
                }
                refresh.run();
                updateButtons.run();
                context.status("Deleted pivot \"" + selected.name() + "\"");
                notifyWindow(context);
            } catch (PivotService.PivotException ex) {
                JOptionPane.showMessageDialog(dialog, ex.getMessage(), "Could not delete pivot",
                        JOptionPane.WARNING_MESSAGE);
            }
        });
        closeButton.addActionListener(e -> dialog.dispose());

        JPanel selectRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        selectRow.add(newButton);
        selectRow.add(openButton);
        selectRow.add(duplicateButton);
        selectRow.add(sourceButton);
        selectRow.add(renameButton);
        selectRow.add(deleteButton);
        JPanel buttons = new JPanel(new BorderLayout());
        buttons.setBorder(UiSizing.emptyBorder(4, 8, 8, 8));
        buttons.add(selectRow, BorderLayout.WEST);
        buttons.add(closeButton, BorderLayout.EAST);

        JScrollPane scroll = new JScrollPane(list);
        UiSizing.setPreferredSize(scroll, 520, 260);
        JPanel content = new JPanel(new BorderLayout());
        content.add(hint, BorderLayout.NORTH);
        content.add(scroll, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        dialog.pack();
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
    }

    private static boolean flushPending(JDialog dialog, AppContext context, TableRef table) {
        MainWindow window = context.window();
        if (window == null || window.flushPivotEditsForTable(table)) {
            return true;
        }
        JOptionPane.showMessageDialog(dialog,
                "The latest pivot edit for this table failed validation/execution and was not saved.\n"
                        + "Fix or discard it before changing pivot definitions.",
                "Pending pivot edit", JOptionPane.WARNING_MESSAGE);
        return false;
    }

    private static void openSelected(JDialog dialog, AppContext context, PivotDefinition selected) {
        if (selected == null) {
            return;
        }
        dialog.dispose();
        context.openPivot(selected.table(), selected.name());
    }

    private static void selectByName(JList<PivotDefinition> list, DefaultListModel<PivotDefinition> model,
                                     String name) {
        for (int i = 0; i < model.size(); i++) {
            if (model.get(i).name().equals(name)) {
                list.setSelectedIndex(i);
                list.ensureIndexIsVisible(i);
                return;
            }
        }
    }

    private static void notifyWindow(AppContext context) {
        context.workspaceStateChanged();
    }
}
