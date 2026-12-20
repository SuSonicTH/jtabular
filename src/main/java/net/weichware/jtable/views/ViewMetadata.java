package net.weichware.jtable.views;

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
 * View display/style metadata reconciliation. Changing a view's output columns removes
 * metadata for labels that disappeared and appends new labels after the current order.
 */
public final class ViewMetadata {

    public record ReconcileResult(List<String> removedLabels, List<String> addedLabels,
                                  List<String> removedRuleColumns, boolean changed) {
        public String warningMessage() {
            StringBuilder sb = new StringBuilder();
            if (!removedLabels.isEmpty()) {
                sb.append("Removed display settings for missing columns: ")
                        .append(String.join(", ", removedLabels));
            }
            if (!addedLabels.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append("; ");
                }
                sb.append("New columns added at the end of the order: ")
                        .append(String.join(", ", addedLabels));
            }
            if (!removedRuleColumns.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append("; ");
                }
                sb.append("Removed conditional style rules for missing columns: ")
                        .append(String.join(", ", removedRuleColumns));
            }
            return sb.toString();
        }
    }

    private ViewMetadata() {
    }

    /** Deletes view-scope and view-column display settings and view style rules. */
    public static void deleteViewMetadata(Connection connection, TableRef table, String viewName)
            throws SQLException {
        String owner = FileSettings.viewOwner(table, viewName);
        String prefix = owner + ":";
        try (PreparedStatement ps = connection.prepareStatement(
                "DELETE FROM _jtabular_setting_ WHERE scope = ? AND owner = ?")) {
            ps.setString(1, FileSettings.SCOPE_VIEW);
            ps.setString(2, owner);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "DELETE FROM _jtabular_setting_ WHERE scope = ? AND owner LIKE ? ESCAPE '\\'")) {
            ps.setString(1, FileSettings.SCOPE_COLUMN);
            ps.setString(2, escapeLike(prefix) + "%");
            ps.executeUpdate();
        }
        MetadataSchema.deleteRules(connection, StyleRuleValidator.SCOPE_VIEW, owner);
    }

    /** Output labels that have any stored column display metadata for the view. */
    public static List<String> storedColumnLabels(Connection connection, TableRef table, String viewName)
            throws SQLException {
        Map<String, Map<String, String>> settings = loadColumnSettings(connection, table, viewName);
        return new ArrayList<>(settings.keySet());
    }

    public static ReconcileResult reconcile(Connection connection, TableRef table, String viewName,
                                            List<String> oldLabels, List<String> newLabels) throws SQLException {
        List<String> newList = newLabels == null ? List.of() : List.copyOf(newLabels);
        Set<String> newSet = new LinkedHashSet<>(newList);
        Map<String, Map<String, String>> stored = loadColumnSettings(connection, table, viewName);
        Set<String> oldSet;
        if (oldLabels != null) {
            oldSet = new LinkedHashSet<>(oldLabels);
        } else {
            oldSet = new LinkedHashSet<>(stored.keySet());
        }
        // Remove settings for stored labels no longer present (orphans/stale entries).
        Set<String> stale = new LinkedHashSet<>();
        for (String label : stored.keySet()) {
            if (!newSet.contains(label)) {
                stale.add(label);
            }
        }
        List<String> removed = new ArrayList<>(stale);
        for (String label : removed) {
            deleteColumnSettings(connection, table, viewName, label);
        }
        // Remove style rules targeting labels no longer present.
        String owner = FileSettings.viewOwner(table, viewName);
        List<StyleRule> rules = MetadataSchema.readRules(connection,
                StyleRuleValidator.SCOPE_VIEW, owner);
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
            MetadataSchema.replaceRules(connection, StyleRuleValidator.SCOPE_VIEW, owner, keptRules);
        }
        // Append labels that had no previous metadata at the end of the current order.
        List<String> added = new ArrayList<>();
        for (String label : newList) {
            if (!oldSet.contains(label) && !stored.containsKey(label)) {
                added.add(label);
            }
        }
        if (!added.isEmpty()) {
            int maxOrder = -1;
            for (int i = 0; i < newList.size(); i++) {
                String label = newList.get(i);
                if (added.contains(label)) {
                    continue;
                }
                maxOrder = Math.max(maxOrder, i);
                Map<String, String> perColumn = stored.get(label);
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
            for (String label : added) {
                maxOrder++;
                FileSettings.putSetting(connection, FileSettings.SCOPE_COLUMN,
                        FileSettings.viewColumnOwner(table, viewName, label),
                        FileSettings.KEY_ORDER, Integer.toString(maxOrder));
            }
        }
        boolean changed = !removed.isEmpty() || !added.isEmpty() || !removedRuleColumns.isEmpty();
        return new ReconcileResult(List.copyOf(removed), List.copyOf(added),
                List.copyOf(removedRuleColumns), changed);
    }

    private static void deleteColumnSettings(Connection connection, TableRef table, String viewName,
                                             String columnLabel) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "DELETE FROM _jtabular_setting_ WHERE scope = ? AND owner = ?")) {
            ps.setString(1, FileSettings.SCOPE_COLUMN);
            ps.setString(2, FileSettings.viewColumnOwner(table, viewName, columnLabel));
            ps.executeUpdate();
        }
    }

    private static Map<String, Map<String, String>> loadColumnSettings(Connection connection, TableRef table,
                                                                       String viewName) throws SQLException {
        Map<String, Map<String, String>> values = new LinkedHashMap<>();
        String prefix = FileSettings.viewOwner(table, viewName) + ":";
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT owner, name, \"value\" FROM _jtabular_setting_ "
                        + "WHERE scope = ? AND owner LIKE ? ESCAPE '\\'")) {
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
