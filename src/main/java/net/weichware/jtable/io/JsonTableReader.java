package net.weichware.jtable.io;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Streaming reader for JSON arrays of objects and NDJSON (one object per line/root value).
 * The union of object keys is collected in stable first-seen order; missing keys become
 * NULL fields; nested objects/arrays become compact JSON text.
 */
public final class JsonTableReader {

    @FunctionalInterface
    public interface RowHandler {
        void accept(List<CsvField> row) throws Exception;
    }

    private static final JsonFactory FACTORY = new JsonFactory();
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private JsonTableReader() {
    }

    /** Union of keys in first-seen order, plus whether the document is a JSON array. */
    public record ScanResult(List<String> keys, boolean array) {
    }

    public static ScanResult scanKeys(Path file) throws IOException {
        return scanKeys(file, null);
    }

    public static ScanResult scanKeys(Path file, java.util.function.BooleanSupplier cancelled) throws IOException {
        LinkedHashMap<String, Boolean> seen = new LinkedHashMap<>();
        boolean[] array = {false};
        withParser(file, parser -> {
            JsonToken token = parser.nextToken();
            if (token == null) {
                throw new IOException("JSON file is empty: " + file);
            }
            if (token == JsonToken.START_ARRAY) {
                array[0] = true;
                while (true) {
                    JsonToken next = parser.nextToken();
                    if (next == null) {
                        throw new IOException("Unexpected end of JSON array");
                    }
                    if (next == JsonToken.END_ARRAY) {
                        break;
                    }
                    if (next != JsonToken.START_OBJECT) {
                        throw new IOException("JSON array rows must be objects (found " + next + ")");
                    }
                    checkCancelled(cancelled);
                    collectObjectKeys(parser, seen, cancelled);
                }
                if (parser.nextToken() != null) {
                    throw new IOException("Unexpected content after JSON array");
                }
            } else if (token == JsonToken.START_OBJECT) {
                do {
                    if (token != JsonToken.START_OBJECT) {
                        throw new IOException("NDJSON rows must be objects (found " + token + ")");
                    }
                    checkCancelled(cancelled);
                    collectObjectKeys(parser, seen, cancelled);
                } while ((token = parser.nextToken()) != null);
            } else {
                throw new IOException("JSON input must be an array of objects or NDJSON objects");
            }
        });
        return new ScanResult(List.copyOf(seen.keySet()), array[0]);
    }

    private static void collectObjectKeys(JsonParser parser, Map<String, Boolean> seen,
                                          java.util.function.BooleanSupplier cancelled) throws IOException {
        while (true) {
            checkCancelled(cancelled);
            JsonToken token = parser.nextToken();
            if (token == JsonToken.END_OBJECT) {
                return;
            }
            if (token != JsonToken.FIELD_NAME) {
                throw new IOException("Expected JSON object field name");
            }
            String key = parser.currentName();
            seen.putIfAbsent(key, Boolean.TRUE);
            parser.nextToken();
            if (parser.currentToken() == JsonToken.START_OBJECT
                    || parser.currentToken() == JsonToken.START_ARRAY) {
                parser.skipChildren();
            }
        }
    }

    public static TabularAnalysis analyze(Path file, ImportFormat requestedFormat) throws IOException {
        return analyze(file, requestedFormat, null);
    }

    public static TabularAnalysis analyze(Path file, ImportFormat requestedFormat,
                                          java.util.function.BooleanSupplier cancelled) throws IOException {
        ScanResult scan = scanKeys(file, cancelled);
        List<String> rawKeys = scan.keys();
        if (rawKeys.isEmpty()) {
            throw new IOException("JSON file contains no object keys: " + file);
        }
        List<String> headers = CsvHeaders.sanitize(rawKeys);
        List<List<CsvField>> preview = new ArrayList<>();
        List<List<CsvField>> inference = new ArrayList<>();
        int[] count = {0};
        try {
            streamNormalized(file, rawKeys, row -> {
                count[0]++;
                if (count[0] <= CsvAnalyzer.PREVIEW_ROWS) {
                    preview.add(row);
                }
                if (count[0] <= CsvAnalyzer.INFERENCE_ROWS) {
                    inference.add(row);
                }
                if (count[0] >= CsvAnalyzer.INFERENCE_ROWS) {
                    throw new StopStreaming();
                }
            }, cancelled);
        } catch (StopStreaming ignored) {
            // Preview/inference only need the configured leading rows; key union was collected above.
        }
        List<CsvColumnConfig> columns = inferColumns(headers, inference);
        ImportFormat format = scan.array() ? ImportFormat.JSON : ImportFormat.NDJSON;
        if (requestedFormat == ImportFormat.NDJSON && scan.array()) {
            throw new IOException("Expected NDJSON objects but found a JSON array: " + file);
        }
        return new TabularAnalysis(file, format, StandardCharsets.UTF_8, false, headers, rawKeys,
                columns, preview, List.of(), -1);
    }

    static List<CsvColumnConfig> inferColumns(List<String> headers, List<List<CsvField>> rows) {
        List<CsvColumnConfig> columns = new ArrayList<>();
        for (int col = 0; col < headers.size(); col++) {
            List<String> values = new ArrayList<>(rows.size());
            for (List<CsvField> row : rows) {
                CsvField field = col < row.size() ? row.get(col) : new CsvField("", false);
                values.add(field.quoted() && field.value().isEmpty() ? "" : field.value());
            }
            CsvTypeSpec inferred = CsvTypeInference.infer(values, CsvAnalyzer.INFERENCE_ROWS);
            columns.add(new CsvColumnConfig(headers.get(col), inferred, ""));
        }
        return columns;
    }

    private static final class StopStreaming extends RuntimeException {
    }

    private static void checkCancelled(java.util.function.BooleanSupplier cancelled) {
        if ((cancelled != null && cancelled.getAsBoolean()) || Thread.currentThread().isInterrupted()) {
            throw new CsvImportCancelledException();
        }
    }

    /** Streams rows normalized to the supplied raw key order. */
    public static void streamNormalized(Path file, List<String> rawKeys, RowHandler handler)
            throws IOException {
        streamNormalized(file, rawKeys, handler, null);
    }

    public static void streamNormalized(Path file, List<String> rawKeys, RowHandler handler,
                                        java.util.function.BooleanSupplier cancelled) throws IOException {
        withParser(file, parser -> {
            JsonToken token = parser.nextToken();
            if (token == JsonToken.START_ARRAY) {
                while (true) {
                    JsonToken next = parser.nextToken();
                    if (next == null) {
                        throw new IOException("Unexpected end of JSON array");
                    }
                    if (next == JsonToken.END_ARRAY) {
                        break;
                    }
                    if (next != JsonToken.START_OBJECT) {
                        throw new IOException("JSON array rows must be objects (found " + next + ")");
                    }
                    checkCancelled(cancelled);
                    handler.accept(readObjectRow(parser, rawKeys));
                }
            } else if (token == JsonToken.START_OBJECT) {
                do {
                    if (token != JsonToken.START_OBJECT) {
                        throw new IOException("NDJSON rows must be objects (found " + token + ")");
                    }
                    checkCancelled(cancelled);
                    handler.accept(readObjectRow(parser, rawKeys));
                } while ((token = parser.nextToken()) != null);
            } else {
                throw new IOException("JSON input must be an array of objects or NDJSON objects");
            }
        });
    }

    private static List<CsvField> readObjectRow(JsonParser parser, List<String> rawKeys) throws IOException {
        Map<String, CsvField> values = new LinkedHashMap<>();
        while (true) {
            JsonToken token = parser.nextToken();
            if (token == JsonToken.END_OBJECT) {
                break;
            }
            if (token != JsonToken.FIELD_NAME) {
                throw new IOException("Expected JSON object field name");
            }
            String key = parser.currentName();
            JsonToken valueToken = parser.nextToken();
            CsvField field;
            if (valueToken == JsonToken.START_OBJECT || valueToken == JsonToken.START_ARRAY) {
                JsonNode node = MAPPER.readTree(parser);
                field = new CsvField(MAPPER.writeValueAsString(node), true);
            } else if (valueToken == JsonToken.VALUE_NULL) {
                field = new CsvField("", false);
            } else if (valueToken == JsonToken.VALUE_STRING) {
                field = new CsvField(parser.getText(), true);
            } else if (valueToken == JsonToken.VALUE_NUMBER_INT
                    || valueToken == JsonToken.VALUE_NUMBER_FLOAT) {
                field = new CsvField(parser.getText(), false);
            } else if (valueToken == JsonToken.VALUE_TRUE) {
                field = new CsvField("true", false);
            } else if (valueToken == JsonToken.VALUE_FALSE) {
                field = new CsvField("false", false);
            } else if (valueToken == JsonToken.VALUE_EMBEDDED_OBJECT) {
                field = new CsvField("", false);
            } else {
                field = new CsvField(parser.getText() == null ? "" : parser.getText(), true);
            }
            values.put(key, field);
        }
        List<CsvField> row = new ArrayList<>(rawKeys.size());
        for (String key : rawKeys) {
            row.add(values.getOrDefault(key, new CsvField("", false)));
        }
        return row;
    }

    private interface ParserAction {
        void run(JsonParser parser) throws Exception;
    }

    private static void withParser(Path file, ParserAction action) throws IOException {
        try (Reader rawReader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            BufferedReader reader;
            if (rawReader instanceof BufferedReader br) {
                reader = br;
            } else {
                reader = new BufferedReader(rawReader);
            }
            reader.mark(1);
            int first = reader.read();
            if (first != -1 && first != 0xFEFF) {
                reader.reset();
            }
            try (JsonParser parser = FACTORY.createParser(reader)) {
                try {
                    action.run(parser);
                } catch (IOException e) {
                    throw e;
                } catch (Exception e) {
                    if (e instanceof RuntimeException re) {
                        throw re;
                    }
                    throw new IOException(e.getMessage(), e);
                }
            }
        }
    }
}
