package net.weichware.jtable.help;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Loads the documentation bundled in the application jar. The curated {@code index.md}
 * page defines the home page and the display order: every guide linked from it is loaded
 * from the same classpath directory.
 */
public final class DocCatalog {

    private static final Logger LOG = LoggerFactory.getLogger(DocCatalog.class);

    public static final String INDEX_ID = "index";
    private static final String RESOURCE_DIR = "/net/weichware/jtable/docs/";
    private static final Pattern LINK = Pattern.compile("\\[[^\\]]*]\\(\\s*<?([^)>\\s]+)>?(?:\\s+\"[^\"]*\")?\\s*\\)");

    private final List<DocPage> pages;
    private final Map<String, DocPage> byId;

    private DocCatalog(List<DocPage> pages, Map<String, DocPage> byId) {
        this.pages = List.copyOf(pages);
        this.byId = Map.copyOf(byId);
    }

    /** Loads the bundled catalogue, returning an empty catalogue when no docs were packaged. */
    public static DocCatalog load() {
        String index = read(INDEX_ID);
        if (index == null) {
            LOG.warn("Bundled documentation index is missing");
            return new DocCatalog(List.of(), Map.of());
        }
        Map<String, DocPage> pages = new LinkedHashMap<>();
        DocPage indexPage = new DocPage(INDEX_ID, index);
        pages.put(INDEX_ID, indexPage);
        Set<String> linked = linkedPageIds(index);
        for (String id : linked) {
            if (pages.containsKey(id)) {
                continue;
            }
            String markdown = read(id);
            if (markdown == null) {
                LOG.warn("Documentation page '{}' is linked from the index but was not found", id);
                continue;
            }
            pages.put(id, new DocPage(id, markdown));
        }
        return new DocCatalog(new ArrayList<>(pages.values()), pages);
    }

    /**
     * Builds a catalogue from an id-to-Markdown map. The index page is taken from
     * {@code indexId} and every page it links to is included in link order; unlinked pages
     * are ignored. Intended for tests and other in-memory use.
     */
    public static DocCatalog of(Map<String, String> markdownById, String indexId) {
        String index = markdownById.get(indexId);
        if (index == null) {
            return new DocCatalog(List.of(), Map.of());
        }
        Map<String, DocPage> pages = new LinkedHashMap<>();
        pages.put(indexId, new DocPage(indexId, index));
        for (String id : linkedPageIds(index)) {
            String markdown = markdownById.get(id);
            if (markdown != null && !pages.containsKey(id)) {
                pages.put(id, new DocPage(id, markdown));
            }
        }
        return new DocCatalog(new ArrayList<>(pages.values()), pages);
    }

    /** All bundled pages in display order; the index page is first. */
    public List<DocPage> pages() {
        return pages;
    }

    public boolean isEmpty() {
        return pages.isEmpty();
    }

    /** Returns the page with the given id, or {@code null} when it is not bundled. */
    public DocPage page(String id) {
        return id == null ? null : byId.get(id);
    }

    /** Returns the curated home page, or {@code null} when no docs are available. */
    public DocPage index() {
        return byId.get(INDEX_ID);
    }

    static String normalizePageId(String path) {
        if (path == null) {
            return null;
        }
        String clean = path.trim();
        int hash = clean.indexOf('#');
        if (hash >= 0) {
            clean = clean.substring(0, hash);
        }
        int query = clean.indexOf('?');
        if (query >= 0) {
            clean = clean.substring(0, query);
        }
        int slash = clean.lastIndexOf('/');
        if (slash >= 0) {
            clean = clean.substring(slash + 1);
        }
        if (clean.length() > 3 && clean.regionMatches(true, clean.length() - 3, ".md", 0, 3)) {
            clean = clean.substring(0, clean.length() - 3);
        } else {
            return null;
        }
        return clean.toLowerCase(java.util.Locale.ROOT);
    }

    private static Set<String> linkedPageIds(String indexMarkdown) {
        Set<String> ids = new LinkedHashSet<>();
        Matcher matcher = LINK.matcher(indexMarkdown);
        while (matcher.find()) {
            String id = normalizePageId(matcher.group(1));
            if (id != null && !id.isEmpty() && !INDEX_ID.equals(id)) {
                ids.add(id);
            }
        }
        return ids;
    }

    private static String read(String id) {
        String resource = RESOURCE_DIR + id + ".md";
        try (InputStream in = DocCatalog.class.getResourceAsStream(resource)) {
            if (in == null) {
                return null;
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOG.warn("Could not read bundled documentation resource {}", resource, e);
            return null;
        }
    }
}
