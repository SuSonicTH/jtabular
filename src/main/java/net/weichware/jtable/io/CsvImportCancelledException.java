package net.weichware.jtable.io;

public final class CsvImportCancelledException extends CsvImportException {

    public CsvImportCancelledException() {
        super("Import cancelled; no table was created");
    }
}
