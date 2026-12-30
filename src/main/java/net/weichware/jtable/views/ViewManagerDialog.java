package net.weichware.jtable.views;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.grid.TableTab;
import net.weichware.jtable.model.TableRef;

import net.weichware.jtable.ui.Dialogs;
import net.weichware.jtable.ui.DialogButtons;
import net.weichware.jtable.ui.TableSupport;
import net.weichware.jtable.ui.ThemeColors;
import net.weichware.jtable.ui.UiSizing;
import net.weichware.jtable.ui.WrapLayout;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;

/** View manager for one base table: create/edit/duplicate/delete and default selection. */
public final class ViewManagerDialog {

    private ViewManagerDialog() {
    }

    private static final class ManagerModel extends AbstractTableModel {
        private final String[] headers = {"Name", "Mode", "Default", "SQL"};
        private List<ViewDefinition> views = List.of();

        void setViews(List<ViewDefinition> views) {
            this.views = views == null ? List.of() : List.copyOf(views);
            fireTableDataChanged();
        }

        List<ViewDefinition> views() {
            return views;
        }

        ViewDefinition at(int row) {
            return row >= 0 && row < views.size() ? views.get(row) : null;
        }

        @Override
        public int getRowCount() {
            return views.size();
        }

        @Override
        public int getColumnCount() {
            return headers.length;
        }

        @Override
        public String getColumnName(int column) {
            return headers[column];
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            ViewDefinition view = views.get(rowIndex);
            return switch (columnIndex) {
                case 0 -> view.name();
                case 1 -> view.sourceMode();
                case 2 -> view.isDefault() ? "yes" : "";
                case 3 -> view.sqlText().replace('\n', ' ');
                default -> "";
            };
        }
    }

    public static void show(Component parent, AppContext context, TableTab tab) {
        if (tab == null || tab.isResultTab()) {
            return;
        }
        TableRef table = tab.ref();
        JDialog dialog = Dialogs.modal(parent, "Views — " + table.displayName());
        ManagerModel model = new ManagerModel();
        JTable tableComponent = new JTable(model);
        TableSupport.configure(tableComponent, true);
        UiSizing.setColumnPreferredWidth(tableComponent.getColumnModel().getColumn(0), 150);
        UiSizing.setColumnPreferredWidth(tableComponent.getColumnModel().getColumn(1), 80);
        UiSizing.setColumnPreferredWidth(tableComponent.getColumnModel().getColumn(2), 60);
        UiSizing.setColumnPreferredWidth(tableComponent.getColumnModel().getColumn(3), 480);

        Runnable[] reload = new Runnable[1];
        Runnable afterChange = () -> {
            reload[0].run();
            tab.refreshViewsAfterMetadataChange();
            if (context.window() != null) {
                context.window().refreshPivotTabsForTable(table);
                context.window().refreshExplorer();
            }
        };
        reload[0] = () -> {
            try {
                model.setViews(context.workspace().listViews(table));
            } catch (RuntimeException e) {
                Dialogs.showError(dialog, "Could Not Load Views", ViewService.messageOf(e));
            }
        };
        reload[0].run();

        tableComponent.getAccessibleContext().setAccessibleName("Saved views");
        tableComponent.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 2) {
                    ViewDefinition selected = model.at(tableComponent.getSelectedRow());
                    if (selected != null) {
                        ViewBuilderDialog.showEdit(dialog, context, table, selected, afterChange);
                        reload[0].run();
                    }
                }
            }
        });

        JButton newButton = new JButton("New…");
        JButton editButton = new JButton("Edit…");
        JButton duplicateButton = new JButton("Duplicate");
        JButton deleteButton = new JButton("Delete");
        JButton setDefaultButton = new JButton("Set Default");
        JButton clearDefaultButton = new JButton("Clear Default");
        JButton closeButton = new JButton("Close");

        Runnable updateButtons = () -> {
            ViewDefinition selected = model.at(tableComponent.getSelectedRow());
            boolean hasSelection = selected != null;
            editButton.setEnabled(hasSelection);
            duplicateButton.setEnabled(hasSelection);
            deleteButton.setEnabled(hasSelection);
            setDefaultButton.setEnabled(hasSelection && !selected.isDefault());
            clearDefaultButton.setEnabled(model.views().stream().anyMatch(ViewDefinition::isDefault));
        };
        tableComponent.getSelectionModel().addListSelectionListener(e -> updateButtons.run());
        updateButtons.run();
        tableComponent.getInputMap(javax.swing.JComponent.WHEN_FOCUSED).put(
                javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ENTER, 0), "editView");
        tableComponent.getActionMap().put("editView", new javax.swing.AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                ViewDefinition selected = model.at(tableComponent.getSelectedRow());
                if (selected != null && !context.isLifecycleBusy()) {
                    ViewBuilderDialog.showEdit(dialog, context, table, selected, afterChange);
                    reload[0].run();
                    updateButtons.run();
                }
            }
        });


        newButton.addActionListener(e -> {
            if (!context.isLifecycleBusy()) {
                ViewBuilderDialog.showCreate(dialog, context, table, afterChange);
                reload[0].run();
                updateButtons.run();
            }
        });
        editButton.addActionListener(e -> {
            ViewDefinition selected = model.at(tableComponent.getSelectedRow());
            if (selected != null && !context.isLifecycleBusy()) {
                ViewBuilderDialog.showEdit(dialog, context, table, selected, afterChange);
                reload[0].run();
                updateButtons.run();
            }
        });
        duplicateButton.addActionListener(e -> {
            ViewDefinition selected = model.at(tableComponent.getSelectedRow());
            if (selected == null) {
                return;
            }
            try {
                ViewDefinition copy = ViewService.duplicateView(context.workspace(), table, selected.name());
                context.status("Duplicated view \"" + selected.name() + "\" as \"" + copy.name() + "\"");
                afterChange.run();
                updateButtons.run();
            } catch (RuntimeException ex) {
                showError(dialog, ex, "Could not duplicate view");
            }
        });
        deleteButton.addActionListener(e -> {
            ViewDefinition selected = model.at(tableComponent.getSelectedRow());
            if (selected == null) {
                return;
            }
            if (!Dialogs.confirmDestructive(dialog, "Delete View",
                    "Delete view \"" + selected.name() + "\" on " + table.displayName() + "?", "Delete")) {
                return;
            }
            try {
                ViewService.deleteView(context.workspace(), table, selected.name());
                context.status("Deleted view \"" + selected.name() + "\"");
                if (context.window() != null) {
                    context.window().diffViewChanged(table, selected.name());
                }
                afterChange.run();
                updateButtons.run();
            } catch (RuntimeException ex) {
                showError(dialog, ex, "Could not delete view");
            }
        });
        setDefaultButton.addActionListener(e -> {
            ViewDefinition selected = model.at(tableComponent.getSelectedRow());
            if (selected == null) {
                return;
            }
            try {
                ViewService.setDefaultView(context.workspace(), table, selected.name());
                context.status("Default view set to \"" + selected.name() + "\"");
                afterChange.run();
                updateButtons.run();
            } catch (RuntimeException ex) {
                showError(dialog, ex, "Could not set default view");
            }
        });
        clearDefaultButton.addActionListener(e -> {
            try {
                ViewService.clearDefaultView(context.workspace(), table);
                context.status("Default view cleared; opening the table shows Table");
                afterChange.run();
                updateButtons.run();
            } catch (RuntimeException ex) {
                showError(dialog, ex, "Could not clear default view");
            }
        });
        closeButton.addActionListener(e -> dialog.dispose());

        JPanel buttons = new JPanel(new WrapLayout(FlowLayout.LEFT, UiSizing.px(4), UiSizing.px(2)));
        buttons.add(newButton);
        buttons.add(editButton);
        buttons.add(duplicateButton);
        buttons.add(deleteButton);
        buttons.add(setDefaultButton);
        buttons.add(clearDefaultButton);
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.add(buttons, BorderLayout.CENTER);
        bottom.add(DialogButtons.panel(DialogButtons.cancel(closeButton)), BorderLayout.EAST);

        JLabel hint = new JLabel("<html>The default view opens automatically when this table tab is opened; "
                + "if a default view is broken the tab falls back to Table with a notice. Deleting a default "
                + "view reverts to Table.</html>");
        hint.setBorder(UiSizing.emptyBorder(6, 8, 6, 8));
        JPanel content = new JPanel(new BorderLayout());
        content.add(hint, BorderLayout.NORTH);
        content.add(new JScrollPane(tableComponent), BorderLayout.CENTER);
        content.add(bottom, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        DialogButtons.setDefaultButton(dialog.getRootPane(), closeButton);
        Dialogs.installKeyboard(dialog.getRootPane(), closeButton, dialog::dispose);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(620, 380),
                UiSizing.logicalDimension(860, 520));
        Dialogs.firstFocus(dialog, tableComponent);
        dialog.setLocationRelativeTo(parent);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
    }

    private static void showError(JDialog dialog, RuntimeException error, String title) {
        Dialogs.showError(dialog, title, ViewService.messageOf(error));
    }
}
