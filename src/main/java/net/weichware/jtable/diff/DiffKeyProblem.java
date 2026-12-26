package net.weichware.jtable.diff;

import java.util.List;

/** Validation result returned when keys are missing or contain duplicate values. */
public record DiffKeyProblem(
        Kind kind,
        List<String> keyColumnNames,
        int duplicateRowsA,
        int duplicateGroupsA,
        int duplicateRowsB,
        int duplicateGroupsB,
        List<List<String>> sampleKeys,
        String message) {

    public enum Kind {
        MISSING_KEY,
        DUPLICATE_KEY
    }

    public DiffKeyProblem {
        keyColumnNames = keyColumnNames == null ? List.of() : List.copyOf(keyColumnNames);
        sampleKeys = sampleKeys == null ? List.of() : List.copyOf(sampleKeys);
    }

    public boolean missingKey() {
        return kind == Kind.MISSING_KEY;
    }

    public boolean duplicateKey() {
        return kind == Kind.DUPLICATE_KEY;
    }

    public boolean hasDuplicatesOnA() {
        return duplicateGroupsA > 0;
    }

    public boolean hasDuplicatesOnB() {
        return duplicateGroupsB > 0;
    }
}
