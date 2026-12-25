package net.weichware.jtable.help;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * In-memory full-text index over parsed documentation. Every section of every page is a
 * search unit; a query matches when each whitespace-separated term is a case-insensitive
 * word prefix (or substring for terms containing punctuation) somewhere in the heading or
 * body. Heading matches rank above body matches.
 */
public final class DocSearch {

    /** One search hit pointing at a page section. {@code anchor} may be empty for page top. */
    public record Result(String pageId, String pageTitle, String heading, String anchor, String snippet) {
    }

    private record Unit(int pageOrder, int sectionOrder, String pageId, String pageTitle,
                        String heading, String anchor, String headingLower, String body, String bodyLower,
                        List<String> headingTokens, List<String> bodyTokens) {
    }

    private record Scored(Result result, int score, int pageOrder, int sectionOrder) {
    }

    private final List<Unit> units;

    public DocSearch(List<ParsedDoc> docs) {
        List<Unit> built = new ArrayList<>();
        int pageOrder = 0;
        for (ParsedDoc doc : docs) {
            int sectionOrder = 0;
            for (ParsedDoc.Section section : doc.sections()) {
                String heading = section.heading() == null ? "" : section.heading();
                String body = section.text() == null ? "" : section.text();
                String headingLower = heading.toLowerCase(Locale.ROOT);
                String bodyLower = body.toLowerCase(Locale.ROOT);
                built.add(new Unit(pageOrder, sectionOrder++, doc.id(), doc.title(), heading,
                        section.anchor() == null ? "" : section.anchor(), headingLower, body, bodyLower,
                        tokens(headingLower), tokens(bodyLower)));
            }
            pageOrder++;
        }
        this.units = List.copyOf(built);
    }

    /** Returns matching sections ordered by relevance, then by page and section order. */
    public List<Result> search(String query) {
        List<String> terms = terms(query);
        if (terms.isEmpty()) {
            return List.of();
        }
        List<Scored> hits = new ArrayList<>();
        for (Unit unit : units) {
            int score = score(unit, terms);
            if (score < 0) {
                continue;
            }
            Result result = new Result(unit.pageId(), unit.pageTitle(), unit.heading(), unit.anchor(),
                    snippet(unit.body(), terms));
            hits.add(new Scored(result, score, unit.pageOrder(), unit.sectionOrder()));
        }
        hits.sort(Comparator.comparingInt(Scored::score).reversed()
                .thenComparingInt(Scored::pageOrder)
                .thenComparingInt(Scored::sectionOrder));
        List<Result> results = new ArrayList<>(hits.size());
        for (Scored hit : hits) {
            results.add(hit.result());
        }
        return List.copyOf(results);
    }

    /**
     * Returns non-overlapping {@code [start, end)} ranges of words in {@code text} that match
     * {@code query}, for highlighting search hits in a rendered page.
     */
    public static List<int[]> matchRanges(String text, String query) {
        List<String> terms = terms(query);
        if (text == null || text.isEmpty() || terms.isEmpty()) {
            return List.of();
        }
        Matcher matcher = matchPattern(terms).matcher(text);
        List<int[]> ranges = new ArrayList<>();
        while (matcher.find()) {
            if (matcher.end() > matcher.start()) {
                ranges.add(new int[]{matcher.start(), matcher.end()});
            }
        }
        return ranges;
    }

    /**
     * Escapes {@code text} for HTML and wraps each term match in {@code <b>…</b>}, for
     * rendering search result snippets with highlighted terms.
     */
    public static String highlightHtml(String text, String query) {
        String value = text == null ? "" : text;
        List<int[]> ranges = matchRanges(value, query);
        if (ranges.isEmpty()) {
            return escapeHtml(value);
        }
        StringBuilder out = new StringBuilder(value.length() + 32);
        int last = 0;
        for (int[] range : ranges) {
            if (range[0] < last) {
                continue;
            }
            out.append(escapeHtml(value, last, range[0]));
            out.append("<b>");
            out.append(escapeHtml(value, range[0], range[1]));
            out.append("</b>");
            last = range[1];
        }
        out.append(escapeHtml(value, last, value.length()));
        return out.toString();
    }

    /** HTML-escapes text for safe inclusion in labels and the page renderer. */
    public static String escapeHtml(String text) {
        return text == null ? "" : escapeHtml(text, 0, text.length());
    }

    private static String escapeHtml(String text, int start, int end) {
        StringBuilder out = new StringBuilder(end - start);
        for (int i = start; i < end; i++) {
            char c = text.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    private static int score(Unit unit, List<String> terms) {
        int score = 0;
        for (String term : terms) {
            boolean inHeading = matches(unit.headingLower(), unit.headingTokens(), term);
            boolean inBody = matches(unit.bodyLower(), unit.bodyTokens(), term);
            if (!inHeading && !inBody) {
                return -1;
            }
            if (inHeading) {
                score += 10;
            }
            if (inBody) {
                score += 2;
            }
        }
        return score;
    }

    private static boolean matches(String lowerText, List<String> tokens, String term) {
        if (isWord(term)) {
            for (String token : tokens) {
                if (token.startsWith(term)) {
                    return true;
                }
            }
            return false;
        }
        return lowerText.contains(term);
    }

    private static boolean isWord(String term) {
        if (term.isEmpty()) {
            return false;
        }
        for (int i = 0; i < term.length(); ) {
            int cp = term.codePointAt(i);
            if (!Character.isLetterOrDigit(cp)) {
                return false;
            }
            i += Character.charCount(cp);
        }
        return true;
    }

    private static List<String> tokens(String lowerText) {
        if (lowerText.isEmpty()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < lowerText.length(); ) {
            int cp = lowerText.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isLetterOrDigit(cp)) {
                current.appendCodePoint(cp);
            } else if (current.length() > 0) {
                tokens.add(current.toString());
                current.setLength(0);
            }
        }
        if (current.length() > 0) {
            tokens.add(current.toString());
        }
        return tokens;
    }

    private static List<String> terms(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        Set<String> terms = new LinkedHashSet<>();
        for (String part : query.trim().toLowerCase(Locale.ROOT).split("\\s+")) {
            if (!part.isEmpty()) {
                terms.add(part);
            }
        }
        return new ArrayList<>(terms);
    }

    private static Pattern matchPattern(List<String> terms) {
        StringBuilder regex = new StringBuilder();
        for (String term : terms) {
            if (regex.length() > 0) {
                regex.append('|');
            }
            if (isWord(term)) {
                regex.append("(?<![\\p{L}\\p{N}])").append(Pattern.quote(term)).append("[\\p{L}\\p{N}]*");
            } else {
                regex.append(Pattern.quote(term));
            }
        }
        return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private static String snippet(String body, List<String> terms) {
        if (body == null || body.isEmpty()) {
            return "";
        }
        Matcher matcher = matchPattern(terms).matcher(body);
        int matchStart = matcher.find() ? matcher.start() : -1;
        int start;
        if (matchStart < 0) {
            start = 0;
        } else {
            start = Math.max(0, matchStart - 50);
            if (start > 0) {
                int space = body.indexOf(' ', start);
                start = space >= 0 && space < matchStart ? space + 1 : matchStart;
            }
        }
        int end = Math.min(body.length(), start + 160);
        if (end < body.length()) {
            int space = body.lastIndexOf(' ', end);
            if (space > start + 60) {
                end = space;
            }
        }
        if (end < start) {
            end = start;
        }
        String snippet = body.substring(start, end).trim();
        if (start > 0) {
            snippet = "…" + snippet;
        }
        if (end < body.length()) {
            snippet = snippet + "…";
        }
        return snippet;
    }
}
