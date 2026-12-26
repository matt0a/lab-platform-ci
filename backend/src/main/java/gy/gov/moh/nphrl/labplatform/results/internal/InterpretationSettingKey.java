package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.results.internal.InterpretationSetting.Origin;
import gy.gov.moh.nphrl.labplatform.results.internal.InterpretationSetting.Standard;
import java.time.LocalDate;
import java.util.Objects;

/**
 * The unique key of an interpretation setting within its department ({@code interpretation_setting_key}, nulls not
 * distinct): what was stated, field by field. The texts pass {@link InterpretationText} when the key is made.
 *
 * @param standard {@code CLSI}, {@code EUCAST} or {@code NOT_STATED}
 * @param guidelineText the guideline as stated, or null
 * @param parameterSetName an instrument's parameter set, or null
 * @param parameterSetModifiedOn the parameter set's date, or null
 * @param softwareVersion an instrument's software version, or null
 * @param origin where the statement came from
 */
record InterpretationSettingKey(
        Standard standard,
        String guidelineText,
        String parameterSetName,
        LocalDate parameterSetModifiedOn,
        String softwareVersion,
        Origin origin) {

    InterpretationSettingKey {
        Objects.requireNonNull(standard, "standard");
        Objects.requireNonNull(origin, "origin");
        InterpretationText.checked("guideline", guidelineText, InterpretationText.GUIDELINE_MAX);
        InterpretationText.checked("parameter set name", parameterSetName, InterpretationText.PARAMETER_SET_NAME_MAX);
        InterpretationText.checked("software version", softwareVersion, InterpretationText.SOFTWARE_VERSION_MAX);
    }

    /**
     * The setting of a form version's breakpoint statement ({@code x-breakpoints}), origin {@code FORM_STATEMENT}: the
     * statement as stated, with the standard it names at its start ({@code CLSI} or {@code EUCAST}, followed by a space
     * or nothing); any other statement is kept as stated under {@code NOT_STATED}, and a version without a statement
     * gives {@code NOT_STATED} with no text. Nothing else is read into the text.
     */
    static InterpretationSettingKey formStatement(String statement) {
        return new InterpretationSettingKey(
                standardNamedBy(statement), statement, null, null, null, Origin.FORM_STATEMENT);
    }

    private static Standard standardNamedBy(String statement) {
        if (statement == null) {
            return Standard.NOT_STATED;
        }
        for (Standard standard : new Standard[] {Standard.CLSI, Standard.EUCAST}) {
            String name = standard.name();
            if (statement.equals(name) || statement.startsWith(name + " ")) {
                return standard;
            }
        }
        return Standard.NOT_STATED;
    }
}
