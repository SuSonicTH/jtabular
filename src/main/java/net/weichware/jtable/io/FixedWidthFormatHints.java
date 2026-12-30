package net.weichware.jtable.io;

import net.weichware.jtable.storage.ProjectSettings;
import net.weichware.jtable.storage.Workspace;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Project-scoped numeric formats observed during fixed-width import (for example zero-padded
 * numeric fields). They let a fixed-width export reproduce the source field layout when the
 * specification itself has no explicit numeric format pattern.
 */
final class FixedWidthFormatHints {

    private static final String SECTION = "fixedWidthColumnFormats";

    private FixedWidthFormatHints() {
    }

    static String key(String schema, String table, String column) {
        return CsvHeaders.identifierKey(schema) + "." + CsvHeaders.identifierKey(table) + "."
                + CsvHeaders.identifierKey(column);
    }

    static void save(Connection connection, String schema, String table, Map<String, String> columnPatterns)
            throws SQLException {
        if (columnPatterns == null || columnPatterns.isEmpty()) {
            return;
        }
        ProjectSettings.updateJsonSection(connection, SECTION, current -> {
            Map<String, String> updated = new LinkedHashMap<>(current);
            columnPatterns.forEach((column, pattern) -> updated.put(key(schema, table, column), pattern));
            return updated;
        });
    }

    static Map<String, String> read(Workspace workspace) {
        return workspace.withConnection(connection -> ProjectSettings.readJsonSection(connection, SECTION));
    }

    static String find(Map<String, String> hints, String schema, String table, String column) {
        if (hints == null || hints.isEmpty() || schema == null || table == null || column == null) {
            return "";
        }
        return hints.getOrDefault(key(schema, table, column), "");
    }
}
