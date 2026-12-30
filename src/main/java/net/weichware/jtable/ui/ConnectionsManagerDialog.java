package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Component;

/**
 * Immediate-effect manager for connection profiles and credential status. Edits apply as
 * soon as they are confirmed in their own dialogs, so this window has only Close.
 */
public final class ConnectionsManagerDialog {

    private ConnectionsManagerDialog() {
    }

    public static void show(Component parent, AppContext context) {
        JDialog dialog = Dialogs.modal(parent, "Connections");
        ConnectionsPanel panel = new ConnectionsPanel(context);
        JButton close = new JButton("Close");
        close.addActionListener(e -> dialog.dispose());
        DialogButtons.setDefaultButton(dialog.getRootPane(), close);
        JPanel buttons = DialogButtons.panel(DialogButtons.cancel(close));
        JPanel content = new JPanel(new BorderLayout());
        content.add(panel, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(640, 400),
                UiSizing.logicalDimension(820, 540));
        Dialogs.installKeyboard(dialog.getRootPane(), close, dialog::dispose);
        Dialogs.firstFocus(dialog, panel);
        dialog.setLocationRelativeTo(parent);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
    }
}
