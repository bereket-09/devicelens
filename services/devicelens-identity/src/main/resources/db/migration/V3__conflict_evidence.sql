-- Conflict evidence stays on the open binding (a second open row per IMSI is not allowed).
ALTER TABLE binding ADD COLUMN conflict_msisdn text;
ALTER TABLE binding ADD COLUMN conflict_at timestamptz;
