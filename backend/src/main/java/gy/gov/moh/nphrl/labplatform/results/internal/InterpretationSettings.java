package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Vocabulary;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Resolves the interpretation setting of a form version (main-application plan, stage 7, step M7.1, design choice
 * (b)), on the {@code results} side: {@code results} already depends on {@code config}, so the config loader never
 * calls this (that would close a cycle; {@code ModularityTests}). The version's breakpoint statement
 * ({@code x-breakpoints}) is read through {@code config}'s public {@link IsolateVocabularies}; the setting with that
 * statement, origin {@code FORM_STATEMENT}, is then found or written once by {@link InterpretationSettingsJdbc}
 * ({@link InterpretationSettingKey#formStatement}). No key is added to the department file.
 *
 * <p>Called in the result save's transaction by a scope holding {@code RESULT_ENTER} in the department (checked here
 * first, and again by the JDBC class before any SQL). The seed does not call it: it finds its setting by SQL on the
 * unique key (step M7.3).
 */
@Component
class InterpretationSettings {

    private final IsolateVocabularies vocabularies;
    private final InterpretationSettingsJdbc settings;
    private final Clock clock = Clock.systemUTC();

    InterpretationSettings(IsolateVocabularies vocabularies, InterpretationSettingsJdbc settings) {
        this.vocabularies = vocabularies;
        this.settings = settings;
    }

    /**
     * The id of the setting stated by the form version {@code formSchemaId} of a test with isolates in
     * {@code departmentId}: Microbiology's culture v3 gives the row migration A1 wrote ({@code CLSI}, "CLSI M100, 36th
     * edition", {@code FORM_STATEMENT}).
     *
     * @throws org.springframework.security.access.AccessDeniedException without {@code RESULT_ENTER} in the department
     * @throws IllegalArgumentException if the form version is not a stored version of a test with isolates in the
     *     department
     * @throws org.springframework.transaction.IllegalTransactionStateException outside a transaction
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID forFormVersion(UUID departmentId, UUID formSchemaId) {
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(formSchemaId, "formSchemaId");
        AccessContextHolder.requireDepartment(departmentId, Permission.RESULT_ENTER);
        Vocabulary version = vocabularies.forDepartment(departmentId).stream()
                .map(test -> test.versions().get(formSchemaId))
                .filter(Objects::nonNull)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "The form version is not a version of a test with isolates in this department."));
        InterpretationSettingKey key = InterpretationSettingKey.formStatement(
                version.antibioticPanels().breakpoints());
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        return settings.resolve(departmentId, key, now);
    }
}
