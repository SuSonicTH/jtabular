package net.weichware.jtable.diff;

import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DiffPureTest {

    private static ColumnMeta col(String name, DataCategory category, boolean pk, int pkPos) {
        return new ColumnMeta(name, switch (category) {
            case INTEGER -> Types.INTEGER;
            case DECIMAL -> Types.DECIMAL;
            case FLOAT -> Types.DOUBLE;
            case BOOLEAN -> Types.BOOLEAN;
            case TEXT -> Types.VARCHAR;
            case TIMESTAMP_TZ -> Types.TIMESTAMP_WITH_TIMEZONE;
            case TIMESTAMP -> Types.TIMESTAMP;
            case DATE -> Types.DATE;
            case TIME -> Types.TIME;
            case BINARY -> Types.VARBINARY;
            case LOB -> Types.CLOB;
            default -> Types.OTHER;
        }, switch (category) {
            case INTEGER -> "INTEGER";
            case DECIMAL -> "DECIMAL";
            case FLOAT -> "DOUBLE PRECISION";
            case BOOLEAN -> "BOOLEAN";
            case TEXT -> "VARCHAR";
            case TIMESTAMP_TZ -> "TIMESTAMP WITH TIME ZONE";
            case TIMESTAMP -> "TIMESTAMP";
            case DATE -> "DATE";
            case TIME -> "TIME";
            case BINARY -> "VARBINARY";
            case LOB -> "CLOB";
            default -> "VARCHAR";
        }, 20, 2, true, pkPos, null, pk, pkPos, false, false, category);
    }

    private static TableMeta meta(ColumnMeta... cols) {
        return new TableMeta(new TableRef("PUBLIC", "T"), List.of(cols));
    }

    @Test
    void canonicalNumbersTemporalBooleanBinaryAndText() {
        ColumnMeta dec = col("N", DataCategory.DECIMAL, false, 0);
        assertThat(DiffValueNormalizer.canonical(new BigDecimal("1000.00"), dec)).isEqualTo("1000");
        assertThat(DiffValueNormalizer.canonical(new BigDecimal("-0.0"), dec)).isEqualTo("0");
        assertThat(DiffValueNormalizer.canonical(1.5d, col("F", DataCategory.FLOAT, false, 0))).isEqualTo("1.5");
        assertThat(DiffValueNormalizer.canonical(Double.NaN, col("F", DataCategory.FLOAT, false, 0))).isEqualTo("NaN");
        assertThat(DiffValueNormalizer.canonical(Double.POSITIVE_INFINITY, col("F", DataCategory.FLOAT, false, 0))).isEqualTo("Infinity");
        assertThat(DiffValueNormalizer.canonical(Double.NEGATIVE_INFINITY, col("F", DataCategory.FLOAT, false, 0))).isEqualTo("-Infinity");

        ColumnMeta tz = col("T", DataCategory.TIMESTAMP_TZ, false, 0);
        Instant instant = Instant.parse("2024-01-02T03:04:05.500Z");
        String canonicalInstant = DiffValueNormalizer.canonical(instant, tz);
        assertThat(canonicalInstant).isEqualTo("2024-01-02T03:04:05.5Z");
        assertThat(DiffValueNormalizer.canonical(OffsetDateTime.of(2024, 1, 2, 5, 4, 5, 500_000_000, ZoneOffset.ofHours(2)), tz))
                .isEqualTo(canonicalInstant);

        ColumnMeta ts = col("L", DataCategory.TIMESTAMP, false, 0);
        assertThat(DiffValueNormalizer.canonical(java.time.LocalDateTime.of(2024, 1, 2, 3, 4, 5, 500_000_000), ts))
                .isEqualTo("2024-01-02T03:04:05.5");
        assertThat(DiffValueNormalizer.canonical(java.time.LocalTime.of(3, 4, 0), col("TM", DataCategory.TIME, false, 0)))
                .isEqualTo("03:04:00");
        assertThat(DiffValueNormalizer.canonical(java.time.LocalDate.of(2024, 1, 2), col("D", DataCategory.DATE, false, 0)))
                .isEqualTo("2024-01-02");
        assertThat(DiffValueNormalizer.canonical(Boolean.TRUE, col("B", DataCategory.BOOLEAN, false, 0))).isEqualTo("true");
        byte[] bytes = {1, 2, 3};
        assertThat(DiffValueNormalizer.canonical(bytes, col("X", DataCategory.BINARY, false, 0)))
                .isEqualTo(Base64.getEncoder().encodeToString(bytes));
        assertThat(DiffValueNormalizer.canonical("  hi  ", col("S", DataCategory.TEXT, false, 0))).isEqualTo("  hi  ");
        assertThat(DiffValueNormalizer.canonical(null, dec)).isNull();
    }

    @Test
    void exactComparesCanonicalUntypedTextIncludingCrossType() {
        ColumnMeta num = col("N", DataCategory.INTEGER, false, 0);
        ColumnMeta text = col("S", DataCategory.TEXT, false, 0);
        DiffColumnRule rule = DiffColumnRule.mapped("N", "S");
        assertThat(DiffValueComparator.valuesEqual(1, num, "1", text, rule, false)).isTrue();
        assertThat(DiffValueComparator.valuesEqual(new BigDecimal("1.00"), num, "1", text, rule, false)).isTrue();
        assertThat(DiffValueComparator.valuesEqual(1, num, "1.00", text, rule, false)).isFalse();
        assertThat(DiffValueComparator.valuesEqual(1, num, " 1 ", text, rule, false)).isFalse();
        assertThat(DiffValueComparator.valuesEqual(null, num, null, text, rule, false)).isTrue();
        assertThat(DiffValueComparator.valuesEqual(null, num, " ", text, rule, false)).isFalse();
    }

    @Test
    void trimCaseBlankToNullAndNonTextUnaffected() {
        ColumnMeta text = col("S", DataCategory.TEXT, false, 0);
        ColumnMeta num = col("N", DataCategory.DECIMAL, false, 0);
        DiffColumnRule trim = DiffColumnRule.mapped("A", "B").withMode(DiffMatchMode.TRIM);
        assertThat(DiffValueComparator.valuesEqual(" x ", text, "x", text, trim, false)).isTrue();
        assertThat(DiffValueComparator.valuesEqual(" X ", text, "x", text, trim, false)).isFalse();
        DiffColumnRule caseInsensitive = DiffColumnRule.mapped("A", "B").withMode(DiffMatchMode.CASE_INSENSITIVE);
        assertThat(DiffValueComparator.valuesEqual(" X ", text, "x", text, caseInsensitive, false)).isFalse();
        assertThat(DiffValueComparator.valuesEqual("X", text, "x", text, caseInsensitive, false)).isTrue();
        DiffColumnRule both = DiffColumnRule.mapped("A", "B").withMode(DiffMatchMode.TRIM_CASE_INSENSITIVE)
                .withBlankEqualsNull(true);
        assertThat(DiffValueComparator.valuesEqual("  ", text, null, text, both, false)).isTrue();
        assertThat(DiffValueComparator.valuesEqual("\t", text, null, text, both, false)).isTrue();
        // Non-text values are not trimmed/case-folded.
        assertThat(DiffValueNormalizer.canonical(new BigDecimal("1.00"), num)).isEqualTo("1");
        assertThat(DiffValueComparator.valuesEqual(new BigDecimal("1.00"), num, new BigDecimal("1.0"), num, both, false))
                .isTrue();
    }

    @Test
    void numericToleranceBoundariesAndFallbacks() {
        ColumnMeta num = col("N", DataCategory.DECIMAL, false, 0);
        ColumnMeta text = col("S", DataCategory.TEXT, false, 0);
        DiffColumnRule rule = DiffColumnRule.mapped("A", "B").withMode(DiffMatchMode.NUMERIC_TOLERANCE)
                .withAbsoluteTolerance(new BigDecimal("1.0"))
                .withRelativeTolerance(new BigDecimal("0.1"));
        // |10-10.9| = 0.9 <= 1 + 1 = 2
        assertThat(DiffValueComparator.valuesEqual(10, num, 10.9, num, rule, false)).isTrue();
        // |10-12.1| = 2.1 > 1 + 1.21 = 2.21? tolerance rel*max=1.21 -> allowed 2.21 -> true
        assertThat(DiffValueComparator.valuesEqual(10, num, 12.1, num, rule, false)).isTrue();
        // |10-12.3| = 2.3 > 1 + 1.23 = 2.23
        assertThat(DiffValueComparator.valuesEqual(10, num, 12.3, num, rule, false)).isFalse();
        assertThat(DiffValueComparator.valuesEqual(" 1e3 ", text, new BigDecimal("1000"), num, rule, false)).isTrue();
        // Both zero tolerances means numeric equality.
        DiffColumnRule exactNumeric = DiffColumnRule.mapped("A", "B").withMode(DiffMatchMode.NUMERIC_TOLERANCE);
        assertThat(DiffValueComparator.valuesEqual(new BigDecimal("1.00"), num, 1, num, exactNumeric, false)).isTrue();
        assertThat(DiffValueComparator.valuesEqual(1, num, new BigDecimal("1.0001"), num, exactNumeric, false)).isFalse();
        // Non-numeric falls back to EXACT original comparison.
        assertThat(DiffValueComparator.valuesEqual("abc", text, "abc", text, rule, false)).isTrue();
        assertThat(DiffValueComparator.valuesEqual("abc", text, " abc ", text, rule, false)).isFalse();
        assertThat(DiffValueComparator.valuesEqual("abc", text, 1, num, rule, false)).isFalse();
        // NaN/Infinity only match themselves.
        assertThat(DiffValueComparator.valuesEqual(Double.NaN, col("F", DataCategory.FLOAT, false, 0),
                Double.NaN, col("F", DataCategory.FLOAT, false, 0), rule, false)).isTrue();
        assertThat(DiffValueComparator.valuesEqual(Double.NaN, col("F", DataCategory.FLOAT, false, 0),
                1.0, col("F", DataCategory.FLOAT, false, 0), rule, false)).isFalse();
        assertThat(DiffValueComparator.valuesEqual(Double.POSITIVE_INFINITY,
                col("F", DataCategory.FLOAT, false, 0), Double.NEGATIVE_INFINITY,
                col("F", DataCategory.FLOAT, false, 0), rule, false)).isFalse();
        // blank-to-NULL in tolerance mode.
        DiffColumnRule blank = rule.withBlankEqualsNull(true);
        assertThat(DiffValueComparator.valuesEqual("   ", text, null, text, blank, false)).isTrue();
    }

    @Test
    void keyEquivalenceToleranceKeysUseExactNumericAndNonNumericFallback() {
        ColumnMeta num = col("N", DataCategory.INTEGER, false, 0);
        ColumnMeta text = col("S", DataCategory.TEXT, false, 0);
        DiffColumnRule tol = DiffColumnRule.mapped("A", "B").withMode(DiffMatchMode.NUMERIC_TOLERANCE)
                .withAbsoluteTolerance(new BigDecimal("5"));
        assertThat(DiffValueComparator.keyToken(10, num, tol)).isEqualTo(DiffValueComparator.keyToken(10, num, tol));
        assertThat(DiffValueComparator.keyToken(10, num, tol)).isNotEqualTo(DiffValueComparator.keyToken(11, num, tol));
        assertThat(DiffValueComparator.keyToken("10.0", text, tol)).isEqualTo(DiffValueComparator.keyToken(10, num, tol));
        assertThat(DiffValueComparator.keyToken("abc", text, tol)).isEqualTo(DiffValueComparator.keyToken("abc", text, tol));
        DiffColumnRule exact = DiffColumnRule.mapped("A", "B");
        assertThat(DiffValueComparator.keyToken(" x ", text, exact)).isEqualTo(" x ");
        DiffColumnRule trim = DiffColumnRule.mapped("A", "B").withMode(DiffMatchMode.TRIM).withBlankEqualsNull(true);
        assertThat(DiffValueComparator.keyToken(" x ", text, trim)).isEqualTo("x");
        assertThat(DiffValueComparator.keyToken("  ", text, trim)).isNull();
    }

    @Test
    void keyEncodingIsUnambiguousAndSortIsBytewiseWithNullFirst() {
        assertThat(DiffKeyCodec.encode(List.of("a;b", "c"))).isNotEqualTo(DiffKeyCodec.encode(List.of("a", ";bc")));
        assertThat(DiffKeyCodec.decode(DiffKeyCodec.encode(List.of("a;b", "c")))).containsExactly("a;b", "c");
        java.util.List<String> withNull = new java.util.ArrayList<>();
        withNull.add(null);
        withNull.add("x:y;N;");
        assertThat(DiffKeyCodec.decode(DiffKeyCodec.encode(withNull))).containsExactly(null, "x:y;N;");
        assertThat(DiffKeyCodec.sortComponent(null)).isEqualTo("0");
        assertThat(DiffKeyCodec.sortComponent("")).isEqualTo("1");
        // UTF-8 bytewise order: 'A' (41) < 'a' (61) < 'é' (c3 a9) < '😀' (f0...)
        assertThat(DiffKeyCodec.sortComponent("A")).isLessThan(DiffKeyCodec.sortComponent("a"));
        assertThat(DiffKeyCodec.sortComponent("a")).isLessThan(DiffKeyCodec.sortComponent("é"));
        assertThat(DiffKeyCodec.sortComponent("é")).isLessThan(DiffKeyCodec.sortComponent("😀"));
        assertThat(DiffKeyCodec.sortComponent(null)).isLessThan(DiffKeyCodec.sortComponent(""));
    }

    @Test
    void matcherAutoPairsCaseInsensitivelyPreselectsKeysAndLoadsSavedWithDrift() {
        TableMeta a = meta(col("ID", DataCategory.INTEGER, true, 1), col("Name", DataCategory.TEXT, false, 0),
                col("OnlyA", DataCategory.TEXT, false, 0));
        TableMeta b = meta(col("id", DataCategory.INTEGER, true, 1), col("NAME", DataCategory.TEXT, false, 0),
                col("OnlyB", DataCategory.TEXT, false, 0));
        List<DiffColumnRule> rules = DiffColumnMatcher.autoMatch(a, b);
        assertThat(rules).extracting(DiffColumnRule::columnA, DiffColumnRule::columnB).containsExactly(
                org.assertj.core.groups.Tuple.tuple("ID", "id"),
                org.assertj.core.groups.Tuple.tuple("Name", "NAME"),
                org.assertj.core.groups.Tuple.tuple("OnlyA", null),
                org.assertj.core.groups.Tuple.tuple(null, "OnlyB"));
        List<DiffColumnRule> keys = DiffColumnMatcher.preselectKeys(a, b, rules);
        assertThat(keys.get(0).key()).isTrue();
        assertThat(keys.stream().filter(DiffColumnRule::key)).hasSize(1);

        // Different PK sets -> no preselect.
        TableMeta bOtherPk = meta(col("id", DataCategory.INTEGER, false, 0), col("NAME", DataCategory.TEXT, false, 0));
        List<DiffColumnRule> otherRules = DiffColumnMatcher.preselectKeys(a, bOtherPk,
                DiffColumnMatcher.autoMatch(a, bOtherPk));
        assertThat(otherRules.stream().noneMatch(DiffColumnRule::key)).isTrue();

        DiffConfig saved = new DiffConfig(DiffSource.table(new TableRef("PUBLIC", "A")),
                DiffSource.table(new TableRef("PUBLIC", "B")),
                List.of(DiffColumnRule.mapped("ID", "id").withKey(true),
                        DiffColumnRule.mapped("Name", "NAME"),
                        DiffColumnRule.unmatchedA("GoneA")),
                DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION);
        TableMeta aWithNew = meta(col("ID", DataCategory.INTEGER, true, 1), col("Name", DataCategory.TEXT, false, 0),
                col("NewA", DataCategory.TEXT, false, 0));
        TableMeta bWithNew = meta(col("id", DataCategory.INTEGER, true, 1), col("NAME", DataCategory.TEXT, false, 0),
                col("NewB", DataCategory.TEXT, false, 0));
        DiffConfig loaded = DiffColumnMatcher.loadDefinition(saved, aWithNew, bWithNew);
        assertThat(loaded.rules()).extracting(DiffColumnRule::columnA, DiffColumnRule::columnB).containsExactly(
                org.assertj.core.groups.Tuple.tuple("ID", "id"),
                org.assertj.core.groups.Tuple.tuple("Name", "NAME"),
                org.assertj.core.groups.Tuple.tuple("GoneA", null),
                org.assertj.core.groups.Tuple.tuple("NewA", null),
                org.assertj.core.groups.Tuple.tuple(null, "NewB"));
        assertThat(loaded.rules()).filteredOn(DiffColumnRule::newColumn)
                .extracting(DiffColumnRule::columnA, DiffColumnRule::columnB)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("NewA", null),
                        org.assertj.core.groups.Tuple.tuple(null, "NewB"));
        assertThat(DiffColumnMatcher.hasUnresolved(aWithNew, bWithNew, loaded.rules())).isTrue();
    }

    @Test
    void validatorRejectsBadCombinationsAndCanonicalizesRules() {
        DiffSource a = DiffSource.table(new TableRef("PUBLIC", "A"));
        DiffSource b = DiffSource.table(new TableRef("PUBLIC", "B"));
        DiffConfig valid = new DiffConfig(a, b, List.of(DiffColumnRule.mapped("ID", "ID").withKey(true)),
                DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION);
        assertThat(DiffConfigValidator.normalize(valid).rules().get(0).key()).isTrue();

        // exact forces blankEqualsNull false (not rejected)
        assertThat(DiffConfigValidator.normalize(new DiffConfig(a, b,
                List.of(new DiffColumnRule("ID", "ID", false, false, false, DiffMatchMode.EXACT,
                        BigDecimal.ZERO, BigDecimal.ZERO, true, false)),
                DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION)).rules().get(0).blankEqualsNull()).isFalse();

        // conflicting flags constructed directly
        DiffColumnRule conflicting = new DiffColumnRule("A", "B", true, true, false, DiffMatchMode.EXACT,
                BigDecimal.ZERO, BigDecimal.ZERO, false, false);
        assertThatThrownBy(() -> DiffConfigValidator.normalize(new DiffConfig(a, b, List.of(conflicting),
                DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION)))
                .isInstanceOf(DiffConfigValidator.DiffValidationException.class);

        DiffColumnRule keyUnimportant = new DiffColumnRule("A", "B", false, true, true, DiffMatchMode.EXACT,
                BigDecimal.ZERO, BigDecimal.ZERO, false, false);
        assertThatThrownBy(() -> DiffConfigValidator.normalize(new DiffConfig(a, b, List.of(keyUnimportant),
                DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION)))
                .isInstanceOf(DiffConfigValidator.DiffValidationException.class);

        DiffColumnRule numericKey = new DiffColumnRule("A", "B", false, false, true, DiffMatchMode.NUMERIC_TOLERANCE,
                BigDecimal.ZERO, BigDecimal.ZERO, false, false);
        assertThatThrownBy(() -> DiffConfigValidator.normalize(new DiffConfig(a, b, List.of(numericKey),
                DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION)))
                .isInstanceOf(DiffConfigValidator.DiffValidationException.class);

        DiffColumnRule nonTol = new DiffColumnRule("A", "B", false, false, false, DiffMatchMode.TRIM,
                new BigDecimal("1"), BigDecimal.ZERO, false, false);
        assertThatThrownBy(() -> DiffConfigValidator.normalize(new DiffConfig(a, b, List.of(nonTol),
                DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION)))
                .isInstanceOf(DiffConfigValidator.DiffValidationException.class);

        DiffColumnRule negTol = new DiffColumnRule("A", "B", false, false, false, DiffMatchMode.NUMERIC_TOLERANCE,
                new BigDecimal("-1"), BigDecimal.ZERO, false, false);
        assertThatThrownBy(() -> DiffConfigValidator.normalize(new DiffConfig(a, b, List.of(negTol),
                DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION)))
                .isInstanceOf(DiffConfigValidator.DiffValidationException.class);

        DiffColumnRule matchedA = DiffColumnRule.mapped("A", "B");
        DiffColumnRule duplicateB = DiffColumnRule.mapped("C", "B");
        assertThatThrownBy(() -> DiffConfigValidator.normalize(new DiffConfig(a, b, List.of(matchedA, duplicateB),
                DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION)))
                .isInstanceOf(DiffConfigValidator.DiffValidationException.class);

        DiffColumnRule unmatchedKey = new DiffColumnRule("A", null, false, false, true, DiffMatchMode.EXACT,
                BigDecimal.ZERO, BigDecimal.ZERO, false, false);
        assertThatThrownBy(() -> DiffConfigValidator.normalize(new DiffConfig(a, b, List.of(unmatchedKey),
                DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION)))
                .isInstanceOf(DiffConfigValidator.DiffValidationException.class);

        assertThatThrownBy(() -> DiffConfigValidator.normalize(new DiffConfig(a, b, List.of(
                DiffColumnRule.mapped("A", "B").withIgnored(true)),
                DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION)))
                .isInstanceOf(DiffConfigValidator.DiffValidationException.class);

        // Unmatched rule canonicalizes mode/tolerance/blank.
        DiffColumnRule unmatched = new DiffColumnRule("A", null, false, false, false, DiffMatchMode.NUMERIC_TOLERANCE,
                new BigDecimal("2"), new BigDecimal("1"), true, false);
        DiffColumnRule normalized = DiffConfigValidator.normalize(new DiffConfig(a, b,
                List.of(DiffColumnRule.mapped("X", "X"), unmatched),
                DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION)).rules().get(1);
        assertThat(normalized.mode()).isEqualTo(DiffMatchMode.EXACT);
        assertThat(normalized.effectiveAbsoluteTolerance()).isEqualByComparingTo("0");
        assertThat(normalized.blankEqualsNull()).isFalse();

        assertThatThrownBy(() -> DiffConfigValidator.normalize(new DiffConfig(a, b,
                List.of(DiffColumnRule.mapped("A", "B")), DiffKeyResolution.REQUIRE_UNIQUE, 99)))
                .isInstanceOf(DiffConfigValidator.DiffValidationException.class)
                .hasMessageContaining("newer");
    }

    @Test
    void remapBColumnStealsAndCanonicalizesPreviousRule() {
        List<DiffColumnRule> rules = List.of(
                DiffColumnRule.mapped("A1", "B1").withKey(true),
                DiffColumnRule.mapped("A2", "B2"),
                DiffColumnRule.unmatchedB("B3"));
        List<DiffColumnRule> remapped = DiffConfigValidator.remapBColumn(rules, 1, "B1");
        assertThat(remapped).hasSize(3);
        assertThat(remapped.get(0).columnA()).isEqualTo("A1");
        assertThat(remapped.get(0).columnB()).isNull();
        assertThat(remapped.get(0).key()).isFalse();
        assertThat(remapped.get(0).mode()).isEqualTo(DiffMatchMode.EXACT);
        assertThat(remapped.get(1).columnB()).isEqualTo("B1");

        // Stealing from a B-only row removes it.
        List<DiffColumnRule> removed = DiffConfigValidator.remapBColumn(rules, 0, "B3");
        assertThat(removed).extracting(DiffColumnRule::columnA, DiffColumnRule::columnB).containsExactly(
                org.assertj.core.groups.Tuple.tuple("A1", "B3"),
                org.assertj.core.groups.Tuple.tuple("A2", "B2"));
        // Clearing B makes A-only and loses key.
        List<DiffColumnRule> cleared = DiffConfigValidator.remapBColumn(rules, 0, null);
        assertThat(cleared.get(0).columnA()).isEqualTo("A1");
        assertThat(cleared.get(0).columnB()).isNull();
        assertThat(cleared.get(0).key()).isFalse();
    }

    @Test
    void configJsonRoundTripAndNewerVersionRejected() {
        DiffConfig config = new DiffConfig(
                new DiffSource(new TableRef("PUBLIC", "A"), "ViewA"),
                new DiffSource(new TableRef("PUBLIC", "B"), null),
                List.of(DiffColumnRule.mapped("ID", "ID").withKey(true),
                        DiffColumnRule.mapped("N", "M").withMode(DiffMatchMode.NUMERIC_TOLERANCE)
                                .withAbsoluteTolerance(new BigDecimal("0.5"))
                                .withRelativeTolerance(new BigDecimal("0.1"))
                                .withBlankEqualsNull(true),
                        DiffColumnRule.unmatchedB("EXTRA")),
                DiffKeyResolution.PAIR_DUPLICATES_BY_ORDER, DiffConfig.CURRENT_VERSION);
        String json = DiffConfig.Json.toJson(config);
        DiffConfig parsed = DiffConfig.Json.fromJson(json);
        assertThat(parsed.sourceA()).isEqualTo(config.sourceA());
        assertThat(parsed.sourceB()).isEqualTo(config.sourceB());
        assertThat(parsed.keyResolution()).isEqualTo(config.keyResolution());
        assertThat(parsed.rules()).hasSize(3);
        assertThat(parsed.rules().get(1).mode()).isEqualTo(DiffMatchMode.NUMERIC_TOLERANCE);
        assertThat(parsed.rules().get(1).effectiveAbsoluteTolerance()).isEqualByComparingTo("0.5");
        assertThat(parsed.rules().get(1).blankEqualsNull()).isTrue();
        assertThat(parsed.sameStructure(config)).isTrue();
        assertThatThrownBy(() -> DiffConfig.Json.fromJson("{\"version\":99,\"sourceA\":{\"schema\":\"PUBLIC\",\"table\":\"A\"},"
                + "\"sourceB\":{\"schema\":\"PUBLIC\",\"table\":\"B\"},\"rules\":[]}"))
                .hasMessageContaining("newer");
    }
}
