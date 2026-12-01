-- RPS-2784: a Docker repo can serve manifests by digest only. Same statement as the PostgreSQL
-- V0049 without lock_timeout, which H2 does not have.
ALTER TABLE "repo" ADD COLUMN IF NOT EXISTS "digest_only_pull" boolean NOT NULL DEFAULT false;
