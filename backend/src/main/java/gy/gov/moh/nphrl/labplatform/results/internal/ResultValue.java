package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.results.ResultFlag;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The typed value columns of a result or result component: at least one of {@code numeric}, {@code text} and
 * {@code interpretation}, plus abnormal flags. Validated with the same rules as the database CHECKs.
 *
 * @param numeric value of a numeric test, in the test's unit
 * @param text free-text or semi-quantitative value (max 500 characters), e.g. an RPR titre
 * @param interpretation coded interpretation, e.g. {@code POS}
 * @param flags abnormal flags (empty when within range or not applicable)
 */
public record ResultValue(BigDecimal numeric, String text, String interpretation, Set<ResultFlag> flags) {

    static final Pattern INTERPRETATION_CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,31}");
    static final int MAX_TEXT_LENGTH = 500;

    public ResultValue {
        if (numeric == null && text == null && interpretation == null) {
            throw new IllegalArgumentException("a result needs a numeric value, a text value or an interpretation");
        }
        if (text != null && text.length() > MAX_TEXT_LENGTH) {
            throw new IllegalArgumentException("text value must be at most 500 characters");
        }
        if (interpretation != null
                && !INTERPRETATION_CODE.matcher(interpretation).matches()) {
            throw new IllegalArgumentException("interpretation must be an upper-case code such as POS");
        }
        flags = Set.copyOf(Objects.requireNonNull(flags, "flags"));
    }

    /** A numeric result, e.g. glucose 5.4 mmol/L, with its flags. */
    public static ResultValue numeric(BigDecimal value, Set<ResultFlag> flags) {
        return new ResultValue(Objects.requireNonNull(value, "value"), null, null, flags);
    }

    /** A qualitative result, e.g. Dengue NS1 {@code POS}. */
    public static ResultValue qualitative(String interpretation) {
        return new ResultValue(null, null, Objects.requireNonNull(interpretation, "interpretation"), Set.of());
    }
}
