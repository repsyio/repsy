-- RPS-2837: a repo can turn SBOMs off, both the ones shipped with a package and the ones a scan
-- makes. On for every repo, as before. A constant default is stored in the catalog without
-- rewriting the table.
SET lock_timeout = '5s';

ALTER TABLE "repo" ADD COLUMN IF NOT EXISTS "sbom_enabled" boolean NOT NULL DEFAULT true;
