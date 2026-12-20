package net.weichware.jtable.app;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import java.awt.GraphicsEnvironment;

/**
 * Last-resort handler for uncaught exceptions: log the stack trace and show a dialog on
 * the EDT when a display is available.
 */
public final class AppErrorHandler {

    private static final Logger LOG = LoggerFactory.getLogger(AppErrorHandler.class);
    private static volatile boolean installed;

    private AppErrorHandler() {
    }

    public static void install() {
        if (installed) {
            return;
        }
        installed = true;
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            LOG.error("Uncaught exception in thread {}", thread.getName(), throwable);
            showDialog("Unexpected error", "An unexpected error occurred: " + describe(throwable));
        });
    }

    public static void showDialog(String title, String message) {
        if (GraphicsEnvironment.isHeadless()) {
            LOG.warn("{}: {}", title, message);
            return;
        }
        Runnable show = () -> JOptionPane.showMessageDialog(null, message, title, JOptionPane.ERROR_MESSAGE);
        if (SwingUtilities.isEventDispatchThread()) {
            show.run();
        } else {
            SwingUtilities.invokeLater(show);
        }
    }

    private static String describe(Throwable throwable) {
        String message = throwable.getMessage();
        return message == null || message.isBlank()
                ? throwable.getClass().getSimpleName()
                : message;
    }
}
