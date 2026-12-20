package net.weichware.jtable.io;

/** Raised when an export observes the cancellation flag or thread interruption. */
public final class ExportCancelledException extends RuntimeException {
    public ExportCancelledException() {
        super("Export cancelled");
    }
}
