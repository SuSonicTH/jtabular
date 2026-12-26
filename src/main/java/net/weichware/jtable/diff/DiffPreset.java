package net.weichware.jtable.diff;

import java.util.List;

/** Named global diff mapping preset. Contains only mapped column rules and key pair names. */
public record DiffPreset(String name, List<DiffColumnRule> columns, List<KeyPair> keyColumns) {

    public record KeyPair(String columnA, String columnB) {
        public KeyPair {
            if (columnA == null || columnA.isBlank() || columnB == null || columnB.isBlank()) {
                throw new IllegalArgumentException("Key pair column names are required");
            }
            columnA = columnA.trim();
            columnB = columnB.trim();
        }
    }

    public DiffPreset {
        name = name == null ? "" : name;
        columns = columns == null ? List.of() : List.copyOf(columns);
        if (keyColumns == null) {
            keyColumns = columns.stream().filter(DiffColumnRule::key)
                    .map(rule -> new KeyPair(rule.columnA(), rule.columnB()))
                    .toList();
        } else {
            keyColumns = List.copyOf(keyColumns);
        }
    }

    /** Builds a preset from complete rules, dropping unmatched rules. */
    public static DiffPreset fromRules(String name, List<DiffColumnRule> rules) {
        List<DiffColumnRule> mapped = rules.stream()
                .filter(DiffColumnRule::mapped)
                .map(rule -> new DiffColumnRule(rule.columnA(), rule.columnB(), rule.ignored(),
                        rule.unimportant(), rule.key(), rule.mode(), rule.effectiveAbsoluteTolerance(),
                        rule.effectiveRelativeTolerance(), rule.blankEqualsNull(), false))
                .toList();
        return new DiffPreset(name, mapped, null);
    }
}
