package net.weichware.jtable.diff;

import java.util.List;

/** One ordered page of diff result rows. */
public record DiffPage(List<DiffRow> rows, long offset, long total, DiffFilter filter) {
    public DiffPage {
        rows = rows == null ? List.of() : List.copyOf(rows);
        filter = filter == null ? DiffFilter.ALL : filter;
    }
}
