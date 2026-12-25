-- V18: the event that recorded a result (plan step S2.4b). Owned by the results module.
--
-- The result API returns this id, so a client can ask GET /api/v1/projections/{eventId} whether the department's
-- figures include the save. It is stored with the result so that entry, an idempotent replay, a read by id and the
-- list all describe the result identically.
--
-- Nullable: results written before this migration and rows of the synthetic seed, which is a bulk load without
-- events, have none. No index: nothing looks a result up by this id.

ALTER TABLE result ADD COLUMN recorded_event_id uuid;

COMMENT ON COLUMN result.recorded_event_id IS
    'eventId of the ResultRecorded event published when this result was entered; NULL for results loaded without an '
    'event (the synthetic seed) or entered before step S2.4b.';
