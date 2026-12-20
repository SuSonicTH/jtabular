package net.weichware.jtable.grid;

public enum SortDirection {
    ASC, DESC;

    public SortDirection flipped() {
        return this == ASC ? DESC : ASC;
    }
}
