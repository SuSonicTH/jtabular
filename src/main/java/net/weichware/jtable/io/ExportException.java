package net.weichware.jtable.io;

/** Checked/unchecked export failure with a user-presentable message. */
public final class ExportException extends RuntimeException {
    public ExportException(String message) {
        super(message);
    }

    public ExportException(String message, Throwable cause) {
        super(message, cause);
    }
}
