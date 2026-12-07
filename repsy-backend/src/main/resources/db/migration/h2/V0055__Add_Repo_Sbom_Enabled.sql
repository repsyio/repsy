-- RPS-2837: a repo can turn SBOMs off. Same statement as the PostgreSQL V0055 without
-- lock_timeout, which H2 does not have.
ALTER TABLE "repo" ADD COLUMN IF NOT EXISTS "sbom_enabled" boolean NOT NULL DEFAULT true;
