package net.weichware.jtable.io;

/** Placement of the optional NUL (0x00) field marker. */
public enum FixedWidthMarker {
    NONE("None"),
    INSIDE("Inside field width"),
    OUTSIDE("After field width");

    private final String displayName;

    FixedWidthMarker(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }

    public boolean enabled() {
        return this != NONE;
    }

    @Override
    public String toString() {
        return displayName;
    }
}
