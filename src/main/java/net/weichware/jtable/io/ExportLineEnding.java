package net.weichware.jtable.io;

/** Record separator used by delimited text exports. */
public enum ExportLineEnding {
    LF("\n", "LF (Unix)"),
    CRLF("\r\n", "CRLF (Windows)");

    private final String sequence;
    private final String displayName;

    ExportLineEnding(String sequence, String displayName) {
        this.sequence = sequence;
        this.displayName = displayName;
    }

    public String sequence() {
        return sequence;
    }

    public String displayName() {
        return displayName;
    }

    @Override
    public String toString() {
        return displayName;
    }
}
