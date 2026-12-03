-- RPS-2808: a run asked for with actions/run is recorded as manual in the run history (retention_run),
-- which the Docker cleanup policy now writes too. A constant default is stored in the catalog without
-- rewriting the table.
SET lock_timeout = '5s';

ALTER TABLE "docker_cleanup_policy" ADD COLUMN IF NOT EXISTS "run_requested" boolean NOT NULL DEFAULT FALSE;
