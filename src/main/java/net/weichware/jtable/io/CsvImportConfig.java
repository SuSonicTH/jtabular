package net.weichware.jtable.io;

import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.List;

/** Fully configured CSV/TSV import request. */
public record CsvImportConfig(
        Path file,
        Charset charset,
        char delimiter,
        char quote,
        boolean backslashEscape,
        boolean hasHeader,
        List<CsvColumnConfig> columns,
        String targetTableName) {

    public CsvImportConfig {
        columns = columns == null ? List.of() : List.copyOf(columns);
        targetTableName = targetTableName == null ? "" : targetTableName.trim();
        charset = charset == null ? java.nio.charset.StandardCharsets.UTF_8 : charset;
    }
}
