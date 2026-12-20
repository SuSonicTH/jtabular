package net.weichware.jtable.io;

import java.io.IOException;
import java.io.StringReader;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Delimiter auto-detection by parsing sample lines and preferring consistent field counts. */
public final class CsvDelimiterDetector {

    public static final char[] CANDIDATES = {',', '\t', ';', '|'};
    private static final int MAX_ROWS = 50;

    private CsvDelimiterDetector() {
    }

    public static char detect(String sample) {
        if (sample == null || sample.isEmpty()) {
            return ',';
        }
        // Avoid cutting a row mid-field/quote in the middle of a multi-byte sample.
        int lastBreak = Math.max(sample.lastIndexOf('\n'), sample.lastIndexOf('\r'));
        String usable = lastBreak >= 0 ? sample.substring(0, lastBreak) : sample;
        if (usable.isBlank()) {
            usable = sample;
        }
        char best = ',';
        long bestScore = -1;
        for (char candidate : CANDIDATES) {
            long score = score(usable, candidate);
            if (score > bestScore) {
                bestScore = score;
                best = candidate;
            }
        }
        return best;
    }

    private static long score(String sample, char delimiter) {
        int parsedRows = 0;
        int parseFailures = 0;
        Map<Integer, Integer> counts = new HashMap<>();
        try (CsvReader reader = new CsvReader(new StringReader(sample), delimiter, '"', false)) {
            List<CsvField> row;
            while (parsedRows < MAX_ROWS && (row = reader.nextRow()) != null) {
                parsedRows++;
                counts.merge(row.size(), 1, Integer::sum);
            }
        } catch (IOException | RuntimeException e) {
            parseFailures++;
        }
        if (parsedRows == 0) {
            return 0;
        }
        int modeColumns = 0;
        int modeFrequency = 0;
        for (Map.Entry<Integer, Integer> entry : counts.entrySet()) {
            if (entry.getValue() > modeFrequency
                    || (entry.getValue() == modeFrequency && entry.getKey() > modeColumns)) {
                modeFrequency = entry.getValue();
                modeColumns = entry.getKey();
            }
        }
        if (modeColumns < 2) {
            return parseFailures == 0 ? 0 : -1;
        }
        long consistency = Math.round(100_000.0 * modeFrequency / parsedRows);
        return consistency * 100 + Math.min(modeColumns, 99) - parseFailures * 1000L;
    }
}
