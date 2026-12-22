package net.weichware.jtable.pivot;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TypeConverter;

import java.math.BigDecimal;
import java.math.MathContext;
import java.nio.charset.StandardCharsets;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Builds the display tree, subtotal/grand rows and columns, sorting, percent/running
 * display modes and dense cell matrix from a {@link PivotDataset}.
 */
public final class PivotEngine {

    private final PivotDataset dataset;
    private final ResolvedSource source;
    private final PivotSpec spec;
    private final DisplayFormats formats;
    private final PivotViewState state;
    private final List<PivotSpec.AxisField> rowAxis;
    private final List<PivotSpec.AxisField> colAxis;
    private final List<PivotSpec.Value> values;
    private final int rowCount;
    private final int colCount;
    private final int valueCount;
    private final Map<String, Integer> measureIndices = new HashMap<>();
    private final Map<String, RunningData> runningCols = new HashMap<>();
    private final Map<String, RunningData> runningRows = new HashMap<>();

    private TreeNode rowRoot;
    private TreeNode colRoot;
    private List<List<String>> rowLeafKeys;
    private List<List<String>> colLeafKeys;

    private PivotEngine(PivotDataset dataset, ResolvedSource source, PivotSpec spec, DisplayFormats formats,
                        PivotViewState state) {
        this.dataset = dataset;
        this.source = source;
        this.spec = spec;
        this.formats = formats == null ? DisplayFormats.defaults() : formats;
        this.state = state == null ? new PivotViewState() : state;
        this.rowAxis = spec.rows();
        this.colAxis = spec.columns();
        this.values = spec.values();
        this.rowCount = rowAxis.size();
        this.colCount = colAxis.size();
        this.valueCount = values.size();
        for (int i = 0; i < valueCount; i++) {
            measureIndices.put(values.get(i).id(), i);
        }
    }

    public static PivotResult build(PivotDataset dataset, ResolvedSource source, PivotSpec spec,
                                    DisplayFormats formats, PivotViewState state) {
        if (dataset == null || !dataset.hasLeafCells()) {
            return PivotResult.empty(source == null ? null : source.meta(), spec);
        }
        return new PivotEngine(dataset, source, spec, formats, state).build();
    }

    /**
     * Returns the full output column keys (including columns hidden by collapsed column
     * groups) without materializing row/cell data or applying the output-cell limit.
     */
    public static List<String> uncollapsedColumnKeys(PivotDataset dataset, ResolvedSource source,
                                                      PivotSpec spec, DisplayFormats formats) {
        if (dataset == null || spec == null || !dataset.hasLeafCells()) {
            return List.of();
        }
        PivotEngine engine = new PivotEngine(dataset, source, spec, formats, new PivotViewState());
        engine.colRoot = engine.buildTree(engine.colAxis, false);
        engine.sortTree(engine.colRoot, engine.colAxis, false);
        engine.colLeafKeys = engine.flattenLeafKeys(engine.colRoot, engine.colCount);
        List<PivotResult.Column> columns = new ArrayList<>();
        int labelColumns = 0;
        if (engine.rowCount > 0) {
            boolean compact = spec.layout() == PivotSpec.Layout.COMPACT;
            labelColumns = compact ? 1 : engine.rowCount;
            if (compact) {
                columns.add(engine.rowLabelColumn("row|compact", "Row Labels", "Row Labels"));
            } else {
                for (PivotSpec.AxisField field : engine.rowAxis) {
                    columns.add(engine.rowLabelColumn("row|" + field.field(), field.field(), field.field()));
                }
            }
        }
        int headerRows = engine.colCount == 0 ? 1
                : engine.colCount + (engine.valueCount > 1 ? 1 : 0);
        List<PivotResult.ColumnGroup> groups = new ArrayList<>();
        engine.renderColumns(engine.colRoot, columns, groups, headerRows);
        List<String> keys = new ArrayList<>(columns.size());
        for (PivotResult.Column column : columns) {
            keys.add(column.key());
        }
        if (keys.size() > PivotSqlBuilder.MAX_COLUMNS) {
            throw new IllegalArgumentException("Pivot has too many columns (" + keys.size()
                    + "; maximum " + PivotSqlBuilder.MAX_COLUMNS
                    + "). Remove a column field or filter values.");
        }
        return keys;
    }

    /**
     * Enforces MAX_COLUMNS/MAX_OUTPUT_CELLS against the fully expanded (uncollapsed) layout.
     * Used so collapsed groups cannot hide an oversized pivot from the result guards.
     */
    public static void validateUncollapsedLimits(PivotDataset dataset, ResolvedSource source,
                                                 PivotSpec spec, DisplayFormats formats) {
        List<String> columnKeys = uncollapsedColumnKeys(dataset, source, spec, formats);
        long rowCount = uncollapsedRowCount(dataset, source, spec);
        long cellCount = rowCount * (long) columnKeys.size();
        if (cellCount > PivotSqlBuilder.MAX_OUTPUT_CELLS) {
            throw new IllegalArgumentException("Pivot result is too large (" + rowCount + " rows × "
                    + columnKeys.size() + " columns; maximum " + PivotSqlBuilder.MAX_OUTPUT_CELLS
                    + " cells). Remove a row/column field or add a filter.");
        }
    }

    private static long uncollapsedRowCount(PivotDataset dataset, ResolvedSource source, PivotSpec spec) {
        if (spec == null || spec.rows().isEmpty()) {
            return 1;
        }
        PivotEngine engine = new PivotEngine(dataset, source, spec, DisplayFormats.defaults(),
                new PivotViewState());
        engine.rowRoot = engine.buildTree(engine.rowAxis, true);
        long nodes = 0;
        for (TreeNode child : engine.rowRoot.children) {
            nodes += countNodes(child);
        }
        return nodes + 1; // one row per non-root node (leaf/subtotal) plus the grand total row
    }

    private static long countNodes(TreeNode node) {
        long count = 1; // node itself (root is excluded by caller subtracting/starting at children)
        for (TreeNode child : node.children) {
            count += countNodes(child);
        }
        return count;
    }

    private PivotResult build() {
        rowRoot = buildTree(rowAxis, true);
        colRoot = buildTree(colAxis, false);
        sortTree(rowRoot, rowAxis, true);
        sortTree(colRoot, colAxis, false);
        rowLeafKeys = flattenLeafKeys(rowRoot, rowCount);
        colLeafKeys = flattenLeafKeys(colRoot, colCount);

        boolean compact = spec.layout() == PivotSpec.Layout.COMPACT;
        List<PivotResult.Column> columns = new ArrayList<>();
        List<PivotResult.Row> rows = new ArrayList<>();
        List<PivotResult.ColumnGroup> groups = new ArrayList<>();

        int labelColumns = 0;
        if (rowCount > 0) {
            labelColumns = compact ? 1 : rowCount;
            if (compact) {
                columns.add(rowLabelColumn("row|compact", "Row Labels", "Row Labels"));
            } else {
                for (PivotSpec.AxisField field : rowAxis) {
                    columns.add(rowLabelColumn("row|" + field.field(), field.field(), field.field()));
                }
            }
        }
        int headerRows = colCount == 0 ? 1 : colCount + (valueCount > 1 ? 1 : 0);
        renderColumns(colRoot, columns, groups, headerRows);
        renderRows(rowRoot, rows, compact);

        if (columns.size() > PivotSqlBuilder.MAX_COLUMNS) {
            throw new IllegalArgumentException("Pivot has too many columns (" + columns.size()
                    + "; maximum " + PivotSqlBuilder.MAX_COLUMNS + "). Remove a column field or filter values.");
        }
        long cellCount = (long) rows.size() * (long) columns.size();
        if (cellCount > PivotSqlBuilder.MAX_OUTPUT_CELLS) {
            throw new IllegalArgumentException("Pivot result is too large (" + rows.size() + " rows × "
                    + columns.size() + " columns; maximum " + PivotSqlBuilder.MAX_OUTPUT_CELLS
                    + " cells). Remove a row/column field or add a filter.");
        }

        Object[][] cells = new Object[rows.size()][columns.size()];
        for (int r = 0; r < rows.size(); r++) {
            PivotResult.Row row = rows.get(r);
            for (int c = 0; c < columns.size(); c++) {
                PivotResult.Column column = columns.get(c);
                if (column.kind() == PivotResult.ColumnKind.ROW_LABEL) {
                    cells[r][c] = c < row.labelTexts().size() ? row.labelTexts().get(c) : "";
                } else {
                    cells[r][c] = valueFor(row.rowScope(), column.colScope(), column.measureIndex());
                }
            }
        }
        List<String> rowFieldNames = new ArrayList<>();
        for (PivotSpec.AxisField field : rowAxis) {
            rowFieldNames.add(field.field());
        }
        return new PivotResult(columns, headerRows, rows, cells, groups, rowFieldNames, spec,
                source.meta(), compact, labelColumns);
    }

    // ---- tree construction and sorting ----

    private static final class TreeNode {
        final int depth;
        final List<String> keys;
        final List<Object> values = new ArrayList<>();
        final List<TreeNode> children = new ArrayList<>();

        TreeNode(int depth, List<String> keys) {
            this.depth = depth;
            this.keys = Collections.unmodifiableList(new ArrayList<>(keys));
        }
    }

    private TreeNode buildTree(List<PivotSpec.AxisField> axis, boolean rowAxisMode) {
        TreeNode root = new TreeNode(0, List.of());
        Map<String, TreeNode> nodes = new HashMap<>();
        nodes.put(nodeId(0, List.of()), root);
        Set<List<String>> tuples = new LinkedHashSet<>();
        for (PivotDataset.GroupKey key : dataset.cells().keySet()) {
            if (key.rowDepth() == rowCount && key.colDepth() == colCount) {
                List<String> tuple = rowAxisMode ? key.rowKeys() : key.colKeys();
                tuples.add(tuple);
            }
        }
        for (List<String> tuple : tuples) {
            TreeNode parent = root;
            for (int depth = 1; depth <= axis.size(); depth++) {
                List<String> prefix = new ArrayList<>(tuple.subList(0, depth));
                String id = nodeId(depth, prefix);
                TreeNode node = nodes.get(id);
                if (node == null) {
                    node = new TreeNode(depth, prefix);
                    nodes.put(id, node);
                    parent.children.add(node);
                }
                parent = node;
            }
        }
        fillValues(root, axis, rowAxisMode);
        return root;
    }

    private void fillValues(TreeNode node, List<PivotSpec.AxisField> axis, boolean rowAxisMode) {
        if (node.depth > 0) {
            node.values.clear();
            for (int i = 0; i < node.depth; i++) {
                String field = axis.get(i).field();
                node.values.add(dataset.member(field, node.keys.get(i)));
            }
        }
        for (TreeNode child : node.children) {
            fillValues(child, axis, rowAxisMode);
        }
    }

    private void sortTree(TreeNode node, List<PivotSpec.AxisField> axis, boolean rowAxisMode) {
        if (node.depth >= axis.size()) {
            return;
        }
        PivotSpec.AxisField field = axis.get(node.depth);
        Comparator<TreeNode> comparator = (left, right) -> compareSiblings(field, left, right, rowAxisMode);
        node.children.sort(comparator);
        for (TreeNode child : node.children) {
            sortTree(child, axis, rowAxisMode);
        }
    }

    private int compareSiblings(PivotSpec.AxisField field, TreeNode left, TreeNode right, boolean rowAxisMode) {
        int result = 0;
        PivotSpec.MeasureSort measureSort = field.measureSort();
        if (measureSort != null) {
            Integer vi = measureIndices.get(measureSort.valueId());
            if (vi != null) {
                Object leftValue = rowAxisMode
                        ? raw(left.depth, left.keys, 0, List.of(), vi)
                        : raw(0, List.of(), left.depth, left.keys, vi);
                Object rightValue = rowAxisMode
                        ? raw(right.depth, right.keys, 0, List.of(), vi)
                        : raw(0, List.of(), right.depth, right.keys, vi);
                result = compareOrdered(leftValue, rightValue, measureSort.descending());
                if (result != 0) {
                    return result;
                }
            }
        } else {
            Object leftValue = left.values.get(left.values.size() - 1);
            Object rightValue = right.values.get(right.values.size() - 1);
            result = compareOrdered(leftValue, rightValue, field.descending());
            if (result != 0) {
                return result;
            }
        }
        return nodeId(left.depth, left.keys).compareTo(nodeId(right.depth, right.keys));
    }

    /** Compares non-null order; NULL members always sort last regardless of direction. */
    private static int compareOrdered(Object left, Object right, boolean descending) {
        if (left == null && right == null) {
            return 0;
        }
        if (left == null) {
            return 1;
        }
        if (right == null) {
            return -1;
        }
        int result = compareNonNull(left, right);
        return descending ? -result : result;
    }

    private static int compareNonNull(Object left, Object right) {
        BigDecimal ld = toDecimal(left);
        BigDecimal rd = toDecimal(right);
        if (ld != null && rd != null && (left instanceof Number) && (right instanceof Number)) {
            return ld.compareTo(rd);
        }
        if (left instanceof Boolean lb && right instanceof Boolean rb) {
            return Boolean.compare(lb, rb);
        }
        if (left.getClass().equals(right.getClass()) && left instanceof Comparable<?> comparable) {
            @SuppressWarnings("unchecked")
            Comparable<Object> typed = (Comparable<Object>) comparable;
            return typed.compareTo(right);
        }
        if (left instanceof byte[] lb && right instanceof byte[] rb) {
            return java.util.Arrays.compareUnsigned(lb, rb);
        }
        return left.toString().compareTo(right.toString());
    }

    private List<List<String>> flattenLeafKeys(TreeNode root, int axisSize) {
        if (axisSize == 0) {
            return List.of(List.of());
        }
        List<List<String>> keys = new ArrayList<>();
        collectLeafKeys(root, axisSize, keys);
        return keys;
    }

    private void collectLeafKeys(TreeNode node, int axisSize, List<List<String>> out) {
        if (node.depth == axisSize) {
            out.add(node.keys);
            return;
        }
        for (TreeNode child : node.children) {
            collectLeafKeys(child, axisSize, out);
        }
    }

    // ---- row/column rendering ----

    private void renderRows(TreeNode root, List<PivotResult.Row> rows, boolean compact) {
        if (rowCount == 0) {
            rows.add(new PivotResult.Row(PivotResult.RowKind.LEAF, scopeForNode(rowAxis, root),
                    List.of(), null, false, 0));
            return;
        }
        for (TreeNode child : root.children) {
            renderRowNode(child, rows, compact);
        }
        rows.add(new PivotResult.Row(PivotResult.RowKind.GRAND, scopeForNode(rowAxis, root),
                grandLabels(compact), null, false, 0));
    }

    private void renderRowNode(TreeNode node, List<PivotResult.Row> rows, boolean compact) {
        int depth = node.depth;
        boolean collapsible = depth > 0 && depth < rowCount;
        String toggleKey = collapsible ? PivotViewState.groupKey('r', depth, node.keys) : null;
        if (collapsible && state.isRowCollapsed(depth, node.keys)) {
            rows.add(new PivotResult.Row(PivotResult.RowKind.COLLAPSED, scopeForNode(rowAxis, node),
                    subtotalLabels(node, compact), toggleKey, true, depth));
            return;
        }
        if (depth == rowCount) {
            rows.add(new PivotResult.Row(PivotResult.RowKind.LEAF, scopeForNode(rowAxis, node),
                    leafLabels(node, compact), null, false, depth));
            return;
        }
        for (TreeNode child : node.children) {
            renderRowNode(child, rows, compact);
        }
        rows.add(new PivotResult.Row(PivotResult.RowKind.SUBTOTAL, scopeForNode(rowAxis, node),
                subtotalLabels(node, compact), toggleKey, false, depth));
    }

    private List<String> leafLabels(TreeNode node, boolean compact) {
        if (rowCount == 0) {
            return List.of();
        }
        if (compact) {
            return List.of(indent(rowCount - 1) + formatRowMember(rowCount - 1, node.values.get(rowCount - 1)));
        }
        List<String> labels = new ArrayList<>(rowCount);
        for (int i = 0; i < rowCount; i++) {
            labels.add(formatRowMember(i, node.values.get(i)));
        }
        return labels;
    }

    private List<String> subtotalLabels(TreeNode node, boolean compact) {
        int depth = node.depth;
        if (compact) {
            String value = formatRowMember(depth - 1, node.values.get(depth - 1));
            return List.of(indent(depth - 1) + value + " Total");
        }
        List<String> labels = new ArrayList<>(rowCount);
        for (int i = 0; i < rowCount; i++) {
            if (i < depth - 1) {
                labels.add(formatRowMember(i, node.values.get(i)));
            } else if (i == depth - 1) {
                labels.add(formatRowMember(i, node.values.get(i)) + " Total");
            } else {
                labels.add("");
            }
        }
        return labels;
    }

    private List<String> grandLabels(boolean compact) {
        if (rowCount == 0) {
            return List.of();
        }
        if (compact) {
            return List.of("Grand Total");
        }
        List<String> labels = new ArrayList<>(rowCount);
        labels.add("Grand Total");
        for (int i = 1; i < rowCount; i++) {
            labels.add("");
        }
        return labels;
    }

    private static String indent(int depth) {
        return "  ".repeat(Math.max(0, depth));
    }

    private String formatRowMember(int fieldIndex, Object value) {
        ColumnMeta column = source.meta().column(rowAxis.get(fieldIndex).field());
        return formatMember(column, value);
    }

    private String formatColMember(int fieldIndex, Object value) {
        ColumnMeta column = source.meta().column(colAxis.get(fieldIndex).field());
        return formatMember(column, value);
    }

    private String formatMember(ColumnMeta column, Object value) {
        String text = TypeConverter.formatForDisplay(value, column, formats);
        if (value == null && (text == null || text.isEmpty())) {
            return "(blank)";
        }
        return text == null ? "" : text;
    }

    private void renderColumns(TreeNode root, List<PivotResult.Column> columns,
                               List<PivotResult.ColumnGroup> groups, int headerRows) {
        if (colCount == 0) {
            addMeasureColumns(root, false, columns, headerRows);
            return;
        }
        for (TreeNode child : root.children) {
            renderColumnNode(child, columns, groups, headerRows);
        }
        addMeasureColumns(root, true, columns, headerRows);
    }

    private void renderColumnNode(TreeNode node, List<PivotResult.Column> columns,
                                  List<PivotResult.ColumnGroup> groups, int headerRows) {
        int depth = node.depth;
        boolean collapsible = depth > 0 && depth < colCount;
        String toggleKey = collapsible ? PivotViewState.groupKey('c', depth, node.keys) : null;
        int start = columns.size();
        if (collapsible && state.isColumnCollapsed(depth, node.keys)) {
            addMeasureColumns(node, true, columns, headerRows);
            groups.add(new PivotResult.ColumnGroup(depth, node.keys, start, columns.size() - 1,
                    toggleKey, true));
            return;
        }
        if (depth == colCount) {
            addMeasureColumns(node, false, columns, headerRows);
            return;
        }
        for (TreeNode child : node.children) {
            renderColumnNode(child, columns, groups, headerRows);
        }
        addMeasureColumns(node, true, columns, headerRows);
        if (collapsible) {
            groups.add(new PivotResult.ColumnGroup(depth, node.keys, start, columns.size() - 1,
                    toggleKey, false));
        }
    }

    private void addMeasureColumns(TreeNode node, boolean subtotal, List<PivotResult.Column> columns,
                                   int headerRows) {
        for (int vi = 0; vi < valueCount; vi++) {
            PivotSpec.Value value = values.get(vi);
            String key = "col|" + node.depth + "|" + encodedKeys(node.keys) + "|m:" + value.id();
            List<String> headers = dataHeaderLabels(node, subtotal, value, headerRows);
            String title = String.join(" / ", headers.stream().filter(s -> !s.isBlank()).toList());
            if (title.isBlank()) {
                title = value.effectiveCaption();
            }
            String numberFormat = value.numberFormat();
            if (numberFormat.isBlank() && value.displayMode().percent()) {
                numberFormat = "0.00%";
            }
            ColumnMeta meta = aggregateMeta(key, columns.size() + 1, value);
            columns.add(new PivotResult.Column(key, title, headers, PivotResult.ColumnKind.MEASURE,
                    vi, value, meta, numberFormat, scopeForNode(colAxis, node)));
        }
    }

    private List<String> dataHeaderLabels(TreeNode node, boolean subtotal, PivotSpec.Value value,
                                          int headerRows) {
        if (colCount == 0) {
            return List.of(value.effectiveCaption());
        }
        List<String> labels = new ArrayList<>(Collections.nCopies(headerRows, ""));
        if (node.depth == 0) {
            labels.set(Math.max(0, colCount - 1), "Grand Total");
        } else {
            for (int level = 0; level < node.depth; level++) {
                String text = formatColMember(level, node.values.get(level));
                if (level == node.depth - 1 && subtotal) {
                    text = text + " Total";
                }
                labels.set(level, text);
            }
        }
        if (valueCount > 1) {
            labels.set(colCount, value.effectiveCaption());
        }
        return labels;
    }

    private PivotResult.Column rowLabelColumn(String key, String title, String header) {
        ColumnMeta meta = new ColumnMeta(key, Types.VARCHAR, "VARCHAR", 0, 0, true, 1,
                null, false, 0, false, false, DataCategory.TEXT);
        return new PivotResult.Column(key, title, List.of(header), PivotResult.ColumnKind.ROW_LABEL,
                -1, null, meta, "", PivotScope.root());
    }

    private ColumnMeta aggregateMeta(String key, int ordinal, PivotSpec.Value value) {
        DataCategory category = value.displayMode() != null && value.displayMode().numericOnly()
                ? DataCategory.DECIMAL : PivotValidator.resultCategory(value, source.meta());
        if (category == null) {
            category = DataCategory.OTHER;
        }
        if (value.displayMode() == PivotSpec.DisplayMode.VALUE
                && (value.aggregation() == PivotSpec.Aggregation.MIN
                || value.aggregation() == PivotSpec.Aggregation.MAX)
                && value.expression().isBlank() && !value.column().isBlank()) {
            ColumnMeta sourceColumn = findSourceColumn(source.meta(), value.column());
            if (sourceColumn != null && sourceColumn.category() == category) {
                return new ColumnMeta(key, sourceColumn.jdbcType(), sourceColumn.typeName(),
                        sourceColumn.size(), sourceColumn.decimalDigits(), true, ordinal, null,
                        false, 0, false, false, category);
            }
        }
        return switch (category) {
            case TEXT -> new ColumnMeta(key, Types.VARCHAR, "VARCHAR", 0, 0, true, ordinal,
                    null, false, 0, false, false, DataCategory.TEXT);
            case INTEGER -> new ColumnMeta(key, Types.BIGINT, "BIGINT", 0, 0, true, ordinal,
                    null, false, 0, false, false, DataCategory.INTEGER);
            case FLOAT -> new ColumnMeta(key, Types.DOUBLE, "DOUBLE", 0, 0, true, ordinal,
                    null, false, 0, false, false, DataCategory.FLOAT);
            case BOOLEAN -> new ColumnMeta(key, Types.BOOLEAN, "BOOLEAN", 0, 0, true, ordinal,
                    null, false, 0, false, false, DataCategory.BOOLEAN);
            case DATE -> new ColumnMeta(key, Types.DATE, "DATE", 0, 0, true, ordinal,
                    null, false, 0, false, false, DataCategory.DATE);
            case TIME -> new ColumnMeta(key, Types.TIME, "TIME", 0, 0, true, ordinal,
                    null, false, 0, false, false, DataCategory.TIME);
            case TIMESTAMP -> new ColumnMeta(key, Types.TIMESTAMP, "TIMESTAMP", 0, 0, true, ordinal,
                    null, false, 0, false, false, DataCategory.TIMESTAMP);
            case TIMESTAMP_TZ -> new ColumnMeta(key, Types.TIMESTAMP_WITH_TIMEZONE,
                    "TIMESTAMP WITH TIME ZONE", 0, 0, true, ordinal,
                    null, false, 0, false, false, DataCategory.TIMESTAMP_TZ);
            case DECIMAL -> new ColumnMeta(key, Types.DECIMAL, "DECIMAL", 0, 0, true, ordinal,
                    null, false, 0, false, false, DataCategory.DECIMAL);
            default -> new ColumnMeta(key, Types.VARCHAR, "VARCHAR", 0, 0, true, ordinal,
                    null, false, 0, false, false, DataCategory.TEXT);
        };
    }

    private static ColumnMeta findSourceColumn(TableMeta meta, String name) {
        if (meta == null || name == null) {
            return null;
        }
        ColumnMeta exact = meta.column(name);
        if (exact != null) {
            return exact;
        }
        for (ColumnMeta column : meta.columns()) {
            if (column.name().equalsIgnoreCase(name)) {
                return column;
            }
        }
        return null;
    }

    private PivotScope scopeForNode(List<PivotSpec.AxisField> axis, TreeNode node) {
        List<String> names = new ArrayList<>(axis.size());
        for (PivotSpec.AxisField field : axis) {
            names.add(field.field());
        }
        return new PivotScope(node.depth, names, node.keys, node.values);
    }

    // ---- value computation ----

    private Object raw(int rowDepth, List<String> rowKeys, int colDepth, List<String> colKeys, int vi) {
        Object[] measures = dataset.measures(rowDepth, rowKeys, colDepth, colKeys);
        if (measures == null || vi < 0 || vi >= measures.length) {
            return null;
        }
        return measures[vi];
    }

    private Object valueFor(PivotScope row, PivotScope col, int vi) {
        PivotSpec.Value value = values.get(vi);
        PivotSpec.DisplayMode mode = value.displayMode();
        return switch (mode) {
            case VALUE -> raw(row.depth(), row.canonicalKeys(), col.depth(), col.canonicalKeys(), vi);
            case PERCENT_GRAND_TOTAL -> ratio(
                    raw(row.depth(), row.canonicalKeys(), col.depth(), col.canonicalKeys(), vi),
                    raw(0, List.of(), 0, List.of(), vi));
            case PERCENT_ROW_TOTAL -> ratio(
                    raw(row.depth(), row.canonicalKeys(), col.depth(), col.canonicalKeys(), vi),
                    raw(row.depth(), row.canonicalKeys(), 0, List.of(), vi));
            case PERCENT_COLUMN_TOTAL -> ratio(
                    raw(row.depth(), row.canonicalKeys(), col.depth(), col.canonicalKeys(), vi),
                    raw(0, List.of(), col.depth(), col.canonicalKeys(), vi));
            case PERCENT_PARENT_TOTAL -> percentParent(row, col, vi, value);
            case RUNNING_COLUMNS -> runningColumns(row, col, vi, value);
            case RUNNING_ROWS -> runningRows(row, col, vi, value);
        };
    }

    private Object percentParent(PivotScope row, PivotScope col, int vi, PivotSpec.Value value) {
        Object numerator = raw(row.depth(), row.canonicalKeys(), col.depth(), col.canonicalKeys(), vi);
        int rowBase = axisIndex(rowAxis, value.baseField());
        if (rowBase >= 0) {
            int depth = Math.min(row.depth(), rowBase);
            List<String> keys = depth == 0 ? List.of() : row.canonicalKeys().subList(0, depth);
            return ratio(numerator, raw(depth, keys, col.depth(), col.canonicalKeys(), vi));
        }
        int colBase = axisIndex(colAxis, value.baseField());
        if (colBase >= 0) {
            int depth = Math.min(col.depth(), colBase);
            List<String> keys = depth == 0 ? List.of() : col.canonicalKeys().subList(0, depth);
            return ratio(numerator, raw(row.depth(), row.canonicalKeys(), depth, keys, vi));
        }
        return null;
    }

    private static int axisIndex(List<PivotSpec.AxisField> axis, String field) {
        if (field == null) {
            return -1;
        }
        for (int i = 0; i < axis.size(); i++) {
            if (field.equals(axis.get(i).field())) {
                return i;
            }
        }
        return -1;
    }

    private Object ratio(Object numerator, Object denominator) {
        BigDecimal n = toDecimal(numerator);
        BigDecimal d = toDecimal(denominator);
        if (n == null || d == null || d.signum() == 0) {
            return null;
        }
        return n.divide(d, MathContext.DECIMAL64);
    }

    private Object runningColumns(PivotScope row, PivotScope col, int vi, PivotSpec.Value value) {
        int base = axisIndex(colAxis, value.baseField());
        if (base < 0 || colCount == 0) {
            return null;
        }
        String cacheKey = scopeCacheKey(row) + "|v" + vi;
        RunningData data = runningCols.get(cacheKey);
        if (data == null) {
            data = buildRunningData(true, row.depth(), row.canonicalKeys(), vi, base);
            runningCols.put(cacheKey, data);
        }
        return data.target(col.depth(), col.canonicalKeys(), base);
    }

    private Object runningRows(PivotScope row, PivotScope col, int vi, PivotSpec.Value value) {
        int base = axisIndex(rowAxis, value.baseField());
        if (base < 0 || rowCount == 0) {
            return null;
        }
        String cacheKey = scopeCacheKey(col) + "|v" + vi;
        RunningData data = runningRows.get(cacheKey);
        if (data == null) {
            data = buildRunningData(false, col.depth(), col.canonicalKeys(), vi, base);
            runningRows.put(cacheKey, data);
        }
        return data.target(row.depth(), row.canonicalKeys(), base);
    }

    private RunningData buildRunningData(boolean acrossColumns, int fixedDepth, List<String> fixedKeys,
                                         int vi, int baseIndex) {
        List<List<String>> leaves = acrossColumns ? colLeafKeys : rowLeafKeys;
        List<BigDecimal> raws = new ArrayList<>(leaves.size());
        List<BigDecimal> cumulative = new ArrayList<>(leaves.size());
        BigDecimal sum = null;
        String previousParent = null;
        for (List<String> leaf : leaves) {
            Object rawValue = acrossColumns
                    ? raw(fixedDepth, fixedKeys, colCount, leaf, vi)
                    : raw(rowCount, leaf, fixedDepth, fixedKeys, vi);
            BigDecimal decimal = toDecimal(rawValue);
            raws.add(decimal);
            String parent = prefixKey(leaf, baseIndex);
            if (!Objects.equals(parent, previousParent)) {
                sum = null;
                previousParent = parent;
            }
            if (decimal != null) {
                sum = sum == null ? decimal : sum.add(decimal);
            }
            cumulative.add(sum);
        }
        return new RunningData(leaves, raws, cumulative, baseIndex);
    }

    private final class RunningData {
        private final List<List<String>> leaves;
        private final List<BigDecimal> raws;
        private final List<BigDecimal> cumulative;
        private final int baseIndex;
        private final Map<String, BigDecimal> targetCache = new HashMap<>();

        RunningData(List<List<String>> leaves, List<BigDecimal> raws, List<BigDecimal> cumulative,
                    int baseIndex) {
            this.leaves = leaves;
            this.raws = raws;
            this.cumulative = cumulative;
            this.baseIndex = baseIndex;
        }

        BigDecimal target(int depth, List<String> keys, int base) {
            String cacheKey = depth + "|" + encodedKeys(keys);
            if (targetCache.containsKey(cacheKey)) {
                return targetCache.get(cacheKey);
            }
            BigDecimal result;
            if (depth >= base) {
                int last = -1;
                for (int i = 0; i < leaves.size(); i++) {
                    if (matchesPrefix(leaves.get(i), keys, depth)) {
                        last = i;
                    }
                }
                result = last < 0 ? null : cumulative.get(last);
            } else {
                BigDecimal sum = null;
                for (int i = 0; i < leaves.size(); i++) {
                    if (matchesPrefix(leaves.get(i), keys, depth)) {
                        BigDecimal raw = raws.get(i);
                        if (raw != null) {
                            sum = sum == null ? raw : sum.add(raw);
                        }
                    }
                }
                result = sum;
            }
            targetCache.put(cacheKey, result);
            return result;
        }
    }

    private static boolean matchesPrefix(List<String> leaf, List<String> keys, int depth) {
        int d = Math.min(depth, Math.min(leaf.size(), keys.size()));
        if (d < depth) {
            return false;
        }
        for (int i = 0; i < depth; i++) {
            if (!Objects.equals(leaf.get(i), keys.get(i))) {
                return false;
            }
        }
        return true;
    }

    private static String prefixKey(List<String> keys, int prefixLength) {
        int length = Math.min(prefixLength, keys.size());
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < length; i++) {
            sb.append(encodeKey(keys.get(i))).append(',');
        }
        return sb.toString();
    }

    private static String scopeCacheKey(PivotScope scope) {
        return scope.depth() + "|" + encodedKeys(scope.canonicalKeys());
    }

    private static String nodeId(int depth, List<String> keys) {
        return depth + "|" + encodedKeys(keys);
    }

    private static String encodedKeys(List<String> keys) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < keys.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(encodeKey(keys.get(i)));
        }
        return sb.toString();
    }

    private static String encodeKey(String key) {
        if (key == null) {
            return "~";
        }
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(key.getBytes(StandardCharsets.UTF_8));
    }

    private static BigDecimal toDecimal(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            if (number instanceof Double d && (d.isNaN() || d.isInfinite())) {
                return null;
            }
            if (number instanceof Float f && (f.isNaN() || f.isInfinite())) {
                return null;
            }
            try {
                return new BigDecimal(number.toString());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }
}
