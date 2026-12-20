package net.weichware.jtable.model;

/** Coarse logical data categories used for editing, filters, formatting and binding. */
public enum DataCategory {
    INTEGER,
    DECIMAL,
    FLOAT,
    BOOLEAN,
    TEXT,
    DATE,
    TIME,
    TIMESTAMP,
    TIMESTAMP_TZ,
    BINARY,
    LOB,
    JSON,
    OTHER;

    public boolean isNumeric() {
        return this == INTEGER || this == DECIMAL || this == FLOAT;
    }

    public boolean isTemporal() {
        return this == DATE || this == TIME || this == TIMESTAMP || this == TIMESTAMP_TZ;
    }

    public boolean isEditable() {
        return switch (this) {
            case INTEGER, DECIMAL, FLOAT, BOOLEAN, TEXT, DATE, TIME, TIMESTAMP, TIMESTAMP_TZ -> true;
            case BINARY, LOB, JSON, OTHER -> false;
        };
    }

    public boolean isListable() {
        return switch (this) {
            case INTEGER, DECIMAL, FLOAT, BOOLEAN, TEXT, DATE, TIME, TIMESTAMP, TIMESTAMP_TZ -> true;
            case BINARY, LOB, JSON, OTHER -> false;
        };
    }
}
