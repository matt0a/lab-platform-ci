package gy.gov.moh.nphrl.labplatform.privacy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The setting {@code labplatform.privacy.hide-for-record-readers} (plan R0, D240): off, a record reader sees exact
 * values; on, the same inputs come back hidden, in the same types with the same JSON fields. A figures-only reader sees
 * them hidden either way.
 */
class HideForRecordReadersTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final SmallCounts exactForRecordReaders = new SmallCounts(new PrivacyProperties(5, false));

    private final SmallCounts hiddenForEverybody = new SmallCounts(new PrivacyProperties(5, true));

    /** One of each shown type from the same small inputs: a count of 3, 3 of 40, a median of 4 values, 3 against 2. */
    private static List<Object> sameInputs(SmallCounts engine, Audience audience) {
        ShownCount three = engine.count(3, 5, audience);
        return List.of(
                three,
                engine.rate(3, 40, 5, audience),
                engine.measure(252.0, 4, 5, audience),
                engine.change(three, engine.count(2, 5, audience)));
    }

    @Test
    void withTheSettingOffARecordReaderSeesExactValues() {
        List<Object> shown = sameInputs(exactForRecordReaders, Audience.RECORD_READER);

        ShownCount count = (ShownCount) shown.get(0);
        ShownRate rate = (ShownRate) shown.get(1);
        ShownMeasure measure = (ShownMeasure) shown.get(2);
        ShownChange change = (ShownChange) shown.get(3);
        assertThat(count.isHidden()).isFalse();
        assertThat(count.value()).isEqualTo(3L);
        assertThat(rate.isHidden()).isFalse();
        assertThat(rate.rate()).isEqualTo(3 / 40.0);
        assertThat(measure.isHidden()).isFalse();
        assertThat(measure.value()).isEqualTo(252.0);
        assertThat(change.isHidden()).isFalse();
        assertThat(change).hasToString("up from 2");
    }

    @Test
    void withTheSettingOnARecordReaderSeesTheSameInputsHidden() {
        List<Object> shown = sameInputs(hiddenForEverybody, Audience.RECORD_READER);

        assertThat(shown)
                .allSatisfy(value -> assertThat(isHidden(value))
                        .as(value.getClass().getSimpleName())
                        .isTrue());
        assertThat(shown).isEqualTo(sameInputs(exactForRecordReaders, Audience.FIGURES_ONLY));
    }

    @Test
    void aFiguresOnlyReaderSeesThemHiddenEitherWay() {
        assertThat(sameInputs(exactForRecordReaders, Audience.FIGURES_ONLY))
                .allSatisfy(value -> assertThat(isHidden(value)).isTrue())
                .isEqualTo(sameInputs(hiddenForEverybody, Audience.FIGURES_ONLY));
    }

    @Test
    void theTypesAndJsonFieldsAreTheSameEitherWay() {
        List<Object> exact = sameInputs(exactForRecordReaders, Audience.RECORD_READER);
        List<Object> hidden = sameInputs(hiddenForEverybody, Audience.RECORD_READER);

        for (int index = 0; index < exact.size(); index++) {
            assertThat(hidden.get(index)).isExactlyInstanceOf(exact.get(index).getClass());
            assertThat(fieldNames(JSON.valueToTree(hidden.get(index))))
                    .isEqualTo(fieldNames(JSON.valueToTree(exact.get(index))));
        }
        // The shapes themselves (R11): a count, a rate with its two counts, a measure with its n, a change.
        assertThat(fieldNames(JSON.valueToTree(exact.get(0)))).containsExactly("fewerThan", "hidden", "value");
        assertThat(fieldNames(JSON.valueToTree(exact.get(1))))
                .containsExactly(
                        "denominator",
                        "denominator.fewerThan",
                        "denominator.hidden",
                        "denominator.value",
                        "fewerThan",
                        "hidden",
                        "lowConfidence",
                        "lower",
                        "numerator",
                        "numerator.fewerThan",
                        "numerator.hidden",
                        "numerator.value",
                        "rate",
                        "tooFew",
                        "upper");
        assertThat(fieldNames(JSON.valueToTree(exact.get(2))))
                .containsExactly(
                        "fewerThan", "hidden", "lowConfidence", "n", "n.fewerThan", "n.hidden", "n.value", "value");
        assertThat(fieldNames(JSON.valueToTree(exact.get(3))))
                .containsExactly("amount", "basis", "direction", "fewerThan", "hidden");
        // A hidden count's JSON exactly as R11 writes it.
        assertThat(JSON.writeValueAsString(hidden.get(0)))
                .isEqualTo("{\"value\":null,\"hidden\":true,\"fewerThan\":5}");
        assertThat(JSON.writeValueAsString(exact.get(0)))
                .isEqualTo("{\"value\":3,\"hidden\":false,\"fewerThan\":null}");
    }

    private static boolean isHidden(Object value) {
        return switch (value) {
            case ShownCount count -> count.isHidden();
            case ShownRate rate -> rate.isHidden();
            case ShownMeasure measure -> measure.isHidden();
            case ShownChange change -> change.isHidden();
            default -> throw new IllegalArgumentException("not a shown value");
        };
    }

    /** Every field name, nested ones as {@code parent.child}. */
    private static Set<String> fieldNames(JsonNode node) {
        Set<String> names = new TreeSet<>();
        collect("", node, names);
        return names;
    }

    private static void collect(String prefix, JsonNode node, Set<String> names) {
        for (String name : node.propertyNames()) {
            names.add(prefix + name);
            JsonNode child = node.get(name);
            if (child.isObject()) {
                collect(prefix + name + ".", child, names);
            }
        }
    }
}
