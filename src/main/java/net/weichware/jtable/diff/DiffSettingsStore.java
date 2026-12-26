package net.weichware.jtable.diff;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import net.weichware.jtable.config.JsonDocumentStore;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.io.ImportSettingNames;
import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Persists named global diff mapping presets under {@code formats/diff/}. Presets store mapped
 * column pairs, flags, comparison modes/tolerances/blank option and key pair names only.
 */
public final class DiffSettingsStore {

    public static final String FORMAT = "diff";
    public static final String DIRECTORY = "formats/diff";

    public record ApplyResult(DiffConfig config, List<String> warnings) {
        public ApplyResult {
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
        }
    }

    private DiffSettingsStore() {
    }

    public static List<DiffPreset> listPresets(SettingsStore store) {
        if (store == null) {
            return List.of();
        }
        List<DiffPreset> result = new ArrayList<>();
        for (ObjectNode node : store.documents().listLenient(DIRECTORY, SettingsStore.SCHEMA_VERSION,
                error -> store.recordReadWarning("Ignored diff preset: " + error.getMessage()))) {
            try {
                String name = ImportSettingNames.validate(node.path("name").asText(""));
                JsonNode versionNode = node.get("version");
                if (versionNode != null && !versionNode.isNull()) {
                    if (!versionNode.canConvertToInt()) {
                        throw new IllegalArgumentException("Invalid preset version");
                    }
                    int version = versionNode.asInt();
                    if (version > DiffConfig.CURRENT_VERSION) {
                        throw new IllegalArgumentException("Diff preset was created by a newer jtabular "
                                + "(config version " + version + ", supported " + DiffConfig.CURRENT_VERSION + ")");
                    }
                    if (version < 1) {
                        throw new IllegalArgumentException("Invalid preset version " + version);
                    }
                }
                DiffPreset preset = readPreset(name, node);
                validatePreset(preset);
                result.add(preset);
            } catch (RuntimeException e) {
                store.recordReadWarning("Ignored malformed diff preset: " + e.getMessage());
            }
        }
        result.sort(Comparator.comparing(preset -> preset.name().toLowerCase(Locale.ROOT)));
        return List.copyOf(result);
    }

    public static Optional<DiffPreset> findPreset(SettingsStore store, String name) {
        if (store == null || name == null || name.isBlank()) {
            return Optional.empty();
        }
        String wanted = name.trim();
        for (DiffPreset preset : listPresets(store)) {
            if (preset.name().equalsIgnoreCase(wanted)) {
                return Optional.of(preset);
            }
        }
        return Optional.empty();
    }

    public static void savePreset(SettingsStore store, DiffPreset preset) {
        if (store == null || preset == null) {
            throw new IllegalArgumentException("Settings store and preset are required");
        }
        String normalizedName = ImportSettingNames.validate(preset.name());
        List<DiffColumnRule> mapped = preset.columns().stream()
                .filter(DiffColumnRule::mapped)
                .map(rule -> new DiffColumnRule(rule.columnA(), rule.columnB(), rule.ignored(),
                        rule.unimportant(), rule.key(), rule.mode(), rule.effectiveAbsoluteTolerance(),
                        rule.effectiveRelativeTolerance(), rule.blankEqualsNull(), false))
                .toList();
        DiffPreset normalized = new DiffPreset(normalizedName, mapped, preset.keyColumns());
        validatePreset(normalized);
        Optional<DiffPreset> existing = findPreset(store, normalizedName);
        ObjectNode root = JsonDocumentStore.MAPPER.createObjectNode();
        root.put("schemaVersion", SettingsStore.SCHEMA_VERSION);
        root.put("format", FORMAT);
        root.put("version", DiffConfig.CURRENT_VERSION);
        root.put("name", normalizedName);
        ArrayNode columns = root.putArray("columns");
        for (DiffColumnRule rule : normalized.columns()) {
            ObjectNode node = columns.addObject();
            node.put("columnA", rule.columnA());
            node.put("columnB", rule.columnB());
            node.put("ignored", rule.ignored());
            node.put("unimportant", rule.unimportant());
            node.put("key", rule.key());
            node.put("mode", rule.mode().name());
            node.put("absoluteTolerance", rule.effectiveAbsoluteTolerance());
            node.put("relativeTolerance", rule.effectiveRelativeTolerance());
            node.put("blankEqualsNull", rule.blankEqualsNull());
        }
        ArrayNode keys = root.putArray("keyColumns");
        for (DiffPreset.KeyPair pair : normalized.keyColumns()) {
            ObjectNode node = keys.addObject();
            node.put("columnA", pair.columnA());
            node.put("columnB", pair.columnB());
        }
        String target = DIRECTORY + "/" + ImportSettingNames.filename(normalizedName);
        Path targetPath = store.documents().resolve(target);
        try {
            if (Files.exists(targetPath)) {
                boolean ownExisting = existing.isPresent()
                        && Files.isSameFile(store.documents().resolve(DIRECTORY + "/"
                                + ImportSettingNames.filename(existing.get().name())), targetPath);
                if (!ownExisting) {
                    throw new SettingsStore.SettingsException("Cannot overwrite unreadable diff preset file "
                            + targetPath.getFileName() + "; repair or remove it first");
                }
            }
        } catch (IOException e) {
            throw new SettingsStore.SettingsException("Cannot inspect diff preset target: " + e.getMessage(), e);
        }
        store.documents().write(target, root);
        if (existing.isPresent()) {
            String old = DIRECTORY + "/" + ImportSettingNames.filename(existing.get().name());
            if (!old.equals(target)) {
                Path oldPath = store.documents().resolve(old);
                Path newPath = store.documents().resolve(target);
                try {
                    if (!Files.exists(newPath) || !Files.isSameFile(oldPath, newPath)) {
                        store.documents().delete(old);
                    }
                } catch (IOException e) {
                    throw new SettingsStore.SettingsException("Cannot finalize renamed diff preset: "
                            + e.getMessage(), e);
                }
            }
        }
    }

    public static void deletePreset(SettingsStore store, String name) {
        if (store == null || name == null) {
            return;
        }
        findPreset(store, name).ifPresent(preset ->
                store.documents().delete(DIRECTORY + "/" + ImportSettingNames.filename(preset.name())));
    }

    public static void validatePreset(DiffPreset preset) {
        if (preset == null) {
            throw new DiffConfigValidator.DiffValidationException("Diff preset is required");
        }
        String nameError = DiffDefinition.validateName(preset.name());
        if (nameError != null) {
            throw new DiffConfigValidator.DiffValidationException(nameError);
        }
        if (preset.columns().stream().anyMatch(rule -> !rule.mapped())) {
            throw new DiffConfigValidator.DiffValidationException("Diff presets may only contain mapped column pairs");
        }
        TableRef dummy = new TableRef("PRESET", "PRESET");
        DiffConfig normalized = DiffConfigValidator.normalize(new DiffConfig(
                new DiffSource(dummy, null), new DiffSource(dummy, null), preset.columns(),
                DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION));
        java.util.Set<String> seenKeys = new java.util.HashSet<>();
        java.util.Set<String> ruleKeyPairs = new java.util.HashSet<>();
        for (DiffColumnRule rule : normalized.rules()) {
            if (rule.key()) {
                ruleKeyPairs.add((rule.columnA() + "\u0000" + rule.columnB()).toLowerCase(Locale.ROOT));
            }
        }
        java.util.Set<String> listedKeyPairs = new java.util.HashSet<>();
        for (DiffPreset.KeyPair pair : preset.keyColumns()) {
            String keyId = (pair.columnA() + "\u0000" + pair.columnB()).toLowerCase(Locale.ROOT);
            if (!seenKeys.add(keyId)) {
                throw new DiffConfigValidator.DiffValidationException("Duplicate preset key pair \""
                        + pair.columnA() + "\" -> \"" + pair.columnB() + "\"");
            }
            listedKeyPairs.add(keyId);
            DiffColumnRule match = null;
            for (DiffColumnRule rule : normalized.rules()) {
                if (rule.columnA().equalsIgnoreCase(pair.columnA())
                        && rule.columnB().equalsIgnoreCase(pair.columnB())) {
                    match = rule;
                    break;
                }
            }
            if (match == null) {
                throw new DiffConfigValidator.DiffValidationException("Preset key pair \"" + pair.columnA()
                        + "\" -> \"" + pair.columnB() + "\" is not a mapped column pair");
            }
            if (match.mode() == DiffMatchMode.NUMERIC_TOLERANCE) {
                throw new DiffConfigValidator.DiffValidationException("Preset key column \"" + pair.columnA()
                        + "\" cannot use numeric tolerance mode");
            }
            if (match.ignored() || match.unimportant()) {
                throw new DiffConfigValidator.DiffValidationException("Preset key column \"" + pair.columnA()
                        + "\" cannot be ignored or unimportant");
            }
        }
        if (!ruleKeyPairs.equals(listedKeyPairs)) {
            throw new DiffConfigValidator.DiffValidationException(
                    "Preset key column flags do not match its key pair list");
        }
    }

    /**
     * Applies a preset as an explicit user action: resets to fresh auto-match defaults and no
     * keys, then maps each preset pair case-insensitively. Skipped pairs warn visibly; if any
     * preset key pair was skipped all keys stay unselected. Key resolution resets to
     * REQUIRE_UNIQUE and unmatched current columns remain default important.
     */
    public static ApplyResult apply(DiffConfig base, DiffPreset preset, TableMeta metaA, TableMeta metaB) {
        validatePreset(preset);
        List<String> warnings = new ArrayList<>();
        List<DiffColumnRule> rules = new ArrayList<>();
        for (DiffColumnRule rule : DiffColumnMatcher.autoMatch(metaA, metaB)) {
            rules.add(new DiffColumnRule(rule.columnA(), rule.columnB(), false, false, false,
                    DiffMatchMode.EXACT, BigDecimal.ZERO, BigDecimal.ZERO, false, false));
        }
        java.util.Set<String> consumedA = new java.util.HashSet<>();
        java.util.Set<String> consumedB = new java.util.HashSet<>();
        java.util.Set<String> appliedA = new java.util.HashSet<>();
        java.util.Set<String> appliedB = new java.util.HashSet<>();
        for (DiffColumnRule presetRule : preset.columns()) {
            ColumnMeta actualA = DiffColumnMatcher.findIgnoreCase(metaA, presetRule.columnA());
            ColumnMeta actualB = DiffColumnMatcher.findIgnoreCase(metaB, presetRule.columnB());
            if (actualA == null || actualB == null) {
                warnings.add("Preset pair \"" + presetRule.columnA() + "\" -> \"" + presetRule.columnB()
                        + "\" was skipped because the column is missing");
                continue;
            }
            String keyA = actualA.name().toLowerCase(Locale.ROOT);
            String keyB = actualB.name().toLowerCase(Locale.ROOT);
            if (consumedA.contains(keyA) || consumedB.contains(keyB)) {
                warnings.add("Preset pair \"" + presetRule.columnA() + "\" -> \"" + presetRule.columnB()
                        + "\" was skipped because a column was already used");
                continue;
            }
            int index = indexOfColumnA(rules, actualA.name());
            if (index < 0) {
                warnings.add("Preset pair \"" + presetRule.columnA() + "\" -> \"" + presetRule.columnB()
                        + "\" was skipped because its A column is unavailable");
                continue;
            }
            rules = new ArrayList<>(DiffConfigValidator.remapBColumn(rules, index, actualB.name()));
            index = indexOfColumnA(rules, actualA.name());
            DiffColumnRule mapped = new DiffColumnRule(actualA.name(), actualB.name(),
                    presetRule.ignored(), presetRule.unimportant(), false, presetRule.mode(),
                    presetRule.effectiveAbsoluteTolerance(), presetRule.effectiveRelativeTolerance(),
                    presetRule.blankEqualsNull(), false);
            rules.set(index, mapped);
            consumedA.add(keyA);
            consumedB.add(keyB);
            appliedA.add(keyA);
            appliedB.add(keyB);
        }
        boolean keySkipped = false;
        List<DiffPreset.KeyPair> applicableKeys = new ArrayList<>();
        for (DiffPreset.KeyPair pair : preset.keyColumns()) {
            ColumnMeta actualA = DiffColumnMatcher.findIgnoreCase(metaA, pair.columnA());
            ColumnMeta actualB = DiffColumnMatcher.findIgnoreCase(metaB, pair.columnB());
            if (actualA == null || actualB == null
                    || !appliedA.contains(actualA.name().toLowerCase(Locale.ROOT))
                    || !appliedB.contains(actualB.name().toLowerCase(Locale.ROOT))) {
                keySkipped = true;
                warnings.add("Preset key pair \"" + pair.columnA() + "\" -> \"" + pair.columnB()
                        + "\" was skipped");
            } else {
                applicableKeys.add(new DiffPreset.KeyPair(actualA.name(), actualB.name()));
            }
        }
        List<DiffColumnRule> finalRules = new ArrayList<>();
        for (DiffColumnRule rule : rules) {
            DiffColumnRule next = rule.withKey(false);
            if (!keySkipped) {
                for (DiffPreset.KeyPair pair : applicableKeys) {
                    if (next.mapped() && next.columnA().equalsIgnoreCase(pair.columnA())
                            && next.columnB().equalsIgnoreCase(pair.columnB())) {
                        next = next.withKey(true);
                        break;
                    }
                }
            }
            finalRules.add(next);
        }
        if (keySkipped) {
            warnings.add("No key columns were selected because at least one preset key pair was skipped");
        }
        DiffConfig config = new DiffConfig(base.sourceA(), base.sourceB(), finalRules,
                DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION);
        return new ApplyResult(config, warnings);
    }

    private static int indexOfColumnA(List<DiffColumnRule> rules, String columnA) {
        for (int i = 0; i < rules.size(); i++) {
            if (rules.get(i).columnA() != null && rules.get(i).columnA().equalsIgnoreCase(columnA)) {
                return i;
            }
        }
        return -1;
    }

    private static DiffPreset readPreset(String name, ObjectNode node) {
        JsonNode columnsNode = node.get("columns");
        if (columnsNode == null || !columnsNode.isArray()) {
            throw new IllegalArgumentException("Preset columns must be an array");
        }
        List<DiffColumnRule> columns = new ArrayList<>();
        for (JsonNode col : columnsNode) {
            if (!col.isObject()) {
                throw new IllegalArgumentException("Preset column must be an object");
            }
            String columnA = requiredText(col, "columnA");
            String columnB = requiredText(col, "columnB");
            boolean ignored = booleanField(col, "ignored");
            boolean unimportant = booleanField(col, "unimportant");
            boolean key = booleanField(col, "key");
            boolean blank = booleanField(col, "blankEqualsNull");
            DiffMatchMode mode;
            try {
                mode = DiffMatchMode.valueOf(col.path("mode").asText(DiffMatchMode.EXACT.name())
                        .trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Invalid preset mode: " + col.path("mode").asText(""));
            }
            BigDecimal abs = decimalField(col.get("absoluteTolerance"), "absoluteTolerance");
            BigDecimal rel = decimalField(col.get("relativeTolerance"), "relativeTolerance");
            columns.add(new DiffColumnRule(columnA, columnB, ignored, unimportant, key, mode, abs, rel,
                    blank, false));
        }
        List<DiffPreset.KeyPair> keys = new ArrayList<>();
        JsonNode keysNode = node.get("keyColumns");
        if (keysNode != null && !keysNode.isNull()) {
            if (!keysNode.isArray()) {
                throw new IllegalArgumentException("Preset keyColumns must be an array");
            }
            for (JsonNode keyNode : keysNode) {
                if (!keyNode.isObject()) {
                    throw new IllegalArgumentException("Preset key column must be an object");
                }
                keys.add(new DiffPreset.KeyPair(requiredText(keyNode, "columnA"),
                        requiredText(keyNode, "columnB")));
            }
        } else {
            for (DiffColumnRule rule : columns) {
                if (rule.key()) {
                    keys.add(new DiffPreset.KeyPair(rule.columnA(), rule.columnB()));
                }
            }
        }
        return new DiffPreset(name, columns, keys);
    }

    private static String requiredText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException("Missing preset field " + field);
        }
        return value.asText().trim();
    }

    private static boolean booleanField(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return false;
        }
        if (!value.isBoolean()) {
            throw new IllegalArgumentException("Preset field " + field + " must be a boolean");
        }
        return value.asBoolean();
    }

    private static BigDecimal decimalField(JsonNode node, String field) {
        if (node == null || node.isNull()) {
            return BigDecimal.ZERO;
        }
        if (!node.isNumber() && !node.isTextual()) {
            throw new IllegalArgumentException("Preset field " + field + " must be a number");
        }
        String text = node.asText().trim();
        if (text.isEmpty()) {
            return BigDecimal.ZERO;
        }
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Preset field " + field + " must be finite");
        }
    }
}
