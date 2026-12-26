package gy.gov.moh.nphrl.labplatform.audit.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/**
 * One row of the audit log page (plan S3.5, D55): metadata only. Deliberately no {@code diff}, no values, no entity id
 * and no event id: nothing that could lead to a patient, a patient code or an accession number. The page's cursors carry
 * the audit row's own id: a key generated for the audit row (a UUIDv7, random apart from its time), not the entity id
 * or the event id, and accepted by no endpoint (M1-U5 privacy review, note 1).
 *
 * <p><b>Who acted</b> (main-application plan M3.7a, erratum F3): {@code actorKind} states one of three kinds, so a bare
 * null never stands for two things. {@link ActorKind#USER}: a named login, in {@code actor}. {@link ActorKind#WITHHELD}:
 * a user whose login is not shown to this reader (a user granted only in sealed departments, M3.7); {@code actor} is
 * null and nothing else names the user, not even by id. {@link ActorKind#SYSTEM}: no user acted; {@code actor} is null,
 * and the source is told by the row's action and entity type (for example {@code SEED_LOADED}, {@code SEED_BATCH}).
 *
 * @param actor the actor's role login; null unless {@code actorKind} is {@link ActorKind#USER}
 * @param actorKind who acted: a named user, a user not shown to this reader, or no user
 * @param department the department the action concerned; null for actions outside a department
 */
@Schema(
        name = "AuditEvent",
        description = "One audited action: when, who (role login), what and where. Metadata only, never the changed"
                + " values",
        requiredProperties = {"occurredAt", "actor", "actorKind", "action", "entityType", "department"})
record AuditEventResponse(
        @Schema(description = "When the action happened (UTC)")
        Instant occurredAt,

        @Schema(
                types = {"string", "null"},
                description = "Role login of the user who acted, e.g. haemchem.entry; null unless actorKind is USER")
        String actor,

        @Schema(
                description = "Who acted: USER (a named login, in actor), WITHHELD (a user whose login is not shown to"
                        + " this reader; actor is null) or SYSTEM (no user acted; actor is null)")
        ActorKind actorKind,

        @Schema(description = "What happened, e.g. RESULT_RECORDED", example = "RESULT_RECORDED")
        String action,

        @Schema(description = "Kind of record affected, e.g. RESULT or SAMPLE", example = "RESULT")
        String entityType,

        @Schema(
                types = {"object", "null"},
                description = "The department the action concerned; null for actions outside a department")
        Department department) {

    /** Who acted, as stated to the reader (M3.7a). */
    enum ActorKind {
        /** A named user: the login is in {@code actor}. */
        USER,
        /** A user whose login is not shown to this reader; {@code actor} is null. */
        WITHHELD,
        /** No user acted (seed, jobs, start-up work); {@code actor} is null. */
        SYSTEM
    }

    /**
     * The row's actor, from its {@code actor_id} and the logins the reader may see: no {@code actor_id} is
     * {@link ActorKind#SYSTEM}; an {@code actor_id} whose login is withheld is {@link ActorKind#WITHHELD}, with no login;
     * otherwise {@link ActorKind#USER} with the login.
     *
     * @param actorIdSet whether the audit row names a user
     * @param login the login the reader may see, or null when withheld (or for no user)
     */
    static Actor actorOf(boolean actorIdSet, String login) {
        if (!actorIdSet) {
            return new Actor(null, ActorKind.SYSTEM);
        }
        return login == null ? new Actor(null, ActorKind.WITHHELD) : new Actor(login, ActorKind.USER);
    }

    /** A row's actor as shown: the login (USER only) and the kind. */
    record Actor(String login, ActorKind kind) {}

    /** A department by code and display name. */
    @Schema(
            name = "AuditEventDepartment",
            requiredProperties = {"code", "name"})
    record Department(
            @Schema(description = "Department code, e.g. haem-chem")
            String code,

            @Schema(description = "Display name") String name) {}
}
