package net.weichware.jtable.help;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DocSearchTest {

    private static DocSearch sampleSearch() {
        Map<String, String> pages = new LinkedHashMap<>();
        pages.put("index", """
                # Documentation home

                Welcome to the guides. Read the [guide](guide.md).

                ## Getting started

                Save your project before closing.

                ## Advanced pivots

                Pivot tables aggregate values and build summaries.

                ## Importing

                Import CSV/TSV files quickly.
                """);
        pages.put("guide", """
                # Guide title

                See the [home](index.md).

                ## Pivot basics

                Pivot tables summarize data. Exporting pivots works too.

                ## Working with alpha

                A section whose heading contains the term alpha.

                ## Long section

                Intro text that fills the beginning of a paragraph so that the snippet window has to
                move around. alpha appears in the middle of this section after a fair amount of other
                prose that should be skipped when the snippet is cut. More trailing text keeps the
                paragraph long enough that an ellipsis is required at the end of the snippet as well.
                """);
        DocCatalog catalog = DocCatalog.of(pages, "index");
        DocParser parser = new DocParser();
        List<ParsedDoc> docs = new ArrayList<>();
        for (DocPage page : catalog.pages()) {
            docs.add(parser.parse(page, catalog));
        }
        return new DocSearch(docs);
    }

    @Test
    void blankQueryReturnsNoResults() {
        DocSearch search = sampleSearch();

        assertThat(search.search(null)).isEmpty();
        assertThat(search.search("")).isEmpty();
        assertThat(search.search("   ")).isEmpty();
    }

    @Test
    void searchIsCaseInsensitiveAndMatchesWordPrefixes() {
        DocSearch search = sampleSearch();

        List<DocSearch.Result> exact = search.search("PIVOT");
        List<DocSearch.Result> prefix = search.search("piv");

        assertThat(exact).isNotEmpty();
        assertThat(prefix).extracting(DocSearch.Result::pageId, DocSearch.Result::heading)
                .containsAll(exact.stream().map(r -> org.assertj.core.groups.Tuple.tuple(r.pageId(), r.heading())).toList());
        assertThat(exact).anySatisfy(result -> assertThat(result.heading()).isEqualToIgnoringCase("Pivot basics"));
    }

    @Test
    void multipleTermsMustAllMatchAndHeadingsRankAboveBodyText() {
        DocSearch search = sampleSearch();

        List<DocSearch.Result> both = search.search("pivot export");
        assertThat(both).isNotEmpty();
        assertThat(both.get(0).pageId()).isEqualTo("guide");
        assertThat(both.get(0).heading()).isEqualTo("Pivot basics");
        assertThat(both.get(0).anchor()).isEqualTo("pivot-basics");

        assertThat(search.search("pivot nonexistent")).isEmpty();

        List<DocSearch.Result> alpha = search.search("alpha");
        assertThat(alpha).extracting(DocSearch.Result::heading)
                .containsExactly("Working with alpha", "Long section");
    }

    @Test
    void punctuationTermsMatchAsSubstrings() {
        DocSearch search = sampleSearch();

        List<DocSearch.Result> results = search.search("csv/tsv");

        assertThat(results).hasSize(1);
        assertThat(results.get(0).heading()).isEqualTo("Importing");
    }

    @Test
    void resultSnippetContainsTheMatchAndIsTrimmedWithEllipses() {
        DocSearch search = sampleSearch();

        DocSearch.Result longResult = search.search("alpha").stream()
                .filter(result -> "Long section".equals(result.heading()))
                .findFirst().orElseThrow();

        assertThat(longResult.snippet()).contains("alpha").startsWith("…").endsWith("…");
        assertThat(longResult.snippet().length()).isLessThanOrEqualTo(165);
    }

    @Test
    void pageTitleAndSectionHeadingFormTheDisplayedHeading() {
        DocSearch search = sampleSearch();

        DocSearch.Result result = search.search("summarize").get(0);

        assertThat(result.pageId()).isEqualTo("guide");
        assertThat(result.pageTitle()).isEqualTo("Guide title");
        assertThat(result.heading()).isEqualTo("Pivot basics");
        assertThat(result.snippet()).contains("summarize");
    }

    @Test
    void matchRangesAndHighlightingAreCaseInsensitiveAndEscapeHtml() {
        List<int[]> ranges = DocSearch.matchRanges("Pivot tables and PIVOTS", "pivot table");

        assertThat(ranges).hasSize(3);
        assertThat(ranges.get(0)[0]).isEqualTo(0);
        assertThat(ranges.get(0)[1]).isEqualTo(5);

        String highlighted = DocSearch.highlightHtml("Pivot <tables> & more", "pivot table");
        assertThat(highlighted).isEqualTo("<b>Pivot</b> &lt;<b>tables</b>&gt; &amp; more");
        assertThat(DocSearch.highlightHtml("a < b", "")).isEqualTo("a &lt; b");
        assertThat(DocSearch.matchRanges("abc", "")).isEmpty();
    }
}
