package net.weichware.jtable.ui;

import net.weichware.jtable.help.DocCatalog;
import net.weichware.jtable.help.DocSearch;
import org.junit.jupiter.api.Test;

import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.text.html.HTMLDocument;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import java.awt.Color;
import java.awt.Dimension;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DocumentationPanelTest {

    private static final String INDEX = """
            # Home

            Welcome to the [guide](guide.md).

            ## Home section

            Home body text.
            """;

    private static final String GUIDE = """
            # Guide

            Intro [Home](index.md) [Details](#details) [Web](https://example.com/page)
            [Mail](mailto:help@example.com) [Missing](missing.md).

            ## Details

            Details body about pivot tables and exporting pivot data.

            ## Other

            Other body text.
            """;

    @Test
    void startsOnHomeAndNavigatesLinksWithHistoryAndTocSelection() {
        edt(() -> {
            DocumentationPanel panel = panel(new ArrayList<>());

            assertThat(panel.currentPageId()).isEqualTo("index");
            assertThat(plainText(panel)).contains("Welcome to the guide");
            assertThat(panel.backButton().isEnabled()).isFalse();
            assertThat(panel.forwardButton().isEnabled()).isFalse();
            assertThat(panel.homeButton().isEnabled()).isTrue();
            assertThat(rootLabels(panel)).containsExactly("Home", "Guide");

            panel.followLink("doc:guide");
            assertThat(panel.currentPageId()).isEqualTo("guide");
            assertThat(panel.backButton().isEnabled()).isTrue();
            assertThat(panel.forwardButton().isEnabled()).isFalse();
            assertThat(selectedTocLabel(panel)).isEqualTo("Guide");

            panel.followLink("doc:guide#details");
            assertThat(panel.currentPageId()).isEqualTo("guide");
            assertThat(panel.currentAnchor()).isEqualTo("details");
            assertThat(selectedTocLabel(panel)).isEqualTo("Details");
            assertThat(panel.editorPane().getDocument()).isInstanceOf(HTMLDocument.class);
            assertThat(((HTMLDocument) panel.editorPane().getDocument()).getElement("details")).isNotNull();

            panel.backButton().doClick();
            assertThat(panel.currentPageId()).isEqualTo("guide");
            assertThat(panel.currentAnchor()).isEmpty();

            panel.backButton().doClick();
            assertThat(panel.currentPageId()).isEqualTo("index");
            assertThat(panel.forwardButton().isEnabled()).isTrue();

            panel.forwardButton().doClick();
            assertThat(panel.currentPageId()).isEqualTo("guide");

            panel.homeButton().doClick();
            assertThat(panel.currentPageId()).isEqualTo("index");
            assertThat(panel.currentAnchor()).isEmpty();
        });
    }

    @Test
    void selectingTocHeadingNavigatesToItsAnchor() {
        edt(() -> {
            DocumentationPanel panel = panel(new ArrayList<>());

            DefaultMutableTreeNode root = (DefaultMutableTreeNode) panel.tocTree().getModel().getRoot();
            DefaultMutableTreeNode guidePage = (DefaultMutableTreeNode) root.getChildAt(1);
            DefaultMutableTreeNode other = null;
            for (int i = 0; i < guidePage.getChildCount(); i++) {
                DefaultMutableTreeNode child = (DefaultMutableTreeNode) guidePage.getChildAt(i);
                if ("Other".equals(child.toString())) {
                    other = child;
                }
            }
            assertThat(other).isNotNull();

            panel.tocTree().setSelectionPath(new TreePath(other.getPath()));

            assertThat(panel.currentPageId()).isEqualTo("guide");
            assertThat(panel.currentAnchor()).isEqualTo("other");
            assertThat(plainText(panel)).contains("Other body text");
        });
    }

    @Test
    void externalLinksAreForwardedAndInertLinksDoNothing() {
        edt(() -> {
            List<String> opened = new ArrayList<>();
            DocumentationPanel panel = panel(opened);

            panel.followLink("https://example.com/page");
            panel.followLink("mailto:help@example.com");
            panel.followLink("doc:does-not-exist");
            panel.followLink("missing.md");
            panel.followLink("");

            assertThat(opened).containsExactly("https://example.com/page", "mailto:help@example.com");
            assertThat(panel.currentPageId()).isEqualTo("index");
        });
    }

    @Test
    void searchResultsOpenAtSectionHighlightMatchesAndClearWithTheQuery() throws Exception {
        java.util.concurrent.atomic.AtomicReference<DocumentationPanel> ref = new java.util.concurrent.atomic.AtomicReference<>();
        edt(() -> ref.set(panel(new ArrayList<>())));
        DocumentationPanel panel = ref.get();

        edt(() -> panel.searchField().setText("pivot"));
        flushEdt();
        edt(() -> {
            assertThat(panel.resultsList().getModel().getSize()).isGreaterThan(0);
            int index = -1;
            for (int i = 0; i < panel.resultsList().getModel().getSize(); i++) {
                DocSearch.Result result = panel.resultsList().getModel().getElementAt(i);
                if ("guide".equals(result.pageId()) && "details".equals(result.anchor())) {
                    index = i;
                }
            }
            assertThat(index).isGreaterThanOrEqualTo(0);
            panel.openResultAt(index);
            assertThat(panel.currentPageId()).isEqualTo("guide");
            assertThat(panel.currentAnchor()).isEqualTo("details");
            assertThat(plainText(panel)).contains("Details body");
            assertThat(panel.editorPane().getHighlighter().getHighlights()).isNotEmpty();
        });

        edt(() -> panel.searchField().setText("export"));
        flushEdt();
        edt(() -> assertThat(panel.editorPane().getHighlighter().getHighlights()).isNotEmpty());

        edt(() -> panel.searchField().setText(""));
        flushEdt();
        edt(() -> {
            assertThat(panel.resultsList().getModel().getSize()).isZero();
            assertThat(panel.editorPane().getHighlighter().getHighlights()).isEmpty();
            assertThat(panel.currentPageId()).isEqualTo("guide");
            assertThat(panel.currentAnchor()).isEqualTo("details");
        });
    }

    @Test
    void searchWithoutMatchesShowsEmptyResults() throws Exception {
        java.util.concurrent.atomic.AtomicReference<DocumentationPanel> ref = new java.util.concurrent.atomic.AtomicReference<>();
        edt(() -> ref.set(panel(new ArrayList<>())));
        DocumentationPanel panel = ref.get();

        edt(() -> panel.searchField().setText("zzzznothingmatches"));
        flushEdt();
        edt(() -> {
            assertThat(panel.resultsList().getModel().getSize()).isZero();
            assertThat(panel.searchField().isEnabled()).isTrue();
        });
    }

    @Test
    void emptyCatalogShowsUnavailableMessageAndDisablesNavigation() {
        edt(() -> {
            DocumentationPanel panel = new DocumentationPanel(DocCatalog.of(Map.of(), "index"), url -> {
            });

            assertThat(panel.currentPageId()).isEmpty();
            assertThat(plainText(panel)).contains("Documentation unavailable");
            assertThat(panel.searchField().isEnabled()).isFalse();
            assertThat(panel.backButton().isEnabled()).isFalse();
            assertThat(panel.forwardButton().isEnabled()).isFalse();
            assertThat(panel.homeButton().isEnabled()).isFalse();
        });
    }

    @Test
    void unavailableMessageUsesThemeColorsAndUpdatesWhenAppearanceChanges() {
        edt(() -> {
            Object oldBackground = UIManager.get("TextPane.background");
            Object oldForeground = UIManager.get("TextPane.foreground");
            try {
                UIManager.put("TextPane.background", new Color(0x20, 0x20, 0x20));
                UIManager.put("TextPane.foreground", new Color(0xE0, 0xE0, 0xE0));
                DocumentationPanel panel = new DocumentationPanel(DocCatalog.of(Map.of(), "index"), url -> {
                });

                assertThat(panel.editorPane().getBackground()).isEqualTo(new Color(0x20, 0x20, 0x20));
                assertThat(panel.editorPane().getForeground()).isEqualTo(new Color(0xE0, 0xE0, 0xE0));
                assertThat(plainText(panel)).contains("Documentation unavailable");
                assertThat(panel.editorPane().getText()).contains("#202020", "#e0e0e0");

                UIManager.put("TextPane.background", new Color(0xF0, 0xF0, 0xF0));
                UIManager.put("TextPane.foreground", new Color(0x10, 0x10, 0x10));
                panel.refreshAppearance();

                assertThat(panel.editorPane().getBackground()).isEqualTo(new Color(0xF0, 0xF0, 0xF0));
                assertThat(panel.editorPane().getForeground()).isEqualTo(new Color(0x10, 0x10, 0x10));
                assertThat(panel.editorPane().getText()).contains("#f0f0f0", "#101010");
            } finally {
                restoreUiDefault("TextPane.background", oldBackground);
                restoreUiDefault("TextPane.foreground", oldForeground);
            }
        });
    }

    @Test
    void ordinaryWindowResizeGrowsTheReadingPaneAndKeepsTheSidebarWidth() throws Exception {
        java.util.concurrent.atomic.AtomicReference<DocumentationPanel> ref = new java.util.concurrent.atomic.AtomicReference<>();
        edt(() -> {
            DocumentationPanel panel = panel(new ArrayList<>());
            panel.setSize(1000, 700);
            panel.doLayout();
            panel.splitPane().doLayout();
            ref.set(panel);
        });
        DocumentationPanel panel = ref.get();
        edt(() -> panel.setDividerFraction(0.3));
        flushEdt();
        edt(() -> {
            int sidebarWidth = panel.splitPane().getDividerLocation();
            int contentWidth = panel.splitPane().getRightComponent().getWidth();

            panel.setSize(1200, 700);
            panel.doLayout();
            panel.splitPane().doLayout();

            assertThat(panel.splitPane().getDividerLocation()).isEqualTo(sidebarWidth);
            assertThat(panel.splitPane().getRightComponent().getWidth()).isGreaterThan(contentWidth);
            assertThat(panel.currentPageId()).isEqualTo("index");
        });
    }

    @Test
    void refreshAppearanceKeepsSidebarAtItsScaledMinimumWidth() throws Exception {
        java.util.concurrent.atomic.AtomicReference<DocumentationPanel> ref = new java.util.concurrent.atomic.AtomicReference<>();
        edt(() -> {
            DocumentationPanel panel = panel(new ArrayList<>());
            panel.setSize(1000, 700);
            panel.doLayout();
            panel.splitPane().doLayout();
            ref.set(panel);
        });
        DocumentationPanel panel = ref.get();
        edt(() -> panel.setDividerFraction(0.3));
        flushEdt();
        edt(() -> {
            assertThat(panel.splitPane().getWidth()).isPositive();
            assertThat(panel.splitPane().getDividerLocation()).isBetween(290, 310);
            // Simulate the larger sidebar minimum the UI registry applies when zooming in.
            panel.splitPane().getLeftComponent().setMinimumSize(new Dimension(350, 0));
            panel.refreshAppearance();
        });
        flushEdt();
        edt(() -> {
            assertThat(panel.splitPane().getDividerLocation()).isGreaterThanOrEqualTo(350);
            assertThat(panel.currentPageId()).isEqualTo("index");
        });
    }

    @Test
    void refreshAppearanceKeepsPageAndNavigationState() {
        edt(() -> {
            DocumentationPanel panel = panel(new ArrayList<>());
            panel.followLink("doc:guide#details");

            panel.refreshAppearance();

            assertThat(panel.currentPageId()).isEqualTo("guide");
            assertThat(panel.currentAnchor()).isEqualTo("details");
            assertThat(plainText(panel)).contains("Details body");
            assertThat(panel.backButton().isEnabled()).isTrue();
        });
    }

    private static DocumentationPanel panel(List<String> opened) {
        Map<String, String> pages = new LinkedHashMap<>();
        pages.put("index", INDEX);
        pages.put("guide", GUIDE);
        return new DocumentationPanel(DocCatalog.of(pages, "index"), opened::add);
    }

    private static String plainText(DocumentationPanel panel) {
        try {
            return panel.editorPane().getDocument().getText(0, panel.editorPane().getDocument().getLength());
        } catch (javax.swing.text.BadLocationException e) {
            throw new RuntimeException(e);
        }
    }

    private static void restoreUiDefault(String key, Object previous) {
        if (previous == null) {
            UIManager.getDefaults().remove(key);
        } else {
            UIManager.put(key, previous);
        }
    }

    private static void flushEdt() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
        });
    }

    private static List<String> rootLabels(DocumentationPanel panel) {
        DefaultMutableTreeNode root = (DefaultMutableTreeNode) panel.tocTree().getModel().getRoot();
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < root.getChildCount(); i++) {
            labels.add(root.getChildAt(i).toString());
        }
        return labels;
    }

    private static String selectedTocLabel(DocumentationPanel panel) {
        JTree tree = panel.tocTree();
        TreePath path = tree.getSelectionPath();
        return path == null ? null : path.getLastPathComponent().toString();
    }

    private static void edt(ThrowingRunnable action) {
        try {
            SwingUtilities.invokeAndWait(() -> {
                try {
                    action.run();
                } catch (RuntimeException | Error e) {
                    throw e;
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Error error) {
                throw error;
            }
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new RuntimeException(cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
