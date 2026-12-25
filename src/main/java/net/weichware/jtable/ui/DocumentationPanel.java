package net.weichware.jtable.ui;

import com.formdev.flatlaf.FlatClientProperties;
import net.weichware.jtable.help.DocCatalog;
import net.weichware.jtable.help.DocPage;
import net.weichware.jtable.help.DocParser;
import net.weichware.jtable.help.DocSearch;
import net.weichware.jtable.help.ParsedDoc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextField;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.ToolTipManager;
import javax.swing.UIManager;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.event.HyperlinkEvent;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultHighlighter;
import javax.swing.text.Element;
import javax.swing.text.Highlighter;
import javax.swing.text.html.HTMLDocument;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import javax.swing.tree.TreeSelectionModel;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.GridBagLayout;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Rectangle2D;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Documentation browser content: back/forward navigation, a sidebar with a clickable table
 * of contents and live full-text search, and a rendered page with in-page and external
 * links. The panel owns no window; {@link DocumentationWindow} supplies persistence and
 * external link handling, which also makes the panel testable headlessly.
 */
public final class DocumentationPanel extends JPanel {

    private static final Logger LOG = LoggerFactory.getLogger(DocumentationPanel.class);

    private static final String CARD_TOC = "toc";
    private static final String CARD_RESULTS = "results";
    private static final String CARD_EMPTY = "empty";

    private record Location(String pageId, String anchor, String highlightQuery) {
        boolean sameTarget(Location other) {
            return other != null && pageId.equals(other.pageId) && anchor.equals(other.anchor);
        }
    }

    private record TocItem(String pageId, String anchor, String label) {
        @Override
        public String toString() {
            return label;
        }
    }

    private record LevelNode(int level, DefaultMutableTreeNode node) {
    }

    private final DocCatalog catalog;
    private final ExternalLinkOpener externalLinks;
    private final DocSearch search;

    private final Map<String, ParsedDoc> parsedDocs = new LinkedHashMap<>();
    private final Map<String, TreePath> tocPaths = new HashMap<>();
    private final List<Location> history = new ArrayList<>();
    private int historyIndex = -1;
    private Location current;
    private boolean syncingTree;
    private boolean searchUpdatePending;

    private final JEditorPane content = new WrappingEditorPane();
    private final JScrollPane contentScroll;
    private final JLabel pageTitleLabel = new JLabel(" ");
    private final JButton backButton = new JButton("Back");
    private final JButton forwardButton = new JButton("Forward");
    private final JButton homeButton = new JButton("Home");
    private final JTextField searchField = new JTextField();
    private final DefaultListModel<DocSearch.Result> resultsModel = new DefaultListModel<>();
    private final JList<DocSearch.Result> resultsList = new JList<>(resultsModel);
    private final JTree tocTree = new JTree();
    private final CardLayout sidebarCards = new CardLayout();
    private final JPanel sidebarPanels = new JPanel(sidebarCards);
    private final JLabel noResultsLabel = new JLabel("", SwingConstants.CENTER);
    private final JSplitPane splitPane;

    public DocumentationPanel(DocCatalog catalog, ExternalLinkOpener externalLinks) {
        super(new BorderLayout());
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.externalLinks = Objects.requireNonNull(externalLinks, "externalLinks");

        DocParser parser = new DocParser();
        List<ParsedDoc> docs = new ArrayList<>();
        for (DocPage page : catalog.pages()) {
            try {
                ParsedDoc parsed = parser.parse(page, catalog);
                parsedDocs.put(parsed.id(), parsed);
                docs.add(parsed);
            } catch (RuntimeException e) {
                LOG.warn("Could not parse documentation page '{}'", page.id(), e);
            }
        }
        this.search = new DocSearch(docs);

        JPanel toolbar = createToolbar();
        JPanel sidebar = createSidebar();
        configureContent();
        contentScroll = new JScrollPane(content);
        contentScroll.setBorder(BorderFactory.createEmptyBorder());
        contentScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        splitPane = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, sidebar, contentScroll);
        splitPane.setResizeWeight(0.0);
        splitPane.setContinuousLayout(true);
        splitPane.setOneTouchExpandable(false);
        splitPane.setBorder(BorderFactory.createEmptyBorder());

        add(toolbar, BorderLayout.NORTH);
        add(splitPane, BorderLayout.CENTER);

        installKeyBindings();
        populateToc();
        updatePageTitleFont();

        if (parsedDocs.isEmpty()) {
            showUnavailable();
        } else {
            open(DocCatalog.INDEX_ID, "");
        }
    }

    private JPanel createToolbar() {
        backButton.setToolTipText("Back (Alt+Left)");
        forwardButton.setToolTipText("Forward (Alt+Right)");
        homeButton.setToolTipText("Documentation home");
        backButton.addActionListener(e -> goBack());
        forwardButton.addActionListener(e -> goForward());
        homeButton.addActionListener(e -> goHome());

        JPanel nav = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        nav.add(backButton);
        nav.add(forwardButton);
        nav.add(homeButton);

        JPanel toolbar = new JPanel(new BorderLayout());
        toolbar.setBorder(UiSizing.emptyBorder(8, 8, 8, 8));
        toolbar.add(nav, BorderLayout.WEST);
        pageTitleLabel.setBorder(UiSizing.emptyBorder(0, 10, 0, 0));
        toolbar.add(pageTitleLabel, BorderLayout.CENTER);
        return toolbar;
    }

    private JPanel createSidebar() {
        searchField.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, "Search documentation");
        searchField.setToolTipText("Search titles, headings and text (Ctrl+F)");
        searchField.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                scheduleSearchUpdate();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                scheduleSearchUpdate();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                scheduleSearchUpdate();
            }
        });
        searchField.addActionListener(e -> openFirstOrSelectedResult());
        searchField.getInputMap(JComponent.WHEN_FOCUSED)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "clearDocsSearch");
        searchField.getActionMap().put("clearDocsSearch", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                searchField.setText("");
            }
        });

        tocTree.setRootVisible(false);
        tocTree.setShowsRootHandles(true);
        tocTree.getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);
        tocTree.setCellRenderer(new TocRenderer());
        ToolTipManager.sharedInstance().registerComponent(tocTree);
        tocTree.addTreeSelectionListener(e -> {
            if (syncingTree) {
                return;
            }
            TreePath path = tocTree.getSelectionPath();
            if (path == null) {
                return;
            }
            Object last = path.getLastPathComponent();
            if (last instanceof DefaultMutableTreeNode node && node.getUserObject() instanceof TocItem item) {
                navigate(new Location(item.pageId(), item.anchor(), null), true);
            }
        });

        resultsList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        resultsList.setCellRenderer(new ResultRenderer());
        resultsList.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (SwingUtilities.isLeftMouseButton(e) && e.getClickCount() == 1) {
                    int index = resultsList.locationToIndex(e.getPoint());
                    if (index >= 0 && resultsList.getCellBounds(index, index) != null
                            && resultsList.getCellBounds(index, index).contains(e.getPoint())) {
                        resultsList.setSelectedIndex(index);
                        openResult(index);
                    }
                }
            }
        });
        resultsList.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "openDocsResult");
        resultsList.getActionMap().put("openDocsResult", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                openFirstOrSelectedResult();
            }
        });

        JScrollPane tocScroll = new JScrollPane(tocTree);
        tocScroll.setBorder(BorderFactory.createEmptyBorder());
        JScrollPane resultsScroll = new JScrollPane(resultsList);
        resultsScroll.setBorder(BorderFactory.createEmptyBorder());
        JPanel emptyCard = new JPanel(new GridBagLayout());
        noResultsLabel.setBorder(UiSizing.emptyBorder(12, 12, 12, 12));
        emptyCard.add(noResultsLabel);

        sidebarPanels.add(tocScroll, CARD_TOC);
        sidebarPanels.add(resultsScroll, CARD_RESULTS);
        sidebarPanels.add(emptyCard, CARD_EMPTY);

        JPanel searchRow = new JPanel(new BorderLayout());
        searchRow.setBorder(UiSizing.emptyBorder(8, 8, 6, 8));
        searchRow.add(searchField, BorderLayout.CENTER);

        JPanel sidebar = new JPanel(new BorderLayout());
        sidebar.add(searchRow, BorderLayout.NORTH);
        sidebar.add(sidebarPanels, BorderLayout.CENTER);
        UiSizing.setPreferredSize(sidebar, 300, 0);
        UiSizing.setMinimumSize(sidebar, 200, 0);
        sidebarCards.show(sidebarPanels, CARD_TOC);
        return sidebar;
    }

    private void configureContent() {
        content.setContentType("text/html");
        content.setEditable(false);
        content.setBorder(UiSizing.emptyBorder(16, 20, 20, 20));
        content.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, Boolean.TRUE);
        content.addHyperlinkListener(e -> {
            if (e.getEventType() == HyperlinkEvent.EventType.ACTIVATED) {
                String href = e.getDescription();
                if (href == null && e.getURL() != null) {
                    href = e.getURL().toString();
                }
                followLink(href);
            }
        });
    }

    private void installKeyBindings() {
        int shortcutMask;
        try {
            shortcutMask = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
        } catch (RuntimeException e) {
            shortcutMask = InputEvent.CTRL_DOWN_MASK;
        }
        getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_F, shortcutMask), "focusDocsSearch");
        getActionMap().put("focusDocsSearch", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                focusSearch();
            }
        });
        getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, InputEvent.ALT_DOWN_MASK), "docsBack");
        getActionMap().put("docsBack", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                goBack();
            }
        });
        getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, InputEvent.ALT_DOWN_MASK), "docsForward");
        getActionMap().put("docsForward", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                goForward();
            }
        });
    }

    private void populateToc() {
        DefaultMutableTreeNode root = new DefaultMutableTreeNode();
        for (ParsedDoc doc : parsedDocs.values()) {
            DefaultMutableTreeNode pageNode = new DefaultMutableTreeNode(new TocItem(doc.id(), "", doc.title()));
            root.add(pageNode);
            tocPaths.put(key(doc.id(), ""), new TreePath(pageNode.getPath()));

            Deque<LevelNode> stack = new ArrayDeque<>();
            stack.push(new LevelNode(1, pageNode));
            for (ParsedDoc.Heading heading : doc.headings()) {
                if (heading.level() <= 1) {
                    continue;
                }
                DefaultMutableTreeNode headingNode = new DefaultMutableTreeNode(
                        new TocItem(doc.id(), heading.anchor(), heading.text()));
                while (!stack.isEmpty() && stack.peek().level() >= heading.level()) {
                    stack.pop();
                }
                DefaultMutableTreeNode parent = stack.isEmpty() ? pageNode : stack.peek().node();
                parent.add(headingNode);
                tocPaths.put(key(doc.id(), heading.anchor()), new TreePath(headingNode.getPath()));
                stack.push(new LevelNode(heading.level(), headingNode));
            }
        }
        tocTree.setModel(new DefaultTreeModel(root));
        if (!parsedDocs.isEmpty()) {
            ParsedDoc index = parsedDocs.get(DocCatalog.INDEX_ID);
            if (index != null) {
                TreePath pagePath = tocPaths.get(key(index.id(), ""));
                if (pagePath != null) {
                    tocTree.expandPath(pagePath);
                }
            }
        }
    }

    private static String key(String pageId, String anchor) {
        return pageId + '\u0000' + (anchor == null ? "" : anchor);
    }

    /** Opens a page as a fresh starting point, clearing the navigation history. */
    public void open(String pageId, String anchor) {
        Location location = resolve(pageId, anchor);
        if (location == null) {
            return;
        }
        history.clear();
        history.add(location);
        historyIndex = 0;
        show(location, false);
    }

    private Location resolve(String pageId, String anchor) {
        if (parsedDocs.isEmpty()) {
            return null;
        }
        String cleanAnchor = anchor == null ? "" : anchor.trim();
        if (pageId != null && parsedDocs.containsKey(pageId)) {
            return new Location(pageId, cleanAnchor, null);
        }
        Location home = homeLocation();
        return home == null ? null : new Location(home.pageId(), "", null);
    }

    private Location homeLocation() {
        if (parsedDocs.isEmpty()) {
            return null;
        }
        if (parsedDocs.containsKey(DocCatalog.INDEX_ID)) {
            return new Location(DocCatalog.INDEX_ID, "", null);
        }
        return new Location(parsedDocs.keySet().iterator().next(), "", null);
    }

    private void navigate(Location location, boolean recordHistory) {
        if (location == null || !parsedDocs.containsKey(location.pageId())) {
            return;
        }
        Location next = new Location(location.pageId(), location.anchor() == null ? "" : location.anchor(),
                location.highlightQuery());
        if (recordHistory) {
            if (historyIndex >= 0 && historyIndex < history.size()
                    && history.get(historyIndex).sameTarget(next)) {
                history.set(historyIndex, next);
                show(next, false);
                return;
            }
            while (history.size() > historyIndex + 1) {
                history.remove(history.size() - 1);
            }
            history.add(next);
            historyIndex = history.size() - 1;
        }
        show(next, false);
    }

    private void goBack() {
        if (historyIndex <= 0) {
            return;
        }
        historyIndex--;
        show(history.get(historyIndex), false);
    }

    private void goForward() {
        if (historyIndex >= history.size() - 1) {
            return;
        }
        historyIndex++;
        show(history.get(historyIndex), false);
    }

    private void goHome() {
        Location home = homeLocation();
        if (home != null) {
            navigate(home, true);
        }
    }

    private void show(Location location, boolean preserveScroll) {
        ParsedDoc doc = parsedDocs.get(location.pageId());
        if (doc == null) {
            return;
        }
        double scrollFraction = preserveScroll && current != null ? scrollFraction() : 0;
        current = location;

        applyThemeColors();
        content.setText(buildPageHtml(doc));
        content.setCaretPosition(0);
        pageTitleLabel.setText(doc.title());
        int firstHighlight = applyHighlights(location.highlightQuery());
        syncTocSelection();
        updateNavigation();

        if (preserveScroll) {
            SwingUtilities.invokeLater(() -> {
                if (current == location) {
                    setScrollFraction(scrollFraction);
                }
            });
        } else if (!location.anchor().isEmpty()) {
            String anchor = location.anchor();
            SwingUtilities.invokeLater(() -> {
                if (current == location) {
                    scrollToAnchor(anchor);
                }
            });
        } else if (firstHighlight >= 0) {
            int offset = firstHighlight;
            SwingUtilities.invokeLater(() -> {
                if (current == location) {
                    scrollToOffset(offset, null);
                }
            });
        } else {
            SwingUtilities.invokeLater(() -> {
                if (current == location) {
                    contentScroll.getViewport().setViewPosition(new Point(0, 0));
                }
            });
        }
    }

    /** Re-renders the current page for a new theme or UI zoom while keeping the scroll position. */
    public void refreshAppearance() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::refreshAppearance);
            return;
        }
        double fraction = dividerFraction();
        updatePageTitleFont();
        if (current == null) {
            if (parsedDocs.isEmpty()) {
                renderUnavailable();
            }
        } else {
            show(current, true);
        }
        scheduleDividerFraction(fraction);
        tocTree.repaint();
        resultsList.repaint();
    }

    private void applyThemeColors() {
        Color bg = UIManager.getColor("TextPane.background");
        if (bg == null) {
            bg = getBackground();
        }
        Color fg = UIManager.getColor("TextPane.foreground");
        if (fg == null) {
            fg = getForeground();
        }
        content.setBackground(bg);
        content.setForeground(fg);
    }

    private void updatePageTitleFont() {
        Font base = UIManager.getFont("Label.font");
        if (base == null) {
            base = getFont();
        }
        if (base != null) {
            pageTitleLabel.setFont(base.deriveFont(Font.BOLD));
        }
    }

    private String buildPageHtml(ParsedDoc doc) {
        return themedHtml(doc.html());
    }

    private String themedHtml(String body) {
        return "<html><head><style type=\"text/css\">"
                + buildCss()
                + "</style></head><body>"
                + body
                + "</body></html>";
    }

    private String buildCss() {
        Color bg = content.getBackground();
        Color fg = content.getForeground();
        Color muted = UIManager.getColor("Label.disabledForeground");
        if (muted == null) {
            muted = blend(fg, bg, 0.45f);
        }
        Color border = UIManager.getColor("Component.borderColor");
        if (border == null) {
            border = blend(fg, bg, 0.22f);
        }
        Color link = UIManager.getColor("Component.linkColor");
        if (link == null) {
            link = luminance(bg) < 0.5 ? new Color(0x7AA7FF) : new Color(0x1F5FBF);
        }
        Color codeBg = blend(fg, bg, 0.08f);
        Color quoteBg = blend(fg, bg, 0.04f);
        Color tableHeaderBg = blend(fg, bg, 0.07f);
        Font baseFont = UIManager.getFont("TextPane.font");
        if (baseFont == null) {
            baseFont = content.getFont();
        }
        int base = baseFont != null ? baseFont.getSize() : 12;
        int code = Math.max(1, base - 1);
        String fgHex = hex(fg);
        String mutedHex = hex(muted);
        String linkHex = hex(link);
        String borderHex = hex(border);
        String codeBgHex = hex(codeBg);
        StringBuilder css = new StringBuilder();
        css.append("body { color: ").append(fgHex).append("; background-color: ").append(hex(bg))
                .append("; font-size: ").append(pt(base)).append("; margin: 0pt; }\n");
        css.append("h1 { color: ").append(fgHex).append("; font-size: ").append(pt(base * 1.9f))
                .append("; margin-top: 0pt; margin-bottom: 10pt; }\n");
        css.append("h2 { color: ").append(fgHex).append("; font-size: ").append(pt(base * 1.4f))
                .append("; margin-top: 18pt; margin-bottom: 6pt; }\n");
        css.append("h3 { color: ").append(fgHex).append("; font-size: ").append(pt(base * 1.15f))
                .append("; margin-top: 14pt; margin-bottom: 4pt; }\n");
        css.append("h4 { color: ").append(fgHex).append("; font-size: ").append(pt(base))
                .append("; margin-top: 12pt; margin-bottom: 4pt; }\n");
        css.append("h5 { color: ").append(fgHex).append("; font-size: ").append(pt(base))
                .append("; margin-top: 10pt; margin-bottom: 3pt; }\n");
        css.append("h6 { color: ").append(mutedHex).append("; font-size: ").append(pt(base))
                .append("; margin-top: 10pt; margin-bottom: 3pt; }\n");
        css.append("p { margin-top: 0pt; margin-bottom: 10pt; }\n");
        css.append("ul { margin-top: 0pt; margin-bottom: 10pt; }\n");
        css.append("ol { margin-top: 0pt; margin-bottom: 10pt; }\n");
        css.append("li { margin-bottom: 3pt; }\n");
        css.append("a { color: ").append(linkHex).append("; text-decoration: underline; }\n");
        css.append("code { font-family: Monospaced; font-size: ").append(pt(code))
                .append("; background-color: ").append(codeBgHex).append("; }\n");
        css.append("pre { font-family: Monospaced; font-size: ").append(pt(code))
                .append("; background-color: ").append(codeBgHex)
                .append("; margin-top: 4pt; margin-bottom: 12pt; margin-left: 0pt; margin-right: 0pt; }\n");
        css.append("blockquote { color: ").append(mutedHex).append("; background-color: ").append(hex(quoteBg))
                .append("; margin-top: 0pt; margin-bottom: 10pt; margin-left: 14pt; margin-right: 0pt; }\n");
        css.append("hr { color: ").append(borderHex).append("; }\n");
        css.append("table { border: 1px solid ").append(borderHex)
                .append("; margin-top: 0pt; margin-bottom: 10pt; }\n");
        css.append("th { border: 1px solid ").append(borderHex).append("; background-color: ")
                .append(hex(tableHeaderBg)).append("; padding: 4pt; }\n");
        css.append("td { border: 1px solid ").append(borderHex).append("; padding: 4pt; }\n");
        return css.toString();
    }

    private static String pt(float size) {
        return Math.max(1, Math.round(size)) + "pt";
    }

    private static String hex(Color color) {
        return String.format(Locale.ROOT, "#%02x%02x%02x", color.getRed(), color.getGreen(), color.getBlue());
    }

    private static Color blend(Color foreground, Color background, float amount) {
        float a = Math.max(0f, Math.min(1f, amount));
        return new Color(
                Math.round(foreground.getRed() * a + background.getRed() * (1 - a)),
                Math.round(foreground.getGreen() * a + background.getGreen() * (1 - a)),
                Math.round(foreground.getBlue() * a + background.getBlue() * (1 - a)));
    }

    private static float luminance(Color color) {
        return (0.2126f * color.getRed() + 0.7152f * color.getGreen() + 0.0722f * color.getBlue()) / 255f;
    }

    private int applyHighlights(String query) {
        content.getHighlighter().removeAllHighlights();
        if (query == null || query.isBlank()) {
            return -1;
        }
        String text;
        try {
            text = content.getDocument().getText(0, content.getDocument().getLength());
        } catch (BadLocationException e) {
            return -1;
        }
        List<int[]> ranges = DocSearch.matchRanges(text, query);
        if (ranges.isEmpty()) {
            return -1;
        }
        Color highlight = luminance(content.getBackground()) < 0.5
                ? new Color(255, 193, 7, 95)
                : new Color(255, 235, 59, 140);
        Highlighter.HighlightPainter painter = new DefaultHighlighter.DefaultHighlightPainter(highlight);
        int first = -1;
        for (int[] range : ranges) {
            try {
                content.getHighlighter().addHighlight(range[0], range[1], painter);
                if (first < 0) {
                    first = range[0];
                }
            } catch (BadLocationException ignored) {
                // Document changed while highlighting; skip stale ranges.
            }
        }
        return first;
    }

    private void syncTocSelection() {
        if (current == null) {
            return;
        }
        TreePath path = tocPaths.get(key(current.pageId(), current.anchor()));
        if (path == null) {
            path = tocPaths.get(key(current.pageId(), ""));
        }
        if (path == null) {
            return;
        }
        syncingTree = true;
        try {
            TreePath parent = path.getParentPath();
            if (parent != null) {
                tocTree.expandPath(parent);
            }
            tocTree.setSelectionPath(path);
            tocTree.scrollPathToVisible(path);
        } finally {
            syncingTree = false;
        }
    }

    private void updateNavigation() {
        boolean hasDocs = !parsedDocs.isEmpty();
        backButton.setEnabled(hasDocs && historyIndex > 0);
        forwardButton.setEnabled(hasDocs && historyIndex < history.size() - 1);
        homeButton.setEnabled(hasDocs);
        searchField.setEnabled(hasDocs);
    }

    private void scrollToAnchor(String anchor) {
        if (!(content.getDocument() instanceof HTMLDocument html)) {
            return;
        }
        Element element = html.getElement(anchor);
        if (element != null) {
            scrollToOffset(element.getStartOffset(), null);
        }
    }

    private void scrollToOffset(int offset, Location expected) {
        if (expected != null && current != expected) {
            return;
        }
        try {
            Rectangle2D rect = content.modelToView2D(offset);
            if (rect != null) {
                int y = Math.max(0, (int) rect.getY() - UiSizing.px(12));
                content.scrollRectToVisible(new Rectangle((int) rect.getX(), y, 1,
                        Math.max(1, (int) rect.getHeight() + UiSizing.px(24))));
            }
        } catch (BadLocationException ignored) {
            // Offset no longer exists after a document change.
        }
    }

    private double scrollFraction() {
        javax.swing.JViewport viewport = contentScroll.getViewport();
        int max = viewport.getViewSize().height - viewport.getExtentSize().height;
        if (max <= 0) {
            return 0;
        }
        return Math.max(0, Math.min(1, viewport.getViewPosition().y / (double) max));
    }

    private void setScrollFraction(double fraction) {
        contentScroll.validate();
        javax.swing.JViewport viewport = contentScroll.getViewport();
        int max = viewport.getViewSize().height - viewport.getExtentSize().height;
        if (max <= 0) {
            return;
        }
        int y = (int) Math.round(Math.max(0, Math.min(1, fraction)) * max);
        viewport.setViewPosition(new Point(0, y));
    }

    private void scheduleSearchUpdate() {
        if (searchUpdatePending) {
            return;
        }
        searchUpdatePending = true;
        SwingUtilities.invokeLater(() -> {
            searchUpdatePending = false;
            updateSearch();
        });
    }

    private void updateSearch() {
        String query = searchField.getText() == null ? "" : searchField.getText().trim();
        if (current != null && current.highlightQuery() != null) {
            updateHighlightQuery(query.isEmpty() ? null : query);
        }
        if (query.isEmpty()) {
            resultsModel.clear();
            sidebarCards.show(sidebarPanels, CARD_TOC);
            return;
        }
        List<DocSearch.Result> results = search.search(query);
        resultsModel.clear();
        for (DocSearch.Result result : results) {
            resultsModel.addElement(result);
        }
        if (results.isEmpty()) {
            noResultsLabel.setText("<html><center>No results for <b>"
                    + DocSearch.escapeHtml(query) + "</b></center></html>");
            sidebarCards.show(sidebarPanels, CARD_EMPTY);
        } else {
            resultsList.clearSelection();
            sidebarCards.show(sidebarPanels, CARD_RESULTS);
        }
    }

    private void updateHighlightQuery(String query) {
        if (current == null) {
            return;
        }
        Location updated = new Location(current.pageId(), current.anchor(), query);
        current = updated;
        if (historyIndex >= 0 && historyIndex < history.size()) {
            history.set(historyIndex, updated);
        }
        applyHighlights(query);
    }

    private void openFirstOrSelectedResult() {
        if (resultsModel.isEmpty()) {
            return;
        }
        int index = resultsList.getSelectedIndex();
        openResult(index >= 0 ? index : 0);
    }

    private void openResult(int index) {
        if (index < 0 || index >= resultsModel.size()) {
            return;
        }
        DocSearch.Result result = resultsModel.getElementAt(index);
        if (!parsedDocs.containsKey(result.pageId())) {
            return;
        }
        String query = searchField.getText() == null ? "" : searchField.getText().trim();
        Location location = new Location(result.pageId(), result.anchor() == null ? "" : result.anchor(),
                query.isEmpty() ? null : query);
        navigate(location, true);
        content.requestFocusInWindow();
    }

    /** Routes an activated link: internal documentation links navigate in place, web links go out. */
    void followLink(String href) {
        if (href == null) {
            return;
        }
        String target = href.trim();
        if (target.isEmpty()) {
            return;
        }
        if (target.regionMatches(true, 0, DocParser.INTERNAL_SCHEME, 0, DocParser.INTERNAL_SCHEME.length())) {
            String rest = target.substring(DocParser.INTERNAL_SCHEME.length());
            int hash = rest.indexOf('#');
            String pageId = hash >= 0 ? rest.substring(0, hash) : rest;
            String anchor = hash >= 0 ? rest.substring(hash + 1) : "";
            if (pageId.isEmpty() && current != null) {
                pageId = current.pageId();
            }
            if (parsedDocs.containsKey(pageId)) {
                navigate(new Location(pageId, anchor, null), true);
            }
            return;
        }
        if (isExternal(target)) {
            externalLinks.open(target);
        }
    }

    private static boolean isExternal(String href) {
        String lower = href.toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("mailto:");
    }

    private void showUnavailable() {
        current = null;
        pageTitleLabel.setText("Documentation");
        sidebarCards.show(sidebarPanels, CARD_EMPTY);
        noResultsLabel.setText("No documentation pages are available.");
        updateNavigation();
        renderUnavailable();
    }

    private void renderUnavailable() {
        applyThemeColors();
        content.setText(themedHtml("<h1>Documentation unavailable</h1>"
                + "<p>No documentation pages are bundled in this build.</p>"));
        content.setCaretPosition(0);
    }

    /** The page+anchor currently displayed, formatted for {@code ui.docs.lastPage}. */
    public String currentLocation() {
        if (current == null) {
            return "";
        }
        return current.anchor().isEmpty() ? current.pageId() : current.pageId() + "#" + current.anchor();
    }

    /** Current page id, or an empty string when no page is displayed. */
    public String currentPageId() {
        return current == null ? "" : current.pageId();
    }

    /** Current heading anchor, or an empty string when the page is at the top. */
    public String currentAnchor() {
        return current == null ? "" : current.anchor();
    }

    /** Sidebar share of the split, in the range 0..1; used to persist the window layout. */
    public double dividerFraction() {
        int width = splitPane.getWidth();
        if (width <= 0) {
            return 0.27;
        }
        return Math.max(0, Math.min(1, splitPane.getDividerLocation() / (double) width));
    }

    /** Applies the stored sidebar share once the split has a size. */
    public void setDividerFraction(double fraction) {
        scheduleDividerFraction(Math.max(0.15, Math.min(0.6, fraction)));
    }

    /**
     * Schedules the sidebar to take the given share of the split width, keeping it at least
     * as wide as its current (zoom-scaled) minimum size.
     */
    private void scheduleDividerFraction(double fraction) {
        double clamped = Math.max(0, Math.min(1, fraction));
        SwingUtilities.invokeLater(() -> {
            int width = splitPane.getWidth();
            if (width <= 0) {
                return;
            }
            int minLeft = splitPane.getLeftComponent() != null
                    ? splitPane.getLeftComponent().getMinimumSize().width : 0;
            int minRight = splitPane.getRightComponent() != null
                    ? splitPane.getRightComponent().getMinimumSize().width : 0;
            int target = (int) Math.round(width * clamped);
            int max = Math.max(minLeft, width - Math.max(0, minRight));
            target = Math.max(minLeft, Math.min(target, max));
            splitPane.setDividerLocation(target);
            splitPane.validate();
        });
    }

    /** Gives keyboard focus to the search box. */
    public void focusSearch() {
        searchField.requestFocusInWindow();
        searchField.selectAll();
    }

    // ---- test accessors (package-private) ----

    JTextField searchField() {
        return searchField;
    }

    JList<DocSearch.Result> resultsList() {
        return resultsList;
    }

    JTree tocTree() {
        return tocTree;
    }

    JEditorPane editorPane() {
        return content;
    }

    JButton backButton() {
        return backButton;
    }

    JButton forwardButton() {
        return forwardButton;
    }

    JButton homeButton() {
        return homeButton;
    }

    void openResultAt(int index) {
        openResult(index);
    }

    JSplitPane splitPane() {
        return splitPane;
    }

    private static final class WrappingEditorPane extends JEditorPane {
        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }
    }

    private final class TocRenderer extends DefaultTreeCellRenderer {
        TocRenderer() {
            setLeafIcon(null);
            setClosedIcon(null);
            setOpenIcon(null);
        }

        @Override
        public Component getTreeCellRendererComponent(JTree tree, Object value, boolean selected,
                                                      boolean expanded, boolean leaf, int row, boolean hasFocus) {
            super.getTreeCellRendererComponent(tree, value, selected, expanded, leaf, row, hasFocus);
            if (value instanceof DefaultMutableTreeNode node && node.getUserObject() instanceof TocItem item) {
                setText(item.label());
                setToolTipText(item.label());
                Font base = UIManager.getFont("Tree.font");
                if (base == null) {
                    base = tree.getFont();
                }
                if (base != null) {
                    setFont(base.deriveFont(item.anchor().isEmpty() ? Font.BOLD : Font.PLAIN));
                }
            }
            return this;
        }
    }

    private final class ResultRenderer extends JLabel implements ListCellRenderer<DocSearch.Result> {
        ResultRenderer() {
            setOpaque(true);
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends DocSearch.Result> list, DocSearch.Result value,
                                                      int index, boolean isSelected, boolean cellHasFocus) {
            setBackground(isSelected ? list.getSelectionBackground() : list.getBackground());
            setForeground(isSelected ? list.getSelectionForeground() : list.getForeground());
            if (value == null) {
                setText("");
                return this;
            }
            String query = searchField.getText() == null ? "" : searchField.getText().trim();
            Color muted = UIManager.getColor("Label.disabledForeground");
            if (muted == null) {
                muted = blend(list.getForeground(), list.getBackground(), 0.45f);
            }
            StringBuilder html = new StringBuilder("<html>");
            html.append("<b>").append(DocSearch.escapeHtml(value.pageTitle())).append("</b>");
            if (value.heading() != null && !value.heading().isBlank()
                    && !value.heading().equals(value.pageTitle())) {
                html.append(" › ").append(DocSearch.escapeHtml(value.heading()));
            }
            if (value.snippet() != null && !value.snippet().isBlank()) {
                html.append("<br><font color=\"").append(hex(muted)).append("\">")
                        .append(DocSearch.highlightHtml(value.snippet(), query))
                        .append("</font>");
            }
            html.append("</html>");
            setText(html.toString());
            setBorder(UiSizing.emptyBorder(6, 8, 6, 8));
            return this;
        }
    }
}
