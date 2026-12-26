-- V30: made-up facilities for the synthetic Microbiology seed (plan step S3b.8, decision D66).
--
-- The seed's planted AMR stories (an ESBL rise, a CRE cluster, a high blood-culture contamination rate) must never be
-- attached to a real, named hospital. The seed therefore creates three clearly made-up facilities ("Demo Hospital A
-- (made-up)" and so on, codes under the reserved prefix DEMO-) where it runs (dev, demo and ci databases only), marked
-- synthetic here, following the is_synthetic convention of the demo-data tables (V5).
--
-- The real facilities stay non-synthetic and keep mirroring config/facilities.json through the startup config loader,
-- which leaves synthetic rows alone, refuses a file code equal to a synthetic row's code, refuses the DEMO- prefix in
-- the file, and refuses to start outside the dev, demo and ci profiles while any synthetic facility exists. The seed
-- deletes its synthetic facilities on reset (after the synthetic samples that name them) and recreates them.
--
-- Existing rows are all real facilities, so the default false is correct for them.

ALTER TABLE facility
    ADD COLUMN is_synthetic boolean NOT NULL DEFAULT false;

COMMENT ON COLUMN facility.is_synthetic IS
    'true for a made-up facility the synthetic seed creates for its planted demo stories (D66; codes under DEMO-, dev, '
    'demo and ci databases only); false for the real facilities loaded from config/facilities.json.';
