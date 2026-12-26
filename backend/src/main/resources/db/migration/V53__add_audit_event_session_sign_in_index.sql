-- Migration add_audit_event_session_sign_in_index (unit M3-U4, review round 1, privacy finding 1; decision D329): an
-- index for the audit page's withheld-session condition. The version number in this file's name is provisional and is
-- settled at the merge (Amendment 27 (b)); refer to this migration by its description.
--
-- The eight audit page queries without a department filter leave out the session reaper's end (a USER_SESSION
-- SIGNED_OUT row with no actor and no department) of a session whose SIGNED_IN row names a user withheld from the
-- reader (AuditEventRepository, decision D329). PostgreSQL evaluates that NOT EXISTS either per candidate row or, on the
-- unfiltered page and its count, once per query as a hashed subplan that collects the entity ids of the withheld users'
-- sign-ins. Without this index the hashed form read every USER_SESSION row ever written (narrowed by entity_type only,
-- through audit_event_entity_idx), on every such request, for every reader, also with nothing withheld: a cost that
-- grows with the years of sign-ins kept. With it, the subplan reads only the withheld users' sign-in rows (actor_id =
-- ANY(:withheld)), and nothing when only the sentinel is withheld. Partial: only SIGNED_IN rows of USER_SESSION, the
-- one kind the condition looks up, so the index stays small beside the log. Ids only (actor_id, entity_id).
--
-- audit_event is append-only (class A, migration make_audit_event_append_only): its triggers refuse UPDATE, DELETE and
-- TRUNCATE of rows, not DDL; an index is the owner's DDL, run here as the migration account, and changes no grant and
-- no row. Built without CONCURRENTLY: Flyway runs each migration in a transaction (CREATE INDEX CONCURRENTLY cannot run
-- in one), and the table is small before go-live, so the short lock is harmless. On a large live table this index
-- would be built CONCURRENTLY, in a migration of its own outside a transaction (for the next erratum).

CREATE INDEX audit_event_session_sign_in_actor_idx
    ON audit_event (actor_id, entity_id)
    WHERE entity_type = 'USER_SESSION' AND action = 'SIGNED_IN';

COMMENT ON INDEX audit_event_session_sign_in_actor_idx IS
    'Audit log page, the withheld-session condition (decision D329): the sessions whose SIGNED_IN row names a given'
    ' actor. Ids only (actor_id, entity_id).';
