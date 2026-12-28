package gy.gov.moh.nphrl.labplatform.qc.internal;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * A QC rule broken by a reading ({@code qc_measurement.violations}, {@code text[]} of the codes below): Westgard
 * rules for numeric controls, a kit control mismatch for categorical ones, a reading outside its kit limit for limit
 * ones. The allowed codes per control type are enforced by {@code qc_measurement_violations_check} (V5, V31).
 */
public enum QcViolation {
    RULE_1_2S("1-2s", ControlType.NUMERIC),
    RULE_1_3S("1-3s", ControlType.NUMERIC),
    RULE_2_2S("2-2s", ControlType.NUMERIC),
    RULE_R_4S("R-4s", ControlType.NUMERIC),
    RULE_4_1S("4-1s", ControlType.NUMERIC),
    RULE_10X("10x", ControlType.NUMERIC),
    KIT_CONTROL_MISMATCH("KIT_CONTROL_MISMATCH", ControlType.CATEGORICAL),
    /** A limit control's value is on or beyond its fixed kit limit (D107); a reject rule. */
    KIT_LIMIT("KIT_LIMIT", ControlType.LIMIT);

    private final String code;
    private final ControlType controlType;

    QcViolation(String code, ControlType controlType) {
        this.code = code;
        this.controlType = controlType;
    }

    /** The stored and displayed code, e.g. {@code 1-3s}. */
    public String code() {
        return code;
    }

    /** The control type this violation can occur on. */
    public ControlType controlType() {
        return controlType;
    }

    public static QcViolation fromCode(String code) {
        return Arrays.stream(values())
                .filter(violation -> violation.code.equals(code))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown QC violation code: " + code));
    }

    static String[] toColumn(Set<QcViolation> violations) {
        return violations.stream().sorted().map(QcViolation::code).toArray(String[]::new);
    }

    static Set<QcViolation> fromColumn(String[] column) {
        EnumSet<QcViolation> violations = EnumSet.noneOf(QcViolation.class);
        if (column != null) {
            Arrays.stream(column).map(QcViolation::fromCode).forEach(violations::add);
        }
        return Collections.unmodifiableSet(violations);
    }
}
