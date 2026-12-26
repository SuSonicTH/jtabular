package net.weichware.jtable.diff;

/** Unfiltered result totals shown by the summary popup. */
public record DiffSummary(long equal, long added, long removed, long changed, long total,
                          long equalWithUnimportantDifferences) {

    public long nonMatching() {
        return added + removed;
    }
}
