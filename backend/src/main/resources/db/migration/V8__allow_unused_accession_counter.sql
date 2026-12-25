-- V8: an accession counter row may exist before any number of its day was generated (security review of the S1.8
-- follow-up).
--
-- Registering a sample with a supplied accession number locks its day's counter row, so that registrations of the
-- same day are serialised, but must never move the counter: a single supplied ...-9999 would otherwise use up every
-- generated number of that day. The lock therefore creates a missing row with last_number = 0 ("none generated
-- yet") and leaves an existing row's value as it is. Generation still starts at 1 and skips numbers already taken.

ALTER TABLE accession_counter DROP CONSTRAINT accession_counter_last_number_check;
ALTER TABLE accession_counter
    ADD CONSTRAINT accession_counter_last_number_check CHECK (last_number >= 0);

COMMENT ON COLUMN accession_counter.last_number IS
    'Last sequence number generated for the day (the NNNN part); 0 if the row exists only because a registration with '
    'a supplied number locked the day. The next generated number starts after it; supplied numbers never change it.';
