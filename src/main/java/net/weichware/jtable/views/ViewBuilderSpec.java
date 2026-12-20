package net.weichware.jtable.views;

import net.weichware.jtable.model.DataCategory;

import java.util.List;

/**
 * Structured visual builder specification persisted as JSON for builder-created views.
 * Generated SQL is always regenerated from this spec when saving in builder mode.
 */
public record ViewBuilderSpec(
        String baseAlias,
        List<Join> joins,
        List<Column> columns,
        List<Filter> filters) {

    public ViewBuilderSpec {
        joins = joins == null ? List.of() : List.copyOf(joins);
        columns = columns == null ? List.of() : List.copyOf(columns);
        filters = filters == null ? List.of() : List.copyOf(filters);
    }

    public enum JoinType {
        INNER,
        LEFT,
        RIGHT,
        FULL,
        CROSS;

        @Override
        public String toString() {
            return name();
        }
    }

    public record Join(
            JoinType type,
            String schema,
            String table,
            String alias,
            List<Condition> conditions) {

        public Join {
            conditions = conditions == null ? List.of() : List.copyOf(conditions);
        }
    }

    public record Condition(
            String leftAlias,
            String leftColumn,
            String rightAlias,
            String rightColumn) {
    }

    public record Column(
            String alias,
            String column,
            String outputAlias) {
    }

    public record Filter(
            String alias,
            String column,
            String operator,
            String literal1,
            String literal2,
            DataCategory category) {
    }
}
