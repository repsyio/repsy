-- RPS-2808: a run asked for with actions/run is recorded as manual. Same statement as the PostgreSQL
-- V0052 without lock_timeout, which H2 does not have.
ALTER TABLE "docker_cleanup_policy" ADD COLUMN IF NOT EXISTS "run_requested" boolean NOT NULL DEFAULT FALSE;
