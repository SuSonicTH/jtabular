package net.weichware.jtable.help;

import org.junit.jupiter.api.Test;

import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class DocCatalogTest {

    private static final Pattern INTERNAL_LINK = Pattern.compile("href=\"doc:([^\"#]*)(?:#([^\"]*))?\"");

    @Test
    void bundledCatalogContainsIndexAndAllFeatureGuides() {
        DocCatalog catalog = DocCatalog.load();

        assertThat(catalog.isEmpty()).isFalse();
        assertThat(catalog.index()).isNotNull();
        assertThat(catalog.pages().get(0).id()).isEqualTo(DocCatalog.INDEX_ID);
        assertThat(catalog.pages()).extracting(DocPage::id).containsExactly(
                "index",
                "projects-and-grid",
                "import-and-export",
                "views-and-styles",
                "pivot-tables",
                "sql-console",
                "table-management",
                "foreign-databases",
                "table-diff");
        assertThat(catalog.pages()).allSatisfy(page -> assertThat(page.markdown()).isNotBlank());
    }

    @Test
    void everyBundledMarkdownFileIsLinkedFromTheIndex() throws Exception {
        URL indexUrl = DocCatalog.class.getResource("/net/weichware/jtable/docs/index.md");
        assertThat(indexUrl).isNotNull();
        if (!"file".equals(indexUrl.getProtocol())) {
            return;
        }
        Path directory = Path.of(indexUrl.toURI()).getParent();
        Set<String> files = new LinkedHashSet<>();
        try (Stream<Path> stream = Files.list(directory)) {
            stream.filter(path -> path.getFileName().toString().endsWith(".md"))
                    .forEach(path -> files.add(stripExtension(path.getFileName().toString())));
        }
        DocCatalog catalog = DocCatalog.load();
        Set<String> catalogIds = new LinkedHashSet<>();
        for (DocPage page : catalog.pages()) {
            catalogIds.add(page.id());
        }
        assertThat(catalogIds).containsExactlyInAnyOrderElementsOf(files);
    }

    @Test
    void everyInternalLinkResolvesToABundledPageAndExistingAnchor() {
        DocCatalog catalog = DocCatalog.load();
        DocParser parser = new DocParser();
        List<ParsedDoc> parsed = new ArrayList<>();
        for (DocPage page : catalog.pages()) {
            parsed.add(parser.parse(page, catalog));
        }
        for (ParsedDoc doc : parsed) {
            Matcher matcher = INTERNAL_LINK.matcher(doc.html());
            while (matcher.find()) {
                String pageId = matcher.group(1);
                String anchor = matcher.group(2);
                ParsedDoc target = parsed.stream().filter(candidate -> candidate.id().equals(pageId))
                        .findFirst().orElse(null);
                assertThat(target).as("link target page '%s' in '%s'", pageId, doc.id()).isNotNull();
                if (anchor != null && !anchor.isEmpty()) {
                    assertThat(target.headings()).as("anchor '#%s' in '%s' (linked from '%s')",
                                    anchor, pageId, doc.id())
                            .extracting(ParsedDoc.Heading::anchor)
                            .contains(anchor);
                }
            }
        }
    }

    @Test
    void missingIndexProducesEmptyCatalog() {
        DocCatalog catalog = DocCatalog.of(java.util.Map.of("guide", "# Guide"), "index");

        assertThat(catalog.isEmpty()).isTrue();
        assertThat(catalog.index()).isNull();
        assertThat(catalog.page("guide")).isNull();
    }

    @Test
    void inMemoryCatalogFollowsIndexLinkOrderAndSkipsUnlinkedOrMissingPages() {
        String index = """
                # Home

                [Second](second.md)
                [Missing](missing.md)
                [First](first.md)
                [Again](second.md#part)
                [Outside](../README.md)
                """;
        DocCatalog catalog = DocCatalog.of(java.util.Map.of(
                "index", index,
                "first", "# First",
                "second", "# Second",
                "unlinked", "# Unlinked"), "index");

        assertThat(catalog.pages()).extracting(DocPage::id).containsExactly("index", "second", "first");
    }

    private static String stripExtension(String name) {
        return name.substring(0, name.length() - 3);
    }
}
