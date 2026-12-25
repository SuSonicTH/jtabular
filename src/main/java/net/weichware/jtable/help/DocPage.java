package net.weichware.jtable.help;

/**
 * A bundled documentation page. {@code id} is the Markdown file name without its
 * {@code .md} suffix; {@code markdown} is the raw document source.
 */
public record DocPage(String id, String markdown) {
}
