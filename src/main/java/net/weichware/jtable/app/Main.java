package net.weichware.jtable.app;

import com.formdev.flatlaf.FlatLightLaf;
import net.weichware.jtable.config.ConfigLocator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import java.awt.GraphicsEnvironment;

/** Application entry point. */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) {
        ConfigLocator config = ConfigLocator.fromSystem(args);
        try {
            Logging.initialize(config);
        } catch (Exception e) {
            String message = "jtabular could not initialize its log directory/file at "
                    + config.logFile() + ": " + e.getMessage();
            showStartupError(message);
            System.exit(1);
            return;
        }

        Logger log = LoggerFactory.getLogger(Main.class);
        AppErrorHandler.install();
        log.info("Starting jtabular (config dir: {}, portable: {})", config.configDir(), config.isPortable());

        AppContext context;
        try {
            context = AppContext.start(config);
        } catch (Throwable e) {
            log.error("jtabular failed to start", e);
            showStartupError("jtabular could not start: " + AppContext.messageOf(e));
            System.exit(1);
            return;
        }

        SwingUtilities.invokeLater(() -> {
            try {
                MainWindow.setupLookAndFeel(context);
                MainWindow window = new MainWindow(context);
                window.setVisible(true);
                log.info("Main window shown");
            } catch (Throwable e) {
                log.error("Could not create main window", e);
                JOptionPane.showMessageDialog(null, "Could not create main window: " + AppContext.messageOf(e),
                        "jtabular startup error", JOptionPane.ERROR_MESSAGE);
                System.exit(1);
            }
        });
    }

    private static void showStartupError(String message) {
        if (!GraphicsEnvironment.isHeadless()) {
            JOptionPane.showMessageDialog(null, message, "jtabular startup error",
                    JOptionPane.ERROR_MESSAGE);
        }
        System.err.println(message);
    }
}
