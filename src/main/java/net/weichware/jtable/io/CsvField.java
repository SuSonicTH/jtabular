package net.weichware.jtable.io;

/** One parsed CSV field with its quoted flag (needed for quoted-empty semantics). */
public record CsvField(String value, boolean quoted) {

    public CsvField {
        value = value == null ? "" : value;
    }
}
