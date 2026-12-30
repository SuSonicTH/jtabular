package net.weichware.jtable.ui;

import net.weichware.jtable.app.AppContext;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Component;

/**
 * Immediate-effect manager for driver licenses/downloads. Closing is blocked while a
 * download is in flight so cancellation remains explicit.
 */
public final class DriversManagerDialog {

    private DriversManagerDialog() {
    }

    public static void show(Component parent, AppContext context) {
        JDialog dialog = Dialogs.modal(parent, "Drivers");
        dialog.setDefaultCloseOperation(javax.swing.WindowConstants.DO_NOTHING_ON_CLOSE);
        DriversPanel panel = new DriversPanel(context);
        JButton close = new JButton("Close");
        Runnable closeAttempt = () -> {
            if (panel.isDownloadInProgress()) {
                panel.notifyDownloadInProgress();
                return;
            }
            dialog.dispose();
        };
        close.addActionListener(e -> closeAttempt.run());
        dialog.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosing(java.awt.event.WindowEvent e) {
                closeAttempt.run();
            }
        });
        DialogButtons.setDefaultButton(dialog.getRootPane(), close);
        JPanel buttons = DialogButtons.panel(DialogButtons.cancel(close));
        JPanel content = new JPanel(new BorderLayout());
        content.add(panel, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        UiSizing.fitWindow(dialog, UiSizing.logicalDimension(680, 420),
                UiSizing.logicalDimension(860, 560));
        Dialogs.installKeyboard(dialog.getRootPane(), close, closeAttempt);
        Dialogs.firstFocus(dialog, panel);
        dialog.setLocationRelativeTo(parent);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            dialog.setVisible(true);
        }
    }
}
