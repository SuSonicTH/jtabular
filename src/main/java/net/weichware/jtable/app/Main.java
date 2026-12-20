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
            if (!GraphicsEnvironment.isHeadless()) {
                JOptionPane.showMessageDialog(null, message, "jtabular startup error",
                        JOptionPane.ERROR_MESSAGE);
            }
            System.err.println(message);
            System.exit(1);
            return;
        }

        Logger log = LoggerFactory.getLogger(Main.class);
        AppErrorHandler.install();
        log.info("Starting jtabular (config dir: {}, portable: {})", config.configDir(), config.isPortable());

        SwingUtilities.invokeLater(() -> {
            FlatLightLaf.setup();
            MainWindow window = new MainWindow(config);
            window.setVisible(true);
            log.info("Main window shown");
        });
    }
}
