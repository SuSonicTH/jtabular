package net.weichware.jtable.io;

/** Malformed fixed-width record, encoding failure or other fixed-width data error. */
public final class FixedWidthException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public FixedWidthException(String message) {
        super(message);
    }

    public FixedWidthException(String message, Throwable cause) {
        super(message, cause);
    }
}
