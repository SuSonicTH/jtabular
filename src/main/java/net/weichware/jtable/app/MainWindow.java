package net.weichware.jtable.app;

import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLightLaf;
import net.weichware.jtable.config.ColumnDisplayLayout;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.grid.ResultSource;
import net.weichware.jtable.grid.TableSource;
import net.weichware.jtable.grid.TableTab;
import net.weichware.jtable.model.TableAlterService;
import net.weichware.jtable.model.TableAdminService;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.pivot.PivotDefinition;
import net.weichware.jtable.pivot.PivotManagerDialog;
import net.weichware.jtable.pivot.PivotService;
import net.weichware.jtable.pivot.PivotTab;
import net.weichware.jtable.pivot.ResolvedSource;
import net.weichware.jtable.diff.DiffDefinition;
import net.weichware.jtable.diff.DiffDefinitionRepository;
import net.weichware.jtable.diff.DiffResultSession;
import net.weichware.jtable.diff.DiffSetupController;
import net.weichware.jtable.diff.DiffSetupDialog;
import net.weichware.jtable.diff.DiffSource;
import net.weichware.jtable.diff.DiffTab;
import net.weichware.jtable.diff.DiffKeyProblem;
import net.weichware.jtable.diff.KeyFallbackDialog;
import net.weichware.jtable.query.SqlConsolePanel;
import net.weichware.jtable.query.SqlExecutionService;
import net.weichware.jtable.storage.ProjectFiles;
import net.weichware.jtable.ui.ColumnDisplaySettingsDialog;
import net.weichware.jtable.ui.CsvWizardDialog;
import net.weichware.jtable.ui.DocumentationWindow;
import net.weichware.jtable.ui.ExportDialog;
import net.weichware.jtable.ui.FixedWidthImportWizardDialog;
import net.weichware.jtable.ui.ForeignImportWizardDialog;
import net.weichware.jtable.ui.IndexManagerDialog;
import net.weichware.jtable.ui.TableModificationDialog;
import net.weichware.jtable.ui.NewTableDialog;
import net.weichware.jtable.ui.ProjectFileFilter;
import net.weichware.jtable.ui.SettingsDialog;
import net.weichware.jtable.ui.SqlImportDialog;
import net.weichware.jtable.ui.StructuredImportWizardDialog;
import net.weichware.jtable.ui.WorkbookExportDialog;
import net.weichware.jtable.ui.UiSizing;
import net.weichware.jtable.ui.UiZoomInput;
import net.weichware.jtable.ui.UiZoomMenu;
import net.weichware.jtable.io.ImportFormat;
import net.weichware.jtable.views.ViewDefinition;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.event.MenuEvent;
import javax.swing.event.MenuListener;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.WindowConstants;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Frame;
import java.awt.GraphicsEnvironment;
import java.awt.GridLayout;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

/**
 * Main application window: menu bar, toolbar-backed table tabs, explorer side panel,
 * status bar, lifecycle prompts and persisted UI state.
 */
public final class MainWindow extends JFrame {

    private static final String UI_THEME = "ui.theme";
    private static final String UI_LEFT = "ui.leftPanel";
    private static final String UI_SQL_DOCK = "ui.sqlDock";
    private static final String UI_BOUNDS = "ui.windowBounds";

    private final AppContext context;
    private final JTabbedPane tabs = new JTabbedPane();
    private final List<TableTab> tableTabs = new ArrayList<>();
    private final List<TableTab> resultTabs = new ArrayList<>();
    private final List<PivotTab> pivotTabs = new ArrayList<>();
    private final Map<PivotTab, JLabel> pivotTitleLabels = new LinkedHashMap<>();
    private final List<DiffTab> diffTabs = new ArrayList<>();
    private final Map<DiffTab, JLabel> diffTitleLabels = new LinkedHashMap<>();
    private final java.util.Set<DiffSetupController> activeDiffControllers = new java.util.LinkedHashSet<>();
    private final Map<TableRef, TableTab> tabsByRef = new LinkedHashMap<>();
    private int resultTabCounter;

    private final JPanel leftPanelContainer;
    private final JPanel statusBar;
    private final JLabel statusLabel = new JLabel("Ready");
    private final JLabel stateLabel = new JLabel(" ");
    private final JLabel configLabel = new JLabel();

    private record ExplorerView(TableRef table, String viewName) {
    }

    private record ExplorerDiff(TableRef tableA, String diffName) {
    }

    private final DefaultMutableTreeNode rootNode = new DefaultMutableTreeNode("Project");
    private final DefaultTreeModel treeModel = new DefaultTreeModel(rootNode);
    private final JTree explorerTree = new JTree(treeModel);
    private final JLabel emptyHint = new JLabel("<html><center>No tables yet.<br>Use <b>Table → New Table…</b><br>"
            + "or <b>File → Import → CSV/TSV…</b></center></html>");

    private JCheckBoxMenuItem leftPanelItem;
    private JCheckBoxMenuItem darkThemeItem;
    private JMenuItem newProjectItem;
    private JMenuItem openItem;
    private JMenuItem saveItem;
    private JMenuItem saveAsItem;
    private JMenuItem importItem;
    private JMenuItem importFixedWidthItem;
    private JMenuItem importAutoItem;
    private JMenuItem importJsonItem;
    private JMenuItem importXlsxItem;
    private JMenuItem importSqlItem;
    private JMenuItem importForeignItem;
    private JMenuItem exportItem;
    private JMenuItem exportWorkbookItem;
    private JMenuItem resolveSqlImportItem;
    private JMenuItem closeProjectItem;
    private JMenuItem exitItem;
    private JMenuItem newTableItem;
    private JMenuItem modifyTableItem;
    private JMenuItem renameTableItem;
    private JMenuItem deleteTableItem;
    private JMenuItem indexManagerItem;
    private JMenuItem addRowItem;
    private JMenuItem deleteRowsItem;
    private JMenuItem clearFiltersItem;
    private JMenuItem clearSortItem;
    private JMenuItem copyCellsItem;
    private JMenuItem displaySettingsMenuItem;
    private JMenuItem manageViewsItem;
    private JMenuItem settingsItem;
    private JCheckBoxMenuItem sqlDockItem;
    private static boolean zoomInputInstalled;
    private JMenu recentMenu;
    private JSplitPane verticalSplit;
    private SqlConsolePanel sqlConsolePanel;
    private DocumentationWindow documentationWindow;

    private boolean darkTheme;
    private boolean updatingUi;
    private boolean pendingWaiterActive;
    private Runnable pendingContinuation;
    private javax.swing.Timer pendingWaitTimer;

    static final KeyStroke TOGGLE_EXPLORER_ACCELERATOR =
            KeyStroke.getKeyStroke(KeyEvent.VK_E, InputEvent.ALT_DOWN_MASK);
    static final KeyStroke TOGGLE_SQL_CONSOLE_ACCELERATOR =
            KeyStroke.getKeyStroke(KeyEvent.VK_S, InputEvent.ALT_DOWN_MASK);

    public MainWindow(AppContext context) {
        super("jtabular");
        this.context = context;
        context.attachWindow(this);
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        UiSizing.bindFrameConstraints(this, 800, 500, 1200, 800);

        loadPreferences();
        setJMenuBar(createMenuBar());
        setLayout(new BorderLayout());
        leftPanelContainer = createSidePanel("Explorer", createExplorerContent());
        add(createMainContent(), BorderLayout.CENTER);
        add(statusBar = createStatusBar(), BorderLayout.SOUTH);
        applyPanelVisibility();
        restoreWindowBounds();

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                requestExit();
            }
        });
        tabs.addChangeListener(e -> {
            if (!updatingUi) {
                updateActiveStateLabel();
                updateActions();
            }
        });
        configLabel.setText("Config: " + context.config().configDir());
        refreshExplorer();
        updateTitle();
        updateActions();
        updateRecentMenu();
        applyThemeBorders();
        String warning = context.startupWarning();
        if (warning == null) {
            warning = context.settingsStore().drainReadWarning().orElse(null);
        }
        if (warning != null) {
            setStatusMessage(warning);
        }
    }

    private void loadPreferences() {
        String savedTheme = context.uiState(UI_THEME, "light");
        darkTheme = "dark".equalsIgnoreCase(savedTheme);
    }

    /** Installs the saved FlatLaf theme before the window is constructed. */
    public static void setupLookAndFeel(AppContext context) {
        String theme = context.uiState(UI_THEME, "light");
        if ("dark".equalsIgnoreCase(theme)) {
            FlatDarkLaf.setup();
        } else {
            FlatLightLaf.setup();
        }
        context.zoom().configureBeforeUiConstruction();
        if (!zoomInputInstalled) {
            UiZoomInput.install(context.zoom());
            zoomInputInstalled = true;
        }
    }


    private JMenuBar createMenuBar() {
        JMenuBar menuBar = new JMenuBar();
        int mask = menuShortcutMask();

        JMenu fileMenu = new JMenu("File");
        fileMenu.setMnemonic(KeyEvent.VK_F);
        newProjectItem = new JMenuItem("New Project");
        newProjectItem.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_N, mask));
        newProjectItem.addActionListener(e -> requestNewProject());
        fileMenu.add(newProjectItem);
        openItem = new JMenuItem("Open…");
        openItem.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_O, mask));
        openItem.addActionListener(e -> requestOpenProject());
        fileMenu.add(openItem);
        recentMenu = new JMenu("Open Recent");
        fileMenu.add(recentMenu);
        fileMenu.addSeparator();
        saveItem = new JMenuItem("Save");
        saveItem.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_S, mask));
        saveItem.addActionListener(e -> requestSave());
        fileMenu.add(saveItem);
        saveAsItem = new JMenuItem("Save As…");
        saveAsItem.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_S, mask | InputEvent.SHIFT_DOWN_MASK));
        saveAsItem.addActionListener(e -> requestSaveAs());
        fileMenu.add(saveAsItem);
        fileMenu.addSeparator();
        ImportMenu importMenu = new ImportMenu(this::requestImportCsv, this::requestImportFixedWidth,
                this::requestImportAutoDetect,
                () -> requestImportStructured(ImportFormat.JSON),
                () -> requestImportStructured(ImportFormat.XLSX),
                this::requestImportSql, this::requestImportForeign);
        importItem = importMenu.csvItem;
        importFixedWidthItem = importMenu.fixedWidthItem;
        importAutoItem = importMenu.autoItem;
        importJsonItem = importMenu.jsonItem;
        importXlsxItem = importMenu.xlsxItem;
        importSqlItem = importMenu.sqlItem;
        importForeignItem = importMenu.foreignItem;
        fileMenu.add(importMenu.menu);
        exportItem = new JMenuItem("Export…");
        exportItem.addActionListener(e -> requestExport());
        fileMenu.add(exportItem);
        exportWorkbookItem = new JMenuItem("Export Workbook (XLSX)…");
        exportWorkbookItem.addActionListener(e -> requestExportWorkbook());
        fileMenu.add(exportWorkbookItem);
        resolveSqlImportItem = new JMenuItem("Resolve SQL Import…");
        resolveSqlImportItem.addActionListener(e -> resolveSqlPartialStateIfNeeded());
        fileMenu.add(resolveSqlImportItem);
        fileMenu.addSeparator();
        closeProjectItem = new JMenuItem("Close Project");
        closeProjectItem.addActionListener(e -> requestCloseProject());
        fileMenu.add(closeProjectItem);
        fileMenu.addSeparator();
        settingsItem = new JMenuItem("Settings…");
        settingsItem.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_COMMA, mask));
        settingsItem.addActionListener(e -> requestSettings());
        fileMenu.add(settingsItem);
        fileMenu.addSeparator();
        exitItem = new JMenuItem("Exit");
        exitItem.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_Q, mask));
        exitItem.addActionListener(e -> requestExit());
        fileMenu.add(exitItem);
        menuBar.add(fileMenu);

        JMenu tableMenu = new JMenu("Table");
        tableMenu.setMnemonic(KeyEvent.VK_T);
        newTableItem = new JMenuItem("New Table…");
        newTableItem.addActionListener(e -> {
            if (!context.isLifecycleBusy() && !pendingWaiterActive) {
                runAfterPendingEdits(() -> {
                    if (!context.isLifecycleBusy()) {
                        NewTableDialog.show(this, context);
                    }
                });
            }
        });
        tableMenu.add(newTableItem);
        modifyTableItem = new JMenuItem("Modify Table…");
        modifyTableItem.addActionListener(e -> requestModifyTable());
        tableMenu.add(modifyTableItem);
        renameTableItem = new JMenuItem("Rename Table…");
        renameTableItem.addActionListener(e -> requestRenameTable());
        tableMenu.add(renameTableItem);
        deleteTableItem = new JMenuItem("Delete Table…");
        deleteTableItem.addActionListener(e -> requestDeleteTable());
        tableMenu.add(deleteTableItem);
        indexManagerItem = new JMenuItem("Index Manager…");
        indexManagerItem.addActionListener(e -> requestIndexManager());
        tableMenu.add(indexManagerItem);
        tableMenu.addSeparator();
        addRowItem = new JMenuItem("Add Row");
        addRowItem.addActionListener(e -> triggerActive(tab -> tab.addButton().doClick()));
        tableMenu.add(addRowItem);
        deleteRowsItem = new JMenuItem("Delete Rows");
        deleteRowsItem.addActionListener(e -> triggerActive(tab -> tab.deleteButton().doClick()));
        tableMenu.add(deleteRowsItem);
        tableMenu.addSeparator();
        clearFiltersItem = new JMenuItem("Clear Filters");
        clearFiltersItem.addActionListener(e -> triggerActive(tab -> tab.clearFiltersButton().doClick()));
        tableMenu.add(clearFiltersItem);
        clearSortItem = new JMenuItem("Clear Sort");
        clearSortItem.addActionListener(e -> triggerActive(tab -> tab.clearSortButton().doClick()));
        tableMenu.add(clearSortItem);
        tableMenu.addSeparator();
        copyCellsItem = new JMenuItem("Copy Cells");
        copyCellsItem.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_C, mask));
        copyCellsItem.addActionListener(e -> triggerActive(TableTab::copySelectedCells));
        tableMenu.add(copyCellsItem);
        displaySettingsMenuItem = new JMenuItem("Column Display Settings…");
        displaySettingsMenuItem.addActionListener(e -> requestDisplaySettings());
        tableMenu.add(displaySettingsMenuItem);
        manageViewsItem = new JMenuItem("Manage Views…");
        manageViewsItem.addActionListener(e -> triggerActive(tab -> {
            if (!tab.isResultTab() && !context.isLifecycleBusy()) {
                tab.viewsButton().doClick();
            }
        }));
        tableMenu.add(manageViewsItem);
        JMenuItem compareTablesItem = new JMenuItem("Compare Tables…");
        compareTablesItem.addActionListener(e -> {
            if (!context.isLifecycleBusy() && !pendingWaiterActive) {
                runAfterPendingEdits(() -> {
                    if (!context.isLifecycleBusy()) {
                        DiffSetupDialog.show(this, context, null, null, null);
                    }
                });
            }
        });
        tableMenu.add(compareTablesItem);
        menuBar.add(tableMenu);

        JMenu pivotMenu = new JMenu("Pivot");
        pivotMenu.setMnemonic(KeyEvent.VK_P);
        pivotMenu.addMenuListener(new MenuListener() {
            @Override
            public void menuSelected(MenuEvent e) {
                rebuildPivotMenu(pivotMenu);
            }

            @Override
            public void menuDeselected(MenuEvent e) {
            }

            @Override
            public void menuCanceled(MenuEvent e) {
            }
        });
        menuBar.add(pivotMenu);

        JMenu viewMenu = new JMenu("View");
        viewMenu.setMnemonic(KeyEvent.VK_V);
        leftPanelItem = new JCheckBoxMenuItem("Left Panel", true);
        leftPanelItem.setAccelerator(TOGGLE_EXPLORER_ACCELERATOR);
        leftPanelItem.addActionListener(e -> {
            if (updatingUi) {
                return;
            }
            setLeftPanelVisible(leftPanelItem.isSelected(), true);
            revalidate();
        });
        viewMenu.add(leftPanelItem);
        sqlDockItem = new JCheckBoxMenuItem("SQL Console",
                "true".equalsIgnoreCase(context.uiState(UI_SQL_DOCK, "false")));
        sqlDockItem.setAccelerator(TOGGLE_SQL_CONSOLE_ACCELERATOR);
        sqlDockItem.addActionListener(e -> {
            if (updatingUi) {
                return;
            }
            setSqlDockVisible(sqlDockItem.isSelected(), true);
        });
        viewMenu.add(sqlDockItem);
        viewMenu.addSeparator();
        viewMenu.add(UiZoomMenu.create(context.zoom()));
        viewMenu.addSeparator();
        darkThemeItem = new JCheckBoxMenuItem("Dark Theme", darkTheme);
        darkThemeItem.addActionListener(e -> {
            if (!updatingUi) {
                setDarkTheme(darkThemeItem.isSelected());
            }
        });
        viewMenu.add(darkThemeItem);
        menuBar.add(viewMenu);

        JMenu helpMenu = new JMenu("Help");
        helpMenu.setMnemonic(KeyEvent.VK_H);
        JMenuItem documentationItem = new JMenuItem("Documentation");
        documentationItem.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_F1, 0));
        documentationItem.addActionListener(e -> openDocumentation());
        helpMenu.add(documentationItem);
        helpMenu.addSeparator();
        JMenuItem aboutItem = new JMenuItem("About jtabular");
        aboutItem.addActionListener(e -> JOptionPane.showMessageDialog(this,
                "jtabular " + versionString() + "\nNative tabular data tool (M6)",
                "About jtabular", JOptionPane.INFORMATION_MESSAGE));
        helpMenu.add(aboutItem);
        menuBar.add(helpMenu);
        return menuBar;
    }

    /** Opens the documentation browser, or raises the existing documentation window. */
    public void openDocumentation() {
        if (documentationWindow != null && documentationWindow.isDisplayable()) {
            int state = documentationWindow.getExtendedState();
            if ((state & Frame.ICONIFIED) != 0) {
                documentationWindow.setExtendedState(DocumentationWindow.stateAfterRaise(state));
            }
            documentationWindow.toFront();
            documentationWindow.requestFocus();
            return;
        }
        DocumentationWindow window = new DocumentationWindow(context, this);
        window.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent e) {
                if (documentationWindow == window) {
                    documentationWindow = null;
                }
            }
        });
        documentationWindow = window;
        window.setVisible(true);
    }

    private static int menuShortcutMask() {
        try {
            return Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
        } catch (RuntimeException e) {
            return InputEvent.CTRL_DOWN_MASK;
        }
    }

    private static String versionString() {
        String version = MainWindow.class.getPackage().getImplementationVersion();
        return version == null || version.isBlank() ? "0.1.0-SNAPSHOT" : version;
    }

    private JComponent createMainContent() {
        JPanel center = createCenter();
        sqlConsolePanel = new SqlConsolePanel(context, this::executeSqlFromConsole);
        sqlConsolePanel.setCloseAction(() -> setSqlDockVisible(false, true));
        verticalSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, center, sqlConsolePanel);
        verticalSplit.setResizeWeight(0.72);
        verticalSplit.setContinuousLayout(true);
        verticalSplit.setOneTouchExpandable(false);
        verticalSplit.setBorder(BorderFactory.createEmptyBorder());
        boolean visible = "true".equalsIgnoreCase(context.uiState(UI_SQL_DOCK, "false"));
        sqlConsolePanel.setVisible(visible);
        if (visible) {
            SwingUtilities.invokeLater(() -> verticalSplit.setDividerLocation(0.72));
        }
        return verticalSplit;
    }

    private void setSqlDockVisible(boolean show, boolean persist) {
        if (sqlConsolePanel != null) {
            sqlConsolePanel.setVisible(show);
            if (show && verticalSplit != null) {
                verticalSplit.setDividerLocation(0.72);
            }
        }
        if (sqlDockItem != null && sqlDockItem.isSelected() != show) {
            updatingUi = true;
            try {
                sqlDockItem.setSelected(show);
            } finally {
                updatingUi = false;
            }
        }
        if (verticalSplit != null) {
            verticalSplit.revalidate();
            verticalSplit.repaint();
        }
        if (persist) {
            context.saveUiState(UI_SQL_DOCK, Boolean.toString(show));
        }
    }

    private JPanel createCenter() {
        UiSizing.setPreferredSize(leftPanelContainer, 220, 0);
        JPanel center = new JPanel(new BorderLayout());
        center.add(leftPanelContainer, BorderLayout.WEST);
        center.add(tabs, BorderLayout.CENTER);
        return center;
    }

    private void setLeftPanelVisible(boolean show, boolean persist) {
        leftPanelContainer.setVisible(show);
        if (leftPanelItem != null && leftPanelItem.isSelected() != show) {
            updatingUi = true;
            try {
                leftPanelItem.setSelected(show);
            } finally {
                updatingUi = false;
            }
        }
        if (persist) {
            context.saveUiState(UI_LEFT, Boolean.toString(show));
        }
        revalidate();
        repaint();
    }

    private JPanel createSidePanel(String title, java.awt.Component content) {
        JPanel panel = new JPanel(new BorderLayout());
        JLabel headerLabel = new JLabel(title);
        headerLabel.setFont(headerLabel.getFont().deriveFont(Font.BOLD));
        JButton closeButton = new JButton("×");
        closeButton.setToolTipText("Hide " + title);
        closeButton.setFocusable(false);
        closeButton.setBorder(UiSizing.emptyBorder(0, 4, 0, 4));
        closeButton.setContentAreaFilled(false);
        closeButton.setOpaque(false);
        UiSizing.setMargin(closeButton, 0, 0, 0, 0);
        closeButton.addActionListener(e -> setLeftPanelVisible(false, true));
        JPanel header = new JPanel(new BorderLayout());
        header.setBorder(UiSizing.emptyBorder(6, 8, 6, 4));
        header.add(headerLabel, BorderLayout.CENTER);
        header.add(closeButton, BorderLayout.EAST);
        panel.add(header, BorderLayout.NORTH);
        panel.add(content, BorderLayout.CENTER);
        return panel;
    }

    private javax.swing.border.Border sidePanelBorder(boolean left) {
        Color border = UIManager.getColor("Component.borderColor");
        if (border == null) {
            border = Color.GRAY;
        }
        return left ? BorderFactory.createMatteBorder(0, 0, 0, 1, border)
                : BorderFactory.createMatteBorder(0, 1, 0, 0, border);
    }

    private JPanel createExplorerContent() {
        JPanel panel = new JPanel(new BorderLayout());
        rootNode.setUserObject("Project");
        explorerTree.setRootVisible(true);
        explorerTree.setShowsRootHandles(true);
        explorerTree.setCellRenderer(new DefaultTreeCellRenderer() {
            @Override
            public java.awt.Component getTreeCellRendererComponent(JTree tree, Object value, boolean sel,
                                                                  boolean expanded, boolean leaf, int row,
                                                                  boolean hasFocus) {
                Object display = value;
                if (value instanceof DefaultMutableTreeNode node) {
                    Object user = node.getUserObject();
                    if (user instanceof TableRef ref) {
                        display = ref.displayName();
                    } else if (user instanceof ExplorerView view) {
                        display = view.viewName();
                    } else if (user instanceof ExplorerDiff diff) {
                        display = "Diff: " + diff.diffName();
                    }
                }
                return super.getTreeCellRendererComponent(tree, display, sel, expanded, leaf, row, hasFocus);
            }
        });
        explorerTree.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e)) {
                    TreePath path = explorerTree.getPathForLocation(e.getX(), e.getY());
                    if (path != null && path.getLastPathComponent() instanceof DefaultMutableTreeNode node) {
                        Object user = node.getUserObject();
                        if (user instanceof TableRef ref) {
                            context.openTable(ref);
                        } else if (user instanceof ExplorerView view) {
                            context.openTable(view.table(), view.viewName());
                        } else if (user instanceof ExplorerDiff diff) {
                            openSavedDiff(diff.tableA(), diff.diffName());
                        }
                    }
                }
            }

            @Override
            public void mousePressed(MouseEvent e) {
                maybeExplorerPopup(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                maybeExplorerPopup(e);
            }
        });
        emptyHint.setHorizontalAlignment(JLabel.CENTER);
        emptyHint.setBorder(UiSizing.emptyBorder(16, 8, 16, 8));
        emptyHint.setForeground(UIManager.getColor("Label.disabledForeground"));
        panel.add(new JScrollPane(explorerTree), BorderLayout.CENTER);
        panel.add(emptyHint, BorderLayout.SOUTH);
        return panel;
    }

    private void maybeExplorerPopup(MouseEvent e) {
        if (!e.isPopupTrigger()) {
            return;
        }
        TreePath path = explorerTree.getPathForLocation(e.getX(), e.getY());
        TableRef ref = null;
        String viewName = null;
        ExplorerDiff diff = null;
        if (path != null) {
            explorerTree.setSelectionPath(path);
            if (path.getLastPathComponent() instanceof DefaultMutableTreeNode node) {
                if (node.getUserObject() instanceof TableRef tableRef) {
                    ref = tableRef;
                } else if (node.getUserObject() instanceof ExplorerView view) {
                    ref = view.table();
                    viewName = view.viewName();
                } else if (node.getUserObject() instanceof ExplorerDiff explorerDiff) {
                    ref = explorerDiff.tableA();
                    diff = explorerDiff;
                }
            }
        }
        JPopupMenu menu = new JPopupMenu();
        JMenuItem newTable = new JMenuItem("New Table…");
        newTable.setEnabled(!context.isLifecycleBusy());
        newTable.addActionListener(a -> NewTableDialog.show(this, context));
        menu.add(newTable);
        JMenuItem open = new JMenuItem("Open");
        open.setEnabled(ref != null && !context.isLifecycleBusy());
        TableRef target = ref;
        String targetView = viewName;
        open.addActionListener(a -> {
            if (target != null) {
                if (targetView != null) {
                    context.openTable(target, targetView);
                } else {
                    context.openTable(target);
                }
            }
        });
        menu.add(open);
        if (diff != null) {
            ExplorerDiff targetDiff = diff;
            JMenuItem openDiff = new JMenuItem("Open Diff");
            openDiff.setEnabled(!context.isLifecycleBusy());
            openDiff.addActionListener(a -> openSavedDiff(targetDiff.tableA(), targetDiff.diffName()));
            menu.add(openDiff);
            JMenuItem renameDiff = new JMenuItem("Rename Diff…");
            renameDiff.setEnabled(!context.isLifecycleBusy());
            renameDiff.addActionListener(a -> requestRenameDiff(targetDiff.tableA(), targetDiff.diffName()));
            menu.add(renameDiff);
            JMenuItem deleteDiff = new JMenuItem("Delete Diff");
            deleteDiff.setEnabled(!context.isLifecycleBusy());
            deleteDiff.addActionListener(a -> requestDeleteDiff(targetDiff.tableA(), targetDiff.diffName()));
            menu.add(deleteDiff);
        } else if (ref != null) {
            TableRef compareTable = ref;
            String compareView = viewName;
            JMenuItem compareWith = new JMenuItem("Compare with…");
            compareWith.setEnabled(!context.isLifecycleBusy());
            compareWith.addActionListener(a -> openCompareWith(compareTable, compareView));
            menu.add(compareWith);
        }
        menu.show(explorerTree, e.getX(), e.getY());
    }

    private JPanel createStatusBar() {
        JPanel bar = new JPanel(new BorderLayout(12, 0));
        bar.add(statusLabel, BorderLayout.WEST);
        stateLabel.setHorizontalAlignment(JLabel.CENTER);
        bar.add(stateLabel, BorderLayout.CENTER);
        bar.add(configLabel, BorderLayout.EAST);
        return bar;
    }

    private void applyPanelVisibility() {
        updatingUi = true;
        try {
            boolean left = !"false".equalsIgnoreCase(context.uiState(UI_LEFT, "true"));
            setLeftPanelVisible(left, false);
            if (darkThemeItem != null) {
                darkThemeItem.setSelected(darkTheme);
            }
        } finally {
            updatingUi = false;
        }
    }

    private void restoreWindowBounds() {
        String stored = context.uiState(UI_BOUNDS, "");
        boolean restored = false;
        if (stored != null && !stored.isBlank()) {
            String[] parts = stored.split(",");
            if (parts.length == 4) {
                try {
                    int x = Integer.parseInt(parts[0].trim());
                    int y = Integer.parseInt(parts[1].trim());
                    int w = Integer.parseInt(parts[2].trim());
                    int h = Integer.parseInt(parts[3].trim());
                    Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
                    int minWidth = Math.min(UiSizing.px(800), screen.width);
                    int minHeight = Math.min(UiSizing.px(500), screen.height);
                    int width = Math.max(minWidth, Math.min(w, screen.width));
                    int height = Math.max(minHeight, Math.min(h, screen.height));
                    int clampedX = Math.max(screen.x, Math.min(x, screen.x + screen.width - width));
                    int clampedY = Math.max(screen.y, Math.min(y, screen.y + screen.height - height));
                    setBounds(clampedX, clampedY, width, height);
                    restored = true;
                } catch (RuntimeException ignored) {
                    restored = false;
                }
            }
        }
        if (!restored) {
            pack();
            UiSizing.clampToScreen(this);
            setLocationRelativeTo(null);
        }
    }

    private void applyThemeBorders() {
        leftPanelContainer.setBorder(sidePanelBorder(true));
        Color border = UIManager.getColor("Component.borderColor");
        if (border == null) {
            border = Color.GRAY;
        }
        statusBar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, border),
                UiSizing.emptyBorder(4, 8, 4, 8)));
    }

    public boolean isDarkTheme() {
        return darkTheme;
    }

    public void applyDarkThemeFromSettings(boolean dark) {
        darkTheme = dark;
        if (darkThemeItem != null && darkThemeItem.isSelected() != dark) {
            updatingUi = true;
            try {
                darkThemeItem.setSelected(dark);
            } finally {
                updatingUi = false;
            }
        }
        if (darkTheme) {
            FlatDarkLaf.setup();
        } else {
            FlatLightLaf.setup();
        }
        context.zoom().refreshAfterLookAndFeelChange();
        if (sqlConsolePanel != null) {
            sqlConsolePanel.refreshEditorTheme();
        }
        applyThemeBorders();
        context.saveUiState(UI_THEME, darkTheme ? "dark" : "light");
        for (TableTab tab : allTabs()) {
            tab.table().getTableHeader().repaint();
            tab.table().repaint();
        }
        for (PivotTab tab : pivotTabs) {
            tab.component().repaint();
        }
        for (DiffTab tab : diffTabs) {
            tab.applyDarkTheme(darkTheme);
            tab.component().repaint();
        }
        repaint();
    }

    private void setDarkTheme(boolean dark) {
        applyDarkThemeFromSettings(dark);
    }

    public void saveUiState() {
        Rectangle bounds = getBounds();
        context.saveUiState(UI_BOUNDS, bounds.x + "," + bounds.y + "," + bounds.width + "," + bounds.height);
        context.saveUiState(UI_LEFT, Boolean.toString(leftPanelContainer.isVisible()));
        context.saveUiState(UI_THEME, darkTheme ? "dark" : "light");
        context.saveUiState(UI_SQL_DOCK, Boolean.toString(sqlConsolePanel != null
                && sqlConsolePanel.isVisible()));
        if (documentationWindow != null) {
            documentationWindow.saveState();
        }
    }

    // ---- workspace/tabs/explorer ----

    private List<TableTab> allTabs() {
        List<TableTab> all = new ArrayList<>(tableTabs.size() + resultTabs.size());
        all.addAll(tableTabs);
        all.addAll(resultTabs);
        return all;
    }

    public void onWorkspaceReplaced() {
        disposeAllTabs();
        resultTabCounter = 0;
        stateLabel.setText(" ");
        refreshExplorer();
        updateTitle();
        updateRecentMenu();
        updateActions();
    }

    private void disposeAllTabs() {
        for (TableTab tab : allTabs()) {
            tab.dispose();
        }
        for (PivotTab tab : pivotTabs) {
            tab.dispose();
        }
        pivotTabs.clear();
        pivotTitleLabels.clear();
        for (DiffTab tab : new ArrayList<>(diffTabs)) {
            tab.disposeForLifecycle();
        }
        diffTabs.clear();
        diffTitleLabels.clear();
        closeActiveDiffControllers();
        tableTabs.clear();
        resultTabs.clear();
        tabsByRef.clear();
        tableStates.clear();
        updatingUi = true;
        try {
            tabs.removeAll();
        } finally {
            updatingUi = false;
        }
    }

    /** Closes result tabs and releases their materialization sessions (called by lifecycle ops). */
    public void closeResultTabs() {
        if (resultTabs.isEmpty()) {
            return;
        }
        for (TableTab tab : new ArrayList<>(resultTabs)) {
            int index = tabs.indexOfComponent(tab.component());
            tab.dispose();
            if (index >= 0) {
                tabs.removeTabAt(index);
            }
            tableStates.remove(tab);
        }
        resultTabs.clear();
        updateActions();
    }

    public void showTableTab(TableSource source, DisplayFormats formats) {
        ColumnDisplayLayout layout = context.workspace().loadColumnLayout(source.ref(), source.meta());
        List<ViewDefinition> views = context.workspace().listViews(source.ref());
        showTableTab(source, formats, layout, views, null);
    }

    public void showTableTab(TableSource source, DisplayFormats formats, ColumnDisplayLayout layout) {
        List<ViewDefinition> views = context.workspace().listViews(source.ref());
        showTableTab(source, formats, layout, views, null);
    }

    public void showTableTab(TableSource source, DisplayFormats formats, ColumnDisplayLayout layout,
                             List<ViewDefinition> views, String initialViewName) {
        TableRef ref = source.ref();
        TableTab existing = tabsByRef.get(ref);
        if (existing != null) {
            int index = tabs.indexOfComponent(existing.component());
            if (existing.isBroken()) {
                existing.reloadAfterSql(source, layout, formats, views, false, null);
            }
            if (index >= 0) {
                tabs.setSelectedIndex(index);
            }
            if (initialViewName != null) {
                existing.selectView(initialViewName);
            }
            updateActions();
            return;
        }
        TableTab tab = new TableTab(context, source, formats, layout, views, initialViewName);
        tableTabs.add(tab);
        tabsByRef.put(ref, tab);
        addTabComponent(tab, ref.displayName(), ref.displayName());
    }

    // ---- diff tabs ----

    public void registerDiffController(DiffSetupController controller) {
        if (controller != null) {
            activeDiffControllers.add(controller);
        }
    }

    public void unregisterDiffController(DiffSetupController controller) {
        activeDiffControllers.remove(controller);
    }

    private void closeActiveDiffControllers() {
        for (DiffSetupController controller : new ArrayList<>(activeDiffControllers)) {
            try {
                controller.close();
            } catch (RuntimeException ignored) {
                // best effort
            }
        }
        activeDiffControllers.clear();
    }

    public void showDiffTab(DiffResultSession result, DiffSetupController.TabState state) {
        if (result == null || state == null) {
            if (result != null) {
                result.dispose();
            }
            return;
        }
        DiffTab tab = new DiffTab(context, result, state);
        diffTabs.add(tab);
        addDiffTabComponent(tab);
    }

    private void addDiffTabComponent(DiffTab tab) {
        JPanel header = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        header.setOpaque(false);
        JLabel label = new JLabel(tab.title());
        JButton close = new JButton("×");
        close.setToolTipText("Close diff tab");
        close.setFocusable(false);
        close.setContentAreaFilled(false);
        close.setBorderPainted(false);
        UiSizing.setMargin(close, 0, 2, 0, 2);
        close.addActionListener(e -> closeDiffTab(tab));
        header.add(label);
        header.add(close);
        diffTitleLabels.put(tab, label);
        tabs.addTab(tab.title(), tab.component());
        tabs.setTabComponentAt(tabs.getTabCount() - 1, header);
        tabs.setToolTipTextAt(tabs.getTabCount() - 1, tab.tooltip());
        tabs.setSelectedComponent(tab.component());
        updateActiveStateLabel();
        updateActions();
        refreshExplorer();
    }

    public void closeDiffTab(DiffTab tab) {
        if (tab == null || context.isLifecycleBusy() || pendingWaiterActive) {
            return;
        }
        if (tab.isModified()) {
            boolean canSave = tab.canSaveDefinition();
            Object[] options = canSave ? new Object[]{"Save", "Discard", "Cancel"}
                    : new Object[]{"Discard", "Cancel"};
            int choice = JOptionPane.showOptionDialog(this,
                    canSave
                            ? "Save changes to diff definition \"" + tab.definitionName() + "\" before closing?"
                            : "Table A changed from the saved definition anchor; use Configure to Save As.\n"
                            + "Discard unsaved changes and close?",
                    "Unsaved diff definition", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE,
                    null, options, options[0]);
            int discardIndex = canSave ? 1 : 0;
            int cancelIndex = canSave ? 2 : 1;
            if (choice == cancelIndex || choice == JOptionPane.CLOSED_OPTION) {
                return;
            }
            if (canSave && choice == 0) {
                if (!tab.saveDefinition()) {
                    showNonModalError("Could not save diff definition",
                            "The diff definition could not be saved. Fix the configuration and try again.");
                    return;
                }
                context.workspaceStateChanged();
                refreshExplorer();
                updateTitle();
            }
        }
        closeDiffTabInternal(tab);
    }

    private void closeDiffTabInternal(DiffTab tab) {
        int index = tabs.indexOfComponent(tab.component());
        tab.dispose();
        diffTabs.remove(tab);
        diffTitleLabels.remove(tab);
        if (index >= 0) {
            tabs.removeTabAt(index);
        }
        updateActiveStateLabel();
        updateActions();
    }

    public void refreshDiffTabTitle(DiffTab tab) {
        JLabel label = diffTitleLabels.get(tab);
        if (label != null) {
            label.setText(tab.title());
        }
        int index = tabs.indexOfComponent(tab.component());
        if (index >= 0) {
            tabs.setTitleAt(index, tab.title());
            tabs.setToolTipTextAt(index, tab.tooltip());
        }
        updateActions();
    }

    public void configureDiffTab(DiffTab tab) {
        if (tab == null || tab.isDisposed() || context.isLifecycleBusy() || pendingWaiterActive) {
            return;
        }
        DiffSetupDialog.show(this, context, null, null, null, true, tab, tab.tabState());
    }

    public void offerDiffConfigureAfterError(DiffTab tab, String message) {
        JDialog dialog = new JDialog(this, "Diff refresh failed", false);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        JTextArea area = new JTextArea(message == null ? "" : message);
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setBorder(UiSizing.emptyBorder(10, 10, 10, 10));
        JButton configure = new JButton("Configure…");
        configure.addActionListener(e -> {
            dialog.dispose();
            configureDiffTab(tab);
        });
        JButton close = new JButton("Close");
        close.addActionListener(e -> dialog.dispose());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(configure);
        buttons.add(close);
        dialog.getContentPane().setLayout(new BorderLayout());
        dialog.getContentPane().add(area, BorderLayout.CENTER);
        dialog.getContentPane().add(buttons, BorderLayout.SOUTH);
        UiSizing.setPreferredSize(area, 420, 120);
        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    public void openCompareWith(TableRef table, String viewName) {
        if (table == null || context.isLifecycleBusy() || pendingWaiterActive) {
            return;
        }
        runAfterPendingEdits(() -> {
            if (!context.isLifecycleBusy()) {
                DiffSetupDialog.show(this, context,
                        new DiffSource(table, viewName), null, null);
            }
        });
    }

    private final java.util.Set<DiffSetupController> backgroundDiffControllers = new java.util.LinkedHashSet<>();

    public void openSavedDiff(TableRef tableA, String name) {
        if (tableA == null || name == null || context.isLifecycleBusy() || pendingWaiterActive) {
            return;
        }
        for (DiffTab tab : diffTabs) {
            if (tab.anchor() != null && tab.anchor().equals(tableA) && tab.savedSnapshot() != null
                    && name.equalsIgnoreCase(tab.definitionName())) {
                int index = tabs.indexOfComponent(tab.component());
                if (index >= 0) {
                    tabs.setSelectedIndex(index);
                }
                return;
            }
        }
        runAfterPendingEdits(() -> prepareSavedDiff(tableA, name, false));
    }

    private void prepareSavedDiff(TableRef tableA, String name, boolean configureOnError) {
        DiffDefinition definition = DiffDefinitionRepository.find(context.workspace(), tableA, name);
        if (definition == null) {
            showNonModalError("Diff not found",
                    "Diff definition \"" + name + "\" no longer exists for " + tableA.displayName());
            refreshExplorer();
            return;
        }
        DiffSetupController controller = new DiffSetupController(context.workspace(),
                context.settingsStore(), context.diffAsyncRunner());
        controller.loadDefinition(definition);
        String validation = controller.validate();
        if (validation != null) {
            controller.close();
            offerConfigureMissingDiff(definition, validation);
            return;
        }
        backgroundDiffControllers.add(controller);
        registerDiffController(controller);
        boolean[] terminated = {false};
        controller.setListener(new DiffSetupController.Listener() {
            @Override
            public void onResultReady(DiffResultSession result) {
                if (terminated[0]) {
                    result.dispose();
                    return;
                }
                terminated[0] = true;
                backgroundDiffControllers.remove(controller);
                unregisterDiffController(controller);
                controller.close();
                showDiffTab(result, controller.tabState());
            }

            @Override
            public void onKeyProblem(DiffKeyProblem problem) {
                if (!terminated[0]) {
                    KeyFallbackDialog.show(MainWindow.this, controller, problem);
                }
            }

            @Override
            public void onRedefineKeyRequested() {
                if (terminated[0]) {
                    return;
                }
                terminated[0] = true;
                backgroundDiffControllers.remove(controller);
                unregisterDiffController(controller);
                controller.close();
                DiffSetupDialog.show(MainWindow.this, context, null, null, definition);
            }

            @Override
            public void onError(String message) {
                if (terminated[0]) {
                    return;
                }
                terminated[0] = true;
                backgroundDiffControllers.remove(controller);
                unregisterDiffController(controller);
                controller.close();
                offerConfigureMissingDiff(definition, message);
            }

            @Override
            public void onCancelled() {
                if (terminated[0]) {
                    return;
                }
                terminated[0] = true;
                backgroundDiffControllers.remove(controller);
                unregisterDiffController(controller);
                controller.close();
            }
        });
        controller.startCompare();
    }

    private void offerConfigureMissingDiff(DiffDefinition definition, String message) {
        JDialog dialog = new JDialog(this, "Diff cannot open", false);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        JTextArea area = new JTextArea(message == null ? "" : message);
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setBorder(UiSizing.emptyBorder(10, 10, 10, 10));
        JButton configure = new JButton("Configure…");
        configure.addActionListener(e -> {
            dialog.dispose();
            DiffSetupDialog.show(this, context, null, null, definition);
        });
        JButton close = new JButton("Close");
        close.addActionListener(e -> dialog.dispose());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(configure);
        buttons.add(close);
        dialog.getContentPane().setLayout(new BorderLayout());
        dialog.getContentPane().add(area, BorderLayout.CENTER);
        dialog.getContentPane().add(buttons, BorderLayout.SOUTH);
        UiSizing.setPreferredSize(area, 420, 120);
        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    private void requestRenameDiff(TableRef tableA, String oldName) {
        String input = JOptionPane.showInputDialog(this, "New diff definition name:", oldName);
        if (input == null) {
            return;
        }
        try {
            DiffDefinitionRepository.rename(context.workspace(), tableA, oldName, input.trim());
            diffDefinitionRenamed(tableA, oldName, input.trim());
            context.workspaceStateChanged();
            refreshExplorer();
        } catch (RuntimeException e) {
            showNonModalError("Could not rename diff definition", e.getMessage());
        }
    }

    private void requestDeleteDiff(TableRef tableA, String name) {
        if (JOptionPane.showConfirmDialog(this, "Delete diff definition \"" + name + "\"?",
                "Delete Diff Definition", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE)
                != JOptionPane.YES_OPTION) {
            return;
        }
        try {
            DiffDefinitionRepository.delete(context.workspace(), tableA, name);
            diffDefinitionDeleted(tableA, name);
            context.workspaceStateChanged();
            refreshExplorer();
            updateActions();
        } catch (RuntimeException e) {
            showNonModalError("Could not delete diff definition", e.getMessage());
        }
    }


    public void diffDefinitionRenamed(TableRef tableA, String oldName, String newName) {
        for (DiffTab tab : new ArrayList<>(diffTabs)) {
            if (tab.anchor() != null && sameTableRef(tab.anchor(), tableA)
                    && tab.savedSnapshot() != null && oldName.equalsIgnoreCase(tab.definitionName())) {
                tab.renamedTo(newName);
                refreshDiffTabTitle(tab);
                updateTitle();
            }
        }
        refreshExplorer();
    }

    public void diffDefinitionDeleted(TableRef tableA, String name) {
        for (DiffTab tab : new ArrayList<>(diffTabs)) {
            if (tab.anchor() != null && sameTableRef(tab.anchor(), tableA)
                    && tab.savedSnapshot() != null && name.equalsIgnoreCase(tab.definitionName())) {
                tab.definitionDeleted();
                refreshDiffTabTitle(tab);
                updateTitle();
            }
        }
        refreshExplorer();
        updateActions();
    }

    public void closeDiffTabsForTable(TableRef ref) {
        if (ref == null) {
            return;
        }
        for (DiffTab tab : new ArrayList<>(diffTabs)) {
            net.weichware.jtable.diff.DiffConfig config = tab.config();
            boolean references = config != null && config.sourceA() != null && config.sourceB() != null
                    && (sameTableRef(config.sourceA().table(), ref) || sameTableRef(config.sourceB().table(), ref));
            if (references) {
                closeDiffTabInternal(tab);
            }
        }
    }

    public void diffViewChanged(TableRef table, String viewName) {
        if (table == null) {
            return;
        }
        for (DiffTab tab : new ArrayList<>(diffTabs)) {
            net.weichware.jtable.diff.DiffConfig config = tab.config();
            if (config == null) {
                continue;
            }
            DiffSource a = config.sourceA();
            DiffSource b = config.sourceB();
            boolean match = (a != null && sameTableRef(a.table(), table)
                    && a.viewName() != null && (viewName == null || a.viewName().equalsIgnoreCase(viewName)))
                    || (b != null && sameTableRef(b.table(), table)
                    && b.viewName() != null && (viewName == null || b.viewName().equalsIgnoreCase(viewName)));
            if (match) {
                closeDiffTabInternal(tab);
            }
        }
    }

    private static boolean sameTableRef(TableRef a, TableRef b) {
        return a != null && b != null && a.schema().equalsIgnoreCase(b.schema())
                && a.name().equalsIgnoreCase(b.name());
    }

    public void closeDiffTabsForLifecycle() {
        for (DiffTab tab : new ArrayList<>(diffTabs)) {
            closeDiffTabInternal(tab);
        }
        closeActiveDiffControllers();
        closeActiveBackgroundDiffControllers();
    }

    private void closeActiveBackgroundDiffControllers() {
        for (DiffSetupController controller : new ArrayList<>(backgroundDiffControllers)) {
            try {
                controller.close();
            } catch (RuntimeException ignored) {
                // best effort
            }
        }
        backgroundDiffControllers.clear();
    }

    // ---- pivot tabs ----

    public void showPivotTab(ResolvedSource source, PivotDefinition definition) {
        if (source == null) {
            return;
        }
        if (definition != null) {
            for (PivotTab existing : pivotTabs) {
                if (existing.tableRef().equals(source.table())
                        && definition.name().equals(existing.pivotName())) {
                    int index = tabs.indexOfComponent(existing.component());
                    if (index >= 0) {
                        tabs.setSelectedIndex(index);
                    }
                    return;
                }
            }
        }
        PivotTab tab = new PivotTab(context, context.workspace(), source, definition);
        pivotTabs.add(tab);
        addPivotTabComponent(tab);
    }

    private void addPivotTabComponent(PivotTab tab) {
        JPanel header = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        header.setOpaque(false);
        JLabel label = new JLabel(tab.title());
        JButton close = new JButton("×");
        close.setToolTipText("Close pivot tab");
        close.setFocusable(false);
        close.setContentAreaFilled(false);
        close.setBorderPainted(false);
        UiSizing.setMargin(close, 0, 2, 0, 2);
        close.addActionListener(e -> closePivotTab(tab));
        header.add(label);
        header.add(close);
        pivotTitleLabels.put(tab, label);
        tabs.addTab(tab.title(), tab.component());
        tabs.setTabComponentAt(tabs.getTabCount() - 1, header);
        tabs.setToolTipTextAt(tabs.getTabCount() - 1, tab.tooltip());
        tabs.setSelectedComponent(tab.component());
        updateActiveStateLabel();
        updateActions();
        refreshExplorer();
    }

    public void closePivotTab(PivotTab tab) {
        if (tab == null || context.isLifecycleBusy() || pendingWaiterActive) {
            return;
        }
        if (tab.pivotName() == null && tab.spec() != null
                && (!tab.spec().values().isEmpty() || !tab.spec().rows().isEmpty()
                || !tab.spec().columns().isEmpty())) {
            int confirm = JOptionPane.showConfirmDialog(this,
                    "Discard this unsaved pivot layout?", "Close Pivot",
                    JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if (confirm != JOptionPane.YES_OPTION) {
                return;
            }
        }
        if (!tab.flushPendingSpecSync()) {
            int confirm = JOptionPane.showConfirmDialog(this,
                    "The latest pivot edit could not be applied and cannot be saved.\n"
                            + "Close the pivot tab and discard that edit?",
                    "Close Pivot", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if (confirm != JOptionPane.YES_OPTION) {
                return;
            }
        }
        closePivotTabInternal(tab);
    }

    /** Synchronously flushes all pending valid saved-pivot edits before Save/lifecycle actions. */
    public boolean flushAllPendingPivotEdits() {
        for (PivotTab tab : new ArrayList<>(pivotTabs)) {
            if (!tab.isDisposed() && !tab.flushPendingSpecSync()) {
                return false;
            }
        }
        return true;
    }

    /** Synchronously flushes pending saved-pivot edits for pivots on one table. */
    public boolean flushPivotEditsForTable(TableRef table) {
        for (PivotTab tab : new ArrayList<>(pivotTabs)) {
            if (!tab.isDisposed() && tab.tableRef().equals(table) && !tab.flushPendingSpecSync()) {
                return false;
            }
        }
        return true;
    }

    private void closePivotTabInternal(PivotTab tab) {
        int index = tabs.indexOfComponent(tab.component());
        tab.dispose();
        pivotTabs.remove(tab);
        pivotTitleLabels.remove(tab);
        if (index >= 0) {
            tabs.removeTabAt(index);
        }
        updateActiveStateLabel();
        updateActions();
    }

    public boolean focusPivotTab(TableRef table, String pivotName) {
        if (table == null || pivotName == null) {
            return false;
        }
        for (PivotTab tab : pivotTabs) {
            if (tab.tableRef().equals(table) && pivotName.equals(tab.pivotName())) {
                int index = tabs.indexOfComponent(tab.component());
                if (index >= 0) {
                    tabs.setSelectedIndex(index);
                    return true;
                }
            }
        }
        return false;
    }

    public boolean focusNewPivotTab(TableRef table, String sourceView) {
        String normalized = sourceView == null || sourceView.isBlank() ? null : sourceView.trim();
        for (PivotTab tab : pivotTabs) {
            if (tab.pivotName() == null && tab.tableRef().equals(table)
                    && java.util.Objects.equals(tab.source().viewName(), normalized)) {
                int index = tabs.indexOfComponent(tab.component());
                if (index >= 0) {
                    tabs.setSelectedIndex(index);
                    return true;
                }
            }
        }
        return false;
    }

    /** Updates only the tab header text for a pivot whose source metadata changed. */
    public void refreshPendingPivotTitle(PivotTab tab) {
        JLabel label = pivotTitleLabels.get(tab);
        if (label != null) {
            label.setText(tab.title());
        }
        int index = tabs.indexOfComponent(tab.component());
        if (index >= 0) {
            tabs.setTitleAt(index, tab.title());
            tabs.setToolTipTextAt(index, tab.tooltip());
        }
    }

    public void pivotSaved(PivotTab tab) {
        JLabel label = pivotTitleLabels.get(tab);
        if (label != null) {
            label.setText(tab.title());
        }
        int index = tabs.indexOfComponent(tab.component());
        if (index >= 0) {
            tabs.setTitleAt(index, tab.title());
            tabs.setToolTipTextAt(index, tab.tooltip());
        }
        updateActiveStateLabel();
        updateActions();
        refreshExplorer();
    }

    public void pivotRenamed(TableRef table, String oldName, String newName) {
        for (PivotTab tab : new ArrayList<>(pivotTabs)) {
            if (tab.tableRef().equals(table) && oldName.equals(tab.pivotName())) {
                tab.renamedTo(newName);
                pivotSaved(tab);
            }
        }
    }

    public void pivotSourceChanged(TableRef table, String name) {
        for (PivotTab tab : new ArrayList<>(pivotTabs)) {
            if (tab.tableRef().equals(table) && name.equals(tab.pivotName())) {
                closePivotTabInternal(tab);
            }
        }
    }

    public void pivotDeleted(TableRef table, String name) {
        for (PivotTab tab : new ArrayList<>(pivotTabs)) {
            if (tab.tableRef().equals(table) && name.equals(tab.pivotName())) {
                closePivotTabInternal(tab);
            }
        }
    }

    public void refreshPivotTabs() {
        for (PivotTab tab : new ArrayList<>(pivotTabs)) {
            if (!tab.isDisposed()) {
                tab.refresh();
            }
        }
    }

    private DiffTab activeDiffTab() {
        int index = tabs.getSelectedIndex();
        if (index < 0 || index >= tabs.getTabCount()) {
            return null;
        }
        java.awt.Component component = tabs.getComponentAt(index);
        for (DiffTab tab : diffTabs) {
            if (tab.component() == component) {
                return tab;
            }
        }
        return null;
    }

    private PivotTab activePivotTab() {
        int index = tabs.getSelectedIndex();
        if (index < 0 || index >= tabs.getTabCount()) {
            return null;
        }
        Component component = tabs.getComponentAt(index);
        for (PivotTab tab : pivotTabs) {
            if (tab.component() == component) {
                return tab;
            }
        }
        return null;
    }

    private void rebuildPivotMenu(JMenu menu) {
        menu.removeAll();
        boolean blocked = context.isLifecycleBusy() || pendingWaiterActive;
        TableRef table = null;
        String viewName = null;
        TableTab tableTab = activeTab();
        PivotTab pivotTab = activePivotTab();
        if (tableTab != null && !tableTab.isResultTab()) {
            table = tableTab.ref();
            viewName = tableTab.currentView() == null ? null : tableTab.currentView().name();
        } else if (pivotTab != null) {
            table = pivotTab.tableRef();
            viewName = pivotTab.source().viewName();
        }
        final TableRef contextTable = table;
        final String contextView = viewName;
        JMenuItem newItem = new JMenuItem("New Pivot…");
        newItem.setEnabled(!blocked && contextTable != null);
        newItem.addActionListener(e -> context.openNewPivot(contextTable, contextView));
        menu.add(newItem);
        JMenuItem manageItem = new JMenuItem("Manage Pivots…");
        manageItem.setEnabled(!blocked && contextTable != null);
        manageItem.addActionListener(e -> PivotManagerDialog.show(this, context, contextTable, contextView));
        menu.add(manageItem);
        if (contextTable == null) {
            JMenuItem hint = new JMenuItem("Open a table, view or pivot tab to manage pivots");
            hint.setEnabled(false);
            menu.add(hint);
            return;
        }
        menu.addSeparator();
        try {
            java.util.List<PivotDefinition> pivots = PivotService.list(context.workspace(), contextTable);
            boolean any = false;
            for (PivotDefinition pivot : pivots) {
                if (!java.util.Objects.equals(pivot.sourceView(), contextView)) {
                    continue;
                }
                any = true;
                JMenuItem item = new JMenuItem(pivot.name());
                item.addActionListener(e -> context.openPivot(contextTable, pivot.name()));
                menu.add(item);
            }
            if (!any) {
                JMenuItem empty = new JMenuItem(contextView == null
                        ? "No saved pivots for this table"
                        : "No saved pivots for view \"" + contextView + "\"");
                empty.setEnabled(false);
                menu.add(empty);
            }
        } catch (RuntimeException e) {
            JMenuItem error = new JMenuItem("Could not list pivots: " + e.getMessage());
            error.setEnabled(false);
            menu.add(error);
        }
    }

    private void closePivotTabsForTable(TableRef table) {
        for (PivotTab tab : new ArrayList<>(pivotTabs)) {
            if (tab.tableRef().equals(table)) {
                closePivotTabInternal(tab);
            }
        }
    }

    public void selectViewForTable(TableRef ref, String viewName) {
        TableTab tab = tabsByRef.get(ref);
        if (tab != null) {
            tab.selectView(viewName);
        }
    }

    /** Refreshes open pivot tabs whose source is the given table (including saved views). */
    public void refreshPivotTabsForTable(TableRef ref) {
        for (PivotTab tab : new ArrayList<>(pivotTabs)) {
            if (!tab.isDisposed() && tab.tableRef().equals(ref)) {
                tab.refresh();
            }
        }
    }

    /** Refreshes an open base-table tab's view picker after a view was saved for that table. */
    public void refreshViewsForTable(TableRef ref) {
        refreshPivotTabsForTable(ref);
        TableTab tab = tabsByRef.get(ref);
        if (tab == null) {
            return;
        }
        if (SwingUtilities.isEventDispatchThread()) {
            tab.refreshViewsAfterMetadataChange();
        } else {
            SwingUtilities.invokeLater(() -> {
                if (tabsByRef.get(ref) == tab) {
                    tab.refreshViewsAfterMetadataChange();
                }
            });
        }
    }

    public void showResultTab(ResultSource source, DisplayFormats formats) {
        TableTab tab = new TableTab(context, source, formats);
        resultTabs.add(tab);
        String title = "Result " + (++resultTabCounter);
        addTabComponent(tab, title, source.title() + " — read-only materialized result ("
                + source.rowCount() + " row(s))");
    }

    private void addTabComponent(TableTab tab, String title, String tooltip) {
        JPanel header = createTabHeader(tab, title);
        tabs.addTab(title, tab.component());
        tabs.setTabComponentAt(tabs.getTabCount() - 1, header);
        tabs.setToolTipTextAt(tabs.getTabCount() - 1, tooltip);
        attachTabListeners(tab);
        tabs.setSelectedComponent(tab.component());
        updateActions();
        refreshExplorer();
    }

    private void attachTabListeners(TableTab tab) {
        tab.table().getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && tabs.getSelectedComponent() == tab.component()) {
                updateActions();
            }
        });
        tab.table().getColumnModel().getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && tabs.getSelectedComponent() == tab.component()) {
            }
        });
        tab.table().addMouseListener(new MouseAdapter() {
            @Override
            public void mouseReleased(MouseEvent e) {
                if (tabs.getSelectedComponent() == tab.component()) {
                }
            }
        });
        tab.table().getColumnModel().addColumnModelListener(new javax.swing.event.TableColumnModelListener() {
            @Override
            public void columnAdded(javax.swing.event.TableColumnModelEvent e) {
            }

            @Override
            public void columnRemoved(javax.swing.event.TableColumnModelEvent e) {
            }

            @Override
            public void columnMoved(javax.swing.event.TableColumnModelEvent e) {
                if (tabs.getSelectedComponent() == tab.component()) {
                    SwingUtilities.invokeLater(() -> {
                        updateActions();
                    });
                }
            }

            @Override
            public void columnMarginChanged(javax.swing.event.ChangeEvent e) {
            }

            @Override
            public void columnSelectionChanged(javax.swing.event.ListSelectionEvent e) {
            }
        });
    }

    private JPanel createTabHeader(TableTab tab, String title) {
        JPanel header = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        header.setOpaque(false);
        JLabel label = new JLabel(title);
        JButton close = new JButton("×");
        close.setToolTipText("Close tab");
        close.setFocusable(false);
        close.setContentAreaFilled(false);
        close.setBorderPainted(false);
        UiSizing.setMargin(close, 0, 2, 0, 2);
        close.addActionListener(e -> closeTab(tab));
        header.add(label);
        header.add(close);
        return header;
    }

    public void closeTab(TableTab tab) {
        if (tab == null || context.isLifecycleBusy() || pendingWaiterActive) {
            return;
        }
        if (tab.table().isEditing()) {
            if (!tab.table().getCellEditor().stopCellEditing()) {
                return; // invalid input keeps editing
            }
        }
        if (!tab.flushColumnPersistence()) {
            setStatusMessage("Could not persist column layout; tab was not closed");
            return;
        }
        if (tab.hasPendingEdits()) {
            setStatusMessage("Wait for pending edits to finish before closing this tab");
            return;
        }
        int index = tabs.indexOfComponent(tab.component());
        tab.dispose();
        tableTabs.remove(tab);
        resultTabs.remove(tab);
        tableStates.remove(tab);
        if (!tab.isResultTab()) {
            tabsByRef.remove(tab.ref());
        }
        if (index >= 0) {
            tabs.removeTabAt(index);
        }
        updateActions();
    }

    public boolean focusTableTab(TableRef ref) {
        TableTab tab = tabsByRef.get(ref);
        if (tab == null || tab.isBroken()) {
            return false;
        }
        int index = tabs.indexOfComponent(tab.component());
        if (index >= 0) {
            tabs.setSelectedIndex(index);
            return true;
        }
        return false;
    }

    public void refreshTabsAfterLifecycle() {
        DisplayFormats formats = context.displayFormats();
        if (formats == null) {
            formats = context.workspace().displayFormats();
        }
        for (TableTab tab : allTabs()) {
            if (!tab.isResultTab() || !tab.model().controller().isClosed()) {
                tab.onWorkspaceSaved(formats, null);
            }
        }
        refreshPivotTabs();
    }

    /** Reloads formats/layouts after the this-file display snapshot changed. */
    public void reloadDisplaySettingsAfterSnapshotChange() {
        DisplayFormats formats = context.displayFormats();
        if (formats == null) {
            formats = context.workspace().displayFormats();
        }
        for (TableTab tab : allTabs()) {
            if ((!tab.isResultTab() || !tab.model().controller().isClosed()) && !tab.isBroken()) {
                tab.onWorkspaceSaved(formats, null);
            }
        }
        for (PivotTab pivot : new ArrayList<>(pivotTabs)) {
            pivot.onWorkspaceSaved();
        }
        for (DiffTab diffTab : new ArrayList<>(diffTabs)) {
            diffTab.gridPanel().applyDisplayFormats(context.displayFormats());
        }
        updateTitle();
        updateActions();
    }

    // ---- settings / SQL console / post-SQL refresh ----

    private void requestSettings() {
        if (context.isLifecycleBusy() || pendingWaiterActive) {
            return;
        }
        runAfterPendingEdits(() -> {
            if (!context.isLifecycleBusy()) {
                SettingsDialog.show(this, context, this);
            }
        });
    }

    private void requestDisplaySettings() {
        if (context.isLifecycleBusy() || pendingWaiterActive) {
            return;
        }
        runAfterPendingEdits(() -> {
            TableTab active = activeTab();
            if (!context.isLifecycleBusy() && active != null && active.isDisplaySettingsEditable()) {
                ColumnDisplaySettingsDialog.show(this, context, active, active.selectedColumnName());
            }
        });
    }

    private boolean stopActiveCellEditors() {
        for (TableTab tab : allTabs()) {
            if (tab.table().isEditing()) {
                if (!tab.table().getCellEditor().stopCellEditing()) {
                    return false;
                }
            }
        }
        return true;
    }

    private void executeSqlFromConsole(String sql, BooleanSupplier cancelled, LongConsumer rowsProgress,
                                       java.util.function.Consumer<SqlExecutionService.ExecutionResult> onResult,
                                       java.util.function.Consumer<String> onError) {
        if (context.isLifecycleBusy() || pendingWaiterActive) {
            onError.accept("Another project operation is in progress");
            return;
        }
        if (!stopActiveCellEditors()) {
            onError.accept("Finish or cancel the invalid cell edit before running SQL");
            return;
        }
        runAfterPendingEdits(() -> {
            if (context.isLifecycleBusy()) {
                onError.accept("Another project operation is in progress");
                return;
            }
            context.executeSqlAsync(sql, cancelled, rowsProgress, result -> {
                handleSqlExecutionResult(result);
                onResult.accept(result);
            }, onError);
        });
    }

    private record ReloadData(TableTab tab, TableSource source, ColumnDisplayLayout layout,
                              List<ViewDefinition> views, String error) {
    }

    private void reloadBaseTabsAfterSql() {
        net.weichware.jtable.storage.Workspace ws = context.workspace();
        List<TableTab> tabsToReload = new ArrayList<>(tableTabs);
        if (tabsToReload.isEmpty()) {
            refreshPivotTabs();
            updateActions();
            return;
        }
        try {
            ws.submitFetch(() -> {
                DisplayFormats formats;
                try {
                    formats = ws.displayFormats();
                } catch (RuntimeException e) {
                    formats = DisplayFormats.defaults();
                }
                List<ReloadData> loaded = new ArrayList<>();
                for (TableTab tab : tabsToReload) {
                    if (tab.isResultTab()) {
                        continue;
                    }
                    List<ViewDefinition> views = null;
                    try {
                        views = ws.listViews(tab.ref());
                    } catch (RuntimeException ignored) {
                        // keep previous view list
                    }
                    try {
                        TableSource source = TableSource.load(ws, tab.ref());
                        ColumnDisplayLayout layout = ws.loadColumnLayout(tab.ref(), source.meta());
                        loaded.add(new ReloadData(tab, source, layout, views, null));
                    } catch (RuntimeException e) {
                        String message = e.getMessage() == null || e.getMessage().isBlank()
                                ? "Table no longer exists" : e.getMessage();
                        loaded.add(new ReloadData(tab, null, null, views, message));
                    }
                }
                final DisplayFormats finalFormats = formats;
                SwingUtilities.invokeLater(() -> {
                    if (ws != context.workspace()) {
                        return;
                    }
                    for (ReloadData data : loaded) {
                        if (data.source() != null) {
                            data.tab().reloadAfterSql(data.source(), data.layout(), finalFormats,
                                    data.views(), false, null);
                        } else {
                            data.tab().reloadAfterSql(null, null, finalFormats, data.views(), true,
                                    data.error());
                        }
                    }
                    updateTitle();
                    updateActions();
                    refreshPivotTabs();
                });
                return null;
            });
        } catch (RuntimeException e) {
            updateActions();
        }
    }

    private void handleSqlExecutionResult(SqlExecutionService.ExecutionResult result) {
        if (result == null) {
            return;
        }
        if (result.recoveryFailed()) {
            String message = result.errorMessage() == null ? "Workspace recovery failed"
                    : result.errorMessage();
            for (SqlExecutionService.StatementOutcome outcome : result.outcomes()) {
                if (outcome.result() != null) {
                    outcome.result().close();
                }
            }
            closeResultTabs();
            closeDiffTabsForLifecycle();
            for (TableTab tab : new ArrayList<>(tableTabs)) {
                if (!tab.isBroken()) {
                    tab.markBrokenAfterSql("Workspace recovery failed: " + message);
                }
            }
            setStatusMessage(message);
            updateTitle();
            updateActions();
            offerRecoveryFailureActions(message);
            return;
        }
        net.weichware.jtable.storage.Workspace.SqlRecovery recovery = result.recovery();
        String notice = null;
        if (recovery != null && (recovery.metadataRecreated() || recovery.recreatedWorkspace())) {
            disposeAllTabs();
            resultTabCounter = 0;
            refreshExplorer();
            StringBuilder sb = new StringBuilder("Workspace recovered after destructive SQL: ");
            if (recovery.recreatedWorkspace()) {
                sb.append("database file recreated");
            } else {
                sb.append("internal metadata schema recreated");
            }
            sb.append("; file display defaults restored; views and saved diff definitions are gone");
            notice = sb.toString();
            showNonModalError("Project workspace recovered", notice);
        } else if (recovery != null && recovery.reopenedAfterShutdown()) {
            closeResultTabs();
            closeDiffTabsForLifecycle();
            reloadBaseTabsAfterSql();
            notice = "Workspace reopened after SHUTDOWN; data retained";
        } else if (recovery != null && recovery.promotedToFile()) {
            // Promotion closed old materialization sessions even if SHUTDOWN was cancelled/failed.
            closeResultTabs();
            closeDiffTabsForLifecycle();
            reloadBaseTabsAfterSql();
        } else {
            boolean changed = result.success();
            if (!changed) {
                for (SqlExecutionService.StatementOutcome outcome : result.outcomes()) {
                    if (outcome.kind() == SqlExecutionService.OutcomeKind.UPDATE
                            || outcome.kind() == SqlExecutionService.OutcomeKind.OK) {
                        changed = true;
                        break;
                    }
                }
            }
            if (changed) {
                refreshExplorer();
                reloadBaseTabsAfterSql();
            }
        }
        DisplayFormats formats = context.displayFormats();
        for (SqlExecutionService.StatementOutcome outcome : result.outcomes()) {
            if (outcome.kind() == SqlExecutionService.OutcomeKind.RESULT && outcome.result() != null) {
                if (!outcome.result().isClosed()) {
                    showResultTab(outcome.result(), formats);
                } else {
                    outcome.result().close();
                    if (notice == null) {
                        notice = "Result " + outcome.statementNumber()
                                + " was not kept open because the workspace changed";
                    }
                }
            }
        }
        if (result.success()) {
            setStatusMessage(notice != null ? notice : SqlConsolePanel.formatStatus(result));
        } else {
            setStatusMessage(SqlConsolePanel.formatStatus(result));
            if (notice != null) {
                showNonModalError("Project workspace recovered", notice);
            }
        }
        updateTitle();
        updateActions();
    }

    private void offerRecoveryFailureActions(String message) {
        Path original = context.workspace().targetFile().orElse(null);
        boolean canReopenOriginal = original != null && Files.isRegularFile(original);
        String[] options = canReopenOriginal
                ? new String[]{"Discard Project", "Reopen Original File", "Close"}
                : new String[]{"Discard Project", "Close"};
        int choice = JOptionPane.showOptionDialog(this,
                "The project workspace could not be recovered after SQL.\n\n" + message
                        + "\n\nDiscard this project to start a fresh one, or reopen the original file "
                        + "if available. Unsaved changes in this working copy may be lost.",
                "Project workspace recovery failed", JOptionPane.DEFAULT_OPTION,
                JOptionPane.ERROR_MESSAGE, null, options, options[options.length - 1]);
        if (choice == 0) {
            disposeAllTabs();
            context.newProjectAsync(null, error -> showNonModalError("Could not create project", error));
        } else if (choice == 1 && canReopenOriginal) {
            disposeAllTabs();
            context.openProjectAsync(original, null,
                    error -> showNonModalError("Could not reopen original file", error));
        }
    }

    // ---- explorer ----

    public void refreshExplorer() {
        net.weichware.jtable.storage.Workspace ws = context.workspace();
        try {
            ws.submitFetch(() -> {
                try {
                    List<TableRef> tables = ws.listTables();
                    java.util.Map<TableRef, List<ViewDefinition>> views = ws.viewsByTable();
                    List<String> diffWarnings = new ArrayList<>();
                    List<DiffDefinition> diffDefinitions;
                    try {
                        diffDefinitions = ws.withConnection(connection ->
                                DiffDefinitionRepository.listAllLenient(connection, diffWarnings::add));
                    } catch (RuntimeException e) {
                        diffDefinitions = List.of();
                        diffWarnings.add("Could not list saved diffs: " + e.getMessage());
                    }
                    final List<DiffDefinition> safeDiffs = diffDefinitions;
                    final List<String> safeWarnings = diffWarnings;
                    SwingUtilities.invokeLater(() -> {
                        if (ws == context.workspace()) {
                            updateExplorerTree(tables, views, safeDiffs);
                            if (!safeWarnings.isEmpty()) {
                                setStatusMessage(String.join("; ", safeWarnings));
                            }
                        }
                    });
                } catch (RuntimeException e) {
                    SwingUtilities.invokeLater(() -> {
                        if (ws == context.workspace()) {
                            setStatusMessage("Could not refresh explorer: " + e.getMessage());
                        }
                    });
                }
                return null;
            });
        } catch (RuntimeException e) {
            // Workspace closing; ignore.
        }
    }

    private void updateExplorerTree(List<TableRef> tables, Map<TableRef, List<ViewDefinition>> viewsByTable,
                                    List<DiffDefinition> diffDefinitions) {
        Object selected = null;
        TreePath selection = explorerTree.getSelectionPath();
        if (selection != null && selection.getLastPathComponent() instanceof DefaultMutableTreeNode node) {
            selected = node.getUserObject();
        }
        rootNode.removeAllChildren();
        TreePath toSelect = null;
        for (TableRef ref : tables) {
            DefaultMutableTreeNode node = new DefaultMutableTreeNode(ref);
            rootNode.add(node);
            if (ref.equals(selected)) {
                toSelect = new TreePath(node.getPath());
            }
            List<ViewDefinition> views = viewsByTable == null ? null : viewsByTable.get(ref);
            if (views != null) {
                for (ViewDefinition view : views) {
                    ExplorerView explorerView = new ExplorerView(ref, view.name());
                    DefaultMutableTreeNode viewNode = new DefaultMutableTreeNode(explorerView);
                    node.add(viewNode);
                    if (explorerView.equals(selected)) {
                        toSelect = new TreePath(viewNode.getPath());
                    }
                }
            }
            if (diffDefinitions != null) {
                for (DiffDefinition definition : diffDefinitions) {
                    if (!sameTableRef(definition.tableA(), ref)) {
                        continue;
                    }
                    ExplorerDiff explorerDiff = new ExplorerDiff(ref, definition.name());
                    DefaultMutableTreeNode diffNode = new DefaultMutableTreeNode(explorerDiff);
                    node.add(diffNode);
                    if (explorerDiff.equals(selected)) {
                        toSelect = new TreePath(diffNode.getPath());
                    }
                }
            }
        }
        treeModel.reload();
        explorerTree.expandPath(new TreePath(rootNode.getPath()));
        for (int i = 0; i < rootNode.getChildCount(); i++) {
            DefaultMutableTreeNode child = (DefaultMutableTreeNode) rootNode.getChildAt(i);
            if (child.getChildCount() > 0) {
                explorerTree.expandPath(new TreePath(child.getPath()));
            }
        }
        if (toSelect != null) {
            explorerTree.setSelectionPath(toSelect);
        }
        emptyHint.setVisible(tables.isEmpty());
        if (tables.isEmpty()) {
            explorerTree.setVisible(false);
        } else {
            explorerTree.setVisible(true);
        }
        revalidate();
        repaint();
    }

    // ---- status/properties/state ----

    public void setStatusMessage(String message) {
        statusLabel.setText(message == null ? "" : message);
    }

    private static final class TableState {
        boolean loading;
        int rowCount;
        String error;
    }

    private final Map<TableTab, TableState> tableStates = new LinkedHashMap<>();

    public void onTableStateChanged(TableTab tab, boolean loading, int rowCount, String error) {
        TableState state = tableStates.computeIfAbsent(tab, t -> new TableState());
        state.loading = loading;
        state.rowCount = rowCount;
        state.error = error;
        if (activeTab() == tab) {
            updateActiveStateLabel();
        }
    }

    private void updateActiveStateLabel() {
        TableTab tab = activeTab();
        if (tab == null) {
            DiffTab diffTab = activeDiffTab();
            if (diffTab != null) {
                stateLabel.setText("Diff");
                return;
            }
            PivotTab pivot = activePivotTab();
            stateLabel.setText(pivot == null ? " " : (pivot.isLoading() ? "Loading pivot…" : "Pivot"));
            return;
        }
        TableState state = tableStates.get(tab);
        if (state == null) {
            stateLabel.setText("Loading…");
            return;
        }
        if (state.error != null) {
            stateLabel.setText("Error");
        } else if (state.loading) {
            stateLabel.setText("Loading…");
        } else {
            String count = NumberFormat.getIntegerInstance().format(state.rowCount) + " rows";
            if (!tab.filters().isEmpty()) {
                count += " (filtered)";
            }
            stateLabel.setText(count);
        }
    }

    public void updateTitle() {
        net.weichware.jtable.storage.Workspace ws = context.workspace();
        String label = ws.targetFile().map(Path::toString).orElse(ws.displayName());
        String star = ws.isDirty() ? " *" : "";
        setTitle("jtabular — " + label + star);
    }

    public void updateActions() {
        boolean blocked = context.isLifecycleBusy() || pendingWaiterActive;
        TableTab active = activeTab();
        if (newProjectItem != null) {
            newProjectItem.setEnabled(!blocked);
            openItem.setEnabled(!blocked);
            boolean partialBlocking = context.isSqlImportPartialStateBlocking();
            saveItem.setEnabled(!blocked && !partialBlocking);
            saveAsItem.setEnabled(!blocked && !partialBlocking);
            importItem.setEnabled(!blocked && !partialBlocking);
            importFixedWidthItem.setEnabled(!blocked && !partialBlocking);
            importAutoItem.setEnabled(!blocked && !partialBlocking);
            importJsonItem.setEnabled(!blocked && !partialBlocking);
            importXlsxItem.setEnabled(!blocked && !partialBlocking);
            importSqlItem.setEnabled(!blocked && !partialBlocking);
            importForeignItem.setEnabled(!blocked && !partialBlocking);
            PivotTab activePivot = activePivotTab();
            exportItem.setEnabled(!blocked && ((active != null && active.canExport())
                    || (activePivot != null && activePivot.result() != null
                    && !activePivot.result().isEmpty())));
            if (exportWorkbookItem != null) {
                exportWorkbookItem.setEnabled(!blocked);
            }
            resolveSqlImportItem.setEnabled(!blocked && partialBlocking);
            closeProjectItem.setEnabled(!blocked);
            exitItem.setEnabled(!blocked);
            newTableItem.setEnabled(!blocked);
            boolean editableBase = !blocked && active != null && active.isEditableSource()
                    && active.currentView() == null && !active.isResultTab();
            modifyTableItem.setEnabled(editableBase);
            renameTableItem.setEnabled(editableBase);
            deleteTableItem.setEnabled(editableBase);
            indexManagerItem.setEnabled(editableBase);
            addRowItem.setEnabled(!blocked && active != null && active.addButton().isEnabled() && active.canAddRow());
            deleteRowsItem.setEnabled(!blocked && active != null && active.canDeleteRows());
            clearFiltersItem.setEnabled(!blocked && active != null && active.clearFiltersButton().isEnabled());
            clearSortItem.setEnabled(!blocked && active != null && active.clearSortButton().isEnabled());
            copyCellsItem.setEnabled(!blocked && active != null && !active.isBroken()
                    && active.table().getSelectedRowCount() > 0);
            displaySettingsMenuItem.setEnabled(!blocked && active != null && active.isDisplaySettingsEditable());
            manageViewsItem.setEnabled(!blocked && active != null && !active.isResultTab());
            settingsItem.setEnabled(!blocked);
            if (sqlDockItem != null) {
                sqlDockItem.setEnabled(true);
            }
            if (sqlConsolePanel != null) {
                sqlConsolePanel.refreshEnabledState();
            }
        }
    }

    public void onLifecycleBusyChanged() {
        boolean busy = context.isLifecycleBusy();
        for (TableTab tab : allTabs()) {
            tab.onLifecycleStateChanged();
        }
        if (busy) {
            stateLabel.setText("Busy…");
        } else {
            updateActiveStateLabel();
        }
        updateActions();
    }

    public void onSaved(Path target, DisplayFormats formats) {
        for (TableTab tab : allTabs()) {
            if (!tab.isResultTab() || !tab.model().controller().isClosed()) {
                tab.onWorkspaceSaved(formats, null);
            }
        }
        for (PivotTab pivot : new ArrayList<>(pivotTabs)) {
            pivot.onWorkspaceSaved();
        }
        tableStates.clear();
        updateActiveStateLabel();
        updateTitle();
        updateRecentMenu();
        updateActions();
    }

    public void onSaveOrLifecycleFinished(boolean success) {
        refreshTabsAfterLifecycle();
        updateTitle();
        updateActions();
    }

    private void triggerActive(java.util.function.Consumer<TableTab> action) {
        TableTab active = activeTab();
        if (active != null && !context.isLifecycleBusy()) {
            action.accept(active);
        }
    }

    private TableTab activeTab() {
        int index = tabs.getSelectedIndex();
        if (index < 0 || index >= tabs.getTabCount()) {
            return null;
        }
        java.awt.Component component = tabs.getComponentAt(index);
        for (TableTab tab : allTabs()) {
            if (tab.component() == component) {
                return tab;
            }
        }
        return null;
    }

    // ---- recent files ----

    private void updateRecentMenu() {
        if (recentMenu == null) {
            return;
        }
        recentMenu.removeAll();
        List<Path> recent = context.recentFiles();
        if (recent.isEmpty()) {
            JMenuItem none = new JMenuItem("(no recent files)");
            none.setEnabled(false);
            recentMenu.add(none);
            return;
        }
        for (Path file : recent) {
            JMenuItem item = new JMenuItem(file.getFileName().toString() + " — " + file.getParent());
            item.setToolTipText(file.toString());
            item.addActionListener(e -> proceedOrResolveDirty(() ->
                    context.openProjectAsync(file, null,
                            error -> showNonModalError("Could not open project", error))));
            recentMenu.add(item);
        }
    }

    // ---- file actions/prompts ----

    private void requestNewProject() {
        proceedOrResolveDirty(() -> context.newProjectAsync(null,
                error -> showNonModalError("Could not create project", error)));
    }

    private void requestCloseProject() {
        proceedOrResolveDirty(() -> context.newProjectAsync(null,
                error -> showNonModalError("Could not close project", error)));
    }

    private void requestOpenProject() {
        JFileChooser chooser = new JFileChooser();
        Path current = context.workspace().targetFile().orElse(null);
        if (current != null && current.getParent() != null) {
            chooser.setCurrentDirectory(current.getParent().toFile());
        } else {
            chooser.setCurrentDirectory(new File(System.getProperty("user.home", ".")));
        }
        chooser.setDialogTitle("Open jtabular Project");
        chooser.setFileFilter(ProjectFileFilter.INSTANCE);
        chooser.setAcceptAllFileFilterUsed(true);
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        Path selected = chooser.getSelectedFile().toPath();
        proceedOrResolveDirty(() -> context.openProjectAsync(selected, null,
                error -> showNonModalError("Could not open project", error)));
    }

    private void requestSave() {
        if (context.isLifecycleBusy() || pendingWaiterActive) {
            return;
        }
        if (!resolveSqlPartialStateIfNeeded()) {
            return;
        }
        runAfterPendingEdits(() -> {
            if (context.isLifecycleBusy()) {
                return;
            }
            Path existing = context.workspace().targetFile().orElse(null);
            if (existing == null) {
                requestSaveAsNow();
            } else {
                saveTo(existing, null);
            }
        });
    }

    private void requestSaveAs() {
        if (context.isLifecycleBusy() || pendingWaiterActive) {
            return;
        }
        if (!resolveSqlPartialStateIfNeeded()) {
            return;
        }
        runAfterPendingEdits(this::requestSaveAsNow);
    }

    private void requestSaveAsNow() {
        if (context.isLifecycleBusy()) {
            return;
        }
        Path target = chooseSaveTarget();
        if (target != null) {
            saveTo(target, null);
        }
    }

    private Path chooseSaveTarget() {
        net.weichware.jtable.storage.Workspace ws = context.workspace();
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Save jtabular Project");
        chooser.setFileFilter(ProjectFileFilter.INSTANCE);
        Path existing = ws.targetFile().orElse(null);
        if (existing != null && existing.getParent() != null) {
            chooser.setCurrentDirectory(existing.getParent().toFile());
            chooser.setSelectedFile(existing.toFile());
        } else {
            chooser.setCurrentDirectory(new File(System.getProperty("user.home", ".")));
            chooser.setSelectedFile(new File(ws.displayName() + ".jtab.mv.db"));
        }
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return null;
        }
        Path physical = ProjectFiles.physicalPath(chooser.getSelectedFile().toPath());
        if (Files.exists(physical)) {
            int confirm = JOptionPane.showConfirmDialog(this,
                    "Replace existing file?\n" + physical, "Confirm Save As",
                    JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if (confirm != JOptionPane.YES_OPTION) {
                return null;
            }
        }
        return physical;
    }

    private void saveTo(Path target, Runnable onSuccess) {
        if (!flushAllPendingPivotEdits()) {
            setStatusMessage("Could not save: fix or discard the invalid pivot edit first");
            showNonModalError("Could not save pivot edit",
                    "The latest pivot edit failed validation/execution and was not saved.\n"
                            + "Fix or discard it in the pivot tab, then save again.");
            return;
        }
        context.saveAsync(target, () -> {
            updateRecentMenu();
            if (onSuccess != null) {
                onSuccess.run();
            }
        }, error -> {
            setStatusMessage(error);
            showNonModalError("Save failed", error);
        });
    }

    private enum DirtyChoice {
        SAVE, DISCARD, CANCEL
    }

    private DirtyChoice askSaveDiscardCancel() {
        Object[] options = {"Save", "Discard", "Cancel"};
        int choice = JOptionPane.showOptionDialog(this,
                "Save changes to \"" + context.workspace().displayName() + "\" before continuing?",
                "Unsaved changes", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE,
                null, options, options[0]);
        return switch (choice) {
            case 0 -> DirtyChoice.SAVE;
            case 1 -> DirtyChoice.DISCARD;
            default -> DirtyChoice.CANCEL;
        };
    }

    /**
     * Stops an active cell editor, waits for all pending edit writes/callbacks to settle,
     * then invokes the action on the EDT. Invalid cell input aborts the action.
     */
    private void runAfterPendingEdits(Runnable action) {
        if (context.isLifecycleBusy() || pendingWaiterActive) {
            return;
        }
        for (TableTab tab : allTabs()) {
            if (tab.table().isEditing()) {
                if (!tab.table().getCellEditor().stopCellEditing()) {
                    return; // invalid input keeps the cell in edit mode
                }
            }
        }
        if (!flushAllColumnPersistence()) {
            setStatusMessage("Could not persist column layout; action was cancelled");
            return;
        }
        if (!hasPendingEdits()) {
            action.run();
            return;
        }
        pendingWaiterActive = true;
        pendingContinuation = action;
        setStatusMessage("Waiting for pending edits to finish…");
        updateActions();
        if (pendingWaitTimer == null) {
            pendingWaitTimer = new javax.swing.Timer(20, e -> checkPendingWaiterDone());
            pendingWaitTimer.setRepeats(true);
        }
        pendingWaitTimer.start();
    }

    private boolean flushAllColumnPersistence() {
        for (TableTab tab : allTabs()) {
            if (!tab.flushColumnPersistence()) {
                return false;
            }
        }
        return true;
    }

    private boolean hasPendingEdits() {
        for (TableTab tab : allTabs()) {
            if (tab.hasPendingEdits()) {
                return true;
            }
        }
        return false;
    }

    private void checkPendingWaiterDone() {
        if (hasPendingEdits() || context.isLifecycleBusy()) {
            return;
        }
        if (pendingWaitTimer != null) {
            pendingWaitTimer.stop();
        }
        Runnable action = pendingContinuation;
        pendingContinuation = null;
        // One more EDT turn ensures already-queued coordinator callbacks (dirty/title/refresh)
        // have run before we inspect dirty state or discard the workspace.
        SwingUtilities.invokeLater(() -> {
            if (hasPendingEdits() || context.isLifecycleBusy()) {
                pendingWaiterActive = false;
                if (action != null) {
                    runAfterPendingEdits(action);
                }
                return;
            }
            pendingWaiterActive = false;
            updateActions();
            if (action != null) {
                action.run();
            }
        });
    }

    /** Resolves dirty state before continuing: clean/discard proceed; save proceeds after save. */
    private void proceedOrResolveDirty(Runnable proceed) {
        if (context.isLifecycleBusy() || pendingWaiterActive) {
            return;
        }
        runAfterPendingEdits(() -> proceedOrResolveDirtyNow(proceed));
    }

    private void proceedOrResolveDirtyNow(Runnable proceed) {
        if (context.isLifecycleBusy()) {
            return;
        }
        if (!resolveSqlPartialStateIfNeeded()) {
            return;
        }
        net.weichware.jtable.storage.Workspace ws = context.workspace();
        if (!ws.isDirty()) {
            proceed.run();
            return;
        }
        DirtyChoice choice = askSaveDiscardCancel();
        if (choice == DirtyChoice.CANCEL) {
            return;
        }
        if (choice == DirtyChoice.DISCARD) {
            proceed.run();
            return;
        }
        Path target = ws.targetFile().orElse(null);
        if (target == null) {
            target = chooseSaveTarget();
            if (target == null) {
                return;
            }
        }
        saveTo(target, proceed);
    }

    private boolean resolveSqlPartialStateIfNeeded() {
        if (!context.isSqlImportPartialStateBlocking()) {
            return true;
        }
        if (context.isLifecycleBusy() || pendingWaiterActive) {
            return false;
        }
        Path original = context.workspace().targetFile().orElse(null);
        boolean canReopen = original != null && Files.isRegularFile(original);
        String[] options = canReopen
                ? new String[]{"Continue with Partial Import", "Discard Project", "Reopen Original File", "Cancel"}
                : new String[]{"Continue with Partial Import", "Discard Project", "Cancel"};
        int choice = JOptionPane.showOptionDialog(this,
                "A failed SQL import left partial changes in the working copy.\n"
                        + "Save is disabled until you continue with those changes or discard/reopen the project.",
                "SQL import partial state", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null,
                options, options[0]);
        if (choice == 0) {
            context.resolveSqlImportPartialState();
            return true;
        }
        if (choice == 1) {
            context.newProjectAsync(null,
                    error -> showNonModalError("Could not create project", error));
            return false;
        }
        if (canReopen && choice == 2) {
            context.openProjectAsync(original, null,
                    error -> showNonModalError("Could not reopen original file", error));
            return false;
        }
        return false;
    }

    private void requestExport() {
        if (context.isLifecycleBusy() || pendingWaiterActive) {
            return;
        }
        runAfterPendingEdits(() -> {
            if (context.isLifecycleBusy()) {
                return;
            }
            PivotTab pivot = activePivotTab();
            if (activeTab() == null && pivot != null) {
                net.weichware.jtable.pivot.PivotExportDialog.show(this, context, pivot);
            } else {
                ExportDialog.show(this, context, activeTab());
            }
        });
    }

    private void requestExportWorkbook() {
        if (context.isLifecycleBusy() || pendingWaiterActive) {
            return;
        }
        runAfterPendingEdits(() -> {
            if (context.isLifecycleBusy()) {
                return;
            }
            List<WorkbookExportEntry> openEntries = WorkbookExportCatalog.captureOpenTabs(this);
            WorkbookExportDialog.show(this, context, openEntries);
        });
    }

    List<TableTab> openTableTabsForExport() {
        return List.copyOf(tableTabs);
    }

    List<TableTab> openResultTabsForExport() {
        return List.copyOf(resultTabs);
    }

    List<PivotTab> openPivotTabsForExport() {
        return List.copyOf(pivotTabs);
    }

    private void requestImportStructured(ImportFormat format) {
        if (context.isLifecycleBusy() || pendingWaiterActive
                || context.isSqlImportPartialStateBlocking()) {
            return;
        }
        runAfterPendingEdits(() -> {
            if (context.isLifecycleBusy()) {
                return;
            }
            JFileChooser chooser = new JFileChooser();
            Path current = context.workspace().targetFile().orElse(null);
            if (current != null && current.getParent() != null) {
                chooser.setCurrentDirectory(current.getParent().toFile());
            } else {
                chooser.setCurrentDirectory(new File(System.getProperty("user.home", ".")));
            }
            if (format == ImportFormat.XLSX) {
                chooser.setDialogTitle("Import XLSX");
                chooser.setFileFilter(new FileNameExtensionFilter("Excel workbook (*.xlsx)", "xlsx"));
            } else {
                chooser.setDialogTitle("Import JSON / NDJSON");
                chooser.setFileFilter(new FileNameExtensionFilter("JSON / NDJSON (*.json, *.ndjson, *.jsonl)",
                        "json", "ndjson", "jsonl"));
            }
            chooser.setAcceptAllFileFilterUsed(true);
            if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
                return;
            }
            Path selected = chooser.getSelectedFile().toPath();
            ImportFormat resolved = ImportFormat.resolve(selected, format, context.workspace(),
                    context.settingsStore());
            StructuredImportWizardDialog.show(this, context, selected, resolved);
        });
    }

    private void requestImportSql() {
        if (context.isLifecycleBusy() || pendingWaiterActive
                || context.isSqlImportPartialStateBlocking()) {
            return;
        }
        runAfterPendingEdits(() -> {
            if (context.isLifecycleBusy()) {
                return;
            }
            JFileChooser chooser = new JFileChooser();
            Path current = context.workspace().targetFile().orElse(null);
            if (current != null && current.getParent() != null) {
                chooser.setCurrentDirectory(current.getParent().toFile());
            } else {
                chooser.setCurrentDirectory(new File(System.getProperty("user.home", ".")));
            }
            chooser.setDialogTitle("Import SQL Script");
            chooser.setFileFilter(new FileNameExtensionFilter("SQL script (*.sql)", "sql"));
            chooser.setAcceptAllFileFilterUsed(true);
            if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
                return;
            }
            SqlImportDialog.show(this, context, chooser.getSelectedFile().toPath());
        });
    }

    private boolean activeEditableBaseTable() {
        TableTab active = activeTab();
        return active != null && active.isEditableSource() && active.currentView() == null
                && !active.isResultTab();
    }

    private void requestModifyTable() {
        if (context.isLifecycleBusy() || pendingWaiterActive || !activeEditableBaseTable()) {
            return;
        }
        runAfterPendingEdits(() -> {
            TableTab active = activeTab();
            if (!context.isLifecycleBusy() && active != null && activeEditableBaseTable()) {
                if (!flushPivotEditsForTable(active.ref())) {
                    setStatusMessage("Could not modify table: fix or discard the invalid pivot edit first");
                    showNonModalError("Could not modify table",
                            "The latest pivot edit for this table failed validation/execution and was not saved.");
                    return;
                }
                TableModificationDialog.show(this, context, active);
            }
        });
    }

    private void requestRenameTable() {
        if (context.isLifecycleBusy() || pendingWaiterActive || !activeEditableBaseTable()) {
            return;
        }
        runAfterPendingEdits(() -> {
            TableTab active = activeTab();
            if (context.isLifecycleBusy() || active == null || !activeEditableBaseTable()) {
                return;
            }
            TableRef ref = active.ref();
            String input = JOptionPane.showInputDialog(this, "New table name:", ref.name());
            if (input == null) {
                return;
            }
            String newName = input.trim();
            if (newName.isBlank() || newName.equals(ref.name())) {
                if (!newName.isBlank()) {
                    setStatusMessage("New table name must differ from \"" + ref.name() + "\"");
                }
                return;
            }
            if (!flushPivotEditsForTable(ref)) {
                setStatusMessage("Could not rename table: fix or discard the invalid pivot edit first");
                showNonModalError("Could not rename table",
                        "The latest pivot edit for this table failed validation/execution and was not saved.");
                return;
            }
            context.runSchemaTaskAsync("Renaming table…", ws ->
                    TableAdminService.renameTable(ws, ref, newName), result -> {
                onTableAltered(result);
                setStatusMessage("Renamed table to \"" + result.newRef().name() + "\""
                        + (result.warnings().isEmpty() ? "" : " (" + result.warnings().size() + " warning(s))"));
            }, failure -> {
                setStatusMessage(failure.message());
                showNonModalError("Could not rename table", failure.message());
            });
        });
    }

    private void requestDeleteTable() {
        if (context.isLifecycleBusy() || pendingWaiterActive || !activeEditableBaseTable()) {
            return;
        }
        runAfterPendingEdits(() -> {
            TableTab active = activeTab();
            if (context.isLifecycleBusy() || active == null || !activeEditableBaseTable()) {
                return;
            }
            TableRef ref = active.ref();
            int confirm = JOptionPane.showConfirmDialog(this,
                    "Delete table \"" + ref.displayName() + "\" and its views/metadata?\n"
                            + "The original project file is unchanged until Save.",
                    "Delete table", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if (confirm != JOptionPane.YES_OPTION) {
                return;
            }
            context.runSchemaTaskAsync("Deleting table…", ws ->
                    TableAdminService.deleteTable(ws, ref), result -> {
                onTableDeleted(ref);
                setStatusMessage("Deleted table \"" + ref.displayName() + "\"");
                if (!result.warnings().isEmpty()) {
                    showNonModalError("Table deleted", String.join("\n", result.warnings()));
                }
            }, failure -> {
                if (failure.partialState()) {
                    onTableDeleted(ref);
                }
                setStatusMessage(failure.message());
                showNonModalError("Could not delete table", failure.message());
            });
        });
    }

    private void requestIndexManager() {
        if (context.isLifecycleBusy() || pendingWaiterActive || !activeEditableBaseTable()) {
            return;
        }
        runAfterPendingEdits(() -> {
            TableTab active = activeTab();
            if (!context.isLifecycleBusy() && active != null && activeEditableBaseTable()) {
                IndexManagerDialog.show(this, context, active);
            }
        });
    }

    /** Refreshes explorer/tabs after a schema task failure (reloading tabs on partial state). */
    public void onSchemaTaskFailed(boolean partialState) {
        if (partialState) {
            reloadBaseTabsAfterSql();
        }
        refreshExplorer();
        updateTitle();
        updateActions();
    }

    /** Updates tabs and explorer after a modify/rename operation (called on the EDT). */
    public void onTableAltered(TableAlterService.AlterResult result) {
        boolean renamed = !result.oldRef().equals(result.newRef());
        if (renamed) {
            removeTabForRef(result.oldRef());
            closePivotTabsForTable(result.oldRef());
        }
        closeDiffTabsForTable(result.oldRef());
        if (!result.newRef().equals(result.oldRef())) {
            closeDiffTabsForTable(result.newRef());
        }
        reloadBaseTabsAfterSql();
        refreshExplorer();
        updateTitle();
        updateActions();
        if (renamed) {
            context.openTable(result.newRef());
        }
        setStatusMessage("Table \"" + result.newRef().name() + "\" updated");
        if (!result.warnings().isEmpty()) {
            showNonModalError("Table updated", String.join("\n", result.warnings()));
        }
    }

    /** Closes a table tab after its table was deleted (called on the EDT). */
    public void onTableDeleted(TableRef ref) {
        removeTabForRef(ref);
        closePivotTabsForTable(ref);
        closeDiffTabsForTable(ref);
        reloadBaseTabsAfterSql();
        refreshExplorer();
        updateTitle();
        updateActions();
    }

    private void removeTabForRef(TableRef ref) {
        TableTab tab = tabsByRef.remove(ref);
        if (tab == null) {
            return;
        }
        int index = tabs.indexOfComponent(tab.component());
        tab.dispose();
        tableTabs.remove(tab);
        resultTabs.remove(tab);
        tableStates.remove(tab);
        if (index >= 0) {
            tabs.removeTabAt(index);
        }
    }

    private void requestImportForeign() {
        if (context.isLifecycleBusy() || pendingWaiterActive
                || context.isSqlImportPartialStateBlocking()) {
            return;
        }
        runAfterPendingEdits(() -> {
            if (!context.isLifecycleBusy()) {
                ForeignImportWizardDialog.show(this, context);
            }
        });
    }

    private void requestImportAutoDetect() {
        if (context.isLifecycleBusy() || pendingWaiterActive
                || context.isSqlImportPartialStateBlocking()) {
            return;
        }
        runAfterPendingEdits(() -> {
            if (context.isLifecycleBusy()) {
                return;
            }
            JFileChooser chooser = new JFileChooser();
            Path current = context.workspace().targetFile().orElse(null);
            if (current != null && current.getParent() != null) {
                chooser.setCurrentDirectory(current.getParent().toFile());
            } else {
                chooser.setCurrentDirectory(new File(System.getProperty("user.home", ".")));
            }
            chooser.setDialogTitle("Import data file (auto-detect)");
            chooser.setFileFilter(new FileNameExtensionFilter(
                    "Data files (*.csv, *.tsv, *.txt, *.dat, *.json, *.ndjson, *.jsonl, *.xlsx, *.sql)",
                    "csv", "tsv", "txt", "dat", "json", "ndjson", "jsonl", "xlsx", "sql"));
            chooser.setAcceptAllFileFilterUsed(true);
            if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
                return;
            }
            StructuredImportWizardDialog.show(this, context, chooser.getSelectedFile().toPath());
        });
    }

    private void requestImportFixedWidth() {
        if (context.isLifecycleBusy() || pendingWaiterActive
                || context.isSqlImportPartialStateBlocking()) {
            return;
        }
        runAfterPendingEdits(() -> {
            if (context.isLifecycleBusy()) {
                return;
            }
            JFileChooser chooser = new JFileChooser();
            Path current = context.workspace().targetFile().orElse(null);
            if (current != null && current.getParent() != null) {
                chooser.setCurrentDirectory(current.getParent().toFile());
            } else {
                chooser.setCurrentDirectory(new File(System.getProperty("user.home", ".")));
            }
            chooser.setDialogTitle("Import fixed width");
            chooser.setFileFilter(new FileNameExtensionFilter("Fixed width (*.dat, *.txt)",
                    "dat", "txt"));
            chooser.setAcceptAllFileFilterUsed(true);
            if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
                return;
            }
            FixedWidthImportWizardDialog.show(this, context, chooser.getSelectedFile().toPath());
        });
    }

    private void requestImportCsv() {
        if (context.isLifecycleBusy() || pendingWaiterActive
                || context.isSqlImportPartialStateBlocking()) {
            return;
        }
        runAfterPendingEdits(this::requestImportCsvNow);
    }

    private void requestImportCsvNow() {
        if (context.isLifecycleBusy()) {
            return;
        }
        JFileChooser chooser = new JFileChooser();
        Path current = context.workspace().targetFile().orElse(null);
        if (current != null && current.getParent() != null) {
            chooser.setCurrentDirectory(current.getParent().toFile());
        } else {
            chooser.setCurrentDirectory(new File(System.getProperty("user.home", ".")));
        }
        chooser.setDialogTitle("Import CSV / TSV");
        chooser.setFileFilter(new FileNameExtensionFilter("CSV / TSV (*.csv, *.tsv, *.txt)", "csv", "tsv", "txt"));
        chooser.setAcceptAllFileFilterUsed(true);
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        Path file = chooser.getSelectedFile().toPath();
        CsvWizardDialog.show(this, context, file);
    }

    private void requestExit() {
        if (context.isLifecycleBusy()) {
            return;
        }
        proceedOrResolveDirty(() -> context.shutdownAndExit());
    }

    public void showNonModalError(String title, String message) {
        JDialog dialog = new JDialog(this, title, false);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        JTextArea area = new JTextArea(message == null ? "" : message);
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setOpaque(false);
        area.setBorder(UiSizing.emptyBorder(10, 10, 10, 10));
        UiSizing.setPreferredSize(area, 460, Math.min(260, 60 + (message == null ? 0 : message.length() / 2)));
        JButton close = new JButton("Close");
        close.addActionListener(e -> dialog.dispose());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(close);
        dialog.getContentPane().setLayout(new BorderLayout());
        dialog.getContentPane().add(new JScrollPane(area), BorderLayout.CENTER);
        dialog.getContentPane().add(buttons, BorderLayout.SOUTH);
        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }
}
