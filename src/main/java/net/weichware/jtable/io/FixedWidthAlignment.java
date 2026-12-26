package net.weichware.jtable.io;

/** Alignment of field content inside its fixed byte width. */
public enum FixedWidthAlignment {
    LEFT("Left"),
    RIGHT("Right");

    private final String displayName;

    FixedWidthAlignment(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }

    @Override
    public String toString() {
        return displayName;
    }
}
