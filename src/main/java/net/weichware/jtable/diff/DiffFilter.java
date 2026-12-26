package net.weichware.jtable.diff;

/** Result grid filter options. */
public enum DiffFilter {
    ALL,
    ADDED,
    REMOVED,
    CHANGED,
    NON_MATCHING;

    public boolean accepts(DiffRowState state) {
        return switch (this) {
            case ALL -> true;
            case ADDED -> state == DiffRowState.ADDED;
            case REMOVED -> state == DiffRowState.REMOVED;
            case CHANGED -> state == DiffRowState.CHANGED;
            case NON_MATCHING -> state == DiffRowState.ADDED || state == DiffRowState.REMOVED;
        };
    }
}
