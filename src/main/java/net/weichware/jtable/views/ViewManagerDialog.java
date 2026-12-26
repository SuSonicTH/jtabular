package net.weichware.jtable.views;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.grid.TableTab;
import net.weichware.jtable.model.TableRef;

import net.weichware.jtable.ui.UiSizing;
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
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = new JDialog(owner, "Views — " + table.displayName(), JDialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        ManagerModel model = new ManagerModel();
        JTable tableComponent = new JTable(model);
        tableComponent.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        UiSizing.setRowHeight(tableComponent, 24);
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
                JOptionPane.showMessageDialog(dialog, ViewService.messageOf(e), "Could not load views",
                        JOptionPane.WARNING_MESSAGE);
            }
        };
        reload[0].run();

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

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 4));
        buttons.add(newButton);
        buttons.add(editButton);
        buttons.add(duplicateButton);
        buttons.add(deleteButton);
        buttons.add(setDefaultButton);
        buttons.add(clearDefaultButton);
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.add(buttons, BorderLayout.WEST);
        JPanel closePanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 4));
        closePanel.add(closeButton);
        bottom.add(closePanel, BorderLayout.EAST);

        JLabel hint = new JLabel("<html>The default view opens automatically when this table tab is opened; "
                + "if a default view is broken the tab falls back to Table with a notice. Deleting a default "
                + "view reverts to Table.</html>");
        hint.setBorder(UiSizing.emptyBorder(6, 8, 6, 8));
        JPanel content = new JPanel(new BorderLayout());
        content.add(hint, BorderLayout.NORTH);
        content.add(new JScrollPane(tableComponent), BorderLayout.CENTER);
        content.add(bottom, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        UiSizing.setWindowPreferredSize(dialog, 820, 420);
        dialog.pack();
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
    }

    private static void showError(JDialog dialog, RuntimeException error, String title) {
        JOptionPane.showMessageDialog(dialog, ViewService.messageOf(error), title, JOptionPane.WARNING_MESSAGE);
    }
}
