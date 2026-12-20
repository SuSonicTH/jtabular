package net.weichware.jtable.grid;

import java.util.Objects;

public record SortKey(String columnName, SortDirection direction) {

    public SortKey {
        Objects.requireNonNull(columnName, "columnName");
        Objects.requireNonNull(direction, "direction");
    }
}
