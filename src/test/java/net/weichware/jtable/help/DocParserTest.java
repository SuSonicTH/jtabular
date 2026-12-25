package net.weichware.jtable.help;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DocParserTest {

    @Test
    void assignsUniqueHeadingAnchorsAndExtractsOutline() {
        String markdown = """
                # Title

                Intro paragraph.

                ## First section

                Body one.

                ### Child

                Body child.

                ## First section

                Body two.
                """;
        ParsedDoc doc = parse(indexWith(markdown));

        assertThat(doc.title()).isEqualTo("Title");
        assertThat(doc.headings()).extracting(ParsedDoc.Heading::level, ParsedDoc.Heading::text,
                        ParsedDoc.Heading::anchor)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(1, "Title", "title"),
                        org.assertj.core.groups.Tuple.tuple(2, "First section", "first-section"),
                        org.assertj.core.groups.Tuple.tuple(3, "Child", "child"),
                        org.assertj.core.groups.Tuple.tuple(2, "First section", "first-section-2"));
        assertThat(doc.html()).contains("id=\"title\"", "id=\"first-section\"", "id=\"child\"",
                "id=\"first-section-2\"");
        assertThat(doc.sections()).extracting(ParsedDoc.Section::heading, ParsedDoc.Section::anchor,
                        ParsedDoc.Section::text)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("Title", "title", "Intro paragraph."),
                        org.assertj.core.groups.Tuple.tuple("First section", "first-section", "Body one."),
                        org.assertj.core.groups.Tuple.tuple("Child", "child", "Body child."),
                        org.assertj.core.groups.Tuple.tuple("First section", "first-section-2", "Body two."));
    }

    @Test
    void rewritesInternalLinksAndLeavesUnsupportedLocalLinksInert() {
        String markdown = """
                # Links

                [index](index.md)
                [guide](guide.md)
                [anchor](guide.md#some-section)
                [local](#sub-head)
                [web](https://example.com/a?x=1#frag)
                [mail](mailto:someone@example.com)
                [missing](missing.md)
                [styles](assets/styles.css)
                [ftp](ftp://example.com/file)
                [readme](../README.md)
                ![logo](logo.png)
                """;
        String guide = """
                # Guide

                ## Some section

                text
                """;
        Map<String, String> pages = new LinkedHashMap<>();
        pages.put("index", markdown + "\n## Sub head\n");
        pages.put("guide", guide);
        DocCatalog catalog = DocCatalog.of(pages, "index");
        ParsedDoc doc = new DocParser().parse(catalog.page("index"), catalog);

        assertThat(doc.html())
                .contains("href=\"doc:index\"")
                .contains("href=\"doc:guide\"")
                .contains("href=\"doc:guide#some-section\"")
                .contains("href=\"doc:index#sub-head\"")
                .contains("href=\"https://example.com/a?x=1#frag\"")
                .contains("href=\"mailto:someone@example.com\"")
                .doesNotContain("missing.md")
                .doesNotContain("styles.css")
                .doesNotContain("ftp://")
                .doesNotContain("README.md")
                .doesNotContain("<img")
                .doesNotContain("logo.png");
        assertThat(doc.html()).contains("missing").contains("logo");
    }

    @Test
    void escapesRawHtmlAndSupportsGfmTablesAndAutolinks() {
        String markdown = """
                # Rich

                <script>alert("x")</script>

                | Name | Value |
                | --- | --- |
                | one | 1 |

                Visit https://example.com/docs for more.
                """;
        ParsedDoc doc = parse(indexWith(markdown));

        assertThat(doc.html())
                .doesNotContain("<script>")
                .contains("&lt;script&gt;")
                .contains("<table>")
                .contains("<th>Name</th>")
                .contains("href=\"https://example.com/docs\"");
    }

    @Test
    void slugifyKeepsLettersAndDigitsAndCollapsesOtherCharacters() {
        assertThat(DocParser.slugify("Hello, World!")).isEqualTo("hello-world");
        assertThat(DocParser.slugify("  C++ & Java  ")).isEqualTo("c-java");
        assertThat(DocParser.slugify("Step 2: Configure")).isEqualTo("step-2-configure");
        assertThat(DocParser.slugify("!!!")).isEmpty();
        assertThat(DocParser.slugify(null)).isEmpty();
    }

    @Test
    void duplicateHeadingAnchorsDoNotCollideWithExistingSuffixedHeadings() {
        String markdown = """
                # Title

                ## Foo

                one

                ## Foo

                two

                ## Foo 2

                three
                """;
        ParsedDoc doc = parse(indexWith(markdown));

        List<String> anchors = doc.headings().stream().map(ParsedDoc.Heading::anchor).toList();
        assertThat(anchors).doesNotHaveDuplicates();
        assertThat(anchors).containsExactly("title", "foo", "foo-2", "foo-2-2");
    }

    @Test
    void sectionTextIncludesListAndCodeBlockContent() {
        String markdown = """
                # Title

                ## Commands

                - first item
                - second item

                ```
                SELECT 1
                ```
                """;
        ParsedDoc doc = parse(indexWith(markdown));
        ParsedDoc.Section commands = doc.sections().stream()
                .filter(section -> "Commands".equals(section.heading()))
                .findFirst().orElseThrow();
        assertThat(commands.text()).contains("first item", "second item", "SELECT 1");
    }

    private static String indexWith(String body) {
        return body;
    }

    private static ParsedDoc parse(String markdown) {
        Map<String, String> pages = Map.of("index", markdown);
        DocCatalog catalog = DocCatalog.of(pages, "index");
        return new DocParser().parse(catalog.page("index"), catalog);
    }
}
