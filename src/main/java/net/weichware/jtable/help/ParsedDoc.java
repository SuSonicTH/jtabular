package net.weichware.jtable.help;

import java.util.List;

/**
 * A parsed documentation page: the HTML fragment for display, the heading outline used by
 * the table of contents and section text used by search.
 */
public record ParsedDoc(String id, String title, String html, List<Heading> headings, List<Section> sections) {

    public ParsedDoc {
        headings = List.copyOf(headings);
        sections = List.copyOf(sections);
    }

    /** A heading in document order. {@code anchor} is the slug used as its HTML id. */
    public record Heading(int level, String text, String anchor) {
    }

    /**
     * Searchable prose belonging to one heading. {@code heading} and {@code anchor} are
     * empty for content that precedes the first heading; {@code level} is then {@code 0}.
     */
    public record Section(int level, String heading, String anchor, String text) {
    }
}
