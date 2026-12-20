package net.weichware.jtable.io;

/** User-presentable CSV validation/import failure (import failures leave no partial table). */
public class CsvImportException extends RuntimeException {

    public CsvImportException(String message) {
        super(message);
    }

    public CsvImportException(String message, Throwable cause) {
        super(message, cause);
    }
}
