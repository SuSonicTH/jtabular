package net.weichware.jtable.pivot;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.app.MainWindow;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.Workspace;

import net.weichware.jtable.ui.Dialogs;
import net.weichware.jtable.ui.DialogButtons;
import net.weichware.jtable.ui.UiSizing;
import net.weichware.jtable.ui.WrapLayout;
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
        JDialog dialog = Dialogs.modal(parent, "Pivots — " + table.displayName());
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
                Dialogs.showError(dialog, "Could Not List Pivots", e.getMessage());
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
        list.getAccessibleContext().setAccessibleName("Saved pivots");
        list.getInputMap(javax.swing.JComponent.WHEN_FOCUSED).put(
                javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ENTER, 0), "openPivot");
        list.getActionMap().put("openPivot", new javax.swing.AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                openSelected(dialog, context, list.getSelectedValue());
            }
        });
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
                Dialogs.showError(dialog, "Could Not Duplicate Pivot", ex.getMessage());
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
                Dialogs.showError(dialog, "Could Not List Views", ex.getMessage());
                return;
            }
            String current = selected.usesView() ? "View: " + selected.sourceView() : "Base table";
            int currentIndex = Math.max(0, options.indexOf(current));
            java.util.Optional<String> chosen = Dialogs.chooseFromList(dialog, "Change Pivot Source",
                    "Pivot source:", options, currentIndex, "Apply");
            if (chosen.isEmpty()) {
                return;
            }
            String choice = chosen.get();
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
                Dialogs.showError(dialog, "Could Not Change Pivot Source", ex.getMessage());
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
            java.util.Optional<String> input = Dialogs.promptText(dialog, "Rename Pivot",
                    "New pivot name:", selected.name(), value -> {
                        if (value.isBlank()) {
                            return "Enter a pivot name.";
                        }
                        if (value.equals(selected.name())) {
                            return "The new name must differ from the current name.";
                        }
                        return null;
                    });
            if (input.isEmpty()) {
                return;
            }
            try {
                PivotDefinition renamed = PivotService.rename(workspace, table, selected.name(), input.get());
                MainWindow window = context.window();
                if (window != null) {
                    window.pivotRenamed(table, selected.name(), renamed.name());
                }
                refresh.run();
                selectByName(list, model, renamed.name());
                context.status("Renamed pivot \"" + selected.name() + "\" to \"" + renamed.name() + "\"");
                notifyWindow(context);
            } catch (PivotService.PivotException ex) {
                Dialogs.showError(dialog, "Could Not Rename Pivot", ex.getMessage());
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
            if (!Dialogs.confirmDestructive(dialog, "Delete Pivot",
                    "Delete pivot \"" + selected.name() + "\" and its display settings/conditional rules?\n"
                            + "The original project file is unchanged until Save.", "Delete")) {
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
                Dialogs.showError(dialog, "Could Not Delete Pivot", ex.getMessage());
            }
        });
        closeButton.addActionListener(e -> dialog.dispose());

        JPanel selectRow = new JPanel(new WrapLayout(FlowLayout.LEFT, UiSizing.px(6), UiSizing.px(2)));
        selectRow.add(newButton);
        selectRow.add(openButton);
        selectRow.add(duplicateButton);
        selectRow.add(sourceButton);
        selectRow.add(renameButton);
        selectRow.add(deleteButton);
        JPanel buttons = new JPanel(new BorderLayout());
        buttons.setBorder(UiSizing.emptyBorder(4, 8, 8, 8));
        buttons.add(selectRow, BorderLayout.CENTER);
        buttons.add(DialogButtons.panel(DialogButtons.cancel(closeButton)), BorderLayout.EAST);

        JScrollPane scroll = new JScrollPane(list);
        UiSizing.setPreferredSize(scroll, 520, 260);
        JPanel content = new JPanel(new BorderLayout());
        content.add(hint, BorderLayout.NORTH);
        content.add(scroll, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        DialogButtons.setDefaultButton(dialog.getRootPane(), closeButton);
        Dialogs.installKeyboard(dialog.getRootPane(), closeButton, dialog::dispose);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(560, 380),
                UiSizing.logicalDimension(760, 520));
        Dialogs.firstFocus(dialog, list);
        dialog.setLocationRelativeTo(parent);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
    }

    private static boolean flushPending(JDialog dialog, AppContext context, TableRef table) {
        MainWindow window = context.window();
        if (window == null || window.flushPivotEditsForTable(table)) {
            return true;
        }
        Dialogs.showError(dialog, "Pending Pivot Edit",
                "The latest pivot edit for this table failed validation/execution and was not saved.\n"
                        + "Fix or discard it before changing pivot definitions.");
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
