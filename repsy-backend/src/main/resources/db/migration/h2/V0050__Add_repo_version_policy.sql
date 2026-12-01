-- RPS-2785: the version policy of a repo. Same statements as the PostgreSQL V0050 without
-- lock_timeout, which H2 does not have.
ALTER TABLE "repo" ADD COLUMN IF NOT EXISTS "version_policy" varchar(16) NOT NULL DEFAULT 'NONE';
ALTER TABLE "repo" ADD COLUMN IF NOT EXISTS "version_pattern" varchar(255);
ALTER TABLE "repo" ADD COLUMN IF NOT EXISTS "version_policy_exempt_tags" varchar(2048);
