package net.weichware.jtable.help;

import org.commonmark.Extension;
import org.commonmark.ext.autolink.AutolinkExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.Heading;
import org.commonmark.node.Image;
import org.commonmark.node.Link;
import org.commonmark.node.Node;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.commonmark.renderer.text.TextContentRenderer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Parses bundled Markdown into a {@link ParsedDoc}. One pass assigns stable heading ids,
 * rewrites document links to in-app targets, neutralises unsupported links, and extracts
 * the outline and section text used by navigation and search.
 */
public final class DocParser {

    /** Scheme used for links that navigate inside the documentation browser. */
    public static final String INTERNAL_SCHEME = "doc:";

    private static final Pattern SCHEME = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]*:");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private final Parser parser;
    private final TextContentRenderer textRenderer;

    public DocParser() {
        List<Extension> parserExtensions = List.of(TablesExtension.create(), AutolinkExtension.create());
        this.parser = Parser.builder().extensions(parserExtensions).build();
        this.textRenderer = TextContentRenderer.builder().build();
    }

    /** Parses {@code page}; links to pages are validated against {@code catalog}. */
    public ParsedDoc parse(DocPage page, DocCatalog catalog) {
        Node document = parser.parse(page.markdown());

        List<ParsedDoc.Heading> headings = new ArrayList<>();
        Map<Heading, String> headingTexts = new HashMap<>();
        Map<Heading, String> headingAnchors = new HashMap<>();
        collectHeadings(document, headings, headingTexts, headingAnchors, new HashSet<>());

        rewriteLinks(document, page.id(), catalog);

        List<ParsedDoc.Section> sections = sections(document, headingTexts, headingAnchors);

        String title = null;
        for (ParsedDoc.Heading heading : headings) {
            if (heading.level() == 1) {
                title = heading.text();
                break;
            }
        }
        if (title == null && !headings.isEmpty()) {
            title = headings.get(0).text();
        }
        if (title == null || title.isBlank()) {
            title = page.id();
        }

        HtmlRenderer renderer = HtmlRenderer.builder()
                .extensions(List.of(TablesExtension.create()))
                .escapeHtml(true)
                .attributeProviderFactory(context -> (node, tagName, attributes) -> {
                    if (node instanceof Heading heading) {
                        String anchor = headingAnchors.get(heading);
                        if (anchor != null) {
                            attributes.put("id", anchor);
                        }
                    }
                })
                .build();
        String html = renderer.render(document);
        return new ParsedDoc(page.id(), title, html, headings, sections);
    }

    private void collectHeadings(Node parent, List<ParsedDoc.Heading> headings,
                                 Map<Heading, String> texts, Map<Heading, String> anchors,
                                 Set<String> usedAnchors) {
        for (Node child = parent.getFirstChild(); child != null; child = child.getNext()) {
            if (child instanceof Heading heading) {
                String text = inlineText(heading);
                String anchor = uniqueAnchor(slugify(text), usedAnchors);
                headings.add(new ParsedDoc.Heading(heading.getLevel(), text, anchor));
                texts.put(heading, text);
                anchors.put(heading, anchor);
            }
            collectHeadings(child, headings, texts, anchors, usedAnchors);
        }
    }

    private void rewriteLinks(Node parent, String currentPageId, DocCatalog catalog) {
        Node child = parent.getFirstChild();
        while (child != null) {
            Node next = child.getNext();
            if (child instanceof Link link) {
                rewriteLinks(link, currentPageId, catalog);
                LinkTarget target = resolve(link.getDestination(), currentPageId, catalog);
                switch (target.kind()) {
                    case INTERNAL -> link.setDestination(INTERNAL_SCHEME + target.pageId()
                            + (target.anchor().isEmpty() ? "" : "#" + target.anchor()));
                    case EXTERNAL -> {
                        // Keep the original https/http/mailto destination.
                    }
                    case INERT -> unwrap(link);
                }
            } else if (child instanceof Image image) {
                // Bundled docs are self-contained; show an image's alt text rather than
                // letting the editor try to load a resource that is not in the jar.
                rewriteLinks(image, currentPageId, catalog);
                unwrap(image);
            } else {
                rewriteLinks(child, currentPageId, catalog);
            }
            child = next;
        }
    }

    private static void unwrap(Node node) {
        Node child;
        while ((child = node.getFirstChild()) != null) {
            node.insertBefore(child);
        }
        node.unlink();
    }

    private LinkTarget resolve(String destination, String currentPageId, DocCatalog catalog) {
        if (destination == null) {
            return LinkTarget.inert();
        }
        String dest = destination.trim();
        if (dest.isEmpty()) {
            return LinkTarget.inert();
        }
        if (dest.startsWith("#")) {
            String anchor = slugify(dest.substring(1));
            return LinkTarget.internal(currentPageId, anchor);
        }
        String lower = dest.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("mailto:")) {
            return LinkTarget.external();
        }
        if (SCHEME.matcher(dest).find()) {
            return LinkTarget.inert();
        }
        int hash = dest.indexOf('#');
        String path = hash >= 0 ? dest.substring(0, hash) : dest;
        String rawFragment = hash >= 0 ? dest.substring(hash + 1) : "";
        if (path.isEmpty()) {
            return LinkTarget.internal(currentPageId, slugify(rawFragment));
        }
        String pageId = DocCatalog.normalizePageId(path);
        if (pageId == null || catalog.page(pageId) == null) {
            return LinkTarget.inert();
        }
        return LinkTarget.internal(pageId, slugify(rawFragment));
    }

    private List<ParsedDoc.Section> sections(Node document, Map<Heading, String> headingTexts,
                                             Map<Heading, String> headingAnchors) {
        List<ParsedDoc.Section> sections = new ArrayList<>();
        String heading = "";
        String anchor = "";
        int level = 0;
        StringBuilder body = new StringBuilder();
        for (Node child = document.getFirstChild(); child != null; child = child.getNext()) {
            if (child instanceof Heading nextHeading) {
                if (level != 0 || body.length() > 0) {
                    addSection(sections, level, heading, anchor, body);
                }
                heading = headingTexts.getOrDefault(nextHeading, "");
                anchor = headingAnchors.getOrDefault(nextHeading, "");
                level = nextHeading.getLevel();
                body.setLength(0);
            } else {
                String text = normalize(textRenderer.render(child));
                if (!text.isEmpty()) {
                    if (body.length() > 0) {
                        body.append(' ');
                    }
                    body.append(text);
                }
            }
        }
        if (level != 0 || body.length() > 0) {
            addSection(sections, level, heading, anchor, body);
        }
        return sections;
    }

    private static void addSection(List<ParsedDoc.Section> sections, int level, String heading,
                                   String anchor, StringBuilder body) {
        String text = normalize(body.toString());
        if (heading.isBlank() && text.isEmpty()) {
            return;
        }
        sections.add(new ParsedDoc.Section(level, heading, anchor, text));
    }

    private String inlineText(Node node) {
        return normalize(textRenderer.render(node));
    }

    private static String normalize(String text) {
        return text == null ? "" : WHITESPACE.matcher(text).replaceAll(" ").trim();
    }

    /**
     * Converts heading text to a lower-case ASCII-style anchor: letters and digits are kept,
     * runs of other characters become single dashes. Returns an empty string when the text
     * has no letters or digits.
     */
    public static String slugify(String text) {
        if (text == null) {
            return "";
        }
        String lower = text.trim().toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder();
        boolean pendingDash = false;
        for (int i = 0; i < lower.length(); ) {
            int cp = lower.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isLetterOrDigit(cp)) {
                if (pendingDash && out.length() > 0) {
                    out.append('-');
                }
                pendingDash = false;
                out.appendCodePoint(cp);
            } else {
                pendingDash = true;
            }
        }
        return out.toString();
    }

    private static String uniqueAnchor(String base, Set<String> used) {
        String slug = base.isEmpty() ? "section" : base;
        String candidate = slug;
        int suffix = 2;
        while (!used.add(candidate)) {
            candidate = slug + "-" + suffix++;
        }
        return candidate;
    }

    private enum TargetKind {
        INTERNAL, EXTERNAL, INERT
    }

    private record LinkTarget(TargetKind kind, String pageId, String anchor) {
        static LinkTarget internal(String pageId, String anchor) {
            return new LinkTarget(TargetKind.INTERNAL, pageId, anchor == null ? "" : anchor);
        }

        static LinkTarget external() {
            return new LinkTarget(TargetKind.EXTERNAL, "", "");
        }

        static LinkTarget inert() {
            return new LinkTarget(TargetKind.INERT, "", "");
        }
    }
}
