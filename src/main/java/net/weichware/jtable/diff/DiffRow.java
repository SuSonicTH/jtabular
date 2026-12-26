package net.weichware.jtable.diff;

import java.util.List;

/** One result row in display order. */
public record DiffRow(long rowSeq, DiffRowState state, List<DiffCell> cells) {
    public DiffRow {
        cells = cells == null ? List.of() : List.copyOf(cells);
    }
}
