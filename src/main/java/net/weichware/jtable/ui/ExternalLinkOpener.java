package net.weichware.jtable.ui;

/** Opens documentation links with an external scheme ({@code http}, {@code https}, {@code mailto}). */
@FunctionalInterface
public interface ExternalLinkOpener {

    void open(String url);
}
