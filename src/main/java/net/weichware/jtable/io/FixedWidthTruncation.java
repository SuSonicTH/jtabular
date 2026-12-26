package net.weichware.jtable.io;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One truncated export field: affected column, row and original/emitted byte counts. */
public record FixedWidthTruncation(String columnName, long rowNumber, int originalBytes, int emittedBytes) {

    /** Groups events by column for a user-visible warning summary. */
    public static String summarize(List<FixedWidthTruncation> events) {
        if (events == null || events.isEmpty()) {
            return "";
        }
        Map<String, List<FixedWidthTruncation>> byColumn = new LinkedHashMap<>();
        for (FixedWidthTruncation event : events) {
            byColumn.computeIfAbsent(event.columnName(), ignored -> new ArrayList<>()).add(event);
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Truncation warnings (").append(events.size()).append(" field(s)):\n");
        for (Map.Entry<String, List<FixedWidthTruncation>> entry : byColumn.entrySet()) {
            List<FixedWidthTruncation> columnEvents = entry.getValue();
            sb.append("  Column \"").append(entry.getKey()).append("\": ")
                    .append(columnEvents.size()).append(" row(s)");
            List<String> rows = new ArrayList<>();
            for (FixedWidthTruncation event : columnEvents) {
                rows.add("row " + event.rowNumber() + " emitted " + event.emittedBytes() + " byte(s)");
            }
            sb.append(" — ").append(String.join(", ", rows)).append('\n');
        }
        return sb.toString().trim();
    }
}
