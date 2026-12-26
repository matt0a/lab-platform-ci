package gy.gov.moh.nphrl.labplatform.audit.internal;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * The kinds of audit row (main-application plan, section 5d; built in step M4.5, used by the audit page's category
 * filter in M4.18). Every {@link AuditAction} is in exactly one category; {@code AuditCategoryTest} fails otherwise,
 * and fails when the {@link #READ} actions differ from the rows of the table {@code audit_read_action} (the purge
 * function's {@code READ} floor). So a step on any track that adds an action places it here in the same commit, and a
 * read action also needs its {@code INSERT} into {@code audit_read_action} in a reviewed migration.
 */
enum AuditCategory {
    /** A change to a record: registrations, results, QC readings and reviews, acknowledgements, file loads. */
    CHANGE(
            AuditAction.SAMPLE_REGISTERED,
            AuditAction.RESULT_RECORDED,
            AuditAction.QC_MEASUREMENT_RECORDED,
            AuditAction.QC_RUN_REJECT_RULES_ADDED,
            AuditAction.QC_RUN_REOPENED,
            AuditAction.QC_RUN_REJECTION_CLEARED,
            AuditAction.QC_CORRECTIVE_ACTION_RECORDED,
            AuditAction.NOTIFICATION_ACKNOWLEDGED,
            // Main-application plan 5c (j), S5.10h: an upload recorded as a load is a change (a refused file included).
            AuditAction.IMPORT_BATCH_STAGED),
    /** A patient-level read: exactly the actions of {@code audit_read_action}. */
    READ(
            AuditAction.SAMPLE_VIEWED,
            AuditAction.SAMPLE_LOOKED_UP,
            AuditAction.RESULTS_LISTED,
            AuditAction.RESULT_VIEWED),
    /** A file that left the platform. */
    EXPORT(AuditAction.EXPORT_CREATED),
    /**
     * Done by the system, not by a person: the audit log's purges, the retention purges (M4.16a), and the reference
     * releases loaded at start-up (stage 6, M6.1); later also the sweeps of other stages.
     */
    SYSTEM(AuditAction.AUDIT_PURGED, AuditAction.RETENTION_PURGED, AuditAction.REFERENCE_RELEASE_LOADED),
    /**
     * Signing in and out, sessions (stage M3's actions): from M3.10 a session's start and end, whoever ended it (the
     * reaper's end is a system event, but its row is about a person's session, so it is kept with the access rows), and
     * from M3.11b a refused sign-in of a known account.
     */
    ACCESS(AuditAction.SIGNED_IN, AuditAction.SIGNED_OUT, AuditAction.SIGN_IN_REFUSED),
    /** Administration of users and roles (stage M3's actions; empty until they arrive). */
    ADMINISTRATION;

    private final Set<AuditAction> actions;

    AuditCategory(AuditAction... actions) {
        EnumSet<AuditAction> set = EnumSet.noneOf(AuditAction.class);
        set.addAll(Arrays.asList(actions));
        this.actions = Collections.unmodifiableSet(set);
    }

    /** This category's actions. */
    Set<AuditAction> actions() {
        return actions;
    }

    /**
     * The category of {@code action}.
     *
     * @throws IllegalStateException if no category, or more than one, lists it
     */
    static AuditCategory of(AuditAction action) {
        AuditCategory found = null;
        for (AuditCategory category : values()) {
            if (category.actions.contains(action)) {
                if (found != null) {
                    throw new IllegalStateException(action + " is in more than one audit category");
                }
                found = category;
            }
        }
        if (found == null) {
            throw new IllegalStateException(action + " is in no audit category");
        }
        return found;
    }
}
