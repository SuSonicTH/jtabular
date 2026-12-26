package net.weichware.jtable.io;

/** Behavior when an encoded field value exceeds its fixed byte capacity. */
public enum FixedWidthOverlongPolicy {
    ERROR("Error"),
    TRUNCATE_WARN("Truncate with warning"),
    TRUNCATE_SILENT("Truncate silently");

    private final String displayName;

    FixedWidthOverlongPolicy(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }

    public boolean truncates() {
        return this != ERROR;
    }

    @Override
    public String toString() {
        return displayName;
    }
}
