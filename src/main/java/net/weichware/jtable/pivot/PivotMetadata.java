package net.weichware.jtable.pivot;

import net.weichware.jtable.model.StyleRule;
import net.weichware.jtable.model.StyleRuleValidator;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.FileSettings;
import net.weichware.jtable.storage.MetadataSchema;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pivot display/style metadata reconciliation for generated columns. Column metadata is
 * keyed by stable column keys; keys that disappear are removed and new keys are appended
 * to the current order after the current display metadata.
 */
public final class PivotMetadata {

    public record ReconcileResult(List<String> removedKeys, List<String> addedKeys,
                                  List<String> removedRuleColumns, boolean changed) {
        public String warningMessage() {
            StringBuilder sb = new StringBuilder();
            if (!removedKeys.isEmpty()) {
                sb.append("Removed display settings for missing pivot columns: ")
                        .append(String.join(", ", removedKeys));
            }
            if (!addedKeys.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append("; ");
                }
                sb.append("New pivot columns added at the end of the order: ")
                        .append(String.join(", ", addedKeys));
            }
            if (!removedRuleColumns.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append("; ");
                }
                sb.append("Removed conditional style rules for missing pivot columns: ")
                        .append(String.join(", ", removedRuleColumns));
            }
            return sb.toString();
        }
    }

    private PivotMetadata() {
    }

    public static void deletePivotMetadata(Connection connection, TableRef table, String pivotName)
            throws SQLException {
        String owner = FileSettings.pivotOwner(table, pivotName);
        String prefix = owner + ":";
        try (PreparedStatement ps = connection.prepareStatement(
                "DELETE FROM _jtabular_setting_ WHERE scope = ? AND owner = ?")) {
            ps.setString(1, FileSettings.SCOPE_PIVOT);
            ps.setString(2, owner);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "DELETE FROM _jtabular_setting_ WHERE scope = ? AND owner LIKE ? ESCAPE '\\'")) {
            ps.setString(1, FileSettings.SCOPE_COLUMN);
            ps.setString(2, escapeLike(prefix) + "%");
            ps.executeUpdate();
        }
        MetadataSchema.deleteRules(connection, StyleRuleValidator.SCOPE_PIVOT, owner);
    }

    public static List<String> storedColumnKeys(Connection connection, TableRef table, String pivotName)
            throws SQLException {
        Map<String, Map<String, String>> settings = loadColumnSettings(connection, table, pivotName);
        return new ArrayList<>(settings.keySet());
    }

    public static ReconcileResult reconcile(Connection connection, TableRef table, String pivotName,
                                            List<String> oldKeys, List<String> newKeys) throws SQLException {
        List<String> newList = newKeys == null ? List.of() : List.copyOf(newKeys);
        Set<String> newSet = new LinkedHashSet<>(newList);
        Map<String, Map<String, String>> stored = loadColumnSettings(connection, table, pivotName);
        Set<String> oldSet;
        if (oldKeys != null) {
            oldSet = new LinkedHashSet<>(oldKeys);
        } else {
            oldSet = new LinkedHashSet<>(stored.keySet());
        }
        List<String> removed = new ArrayList<>();
        for (String key : stored.keySet()) {
            if (!newSet.contains(key)) {
                removed.add(key);
            }
        }
        for (String key : removed) {
            deleteColumnSettings(connection, table, pivotName, key);
        }
        String owner = FileSettings.pivotOwner(table, pivotName);
        List<StyleRule> rules = MetadataSchema.readRules(connection, StyleRuleValidator.SCOPE_PIVOT, owner);
        List<StyleRule> keptRules = new ArrayList<>();
        Set<String> removedRuleColumns = new LinkedHashSet<>();
        for (StyleRule rule : rules) {
            if (rule.columnName() == null || !newSet.contains(rule.columnName())) {
                if (rule.columnName() != null) {
                    removedRuleColumns.add(rule.columnName());
                }
            } else {
                keptRules.add(rule);
            }
        }
        if (keptRules.size() != rules.size()) {
            MetadataSchema.replaceRules(connection, StyleRuleValidator.SCOPE_PIVOT, owner, keptRules);
        }
        List<String> added = new ArrayList<>();
        for (String key : newList) {
            if (!oldSet.contains(key) && !stored.containsKey(key)) {
                added.add(key);
            }
        }
        if (!added.isEmpty()) {
            int maxOrder = -1;
            for (int i = 0; i < newList.size(); i++) {
                String key = newList.get(i);
                if (added.contains(key)) {
                    continue;
                }
                maxOrder = Math.max(maxOrder, i);
                Map<String, String> perColumn = stored.get(key);
                if (perColumn != null) {
                    String orderText = perColumn.get(FileSettings.KEY_ORDER);
                    if (orderText != null && !orderText.isBlank()) {
                        try {
                            maxOrder = Math.max(maxOrder, Integer.parseInt(orderText.trim()));
                        } catch (NumberFormatException ignored) {
                            // invalid stored order falls back to physical position
                        }
                    }
                }
            }
            for (String key : added) {
                maxOrder++;
                FileSettings.putSetting(connection, FileSettings.SCOPE_COLUMN,
                        FileSettings.pivotColumnOwner(table, pivotName, key),
                        FileSettings.KEY_ORDER, Integer.toString(maxOrder));
            }
        }
        boolean changed = !removed.isEmpty() || !added.isEmpty() || !removedRuleColumns.isEmpty();
        return new ReconcileResult(List.copyOf(removed), List.copyOf(added),
                List.copyOf(removedRuleColumns), changed);
    }

    static void rekey(Connection connection, TableRef table, String oldName, String newName)
            throws SQLException {
        String oldOwner = FileSettings.pivotOwner(table, oldName);
        String newOwner = FileSettings.pivotOwner(table, newName);
        String oldPrefix = oldOwner + ":";
        // PIVOT-scope settings.
        List<String[]> rows = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT name, \"value\" FROM _jtabular_setting_ WHERE scope = ? AND owner = ?")) {
            ps.setString(1, FileSettings.SCOPE_PIVOT);
            ps.setString(2, oldOwner);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new String[]{rs.getString(1), rs.getString(2)});
                }
            }
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "DELETE FROM _jtabular_setting_ WHERE scope = ? AND owner = ?")) {
            ps.setString(1, FileSettings.SCOPE_PIVOT);
            ps.setString(2, oldOwner);
            ps.executeUpdate();
        }
        for (String[] row : rows) {
            FileSettings.putSetting(connection, FileSettings.SCOPE_PIVOT, newOwner, row[0], row[1]);
        }
        // COLUMN-scope pivot column overrides.
        List<String[]> columns = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT owner, name, \"value\" FROM _jtabular_setting_ WHERE scope = ? AND owner LIKE ? ESCAPE '\\'")) {
            ps.setString(1, FileSettings.SCOPE_COLUMN);
            ps.setString(2, escapeLike(oldPrefix) + "%");
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String owner = rs.getString(1);
                    if (owner == null || !owner.startsWith(oldPrefix)) {
                        continue;
                    }
                    columns.add(new String[]{owner.substring(oldPrefix.length()), rs.getString(2), rs.getString(3)});
                }
            }
        }
        for (String[] row : columns) {
            FileSettings.putSetting(connection, FileSettings.SCOPE_COLUMN,
                    newOwner + ":" + row[0], row[1], row[2]);
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "DELETE FROM _jtabular_setting_ WHERE scope = ? AND owner LIKE ? ESCAPE '\\'")) {
            ps.setString(1, FileSettings.SCOPE_COLUMN);
            ps.setString(2, escapeLike(oldPrefix) + "%");
            ps.executeUpdate();
        }
        List<StyleRule> rules = MetadataSchema.readRules(connection, StyleRuleValidator.SCOPE_PIVOT, oldOwner);
        if (!rules.isEmpty()) {
            MetadataSchema.replaceRules(connection, StyleRuleValidator.SCOPE_PIVOT, newOwner, rules);
            MetadataSchema.deleteRules(connection, StyleRuleValidator.SCOPE_PIVOT, oldOwner);
        }
    }

    static void copy(Connection connection, TableRef table, String sourceName, String targetName)
            throws SQLException {
        String sourceOwner = FileSettings.pivotOwner(table, sourceName);
        String targetOwner = FileSettings.pivotOwner(table, targetName);
        Map<String, String> pivotSettings = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT name, \"value\" FROM _jtabular_setting_ WHERE scope = ? AND owner = ?")) {
            ps.setString(1, FileSettings.SCOPE_PIVOT);
            ps.setString(2, sourceOwner);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    pivotSettings.put(rs.getString(1), rs.getString(2));
                }
            }
        }
        for (Map.Entry<String, String> entry : pivotSettings.entrySet()) {
            FileSettings.putSetting(connection, FileSettings.SCOPE_PIVOT, targetOwner, entry.getKey(),
                    entry.getValue());
        }
        String prefix = sourceOwner + ":";
        String pattern = escapeLike(prefix) + "%";
        List<String[]> copied = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT owner, name, \"value\" FROM _jtabular_setting_ WHERE scope = ? AND owner LIKE ? ESCAPE '\\'")) {
            ps.setString(1, FileSettings.SCOPE_COLUMN);
            ps.setString(2, pattern);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String owner = rs.getString(1);
                    if (owner == null || !owner.startsWith(prefix)) {
                        continue;
                    }
                    copied.add(new String[]{owner.substring(prefix.length()), rs.getString(2), rs.getString(3)});
                }
            }
        }
        for (String[] row : copied) {
            FileSettings.putSetting(connection, FileSettings.SCOPE_COLUMN,
                    FileSettings.pivotColumnOwner(table, targetName, row[0]), row[1], row[2]);
        }
        List<StyleRule> rules = MetadataSchema.readRules(connection, StyleRuleValidator.SCOPE_PIVOT, sourceOwner);
        if (!rules.isEmpty()) {
            MetadataSchema.replaceRules(connection, StyleRuleValidator.SCOPE_PIVOT, targetOwner, rules);
        }
    }

    private static void deleteColumnSettings(Connection connection, TableRef table, String pivotName,
                                             String columnKey) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "DELETE FROM _jtabular_setting_ WHERE scope = ? AND owner = ?")) {
            ps.setString(1, FileSettings.SCOPE_COLUMN);
            ps.setString(2, FileSettings.pivotColumnOwner(table, pivotName, columnKey));
            ps.executeUpdate();
        }
    }

    private static Map<String, Map<String, String>> loadColumnSettings(Connection connection, TableRef table,
                                                                       String pivotName) throws SQLException {
        Map<String, Map<String, String>> values = new LinkedHashMap<>();
        String prefix = FileSettings.pivotOwner(table, pivotName) + ":";
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT owner, name, \"value\" FROM _jtabular_setting_ WHERE scope = ? AND owner LIKE ? ESCAPE '\\'")) {
            ps.setString(1, FileSettings.SCOPE_COLUMN);
            ps.setString(2, escapeLike(prefix) + "%");
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String owner = rs.getString(1);
                    if (owner == null || !owner.startsWith(prefix)) {
                        continue;
                    }
                    String column = owner.substring(prefix.length());
                    values.computeIfAbsent(column, key -> new LinkedHashMap<>())
                            .put(rs.getString(2), rs.getString(3));
                }
            }
        }
        return values;
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
