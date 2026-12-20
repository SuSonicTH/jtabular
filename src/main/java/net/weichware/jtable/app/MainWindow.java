package net.weichware.jtable.app;

import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLightLaf;
import net.weichware.jtable.config.ConfigLocator;

import javax.swing.BorderFactory;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.WindowConstants;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.nio.file.Path;

/**
 * M0 shell: FlatLaf main window with menu bar, hideable side panels, central tabbed
 * area and status bar. Project/table functionality arrives in M1.
 */
public final class MainWindow extends JFrame {

    private final ConfigLocator config;
    private final JTabbedPane tabs = new JTabbedPane();
    private final JPanel leftPanel = createSidePanel("Explorer", createPlaceholderTree());
    private final JPanel rightPanel = createSidePanel("Properties", createPropertiesPlaceholder());
    private final JLabel statusLabel = new JLabel("Ready");
    private final JLabel configLabel = new JLabel();
    private final JPanel statusBar = createStatusBar();
    private JCheckBoxMenuItem leftPanelItem;
    private JCheckBoxMenuItem rightPanelItem;
    private boolean darkTheme;

    public MainWindow(ConfigLocator config) {
        super("jtabular");
        this.config = config;
        configLabel.setText("Config: " + config.configDir());
        setDefaultCloseOperation(WindowConstants.EXIT_ON_CLOSE);
        setMinimumSize(new Dimension(800, 500));
        setPreferredSize(new Dimension(1200, 800));

        setJMenuBar(createMenuBar());
        setLayout(new BorderLayout());
        add(createCenter(), BorderLayout.CENTER);
        add(statusBar, BorderLayout.SOUTH);

        pack();
        setLocationRelativeTo(null);
    }

    private JMenuBar createMenuBar() {
        JMenuBar menuBar = new JMenuBar();

        JMenu fileMenu = new JMenu("File");
        fileMenu.setMnemonic(KeyEvent.VK_F);
        JMenuItem exitItem = new JMenuItem("Exit");
        exitItem.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_Q, InputEvent.CTRL_DOWN_MASK));
        exitItem.addActionListener(e -> dispatchEvent(new java.awt.event.WindowEvent(this, java.awt.event.WindowEvent.WINDOW_CLOSING)));
        fileMenu.add(exitItem);
        menuBar.add(fileMenu);

        JMenu viewMenu = new JMenu("View");
        viewMenu.setMnemonic(KeyEvent.VK_V);
        leftPanelItem = new JCheckBoxMenuItem("Left Panel", true);
        leftPanelItem.addActionListener(e -> leftPanel.setVisible(leftPanelItem.isSelected()));
        rightPanelItem = new JCheckBoxMenuItem("Right Panel", true);
        rightPanelItem.addActionListener(e -> rightPanel.setVisible(rightPanelItem.isSelected()));
        viewMenu.add(leftPanelItem);
        viewMenu.add(rightPanelItem);
        viewMenu.addSeparator();
        JMenuItem themeItem = new JMenuItem("Toggle Light/Dark Theme");
        themeItem.addActionListener(e -> toggleTheme());
        viewMenu.add(themeItem);
        menuBar.add(viewMenu);

        JMenu helpMenu = new JMenu("Help");
        JMenuItem aboutItem = new JMenuItem("About jtabular");
        aboutItem.addActionListener(e -> JOptionPane.showMessageDialog(this,
                "jtabular\nNative tabular data tool (M0 shell)",
                "About jtabular", JOptionPane.INFORMATION_MESSAGE));
        helpMenu.add(aboutItem);
        menuBar.add(helpMenu);
        return menuBar;
    }

    private JPanel createCenter() {
        JPanel center = new JPanel(new BorderLayout());
        leftPanel.setPreferredSize(new Dimension(220, 0));
        rightPanel.setPreferredSize(new Dimension(240, 0));
        center.add(leftPanel, BorderLayout.WEST);
        center.add(tabs, BorderLayout.CENTER);
        center.add(rightPanel, BorderLayout.EAST);
        return center;
    }

    private static JPanel createSidePanel(String title, java.awt.Component content) {
        JPanel panel = new JPanel(new BorderLayout());
        JLabel header = new JLabel(title);
        header.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        header.setFont(header.getFont().deriveFont(Font.BOLD));
        panel.add(header, BorderLayout.NORTH);
        panel.add(new JScrollPane(content), BorderLayout.CENTER);
        panel.setBorder(sidePanelBorder());
        return panel;
    }

    private static javax.swing.border.Border sidePanelBorder() {
        return BorderFactory.createMatteBorder(0, 0, 0, 1, UIManager.getColor("Component.borderColor"));
    }

    private static JTree createPlaceholderTree() {
        DefaultMutableTreeNode root = new DefaultMutableTreeNode("Project");
        return new JTree(new DefaultTreeModel(root));
    }

    private static JLabel createPropertiesPlaceholder() {
        JLabel label = new JLabel("No selection");
        label.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        label.setVerticalAlignment(JLabel.TOP);
        return label;
    }

    private JPanel createStatusBar() {
        JPanel bar = new JPanel(new BorderLayout(12, 0));
        bar.setBorder(statusBarBorder());
        bar.add(statusLabel, BorderLayout.WEST);
        bar.add(configLabel, BorderLayout.EAST);
        return bar;
    }

    private static javax.swing.border.Border statusBarBorder() {
        return BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, UIManager.getColor("Component.borderColor")),
                BorderFactory.createEmptyBorder(4, 8, 4, 8));
    }

    private void toggleTheme() {
        darkTheme = !darkTheme;
        if (darkTheme) {
            FlatDarkLaf.setup();
        } else {
            FlatLightLaf.setup();
        }
        SwingUtilities.updateComponentTreeUI(this);
        applyThemeBorders();
    }

    private void applyThemeBorders() {
        leftPanel.setBorder(sidePanelBorder());
        rightPanel.setBorder(sidePanelBorder());
        statusBar.setBorder(statusBarBorder());
        revalidate();
        repaint();
    }

    /** Sets the status bar message (M0 tests/manual verification). */
    public void setStatus(String message) {
        statusLabel.setText(message);
    }

    public Path configDir() {
        return config.configDir();
    }
}
