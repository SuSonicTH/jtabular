package net.weichware.jtable.grid;

/**
 * Grid/filter/import tuning constants chosen from M0 measurements.
 */
public final class GridTuning {

    /** Rows per fetched grid page/chunk. */
    public static final int CHUNK_SIZE = 256;

    /**
     * For base-table sort/filter queries, use the direct SQL path when the (post-filter)
     * row count is at most this threshold; otherwise materialize ordered keys in a
     * session-local temporary table. Default ordering materializes above the same
     * threshold when its primary key cannot use the dense range fast path.
     */
    public static final int DIRECT_SORT_FILTER_ROW_THRESHOLD = 250_000;

    /** Maximum distinct values displayed in the header filter list (fetch limit + 1 probe). */
    public static final int FILTER_VALUE_DISPLAY_LIMIT = 1_000;

    /** Maximum values selected per column in a header filter. */
    public static final int FILTER_SELECTED_VALUE_LIMIT = 5_000;

    /** Maximum bound parameters per {@code IN (...)} predicate chunk. */
    public static final int IN_CLAUSE_CHUNK_SIZE = 500;

    /** Rows sampled from each of the first, middle and last ranges when fitting column widths. */
    public static final int COLUMN_WIDTH_SAMPLE_ROWS = 1_000;

    /** Rows per JDBC batch during CSV import. */
    public static final int CSV_IMPORT_BATCH_SIZE = 5_000;

    private GridTuning() {
    }
}
