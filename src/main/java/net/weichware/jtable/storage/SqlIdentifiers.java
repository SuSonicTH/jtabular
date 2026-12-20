package net.weichware.jtable.storage;

/** Helpers for safely quoting SQL identifiers (ANSI double quotes). */
public final class SqlIdentifiers {

    private SqlIdentifiers() {
    }

    /**
     * Quotes an identifier with double quotes, doubling embedded double quotes.
     * Always use this for user-supplied schema/table/column names.
     */
    public static String quote(String identifier) {
        if (identifier == null) {
            throw new IllegalArgumentException("identifier must not be null");
        }
        return '"' + identifier.replace("\"", "\"\"") + '"';
    }

    /** Returns {@code "schema"."identifier"}. */
    public static String qualified(String schema, String identifier) {
        return quote(schema) + "." + quote(identifier);
    }
}
